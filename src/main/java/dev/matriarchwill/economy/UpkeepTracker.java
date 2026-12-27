package dev.matriarchwill.economy;

import dev.matriarchwill.config.GovernanceSnapshot;
import dev.matriarchwill.core.UnitTier;
import java.util.*;
import java.util.function.LongPredicate;
import static dev.matriarchwill.config.GovernanceSnapshot.toFixed;
import static dev.matriarchwill.core.Protocol.*;

/** One row per living unit, irrespective of how many rosters contain it. */
public final class UpkeepTracker {
    public record Member(UnitTier tier, boolean standby, boolean direct, int priority) {
        public Member {
            require(tier != null && tier != UnitTier.ORGANOID && tier != UnitTier.UNKNOWN && (standby || direct));
        }
        long rate(GovernanceSnapshot g) {
            double base = switch (tier) {
                case NORMAL -> g.upkeepNormal();
                case EVOLVED, SPECIAL -> g.upkeepEvolved();
                case HYPER -> g.upkeepHyper();
                case CALAMITY -> g.upkeepCalamity();
                default -> throw invalid();
            };
            return Math.addExact(toFixed(base), direct ? toFixed(g.upkeepDirectAddon()) : 0);
        }
    }
    private final Map<String,Member> roster = new HashMap<>();
    private final Set<String> discharged = new HashSet<>();
    private long remainder;
    public record State(Map<String,Member> roster, Set<String> discharged, long remainder) {
        public State {
            roster=Map.copyOf(roster);
            discharged=Set.copyOf(discharged);
            require(remainder >= 0 && remainder < 1200 && Collections.disjoint(roster.keySet(),discharged));
        }
    }
    State save() { return new State(roster,discharged,remainder); }
    void restore(State state) {
        roster.putAll(state.roster);
        discharged.addAll(state.discharged);
        remainder=state.remainder;
    }

    void reset() { roster.clear(); discharged.clear(); remainder=0; }

    private static long preparation(Member member, GovernanceSnapshot cfg) {
        return java.math.BigDecimal.valueOf(member.rate(cfg)).multiply(java.math.BigDecimal.valueOf(cfg.reenlistPrepRatio()))
                .setScale(0,java.math.RoundingMode.HALF_UP).longValueExact();
    }
    public long quotePreparation(Collection<String> unitRefs, Map<String,UnitTier> tiers, GovernanceSnapshot cfg) {
        return quotePreparation(unitRefs,Set.of(),tiers,cfg);
    }
    public long quotePreparation(Collection<String> unitRefs, Set<String> direct, Map<String,UnitTier> tiers, GovernanceSnapshot cfg) {
        var union=new LinkedHashSet<>(unitRefs);
        union.addAll(direct);
        long sum=0;
        for (String ref:union) if (discharged.contains(id(ref)))
            sum=Math.addExact(sum,preparation(new Member(tiers.get(ref),true,direct.contains(ref),0),cfg));
        return sum;
    }

    boolean enroll(String ref, Member member, GovernanceSnapshot g, LongPredicate pay) {
        id(ref);
        if (discharged.contains(ref) && !pay.test(preparation(member,g))) return false;
        discharged.remove(ref);
        roster.put(ref, member);
        return true;
    }

    /** Compute re-enlistment fees first, then commit the whole union or leave both books untouched. */
    public boolean replace(Set<String> army, Set<String> direct, Set<String> retired,
                           java.util.function.Function<String,UnitTier> classify, GovernanceSnapshot g, LongPredicate pay) {
        var union = new LinkedHashSet<>(army);
        union.addAll(direct);
        var next = new HashMap<String,Member>();
        long preparation = 0;
        for (String ref : union) {
            var old = roster.get(ref);
            UnitTier tier = classify.apply(ref);
            if (tier == UnitTier.UNKNOWN && old != null) tier = old.tier();
            if (tier == null || tier == UnitTier.UNKNOWN || tier == UnitTier.ORGANOID) return false;
            var m = new Member(tier, army.contains(ref), direct.contains(ref), old == null ? roster.size() : old.priority);
            if (discharged.contains(ref)) preparation = Math.addExact(preparation, preparation(m,g));
            next.put(id(ref), m);
        }
        if (!pay.test(preparation)) return false;
        roster.clear();
        roster.putAll(next);
        discharged.addAll(retired);
        discharged.removeAll(union);
        return true;
    }

    public void leave(String ref, boolean explicit) {
        if (roster.remove(ref) != null && explicit) discharged.add(ref);
    }
    public long rate(GovernanceSnapshot g) {
        long sum = 0;
        for (var m : roster.values()) sum = Math.addExact(sum, m.rate(g));
        return sum;
    }
    long next(GovernanceSnapshot g) {
        long units = Math.addExact(remainder, rate(g));
        remainder = units % 1200;
        return units / 1200;
    }
    public int used() { return (int) roster.values().stream().filter(Member::direct).count(); }
    public List<String> frozen(int slots) {
        return roster.keySet().stream().filter(k -> roster.get(k).direct())
                .sorted(Comparator.<String>comparingInt(k -> roster.get(k).priority()).thenComparing(k -> k))
                .skip(slots).toList();
    }
}
