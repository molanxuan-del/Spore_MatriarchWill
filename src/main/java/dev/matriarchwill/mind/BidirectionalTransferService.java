package dev.matriarchwill.mind;

import com.google.gson.*;
import dev.matriarchwill.economy.QueenLedger;
import dev.matriarchwill.registry.ToolContext;
import java.util.*;
import java.math.BigInteger;
import static dev.matriarchwill.core.Protocol.*;

/** Each leg either moves exactly the requested amount or moves nothing. No income callbacks. */
public final class BidirectionalTransferService {
    private record Receipt(JsonObject args, JsonObject result) {}
    private final Map<QueenLedger.Key,Receipt> replay = new HashMap<>();
    private final MindNetworkManager network;
    private final QueenLedger ledger;
    BidirectionalTransferService(MindNetworkManager network, QueenLedger ledger) {
        this.network = network;
        this.ledger = ledger;
    }
    void clear() { replay.clear(); }
    boolean replay(ToolContext ctx, JsonObject args) {
        Receipt prior = replay.get(QueenLedger.Key.of(ctx));
        if (prior == null) return false;
        require(prior.args.equals(args));
        return true;
    }
    JsonObject batch(ToolContext ctx, JsonObject args) {
        var key = QueenLedger.Key.of(ctx);
        Receipt old = replay.get(key);
        if (old != null) {
            require(old.args.equals(args));
            return old.result.deepCopy();
        }
        var list = args.getAsJsonArray("transfers");
        require(list != null && list.size() >= 1 && list.size() <= 10);
        Set<String> touched = new HashSet<>();
        for (var entry : list) {
            var row = entry.getAsJsonObject();
            touched.add(id(row,"from"));
            touched.add(id(row,"to"));
            require(amount(row,"amount_b") > 0);
        }
        BigInteger before = total(touched);
        JsonArray results = new JsonArray();
        for (var entry : list) {
            JsonObject row = entry.getAsJsonObject();
            String from = id(row,"from"), to = id(row,"to");
            long b = amount(row,"amount_b");
            var result = new JsonObject();
            result.addProperty("from",from);
            result.addProperty("to",to);
            result.addProperty("requested_b",encodeFixed(b));
            boolean throughVault = from.equals("vault") || to.equals("vault");
            var node = network.node(from.equals("vault") ? to : from);
            long vaultBefore = ledger.biomass();
            long localBefore = node == null ? 0 : node.balance;
            PublicError error = move(from,to,b,ctx.nowTick());
            if (error == null && throughVault) {
                result.addProperty("vault_delta_b",Long.toString(ledger.biomass()-vaultBefore));
                result.addProperty("mind_delta_b",Long.toString(node.balance-localBefore));
            }
            result.addProperty("transferred_b",encodeFixed(error == null ? b : 0));
            result.addProperty("status", error == null ? "applied" : "rejected");
            if (error != null) result.addProperty("error",error.code());
            results.add(result);
        }
        JsonObject out = new JsonObject();
        out.add("results",results);
        out.addProperty("vault_after_b",encodeFixed(ledger.biomass()));
        boolean conserved = before.equals(total(touched));
        if (!conserved) throw new IllegalStateException("transfer reconciliation");
        out.addProperty("total_conserved",conserved);
        replay.put(key,new Receipt(args.deepCopy(),out.deepCopy()));
        return out;
    }
    private BigInteger total(Set<String> refs) {
        BigInteger sum = BigInteger.valueOf(ledger.biomass());
        for (String ref : refs) {
            var node = network.node(ref);
            if (node != null) sum = sum.add(BigInteger.valueOf(node.balance));
        }
        return sum;
    }
    private PublicError move(String from, String to, long b, long now) {
        if (from.equals(to)) return PublicError.INVALID_REQUEST;
        boolean debitVault = from.equals("vault"), creditVault = to.equals("vault");
        if ((!debitVault && !network.online(from)) || (!creditVault && !network.online(to))) return PublicError.NOT_AVAILABLE;
        var source = network.node(from);
        var dest = network.node(to);
        if (b > (debitVault ? ledger.availableB() : source.free()) ||
                b > (creditVault ? ledger.space() : Long.MAX_VALUE - dest.balance)) return PublicError.BUDGET_LIMIT;
        Map<String,Long> after = new HashMap<>();
        if (!debitVault) after.put(from,source.balance-b);
        if (!creditVault) after.put(to,dest.balance+b);
        if (!network.write(after,now)) return PublicError.NOT_AVAILABLE;
        // Single-threaded commit, no game callbacks between the checked legs.
        if (debitVault) require(ledger.spend(b,0));
        if (creditVault) require(ledger.transferIn(b));
        after.keySet().forEach(ref -> network.node(ref).transferred=now);
        return null;
    }
}
