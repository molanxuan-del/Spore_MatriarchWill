package dev.matriarchwill.economy;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import static dev.matriarchwill.core.Protocol.*;

/** Register proven base debits only. A native salvage event consumes the same right. */
public final class RecycleGuard {
    private final Map<String,Long> paid = new HashMap<>();

    void newReign() { paid.clear(); }
    Map<String,Long> save() { return Map.copyOf(paid); }
    void restore(Map<String,Long> saved) { saved.forEach(this::produced); }

    public void produced(String unit, long paidBase) {
        require(paidBase >= 0);
        paid.putIfAbsent(id(unit), paidBase);
    }
    public boolean holds(String ref) { return paid.getOrDefault(ref,0L)>0; }
    long claim(String unit, boolean nativeSalvage, double ratio) {
        Long base = paid.put(id(unit), 0L);
        if (base == null || nativeSalvage) return 0;
        return BigDecimal.valueOf(base).multiply(BigDecimal.valueOf(Math.min(0.6, ratio))).longValue();
    }
}
