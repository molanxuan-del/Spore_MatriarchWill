package dev.matriarchwill.tactics;

import com.google.gson.*;
import dev.matriarchwill.api.LegionService;
import dev.matriarchwill.config.GovernanceSnapshot;
import dev.matriarchwill.core.*;
import dev.matriarchwill.fire.BombardmentManager;
import dev.matriarchwill.fire.QueenHeat;
import dev.matriarchwill.registry.*;
import dev.matriarchwill.tactics.FocusTracker.Sighting;
import dev.matriarchwill.tactics.FormationPlanner.*;
import dev.matriarchwill.tactics.MilitaryToolHandlers.Plan;
import java.util.*;
import static dev.matriarchwill.core.Protocol.*;
import static dev.matriarchwill.tactics.MilitaryToolHandlers.*;

/** One server-thread instance per reign. References are opaque, canonical unit aliases. */
public final class LegionManager implements LegionService {
    public record Soldier(String root, UnitTier tier, boolean vigil, Point pos, boolean connected,
                          boolean narrow, boolean rearClear, List<Sighting> witnesses) {
        public Soldier { id(root); witnesses = List.copyOf(witnesses); }
    }
    public record Command(OrderType type, ExpeditionMode expedition, Point point, String visibleTarget,
                          boolean indiscriminate, boolean regroup, boolean hold, String orderId, int revision) {
        public Command(OrderType type,ExpeditionMode expedition,Point point,String target,boolean indiscriminate,
                       boolean regroup,boolean hold) {
            this(type,expedition,point,target,indiscriminate,regroup,hold,null,0);
        }
    }
    public enum Execution { APPLIED, BLOCKED, UNKNOWN }
    public interface Field {
        /** Restrict to owned living units and resolve multipart aliases to their owner. */
        Optional<Soldier> unit(String ref);
        List<String> inArea(Point center, double radius);
        int onlineMinds();
        int towers();
        /** Atomically update B's deduplicated roster. A false result must leave it unchanged. */
        boolean roster(Set<String> enrolled, Set<String> direct, Set<String> retired);
        /** Fixed point quote for the entire union. Do not spend from roster callbacks. */
        default long quotePreparation(Set<String> army,Set<String> direct,GovernanceSnapshot g) { return -1; }
        default boolean rosterFunded(Set<String> army,Set<String> direct,Set<String> retired,long preparationFixed) {
            return preparationFixed == 0 && roster(army,direct,retired);
        }
        default boolean canDeliver(String unit) { return unit(unit).filter(Soldier::connected).isPresent(); }
        /** An existing native flight leg can continue without granting sight, new orders or seats. */
        default boolean continuesLeg(String unit,String order,int revision) { return false; }
        default boolean canTakeover(String unit) { return false; }
        default boolean takeoverFits(String unit,String order,long tick,QueenHeat.Charge cost) { return canTakeover(unit); }
        default boolean postTakeover(String unit,String order,long tick,QueenHeat.Charge charge) { return false; }
        default boolean canExpand(String unit) { return false; }
        /** Execute an authorized expansion once at the site. APPLIED requires a native receipt. */
        default Execution expandAt(String unit,Command command) { return Execution.UNKNOWN; }
        default void clear(String unit,String order,int revision) { clear(unit); }
        long normalPreparationTicks(String unit);
        /** At most one native path request when permitted. Clear stale targets even without path work. */
        Execution issue(String unit, Command command, boolean pathAllowed);
        void clear(String unit);
    }
    public record Team(List<String> members, String leader, Formation formation) {
        public Team {
            members = List.copyOf(members);
            require(members.contains(leader) && members.size() <= 256 && members.size() == Set.copyOf(members).size());
        }
    }
    private record Order(String id, String team, OrderType type, ExpeditionMode mode, Point center, double radius,
                         List<String> focus, List<String> members, Formation shape, boolean indiscriminate,
                         boolean deliveryOnly, boolean takeover, long start, long end, long capE) {
        boolean movement() {
            return !takeover && !deliveryOnly && (type==OrderType.MARCH || type==OrderType.RETREAT
                    || type==OrderType.ATTACK_MOVE);
        }
    }
    private static final class Run {
        final Order order;
        final FocusTracker focus = new FocusTracker();
        final BridgeNarrowingController bridge = new BridgeNarrowingController();
        final Set<String> delivered = new HashSet<>(), applied = new HashSet<>(), observed = new HashSet<>();
        final Set<String> unknown = new HashSet<>(), blocked = new HashSet<>(), removed = new HashSet<>();
        final Set<String> arrived = new HashSet<>();
        String snapshotAlias;
        final Set<String> confirmedDeaths = new HashSet<>(), expanded = new HashSet<>();
        final Map<String,Long> appliedAt = new HashMap<>();
        final Map<String,String> targets = new HashMap<>();
        final Map<String,Point> flightDestinations = new HashMap<>();
        final Map<String,Point> arrivalDestinations = new HashMap<>();
        final QueenHeat control = new QueenHeat();
        long controlledTicks, controlEnergy;
        long remainingCapE() { return order.capE-controlEnergy; }
        double controlHeat;
        long lastObserved = -1;
        void evidence(String unit,String kind,long tick,String target) {
            var row = new JsonObject();
            row.addProperty("order_id",order.id);
            row.addProperty("rev",rev);
            row.addProperty("unit_ref",unit);
            row.addProperty("stage",kind);
            row.addProperty("tick",encodeTick(tick));
            if (target != null) row.addProperty("target_ref",target);
            if (log.size() == 64) log.removeFirst();
            log.addLast(row);
        }
        final Deque<JsonObject> log = new ArrayDeque<>();
        String state = "accepted";
        final int issuedRev = 1;
        int rev = issuedRev;
        boolean stopped;
        Run(Order order) { this.order = order; }
        void state(String next, long tick) {
            if (next.equals(state) && !log.isEmpty()) return;
            state = next;
            var event = new JsonObject();
            event.addProperty("state",state);
            event.addProperty("tick",encodeTick(tick));
            if (log.size() == 64) log.removeFirst();
            log.addLast(event);
        }
    }
    private final Map<String,Team> teams = new LinkedHashMap<>();
    private final Map<String,List<String>> snapshots = new LinkedHashMap<>();
    private final Map<String,String> snapshotAliases = new LinkedHashMap<>();
    private final Map<String,Point> rallies = new LinkedHashMap<>();
    private final Map<String,JsonObject> archived = new LinkedHashMap<>();
    private final Map<String,Run> orders = new LinkedHashMap<>();
    private final Map<String,String> successor = new HashMap<>(), owner = new HashMap<>();
    private final Map<String,Long> ready = new HashMap<>();
    private final Set<String> direct = new LinkedHashSet<>(), elite = new LinkedHashSet<>(),
            standby = new LinkedHashSet<>(), retired = new LinkedHashSet<>();
    private final Field field;
    private final GovernanceProvider governance;
    private final BombardmentManager fire;
    private final List<QueenToolHandler> handlers;
    private final PathWorkBudget budget = new PathWorkBudget();
    private long lastTick = -1;
    private int rotation;
    private java.util.function.Predicate<String> trialOnly=ref -> false;
    private java.util.function.Consumer<String> revokeTrial=ref -> {};
    public void bindTrials(java.util.function.Predicate<String> trial,java.util.function.Consumer<String> revoke) {
        trialOnly=Objects.requireNonNull(trial);
        revokeTrial=Objects.requireNonNull(revoke);
    }
    /** A new local sample cannot retain a pre-existing command as leader or expedition carrier. */
    public void restrictTrial(String ref) {
        if (!trialOnly.test(ref)) return;
        for (var entry:List.copyOf(teams.entrySet())) {
            var team=entry.getValue();
            if (ref.equals(team.leader)) replaceLeader(entry.getKey(),team.members,team.formation);
        }
        for (var run:orders.values()) {
            var o=run.order;
            if (run.stopped || !o.members.contains(ref) || o.type!=OrderType.EXPEDITION
                    && (o.members.size()==1 || !o.members.get(0).equals(ref))) continue;
            run.removed.add(ref);
            if (owner.remove(ref,o.id)) field.clear(ref,o.id,run.issuedRev);
        }
    }
    private void replaceLeader(String name,List<String> members,Formation formation) {
        var next=members.stream().filter(trialOnly.negate()).findFirst();
        if (next.isPresent()) teams.put(name,new Team(members,next.get(),formation));
        else {
            members.forEach(member -> leaveTeam(name,member));
            teams.remove(name);
        }
    }

