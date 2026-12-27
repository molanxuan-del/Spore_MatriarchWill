package dev.matriarchwill.forge;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.function.BiPredicate;

/** Per server phase, bound both successful and failed rays. Reuse only the exact same entity pair. */
final class SightBudget<T> {
    private final Map<T,Map<T,Boolean>> evidence=new IdentityHashMap<>();
    private final int limit;
    private int used;
    private boolean partial;

    SightBudget(int limit) { this.limit=limit; }
    void reset() { evidence.clear(); used=0; partial=false; }
    int used() { return used; }
    boolean partial() { return partial; }
    void truncated() { partial=true; }
    boolean room() {
        if (used<limit) return true;
        partial=true;
        return false;
    }
    boolean test(T eye,T subject,BiPredicate<T,T> trace) {
        var known=evidence.get(eye);
        if (known!=null && known.containsKey(subject)) return known.get(subject);
        if (!room()) return false;
        used++;
        boolean visible=trace.test(eye,subject);
        evidence.computeIfAbsent(eye,k -> new IdentityHashMap<>()).put(subject,visible);
        return visible;
    }
}
