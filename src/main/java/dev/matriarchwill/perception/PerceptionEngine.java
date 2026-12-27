package dev.matriarchwill.perception;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.matriarchwill.api.EventBusSink;
import dev.matriarchwill.api.EventBusSink.Event;
import dev.matriarchwill.api.PerceptionService;
import dev.matriarchwill.core.Envelope.ReignScopes;
import dev.matriarchwill.core.SensoryChannel;
import dev.matriarchwill.core.UnitTier;
import dev.matriarchwill.registry.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import static dev.matriarchwill.core.Protocol.*;
import static dev.matriarchwill.core.UnitCapability.*;
import static dev.matriarchwill.core.SensoryChannel.*;

/** One instance per world/session/reign, confined to the server thread. */
public final class PerceptionEngine implements PerceptionService {
    public record Unit(String ref, long incarnation, SpeciesClassification type, String region,
                       boolean direct, boolean elite, String team, String order, boolean linked,
                       boolean observed, boolean orderedObservation, double x, double y, double z,
                       float hp, float max) {
        public Unit {
            id(ref);
            if (region != null) id(region);
            if (team != null) id(team);
            if (order != null) id(order);
            require(Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z)
                    && Float.isFinite(hp) && Float.isFinite(max));
        }
        boolean vigil() { return type.species().equals("spore:vigil"); }
        boolean queen() { return type.species().equals("spore:matriarch"); }
        boolean proto() { return type.species().equals("spore:proto"); }
        boolean eligible() { return type.directEligible() && !vigil() && !queen() && !proto(); }
        boolean seated() { return eligible() && direct; }
        boolean online() { return linked || vigil() || queen(); }
        boolean reports() {
            return online() && type.tier() != UnitTier.NORMAL
                    && (type.capabilities().contains(HAS_UPLINK) || vigil() || queen() || proto());
        }
        boolean located() {
            return switch (type.tier()) {
                case NORMAL -> observed;
                case EVOLVED -> observed || linked && orderedObservation;
                default -> online() || observed;
            };
        }
    }

    private record Sample(double x, double y, double z, float hp, float max, long tick) {}
    private record Pending(Event event, long incarnation, BooleanSupplier valid) {}
    static final class Delivered {
        final Event event;
        final long incarnation;
        boolean read;
        Delivered(Pending p) { event = p.event; incarnation = p.incarnation; }
    }

    final ReignScopes scopes;
    final MentalDomainScanner domain;
    final SeeThroughEvaluator sight;
    private final BooleanSupplier renderer;
    private final EventBusSink sink;
    private final GovernanceProvider governance;
    private final ToolRegistry registry;
    private final Map<String, Unit> units = new LinkedHashMap<>();
    private final Map<String, Set<String>> regions = new HashMap<>();
    private final Map<String, Sample> samples = new HashMap<>();
    private final List<Pending> staged = new ArrayList<>();
    private final Map<String, Deque<Delivered>> inboxes = new LinkedHashMap<>();
    private final Set<String> gaps = new HashSet<>();
    private final Set<String> freshReads = new HashSet<>();
    private long lastReadTick = -1;
    private long sequence;
    private boolean partial;

    public PerceptionEngine(ReignScopes scopes, ToolRegistry registry, GovernanceProvider governance,
                            EventBusSink sink, MentalDomainScanner domain, SeeThroughEvaluator sight,
                            BooleanSupplier renderer) {
        this.scopes = scopes;
        this.registry = registry;
        this.governance = governance;
        this.sink = sink;
        this.domain = domain;
        this.sight = sight;
        this.renderer = renderer;
    }

    @Override public List<QueenToolHandler> handlers() { return PerceptionToolHandlers.create(this, registry); }

    /** Supply loaded allies only, with the same short ref across overlapping regions.
     * observed means legal mind/Vigil/high-tier coverage. A direct seat alone never implies coverage. */
    public void refresh(Collection<Unit> allies, long now, boolean truncated) {
        Map<String, Unit> previous = new HashMap<>(units);
        units.clear();
        regions.clear();
        partial = truncated;
        for (Unit u : allies) {
            SpeciesClassification type = u.type;
            if (type.multipart() || type.projectile() || type.tier() == UnitTier.UNKNOWN) continue;
            Unit first = units.putIfAbsent(u.ref, u);
            if (first != null && first.incarnation != u.incarnation) continue;
            if (u.region != null) regions.computeIfAbsent(u.ref, k -> new LinkedHashSet<>()).add(u.region);
            if (first != null && !first.located() && u.located()) units.put(u.ref, u);
        }
        previous.forEach((ref, old) -> {
            Unit unit = units.get(ref);
            if (unit == null || old.incarnation != unit.incarnation) {
                samples.remove(ref);
                sight.interrupt(ref);
            } else if (!authorized(ref, SEE_THROUGH)) sight.interrupt(ref);
        });
        for (Unit u : units.values()) {
            if (u.located()) samples.put(u.ref, new Sample(u.x, u.y, u.z, u.hp, u.max, now));
            else if (u.type.tier() == UnitTier.NORMAL) samples.remove(u.ref);
        }
        sight.expire(now);
    }

    public List<String> eyes() {
        return units.keySet().stream().filter(ref -> authorized(ref, EYE_VIEW)).toList();
    }
    public Map<UnitTier,Long> counts() {
        return units.values().stream().filter(Unit::located).collect(java.util.stream.Collectors.groupingBy(
                u -> u.type.tier(), () -> new EnumMap<>(UnitTier.class), java.util.stream.Collectors.counting()));
    }
    public Optional<Unit> ally(String ref) { return Optional.ofNullable(units.get(ref)); }
    boolean direct(String ref) { return units.containsKey(ref) && units.get(ref).seated(); }

    @Override public boolean authorized(String ref, SensoryChannel channel) {
        Unit u = units.get(ref);
        if (u == null) return false;
        var caps = u.type.capabilities();
        return switch (channel) {
            case SELF_DAMAGE_EVENT, NET_HP_LOSS, SELF_STATE -> u.reports();
            case SELF_POS, SELF_HP -> u.located();
            case VIBRATION -> u.reports() && VibrationRelay.capable(u.type);
            case EYE_VIEW -> u.online() && u.type.tier() != UnitTier.NORMAL && !u.proto()
                    && (u.vigil() || u.queen() || caps.contains(HAS_EYE_VIEW));
            case SEE_THROUGH -> u.online() && caps.contains(CAN_SEE_THROUGH)
                    && (u.vigil() || u.proto() || u.type.tier() == UnitTier.HYPER || u.type.tier() == UnitTier.CALAMITY);
            case BLOCK_CONTACT -> !u.vigil() && (u.type.tier() == UnitTier.NORMAL
                    ? u.orderedObservation && u.observed : u.online())
                    && (caps.contains(CAN_BREAK_BLOCK) || caps.contains(CAN_EXPLODE)
                    || caps.contains(HAS_RANGED) || caps.contains(HAS_EXPLOSIVE_RANGED));
            case MENTAL_DOMAIN -> u.queen();
            default -> u.online();
        };
    }

    static JsonObject position(double x, double y, double z) {
        require(Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z));
        JsonObject pos = new JsonObject();
        pos.addProperty("x", x);
        pos.addProperty("y", y);
        pos.addProperty("z", z);
        return pos;
    }

    JsonObject observe(String ref) {
        Unit u = units.get(ref);
        if (u == null || !u.located() && !u.online()) return null;
        JsonObject out = new JsonObject();
        out.addProperty("unit_ref", ref);
        out.addProperty("is_vigil_exempt", u.vigil());
        out.addProperty("has_eye_view", authorized(ref, EYE_VIEW));
        out.addProperty("has_vibration", authorized(ref, VIBRATION));
        out.addProperty("can_see_through", authorized(ref, SEE_THROUGH));
        out.addProperty("renderer_available", renderer.getAsBoolean());
        return out;
    }

    private JsonObject identity(Unit unit) {
        JsonObject row = new JsonObject();
        row.addProperty("unit_ref", unit.ref);
        row.addProperty("species", unit.type.species());
        row.addProperty("tier", unit.type.tier().wire());
        row.addProperty("direct", unit.seated());
        row.addProperty("elite", unit.elite);
        row.addProperty("direct_eligible", unit.eligible());
        if (unit.team != null) row.addProperty("team_ref", unit.team);
        return row;
    }

    JsonObject query(List<String> refs, long now) {
        JsonArray rows = new JsonArray();
        for (String ref : refs) {
            Unit u = units.get(ref);
            Sample s = samples.get(ref);
            if (u == null || s == null) {
                JsonObject unknown = new JsonObject();
                unknown.addProperty("unit_ref", ref);
                unknown.addProperty("status", "unknown");
                rows.add(unknown);
                continue;
            }
            JsonObject row = identity(u);
            row.addProperty("status", u.located() && s.tick == now ? "live" : "stale");
            row.addProperty("seen_tick", encodeTick(s.tick));
            row.add("pos", position(s.x, s.y, s.z));
            row.addProperty("hp", s.hp);
            row.addProperty("hp_max", s.max);
            if (u.order != null) row.addProperty("order_id", u.order);
            JsonArray sensors = new JsonArray();
            for (SensoryChannel c : SensoryChannel.values()) if (authorized(ref, c)) sensors.add(c.wire());
            row.add("sensors", sensors);
            rows.add(row);
        }
        JsonObject result = new JsonObject();
        result.add("units", rows);
        return result;
    }

    private static void increment(JsonObject counts, String key) {
        counts.addProperty(key, counts.has(key) ? integer(counts, key) + 1 : 1);
    }

    JsonObject list(JsonObject args) {
        int offset = args.has("cursor") ? Math.toIntExact(decodeLong(string(args, "cursor"))) : 0;
        int limit = args.has("limit") ? integer(args, "limit") : 50;
        require(limit >= 1 && limit <= 50);
        JsonObject result = new JsonObject(), summary = new JsonObject();
        JsonObject tiers = new JsonObject(), species = new JsonObject(), byRegion = new JsonObject();
        JsonArray rows = new JsonArray();
        int total = 0, matched = 0, eligible = 0;
        for (Unit u : units.values()) {
            if (!u.located()) continue;
            total++;
            Set<String> zones = regions.getOrDefault(u.ref, Set.of());
            if (args.has("tier") && !u.type.tier().wire().equals(string(args, "tier"))
                    || args.has("species") && !u.type.species().equals(string(args, "species"))
                    || args.has("region_ref") && !zones.contains(id(args, "region_ref"))
                    || args.has("direct_only") && flag(args, "direct_only") && !u.seated()
                    || args.has("direct_eligible") && flag(args, "direct_eligible") != u.eligible()) continue;
            increment(tiers, u.type.tier().wire());
            increment(species, u.type.species());
            for (String region : zones) increment(byRegion, region);
            if (u.eligible()) eligible++;
            if (matched++ < offset || rows.size() >= limit) continue;
            JsonObject row = identity(u);
            if (u.region != null) row.addProperty("region_ref", args.has("region_ref") ? id(args, "region_ref") : u.region);
            row.addProperty("last_seen_tick", encodeTick(samples.get(u.ref).tick));
            rows.add(row);
        }
        summary.addProperty("total", total);
        summary.addProperty("matched", matched);
        summary.addProperty("direct_eligible_count", eligible);
        summary.addProperty("truncated", partial);
        summary.addProperty("lower_bound", partial);
        summary.add("by_species", species);
        summary.add("by_tier", tiers);
        summary.add("by_region", byRegion);
        result.add("summary", summary);
        result.add("units", rows);
        if (matched > (long) offset + limit) result.addProperty("next_cursor", Integer.toString(offset + limit));
        return result;
    }

    void record(String ref, String kind, long now, JsonObject payload, BooleanSupplier valid) {
        Unit u = units.get(ref);
        if (u != null) stage(new Event("ev" + ++sequence, kind, ref, u.region, now, payload), valid);
    }

    @Override public void stage(Event event) { stage(event, () -> true); }

    private static SensoryChannel channel(String kind) {
        return switch (kind) {
            case "damage" -> SELF_DAMAGE_EVENT;
            case "vibration" -> VIBRATION;
            case "block_contact" -> BLOCK_CONTACT;
            case "enemy" -> VISIBLE_TARGET;
            default -> null;
        };
    }

    private void stage(Event e, BooleanSupplier valid) {
        SensoryChannel channel = channel(e.kind());
        if (channel == null || !authorized(e.sourceRef(), channel)) return;
        JsonObject data = new JsonObject(), raw = e.payload();
        try {
            switch (channel) {
                case SELF_DAMAGE_EVENT -> {
                    data.addProperty("phase", "before_write");
                    data.addProperty("hp_at_event", reading(raw, "hp_at_event"));
                    for (String key : List.of("hp_max", "net_hp_loss")) {
                        if (raw.has(key)) data.addProperty(key, Math.max(0, reading(raw, key)));
                    }
                    data.addProperty("damage_kind", OwnKinds.safe(raw.has("damage_kind") ? string(raw, "damage_kind") : ""));
                }
                case BLOCK_CONTACT -> data = ContactFeedbackTracker.sanitize(raw, units.get(e.sourceRef()).type);
                case VISIBLE_TARGET -> data.addProperty("target_ref", id(raw, "target_ref"));
                default -> { /* Vibration payload intentionally empty. */ }
            }
        } catch (IllegalArgumentException bad) { return; }
        if (staged.size() >= 1024) {
            gaps.add(e.nodeRef());
            return;
        }
        staged.add(new Pending(new Event(e.eventId(), e.kind(), e.sourceRef(), e.nodeRef(), e.seenTick(), data),
                units.get(e.sourceRef()).incarnation, valid));
    }

    static final class OwnKinds {
        static String safe(String kind) {
            return switch (kind) {
                case "projectile", "fire", "fall", "explosion", "magic", "melee", "drowning", "freezing" -> kind;
                default -> "other";
            };
        }
    }

    private boolean stillValid(Event e, long incarnation) {
        Unit u = units.get(e.sourceRef());
        return u != null && u.incarnation == incarnation && authorized(u.ref, channel(e.kind()))
                && (e.nodeRef() == null || regions.getOrDefault(u.ref, Set.of()).contains(e.nodeRef()));
    }

    @Override public void tickEnd(long now) {
        int capacity = Math.min(128, governance.current().mindInboxCapacity());
        List<Pending> pending = List.copyOf(staged);
        staged.clear();
        for (Pending p : pending) {
            Event e = p.event;
            if (e.seenTick() > now || !stillValid(e, p.incarnation) || !p.valid.getAsBoolean()) continue;
            Deque<Delivered> queue = inboxes.computeIfAbsent(e.nodeRef(), k -> new ArrayDeque<>());
            if (queue.stream().anyMatch(d -> d.event.eventId().equals(e.eventId()))) continue;
            if (capacity < 1 || !sink.offer(e)) {
                gaps.add(e.nodeRef());
                continue;
            }
            while (queue.size() >= capacity) {
                queue.removeFirst();
                gaps.add(e.nodeRef());
            }
            queue.addLast(new Delivered(p));
        }
    }

    List<Delivered> select(String mode, JsonObject args, List<String> ids, int limit) {
        long since = args.has("since_tick") ? tick(args, "since_tick") : 0;
        List<Delivered> matches = new ArrayList<>();
        for (Deque<Delivered> queue : inboxes.values()) for (Delivered d : queue) {
            Event e = d.event;
            if (e.seenTick() < since || !stillValid(e, d.incarnation)
                    || !ids.isEmpty() && !ids.contains(e.eventId())
                    || args.has("region_ref") && !id(args, "region_ref").equals(e.nodeRef())
                    || args.has("observer_ref") && !id(args, "observer_ref").equals(e.sourceRef())
                    || args.has("target_ref") && !Objects.equals(args.get("target_ref"), e.payload().get("target_ref"))) continue;
            if (switch (mode) {
                case "events" -> e.kind().equals("damage") || e.kind().equals("vibration");
                case "block_contacts" -> e.kind().equals("block_contact");
                case "region" -> true;
                case "enemy" -> e.kind().equals("enemy");
                default -> false;
            }) matches.add(d);
        }
        matches.sort(Comparator.comparingLong((Delivered d) -> d.event.seenTick()).reversed());
        return matches.subList(0, Math.min(matches.size(), limit));
    }

    public record EventIndex(String ref, String source, long seen, boolean read) {}
    public List<EventIndex> catalog() {
        List<EventIndex> result = new ArrayList<>();
        for (var inbox : inboxes.values()) for (var d : inbox) {
            Event e = d.event;
            if (stillValid(e, d.incarnation)) result.add(new EventIndex(e.eventId(), e.sourceRef(), e.seenTick(), d.read));
        }
        return result;
    }
    public boolean gap() { return !gaps.isEmpty(); }
    public boolean mayReplay(ToolContext c, JsonObject result) {
        if (!c.scopes().equals(scopes)) return false;
        var args = c.request().args();
        return switch (c.request().op()) {
            case "observe_unit" -> observe(id(args,"unit_ref")) != null;
            case "get_units", "query_units" -> {
                var rows = result.getAsJsonArray("units");
                if (rows == null) yield false;
                boolean valid = true;
                for (var raw : rows) {
                    var row = raw.getAsJsonObject();
                    if ("unknown".equals(row.has("status") ? string(row,"status") : "")) continue;
                    if (!authorized(id(row,"unit_ref"), SELF_POS)) { valid = false; break; }
                }
                yield valid;
            }
            case "read_intel" -> {
                String mode = string(args, "mode");
                if (mode.equals("mental_domain")) yield domain.available(c.world(), id(args,"target_ref"));
                if (mode.equals("see_through")) yield authorized(id(args,"observer_ref"), SEE_THROUGH)
                        && sight.available(c.world(), id(args,"observer_ref"), id(args,"target_ref"), c.nowTick());
                var valid = catalog().stream().map(EventIndex::ref).collect(java.util.stream.Collectors.toSet());
                var rows = result.getAsJsonArray(mode.equals("block_contacts") ? mode : "events");
                if (rows == null) yield false;
                boolean allowed = true;
                for (var raw : rows) if (!valid.contains(id(raw.getAsJsonObject(),"event_id"))) allowed = false;
                yield allowed;
            }
            default -> false;
        };
    }
    boolean gap(JsonObject args) { return args.has("region_ref") ? gaps.contains(id(args, "region_ref")) : !gaps.isEmpty(); }
    boolean seen(long now, String key) { return lastReadTick == now && freshReads.contains(key); }
    void mark(long now, String key) {
        if (lastReadTick != now) freshReads.clear();
        lastReadTick = now;
        freshReads.add(key);
    }
}
