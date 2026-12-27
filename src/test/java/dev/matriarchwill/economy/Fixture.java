package dev.matriarchwill.economy;

import com.google.gson.*;
import dev.matriarchwill.api.WorldBridgePort;
import dev.matriarchwill.config.GovernanceSnapshot;
import dev.matriarchwill.core.Envelope.*;
import dev.matriarchwill.mind.*;
import dev.matriarchwill.registry.*;
import java.io.IOException;
import java.util.*;
import static dev.matriarchwill.core.Protocol.*;

public final class Fixture implements WorldBridgePort, MindRuleEngine.Actions {
    public final ToolRegistry registry;
    public GovernanceSnapshot config = GovernanceSnapshot.defaults();
    public final QueenLedger ledger;
    public final MindNetworkManager minds;
    public int alerts, spawned, captures, retreats;
    public boolean writable = true;
    public boolean uncertain;
    public int writes,uncertainAt;
    public long now=1;
    public Fixture() throws IOException {
        registry=ToolRegistry.loadManifest();
        ledger=new QueenLedger(registry,()->config);
        minds=new MindNetworkManager(registry,()->config,ledger,(before,after)->{
            writes++;
            if (uncertain || writes==uncertainAt) throw new ProtocolException(PublicError.PENDING_REVIEW);
            return writable;
        },this,null);
        minds.queen("overworld",new BlockPos(0,0,0));
        ledger.incomeRoute((ref,g) -> minds.toVault(minds.activeSample(ref).map(MindNetworkManager.Sample::pos)
                .orElse(new BlockPos(0,0,0)),g));
        ledger.handlers().forEach(registry::register);
        minds.handlers().forEach(registry::register);
    }
    public void node(String ref, int b, int reserved, boolean dormant) {
        minds.sample(new MindNetworkManager.Sample(ref,"region","overworld",new BlockPos(600,0,0),true,
                dormant,b*FIXED_SCALE,reserved*FIXED_SCALE,now));
    }
    public ToolContext context(String op, String req, JsonObject input) {
        return new ToolContext(new ReignScopes("world","session","queen"),
                new ToolRequest("session",req,op,null,null,null,null,100000,Long.MAX_VALUE,Long.MAX_VALUE,input),
                now,config,this,event->true);
    }
    public ToolOutcome call(String op, String req, String input) {
        var a = parse(input.replace((char)39,(char)34));
        var c = context(op,req,a);
        var h = registry.find(op).orElseThrow();
        var q = h.quote(c,a);
        if (!q.permitted()) return ToolOutcome.rejected(q.error());
        boolean paid = q.costB()!=0 || q.costE()!=0;
        var t = paid ? ledger.reserve(c,q) : new BudgetReservation(req,req,0,0,q.expiresTick());
        var out = h.execute(c,a,t);
        if (paid) {
            if (out.accepted()) ledger.settle(t,out);
            else ledger.release(t);
        }
        return out;
    }
    public void requireMainThread() {}
    public Optional<Object> level(String dim) { return Optional.empty(); }
    public Optional<Object> entity(String ref) { return Optional.empty(); }
    public Optional<String> knownRef(Object entity) { return Optional.empty(); }
    public boolean isLoaded(Object level, BlockPos pos) { return false; }
    public boolean mobGriefing(Object level) { return false; }
    public void alert(String region, String kind, long tick) { alerts++; }
    public boolean renderer=true, revoked;
    public boolean captureAvailable(String node) { return renderer; }
    public String capturedEye;
    public boolean captureAvailable(String node,String eye) { return renderer && (eye==null || eye.equals("vigil")); }
    public boolean canRevokeOrder(String node,String unit,String rally) { return true; }
    public boolean retreat(String node,String unit,String rally,boolean revoke) { revoked=revoke; return retreat(node,unit,rally); }
    public boolean capture(String node, JsonObject condition, long tick) { capturedEye=condition.has("unit_ref")?id(condition,"unit_ref"):null; captures++; return true; }
    public long unitCost(String species, GovernanceSnapshot g) { return 2*FIXED_SCALE; }
    public int reinforce(String node,String species,int limit) { spawned+=limit; return limit; }
    public boolean retreat(String node,String unit,String rally) { retreats++; return true; }
}