    public LegionManager(ToolRegistry tools, Field field, GovernanceProvider governance, BombardmentManager fire) {
        this.field = field;
        this.governance = governance;
        this.fire = fire;
        var list = new ArrayList<QueenToolHandler>();
        for (String op : List.of("manage_direct","manage_force","order_force","order_status")) {
            list.add(new MilitaryToolHandlers(tools,op) {
                @Override protected Plan plan(ToolContext c, JsonObject a) {
                    return switch (op()) {
                        case "manage_direct" -> direct(c,a);
                        case "manage_force" -> force(c,a);
                        case "order_force" -> command(c,a);
                        case "order_status" -> status(c,a);
                        default -> throw invalid();
                    };
                }
            });
        }
        handlers = List.copyOf(list);
    }
    @Override public List<QueenToolHandler> handlers() { return handlers; }
    @Override public boolean isDirect(String ref) { return direct.contains(ref); }
    @Override public boolean isElite(String ref) { return elite.contains(ref); }
    @Override public List<String> frozenMembers(String order) {
        return orders.containsKey(order) ? orders.get(order).order.members : List.of();
    }
    public List<String> expand(String ref) { return teams.containsKey(ref) ? teams.get(ref).members : List.of(ref); }
    public Optional<Point> rally(String ref) { return Optional.ofNullable(rallies.get(ref)); }
    public void beginPaths(long now) {
        var g = governance.current();
        budget.begin(now, g.maxPathOpsPerTick(), g);
    }
    public JsonArray teamPanel() {
        var rows = new JsonArray();
        teams.forEach((ref,team) -> {
            var row = new JsonObject();
            row.addProperty("team_ref",ref);
            row.addProperty("frozen_members",team.members.size());
            row.addProperty("state","team");
            rows.add(row);
        });
        snapshots.forEach((key,members) -> {
            var row = new JsonObject();
            String alias = snapshotAliases.get(key);
            row.addProperty("snapshot_id",alias);
            row.addProperty("state","snapshot");
            row.addProperty("frozen_members",members.size());
            rows.add(row);
        });
        return rows;
    }
    public JsonArray orderPanel() {
        var rows = new JsonArray();
        for (Run r : orders.values()) {
            if (r.stopped && rows.size() >= 64) continue;
            var row = new JsonObject();
            row.addProperty("order_id",r.order.id);
            row.addProperty("order_type",r.order.type.wire());
            row.addProperty("tick",encodeTick(r.order.start));
            row.addProperty("accepted_count",r.order.members.size());
            row.addProperty("delivered_count",r.delivered.size());
            row.addProperty("applied_count",r.applied.size());
            row.addProperty("observed_count",r.observed.size());
            row.addProperty("unknown_count",r.unknown.size());
            row.addProperty("state",r.state);
            if (r.snapshotAlias!=null) row.addProperty("snapshot_id",r.snapshotAlias);
            row.addProperty("blocked_count",r.blocked.size());
            row.addProperty("arrived_count",r.arrived.size());
            rows.add(row);
        }
        return rows;
    }
    public boolean pathPermit(long now) { return budget.take(now); }

