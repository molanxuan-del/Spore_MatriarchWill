package dev.matriarchwill.fire;

import com.google.gson.*;
import dev.matriarchwill.api.*;
import dev.matriarchwill.behavior.StructureGriefGuard;
import dev.matriarchwill.config.GovernanceSnapshot;
import dev.matriarchwill.core.*;
import dev.matriarchwill.core.Envelope.*;
import dev.matriarchwill.registry.*;
import dev.matriarchwill.tactics.MilitaryToolHandlers.Plan;
import java.util.*;
import static dev.matriarchwill.config.GovernanceSnapshot.toFixed;
import static dev.matriarchwill.core.Protocol.*;
import static dev.matriarchwill.tactics.MilitaryToolHandlers.*;

/** END-phase round scheduler. Live handles exist only during a single probe or shot. */
public final class BombardmentManager implements BombardService {
    /** Shared by point and wall missions on one adapter. No writes to native goals. */
    public static final class RoundClock {
        private record Wait(String order,int round,FireSupport.Point point,long last,int elapsed) {}
        private final Map<UUID,Wait> waiting = new HashMap<>();
        private final Map<UUID,Long> earliestNextFireTick = new HashMap<>();
        public static int interval(int base,double distance,double radius) {
            require(base>0 && distance>=0 && Double.isFinite(distance) && radius>0 && Double.isFinite(radius));
            return (int)Math.floor((float)distance / (float)radius * base + base);
        }
        public void advance(UUID actor,BombardConfig cfg,FireSupport.Point point,long now) {
            var prior = waiting.get(actor);
            boolean same = prior != null && prior.order.equals(cfg.orderId()) && prior.round == cfg.round()
                    && prior.point.equals(point);
            if (same && prior.last == now) return;
            int elapsed = same && prior.last+1 == now ? prior.elapsed+1 : 1;
            waiting.put(actor,new Wait(cfg.orderId(),cfg.round(),point,now,elapsed));
        }
        public boolean ready(UUID actor,FireSupport.Point point,long now,int warmup,boolean armed,BombardConfig cfg) {
            if (now < earliestNextFireTick.getOrDefault(actor,0L)) return false;
            if (warmup <= 0 || earliestNextFireTick.containsKey(actor) && !armed) return true;
            var wait = waiting.get(actor);
            return wait != null && wait.last == now && wait.point.equals(point) && wait.elapsed >= warmup
                    && (cfg == null || wait.order.equals(cfg.orderId()) && wait.round == cfg.round());
        }
        public void fired(UUID actor,long now,int delay) {
            waiting.remove(actor);
            earliestNextFireTick.merge(actor,Math.addExact(now,Math.max(1,delay)),Math::max);
        }
        private void prune(long now) {
            earliestNextFireTick.values().removeIf(at -> at<=now);
            waiting.values().removeIf(w -> w.last<now-1);
        }
        private JsonObject snapshot() {
            var ticks=new JsonObject();
            earliestNextFireTick.forEach((uuid,at) -> ticks.addProperty(uuid.toString(),encodeTick(at)));
            var row=new JsonObject();
            row.add("earliestNextFireTick",ticks);
            return row;
        }
        private void restore(JsonObject ticks) {
            for (var key:ticks.keySet()) earliestNextFireTick.merge(UUID.fromString(key),tick(ticks,key),Math::max);
        }
    }
    private final RoundClock roundClock = new RoundClock();
    public RoundClock roundClock() { return roundClock; }

