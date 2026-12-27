package dev.matriarchwill.api;

import dev.matriarchwill.core.Envelope.BudgetReservation;
import dev.matriarchwill.core.Envelope.ToolOutcome;
import dev.matriarchwill.core.Envelope.ToolQuote;
import dev.matriarchwill.registry.QueenToolHandler;
import dev.matriarchwill.registry.ToolContext;
import java.util.List;

/** Central ledger. Bind tickets to the authenticated reign and request. Ledger amounts use fixed units. */
public interface EconomyService {
    enum IncomeSource { MIND, CRADLE }

    /** Return handler implementations for balance. */
    List<QueenToolHandler> handlers();

    /** START after expiry, before admitting new commands. */
    void advance(long nowTick, int onlineMinds, int activeCradles);
    /** Verified native gains only, in native whole points. Never pass transfers or reloaded balances. */
    void recordNaturalIncome(String receiptId, IncomeSource source, String sourceRef, int gainedPoints, long nowTick);
    BudgetReservation reserve(ToolContext ctx, ToolQuote quote);
    /** Commit the proven debit once. Keep unresolved or deferred portions reserved. */
    void settle(BudgetReservation reservation, ToolOutcome outcome);
    /** Release only the unused part of a known ticket, idempotently. */
    void release(BudgetReservation reservation);
}