    private int cap(GovernanceSnapshot g) {
        return g.directSlots(field.onlineMinds(),field.towers());
    }
    private Plan direct(ToolContext c, JsonObject a) {
        String op = string(a,"action");
        var g = c.governance();
        int slots = cap(g);
        if (op.equals("list")) return new Plan(0,0,t -> seats(null,slots));
        String requested = id(a,"unit_ref");
        var unit = field.unit(requested);
        String ref = unit.map(Soldier::root).orElse(requested);
        boolean occupied = direct.contains(ref), marked = elite.contains(ref);
        if (!op.equals("release_direct") && !op.equals("unmark_elite"))
            check(unit.isPresent() && unit.get().connected && unit.get().tier != UnitTier.UNKNOWN
                    && (unit.get().vigil || unit.get().tier != UnitTier.ORGANOID), PublicError.NOT_AVAILABLE);
        boolean exempt = unit.map(Soldier::vigil).orElse(false);
        boolean assign = op.equals("assign_direct") && !exempt;
        long cost = switch (op) {
            case "assign_direct" -> {
                check(!assign || occupied || direct.size() < slots,PublicError.CAPABILITY_UNAVAILABLE);
                yield assign && !occupied ? g.costDirectAssignE() : 0;
            }
            case "release_direct" -> 0;
            case "mark_elite","unmark_elite" -> marked == op.equals("mark_elite") ? 0 : g.costEliteMarkE();
            default -> throw invalid();
        };
        var seats = new LinkedHashSet<>(direct);
        if (assign) seats.add(ref); else seats.remove(ref);
        boolean changed = op.endsWith("_direct") && assign != occupied;
        long prep = changed ? prepQuote(standby,seats,c) : 0;
        return Plan.roster(prep,cost,t -> {
            if (changed) {
                updateRoster(standby,seats,Set.of(),c,prep);
            } else if (op.equals("mark_elite")) elite.add(ref);
            else if (op.equals("unmark_elite")) elite.remove(ref);
            var out = seats(ref,slots);
            out.addProperty("exempt",exempt);
            return out;
        });
    }
    private JsonObject seats(String ref, int slots) {
        var out = new JsonObject();
        out.addProperty("direct_used",direct.size());
        out.addProperty("direct_cap",slots);
        if (ref != null) {
            out.addProperty("unit_ref",ref);
            out.addProperty("direct",direct.contains(ref));
            out.addProperty("elite",elite.contains(ref));
        } else {
            out.add("direct_refs",strings(direct));
            out.add("elite_refs",strings(elite));
        }
        return out;
    }
    private long prepQuote(Set<String> army,Set<String> seats,ToolContext c) {
        long amount = field.quotePreparation(Set.copyOf(army),Set.copyOf(seats),c.governance());
        if (amount < 0 && Collections.disjoint(army,retired) && Collections.disjoint(seats,retired)) return 0;
        check(amount >= 0,PublicError.CAPABILITY_UNAVAILABLE);
        return amount;
    }
    private void updateRoster(Collection<String> army, Collection<String> seats, Set<String> leaving, ToolContext c,long fee) {
        Set<String> next = new LinkedHashSet<>(army), assigned = new LinkedHashSet<>(seats);
        Set<String> all = new LinkedHashSet<>(next);
        all.addAll(assigned);
        Map<String,Long> prep = new HashMap<>();
        for (String ref : all) if (retired.contains(ref))
            prep.put(ref,Math.addExact(c.nowTick(),(long)Math.ceil(field.normalPreparationTicks(ref)
                    * c.governance().reenlistPrepRatio())));
        check(field.rosterFunded(Set.copyOf(next),Set.copyOf(assigned),leaving,fee),PublicError.BUDGET_LIMIT);
        standby.clear();
        standby.addAll(next);
        for (var ref:direct) if (!assigned.contains(ref)) revokeTrial.accept(ref);
        for (var ref:assigned) if (!direct.contains(ref)) revokeTrial.accept(ref);
        direct.clear();
        direct.addAll(assigned);
        retired.removeAll(all);
        retired.addAll(leaving);
        leaving.forEach(ready::remove);
        ready.putAll(prep);
    }
    private long rate(GovernanceSnapshot g) {
        Set<String> all = new HashSet<>(standby);
        all.addAll(direct);
        long total = GovernanceSnapshot.toFixed(g.upkeepDirectAddon()) * direct.size();
        for (String ref : all) total += GovernanceSnapshot.toFixed(switch (field.unit(ref).map(Soldier::tier).orElse(UnitTier.UNKNOWN)) {
            case NORMAL -> g.upkeepNormal();
            case EVOLVED,SPECIAL -> g.upkeepEvolved();
            case HYPER -> g.upkeepHyper();
            case CALAMITY -> g.upkeepCalamity();
            default -> 0;
        });
        return total;
    }
    private List<String> select(Collection<String> refs, JsonArray rejected) {
        var accepted = new LinkedHashSet<String>();
        for (String ref : refs) {
            var s = field.unit(id(ref)).orElse(null);
            if (s != null && s.connected && !s.vigil && s.tier != UnitTier.ORGANOID && s.tier != UnitTier.UNKNOWN) accepted.add(s.root);
            else {
                var r = new JsonObject();
                r.addProperty("unit_ref",ref);
                r.addProperty("reason","not_available");
                rejected.add(r);
            }
        }
        check(!accepted.isEmpty(),PublicError.NOT_AVAILABLE);
        require(accepted.size() <= 256);
        return List.copyOf(accepted);
    }

    private Plan force(ToolContext c, JsonObject a) {
        var g = c.governance();
        String op = string(a,"action"), request = c.request().requestId();
        var out = new JsonObject();
        var rejected = new JsonArray();
        out.add("rejected",rejected);
        if (op.equals("set_rally") || op.equals("remove_rally")) {
            String ref = a.has("rally_ref") ? id(a,"rally_ref") : request;
            Point pos = op.equals("set_rally") ? Point.parse(object(a,"pos")) : null;
            check(pos != null || rallies.containsKey(ref),PublicError.NOT_AVAILABLE);
            return new Plan(0,pos == null ? 0 : g.costRallyE(),t -> {
                if (pos == null) rallies.remove(ref); else rallies.put(ref,pos);
                out.addProperty("rally_ref",ref);
                return out;
            });
        }
        String name = a.has("team_ref") ? id(a,"team_ref") : request;
        Team old = teams.get(name);
        if (op.equals("disband_team")) {
            check(old != null,PublicError.NOT_AVAILABLE);
            return new Plan(0,0,t -> {
                old.members.forEach(unit -> leaveTeam(name,unit));
                teams.remove(name);
                out.addProperty("team_ref",name);
                out.add("member_refs",strings(old.members));
                return out;
            });
        }
        if (op.equals("retire_units")) {
            Set<String> refs = new LinkedHashSet<>();
            for (String ref : refs(a,"unit_refs")) {
                String root = field.unit(ref).map(Soldier::root).orElse(ref);
                if (direct.contains(root) || standby.contains(root)) refs.add(root);
            }
            check(!refs.isEmpty(),PublicError.NOT_AVAILABLE);
            return new Plan(0,0,t -> {
                long prior = rate(g);
                var army = new HashSet<>(standby);
                var seats = new HashSet<>(direct);
                army.removeAll(refs);
                seats.removeAll(refs);
                updateRoster(army,seats,Set.copyOf(refs),c,0);
                detach(refs);
                refs.forEach(this::clear);
                out.add("member_refs",strings(refs));
                out.addProperty("upkeep_delta_b_per_min",Long.toString(rate(g) - prior));
                return out;
            });
        }
        require(Set.of("select_snapshot","create_team","update_team").contains(op));
        require(!(a.has("unit_refs") && a.has("area")));
        List<String> members;
        if (a.has("area")) {
            var area = object(a,"area");
            var center = Point.parse(object(area,"center"));
            double radius = reading(area,"radius");
            require(radius > 0);
            members = select(field.inArea(center,radius),rejected);
        } else if (a.has("unit_refs")) members = select(refs(a,"unit_refs"),rejected);
        else {
            require(op.equals("update_team") && old != null);
            members = select(old.members,rejected);
        }
        out.add("member_refs",strings(members));
        if (op.equals("select_snapshot")) {
            check(!snapshots.containsKey(request),PublicError.STALE_ORDER);
            return new Plan(0,0,t -> {
                snapshots.put(request,members);
                snapshotAliases.put(request,"s"+snapshots.size());
                out.addProperty("snapshot_id",request);
                return out;
            });
        }
        check(op.equals("create_team") == (old == null),PublicError.STALE_ORDER);
        String leader = a.has("leader_ref") ? id(a,"leader_ref") : old != null && members.contains(old.leader)
                && !trialOnly.test(old.leader) ? old.leader : members.stream().filter(trialOnly.negate()).findFirst().orElse(null);
        check(leader!=null && !trialOnly.test(leader),PublicError.NOT_AVAILABLE);
        Formation shape = a.has("formation") ? Formation.valueOf(string(a,"formation").toUpperCase(Locale.ROOT))
                : old == null ? Formation.LINE : old.formation;
        Team team = new Team(members,leader,shape);
        var army = new LinkedHashSet<>(standby);
        army.addAll(members);
        long prep = prepQuote(army,direct,c);
        return Plan.roster(prep,g.costOrganizeForceE(),t -> {
            long prior = rate(g);
            updateRoster(army,direct,Set.of(),c,prep);
            if (old != null) old.members.stream().filter(u -> !members.contains(u)).forEach(u -> leaveTeam(name,u));
            teams.remove(name);
            detach(Set.copyOf(members));
            teams.put(name,team);
            out.addProperty("team_ref",name);
            out.addProperty("leader_ref",leader);
            out.addProperty("formation",shape.name().toLowerCase(Locale.ROOT));
            out.addProperty("upkeep_delta_b_per_min",Long.toString(rate(g) - prior));
            return out;
        });
    }
    private void leaveTeam(String team,String unit) {
        for (var r : orders.values()) {
            if (r.stopped || !team.equals(r.order.team) || !r.order.members.contains(unit)) continue;
            r.removed.add(unit);
            if (owner.remove(unit,r.order.id)) field.clear(unit,r.order.id,r.rev);
        }
    }
    private void detach(Set<String> members) {
        for (String name : List.copyOf(teams.keySet())) {
            Team old = teams.get(name);
            old.members.stream().filter(members::contains).forEach(unit -> leaveTeam(name,unit));
            var left = old.members.stream().filter(s -> !members.contains(s)).toList();
            if (left.isEmpty()) teams.remove(name);
            else if (left.size()!=old.members.size()) {
                if (left.contains(old.leader) && !trialOnly.test(old.leader)) teams.put(name,new Team(left,old.leader,old.formation));
                else replaceLeader(name,left,old.formation);
            }
        }
    }

