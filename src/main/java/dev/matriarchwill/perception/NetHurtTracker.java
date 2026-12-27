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
        boolean confirmed;

        Hurt(Object victim, Object source) {
            this.victim = victim;
            this.source = source;
        }
    }

    private static final class Write {
        final Object victim;
        final Hurt owner;
        final float before, max;
        float last, loss;
        boolean reduced;

        Write(Object victim, Hurt owner, float before, float max) {
            this.victim = victim;
            this.owner = owner;
            this.before = before;
            this.last = before;
            this.max = max;
        }

        void measure(float hp) {
            if (hp < last) {
                reduced = true;
                loss += last - hp;
            }
            last = hp;
        }
    }

    private static final class Stack {
        final ArrayDeque<Hurt> hurts = new ArrayDeque<>();
        final ArrayDeque<Write> writes = new ArrayDeque<>();
    }

    private final ThreadLocal<Stack> local = new ThreadLocal<>();

    public void begin(Object victim, Object source) {
        Stack stack = local.get();
        if (stack == null) {
            stack = new Stack();
            local.set(stack);
        }
        stack.hurts.push(new Hurt(victim, source));
    }

    /** LOWEST LivingDamageEvent. No candidate amount is accepted, even when a hook is missing. */
    public void observe(Object victim, Object source, float hp, float max,
                        BooleanSupplier cancelled, Consumer<Reading> receive) {
        Stack stack = local.get();
        Hurt frame = stack == null ? null : stack.hurts.peek();
        Reading sample = new Reading(hp, max, null);
        if (frame == null || frame.victim != victim || frame.source != source || frame.receive != null) {
            if (!cancelled.getAsBoolean()) receive.accept(sample);
            return;
        }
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
        stack.writes.push(new Write(victim, frame.victim == victim ? frame : null, hp, max));
    }

    public void afterWrite(Object victim, float hp) {
        Stack stack = local.get();
        if (stack == null || stack.writes.isEmpty()) return;
        Write write = stack.writes.pop();
        Hurt frame = write.owner;
        if (write.victim != victim) return;
        for (Write outer : stack.writes) {
            if (outer.victim == victim) {
                outer.last = hp;
                break;
            }
        }
        write.measure(hp);
        if (frame == null || frame != stack.hurts.peek()
                || frame.receive == null || frame.cancelled.getAsBoolean() || !Float.isFinite(hp)
                || !Float.isFinite(write.before) || !Float.isFinite(write.max)
                || !Float.isFinite(write.loss) || !write.reduced && hp > write.before) return;
        frame.confirmed = true;
        frame.receive.accept(new Reading(write.before, write.max, write.loss));
    }

    public void end(Object victim, Object source) {
        Stack stack = local.get();
        if (stack == null) return;
        Hurt frame = stack.hurts.pop();
        if (frame.victim != victim || frame.source != source) {
            clear();
            return;
        }
        stack.writes.removeIf(write -> write.owner == frame);
        if (stack.hurts.isEmpty()) clear();
        if (!frame.confirmed && frame.receive != null && !frame.cancelled.getAsBoolean()) {
            frame.receive.accept(frame.fallback);
        }
    }

    /** A missing RETURN must not pin an old victim or convert an estimate into confirmed loss. */
    public void tickEnd() {
        Stack stack = local.get();
        clear();
        if (stack == null) return;
        for (Hurt frame : stack.hurts) {
            if (!frame.confirmed && frame.receive != null && !frame.cancelled.getAsBoolean()) {
                frame.receive.accept(frame.fallback);
            }
        }
    }

    public void clear() { local.remove(); }
}
