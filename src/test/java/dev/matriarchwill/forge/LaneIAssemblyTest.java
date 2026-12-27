package dev.matriarchwill.forge;

import com.google.gson.*;
import dev.matriarchwill.api.EventBusSink;
import dev.matriarchwill.config.GovernanceSnapshot;
import dev.matriarchwill.core.*;
import dev.matriarchwill.core.Envelope.*;
import dev.matriarchwill.registry.*;
import java.nio.file.Path;
import java.util.*;
import static dev.matriarchwill.core.Protocol.*;

/** No game classes or synthetic tool handlers. All commands enter the same production pipeline. */
public final class LaneIAssemblyTest {
    private LaneIAssemblyTest() {}
    private static final Set<String> exercised=new TreeSet<>();
    static final String SHOT="{'shooters':['u1'],'aim':{'kind':'XYZ','x':14,'y':64,'z':2},'max_rounds':2}";
    static final String PRODUCE="{'action':'produce','species':'spore:knight','placement':{'mode':'program'}}";
    static final String RULE="{'action':'template_create','template_id':'tpl','species':'spore:knight','rules':"
            +"[{'priority':1,'conditions':[{'id':'always','params':{}}],'actions':[{'id':'hold_position','params':{}}]}]}";
    static final String MUTATE="{'action':'bias','node_ref':'m1','source_species':'spore:inf_human','target_species':'spore:knight','level':1}";

