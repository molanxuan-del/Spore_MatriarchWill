package dev.matriarchwill.spore;

import dev.matriarchwill.config.GovernanceSnapshot;
import java.util.Objects;
import java.util.Optional;
import static dev.matriarchwill.core.Protocol.require;

/** One controller per reigning queen. Only tick() advances effective time. */
public final class SporeCoolingController implements AutoCloseable {
    public enum State { CLOSED, OPEN, CLOSING }

    /** Implemented on the actual queen by the optional mixin. */
    public interface Vent {
        void matriarchwill$forceOpening(boolean force);
    }

    public interface Body {
        Optional<Sample> sample();
        boolean force(boolean enabled);
        boolean remove(float amount);
        void opened(long tick);
    }

    public record Sample(float heat, boolean heatOpening, int groups, int onlineNonDormantMinds) {
        public Sample {
            require(Float.isFinite(heat) && heat >= 0 && groups >= 0 && groups <= 4 && onlineNonDormantMinds >= 0);
        }
    }

    public record Settings(float mind, float chest, int delay) {
        public Settings {
            require(Float.isFinite(mind) && mind >= 0 && Float.isFinite(chest) && chest >= 0 && delay >= 0);
        }
        public static Settings from(GovernanceSnapshot g) {
            return new Settings((float) g.mindCoolingPerSec(), (float) g.chestOpenBonusCoolingPerSec(),
                    g.chestCloseDelayTicks());
        }
    }

    public record Breakdown(float nativeRate, float minds, float chest) {
        public float total() { return nativeRate + minds + chest; }
    }
    public record Status(State state, Sample sample, Long closeReadyTick, Breakdown cooling) {}

    private Body body;
    private final java.util.function.Function<Object,Body> bind;
    private boolean paused;
    private State state = State.CLOSED;
    private long lastTick = -1, closeRequested;
    private int remaining, elapsed;

    public SporeCoolingController(Body body) { this(body,null); }
    SporeCoolingController(Body body,java.util.function.Function<Object,Body> bind) {
        this.body = Objects.requireNonNull(body);
        this.bind = bind;
    }
    public void pause() { paused = true; }
    public boolean resume(Object current) {
        return bind != null && current != null && resumeBody(bind.apply(current));
    }
    public boolean resumeBody(Body current) {
        if (!paused || current == null || current.sample().isEmpty()
                || state != State.CLOSED && !current.force(true)) return false;
        body = current;
        paused = false;
        return true;
    }
    public State state() { return state; }
    public record Saved(State state, int remaining, int elapsed) {}
    public Saved save() { return new Saved(state, remaining, elapsed); }
    public boolean restore(Saved saved) {
        require(saved.elapsed >= 0 && saved.elapsed < 20 && saved.remaining >= 0
                && (saved.state == State.CLOSING) == (saved.remaining > 0));
        if (saved.state != State.CLOSED && !body.force(true)) return false;
        state = saved.state;
        remaining = saved.remaining;
        elapsed = saved.elapsed;
        return true;
    }
    public Optional<Status> status(long now, Settings config) {
        return action("status", Math.max(lastTick, now), config);
    }

    private Breakdown rates(Sample s, Settings config) {
        float normal = s.heat <= 0 ? 0 : s.groups * (s.heat > 50 ? 2f : 1f);
        float extra = state != State.CLOSED || s.heat >= 25 ? config.chest * (s.groups / 4f) : 0;
        return new Breakdown(normal, s.onlineNonDormantMinds * config.mind, extra);
    }

    public Optional<Status> action(String action, long tick, Settings config) {
        require(tick >= 0 && tick >= lastTick);
        if (paused && !action.equals("status")) return Optional.empty();
        var s = body.sample().orElse(null);
        if (s == null) return Optional.empty();
        if (action.equals("status")) return Optional.of(sampleStatus(s,tick,config));
        switch (action) {
            case "open" -> {
                if (state != State.OPEN) {
                    if (!body.force(true)) return Optional.empty();
                    state = State.OPEN;
                    remaining = 0;
                    body.opened(tick);
                }
            }
            case "close" -> {
                if (state == State.OPEN) {
                    if (config.delay == 0 && !body.force(false)) return Optional.empty();
                    remaining = config.delay;
                    closeRequested = tick;
                    state = remaining == 0 ? State.CLOSED : State.CLOSING;
                }
            }
            default -> throw new IllegalArgumentException("action");
        }
        return Optional.of(sampleStatus(body.sample().orElse(s),tick,config));
    }
    private Status sampleStatus(Sample current,long tick,Settings config) {
        Long ready = state == State.CLOSING ? Math.addExact(tick, remaining) : null;
        return new Status(state, current, ready, rates(current, config));
    }

    /** One call per active server START before commands. Never pay native cooling twice. */
    public boolean tick(long tick, Settings config) {
        if (paused || tick <= lastTick) return false;
        var s = body.sample().orElse(null);
        if (s == null) return false;
        lastTick = tick;
        if (state == State.CLOSING && tick > closeRequested && --remaining <= 0) {
            if (body.force(false)) state = State.CLOSED;
            else remaining = 1;
        }
        if (++elapsed != 20) return true;
        elapsed = 0;
        var b = rates(s, config);
        float amount = Math.min(s.heat, b.minds + b.chest);
        return amount == 0 || body.remove(amount);
    }

    @Override public void close() { closeOnReignEnd(); }
    public void closeOnReignEnd() {
        paused = false;
        body.force(false);
        state = State.CLOSED;
        remaining = elapsed = 0;
    }
}