    public record Mount(ModAdapter adapter, Object level, Object actor, boolean intact,
                        boolean ready, boolean armed, float impactRadius) {}
    /** Implemented by a registered species owner with a verifiable native weapon. */
    public interface WeaponAdapter extends ModAdapter {
        Optional<Mount> inspectWeapon(Object actor, FireSupport.Point point);
        void advanceWeapon(Object actor, FireSupport.Point point, BombardConfig config);
    }
    public interface Battery {
        List<String> expand(String unitOrTeam);
        /** Empty on broken authority, unsupported weapon, unavailable level or out of native range. */
        Optional<Mount> inspect(String unit, FireSupport.Point point);
        /** Called after all authorization checks, never by a quote. */
        void advance(String unit, FireSupport.Point point, BombardConfig config);
        boolean heatFits(float heat);
        void debit(BudgetReservation ticket, long b, long e, float heat);
        void unreserve(BudgetReservation ticket, long b, long e);
        void release(BudgetReservation ticket);
    }
    private record Key(String shooter, int round) {}
    private record Rates(long b, long e, long coord) {
        static Rates of(GovernanceSnapshot g, AimKind kind) {
            return kind == AimKind.XYZ
                    ? new Rates(g.costBombard3dB(), g.costBombard3dE(), g.costBombard3dCoord())
                    : new Rates(g.costBombard2dB(), g.costBombard2dE(), g.costBombard2dCoord());
        }
    }
    private record Mission(String id, BombardAim aim, int limit, boolean nuke, List<String> members,
                           long start, long end, Rates rates, GovernanceSnapshot price, BudgetReservation ticket) {}
    private static final class Progress {
        final Mission m;
        final Set<Key> pending = new HashSet<>(), paid = new HashSet<>();
        final Set<String> retired = new HashSet<>();
        final Set<Integer> coordinated = new HashSet<>();
        int round = 1, revision = 1;
        long spentB, spentE, returnedB, returnedE, lastTick = -1;
        boolean stopped, released, armed;
        Progress(Mission mission) { m = mission; }
    }

    private final Map<String, Progress> orders = new LinkedHashMap<>();
    private final List<QueenToolHandler> handlers;
    private final WorldBridgePort world;
    private final StructureGriefGuard guard;
    private final Battery battery;
    private final GovernanceProvider governance;

    public BombardmentManager(ToolRegistry tools, WorldBridgePort world, StructureGriefGuard guard,
                              Battery battery, GovernanceProvider governance) {
        handlers = List.of(new BombardToolHandler(tools, this));
        this.world = world;
        this.guard = guard;
        this.battery = battery;
        this.governance = governance;
    }
    @Override public List<QueenToolHandler> handlers() { return handlers; }
    public boolean unknown(String id) { return orders.containsKey(id) && !orders.get(id).pending.isEmpty(); }
    public void appendPanel(JsonArray rows) {
        for (var p : orders.values()) {
            if (p.stopped && rows.size() >= 64) continue;
            var row = new JsonObject();
            row.addProperty("order_id",p.m.id);
            row.addProperty("order_type","bombard_point");
            row.addProperty("state",state(p));
            row.addProperty("rounds_fired",p.coordinated.size());
            row.addProperty("tick",encodeTick(p.m.start));
            row.addProperty("accepted_count",p.m.members.size());
            int fired = (int)p.paid.stream().map(Key::shooter).distinct().count();
            row.addProperty("delivered_count", fired);
            row.addProperty("applied_count", fired);
            row.addProperty("unknown_count",p.pending.size());
            rows.add(row);
        }
    }
    public boolean contains(String id) { return orders.containsKey(id); }
    public boolean stopped(String id) { return orders.get(id).stopped; }
    public int revision(String id) { return orders.get(id).revision; }
    public Set<String> ids() { return Set.copyOf(orders.keySet()); }

    public boolean manages(BudgetReservation hold) {
        return orders.values().stream().anyMatch(p -> p.m.ticket.equals(hold) && !p.released);
    }

    public boolean authorized(String unit, FireSupport.Point point, BombardConfig cfg, long tick) {
        Progress p = orders.get(cfg.orderId());
        return p != null && !p.stopped && p.round == cfg.round() && tick >= p.m.start && tick < p.m.end
                && p.m.members.contains(unit) && !p.retired.contains(unit)
                && p.m.nuke == cfg.allowArmedNuke() && !p.paid.contains(new Key(unit, p.round))
                && FireSupport.point(p.m.aim, p.round, p.m.limit).equals(point);
    }

