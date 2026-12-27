package dev.matriarchwill.natural;

import java.util.*;

/** Observe only native candidates. Integration validates ownership and actual links after RETURN. */
public final class NaturalLink {
    public interface Port {
        boolean linked(Object source);
        void scanned(Object source, List<Object> candidates);
    }
    private static volatile Port active;
    private NaturalLink() {}
    public static void install(Port value) { active=value; }
    public static Scan begin(Object source) {
        Port port = active;
        return port != null && port.linked(source) ? new Scan(source,port) : null;
    }
    public static final class Scan {
        private final Object source;
        private final Port port;
        private final List<Object> candidates = new ArrayList<>();
        private Scan(Object source, Port port) { this.source=source; this.port=port; }
        public void observe(Object unit) { if (unit != null) candidates.add(unit); }
        public void finish() {
            if (active == port && port.linked(source)) port.scanned(source,List.copyOf(candidates));
        }
    }
}
