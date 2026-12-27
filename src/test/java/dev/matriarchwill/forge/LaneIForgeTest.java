package dev.matriarchwill.forge;

import dev.matriarchwill.registry.BombardReceipt;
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
    public static void main(String[] args) {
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
            for (var key : QueenData.Section.values()) assert tag.getByteArray(key.key()).length>2 : key;
            reservedB=a.core.balance().reservedB();
            reservedE=a.core.balance().reservedE();
            assert reservedB==20*FIXED_SCALE && reservedE==24*FIXED_SCALE;
        }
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
            assert amount(row,"balance_b")==13*FIXED_SCALE+1 && integer(row,"active_rules_count")==1;
            var close=ok(a,"vent_heat","check","{'action':'status'}").privateResult();
            assert flag(close,"heat_opening") && tick(close,"close_ready_tick")==82 : close;
            var proof=new BombardReceipt("oambiguous","u1",1,false,false,null);
            a.fire.recordShot(proof,11);
            a.fire.recordShot(proof,11);
            assert a.core.balance().reservedB()==8*FIXED_SCALE && a.core.balance().reservedE()==0;
            a.core.end();
            run(a,12,401);
            assert a.production.queueLength()==1;
            run(a,402,425);
            assert a.production.queueLength()==0 && a.core.balance().reservedB()==0;
            assert a.production.save().deliveries().delivered().size()==1;
            assert !a.core.balance().opening();
            assert !QueenData.load(restored.save(new CompoundTag())).quarantined();
        }
        System.out.println("Lane I PASS 13 populated NBT partitions, reservations, fractional mind, templates, batch, vent and hatch resume");
    }
}
