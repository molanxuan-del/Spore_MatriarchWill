package dev.matriarchwill.natural;

import dev.matriarchwill.api.EconomyService.IncomeSource;
import dev.matriarchwill.economy.QueenLedger;

/** Bracket the specific native +1 instruction, never a reload, initial balance or gift. */
public final class ProtoIncome {
    public interface Access {
        Observation read(Object source, IncomeSource kind);
        boolean takePoint(Object source, IncomeSource kind, int expected);
    }
    public record Observation(String ref, long tick, int points, boolean dormant) {}
    private record Pending(Object owner, IncomeSource kind, Observation before) {}
    private static volatile ProtoIncome active;
    private final QueenLedger ledger;
    private final Access access;
    private final ThreadLocal<Pending> pending = new ThreadLocal<>();
    public ProtoIncome(QueenLedger ledger, Access access) { this.ledger=ledger; this.access=access; }
    public static void install(ProtoIncome value) { active=value; }
    public static void observe(Object source, boolean after) { observe(source,IncomeSource.MIND,after); }
    public static void observe(Object source, IncomeSource kind, boolean after) {
        ProtoIncome instance = active;
        if (instance == null) return;
        Pending old = instance.pending.get();
        instance.pending.remove();
        try {
            Observation sample = instance.access.read(source,kind);
            if (sample == null || sample.dormant || sample.points < 0) return;
            if (!after) {
                instance.pending.set(new Pending(source,kind,sample));
                return;
            }
            if (old == null || old.owner != source || old.kind != kind || !old.before.ref.equals(sample.ref)
                    || old.before.tick != sample.tick || sample.points != (long)old.before.points+1) return;
            instance.ledger.tribute(kind,sample.ref,sample.tick,() -> instance.access.takePoint(source,kind,sample.points));
        } catch (RuntimeException | LinkageError unavailable) {
            // Never interrupt native income or fall back to a guessed balance.
        }
    }
}