    public void retire(String unit) {
        for (Progress p : orders.values()) {
            if (p.stopped || !p.m.members.contains(unit)) continue;
            p.retired.add(unit);
            if (p.retired.containsAll(p.m.members)) stop(p);
        }
    }

    /** A restored mission may settle pending evidence, never re-fire a prior launch. */
    public JsonArray snapshot(long now) {
        roundClock.prune(now);
        return snapshot();
    }
    public JsonArray snapshot() {
        var saved = new JsonArray();
        var gson = new Gson();
        // Keep the same orders partition, including when every mission has stopped or only walls fired.
        if (!roundClock.earliestNextFireTick.isEmpty()) saved.add(roundClock.snapshot());
        for (Progress p : orders.values()) saved.add(gson.toJsonTree(p));
        return saved;
    }
    public void restore(JsonArray saved) {
        require(orders.isEmpty());
        var gson = new Gson();
        for (var row : saved) {
            if (row.getAsJsonObject().has("earliestNextFireTick")) {
                require(row.getAsJsonObject().size()==1);
                roundClock.restore(object(row.getAsJsonObject(),"earliestNextFireTick"));
                continue;
            }
            Progress p = gson.fromJson(row, Progress.class);
            require(p.m.limit > 0 && p.m.limit <= 20 && p.round > 0 && p.round <= p.m.limit + 1
                    && Collections.disjoint(p.pending, p.paid)
                    && p.spentB >= 0 && p.spentE >= 0 && p.returnedB >= 0 && p.returnedE >= 0
                    && p.spentB <= p.m.ticket.reservedB() - p.returnedB
                    && p.spentE <= p.m.ticket.reservedE() - p.returnedE);
            require(orders.putIfAbsent(id(p.m.id), p) == null);
            p.stopped = true;
        }
    }
    public void releaseStopped() {
        for (var p : orders.values()) if (p.stopped && !p.released) stop(p);
    }

    private Mount eligible(String ref, FireSupport.Point point, BombardConfig cfg) {
        Mount w = battery.inspect(ref, point).orElseThrow(() -> new ProtocolException(PublicError.NOT_AVAILABLE));
        check(w.intact && w.adapter.isAvailable() && world.entity(ref).orElse(null) == w.actor
                && w.actor != null, PublicError.CAPABILITY_UNAVAILABLE);
        var species = w.adapter.classify(w.actor);
        check(species.directEligible() && !species.organoid() && !species.multipart() && !species.projectile()
                && species.capabilities().contains(UnitCapability.HAS_EXPLOSIVE_RANGED), PublicError.CAPABILITY_UNAVAILABLE);
        check(!w.armed || species.species().equals("spore:hindenburg") && cfg.armedNukePermitted(), PublicError.PROTECTED_TARGET);
        check(guard.permits(w.level, point.block(), w.actor, w.impactRadius, false, true,
                cfg.governance().structureGriefMode()), PublicError.PROTECTED_TARGET);
        return w;
    }

