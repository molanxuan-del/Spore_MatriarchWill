package dev.matriarchwill.perception;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.matriarchwill.api.EventBusSink;
import dev.matriarchwill.api.EventBusSink.Event;
import dev.matriarchwill.api.PerceptionService;
import dev.matriarchwill.core.Envelope.ReignScopes;
import dev.matriarchwill.core.Envelope.BudgetReservation;
import dev.matriarchwill.core.Envelope.ToolOutcome;
import dev.matriarchwill.core.Envelope.ToolRequest;
import dev.matriarchwill.core.SensoryChannel;
import dev.matriarchwill.core.UnitTier;
import dev.matriarchwill.registry.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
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
            if (type.tier() == UnitTier.NORMAL && !observed) {
                x = y = z = 0;
                hp = max = 0;
            }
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
    private record Pending(Event event, long incarnation, BooleanSupplier valid, String species,
                           ContactFeedbackTracker.Contact contact) {
        boolean witnessedContact() { return contact != null; }
        Pending resolved() {
            if (contact == null) return this;
            var payload = event.payload();
            payload.addProperty("outcome", contact.outcome().wire());
            return new Pending(new Event(event.eventId(),event.kind(),event.sourceRef(),event.nodeRef(),event.seenTick(),payload),
                    incarnation,valid,species,contact);
        }
    }
    static final class Delivered {
        final Event event;
        final long incarnation;
        final long receivedTick, expiresTick;
        final boolean witnessedContact;
        final String species;
        boolean read;
        Delivered(Pending p, long now) {
            event = p.event;
            incarnation = p.incarnation;
            receivedTick = now;
            expiresTick = now > Long.MAX_VALUE - 1200 ? Long.MAX_VALUE : now + 1200;
            witnessedContact = p.witnessedContact();
            species = p.species;
        }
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
    private Event offeringContact;

    /** Only the exact event currently crossing the synchronous sink may outlive its attacker. */
    public boolean confirmedContact(Event event) { return event != null && event == offeringContact; }

    private boolean offer(Pending pending) {
        offeringContact = pending.witnessedContact() ? pending.event : null;
        try { return sink.offer(pending.event); }
        finally { offeringContact = null; }
    }
    private final Map<String, Deque<Delivered>> inboxes = new LinkedHashMap<>();
    private final Set<String> gaps = new HashSet<>();
    private final Set<String> freshReads = new HashSet<>();
    private long lastReadTick = -1;
    private long sequence;
    private boolean partial;
    private long snapshotRev, currentTick;
    private Predicate<String> directSeats;
    private Predicate<String> contactReceivers = node -> true;
    private record Listing(String ref, long incarnation, SpeciesClassification type, boolean direct,
                           boolean elite, String team, Set<String> zones) {}
    private record Cursor(long revision, long tick, JsonObject filter, int offset) {}
    private List<Listing> listed = List.of();
    private final Map<String,Cursor> cursors = new LinkedHashMap<>();
    private final Set<UUID> discoveryProofs = new HashSet<>();
    private boolean blind;
    private final Map<String, String> aliases = new LinkedHashMap<>();
    private final Set<String> discovered = new HashSet<>(), newly = new HashSet<>();

    public void domainPlayers(java.util.function.Supplier<List<String>> online, Predicate<Object> liveNonSpectator) {
        domain.players(online, liveNonSpectator);
    }
    /** FileBridge must defer these requests (including replays) until after END encounter refresh. */
    public static boolean requiresDomainRecheck(ToolRequest request) {
        if (request == null || !"read_intel".equals(request.op())) return false;
        var mode = request.args().get("mode");
        return mode != null && mode.isJsonPrimitive() && "mental_domain".equals(mode.getAsString());
    }

    /** For a split pipeline only. Consume the same tick's quote once, via the normal settlement path. */
    public ToolOutcome reverifyAndCommitDomainRead(ToolContext end, BudgetReservation ticket) {
        end.world().requireMainThread();
        if (!requiresDomainRecheck(end.request()) || !scopes.equals(end.scopes()))
            return ToolOutcome.rejected(PublicError.NOT_AVAILABLE);
        return registry.find("read_intel").orElseThrow().execute(end,end.request().args(),ticket);
    }

    public void directSeats(Predicate<String> current) { directSeats = Objects.requireNonNull(current); }
    public void interruptSight(String ref) { sight.interrupt(ref); }
    public void sampleSight(String observer,String target,long now,boolean visible) {
        sight.sample(observer,target,now,visible && authorized(observer,SEE_THROUGH));
    }
    public void contactReceivers(Predicate<String> online) { contactReceivers = Objects.requireNonNull(online); }
    public void blindSpeciesDiscovery(boolean enabled) {
        if (blind != enabled) {
            blind = enabled;
            snapshotRev++;
        }
    }
    public record DiscoverySnapshot(String queenEpoch, Map<String,String> aliases,
                                    Set<String> discovered, Set<String> newly) {
        public DiscoverySnapshot {
            aliases = Map.copyOf(aliases);
            discovered = Set.copyOf(discovered);
            newly = Set.copyOf(newly);
        }
    }
    public DiscoverySnapshot snapshot() {
        return new DiscoverySnapshot(scopes.queenEpoch(), aliases, discovered, newly);
    }
    public void restore(DiscoverySnapshot saved) { restore(saved, false); }
    public void restore(DiscoverySnapshot saved, boolean inherit) {
        boolean same = saved != null && scopes.queenEpoch().equals(saved.queenEpoch());
        if (same) {
            require(saved.discovered().containsAll(saved.newly()));
            var codes = new HashSet<>(saved.aliases().values());
            for (int i = 1; i <= saved.aliases().size(); i++) require(codes.contains(code(i)));
        }
        aliases.clear();
        discovered.clear();
        newly.clear();
        if (same) {
            aliases.putAll(saved.aliases());
            newly.addAll(saved.newly());
        }
        if (saved != null && (same || inherit)) discovered.addAll(saved.discovered());
        snapshotRev++;
    }
    public boolean recordObservedSpecies(String speciesId) {
        if (!blind || speciesId == null || speciesId.isBlank() || !discovered.add(speciesId)) return false;
        newly.add(speciesId);
        snapshotRev++;
        return true;
    }
    /** Trusted server facts only. Child UUID is the one-shot evidence shared by all native addition hooks. */
    public record DiscoveryProof(ReignScopes owner, UUID child, String actualSpecies, boolean joined, boolean owned) {}
    public boolean recordDiscoveredFromHatch(String species, DiscoveryProof proof) {
        return recordAddition(species,proof);
    }
    public boolean recordDiscoveredFromSuccession(String species, DiscoveryProof proof) {
        return recordAddition(species,proof);
    }
    private boolean recordAddition(String species, DiscoveryProof proof) {
        return proof != null && scopes.equals(proof.owner) && proof.joined && proof.owned && proof.child != null
                && species != null && species.matches("spore:[a-z0-9_./-]+") && species.equals(proof.actualSpecies)
                && blind && !discovered.contains(species) && discoveryProofs.add(proof.child)
                && recordObservedSpecies(species);
    }
    public void observedEye(String ref) {
        if (authorized(ref, EYE_VIEW)) recordObservedSpecies(units.get(ref).type.species());
    }
    private static String code(int n) { return String.format(Locale.ROOT, "unknown_sample_%02d", n); }
    public boolean discovered(String species) {
        return species != null && !species.startsWith("unknown_sample_")
                && !species.startsWith("matriarchwill:unknown_sample_") && (!blind || discovered.contains(species));
    }
    public boolean inRegion(String ref,String node) {
        var unit=units.get(ref);
        return unit!=null && (node.equals(unit.region) || regions.getOrDefault(ref,Set.of()).contains(node));
    }
    public Set<String> regions(String ref) { return Set.copyOf(regions.getOrDefault(ref,Set.of())); }
    public boolean newlySeen(String ref) {
        var unit=units.get(ref);
        return unit!=null && unit.observed();
    }
    private boolean masked(Unit u) { return blind && !discovered.contains(u.type.species()); }
    public String displayedSpecies(String name) {
        return discovered(name) ? name : aliases.computeIfAbsent(name, ignored -> code(aliases.size()+1));
    }
    private String species(Unit u) {
        return displayedSpecies(u.type.species());
    }
    private void speciesFields(JsonObject row, Unit u) {
        row.addProperty("species", species(u));
        if (blind && newly.contains(u.type.species())) row.addProperty("newly_discovered", true);
    }
    void discoveryReceipt(Delivered hit, JsonObject row) {
        if (blind && row.has("attacker_species")) row.addProperty("attacker_species", displayedSpecies(hit.species));
        if (blind && newly.contains(hit.species)) {
            row.addProperty("species", hit.species);
            row.addProperty("newly_discovered", true);
        }
    }
    void acknowledge(JsonObject result) {
        if (!blind || newly.isEmpty()) return;
        if (result.has("newly_discovered")) newly.remove(string(result, "species"));
        for (String field : List.of("units", "events", "block_contacts")) {
            if (!result.has(field)) continue;
            for (var raw : result.getAsJsonArray(field)) {
                var row = raw.getAsJsonObject();
                if (row.has("newly_discovered")) newly.remove(string(row, "species"));
            }
        }
    }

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
     * observed means an actual legal sighting, independent of command or economic coverage. A direct seat alone never implies coverage. */
    public void refresh(Collection<Unit> allies, long now, boolean truncated) {
        Map<String, Unit> previous = new HashMap<>(units);
        units.clear();
        regions.clear();
        currentTick = now;
        if (partial != truncated) snapshotRev++;
        partial = truncated;
        for (Unit u : allies) {
            SpeciesClassification type = u.type;
            if (type.multipart() || type.projectile() || type.tier() == UnitTier.UNKNOWN) continue;
            Unit first = units.putIfAbsent(u.ref, u);
            if (first != null && (first.incarnation != u.incarnation || !first.type.equals(type))) {
                partial = true;
                continue;
            }
            if (u.region != null && u.located()) regions.computeIfAbsent(u.ref, k -> new LinkedHashSet<>()).add(u.region);
            if (first != null && (!first.located() && u.located() || !first.observed && u.observed)) units.put(u.ref, u);
        }
        previous.forEach((ref, old) -> {
            Unit unit = units.get(ref);
            if (old.located() && (unit == null || !unit.located() || old.incarnation != unit.incarnation)) snapshotRev++;
            if (unit == null || old.incarnation != unit.incarnation) {
                samples.remove(ref);
                sight.interrupt(ref);
            } else if (!authorized(ref, SEE_THROUGH)) sight.interrupt(ref);
        });
        for (Unit u : units.values()) {
            if (u.observed) recordObservedSpecies(u.type.species());
            if (u.located()) samples.put(u.ref, new Sample(u.x, u.y, u.z, u.hp, u.max, now));
            else if (u.type.tier() == UnitTier.NORMAL) samples.remove(u.ref);
        }
        if (blind) units.values().stream().filter(u -> u.located() || u.online() && u.type.tier() != UnitTier.NORMAL).filter(this::masked)
                .map(u -> u.type.species()).distinct().sorted().forEach(name ->
                        aliases.computeIfAbsent(name, ignored -> code(aliases.size()+1)));
        sight.expire(now);
    }

    public void markPartial() { partial=true; }
    public List<String> eyes() {
        return units.keySet().stream().filter(ref -> authorized(ref, EYE_VIEW)).toList();
    }
    public Map<UnitTier,Long> counts() {
        return units.values().stream().filter(Unit::located).collect(java.util.stream.Collectors.groupingBy(
                u -> u.type.tier(), () -> new EnumMap<>(UnitTier.class), java.util.stream.Collectors.counting()));
    }
    public Optional<Unit> ally(String ref) { return Optional.ofNullable(units.get(ref)); }
    boolean direct(String ref) {
        Unit unit = units.get(ref);
        return directSeats == null ? unit != null && unit.seated()
                : (unit == null || unit.eligible()) && directSeats.test(ref);
    }
    boolean hasSample(String ref) { return units.containsKey(ref) && samples.containsKey(ref); }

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
        if (u == null || !u.located() && (u.type.tier() == UnitTier.NORMAL || !u.online())) return null;
        JsonObject out = new JsonObject();
        out.addProperty("unit_ref", ref);
        if (blind) speciesFields(out, u);
        if (masked(u)) return out;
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
        speciesFields(row, unit);
        row.addProperty("tier", unit.type.tier().wire());
        row.addProperty("direct", direct(unit.ref));
        row.addProperty("elite", unit.elite);
        if (!masked(unit)) row.addProperty("direct_eligible", unit.eligible());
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
            if (!masked(u)) row.add("sensors", sensors);
            rows.add(row);
        }
        JsonObject result = new JsonObject();
        result.add("units", rows);
        return result;
    }

    private static void increment(JsonObject counts, String key) {
        counts.addProperty(key, counts.has(key) ? integer(counts, key) + 1 : 1);
    }

    boolean matchesSample(String ref, String filter) {
        return hasSample(ref) && matchesSpecies(units.get(ref),filter);
    }

    private boolean matchesSpecies(Unit u, String filter) {
        String name = species(u);
        return name.equals(filter) || masked(u) && ("matriarchwill:" + name).equals(filter);
    }

    JsonObject list(JsonObject args, boolean preview) {
        // List identity excludes moving coordinates, HP and the continuously refreshed sample timestamp.
        var current = units.values().stream().filter(Unit::located)
                .map(u -> new Listing(u.ref,u.incarnation,u.type,direct(u.ref),u.elite,u.team,regions(u.ref)))
                .toList();
        if (!listed.equals(current) && (listed.size() != current.size() || !new HashSet<>(listed).containsAll(current))) {
            listed = current;
            snapshotRev++;
        }
        JsonObject filter = args.deepCopy();
        filter.remove("cursor");
        filter.remove("limit");
        int offset = 0;
        if (args.has("cursor")) {
            Cursor page = cursors.get(string(args, "cursor"));
            require(page != null && page.revision == snapshotRev && page.filter.equals(filter)
                    && currentTick >= page.tick && currentTick - page.tick < 200);
            offset = page.offset;
        }
        int limit = args.has("limit") ? integer(args, "limit") : 50;
        require(limit >= 1 && limit <= 50);
        JsonObject result = new JsonObject(), summary = new JsonObject();
        JsonObject tiers = new JsonObject(), species = new JsonObject(), byRegion = new JsonObject();
        JsonArray rows = new JsonArray();
        int total = 0, matched = 0, eligible = 0;
        for (Listing item : listed) {
            Unit u = units.get(item.ref);
            require(u != null && u.incarnation == item.incarnation && authorized(u.ref, SELF_POS));
            total++;
            Set<String> zones = regions.getOrDefault(u.ref, Set.of());
            if (args.has("tier") && !u.type.tier().wire().equals(string(args, "tier"))
                    || args.has("species") && !matchesSpecies(u, string(args, "species"))
                    || args.has("region_ref") && !zones.contains(id(args, "region_ref"))
                    || args.has("direct_only") && flag(args, "direct_only") && !item.direct
                    || args.has("direct_eligible") && (masked(u) || flag(args, "direct_eligible") != u.eligible())) continue;
            increment(tiers, u.type.tier().wire());
            increment(species, species(u));
            for (String region : zones) increment(byRegion, region);
            if (!masked(u) && u.eligible()) eligible++;
            if (matched++ < offset || rows.size() >= limit) continue;
            JsonObject row = identity(u);
            if (!zones.isEmpty()) {
                row.addProperty("region_ref", args.has("region_ref") ? id(args, "region_ref") : zones.iterator().next());
                if (zones.size() > 1) {
                    JsonArray refs = new JsonArray();
                    zones.forEach(refs::add);
                    row.add("region_refs", refs);
                }
            }
            row.addProperty("last_seen_tick", encodeTick(samples.get(u.ref).tick));
            rows.add(row);
        }
        summary.addProperty("total", total);
        summary.addProperty("matched", matched);
        summary.addProperty("direct_eligible_count", eligible);
        summary.addProperty("truncated", partial);
        summary.addProperty("partial", partial);
        summary.addProperty("lower_bound", partial);
        summary.add("by_species", species);
        summary.add("by_tier", tiers);
        summary.add("by_region", byRegion);
        result.add("summary", summary);
        result.add("units", rows);
        if (!preview && matched > (long) offset + limit) {
            String key = Long.toString(UUID.randomUUID().getMostSignificantBits() & Long.MAX_VALUE) + ":" + (offset + limit);
            if (cursors.size() >= 128) cursors.remove(cursors.keySet().iterator().next());
            cursors.put(key,new Cursor(snapshotRev,currentTick,filter,offset+limit));
            result.addProperty("next_cursor",key);
        }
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

    void witnessedContact(String ref, long now, JsonObject raw, ContactFeedbackTracker.Contact contact) {
        Unit u = units.get(ref);
        if (u != null && (u.region == null || contactReceivers.test(u.region)))
            stage(new Event("ev" + ++sequence, "block_contact", ref, u.region, now, raw), contact.valid, contact);
    }

    private void stage(Event e, BooleanSupplier valid) { stage(e, valid, null); }

    private void stage(Event e, BooleanSupplier valid, ContactFeedbackTracker.Contact contact) {
        SensoryChannel channel = channel(e.kind());
        if (channel == null || channel == BLOCK_CONTACT && contact == null || !authorized(e.sourceRef(), channel)) return;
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
                units.get(e.sourceRef()).incarnation, valid, units.get(e.sourceRef()).type.species(), contact));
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
                && (e.nodeRef() == null || e.nodeRef().equals(u.region)
                    || regions.getOrDefault(u.ref, Set.of()).contains(e.nodeRef()));
    }

    private boolean valid(Event e, long incarnation, boolean witnessedContact) {
        if (!witnessedContact) return stillValid(e, incarnation);
        Unit current = units.get(e.sourceRef());
        return (current == null || current.incarnation == incarnation)
                && (e.nodeRef() == null || contactReceivers.test(e.nodeRef()));
    }

    private boolean readable(Delivered d, long now) {
        return d.receivedTick <= now && now < d.expiresTick && valid(d.event, d.incarnation, d.witnessedContact);
    }

    @Override public void tickEnd(long now) {
        currentTick = now;
        domain.endTick();
        inboxes.values().removeIf(queue -> {
            queue.removeIf(d -> now >= d.expiresTick);
            return queue.isEmpty();
        });
        int capacity = Math.min(128, governance.current().mindInboxCapacity());
        List<Pending> pending = List.copyOf(staged);
        staged.clear();
        for (Pending stagedEvent : pending) {
            Pending p = stagedEvent.resolved();
            Event e = p.event;
            if (e.seenTick() > now || !valid(e, p.incarnation, p.witnessedContact()) || !p.valid.getAsBoolean()) continue;
            Deque<Delivered> queue = inboxes.computeIfAbsent(e.nodeRef(), k -> new ArrayDeque<>());
            if (queue.stream().anyMatch(d -> d.event.eventId().equals(e.eventId()))) continue;
            if (capacity < 1 || !offer(p)) {
                gaps.add(e.nodeRef());
                continue;
            }
            while (queue.size() >= capacity) {
                queue.removeFirst();
                gaps.add(e.nodeRef());
            }
            queue.addLast(new Delivered(p, now));
            if (e.kind().equals("damage") && e.payload().has("net_hp_loss") && reading(e.payload(),"net_hp_loss")>0
                    || e.kind().equals("block_contact") || e.kind().equals("enemy"))
                recordObservedSpecies(p.species);
        }
    }

    List<Delivered> select(String mode, JsonObject args, List<String> ids, int limit, long now) {
        long since = args.has("since_tick") ? tick(args, "since_tick") : 0;
        List<Delivered> matches = new ArrayList<>();
        for (Deque<Delivered> queue : inboxes.values()) for (Delivered d : queue) {
            Event e = d.event;
            if (e.seenTick() < since || !readable(d, now)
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

    public record EventIndex(String ref, String source, long seen, boolean read, long receivedTick, long expiresTick) {}
    public List<EventIndex> catalog() { return catalog(currentTick); }
    public List<EventIndex> catalog(long now) {
        List<EventIndex> result = new ArrayList<>();
        for (var inbox : inboxes.values()) for (var d : inbox) {
            Event e = d.event;
            if (readable(d, now)) result.add(new EventIndex(e.eventId(), e.sourceRef(), e.seenTick(), d.read,
                    d.receivedTick, d.expiresTick));
        }
        return result;
    }
    public boolean gap() { return !gaps.isEmpty(); }
    /** Also guard aggregate keys and receipts outside the current page when switching to blind mode. */
    public boolean permitsSpeciesReplay(com.google.gson.JsonElement value) {
        if (!blind || value == null || value.isJsonNull()) return true;
        if (value.isJsonArray()) {
            for (var item : value.getAsJsonArray()) if (!permitsSpeciesReplay(item)) return false;
        } else if (value.isJsonObject()) {
            for (var entry : value.getAsJsonObject().entrySet()) {
                String key = entry.getKey();
                var field = entry.getValue();
                if ("by_species".equals(key)) {
                    if (!field.isJsonObject()) return false;
                    for (String species : field.getAsJsonObject().keySet()) if (!displayable(species)) return false;
                } else if (key.equals("species") || key.endsWith("_species")) {
                    if (!field.isJsonPrimitive() || !displayable(field.getAsString())) return false;
                } else if (!permitsSpeciesReplay(field)) return false;
            }
        }
        return true;
    }
    private boolean displayable(String name) { return "unknown".equals(name) || discovered(name) || aliases.containsValue(name); }
    public boolean mayReplay(ToolContext c, JsonObject result) {
        if (!c.scopes().equals(scopes) || !permitsSpeciesReplay(result)) return false;
        var args = c.request().args();
        return switch (c.request().op()) {
            case "tune_mutation" -> "withdraw".equals(string(args,"action"))
                    || discovered(string(args,"source_species")) && discovered(string(args,"target_species"));
            case "observe_unit" -> {
                String ref = id(args, "unit_ref");
                yield observe(ref) != null && (!masked(units.get(ref)) || result.has("species")
                        && species(units.get(ref)).equals(string(result,"species")) && !result.has("has_eye_view"));
            }
            case "get_units", "query_units" -> {
                var rows = result.getAsJsonArray("units");
                if (rows == null) yield false;
                boolean valid = true;
                for (var raw : rows) {
                    var row = raw.getAsJsonObject();
                    if ("unknown".equals(row.has("status") ? string(row,"status") : "")) continue;
                    String ref = id(row, "unit_ref");
                    if (!authorized(ref, SELF_POS) || masked(units.get(ref)) && (!row.has("species")
                            || !species(units.get(ref)).equals(string(row,"species")))) { valid = false; break; }
                }
                yield valid;
            }
            case "read_intel", "support_mind" -> {
                boolean pulse = c.request().op().equals("support_mind");
                if (pulse && !"observe_pulse".equals(string(args,"ability"))) yield false;
                String mode = pulse ? "region" : string(args, "mode");
                if (mode.equals("mental_domain")) {
                    if (args.has("target_ref")) yield domain.available(c.world(), id(args,"target_ref"));
                    var targets = result.getAsJsonArray("targets");
                    if (targets == null) yield false;
                    boolean allowed = true;
                    for (var raw : targets) if (!domain.available(c.world(), id(raw.getAsJsonObject(),"target_ref")))
                        allowed = false;
                    yield allowed;
                }
                if (mode.equals("see_through")) yield authorized(id(args,"observer_ref"), SEE_THROUGH)
                        && sight.available(c.world(), id(args,"observer_ref"), id(args,"target_ref"), c.nowTick());
                var valid = new HashMap<String,Long>();
                for (var index : catalog(c.nowTick())) valid.put(index.ref(), index.receivedTick());
                var rows = result.getAsJsonArray(mode.equals("block_contacts") ? mode : "events");
                if (rows == null) yield false;
                boolean allowed = true;
                for (var raw : rows) {
                    var row = raw.getAsJsonObject();
                    if (!row.has("received_tick") || !Objects.equals(valid.get(id(row, "event_id")), tick(row,"received_tick")))
                        allowed = false;
                }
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

    /** Local read-only spectator projection of lawful intel inbox, units, discovery and mental domain. */
    public JsonObject spectatorIntel(long now, dev.matriarchwill.api.WorldBridgePort world) {
        JsonObject out = new JsonObject();
        out.addProperty("blind_mode", blind);
        JsonArray disc = new JsonArray();
        discovered.stream().sorted().forEach(disc::add);
        out.add("discovered_species", disc);
        JsonObject aliasMap = new JsonObject();
        aliases.forEach((species, alias) -> aliasMap.addProperty(alias, species));
        out.add("anonymous_aliases", aliasMap);

        List<Delivered> events = new ArrayList<>();
        for (Deque<Delivered> q : inboxes.values()) for (Delivered d : q) {
            if (readable(d, now)) events.add(d);
        }
        events.sort(Comparator.comparingLong((Delivered d) -> d.event.seenTick()).reversed());
        JsonArray inbox = new JsonArray();
        for (Delivered d : events.subList(0, Math.min(events.size(), 80))) {
            Event e = d.event;
            JsonObject row = new JsonObject();
            row.addProperty("event_id", e.eventId());
            row.addProperty("kind", e.kind());
            row.addProperty("source_ref", e.sourceRef());
            if (e.nodeRef() != null) row.addProperty("node_ref", e.nodeRef());
            if (d.species != null) row.addProperty("species", d.species);
            row.addProperty("seen_tick", encodeTick(e.seenTick()));
            row.addProperty("received_tick", encodeTick(d.receivedTick));
            row.addProperty("expires_tick", encodeTick(d.expiresTick));
            row.addProperty("read", d.read);
            row.add("payload", e.payload().deepCopy());
            inbox.add(row);
        }
        out.add("inbox", inbox);

        List<Unit> ordered = new ArrayList<>(units.values());
        ordered.sort(Comparator.comparingInt((Unit u) -> u.direct ? 0 : u.elite ? 1
                : u.type.tier() == UnitTier.CALAMITY ? 2 : u.type.tier() == UnitTier.ORGANOID ? 3
                : u.type.tier() == UnitTier.HYPER || u.type.tier() == UnitTier.SPECIAL ? 4 : 5)
                .thenComparing(Unit::ref));
        JsonArray unitRows = new JsonArray();
        for (Unit u : ordered.subList(0, Math.min(ordered.size(), 200))) {
            JsonObject row = new JsonObject();
            row.addProperty("unit_ref", u.ref);
            row.addProperty("species", u.type.species());
            row.addProperty("tier", u.type.tier().wire());
            if (u.region != null) row.addProperty("region_ref", u.region);
            row.addProperty("direct", u.direct);
            row.addProperty("elite", u.elite);
            if (u.team != null) row.addProperty("team_ref", u.team);
            if (u.order != null) row.addProperty("order_id", u.order);
            row.addProperty("linked", u.linked);
            row.addProperty("observed", u.observed);
            row.addProperty("x", u.x);
            row.addProperty("y", u.y);
            row.addProperty("z", u.z);
            row.addProperty("hp", u.hp);
            row.addProperty("max_hp", u.max);
            unitRows.add(row);
        }
        out.add("units", unitRows);
        out.add("mental_domain", world != null ? domain.spectatorExposed(world, now) : new JsonArray());
        return out;
    }
}
