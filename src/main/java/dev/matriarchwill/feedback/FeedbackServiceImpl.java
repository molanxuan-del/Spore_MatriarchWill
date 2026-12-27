package dev.matriarchwill.feedback;

import dev.matriarchwill.api.FeedbackService;
import dev.matriarchwill.core.EchoMode;
import java.util.*;
import java.security.SecureRandom;

/** Call cue only on the three committed transitions. The bridge supplies verified echo sources. */
public final class FeedbackServiceImpl implements FeedbackService {
    public interface Port {
        void send(Cue cue, String ref, long tick);
        void issue(String businessKey, String sourceRef, long tick);
        void finish(long tick);
    }
    private final Port port;
    public FeedbackServiceImpl(Port port) { this.port = Objects.requireNonNull(port); }
    @Override public void cue(Cue cue, String ref, long now) { port.send(Objects.requireNonNull(cue), ref, now); }
    @Override public void issueEcho(String key, String source, long now) { port.issue(key, source, now); }
    @Override public void tickEnd(long now) { port.finish(now); }

    public enum Kind { DIRECT_DEATH, RESEARCH_SETTLED }
    public enum Phase { ISSUED, SPAWNED, READ, PLACED, EXPIRED }
    public enum Guess {
        PASSAGE("它们或许会从另一处经过。"),
        WATCH("附近也许还有观察者。"),
        RETREAT("对方可能已经撤离。");
        private final String text;
        Guess(String text) { this.text = text; }
        public String display() { return "母皇当时的残缺推测：" + text; }
    }
    public record Key(String queenEpoch, String source, Kind kind) {
        public Key {
            if (queenEpoch == null || queenEpoch.isBlank() || source == null || source.isBlank()
                    || queenEpoch.length() > 128 || source.length() > 128 || kind == null)
                throw new IllegalArgumentException("echo key");
        }
    }
    public record Entry(Key key, String token, Guess guess, EchoMode mode, Phase phase, long deadline) {
        public Entry {
            if (key == null || token == null || !token.matches("[a-f0-9]{32}") || guess == null
                    || mode == null || phase == null || deadline < 0) throw new IllegalArgumentException("echo");
        }
        Entry at(Phase next, long until) { return new Entry(key, token, guess, mode, next, until); }
    }

    /** SavedData delegates to this pure state machine. Expiration never releases a business key. */
    public static final class Ledger {
        private static final SecureRandom RANDOM = new SecureRandom();
        private final Map<String, Entry> entries = new LinkedHashMap<>();
        private final Set<Key> used = new HashSet<>();
        private final Runnable dirty;

        public Ledger(Runnable dirty) { this.dirty = Objects.requireNonNull(dirty); }
        public Collection<Entry> entries() { return List.copyOf(entries.values()); }
        public void restore(Entry e) {
            if (entries.containsKey(e.token) || !used.add(e.key)) throw new IllegalArgumentException("duplicate echo");
            entries.put(e.token, e);
        }
        public Optional<Entry> issue(Key key, Guess guess, EchoMode mode, long now) {
            if (now < 0 || used.contains(key)) return Optional.empty();
            byte[] bytes = new byte[16];
            RANDOM.nextBytes(bytes);
            var e = new Entry(key, HexFormat.of().formatHex(bytes), guess, mode, Phase.ISSUED, Math.addExact(now, 18000));
            restore(e);
            dirty.run();
            return Optional.of(e);
        }
        private void replace(Entry e) {
            entries.put(e.token, e);
            dirty.run();
        }
        private Entry live(String token, long now) {
            Entry e = entries.get(token);
            if (e == null || now < 0 || e.phase == Phase.EXPIRED) return null;
            if (now < e.deadline) return e;
            replace(e.at(Phase.EXPIRED, e.deadline));
            return null;
        }
        public boolean spawned(String token, long now) {
            Entry e = live(token, now);
            if (e == null || e.mode != EchoMode.ITEM || e.phase != Phase.ISSUED) return false;
            replace(e.at(Phase.SPAWNED, e.deadline));
            return true;
        }
        public Optional<String> read(String token, EchoMode mode, long now) {
            Entry e = live(token, now);
            if (e == null || e.mode != mode || e.phase != (mode == EchoMode.ITEM ? Phase.SPAWNED : Phase.ISSUED))
                return Optional.empty();
            replace(e.at(Phase.READ, e.deadline));
            return Optional.of(e.guess.display());
        }
        public Optional<Entry> place(String token, long now) {
            Entry e = live(token, now);
            if (e == null || e.mode != EchoMode.ITEM || e.phase != Phase.SPAWNED && e.phase != Phase.READ)
                return Optional.empty();
            Entry placed = e.at(Phase.PLACED, Math.min(e.deadline, Math.addExact(now, 2400)));
            replace(placed);
            return Optional.of(placed);
        }
        /** One delivery through an authorized local receiver, or timeout. */
        public boolean consume(String token, long now) {
            Entry e = live(token, now);
            if (e == null || e.phase != Phase.PLACED) return false;
            replace(e.at(Phase.EXPIRED, e.deadline));
            return true;
        }
    }
}
