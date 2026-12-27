package dev.matriarchwill.forge;

import com.google.gson.JsonObject;
import dev.matriarchwill.config.GovernanceSnapshot;
import dev.matriarchwill.core.*;
import dev.matriarchwill.core.Envelope.ToolResult;
import dev.matriarchwill.registry.GovernanceRegistry;
import java.nio.file.Path;
import java.util.*;
import static dev.matriarchwill.core.Protocol.*;
import static dev.matriarchwill.forge.LaneIAssemblyTest.*;

/** Commands, funding, physical carrier identity and receipts use the production service graph. */
public final class LaneISlotsTest {
    private static final long S=FIXED_SCALE;
    private static final String OP="deploy_and_produce";
    private static final String LIST="{'action':'queue_list'}";
    private static final String PLACE=",'placement':{'mode':'program'}";
    private static final String CRADLE="{'action':'deploy_organ','kind':'cradle'"+PLACE;
    private LaneISlotsTest() {}

    private static QueenAssembly world() {
        var settings=configuration();
        var json=settings.current().toJson();
        json.addProperty("vault_initial_b",1800);
        settings.register(GovernanceSnapshot.fromJson(json));
        var auth=new SessionAuthManager();
        auth.setup(GriefMode.STANDARD);
        require(auth.claim(UUID.randomUUID(),"minecraft:overworld",false));
        return new QueenAssembly(new DriverWorld(Path.of("build-work","lane-i","offline"),auth,settings),
                new IdempotencyLedger(),Map.of());
    }
    private static void configure(QueenAssembly a,String name,int amount) {
        var json=a.config.current().toJson();
        json.addProperty(name,amount);
        ((GovernanceRegistry)a.config).register(GovernanceSnapshot.fromJson(json));
    }
    private static String produce(String species,int n) {
        return "{'action':'produce','species':'spore:"+species+"','count':"+n+PLACE+"}";
    }
    private static String recycle(String ref) {
        return "{'action':'recycle_organ','unit_ref':'"+ref+"'}";
    }
    private static ToolResult organ(QueenAssembly a,String id,int n) {
        return ok(a,OP,id,CRADLE+",'count':"+n+"}");
    }
    private static void timing(int cradles) {
        try(var a=world()) {
            a.core.start(1);
            if(cradles>0) {
                var built=organ(a,"plant",cradles);
                assert built.chargedB()==80*cradles*S && built.chargedE()==10*cradles*S;
                assert built.heatDelta()==5*cradles;
            }
            String[] types={"inf_human","knight","worker","wendigo","sieger"};
            int[] ticks={200,400,500,800,2400};
            for(int i=0;i<types.length;i++) {
                int count=cradles==0 ? 1 : i==4 ? 4 : i<2 ? 2 : 1;
                var result=ok(a,OP,"row"+i,produce(types[i],count));
                var quote=object(result.privateResult(),"quote");
                assert integer(quote,"hatch_ticks")==ticks[i];
                assert string(quote,"carrier_kind").equals(i==4 ? "spore:reconstructor" : "spore:verva");
                assert amount(quote,"content_e")==0;
                if(i==4) assert amount(quote,"content_b")==count*100*S;
            }
            a.core.end();
            run(a,2,2);
            int total=cradles==0?5:10;
            assert integer(a.core.balance().json(),"active_hatch_slots")==total;
            assert integer(a.core.balance().json(),"max_hatch_slots")==7+cradles;
            assert a.world.normalPreparationTicks("u1")==2400 && a.world.normalPreparationTicks("u3")==400;
            int first=3,delivered=0;
            for(int i=0;i<types.length;i++) {
                run(a,first,ticks[i]);
                assert a.production.save().deliveries().carriers().size()==delivered;
                run(a,ticks[i]+1,ticks[i]+1);
                first=ticks[i]+2;
                int count=cradles==0 ? 1 : i==4 ? 4 : i<2 ? 2 : 1;
                delivered+=count;
                var carriers=a.production.save().deliveries().carriers();
                assert carriers.size()==delivered;
                for (var e:carriers.entrySet()) if(e.getValue().equals("row"+i)) {
                    assert a.world.species(e.getKey()).equals(i==4 ? "spore:reconstructor" : "spore:verva");
                }
            }
            assert a.production.queueLength()==0 && a.core.balance().reservedB()==0;
            run(a,2402,2422);
            var products=a.production.save().deliveries().delivered().values();
            assert products.size()==total && products.stream().filter(x -> x.species().equals("spore:sieger")).count()==(cradles==0?1:4);
        }
    }
    private static void shrink() {
        try(var a=world()) {
            a.core.start(1);
            var receipt=organ(a,"cradles",10);
            String first=receipt.privateResult().getAsJsonArray("entity_refs").get(0).getAsString();
            ok(a,OP,"batch",produce("inf_human",20));
            a.core.end();
            a.core.start(2);
            var snapshot=ok(a,OP,"report",LIST).privateResult();
            assert integer(snapshot,"active_hatch_slots")==17 && integer(snapshot,"max_hatch_slots")==17;
            assert integer(snapshot,"queue_length")==20 && a.core.balance().reservedB()==40*S;
            assert snapshot.getAsJsonArray("queue").get(16).getAsJsonObject().get("locked").getAsBoolean();
            assert !snapshot.getAsJsonArray("queue").get(17).getAsJsonObject().get("locked").getAsBoolean();
            ok(a,OP,"promote","{'action':'queue_reorder','queue_id':'batch','new_priority':1}");
            var cancellation=ok(a,OP,"cancel","{'action':'queue_cancel','queue_id':'batch'}").privateResult();
            assert integer(cancellation,"cancelled_lines")==3 && flag(cancellation,"running_locked");
            assert a.core.balance().reservedB()==34*S;
            var removed=ok(a,OP,"remove",recycle(first)).privateResult();
            assert integer(removed,"max_hatch_slots")==16 && integer(removed,"active_hatch_slots")==17;
            assert amount(removed,"freed_energy_upkeep_per_min")==S;
            configure(a,"hatch_max_concurrent_slots",3);
            ok(a,OP,"tail",produce("knight",4));
            a.core.end();
            run(a,3,200);
            assert a.production.save().deliveries().carriers().isEmpty();
            assert integer(a.core.balance().json(),"active_hatch_slots")==17;
            assert integer(a.core.balance().json(),"max_hatch_slots")==3;
            for (int i=1;i<=5;i++) {
                run(a,200+i,200+i);
                assert a.production.save().deliveries().carriers().size()==Math.min(17,4*i);
            }
            assert a.production.queueLength()==4;
            run(a,206,206);
            assert integer(a.core.balance().json(),"active_hatch_slots")==3;
            assert a.core.balance().reservedB()==32*S;
            assert a.production.save().queue().active().stream().allMatch(slot -> slot.line().id().equals("tail"));
        }
    }
    private static void refunds() {
        try(var a=world()) {
            a.core.start(1);
            String place="{'mode':'exact','pos':{'x':12,'y':64,'z':0}}";
            var built=ok(a,OP,"exact","{'action':'deploy_organ','kind':'spore:cradle','placement':"+place+"}");
            assert built.chargedB()==90*S && built.chargedE()==15*S && built.heatDelta()==7.5f;
            String ref=string(built.privateResult(),"entity_ref");
            configure(a,"cost_organ_cradle",160);
            a.core.end();
            a.core.start(2);
            assert a.production.activeCradles()==1 && a.world.entity(ref).isPresent();
            assert a.core.balance().energy()==145*S+2*1800-100;
            assert integer(a.core.balance().json(),"max_hatch_slots")==8;
            long b=a.ledger.biomass(),e=a.ledger.energy();
            var result=ok(a,OP,"refund",recycle(ref));
            assert result.chargedE()==0 && result.chargedB()==0 && result.heatDelta()==0;
            assert amount(result.privateResult(),"refunded_b")==48*S && a.world.entity(ref).isEmpty();
            assert a.production.activeCradles()==0 && a.ledger.biomass()==b+48*S && a.ledger.energy()==e;
            assert a.ledger.recycle(ref,false)==0;
            assert send(a,OP,"refund",recycle(ref),202).replay();
            assert !send(a,OP,"second",recycle(ref),202).accepted();
            assert a.ledger.biomass()==b+48*S && a.ledger.energy()==e;
            var report=ok(a,OP,"report",LIST).privateResult();
            var totals=ok(a,"balance","balance","{}").publicResult();
            var panel=object(a.core.panels(),"production");
            for (var field:List.of("active_hatch_slots","max_hatch_slots","active_cradles","suspended_cradles",
                    "cradle_energy_upkeep_per_min","refunded_b","freed_energy_upkeep_per_min")) {
                assert report.get(field).equals(totals.get(field)) && panel.get(field).equals(totals.get(field)):field;
            }
            assert amount(report,"refunded_b")==48*S && amount(report,"freed_energy_upkeep_per_min")==S;
            var wild=ok(a,OP,"wild",recycle("v1"));
            assert amount(wild.privateResult(),"refunded_b")==0 && a.ledger.biomass()==b+48*S;
            assert !send(a,OP,"dead",recycle("v1"),202).accepted();
            a.core.end();
            run(a,3,3);
            assert a.ledger.energy()==e+1800;
        }
        try(var a=world()) {
            a.core.start(1);
            String ref=string(organ(a,"small",1).privateResult(),"entity_ref");
            assert a.ledger.transferIn(a.ledger.space()-S/2);
            var clipped=ok(a,OP,"clip",recycle(ref)).privateResult();
            assert amount(clipped,"refunded_b")==S/2 && a.ledger.space()==0;
            assert !send(a,OP,"twice",recycle(ref),201).accepted();
            a.core.end();
        }
    }
    private static void noEnergy() {
        try(var a=world()) {
            a.core.start(1);
            var ids=organ(a,"plants",3).privateResult().getAsJsonArray("entity_refs");
            String a1=ids.get(0).getAsString(), a2=ids.get(1).getAsString();
            ok(a,OP,"work",produce("inf_human",9));
            a.core.end();
            run(a,2,2);
            assert integer(a.core.balance().json(),"active_hatch_slots")==9;
            var cfg=(GovernanceRegistry)a.config;
            var paid=cfg.current();
            JsonObject zero=paid.toJson();
            zero.addProperty("energy_base_regen_per_sec",0.0);
            zero.addProperty("energy_per_mind_regen_per_sec",0.0);
            cfg.register(GovernanceSnapshot.fromJson(zero));
            assert a.ledger.spend(0,a.ledger.availableE());
            a.core.start(3);
            assert a.ledger.availableE()==0 && a.production.activeCradles()==0;
            assert a.world.entity(a1).isPresent() && a.world.entity(a2).isPresent();
            var idle=ok(a,OP,"idle",LIST).privateResult();
            assert integer(idle,"suspended_cradles")==3 && integer(idle,"max_hatch_slots")==7;
            assert integer(idle,"active_hatch_slots")==9 && amount(idle,"cradle_energy_upkeep_per_min")==0;
            var recycled=ok(a,OP,"freeWhenEmpty",recycle(a1)).privateResult();
            assert amount(recycled,"freed_energy_upkeep_per_min")==0 && amount(recycled,"refunded_b")==48*S;
            assert a.world.entity(a1).isEmpty() && a.ledger.energy()==0;
            assert !send(a,OP,"unfunded",CRADLE+"}",99).accepted();
            a.core.end();
            cfg.register(paid);
            run(a,4,4);
            assert a.ledger.availableE()==1600 && a.production.activeCradles()==2;
            assert a.world.entity(a2).isPresent() && a.ledger.maxHatchSlots()==9;
            run(a,5,200);
            assert a.production.save().deliveries().carriers().isEmpty();
            run(a,201,203);
            assert a.production.queueLength()==0 && a.core.balance().reservedB()==0;
        }
    }
    private static void ownership() {
        try (var a=world()) {
            var state=a.world.privateState();
            var facilities=state.getAsJsonArray("facilities");
            for(String name:List.of("wild","foreign","unloaded","offline")) {
                var wild=facilities.get(0).getAsJsonObject().deepCopy();
                wild.addProperty("ref",name);
                wild.addProperty("type","spore:cradle");
                wild.addProperty("id",100+facilities.size());
                wild.addProperty("incarnation",UUID.randomUUID().toString());
                if(name.equals("foreign")) wild.addProperty("reign","q_other");
                if(name.equals("unloaded")) object(wild,"point").addProperty("x",800);
                if(name.equals("offline")) wild.addProperty("linked",false);
                facilities.add(wild);
            }
            a.world.restorePrivate(state);
            a.core.start(1);
            assert a.production.onlineCradles()==1 && a.production.activeCradles()==1;
            for (String name:List.of("foreign","unloaded","offline")) {
                assert !send(a,OP,"deny"+name,recycle(name),99).accepted();
                assert a.world.entity(name).isPresent();
            }
            long before=a.ledger.biomass();
            var wild=ok(a,OP,"recycleWild",recycle("wild")).privateResult();
            assert amount(wild,"refunded_b")==0 && amount(wild,"freed_energy_upkeep_per_min")==S;
            assert a.world.entity("wild").isEmpty() && a.ledger.biomass()==before;
            String paid=string(organ(a,"made",1).privateResult(),"entity_ref");
            assert a.ledger.recycle(paid,true)==0;
            assert amount(ok(a,OP,"salvaged",recycle(paid)).privateResult(),"refunded_b")==0;
            assert a.ledger.biomass()==before-80*S;
            a.core.end();
        }
    }
    private static void validation() {
        try(var a=world()) {
            a.core.start(1);
            for(int n:new int[]{0,33}) assert send(a,OP,"bad"+n,produce("inf_human",n),99).error()==PublicError.INVALID_REQUEST;
            assert ok(a,OP,"max",produce("inf_human",32)).accepted();
            assert a.core.balance().reservedB()==64*S;
            ok(a,OP,"empty","{'action':'queue_cancel','queue_id':'max'}");
            assert a.core.balance().reservedB()==0;
            assert !send(a,OP,"missing","{'action':'recycle_organ'}",99).accepted();
            assert !send(a,OP,"badPlacement","{'action':'queue_list','placement':{'mode':'exact','pos':{'x':0,'y':0,'z':0}}}",99).accepted();
            assert !send(a,OP,"badProduce","{'action':'produce','species':'spore:knight'}",99).accepted();
            assert !send(a,OP,"malformed","{'action':'recycle_organ','unit_ref':'v1','count':2}",99).accepted();
            a.core.end();
            a.core.start(2);
            for(String ref:List.of("queen","u1","p1","m1","ghost")) {
                assert !send(a,OP,"no"+ref,recycle(ref),99).accepted();
            }
            assert a.world.entity("v1").isPresent();
            assert a.world.entity("queen").isPresent();
            var shell=ok(a,OP,"shell","{'action':'build_shell'"+PLACE+"}");
            String carrier=shell.privateResult().getAsJsonArray("carrier_refs").get(0).getAsString();
            assert !send(a,OP,"carrier",recycle(carrier),99).accepted();
            assert a.world.entity(carrier).isPresent();
            var directed=ok(a,OP,"directed","{'action':'quote','kind':'spore:reconstructor','species':'spore:sieger'"+PLACE+"}");
            assert integer(object(directed.privateResult(),"quote"),"hatch_ticks")==2400;
            a.core.end();
        }
    }
    public static void main(String[] args) {
        if (!LaneISlotsTest.class.desiredAssertionStatus()) throw new IllegalStateException("Enable assertions");
        timing(0);
        timing(10);
        shrink();
        refunds();
        noEnergy();
        ownership();
        validation();
        System.out.println("LaneISlotsTest PASS 0/10 cradles x 5 tiers, simultaneous Womb and Verwa, 20/32, shrink/throttle, proved refund and denied aliases");
    }
}