    private Plan command(ToolContext c, JsonObject a) {
        String key = order(c);
        check(!orders.containsKey(key) && !archived.containsKey(key) && !fire.contains(key),PublicError.STALE_ORDER);
        var scope = object(a,"scope");
        require(scope.size() == 1);
        String team = scope.has("team_ref") ? id(scope,"team_ref") : null;
        Team group = teams.get(team);
        var rejected = new JsonArray();
        List<String> requested;
        if (team != null) {
            check(group != null,PublicError.NOT_AVAILABLE);
            var list = new ArrayList<>(group.members);
            list.remove(group.leader);
            list.add(0,group.leader);
            requested = list;
        } else if (scope.has("snapshot_id")) {
            requested = snapshots.get(id(scope,"snapshot_id"));
            check(requested != null,PublicError.NOT_AVAILABLE);
        } else requested = refs(scope,"unit_refs");
        var type = OrderType.valueOf(string(a,"order_type").toUpperCase(Locale.ROOT));
        var members = select(requested,rejected).stream().filter(unit -> {
            if (field.canDeliver(unit) && (type!=OrderType.EXPEDITION || !trialOnly.test(unit))) return true;
            var row = new JsonObject();
            row.addProperty("unit_ref",unit);
            row.addProperty("reason","not_available");
            rejected.add(row);
            return false;
        }).toList();
        check(!members.isEmpty(),PublicError.NOT_AVAILABLE);
        if (members.size()>1) check(members.stream().anyMatch(trialOnly.negate()),PublicError.NOT_AVAILABLE);
        require((type == OrderType.EXPEDITION) == a.has("expedition_mode"));
        var mode = type == OrderType.EXPEDITION ? ExpeditionMode.valueOf(string(a,"expedition_mode").toUpperCase(Locale.ROOT)) : null;
        List<String> focus = type == OrderType.FOCUS_TARGETS ? refs(a,"focus_target_refs") : List.of();
        Point center;
        double radius = 24;
        if (a.has("destination")) {
            var d = object(a,"destination");
            require(d.has("pos") != d.has("rally_ref"));
            center = d.has("pos") ? Point.parse(object(d,"pos")) : rallies.get(id(d,"rally_ref"));
            if (d.has("area_radius")) radius = reading(d,"area_radius");
        } else {
            require(type == OrderType.GUARD || type == OrderType.FOCUS_TARGETS);
            center = field.unit(members.get(0)).map(Soldier::pos).orElse(null);
        }
        check(center != null,PublicError.NOT_AVAILABLE);
        require(radius > 0 && Double.isFinite(radius));
        boolean only = a.has("delivery_mode") && string(a,"delivery_mode").equals("deliver_only");
        boolean indiscriminate = a.has("indiscriminate") && flag(a,"indiscriminate");
        boolean takeover = a.has("takeover_ticks") || c.request().startTick()!=null && !only && requested.size()==1;
        long first = start(c), deadline = end(c);
        if (takeover) {
            require(!only && requested.size()==1 && members.size()==1);
            if (a.has("takeover_ticks")) require(scope.has("unit_refs"));
            if (a.has("takeover_ticks")) {
                int ticks = integer(a,"takeover_ticks");
                require(ticks >= 1 && ticks <= 1200);
                deadline = Math.min(deadline,Math.addExact(first,ticks));
            }
            require(deadline-first <= 1200);
            check(field.canTakeover(members.get(0)),PublicError.CAPABILITY_UNAVAILABLE);
            check(new QueenHeat().fitsCap(c.request().capE(),c.governance()),PublicError.BUDGET_LIMIT);
        }
        if (!only && mode == ExpeditionMode.EXPAND)
            check(members.stream().anyMatch(field::canExpand),PublicError.CAPABILITY_UNAVAILABLE);
        var o = new Order(key,team,type,mode,center,radius,focus,members,group == null ? Formation.LINE : group.formation,
                indiscriminate,only,takeover,first,deadline,takeover ? c.request().capE() : 0);
        long e = only || takeover ? 0 : members.size() == 1 ? c.governance().costOrderUnitE() : c.governance().costOrderLegionE();
        var next = new LinkedHashSet<>(standby);
        next.addAll(members);
        long prep = only ? 0 : prepQuote(next,direct,c);
        return Plan.roster(prep,e,t -> {
            check(members.stream().allMatch(field::canDeliver),PublicError.NOT_AVAILABLE);
            if (!only) updateRoster(next,direct,Set.of(),c,prep);
            Run r = new Run(o);
            if (scope.has("snapshot_id")) r.snapshotAlias=snapshotAliases.get(id(scope,"snapshot_id"));
            orders.put(key,r);
            r.state("accepted",c.nowTick());
            // Delivery is insertion into a connected member's frozen command list, not path execution.
            for (String unit : members) {
                r.delivered.add(unit);
                r.evidence(unit,"delivered",c.nowTick(),null);
            }
            var out = summary(r,false);
            out.addProperty("frozen_members",members.size());
            out.addProperty("accepted_count",members.size());
            out.add("rejected",rejected);
            return out;
        });
    }

    private String resolve(String ref) {
        while (successor.containsKey(ref)) ref = successor.get(ref);
        return ref;
    }
    /** Use for a proven disconnect between END phases. A continuing flight is not a disconnect. */
    public void disconnected(String unit) {
        revokeTrial.accept(id(unit));
        retireOrders(unit);
    }
    /** No outstanding order follows the successor. Other members retain their original orders. */
    public void retireOrders(String unit) {
        clear(id(unit));
        fire.retire(unit);
    }

    public void lost(String ref) { lost(ref,true); }
    public void lost(String ref,boolean witnessed) {
        // This entry is for server-confirmed death only. Unload/disconnect never calls it.
        Run active = orders.get(owner.get(ref));
        if (witnessed && active != null && active.applied.contains(ref)) active.confirmedDeaths.add(ref);
        retireMember(ref);
    }
    public boolean holdsIdentity(String ref) {
        return direct.contains(ref) || elite.contains(ref) || standby.contains(ref) || retired.contains(ref)
                || owner.containsKey(ref) || ready.containsKey(ref) || successor.containsKey(ref);
    }
    /** Internal terminal accounting for confirmed death and native salvage, independent of reporting. */
    public void retireMember(String ref) {
        revokeTrial.accept(ref);
        retireOrders(ref);
        if (!(standby.contains(ref) || direct.contains(ref) || elite.contains(ref))) return;
        var army = new LinkedHashSet<>(standby);
        var seats = new LinkedHashSet<>(direct);
        army.remove(ref);
        seats.remove(ref);
        if (!field.roster(army, seats, Set.of())) return;
        standby.remove(ref);
        direct.remove(ref);
        elite.remove(ref);
        ready.remove(ref);
        detach(Set.of(ref));
    }

