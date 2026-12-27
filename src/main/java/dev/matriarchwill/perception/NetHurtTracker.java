package dev.matriarchwill.perception;

import java.util.ArrayDeque;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** One stack per logical thread. Only an actual health write inside its own hurt frame can confirm loss. */
public final class NetHurtTracker {
    public record Reading(float hpAtEvent, float hpMax, Float netHpLoss) {}

    private static final class Hurt {
        final Object victim;
        final Object source;
        Reading fallback;
        Consumer<Reading> receive;
        BooleanSupplier cancelled;
        boolean outer, joined, wrote, uncertain;
        float before, max, delta, last;
        boolean nested;

        Hurt(Object victim, Object source) {
            this.victim = victim;
            this.source = source;
        }
    }

    private static final class Write {
        final Object victim;
        final Hurt owner;
        float last, loss;

        Write(Object victim, Hurt owner, float before) {
            this.victim = victim;
            this.owner = owner;
            this.last = before;
        }

        void measure(float hp) {
            loss += last - hp;
            last = hp;
        }
    }

    private static final class Stack {
        final ArrayDeque<Hurt> hurts = new ArrayDeque<>();
        final ArrayDeque<Write> writes = new ArrayDeque<>();
    }

    private final ThreadLocal<Stack> local = new ThreadLocal<>();

    /** hurt() surrounds actuallyHurt() and the later totem write. */
    public void beginOuter(Object victim, Object source) {
        push(victim, source).outer = true;
    }

    public void begin(Object victim, Object source) {
        Stack stack = local.get();
        Hurt parent = stack == null ? null : stack.hurts.peek();
        if (parent != null && parent.outer && !parent.joined && parent.victim == victim && parent.source == source) {
            parent.joined = true;
            return;
        }
        push(victim, source);
    }

    private Hurt push(Object victim, Object source) {
        Stack stack = local.get();
        if (stack == null) {
            stack = new Stack();
            local.set(stack);
        }
        for (Hurt parent : stack.hurts) if (parent.victim == victim) {
            parent.nested = true;
            break;
        }
        Hurt frame = new Hurt(victim, source);
        stack.hurts.push(frame);
        return frame;
    }

    /** LOWEST LivingDamageEvent. No candidate amount is accepted, even when a hook is missing. */
    public void observe(Object victim, Object source, float hp, float max,
                        BooleanSupplier cancelled, Consumer<Reading> receive) {
        Stack stack = local.get();
        Hurt frame = stack == null ? null : stack.hurts.peek();
        Reading sample = new Reading(hp, max, null);
        if (frame == null || frame.victim != victim || frame.source != source) {
            if (!cancelled.getAsBoolean()) receive.accept(sample);
            return;
        }
        if (frame.receive != null) return;
        frame.fallback = sample;
        frame.cancelled = cancelled;
        frame.receive = receive;
    }

    public boolean active() { return local.get() != null; }

    public void beforeWrite(Object victim, float hp, float max) {
        Stack stack = local.get();
        if (stack == null) return;
        for (Write outer : stack.writes) {
            if (outer.victim == victim) {
                outer.measure(hp);
                break;
            }
        }
        Hurt frame = stack.hurts.peek();
        Hurt owner = frame.victim == victim && frame.receive != null ? frame : null;
        if (owner != null) {
            if (!Float.isFinite(hp) || !Float.isFinite(max)) owner.uncertain = true;
            if (!owner.wrote) {
                owner.before = hp;
                owner.max = max;
                owner.wrote = true;
            }
        }
        stack.writes.push(new Write(victim, owner, hp));
    }

    public void afterWrite(Object victim, float hp) {
        Stack stack = local.get();
        if (stack == null || stack.writes.isEmpty()) return;
        Write write = stack.writes.pop();
        Hurt frame = write.owner;
        if (write.victim != victim) {
            if (frame != null) frame.uncertain = true;
            return;
        }
        for (Write outer : stack.writes) {
            if (outer.victim == victim) {
                outer.last = hp;
                break;
            }
        }
        write.measure(hp);
        if (frame == null || frame != stack.hurts.peek()) return;
        if (!Float.isFinite(hp) || !Float.isFinite(write.loss)) frame.uncertain = true;
        frame.last = hp;
        // Nested transactions already advanced outer.last, so their losses are excluded.
        frame.delta += write.loss;
    }

    public void end(Object victim, Object source) { finish(victim, source, false); }
    public void endOuter(Object victim, Object source) { finish(victim, source, true); }
    public void endOuter(Object victim, Object source, float finalHealth) {
        Stack stack = local.get();
        if (stack != null) {
            Hurt frame = stack.hurts.peek();
            if (frame.wrote && frame.last != finalHealth) frame.uncertain = true;
        }
        endOuter(victim, source);
    }

    private void finish(Object victim, Object source, boolean outer) {
        Stack stack = local.get();
        if (stack == null) return;
        Hurt frame = stack.hurts.peek();
        if (frame.victim != victim || frame.source != source || outer && !frame.outer) {
            tickEnd();
            return;
        }
        if (frame.outer && !outer) {
            frame.joined = false;
            return;
        }
        stack.hurts.pop();
        if (stack.writes.removeIf(write -> write.owner == frame) || frame.joined) frame.uncertain = true;
        if (stack.hurts.isEmpty()) clear();
        if (frame.receive != null && !frame.cancelled.getAsBoolean()) {
            float loss = frame.nested ? frame.delta : frame.before - frame.last;
            frame.receive.accept(frame.wrote && !frame.uncertain && Float.isFinite(loss)
                    && (frame.outer || frame.last > 0)
                    ? new Reading(frame.before, frame.max, Math.max(0, loss)) : frame.fallback);
        }
    }

    /** A missing RETURN must not pin an old victim or convert an estimate into confirmed loss. */
    public void tickEnd() {
        Stack stack = local.get();
        clear();
        if (stack == null) return;
        for (Hurt frame : stack.hurts) {
            if (frame.receive != null && !frame.cancelled.getAsBoolean()) {
                frame.receive.accept(frame.fallback);
            }
        }
    }

    public void clear() { local.remove(); }
}
