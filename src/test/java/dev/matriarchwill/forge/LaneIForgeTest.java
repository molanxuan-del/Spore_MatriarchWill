package dev.matriarchwill.forge;

import dev.matriarchwill.registry.BombardReceipt;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.util.List;
import net.minecraft.nbt.CompoundTag;
import static dev.matriarchwill.core.Protocol.*;
import static dev.matriarchwill.forge.LaneIAssemblyTest.*;

/** Round-trip real services and native CompoundTag without constructing a server. */
public final class LaneIForgeTest {
    private LaneIForgeTest() {}
    private static QueenAssembly load(QueenData data) {
        var a=new QueenAssembly(host(data.auth()),data.ledger(),data.bindDomains());
        data.active(a);
        return a;
    }
    private static JsonObject section(CompoundTag tag,String key) {
        return JsonParser.parseString(new String(tag.getByteArray(key),StandardCharsets.UTF_8)).getAsJsonObject();
    }
    private static void section(CompoundTag tag,String key,JsonObject tree) {
        tag.putByteArray(key,tree.toString().getBytes(StandardCharsets.UTF_8));
    }
    /** Old saves omitted both plan coordinates and, before supply routes, the routing quote. */
    private static void legacyOrder(CompoundTag original,int keys) {
        assert section(original,"setup_config_snapshot").size()==keys;
        for (boolean uncertain:List.of(false,true)) {
            var copy=original.copy();
            var production=section(copy,"production");
            var plan=object(object(object(production,"orders"),"hatch"),"plan");
            var details=object(object(plan,"price"),"details");
            for (String field:List.of("radius","center","local")) plan.remove(field);
            if (keys<129) for (String field:List.of("zone_tier","route_mode","distance_blocks","relay_hops",
                    "distance_surcharge_b","loss_ratio","in_coverage")) details.remove(field);
            if (uncertain) {
                details.addProperty("placement_mode","area");
                details.remove("radius");
            }
            section(copy,"production",production);
            var restored=QueenData.load(copy);
            assert !restored.quarantined();
            CompoundTag after;
            try (var a=load(restored)) {
                assert a.production.save().queue().active().get(0).elapsed()==8;
                run(a,11,422);
                assert a.production.deliveries().failedCount()==0 && a.production.needsReview("hatch")==uncertain;
                assert a.production.deliveries().deliveredCount()==(uncertain?0:1);
                assert a.production.queueLength()==(uncertain?1:0);
                after=restored.save(new CompoundTag());
            }
            var again=QueenData.load(after);
            assert !again.quarantined();
            try (var a=load(again)) {
                assert a.production.needsReview("hatch")==uncertain;
                a.core.start(423);
                if (uncertain) {
                    var page=ok(a,"deploy_and_produce","frozen","{'action':'queue_list'}").privateResult();
                    assert page.toString().contains("pending_review") && a.core.balance().reservedB()>=8*FIXED_SCALE;
                    long held=a.core.balance().reservedB();
                    ok(a,"deploy_and_produce","cancel","{'action':'queue_cancel','queue_id':'hatch'}");
                    assert a.core.balance().reservedB()==held-8*FIXED_SCALE;
                }
                a.core.end();
                assert !a.production.needsReview("hatch") && a.production.queueLength()==0;
                assert a.production.deliveries().deliveredCount()==(uncertain?0:1);
            }
        }
        System.out.println("PASS E03 CompoundTag "+keys+" old order delivered once or kept for review, reload and cancellation");
    }
    private static void legacy(CompoundTag snapshot) {
        CompoundTag old=snapshot.copy();
        var legacyMind=section(old,"mind_receipts");
        legacyMind.remove("shipments");
        for (var raw:legacyMind.getAsJsonArray("nodes")) raw.getAsJsonObject().remove("lost");
        section(old,"mind_receipts",legacyMind);
        var config=section(old,"setup_config_snapshot");
        for(String key : List.of("blind_species_discovery","cost_organ_sinker","cost_organ_sinker_e")) config.remove(key);
        assert config.size()==129;
        section(old,"setup_config_snapshot",config);
        var patch2=QueenData.load(old);
        assert !patch2.quarantined() && patch2.setupSnapshot().toJson().size()==132;
        legacyOrder(old,129);
        for(String key : List.of("supply_free_radius_blocks","supply_loss_step_blocks","supply_loss_per_step",
                "supply_loss_max","relay_hop_loss","relay_loss_max","transfer_speed_blocks_per_sec",
                "relay_speed_blocks_per_sec","transfer_min_delay_ticks","transfer_abort_loss_ratio")) config.remove(key);
        assert config.size()==119;
        section(old,"setup_config_snapshot",config);
        var patch1=QueenData.load(old);
        assert !patch1.quarantined() && patch1.setupSnapshot().toJson().size()==132;
        legacyOrder(old,119);
        config.keySet().removeIf(k -> k.startsWith("cradle_") || k.startsWith("hatch_") || k.equals("cost_organ_cradle_e"));
        config.addProperty("cradle_tribute_b_per_min",6);
        config.addProperty("hatch_base_rate",6);
        config.addProperty("hatch_per_cradle",2);
        config.addProperty("hatch_max_cradles",3);
        config.addProperty("hatch_normal",1);
        config.addProperty("hatch_evolved",2);
        config.addProperty("hatch_hyper",4);
        config.addProperty("hatch_calamity",12);
        assert config.size()==112;
        section(old,"setup_config_snapshot",config);
        var queue=section(old,"hatch_queue");
        var slot=queue.remove("active").getAsJsonArray().get(0).getAsJsonObject();
        var line=object(slot,"line");
        line.remove("ticks");
        line.addProperty("points",2);
        queue.add("running",line);
        queue.addProperty("progress",6*integer(slot,"elapsed"));
        section(old,"hatch_queue",queue);
        var production=section(old,"production");
        var plan=object(object(object(production,"orders"),"hatch"),"plan");
        plan.remove("durationTicks");
        plan.addProperty("progress",2);
        section(old,"production",production);
        var vault=section(old,"vault");
        var ledger=object(vault,"ledger");
        ledger.remove("cradleRemainder");
        object(ledger,"sources").add("CRADLE/legacy",parse("{'tick':8,'fraction':6}".replace((char)39,'"')));
        section(old,"vault",vault);
        legacyOrder(old,112);
        var restored=QueenData.load(old);
        assert !restored.quarantined() && restored.setupSnapshot().toJson().size()==132;
        try(var a=load(restored)) {
            assert a.production.save().queue().active().get(0).elapsed()==8;
            assert a.ledger.save().sources().get("CRADLE/legacy").fraction()==6*FIXED_SCALE;
            run(a,11,401);
            assert a.production.queueLength()==1;
            run(a,402,422);
            assert a.production.save().deliveries().delivered().size()==1;
        }
        for (String key:List.of("chest_close_delay_ticks","chest_open_bonus_cooling_per_sec","mind_cooling_per_sec")) config.remove(key);
        section(old,"setup_config_snapshot",config);
        assert !QueenData.load(old).quarantined();
        legacyOrder(old,109);
        config.remove("energy_initial");
        section(old,"setup_config_snapshot",config);
        assert QueenData.load(old).quarantined();
    }
    private static void restartParallel() {
        var data=new QueenData();
        String ref;
        CompoundTag save;
        try(var a=load(data)) {
            a.core.start(1);
            var one=ok(a,"deploy_and_produce","plant","{'action':'deploy_organ','kind':'cradle','placement':{'mode':'program'}}");
            ref=string(one.privateResult(),"entity_ref");
            ok(a,"deploy_and_produce","evolved",PRODUCE);
            ok(a,"deploy_and_produce","normal",PRODUCE.replace("knight","inf_human"));
            a.core.end();
            run(a,2,100);
            assert a.production.save().queue().active().size()==2;
            save=data.save(new CompoundTag());
        }
        var restored=QueenData.load(save);
        assert !restored.quarantined();
        try(var a=load(restored)) {
            assert a.core.balance().reservedB()==10*FIXED_SCALE;
            assert a.production.save().queue().active().stream().allMatch(x -> x.elapsed()==99);
            a.core.start(101);
            var receipt=ok(a,"deploy_and_produce","scrap","{'action':'recycle_organ','unit_ref':'"+ref+"'}");
            assert amount(receipt.privateResult(),"refunded_b")==48*FIXED_SCALE && a.world.entity(ref).isEmpty();
            a.core.end();
            run(a,102,200);
            assert a.production.queueLength()==2;
            run(a,201,211);
            assert a.production.queueLength()==1;
            assert a.production.save().deliveries().carriers().size()==1;
            save=restored.save(new CompoundTag());
        }
        try(var a=load(QueenData.load(save))) {
            assert amount(a.core.balance().json(),"refunded_b")==48*FIXED_SCALE;
            assert amount(a.core.balance().json(),"freed_energy_upkeep_per_min")==FIXED_SCALE;
            run(a,212,421);
            assert a.production.save().deliveries().delivered().size()==2;
            assert a.core.balance().reservedB()==0 && a.world.entity(ref).isEmpty();
            a.core.start(422);
            assert !send(a,"deploy_and_produce","twice","{'action':'recycle_organ','unit_ref':'"+ref+"'}",500).accepted();
            a.core.end();
        }
    }
    public static void main(String[] args) {
        restartParallel();
        var data=new QueenData();
        CompoundTag tag;
        long reservedB, reservedE;
        try (var a=load(data)) {
            a.core.start(1);
            ok(a,"assign_research","appoint","{'action':'assign','node_ref':'m1'}");
            ok(a,"set_mind_rule","rule","{'action':'upsert','node_ref':'m1','rule_kind':'alert','condition':{}}");
            ok(a,"manage_direct","direct","{'action':'assign_direct','unit_ref':'u2'}");
            ok(a,"manage_direct","elite","{'action':'mark_elite','unit_ref':'u2'}");
            ok(a,"manage_force","team","{'action':'create_team','team_ref':'a','unit_refs':['u1','u2']}");
            ok(a,"manage_force","rally","{'action':'set_rally','rally_ref':'r1','pos':{'x':1,'y':64,'z':1}}");
            ok(a,"edit_behavior","tpl",RULE);
            ok(a,"tune_mutation","batch",MUTATE);
            a.core.end();
            a.core.start(2);
            ok(a,"transfer_biomass","tx","{'transfers':[{'from':'vault','to':'m1','amount_b':'120001'}]}");
            ok(a,"deploy_and_produce","hatch",PRODUCE);
            ok(a,"vent_heat","open","{'action':'open'}");
            ok(a,"vent_heat","close","{'action':'close'}");
            ok(a,"schedule_wakeup","timer","{'action':'set','wake_tick':'1200'}");
            ((DriverWorld)a.world).uncertainShot=true;
            ok(a,"bombard_point","ambiguous",SHOT);
            a.core.end();
            run(a,3,10);
            assert a.fire.unknown("oambiguous");
            a.fire.cancel("oambiguous",10);
            tag=data.save(new CompoundTag());
            var shipments=object(section(tag,"mind_receipts"),"shipments").getAsJsonArray("pending");
            assert shipments.size()==1;
            var movement=shipments.get(0).getAsJsonObject();
            for(String field:List.of("transfer_id","from","to","amount_b","distance_loss_b","net_deliver_b",
                    "route_mode","relay_node_refs","start_tick","arrive_tick")) assert movement.has(field):field;
            assert movement.get("start_tick").getAsLong()==2 && movement.get("arrive_tick").getAsLong()==42;
            assert movement.get("net_deliver_b").getAsLong()==120001;
            for (var key : QueenData.Section.values()) assert tag.getByteArray(key.key()).length>2 : key;
            reservedB=a.core.balance().reservedB();
            reservedE=a.core.balance().reservedE();
            assert reservedB==20*FIXED_SCALE && reservedE==24*FIXED_SCALE;
        }
        legacy(tag);
        var restored=QueenData.load(tag);
        assert !restored.quarantined();
        try (var a=load(restored)) {
            assert a.core.balance().reservedB()==reservedB && a.core.balance().reservedE()==reservedE;
            assert a.core.auth().active() && a.core.ledger().size()==14;
            assert tick(a.core.overview().savePlan(),"wake_tick")==1200;
            assert a.legion.isDirect("u2") && a.legion.isElite("u2") && a.legion.expand("a").size()==2;
            assert a.legion.rally("r1").orElseThrow().x()==1;
            assert a.behavior.templateAvailable("tpl",1);
            assert a.fire.stopped("oambiguous") && a.fire.unknown("oambiguous");
            a.core.start(11);
            assert a.minds.researchNode().orElseThrow().equals("m1") && a.evolution.active("m1");
            var row=ok(a,"query_minds","funds","{}").privateResult().getAsJsonArray("minds").get(0).getAsJsonObject();
            assert amount(row,"balance_b")==12*FIXED_SCALE && a.minds.transfers().save().pending().size()==1 && integer(row,"active_rules_count")==1;
            var close=ok(a,"vent_heat","check","{'action':'status'}").privateResult();
            assert flag(close,"heat_opening") && tick(close,"close_ready_tick")==82 : close;
            var proof=new BombardReceipt("oambiguous","u1",1,false,false,null);
            a.fire.recordShot(proof,11);
            a.fire.recordShot(proof,11);
            assert a.core.balance().reservedB()==8*FIXED_SCALE && a.core.balance().reservedE()==0;
            a.core.end();
            run(a,12,41);
            assert a.minds.transfers().save().pending().size()==1;
            run(a,42,42);
            assert a.minds.transfers().save().pending().isEmpty();
            assert amount(a.minds.summary().get(0).getAsJsonObject(),"balance_b")==13*FIXED_SCALE+1;
            run(a,43,401);
            assert a.production.queueLength()==1;
            run(a,402,425);
            assert a.production.queueLength()==0 && a.core.balance().reservedB()==0;
            assert a.production.save().deliveries().delivered().size()==1;
            assert !a.core.balance().opening();
            assert !QueenData.load(restored.save(new CompoundTag())).quarantined();
        }
        System.out.println("Lane I PASS 109/112/119/129 upgrade, concurrent slots, post-restart refund, 13 populated NBT partitions, reservations, fractional mind, templates, batch, vent and hatch resume");
    }
}