    public void stopAll(long tick) {
        for (var r : orders.values()) if (!r.stopped) stop(r, "cancelled", tick);
        for (var key : fire.ids()) fire.cancel(key, tick);
    }

    public Optional<String> teamOf(String ref) {
        return teams.entrySet().stream().filter(e -> e.getValue().members.contains(ref)).map(Map.Entry::getKey).findFirst();
    }
    public String orderOf(String ref) { return owner.get(ref); }
    public int revisionOf(String ref) {
        var order=orders.get(owner.get(ref));
        return order==null ? 0 : order.rev;
    }
    public long orderDeadline(String ref) {
        var run=orders.get(owner.get(ref));
        return run==null ? Long.MAX_VALUE : run.stopped ? 0 : run.order.end;
    }
    public Map<String,Point> rallies() { return Map.copyOf(rallies); }
    public OptionalDouble confirmedLossRatio(String unit) {
        Run r = orders.get(owner.get(unit));
        return r == null || r.order.members.isEmpty() ? OptionalDouble.empty()
                : OptionalDouble.of(r.confirmedDeaths.size() / (double) r.order.members.size());
    }
    public boolean focused(String unit, String target) {
        Run run = orders.get(owner.get(unit));
        return run != null && run.order.focus.contains(target);
    }
    public boolean outsideZone(String unit, Point target) {
        Run run = orders.get(owner.get(unit));
        return run != null && run.order.center.distance(target) > run.order.radius;
    }
    public boolean takeover(String unit) {
        var run = orders.get(owner.get(unit));
        return run != null && !run.stopped && run.order.takeover;
    }
    /** Never grant a new target, follow a moving leader, or continue a takeover above coverage. */
    public boolean mayContinueFlight(String unit,String order,int revision) {
        var run=orders.get(order);
        return run!=null && !run.stopped && run.rev==revision && run.order.movement()
                && order.equals(owner.get(unit)) && !run.removed.contains(unit)
                && run.flightDestinations.containsKey(unit);
    }
    public boolean observing(String unit) {
        Run run = orders.get(owner.get(unit));
        return run != null && !run.stopped && run.order.mode == ExpeditionMode.SCOUT;
    }
    public JsonArray reports() {
        var rows = new JsonArray();
        archived.values().forEach(row -> rows.add(row.deepCopy()));
        for (Run r : orders.values()) {
            var row = summary(r, true);
            row.addProperty("order_type", r.order.type.name().toLowerCase(Locale.ROOT));
            rows.add(row);
        }
        return rows;
    }

    public void restoreReports(JsonArray reports) {
        for (var raw : reports) {
            var row = raw.getAsJsonObject().deepCopy();
            if (!Set.of("expired","cancelled","superseded").contains(string(row,"state"))) row.addProperty("state","stopped");
            require(archived.putIfAbsent(id(row,"order_id"), row) == null);
        }
    }

    private void clear(String unit) {
        String previous = owner.remove(unit);
        if (previous != null) {
            orders.get(previous).removed.add(unit);
            field.clear(unit,previous,orders.get(previous).rev);
        }
        for (Run r : orders.values()) if (!r.stopped)
            for (String member : r.order.members) if (unit.equals(resolve(member))) r.removed.add(member);
    }
    private void stop(Run r, String state, long now) {
        r.stopped = true;
        r.state(state,now);
        for (String ref : r.order.members) {
            String unit = resolve(ref);
            if (owner.remove(unit,r.order.id)) field.clear(unit,r.order.id,r.issuedRev);
        }
    }

