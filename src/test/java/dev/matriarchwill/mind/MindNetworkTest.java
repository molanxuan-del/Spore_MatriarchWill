package dev.matriarchwill.mind;

import com.google.gson.JsonObject;
import dev.matriarchwill.config.GovernanceSnapshot;
import dev.matriarchwill.economy.Fixture;
import static dev.matriarchwill.core.Protocol.*;

public final class MindNetworkTest {
    private static final long S = FIXED_SCALE;
    private static long total(Fixture f) {
        return f.ledger.biomass()+f.minds.node("n1").balance+f.minds.node("n2").balance;
    }
    private static String leg(String from, String to, long b) {
        return "{'from':'"+from+"','to':'"+to+"','amount_b':'"+b+"'}";
    }
    private static String transfer(String... legs) { return "{'transfers':["+String.join(",",legs)+"]}"; }
    public static void main(String[] args) throws Exception {
        var f = new Fixture();
        f.minds.queen("overworld",new dev.matriarchwill.api.WorldBridgePort.BlockPos(600,0,0));
        f.node("n1",10,6,false); f.node("n2",3,0,false);
        long sum = total(f);
        String batch = transfer(leg("vault","n2",S+1),leg("n2","n1",2*S+1),leg("n1","vault",S+1));
        var result = f.call("transfer_biomass","move",batch);
        assert result.accepted() && result.chargedE()==S && result.applied()==null && total(f)==sum-(4*S+3);
        assert f.minds.node("n1").balance==9*S-1 && f.minds.node("n2").balance==S-1;
        assert f.minds.transfers().save().pending().size()==3;
        f.minds.tickStart(40);
        assert total(f)==sum-(4*S+3);
        f.minds.tickStart(41);
        f.minds.tickStart(41);
        f.now=42;
        assert f.minds.node("n1").balance==11*S && f.minds.node("n2").balance==2*S;
        var json = parse(batch.replace((char)39,(char)34));
        var replay = f.minds.transfers().batch(f.context("transfer_biomass","move",json),json);
        assert replay.equals(result.privateResult()) && f.minds.node("n2").balance==2*S;
        assert f.call("transfer_biomass","move",batch).privateResult().equals(replay);
        assert f.ledger.energy()==17*S && total(f)==sum;
        assert !f.call("transfer_biomass","move",transfer(leg("n2","vault",1))).accepted();
        assert !f.call("transfer_biomass","reserved",transfer(leg("n1","vault",5*S+1))).accepted();
        f.minds.offline("n2");
        assert !f.call("transfer_biomass","offline",transfer(leg("vault","n2",1))).accepted();
        var offline = f.call("query_minds","query","{'node_refs':['n2']}").privateResult()
                .getAsJsonArray("minds").get(0).getAsJsonObject();
        assert offline.size()==3 && offline.has("sampled_tick") && !offline.has("balance_b");
        f.node("n2",2,0,true);
        assert !f.call("transfer_biomass","sleep",transfer(leg("n2","n1",1))).accepted();
        assert total(f)==sum;
        f.node("n2",2,0,false);
        f.writable=false;
        assert !f.call("transfer_biomass","conflict",transfer(leg("n2","n1",1))).accepted() && total(f)==sum;
        f.writable=true;
        assert f.ledger.transferIn(f.ledger.space());
        assert !f.call("transfer_biomass","full",transfer(leg("n2","vault",1))).accepted();
        JsonObject g=f.config.toJson(); g.addProperty("cost_transfer_e",0);
        f.config=GovernanceSnapshot.fromJson(g);
        assert f.call("transfer_biomass","free",transfer(leg("vault","n1",1))).chargedE()==0;
        assert f.minds.node("n1").balance==11*S;
        f.minds.tickStart(f.now+40);
        f.now+=41;
        assert f.minds.node("n1").balance==11*S+1;
        assert f.call("assign_research","lab","{'action':'assign','node_ref':'n1'}").chargedE()==4*S;
        assert f.ledger.enroll("lastSoldier",new dev.matriarchwill.economy.UpkeepTracker.Member(
                dev.matriarchwill.core.UnitTier.EVOLVED,true,false,1));
        f.ledger.upkeep().leave("lastSoldier",false);
        f.minds.tickEnd(f.now);
        assert f.minds.researchNode().orElseThrow().equals("n1");
        Fixture restored=new Fixture();
        restored.minds.restore("queen",f.minds.save("queen"));
        assert restored.minds.researchNode().isEmpty();
        restored.now=f.now+1;
        restored.node("n1",11,6,false);
        assert restored.minds.researchNode().orElseThrow().equals("n1");
        assert restored.call("assign_research","revoke","{'action':'revoke','node_ref':'n1','expected_rev':1}").accepted();
        assert restored.minds.researchNode().isEmpty();
        f.minds.connected(false);
        assert f.minds.researchNode().isEmpty() && !f.call("transfer_biomass","down",batch).accepted();
        f.minds.connected(true);
        assert f.minds.researchNode().orElseThrow().equals("n1");
        f.minds.lost("n1");
        assert f.minds.researchNode().isEmpty();
        rules();
        System.out.println("MindNetworkTest passed");
    }
    private static void rules() throws Exception {
        Fixture f = new Fixture();
        String action = "{'action':'upsert','rule_kind':'local_contingency','condition':{'hit':true},"
                +"'contingency_action':{'kind':'local_reinforce','species':'spore:inf_human','count':5},"
                +"'budget_cap_b':'1200000','expires_tick':'100','max_uses':2,'cooldown_ticks':5,'node_ref':'";
        var signal = new JsonObject();
        signal.addProperty("hit",true);
        for(String ref:new String[]{"n1","n2"}) {
            f.node(ref,5,0,false);
            assert f.call("set_mind_rule",ref,action+ref+"'}").accepted();
            assert f.minds.node(ref).free()==0;
            f.minds.rules().signal(ref,"raid",signal);
        }
        long before = f.ledger.biomass();
        long energy = f.ledger.energy();
        f.minds.tickEnd(5);
        assert f.spawned==2 && f.alerts==1 && f.minds.node("n1").balance==S;
        assert f.ledger.biomass()==before && f.ledger.energy()==energy;
        f.minds.rules().signal("n2","raid",signal);
        f.minds.tickEnd(10);
        assert f.spawned==2;
        f.minds.reignChanged();
        f.minds.connected(true);
        f.node("n1",1,0,false);
        assert !f.minds.online("n1");
        f.now=11;
        f.node("n1",1,0,false); f.node("n2",5,0,false);
        f.minds.rules().signal("n2","raid2",signal);
        f.minds.tickEnd(15);
        assert f.spawned==2 && f.minds.node("n2").free()==5*S;
        for(String kind:new String[]{"auto_capture","alert","low_balance_alert"}) {
            String condition = kind.equals("low_balance_alert") ? "{'below_b':'1000000'}" : "{'hit':true}";
            assert f.call("set_mind_rule",kind,"{'action':'upsert','node_ref':'n1','rule_kind':'"+kind+"','condition':"+condition+"}").accepted();
        }
        f.minds.rules().signal("n1","raid3",signal);
        f.minds.tickEnd(20);
        assert f.captures==1 && f.alerts==3;
    }
}