    static GovernanceRegistry configuration() {
        var registry=new GovernanceRegistry();
        var json=GovernanceSnapshot.defaults().toJson();
        json.addProperty("energy_initial",160);
        json.addProperty("energy_base_cap",200);
        json.addProperty("vault_initial_b",1200);
        registry.register(GovernanceSnapshot.fromJson(json));
        return registry;
    }
    static DriverWorld host(SessionAuthManager auth) {
        if (auth.requiresSetup()) auth.setup(GriefMode.STANDARD);
        require(auth.claim(auth.owner()==null ? UUID.randomUUID() : auth.owner(),"minecraft:overworld",false));
        return new DriverWorld(Path.of("build-work","lane-i","offline"),auth,configuration());
    }
    static QueenAssembly assemble() {
        return new QueenAssembly(host(new SessionAuthManager()),new IdempotencyLedger(),Map.of());
    }
    static ToolResult send(QueenAssembly s,String op,String id,String json,long expiry) {
        boolean order=op.equals("order_force") || op.equals("bombard_point");
        var request=new ToolRequest(s.scope.sessionEpoch(),id,op,order ? "o"+id : null,order ? 0 : null,
                null,null,expiry,Long.MAX_VALUE,Long.MAX_VALUE,parse(json.replace((char)39,'"')));
        var reply=s.core.acceptDecoded(id,request);
        exercised.add(op);
        return reply;
    }
    static ToolResult ok(QueenAssembly s,String name,String id,String args) {
        var r=send(s,name,id,args,s.world.now+200);
        assert r.accepted() && r.error()==null : name+" "+r.toJson();
        return r;
    }
    static void run(QueenAssembly a,int start,int end) {
        for (int i=start;i<=end;i++) { a.core.start(i); a.core.end(); }
    }
    private static void allTools() {
        try (var a=assemble()) {
            assert a.tools.listSpecs().size()==31;
            for (var spec:a.tools.listSpecs()) {
                var handler=a.tools.find(spec.op());
                if (spec.layer().equals(ToolSpec.JAVA_BRIDGE)) assert handler.orElseThrow().spec()==spec;
                else assert handler.isEmpty();
            }
            assert a.blocks.listConditions().size()==16 && a.blocks.listActions().size()==12;
            a.core.start(1);
            var balance=ok(a,"balance","base","{}").publicResult();
            assert integer(balance,"online_minds")==2 && integer(balance,"direct_free")==6;
            assert amount(balance,"energy")==160*FIXED_SCALE+1800;
            var open=ok(a,"vent_heat","open","{'action':'open','reason':'never_publish_me'}");
            assert open.chargedB()==0 && open.chargedE()==0 && open.heatDelta()==0;
            assert flag(open.privateResult(),"heat_opening");
            assert reading(object(open.privateResult(),"cooling_breakdown"),"total_per_sec")==13;
            assert send(a,"vent_heat","invalid","{'action':'toggle'}",8).error()==PublicError.INVALID_REQUEST;
            ok(a,"schedule_wakeup","plan","{'action':'set','wake_tick':'2000'}");
            ok(a,"get_units","all","{}");
            ok(a,"observe_unit","eye","{'unit_ref':'u1'}");
            ok(a,"query_units","units","{'unit_refs':['u1','u2']}");
            ok(a,"list_images","list","{}");
            assert !a.core.hasCapacity();
            a.perception.stage(new EventBusSink.Event("damage1","damage","u1","m1",1,
                    parse("{\"hp_at_event\":20,\"hp_max\":20,\"net_hp_loss\":3,\"damage_kind\":\"melee\"}")));
            a.core.end();
            a.core.start(2);
            assert integer(ok(a,"catalog","events","{}").publicResult(),"total")==1;
            var first=ok(a,"read_intel","read","{'mode':'events','event_ids':['damage1']}");
            assert first.chargedE()==FIXED_SCALE;
            assert ok(a,"read_intel","again","{'mode':'events','event_ids':['damage1']}").chargedE()==0;
            for (String op:List.of("capture_image","read_image")) {
                var r=send(a,op,op,op.startsWith("capture") ? "{'unit_ref':'u1'}" : "{'image_id':'missing'}",3);
                var expected=op.equals("capture_image") ? PublicError.RENDERER_UNAVAILABLE : PublicError.NOT_AVAILABLE;
                assert !r.accepted() && r.error()==expected && r.chargedE()==0 && r.heatDelta()==0 : r.toJson();
            }
            ok(a,"query_minds","nodes","{}");
            ok(a,"transfer_biomass","tx","{'transfers':[{'from':'vault','to':'m1','amount_b':'120001'}]}");
            ok(a,"support_mind","pulse","{'node_ref':'m1','ability':'observe_pulse','params':{}}");
            a.core.end();
            a.core.start(3);
            ok(a,"assign_research","appoint","{'action':'assign','node_ref':'m1'}");
            ok(a,"set_mind_rule","rule","{'action':'upsert','rule_kind':'alert','node_ref':'m1','condition':{}}");
            ok(a,"manage_direct","direct","{'action':'assign_direct','unit_ref':'u2'}");
            ok(a,"manage_direct","mark","{'action':'mark_elite','unit_ref':'u2'}");
            ok(a,"manage_force","group","{'action':'create_team','team_ref':'team','unit_refs':['u2','u1']}");
            ok(a,"edit_behavior","newTemplate",RULE);
            ok(a,"tune_mutation","bias",MUTATE);
            ok(a,"order_force","command","{'order_type':'guard','scope':{'team_ref':'team'}}");
            a.core.end();
            assert a.legion.orderOf("u2").equals("ocommand") && a.legion.orderOf("u1").equals("ocommand");
            a.legion.retireOrders("u2");
            a.evolution.recordSuccessor("u2","u3",3);
            a.evolution.recordSuccessor("u2","u1",3);
            a.core.start(4);
            ok(a,"order_status","report","{'action':'status'}");
            ok(a,"deploy_and_produce","produce",PRODUCE);
            ok(a,"bombard_point","fire",SHOT);
            a.core.end();
            assert a.legion.isElite("u3") && a.legion.isDirect("u3") && !a.legion.isElite("u1");
            assert !a.legion.isDirect("u2") && a.legion.orderOf("u3")==null && a.legion.orderOf("u1").equals("ocommand");
            assert a.fire.roundsFired("ofire")==1;
            assert a.core.balance().reservedB()==20*FIXED_SCALE;
            assert !a.core.panels().toString().contains("never_publish_me");
            assert exercised.size()==24 : exercised;
        }
    }
    private static void expiry() {
        try (var a=assemble()) {
            a.core.start(1);
            ((DriverWorld)a.world).uncertainShot=true;
            assert send(a,"bombard_point","ambiguous",SHOT,3).accepted();
            a.core.end();
            run(a,2,4);
            assert a.fire.unknown("oambiguous") && a.fire.stopped("oambiguous");
            assert a.core.balance().reservedB()==12*FIXED_SCALE && a.core.balance().reservedE()==24*FIXED_SCALE;
            var proof=new BombardReceipt("oambiguous","u1",1,true,false,null);
            long balance=a.ledger.energy();
            a.fire.recordShot(proof,5);
            a.fire.recordShot(proof,5);
            assert balance-a.ledger.energy()==24*FIXED_SCALE && a.core.balance().heat()==12;
            assert a.core.balance().reservedB()==0 && a.core.balance().reservedE()==0;
        }
        try (var a=assemble()) {
            a.core.start(1);
            assert send(a,"deploy_and_produce","hatch",PRODUCE,201).accepted();
            a.core.end();
            run(a,2,400);
            assert a.production.queueLength()==1 && a.core.balance().reservedB()==8*FIXED_SCALE;
            run(a,401,422);
            assert a.production.queueLength()==0 && a.core.balance().reservedB()==0;
            assert a.ledger.biomass()==1200*FIXED_SCALE+422*2000L-8*FIXED_SCALE;
            assert a.production.save().deliveries().delivered().size()==1 && !a.production.needsReview("hatch");
            a.core.start(423);
            long before=a.ledger.biomass();
            var missing=send(a,"deploy_and_produce","empty","{'action':'deploy_organ','kind':'spore:verva','placement':{'mode':'program'}}",424);
            assert !missing.accepted() && before==a.ledger.biomass();
            var shell=ok(a,"deploy_and_produce","dome","{'action':'build_shell','placement':{'mode':'program'}}");
            assert shell.chargedB()==100*FIXED_SCALE && shell.chargedE()==10*FIXED_SCALE;
            assert integer(shell.privateResult(),"built_wombs")==1;
            a.core.end();
        }
    }

    public static void main(String[] args) {
        if (!LaneIAssemblyTest.class.desiredAssertionStatus()) throw new IllegalStateException("Enable assertions");
        allTools();
        expiry();
        System.out.println("Lane I PASS 24 handlers, 16/12 blocks, migration retirement, unknown shot, 400-tick hatch, Womb only");
    }
}