    @Override public void tickEnd(long now, int maxPathOps) {
        if (now <= lastTick) return;
        lastTick = now;
        fire.tickEnd(now);
        var g = governance.current();
        budget.begin(now,maxPathOps,g);
        List<Runnable> work = new ArrayList<>();
        for (Run r : orders.values()) {
            var o = r.order;
            if (r.stopped) continue;
            if (now < o.start) {
                for (String member:o.members) if (!field.canDeliver(member)) r.removed.add(member);
                continue;
            }
            if (now >= o.end) { stop(r,"expired",now); continue; }
            if (o.takeover && !r.control.fitsCap(r.remainingCapE(),g)) {
                stop(r,"stopped",now);
                continue;
            }
            var live = new LinkedHashMap<String,Soldier>();
            r.unknown.clear();
            r.blocked.clear();
            for (String member : o.members) {
                String ref = resolve(member);
                if (r.removed.contains(ref) || r.removed.contains(member)) continue;
                Soldier s = field.unit(ref).orElse(null);
                boolean continuing=s!=null && !s.connected && mayContinueFlight(ref,o.id,r.issuedRev)
                        && field.continuesLeg(ref,o.id,r.issuedRev);
                if (s==null || !s.connected && !continuing || o.type==OrderType.EXPEDITION && trialOnly.test(ref)) {
                    r.unknown.add(ref);
                    r.removed.add(member);
                    if (owner.remove(ref,o.id)) field.clear(ref,o.id,r.issuedRev);
                    continue;
                }
                if (!o.deliveryOnly) {
                    String previous = owner.put(ref,o.id);
                    if (previous != null && !previous.equals(o.id)) {
                        orders.get(previous).removed.add(ref);
                        field.clear(ref,previous,orders.get(previous).rev);
                    }
                }
                if (now < ready.getOrDefault(ref,0L)) {
                    r.unknown.add(ref);
                    if (!o.deliveryOnly) field.clear(ref,o.id,r.rev);
                    continue;
                }
                live.put(ref,s);
                r.delivered.add(ref);
            }
            if (o.deliveryOnly || live.isEmpty()) continue;
            var leader = live.values().stream().filter(s -> !trialOnly.test(s.root)).findFirst()
                    .orElse(o.members.size()==1 && o.type!=OrderType.EXPEDITION ? live.values().iterator().next() : null);
            if (leader==null) {
                for (var ref:live.keySet()) {
                    r.unknown.add(ref);
                    if (owner.remove(ref,o.id)) field.clear(ref,o.id,r.issuedRev);
                }
                continue;
            }
            var formation = r.bridge.update(o.shape,live.values(),o.center,r.unknown.isEmpty());
            var sightings = live.values().stream().flatMap(u -> u.witnesses.stream()).toList();
            var aim = r.focus.update(o.focus,sightings,o.center,o.radius,o.indiscriminate);
            int index = 0;
            var formationOrder=new ArrayList<>(live.values());
            formationOrder.remove(leader);
            formationOrder.add(0,leader);
            for (var s : formationOrder) {
                int slot = index++;
                work.add(() -> {
                    if (r.stopped || !o.id.equals(owner.get(s.root))) return;
                    Point prior=r.flightDestinations.get(s.root);
                    Command cmd = s.connected ? directive(o,s,leader,formation,slot,aim.orElse(null),now,r.issuedRev)
                            : new Command(o.type,o.mode,prior,null,false,false,s.pos.distance(prior)<1.5,o.id,r.issuedRev);
                    if (o.takeover && (!field.canDeliver(s.root) || !r.control.fitsCap(r.remainingCapE(),g))) {
                        stop(r,"stopped",now);
                        return;
                    }
                    boolean permit = !cmd.hold && pathPermit(now);
                    if (!cmd.hold && !permit || o.takeover && !field.takeoverFits(s.root,o.id,now,r.control.preview(g))) {
                        if (o.takeover) field.clear(s.root,o.id,r.rev);
                        r.unknown.add(s.root);
                        return;
                    }
                    boolean expansion = o.mode == ExpeditionMode.EXPAND && s.pos.distance(o.center) <= o.radius
                            && field.canExpand(s.root);
                    if (expansion && r.expanded.contains(s.root)) return;
                    // Hold releases the owned flight path. Verify its last authorized slot while it still exists.
                    boolean reached=prior!=null && s.pos.distance(prior)<1.5 && !cmd.regroup && cmd.visibleTarget==null;
                    if (!s.connected && cmd.hold && reached && mayContinueFlight(s.root,o.id,r.issuedRev)
                            && field.continuesLeg(s.root,o.id,r.issuedRev))
                        recordObservation(r,s.root,"arrived",null,now);
                    Execution result = expansion ? field.expandAt(s.root,cmd) : field.issue(s.root,cmd,permit);
                    if (o.takeover && result != Execution.APPLIED) field.clear(s.root,o.id,r.rev);
                    if (result == Execution.BLOCKED) r.blocked.add(s.root);
                    else if (result == Execution.APPLIED) {
                        if (o.takeover) {
                            var charge = r.control.takeover(now,true,g,
                                    cost -> cost.energy()<=r.remainingCapE() && field.postTakeover(s.root,o.id,now,cost));
                            if (charge == null) {
                                field.clear(s.root,o.id,r.rev);
                                r.unknown.add(s.root);
                                return;
                            }
                            r.controlledTicks++;
                            r.controlEnergy += charge.energy();
                            r.controlHeat += charge.heat();
                        }
                        if (r.applied.add(s.root)) r.evidence(s.root,cmd.hold ? "holding" : "departed",now,null);
                        r.appliedAt.put(s.root,now);
                        r.targets.put(s.root,cmd.visibleTarget);
                        if (!cmd.regroup && cmd.visibleTarget==null)
                            r.arrivalDestinations.put(s.root,reached ? prior : cmd.point);
                        else r.arrivalDestinations.remove(s.root);
                        if (o.movement() && cmd.visibleTarget==null && !cmd.hold && !cmd.regroup)
                            r.flightDestinations.put(s.root,cmd.point);
                        else r.flightDestinations.remove(s.root);
                        if (expansion && r.expanded.add(s.root)) r.evidence(s.root,"expanded",now,null);
                        r.blocked.remove(s.root);
                    } else if (permit || cmd.hold) r.unknown.add(s.root);
                });
            }
        }
        for (int i = 0; i < work.size(); i++) work.get((rotation + i) % work.size()).run();
        if (!work.isEmpty()) rotation = (rotation + Math.max(1,Math.min(maxPathOps,g.maxPathOpsPerTick()))) % work.size();
        for (var r : orders.values()) {
            if (r.stopped || now < r.order.start) continue;
            if (r.order.members.stream().allMatch(m -> r.removed.contains(m) || r.removed.contains(resolve(m)))) {
                stop(r,"superseded",now);
                continue;
            }
            r.state(!r.blocked.isEmpty() ? "blocked" : !r.unknown.isEmpty() ? "unknown"
                    : r.lastObserved == now ? "observed" : !r.applied.isEmpty() ? "applied"
                    : !r.delivered.isEmpty() ? "delivered" : "accepted",now);
        }
    }

    private Command directive(Order o, Soldier s, Soldier leader, Formation formation, int slot,
                              FocusTracker.Aim aim, long now,int revision) {
        boolean regroup = s.pos.distance(leader.pos) > Math.max(16,o.radius) && formation != Formation.COLUMN;
        Point goal = FormationPlanner.slot(leader.pos,o.center,formation,slot,o.radius);
        String target = null;
        boolean outside = s.pos.distance(o.center) > o.radius;
        boolean engage = switch (o.type) {
            case ATTACK_AREA, GUARD -> !outside;
            case ATTACK_MOVE -> true;
            case EXPEDITION -> o.mode == ExpeditionMode.ASSAULT;
            default -> false;
        };
        if (regroup && o.type != OrderType.FOCUS_TARGETS) goal = leader.pos;
        else if (o.type == OrderType.FOCUS_TARGETS) {
            goal = aim == null ? o.center : aim.point();
            target = aim == null ? null : aim.visibleRef();
        } else if (engage) {
            Sighting enemy = s.witnesses.stream().filter(w -> w.targetable(o.indiscriminate)
                    && (o.type == OrderType.ATTACK_MOVE || o.type == OrderType.EXPEDITION || w.pos().distance(o.center) <= o.radius))
                    .min(Comparator.comparingDouble(w -> s.pos.distance(w.pos()))).orElse(null);
            if (enemy != null) { goal = enemy.pos(); target = enemy.ref(); }
            else if (o.type == OrderType.ATTACK_AREA && formation != Formation.COLUMN)
                goal = FormationPlanner.search(o.center,slot,(now - o.start) / 80,o.radius);
        }
        return new Command(o.type,o.mode,goal,target,o.indiscriminate,regroup,target == null && s.pos.distance(goal) < 1.5,o.id,revision);
    }

    public void cancel(String id, long tick) {
        Run r = orders.get(id);
        if (r != null && !r.stopped) stop(r,tick >= r.order.end ? "expired" : "cancelled",tick);
    }

    /** Legacy unversioned deliveries cannot prove an order outcome. */
    public void observed(String order,String unit,long tick) {
        observed(order,0,unit,null,null,tick);
    }
    public boolean observed(String order,int revision,String unit,String kind,String target,long tick) {
        var r = orders.get(order);
        if (r == null || r.stopped || r.rev!=revision || !order.equals(owner.get(unit)) || kind == null
                || tick < r.order.start || tick >= r.order.end || tick > lastTick
                || !Objects.equals(r.appliedAt.get(unit),tick) || r.removed.contains(unit)) return false;
        var source = field.unit(unit).filter(Soldier::connected).orElse(null);
        if (source == null) return false;
        boolean accepted = switch (kind) {
            case "entered_area" -> target == null && source.pos.distance(r.order.center) <= r.order.radius;
            case "arrived" -> target == null && r.arrivalDestinations.containsKey(unit)
                    && source.pos.distance(r.arrivalDestinations.get(unit)) < 1.5;
            case "retreated" -> target == null && r.order.type == OrderType.RETREAT
                    && source.pos.distance(r.order.center) <= r.order.radius;
            case "engaged","target_hit","target_killed" -> target != null && target.equals(r.targets.get(unit));
            case "expanded" -> target == null && r.expanded.contains(unit);
            default -> false;
        };
        if (!accepted) return false;
        recordObservation(r,unit,kind,target,tick);
        return true;
    }

