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
        windows();
        System.out.println("MindNetworkTest passed");
    }
    private static void windows() throws Exception {
        var f=new Fixture();
        f.node("n1",20,0,false);
        String prefix="{'action':'upsert','node_ref':'n1','rule_kind':'auto_capture','condition':";
        String capture=prefix+"{'window_ticks':20,'net_hp_loss_ge':0.3,'net_hp_loss_ratio_ge':0.3}}";
        long prior=f.ledger.energy();
        f.renderer=false;
        assert f.call("set_mind_rule","noimage",capture).error()==PublicError.CAPABILITY_UNAVAILABLE;
        f.renderer=true;
        for (var invalid:java.util.List.of("{'unknown':2}","{'hp_ratio_lt':2}","{'channel':'telepathy'}","{'window_ticks':0}",
                "{'kind':'hit'}","{'channel':'self_hp'}","{'hit':false}","{'kind':'damage','channel':'block_contact'}",
                "{'net_hp_loss_ge':2,'channel':'self_damage_event'}","{'hit':true,'contact_burst_ge':2}"))
            assert f.call("set_mind_rule","bad",prefix+invalid+"}").error()==PublicError.INVALID_REQUEST;
        String contingency="{'action':'upsert','node_ref':'n1','rule_kind':'local_contingency','condition':{'hp_ratio_lt':0.4},"
                +"'budget_cap_b':'1200000','expires_tick':'1000','max_uses':3,'cooldown_ticks':0,'contingency_action':";
        for (var bad:java.util.List.of("'spore:sieger','count':1","'unknown','count':1","'spore:knight','count':11",
                "'spore:knight','count':0","'spore:knight','count':1,'carrier_kind':'spore:reconstructor'"))
            assert !f.call("set_mind_rule","no",contingency+"{'kind':'local_reinforce','species':"+bad+"}}").accepted();
        assert prior==f.ledger.energy();
        assert f.call("set_mind_rule","blind",prefix+"{'unit_ref':'soldier'}}").error()==PublicError.CAPABILITY_UNAVAILABLE;
        assert prior==f.ledger.energy();
        assert f.call("set_mind_rule","capture",capture.replace("'window_ticks'","'unit_ref':'u','camera_ref':'vigil','window_ticks'")).accepted();
        var r=f.minds.rules();
        var damage=parse("{'unit_ref':'u','kind':'damage','hp_max':20,'net_hp_loss':3}".replace((char)39,(char)34));
        r.signal("n1","a",damage,1);
        f.minds.tickEnd(5);
        r.signal("n1","b",damage,19);
        r.signal("n1","other",new JsonObject(),20);
        f.minds.tickEnd(20);
        f.minds.tickEnd(25);
        assert f.captures==1 && "vigil".equals(f.capturedEye);
        r.signal("n1","c",damage,40);
        f.minds.tickEnd(40);
        assert f.captures==1;
        assert f.call("set_mind_rule","contact",prefix+"{'window_ticks':60,'contact_burst_ge':3}}").accepted();
        var contact=parse("{'unit_ref':'u','kind':'block_contact','pos':{'x':1,'y':2,'z':3}}".replace((char)39,(char)34));
        r.signal("n1","d",contact,41);
        r.signal("n1","e",contact,50);
        r.signal("n1","e",contact,50);
        contact.getAsJsonObject("pos").addProperty("x",2);
        r.signal("n1","f",contact,55);
        f.minds.tickEnd(55);
        assert f.captures==1;
        contact.getAsJsonObject("pos").addProperty("x",1);
        r.signal("n1","g",contact,99);
        f.minds.tickEnd(100);
        assert f.captures==2;
        assert f.call("set_mind_rule","retreat",contingency+"{'kind':'unit_retreat','unit_ref':'u','rally_ref':'r'}}").accepted();
        var live=r.save();
        long paid=f.ledger.energy();
        var replacement=contingency.replace("'hp_ratio_lt':0.4","'kind':'constructor_paid'")
                .replace("'node_ref'","'rule_id':'retreat','node_ref'")+"{'kind':'unit_retreat','unit_ref':'u','rally_ref':'r'}}";
        for (String input : java.util.List.of(replacement,
                "{'action':'upsert','rule_kind':'low_balance_alert','node_ref':'n1','rule_id':'retreat','condition':{'below_b':'0'}}")) {
            var invalid=f.call("set_mind_rule","refused",input);
            assert !invalid.accepted() && invalid.error()==PublicError.INVALID_REQUEST
                    && invalid.chargedB()==0 && invalid.chargedE()==0 && invalid.heatDelta()==0;
            assert paid==f.ledger.energy() && r.save().equals(live);
        }
        System.out.println("PASS E06 constructor without unit and below_b=0 refused, old rule retained, 0/0");
        var low=parse("{'unit_ref':'u','hp_ratio':0.3}".replace((char)39,(char)34));
        r.signal("n1","ev1",low,104);
        f.minds.tickEnd(105);
        assert f.retreats==1 && f.revoked && f.alerts==0 && r.receipts().get(0).status().equals("applied");
        f.minds.connected(false);
        f.minds.tickEnd(110);
        assert f.retreats==1;
        var restored=new Fixture();
        restored.minds.restore("queen",f.minds.save("queen"));
        restored.now=111;
        restored.node("n1",20,0,false);
        restored.minds.rules().signal("n1","ev1",low,111);
        restored.minds.tickEnd(115);
        assert restored.retreats==1 && restored.minds.rules().receipts().size()==2;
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
        assert f.spawned==2 && f.alerts==0 && f.minds.node("n1").balance==S;
        assert f.ledger.biomass()==before && f.ledger.energy()==energy;
        var receipt=f.minds.rules().receipts().get(0);
        assert receipt.confirmed()==2 && receipt.debitedB()==4*S && receipt.beforeB()==5*S && receipt.afterB()==S;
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
        f.minds.rules().signal("n1","raid3",signal,19);
        f.minds.tickEnd(20);
        assert f.captures==1 && f.alerts==2;
    }
}
