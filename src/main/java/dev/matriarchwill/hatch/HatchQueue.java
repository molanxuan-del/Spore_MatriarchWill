package dev.matriarchwill.hatch;

import dev.matriarchwill.config.GovernanceSnapshot;
import java.util.*;
import static dev.matriarchwill.core.Protocol.*;

/** Progress numerator counts 1/1200 of a point. A tick never advances a second line. */
public final class HatchQueue {
    public record Line(String id, int number, int priority, int points) {
        public Line { require(alias(id) && number > 0 && priority >= 0 && points > 0); }
    }
    private final List<Line> waiting = new ArrayList<>();
    private Line running;
    private long progress, lastTick = -1;
    public record State(List<Line> waiting, Line running, long progress, long lastTick) {
        public State {
            waiting = List.copyOf(waiting);
            require(progress >= 0 && (running == null ? progress == 0 : progress < 1200L*running.points));
        }
    }
    State save() { return new State(waiting,running,progress,lastTick); }
    void restore(State state) {
        require(size()==0);
        waiting.addAll(state.waiting);
        running=state.running;
        progress=state.progress;
        lastTick=state.lastTick;
    }
    public void add(Line line) {
        int i=waiting.size();
        while (i>0 && waiting.get(i-1).priority>line.priority) i--;
        waiting.add(i,line);
    }
    public List<Line> lines() {
        var lines = new ArrayList<Line>();
        if (running != null) lines.add(running);
        lines.addAll(waiting);
        return List.copyOf(lines);
    }
    public Line running() { return running; }
    public long progress() { return progress; }
    public int size() { return waiting.size() + (running == null ? 0 : 1); }
    public int cancel(String id) {
        int before = waiting.size();
        waiting.removeIf(l -> l.id.equals(id));
        return before - waiting.size();
    }
    int revoke(String id) {
        int removed = cancel(id);
        if (running != null && running.id.equals(id)) {
            running = null;
            progress = 0;
            removed++;
        }
        return removed;
    }
    public boolean reorder(String id, int priority) {
        boolean found = false;
        for (int i=0; i<waiting.size(); i++) {
            Line l = waiting.get(i);
            if (l.id.equals(id)) {
                waiting.set(i,new Line(id,l.number,priority,l.points));
                found = true;
            }
        }
        waiting.sort(Comparator.comparingInt(Line::priority));
        return found;
    }
    public Optional<Line> advance(long tick, int cradles, GovernanceSnapshot g) {
        return advance(tick,cradles,g,id -> false);
    }
    Optional<Line> advance(long tick, int cradles, GovernanceSnapshot g, java.util.function.Predicate<String> frozen) {
        require(tick >= 0 && cradles >= 0);
        if (tick <= lastTick) return Optional.empty();
        lastTick = tick;
        if (running == null) {
            int i=0;
            while (i<waiting.size() && frozen.test(waiting.get(i).id)) i++;
            if (i==waiting.size()) return Optional.empty();
            running = waiting.remove(i);
        }
        if (frozen.test(running.id)) return Optional.empty();
        progress += g.hatchBaseRate() + (long)g.hatchPerCradle()*Math.min(cradles,g.hatchMaxCradles());
        if (progress < running.points*1200L) return Optional.empty();
        Line ready = running;
        running = null;
        progress = 0;
        return Optional.of(ready);
    }
}
