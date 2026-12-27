package dev.matriarchwill.tactics;

import dev.matriarchwill.tactics.FormationPlanner.Point;
import java.util.*;

/** Current witnesses are replaced every tick. Last contact is a value, never a live entity. */
public final class FocusTracker {
    public record Sighting(String ref, Point pos, boolean infected, boolean nativeAllowed) {
        public boolean targetable(boolean indiscriminate) { return !infected && (nativeAllowed || indiscriminate); }
    }
    public record Aim(String visibleRef, Point point) {}
    private Point last;
    public Optional<Aim> update(List<String> focus, Collection<Sighting> seen, Point center,
                                double radius, boolean indiscriminate) {
        for (String ref : focus) for (Sighting s : seen) {
            if (s.ref.equals(ref) && s.targetable(indiscriminate) && s.pos.distance(center) <= radius) {
                last = s.pos;
                return Optional.of(new Aim(s.ref,last));
            }
        }
        return last == null ? Optional.empty() : Optional.of(new Aim(null,last));
    }
}
