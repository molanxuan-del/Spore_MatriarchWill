package dev.matriarchwill.tactics;

import com.google.gson.*;
import dev.matriarchwill.config.GovernanceSnapshot;
import dev.matriarchwill.core.Envelope.*;
import dev.matriarchwill.fire.QueenHeat;
import dev.matriarchwill.registry.*;
import java.util.*;
import static dev.matriarchwill.core.Protocol.*;

/** Re-plan against the current main-thread state before committing a funded operation. */
public abstract class MilitaryToolHandlers implements QueenToolHandler {
    private final ToolSpec spec;

    protected MilitaryToolHandlers(ToolRegistry tools, String name) {
        spec = tools.spec(name).orElseThrow();
    }

    @Override public final ToolSpec spec() { return spec; }

    @FunctionalInterface public interface Commit {
        JsonObject apply(BudgetReservation ticket);
    }

    public record Plan(long biomass, long energy, boolean deferred, long preparationFixed, Commit commit) {
        public Plan(long b,long e,boolean deferred,Commit commit) { this(b,e,deferred,0,commit); }
        public static Plan roster(long preparationFixed,long energy,Commit commit) {
            require(preparationFixed >= 0);
            return new Plan(0,energy,false,preparationFixed,commit);
        }
        public Plan(long b, long e, Commit commit) { this(b, e, false, commit); }
        ToolQuote price(ToolContext c) {
            long b = Math.addExact(GovernanceSnapshot.toFixed(biomass),preparationFixed), e = GovernanceSnapshot.toFixed(energy);
            return new ToolQuote(b, e, QueenHeat.ordinary(c.governance(), e),
                    c.request().expiresTick(), null, new JsonObject());
        }
    }

    protected abstract Plan plan(ToolContext c, JsonObject args);

    private Plan checked(ToolContext c, JsonObject args) {
        c.world().requireMainThread();
        require(op().equals(c.request().op()));
        check(c.nowTick() < c.request().expiresTick(), PublicError.STALE_ORDER);
        return plan(c, args);
    }

    @Override public final ToolQuote quote(ToolContext c, JsonObject args) {
        try { return checked(c, args).price(c); }
        catch (ProtocolException ex) { return ToolQuote.denied(ex.error()); }
        catch (IllegalArgumentException | ArithmeticException ex) { return ToolQuote.denied(PublicError.INVALID_REQUEST); }
    }

    @Override public final ToolOutcome execute(ToolContext c, JsonObject args, BudgetReservation ticket) {
        try {
            Plan p = checked(c, args);
            ToolQuote q = p.price(c);
            check(ticket != null && ticket.requestId().equals(c.request().requestId())
                    && c.nowTick() < ticket.expiresTick() && ticket.reservedB() >= q.costB()
                    && ticket.reservedE() >= q.costE(), PublicError.BUDGET_LIMIT);
            check(q.costB() <= c.request().capB() && q.costE() <= c.request().capE(),PublicError.BUDGET_LIMIT);
            JsonObject data = p.commit.apply(ticket);
            if (p.preparationFixed > 0) data.addProperty("preparation_b",encodeFixed(p.preparationFixed));
            Integer rev = data.has("rev") ? integer(data, "rev") : null;
            boolean queued = p.deferred || op().equals("order_force");
            return new ToolOutcome(true, queued ? null : Boolean.TRUE, queued ? null : Boolean.TRUE,
                    null, rev, p.deferred ? 0 : q.costB(), p.deferred ? 0 : q.costE(),
                    p.deferred ? 0 : q.heatDelta(), null, new JsonObject(), data);
        } catch (ProtocolException ex) { return ToolOutcome.rejected(ex.error()); }
        catch (IllegalArgumentException | ArithmeticException ex) { return ToolOutcome.rejected(PublicError.INVALID_REQUEST); }
    }

    public static void check(boolean ok, PublicError code) {
        if (!ok) throw new ProtocolException(code);
    }

    public static String order(ToolContext c) {
        var request = c.request();
        check(request.expectedRev() == null || request.expectedRev() == 0, PublicError.STALE_ORDER);
        return request.orderId() == null ? request.requestId() : request.orderId();
    }

    public static long start(ToolContext c) {
        return c.request().startTick() == null ? c.nowTick() : Math.max(c.nowTick(), c.request().startTick());
    }

    public static long end(ToolContext c) {
        long end = c.request().expiresTick();
        if (c.request().endTick() != null) end = Math.min(end, c.request().endTick());
        check(end > start(c), PublicError.STALE_ORDER);
        return end;
    }

    public static List<String> refs(JsonObject a, String key) {
        require(a.has(key) && a.get(key).isJsonArray());
        Set<String> refs = new LinkedHashSet<>();
        for (var x : a.getAsJsonArray(key)) {
            require(x.isJsonPrimitive() && x.getAsJsonPrimitive().isString() && refs.add(id(x.getAsString())));
        }
        require(!refs.isEmpty() && refs.size() <= 256);
        return List.copyOf(refs);
    }

    public static JsonArray strings(Collection<String> values) {
        JsonArray a = new JsonArray();
        values.forEach(a::add);
        return a;
    }
}
