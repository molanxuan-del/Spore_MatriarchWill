package dev.matriarchwill.evolution;

import java.util.*;
import java.util.function.LongSupplier;
import java.util.random.RandomGenerator;
import static dev.matriarchwill.core.Protocol.require;

public final class MutationDraw {
    private MutationDraw() {}
    public static final Set<String> DEFAULTS = Set.of("spore:knight", "spore:griefer", "spore:braiomil", "spore:busser");

    public static List<String> slots(List<String> choices, String target, int level) {
        require(choices.size() == 4 && DEFAULTS.equals(Set.copyOf(choices)) && DEFAULTS.contains(target));
        require(level >= 1 && level <= 5);
        List<String> out = new ArrayList<>(36);
        for (String s : choices) out.addAll(Collections.nCopies(s.equals(target) ? 9 + 3 * level : 9 - level, s));
        return List.copyOf(out);
    }

    /** A single uniform ticket for the entire pool, never one Bernoulli test per template. */
    public static Optional<String> inherit(Map<String, Double> shares, double configuredCap, RandomGenerator random) {
        double sum = 0;
        for (double share : shares.values()) {
            require(Double.isFinite(share) && share >= 0 && share <= 1);
            sum += share;
        }
        double cap = Math.min(0.5, configuredCap);
        double sample = random.nextDouble();
        if (!(sample < cap && sample < sum)) return Optional.empty();
        double point = sample * (sum / Math.min(cap, sum));
        for (var entry : shares.entrySet()) {
            point -= entry.getValue();
            if (point < 0) return Optional.of(entry.getKey());
        }
        return Optional.empty();
    }

    public interface Host { Slot mwG2Slot(); }

    /** Bind on the server thread only. A native tick or the separate Scamper branch consumes nothing. */
    public static final class Slot {
        private EvolutionLab lab;
        private String source, node;
        private LongSupplier clock;
        private Thread owner;

        public void bind(EvolutionLab lab, String source, String node, LongSupplier clock) {
            this.lab = lab;
            this.source = source;
            this.node = node;
            this.clock = clock;
            owner = Thread.currentThread();
        }
        public void cancel() { lab = null; clock = null; owner = null; }

        public List<String> candidates(Object human, List<String> original) {
            if (Thread.currentThread() != owner || lab == null || original == null) return original;
            return new AbstractList<>() {
                private String chosen;
                private boolean drawn;
                @Override public int size() { return original.size(); }
                @Override public String get(int i) {
                    String nativeChoice = original.get(i);
                    if (!drawn && Thread.currentThread() == owner && lab != null
                            && StackWalker.getInstance().walk(frames -> frames.dropWhile(f -> f.getClassName().equals(getClass().getName())).findFirst()
                            .map(f -> f.getMethodName().equals("Evolve")).orElse(false))) {
                        drawn = true;
                        try {
                            chosen = lab.chooseMutation(source, node, original, clock.getAsLong()).orElse(null);
                        } catch (RuntimeException | LinkageError unavailable) { return nativeChoice; }
                    }
                    return chosen == null ? nativeChoice : chosen;
                }
            };
        }
    }
}
