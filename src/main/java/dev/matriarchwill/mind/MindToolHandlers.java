package dev.matriarchwill.mind;

import com.google.gson.JsonObject;
import dev.matriarchwill.core.Envelope.*;
import dev.matriarchwill.economy.QueenLedger;
import dev.matriarchwill.registry.*;
import java.util.List;
import java.util.stream.StreamSupport;
import java.util.stream.Stream;
import static dev.matriarchwill.core.Protocol.*;
import static dev.matriarchwill.config.GovernanceSnapshot.toFixed;

public record MindToolHandlers(ToolSpec spec, MindNetworkManager network, QueenLedger ledger)
        implements QueenToolHandler {
    static List<QueenToolHandler> create(ToolRegistry registry, MindNetworkManager network, QueenLedger ledger) {
        return Stream.of("query_minds","transfer_biomass","set_mind_rule","assign_research","support_mind")
                .<QueenToolHandler>map(op -> new MindToolHandlers(registry.spec(op).orElseThrow(),network,ledger)).toList();
    }
    @Override public ToolQuote quote(ToolContext c, JsonObject a) {
        var g = c.governance();
        try {
            if (op().equals("support_mind")) return network.support().quote(c,
                    network.active(id(a,"node_ref")).sample,string(a,"ability"),object(a,"params"));
            if (op().equals("set_mind_rule")) network.rules().validate(a,c.request().requestId(),c.nowTick(),g);
            int fee = switch (op()) {
                case "query_minds" -> 0;
                case "assign_research" -> g.costAssignResearchE();
                case "transfer_biomass" -> {
                    if (network.transfers().replay(c,a)) yield 0;
                    network.transfers().preflight(c,a);
                    yield g.costTransferE();
                }
                case "set_mind_rule" -> !string(a,"action").equals("upsert") ? 0 : switch (string(a,"rule_kind")) {
                    case "alert", "low_balance_alert" -> g.costRuleAlertE();
                    case "auto_capture" -> g.costRuleAutoCaptureE();
                    case "local_contingency" -> g.costRuleContingencyE();
                    default -> throw invalid();
                };
                default -> throw invalid();
            };
            return new ToolQuote(0,toFixed(fee),(float)(fee*g.heatPerEnergy()),c.request().expiresTick(),null,new JsonObject());
        } catch (ProtocolException ex) { return ToolQuote.denied(ex.error()); }
    }
    @Override public ToolOutcome execute(ToolContext c, JsonObject a, BudgetReservation t) {
        try {
            var q = quote(c,a);
            if (!q.permitted()) return ToolOutcome.rejected(q.error());
            require(ledger.authorized(c,t) && q.costB() == t.reservedB() && q.costE() == t.reservedE());
            if (op().equals("support_mind")) return network.support().apply(c,
                    network.active(id(a,"node_ref")).sample,string(a,"ability"),object(a,"params"),t);
            JsonObject result = switch (op()) {
                case "query_minds" -> network.query(a);
                case "transfer_biomass" -> network.transfers().batch(c,a);
                case "set_mind_rule" -> {
                    network.rules().bindReign(c.scopes().queenEpoch());
                    yield network.rules().manage(a,c.request().requestId(),c.nowTick());
                }
                case "assign_research" -> network.assign(a);
                default -> throw invalid();
            };
            if (op().equals("transfer_biomass") && StreamSupport.stream(result.getAsJsonArray("results").spliterator(),false)
                    .noneMatch(v -> string(v.getAsJsonObject(),"status").equals("in_transit"))) {
                if (result.has("pending_review")) {
                    // A review locks the native debit only. No confirmed dispatch means no operation fee.
                    if (t.reservedE()>0) ledger.unreserve(t,0,t.reservedE());
                    return new ToolOutcome(true,true,null,null,null,0,0,0,PublicError.PENDING_REVIEW,new JsonObject(),result);
                }
                return new ToolOutcome(false,null,false,null,null,0,0,0,PublicError.NOT_AVAILABLE,new JsonObject(),result);
            }
            Integer rev = result.has("rev") ? integer(result,"rev") : null;
            return new ToolOutcome(true,true,op().equals("transfer_biomass") ? null : Boolean.TRUE,null,rev,q.costB(),q.costE(),q.heatDelta(),result.has("pending_review") ? PublicError.PENDING_REVIEW : null,new JsonObject(),result);
        } catch (ProtocolException ex) { return ToolOutcome.rejected(ex.error()); }
    }
}