    Plan plan(ToolContext c, JsonObject a) {
        String id = order(c);
        check(!contains(id), PublicError.STALE_ORDER);
        BombardAim aim = FireSupport.aim(object(a, "aim"));
        int rounds = integer(a, "max_rounds");
        require(rounds >= 1 && rounds <= 20);
        boolean nuke = a.has("allow_armed_nuke") && flag(a, "allow_armed_nuke");
        var cfg = new BombardConfig(id, 1, nuke, c.governance());
        check(!nuke || cfg.armedNukePermitted(), PublicError.PROTECTED_TARGET);
        long first = start(c), deadline = end(c);
        Set<String> expanded = new LinkedHashSet<>();
        for (String ref : refs(a, "shooters")) expanded.addAll(battery.expand(ref));
        require(expanded.size() <= 256);
        var point = FireSupport.point(aim, 1, rounds);
        FireSupport.point(aim, rounds, rounds);
        List<String> good = new ArrayList<>();
        JsonArray rejected = new JsonArray();
        PublicError failure = PublicError.NOT_AVAILABLE;
        for (String ref : expanded) {
            try {
                eligible(id(ref), point, cfg);
                good.add(ref);
            } catch (ProtocolException denied) {
                failure = denied.error();
                var entry = new JsonObject();
                entry.addProperty("unit_ref", ref);
                entry.addProperty("reason", failure.code());
                rejected.add(entry);
            }
        }
        check(!good.isEmpty(), failure);
        Rates r = Rates.of(c.governance(), aim.kind());
        return new Plan(r.b * good.size() * rounds, (r.e * good.size() + r.coord) * rounds, true, ticket -> {
            var m = new Mission(id, aim, rounds, nuke, List.copyOf(good), first, Math.min(deadline, ticket.expiresTick()),
                    r, c.governance(), ticket);
            orders.put(id, new Progress(m));
            var out = status(id);
            out.add("rejected", rejected);
            return out;
        });
    }

    public void tickEnd(long now) {
        world.requireMainThread();
        var g = governance.current();
        for (Progress p : orders.values()) {
            Mission m = p.m;
            if (p.stopped || now < m.start || now <= p.lastTick) continue;
            p.lastTick = now;
            if (now >= m.end) { stop(p); continue; }
            if (!p.pending.isEmpty()) continue;
            var point = FireSupport.point(m.aim, p.round, m.limit);
            var cfg = new BombardConfig(m.id, p.round, m.nuke, g);
            for (String unit : m.members) {
                Key key = new Key(unit, p.round);
                if (p.paid.contains(key) || p.retired.contains(unit) || p.stopped) continue;
                Mount w;
                try {
                    w = eligible(unit, point, cfg);
                    if (!w.ready) {
                        battery.advance(unit, point, cfg);
                        w = eligible(unit, point, cfg);
                    }
                }
                catch (ProtocolException noPermission) { continue; }
                long energy = toFixed(m.rates.e + (p.coordinated.contains(p.round) ? 0 : m.rates.coord));
                if (!w.ready || !battery.heatFits(QueenHeat.ordinary(m.price, energy))) continue;
                p.pending.add(key);
                BombardReceipt result;
                try {
                    var exact = new BombardAim(AimKind.XYZ, point.x(), point.y(), point.z(), null, null);
                    result = w.adapter.fireEmptyPoint(w.level, w.actor, exact, cfg);
                } catch (RuntimeException | LinkageError uncertain) { continue; }
                if (result != null && result.orderId().equals(m.id) && result.shooterRef().equals(unit)
                        && result.round() == p.round) recordShot(result, now);
            }
            if (p.pending.isEmpty() && p.coordinated.contains(p.round) && ++p.round > m.limit) stop(p);
        }
        roundClock.prune(now);
    }

    @Override public void recordShot(BombardReceipt receipt, long now) {
        world.requireMainThread();
        Progress p = orders.get(receipt.orderId());
        Key k = new Key(receipt.shooterRef(), receipt.round());
        if (p == null || !p.pending.contains(k) || receipt.fired() == null || now < p.m.start) return;
        if (receipt.fired() && !p.paid.contains(k)) {
            Rates r = p.m.rates;
            long b = toFixed(r.b), e = toFixed(r.e + (p.coordinated.contains(k.round) ? 0 : r.coord));
            battery.debit(p.m.ticket, b, e, QueenHeat.ordinary(p.m.price, e));
            p.paid.add(k);
            p.coordinated.add(k.round);
            p.armed |= receipt.armedNuke();
            p.spentB += b;
            p.spentE += e;
        }
        p.pending.remove(k);
        if (p.stopped || now >= p.m.end) stop(p);
    }

