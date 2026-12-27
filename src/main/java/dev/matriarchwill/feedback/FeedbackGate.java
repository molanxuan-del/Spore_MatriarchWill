package dev.matriarchwill.feedback;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/** One gate per server. Anchor and connection generations are object identities, never recycled IDs. */
public final class FeedbackGate<A, P> {
    private final Map<A, LinkedHashSet<P>> tracking = new IdentityHashMap<>();
    private final Map<A, Long> last = new IdentityHashMap<>();
    private long current = -1;
    private int sent;

    public void start(A anchor, P generation) {
        tracking.computeIfAbsent(anchor, key -> new LinkedHashSet<>()).add(generation);
    }
    public void stop(A anchor, P generation) {
        var players = tracking.get(anchor);
        if (players != null && players.remove(generation) && players.isEmpty()) tracking.remove(anchor);
    }
    public void disconnect(P generation) {
        tracking.values().removeIf(players -> {
            players.remove(generation);
            return players.isEmpty();
        });
    }
    public void unload(A anchor) {
        tracking.remove(anchor);
        last.remove(anchor);
    }

    public java.util.Optional<P> nearest(A anchor, Predicate<P> eligible, java.util.function.ToDoubleFunction<P> distance) {
        var players = tracking.get(anchor);
        return players == null ? java.util.Optional.empty()
                : players.stream().filter(eligible).min(java.util.Comparator.comparingDouble(distance));
    }
    public List<P> recipients(A anchor, long tick, Predicate<P> eligible) {
        return recipients(anchor,tick,eligible,16);
    }
    public List<P> recipients(A anchor, long tick, Predicate<P> eligible, int maximum) {
        int budget = Math.min(16,maximum);
        if (tick < current || tick < 0 || budget <= 0) return List.of();
        if (tick != current) {
            current = tick;
            sent = 0;
        }
        var players = tracking.get(anchor);
        if (players == null || sent >= budget || tick - last.getOrDefault(anchor, -20L) < 20) return List.of();
        var result = new ArrayList<P>(4);
        for (P p : players) {
            if (!eligible.test(p)) continue;
            result.add(p);
            if (result.size() == 4 || sent + result.size() == budget) break;
        }
        if (!result.isEmpty()) {
            last.put(anchor, tick);
            sent += result.size();
        }
        return List.copyOf(result);
    }
}