    private void recordObservation(Run r,String unit,String kind,String target,long tick) {
        if (kind.equals("arrived") && !r.arrived.add(unit)) return;
        r.observed.add(unit);
        r.lastObserved = tick;
        r.evidence(unit,kind,tick,target);
        r.state("observed",tick);
    }

    private JsonObject summary(Run r, boolean log) {
        var out = new JsonObject();
        out.addProperty("order_id",r.order.id);
        out.addProperty("rev",r.rev);
        out.addProperty("state",r.state);
        out.addProperty("accepted",true);
        if (!r.delivered.isEmpty()) out.addProperty("delivered",true);
        if (!r.applied.isEmpty()) out.addProperty("applied",true);
        if (!r.observed.isEmpty()) out.addProperty("observed",true);
        out.addProperty("indiscriminate",r.order.indiscriminate);
        out.addProperty("start_tick",encodeTick(r.order.start));
        out.addProperty("end_tick",encodeTick(r.order.end));
        if (r.order.mode == ExpeditionMode.EXPAND) out.add("expanded_refs",strings(r.expanded));
        if (r.order.takeover) {
            out.addProperty("takeover_ticks",r.order.end-r.order.start);
            out.addProperty("controlled_ticks",r.controlledTicks);
            out.addProperty("cap_e",encodeFixed(r.order.capE));
            out.addProperty("remaining_cap_e",encodeFixed(r.remainingCapE()));
            out.addProperty("takeover_e",encodeFixed(r.controlEnergy));
            out.addProperty("takeover_heat",r.controlHeat);
        }
        out.addProperty("unknown_count",r.unknown.size());
        out.add("member_refs",strings(r.order.members));
        var counts = new JsonObject();
        counts.addProperty("delivered",r.delivered.size());
        counts.addProperty("applied",r.applied.size());
        counts.addProperty("observed",r.observed.size());
        counts.addProperty("blocked",r.blocked.size());
        counts.addProperty("arrived",r.arrived.size());
        out.add("members_summary",counts);
        if (log) {
            JsonArray events = new JsonArray();
            r.log.forEach(e -> events.add(e.deepCopy()));
            out.add("battle_log",events);
        }
        return out;
    }
    private Plan status(ToolContext c, JsonObject a) {
        String op = string(a,"action");
        String ref = a.has("order_id") ? id(a,"order_id") : null;
        String team = a.has("team_ref") ? id(a,"team_ref") : null;
        boolean cancel = op.equals("cancel");
        require(cancel || op.equals("status") || op.equals("battle_log"));
        var r = orders.get(ref);
        check(ref == null || r != null || archived.containsKey(ref) || fire.contains(ref),PublicError.NOT_AVAILABLE);
        if (cancel) {
            require(ref != null);
            check(!archived.containsKey(ref),PublicError.STALE_ORDER);
            check(r != null ? !r.stopped : !fire.stopped(ref),PublicError.STALE_ORDER);
            check(integer(a,"expected_rev") == (r != null ? r.rev : fire.revision(ref)),PublicError.STALE_ORDER);
        }
        int offset = a.has("cursor") ? Integer.parseInt(string(a,"cursor")) : 0;
        require(offset >= 0);
        return new Plan(0,0,t -> {
            JsonObject out = new JsonObject();
            if (cancel) {
                if (r != null) { r.rev++; stop(r,"cancelled",c.nowTick()); out.addProperty("rev",r.rev); }
                else {
                    fire.cancel(ref,c.nowTick());
                    out.addProperty("rev",fire.revision(ref));
                }
                for (String key : List.of("released_b","released_e"))
                    out.addProperty(key,r == null ? string(fire.status(ref),key) : "0");
            }
            var rows = new JsonArray();
            var roster = new JsonArray();
            int count = 0, size = 0;
            for (var entry : teams.entrySet()) {
                if (ref != null || team != null && !team.equals(entry.getKey())) continue;
                if (count++ < offset) continue;
                var row = teamJson(entry.getKey(),entry.getValue());
                if ((size += row.toString().length()) > 40000) break;
                roster.add(row);
            }
            List<String> ids = new ArrayList<>(orders.keySet());
            if (team == null) {
                ids.addAll(new TreeSet<>(fire.ids()));
                ids.addAll(archived.keySet());
            }
            for (String key : ids) {
                if (size > 40000 || ref != null && !key.equals(ref)) continue;
                Run run = orders.get(key);
                if (team != null && !team.equals(run.order.team)) continue;
                if (count++ < offset) continue;
                JsonObject row = run != null ? summary(run,op.equals("battle_log"))
                        : archived.containsKey(key) ? archived.get(key).deepCopy() : fire.status(key);
                if (!op.equals("battle_log")) row.remove("battle_log");
                if ((size += row.toString().length()) > 40000) break;
                rows.add(row);
            }
            if (size > 40000) out.addProperty("cursor",Integer.toString(offset + rows.size() + roster.size()));
            out.add("orders",rows);
            out.add("teams",roster);
            return out;
        });
    }