    private void stop(Progress p) {
        p.stopped = true;
        if (p.released) return;
        long b = p.m.ticket.reservedB() - p.spentB - p.returnedB;
        long e = p.m.ticket.reservedE() - p.spentE - p.returnedE;
        if (p.pending.isEmpty()) {
            battery.release(p.m.ticket);
            p.released = true;
        } else {
            // Preserve only unresolved launches and any unpaid group coordination.
            long groups = p.pending.stream().map(Key::round).distinct().filter(r -> !p.coordinated.contains(r)).count();
            b -= toFixed(p.m.rates.b * p.pending.size());
            e -= toFixed(p.m.rates.e * p.pending.size() + p.m.rates.coord * groups);
            if (b != 0 || e != 0) battery.unreserve(p.m.ticket,b,e);
        }
        p.returnedB += b;
        p.returnedE += e;
    }
    @Override public void cancel(String id, long now) {
        world.requireMainThread();
        Progress p = orders.get(id);
        if (p != null && !p.stopped) { if (now < p.m.end) p.revision++; stop(p); }
    }
    @Override public int roundsFired(String id) { return contains(id) ? orders.get(id).coordinated.size() : 0; }

    private static String state(Progress p) {
        return !p.pending.isEmpty() ? "unknown" : p.stopped ? "stopped" : p.paid.isEmpty() ? "accepted" : "applied";
    }
    public JsonObject status(String id) {
        Progress p = orders.get(id);
        Mission m = p.m;
        var out = new JsonObject();
        out.addProperty("order_id", id);
        out.addProperty("rev", p.revision);
        out.addProperty("accepted", true);
        out.addProperty("state",state(p));
        if (!p.paid.isEmpty()) { out.addProperty("delivered", true); out.addProperty("applied", true); }
        out.addProperty("aim_kind", m.aim.kind().wire());
        out.add("eligible_shooters", strings(m.members));
        out.addProperty("reserved_b", encodeFixed(m.ticket.reservedB()));
        out.addProperty("reserved_e", encodeFixed(m.ticket.reservedE()));
        out.addProperty("released_b", encodeFixed(p.returnedB));
        out.addProperty("released_e", encodeFixed(p.returnedE));
        out.addProperty("rounds_fired", roundsFired(id));
        out.addProperty("rounds_settled", p.coordinated.size());
        out.addProperty("shooter_rounds", p.paid.size());
        out.addProperty("unknown_count", p.pending.size());
        out.addProperty("armed_irreversible", p.armed);
        if (m.nuke) out.addProperty("armed_release_cannot_be_recalled",true);
        return out;
    }

    /** Local read-only spectator projection of empty-point bombardment missions. */
    public JsonArray spectatorBombards() {
        JsonArray out = new JsonArray();
        for (Progress p : orders.values()) {
            if (p.stopped && out.size() >= 32) continue;
            Mission m = p.m;
            JsonObject row = new JsonObject();
            row.addProperty("order_id", m.id);
            row.addProperty("state", state(p));
            row.addProperty("stopped", p.stopped);
            row.addProperty("aim_kind", m.aim.kind().wire());
            if (m.aim.x() != null) row.addProperty("x", m.aim.x());
            if (m.aim.y() != null) row.addProperty("y", m.aim.y());
            if (m.aim.z() != null) row.addProperty("z", m.aim.z());
            if (m.aim.rangeMin() != null) row.addProperty("range_min", m.aim.rangeMin());
            if (m.aim.rangeMax() != null) row.addProperty("range_max", m.aim.rangeMax());
            row.addProperty("max_rounds", m.limit);
            row.addProperty("current_round", p.round);
            row.addProperty("rounds_fired", p.coordinated.size());
            row.addProperty("allow_armed_nuke", m.nuke);
            row.addProperty("start_tick", encodeTick(m.start));
            row.addProperty("end_tick", encodeTick(m.end));
            row.add("shooters", strings(m.members));
            row.add("retired_shooters", strings(List.copyOf(p.retired)));
            out.add(row);
        }
        return out;
    }
}
