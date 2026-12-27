package dev.matriarchwill.hatch;

import java.util.*;
import java.util.function.Consumer;
import java.util.function.Predicate;
import static dev.matriarchwill.core.Protocol.*;

/** Only the waiting tail is mutable. Slot occupancy survives capacity loss and world saves. */
public final class HatchQueue {
    public record Line(String id, int number, int priority, int ticks) {
        public Line { require(alias(id) && number > 0 && priority >= 0 && ticks > 0); }
    }
    public record Slot(Line line, int elapsed) {
        public Slot { require(line != null && elapsed >= 0 && elapsed <= line.ticks); }
    }
    private final List<Line> waiting = new ArrayList<>();
    private final Map<Line,Integer> running = new LinkedHashMap<>();
    private long lastTick = -1;

    public record State(List<Line> waiting, List<Slot> active, long lastTick) {
        public State {
            waiting = List.copyOf(waiting);
            active = List.copyOf(active);
            require(lastTick >= -1);
        }
    }
    State save() {
        return new State(waiting,running.entrySet().stream().map(e -> new Slot(e.getKey(),e.getValue())).toList(),lastTick);
    }
    void restore(State state) {
        require(size()==0);
        waiting.addAll(state.waiting);
        for (Slot slot : state.active) require(running.putIfAbsent(slot.line,slot.elapsed)==null);
        lastTick=state.lastTick;
    }
    public void add(Line line) {
        int i=waiting.size();
        while (i>0 && waiting.get(i-1).priority>line.priority) i--;
        waiting.add(i,line);
    }
    public List<Line> lines() {
        var lines = new ArrayList<>(running.keySet());
        lines.addAll(waiting);
        return List.copyOf(lines);
    }
    void reset() { waiting.clear(); running.clear(); lastTick=-1; }
    public int active() { return running.size(); }
    public boolean locked(Line line) { return running.containsKey(line); }
    public boolean locked(String id) { return running.keySet().stream().anyMatch(l -> l.id.equals(id)); }
    public int remaining(Line line) { return line.ticks - running.getOrDefault(line,0); }
    public int size() { return waiting.size() + active(); }
    public int cancel(String id) {
        int before = waiting.size();
        waiting.removeIf(l -> l.id.equals(id));
        return before - waiting.size();
    }
    int revoke(String id) {
        int before = size();
        cancel(id);
        running.keySet().removeIf(l -> l.id.equals(id));
        return before - size();
    }
    public boolean reorder(String id, int priority) {
        boolean found = false;
        for (int i=0; i<waiting.size(); i++) {
            Line l = waiting.get(i);
            if (l.id.equals(id)) {
                waiting.set(i,new Line(id,l.number,priority,l.ticks));
                found = true;
            }
        }
        waiting.sort(Comparator.comparingInt(Line::priority));
        return found;
    }

    /** Tick every locked line once. A mature slot waits at zero until a dispatch permit is available. */
    void advance(long tick, int capacity, int permits, Predicate<String> frozen, Consumer<Line> dispatch) {
        require(tick >= 0 && capacity >= 0 && permits > 0);
        if (tick <= lastTick) return;
        lastTick = tick;
        if (active() < capacity) {
            waiting.removeIf(line -> {
                if (active() >= capacity || frozen.test(line.id)) return false;
                require(running.putIfAbsent(line,0)==null);
                return true;
            });
        }
        var it=running.entrySet().iterator();
        while (it.hasNext()) {
            var slot=it.next();
            Line line=slot.getKey();
            if (frozen.test(line.id)) continue;
            if (slot.getValue() < line.ticks) slot.setValue(slot.getValue()+1);
            if (slot.getValue() == line.ticks && permits > 0) {
                it.remove();
                permits--;
                dispatch.accept(line);
            }
        }
    }
}