    private JsonObject teamJson(String ref, Team team) {
        JsonObject row = new JsonObject();
        row.addProperty("team_ref",ref);
        row.addProperty("leader_ref",team.leader);
        row.addProperty("formation",team.formation.name().toLowerCase(Locale.ROOT));
        row.add("member_refs",strings(team.members));
        return row;
    }
    /** Durable roster only. Never resume expired commands or store a live handle. */
    public JsonObject snapshot() {
        JsonObject out = new JsonObject();
        var list = new JsonArray();
        teams.forEach((name,team) -> list.add(teamJson(name,team)));
        out.add("teams",list);
        out.add("direct",strings(direct));
        out.add("elite",strings(elite));
        out.add("standby",strings(standby));
        out.add("retired",strings(retired));
        var positions = new JsonObject();
        rallies.forEach((ref,p) -> {
            var pos = new JsonObject();
            pos.addProperty("x",p.x());
            pos.addProperty("y",p.y());
            pos.addProperty("z",p.z());
            positions.add(ref,pos);
        });
        out.add("rallies",positions);
        var frozen = new JsonObject();
        snapshots.forEach((key,value) -> frozen.add(key,strings(value)));
        out.add("snapshots",frozen);
        var ticks = new JsonObject();
        ready.forEach((key,value) -> ticks.addProperty(key,encodeTick(value)));
        out.add("ready",ticks);
        var successors = new JsonObject();
        successor.forEach(successors::addProperty);
        out.add("successors",successors);
        return out;
    }
    public void restore(JsonObject data) {
        require(orders.isEmpty() && teams.isEmpty() && standby.isEmpty() && direct.isEmpty());
        Map<String,Team> groups = new LinkedHashMap<>();
        Map<String,Point> points = new LinkedHashMap<>();
        Map<String,List<String>> frozen = new LinkedHashMap<>();
        Map<String,Long> ticks = new HashMap<>();
        Map<String,String> heirs = new HashMap<>();
        for (var row : data.getAsJsonArray("teams")) {
            var v = row.getAsJsonObject();
            var team = new Team(refs(v,"member_refs"),id(v,"leader_ref"),
                    Formation.valueOf(string(v,"formation").toUpperCase(Locale.ROOT)));
            require(groups.put(id(v,"team_ref"),team) == null);
        }
        for (String k : object(data,"rallies").keySet()) points.put(id(k),Point.parse(object(object(data,"rallies"),k)));
        for (String k : object(data,"snapshots").keySet()) frozen.put(id(k),refs(object(data,"snapshots"),k));
        for (String k : object(data,"ready").keySet()) ticks.put(id(k),tick(object(data,"ready"),k));
        for (String k : object(data,"successors").keySet()) {
            String next = id(object(data,"successors"),k);
            for (String p = next; p != null; p = heirs.get(p)) require(!p.equals(k));
            heirs.put(id(k),next);
        }
        var seats = stored(data,"direct");
        var army = stored(data,"standby");
        var marks = stored(data,"elite");
        var left = stored(data,"retired");
        require(Collections.disjoint(army,left) && Collections.disjoint(seats,left));
        for (var team : groups.values()) require(army.containsAll(team.members));
        teams.putAll(groups);
        rallies.putAll(points);
        snapshots.putAll(frozen);
        frozen.keySet().forEach(key -> snapshotAliases.put(key,"s"+(snapshotAliases.size()+1)));
        ready.putAll(ticks);
        successor.putAll(heirs);
        direct.addAll(seats);
        standby.addAll(army);
        elite.addAll(marks);
        retired.addAll(left);
    }
    private static Set<String> stored(JsonObject data, String name) {
        Set<String> refs = new LinkedHashSet<>();
        for (var item : data.getAsJsonArray(name)) require(refs.add(id(item.getAsString())));
        return refs;
    }
    private static void transfer(Set<String> set, String old, String next) {
        if (set.remove(old)) set.add(next);
    }
    @Override public void migrateMember(String source, String next, long tick) {
        if (id(source).equals(id(next)) || successor.containsKey(source) || resolve(next).equals(source)) return;
        var s = field.unit(next).orElse(null);
        if (s == null || !s.root.equals(next) || s.tier == UnitTier.UNKNOWN || s.tier == UnitTier.ORGANOID
                || s.vigil || retired.contains(next)) return;
        var army = new LinkedHashSet<>(standby);
        var seats = new LinkedHashSet<>(direct);
        transfer(army,source,next);
        transfer(seats,source,next);
        if (!field.roster(Set.copyOf(army),Set.copyOf(seats),Set.of())) return;
        if (owner.containsKey(source)) retireOrders(source);
        revokeTrial.accept(source);
        successor.put(source,next);
        transfer(standby,source,next);
        transfer(direct,source,next);
        transfer(elite,source,next);
        if (ready.containsKey(source)) ready.merge(next,ready.remove(source),Math::max);
        boolean alreadyAssigned = teams.values().stream().anyMatch(t -> t.members.contains(next));
        if (alreadyAssigned) detach(Set.of(source));
        else teams.replaceAll((name,t) -> new Team(t.members.stream().map(x -> x.equals(source) ? next : x).toList(),
                t.leader.equals(source) ? next : t.leader,t.formation));
        snapshots.replaceAll((key,refs) -> refs.stream().map(x -> x.equals(source) ? next : x).distinct().toList());
    }

    /** Local read-only spectator projection of teams, rallies, direct seats and active tactical orders. */
    public JsonObject spectatorForces() {
        JsonObject out = new JsonObject();
        JsonArray rallyRows = new JsonArray();
        rallies.forEach((ref, pt) -> {
            JsonObject r = new JsonObject();
            r.addProperty("rally_ref", ref);
            r.addProperty("x", pt.x());
            r.addProperty("y", pt.y());
            r.addProperty("z", pt.z());
            rallyRows.add(r);
        });
        out.add("rallies", rallyRows);

        JsonArray directArr = new JsonArray();
        direct.forEach(directArr::add);
        out.add("direct_units", directArr);

        JsonArray eliteArr = new JsonArray();
        elite.forEach(eliteArr::add);
        out.add("elite_units", eliteArr);

        JsonArray teamRows = new JsonArray();
        teams.forEach((ref, team) -> {
            JsonObject row = new JsonObject();
            row.addProperty("team_ref", ref);
            row.addProperty("leader_ref", team.leader);
            row.addProperty("formation", team.formation.name().toLowerCase(Locale.ROOT));
            JsonArray members = new JsonArray();
            team.members.forEach(members::add);
            row.add("members", members);
            teamRows.add(row);
        });
        out.add("teams", teamRows);

        JsonArray orderRows = new JsonArray();
        for (Run r : orders.values()) {
            if (r.stopped && orderRows.size() >= 48) continue;
            Order o = r.order;
            JsonObject row = new JsonObject();
            row.addProperty("order_id", o.id);
            if (o.team != null) row.addProperty("team_ref", o.team);
            row.addProperty("order_type", o.type.wire());
            if (o.mode != null) row.addProperty("expedition_mode", o.mode.name().toLowerCase(Locale.ROOT));
            row.addProperty("state", r.state);
            row.addProperty("stopped", r.stopped);
            row.addProperty("indiscriminate", o.indiscriminate);
            row.addProperty("delivery_only", o.deliveryOnly);
            row.addProperty("takeover", o.takeover);
            row.addProperty("start_tick", encodeTick(o.start));
            row.addProperty("end_tick", encodeTick(o.end));
            if (o.shape != null) row.addProperty("formation", o.shape.name().toLowerCase(Locale.ROOT));
            if (o.center != null) {
                JsonObject dest = new JsonObject();
                dest.addProperty("x", o.center.x());
                dest.addProperty("y", o.center.y());
                dest.addProperty("z", o.center.z());
                if (o.radius > 0) dest.addProperty("radius", o.radius);
                row.add("destination", dest);
            }
            JsonArray members = new JsonArray();
            o.members.forEach(members::add);
            row.add("members", members);
            if (o.focus != null && !o.focus.isEmpty()) {
                JsonArray focus = new JsonArray();
                o.focus.forEach(focus::add);
                row.add("focus_targets", focus);
            }
            row.addProperty("accepted_count", o.members.size());
            row.addProperty("delivered_count", r.delivered.size());
            row.addProperty("applied_count", r.applied.size());
            row.addProperty("observed_count", r.observed.size());
            row.addProperty("blocked_count", r.blocked.size());
            row.addProperty("arrived_count", r.arrived.size());
            row.addProperty("unknown_count", r.unknown.size());
            JsonArray waypoints = new JsonArray();
            r.flightDestinations.forEach((u, pt) -> {
                JsonObject wp = new JsonObject();
                wp.addProperty("unit_ref", u);
                wp.addProperty("x", pt.x());
                wp.addProperty("y", pt.y());
                wp.addProperty("z", pt.z());
                waypoints.add(wp);
            });
            if (!waypoints.isEmpty()) row.add("waypoints", waypoints);
            orderRows.add(row);
        }
        out.add("orders", orderRows);
        return out;
    }
}
