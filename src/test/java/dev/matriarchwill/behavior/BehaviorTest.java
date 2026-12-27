package dev.matriarchwill.behavior;

import com.google.gson.*;
import dev.matriarchwill.api.WorldBridgePort.BlockPos;
import dev.matriarchwill.core.*;
import dev.matriarchwill.registry.*;
import dev.matriarchwill.tactics.LaneDWorld;
import java.util.*;
import static dev.matriarchwill.core.Protocol.*;
import static dev.matriarchwill.core.UnitCapability.*;

public final class BehaviorTest {
    static String rule(String action,String params) {
        return "[{'priority':1,'conditions':[{'id':'always','params':{}}],'actions':[{'id':'" + action + "','params':" + params + "}]}]";
    }
    static String trial(String rules) {
        return "{'action':'unit_rule','unit_ref':'u','rules':" + rules + "}";
    }
    static String template(String name,String rules) {
        return "{'action':'template_create','species':'spore:howitzer','template_id':'" + name + "','rules':" + rules + "}";
    }
    static RuleEvalContext context(LaneDWorld w) {
        return new RuleEvalContext("u",w.now,EnumSet.allOf(SensoryChannel.class),w.caps,w.config,
                parse("{\"hp\":4,\"hp_max\":20,\"losses\":[{\"age\":4,\"loss\":7}]}"));
    }
    static Envelope.ToolOutcome paid(LaneDWorld w,String body,long b,long e) {
        var out = w.call("edit_behavior",body);
        assert out.accepted() && out.chargedB() == b * FIXED_SCALE && out.chargedE() == e * FIXED_SCALE : body + out;
        return out;
    }

    public static void main(String[] args) throws Exception {
        var w = new LaneDWorld();
        var catalog = w.ok("edit_behavior","{'action':'list_blocks'}");
        assert catalog.getAsJsonArray("if").size() == 16 && catalog.getAsJsonArray("then").size() == 12;
        w.blocks.register(new ConditionBlock() {
            public String id() { return "extra"; }
            public JsonObject paramSchema() { return parse("{\"type\":\"object\",\"properties\":{}}"); }
            public Set<SensoryChannel> requiredChannels() { return Set.of(); }
            public boolean evaluate(RuleEvalContext c,JsonObject params) { return true; }
        });
        assert w.ok("edit_behavior","{'action':'list_blocks'}").getAsJsonArray("if").size() == 17;
        var breach = w.blocks.findAction("breach_path").orElseThrow();
        assert breach.supports(Set.of(CAN_EXPLODE)) && breach.supports(Set.of(CAN_BREAK_BLOCK))
                && !breach.supports(Set.of(CAN_MOVE));
        assert !w.blocks.findAction("bombard_wall").orElseThrow().supports(Set.of(HAS_RANGED));
        String hold = rule("hold_position","{}");
        String wall = rule("bombard_wall","{}");
        String smash = rule("breach_path","{'max_attempts':3}");
        String priority = rule("breach_path","{'target_preference':'visible_containers_or_beds'}");
        w.caps = Set.of(CAN_MOVE);
        assert w.call("edit_behavior",trial(wall)).error() == PublicError.CAPABILITY_UNAVAILABLE;
        w.caps = EnumSet.allOf(UnitCapability.class);
        assert w.call("edit_behavior",trial(priority)).error() == PublicError.PROTECTED_TARGET;
        assert !w.call("edit_behavior",trial(rule("breach_path","{'max_attempts':6}"))).accepted();
        assert !w.call("edit_behavior",trial(rule("hold_position","{'script':'x'}"))).accepted();
        var point = new BlockPos(0,0,0);
        w.inventory = true;
        assert w.engine.permitsGrief(w,point,w,1,false) && !w.engine.permitsGrief(w,point,w,1,true) && w.inspected == 0;
        w.mode("hardcore");
        assert w.engine.permitsGrief(w,point,w,1,true);
        w.proof = StructureGriefGuard.Evidence.NONE;
        assert !w.engine.permitsGrief(w,point,w,1,false);
        w.proof = StructureGriefGuard.Evidence.OBSTRUCTION;
        assert !w.engine.permitsGrief(w,point,w,1,true);
        w.proof = StructureGriefGuard.Evidence.VISIBLE;
        w.mode("safe_base");
        assert !w.engine.permitsGrief(w,point,w,1,false);
        assert w.engine.permitsGrief(w,point,w,0,false);
        assert !w.engine.permitsGrief(w,new BlockPos(1,0,0),w,0,false);
        for (var mode : GriefMode.values()) {
            w.mode(mode.wire());
            w.inventory = false;
            w.grief = false;
            assert !w.engine.permitsGrief(w,point,w,0,false);
            w.grief = true;
            w.claim = true;
            assert !w.engine.permitsGrief(w,point,w,0,false);
            w.claim = false;
        }
        w.mode("standard");
        paid(w,template("direct",wall),80,40);
        paid(w,trial(hold),6,3);
        paid(w,trial(hold.replace("priority':1","priority':5")),0,0);
        paid(w,template("fromTrial",hold),18,9);
        paid(w,"{'action':'template_update','template_id':'fromTrial','expected_rev':1,'rules':" + hold + "}",0,0);
        assert w.engine.templateAvailable("fromTrial",1);
        paid(w,"{'action':'template_reserve','template_id':'fromTrial','expected_rev':1}",0,0);
        w.newborn = false;
        assert !w.engine.bindReserved("fromTrial",1,"v");
        w.newborn = true;
        assert w.engine.bindReserved("fromTrial",1,"v") && !w.engine.bindReserved("fromTrial",1,"u");
        paid(w,"{'action':'template_withdraw','template_id':'fromTrial','expected_rev':1}",0,0);
        assert !w.engine.templateAvailable("fromTrial",1);
        var partial = template("part",smash).replace("{'action'","{'installment_pay':true,'action'");
        for (int i = 0; i < 4; i++) {
            paid(w,partial,i == 0 ? 80 : 0,10);
            assert w.engine.templateAvailable("part",1) == (i == 3);
        }
        w.online = false;
        assert w.engine.templateAvailable("part",1);
        assert !w.call("edit_behavior",template("offline",smash)).accepted();
        w.online = true;
        paid(w,trial(rule("flee_from_target","{'distance':8}")),12,6);
        paid(w,trial(smash),20,10);
        var c = context(w);
        var d = w.engine.update(c,true).get(0);
        var contact = new BehaviorEngine.Contact(w,w,point,"north",0,"break",null,HardnessTier.HARD,"mind",false);
        assert w.engine.attempt(d,c,contact,result -> result.accept(new BehaviorEngine.Result(ContactOutcome.RESISTED,1)));
        assert w.events.size() == 1 && string(w.events.get(0).payload(),"coarse_hardness").equals("hard");
        w.claim = true;
        assert !w.engine.attempt(d,c,contact,result -> { throw new AssertionError(); });
        assert string(w.events.get(1).payload(),"outcome").equals("protected");
        w.claim = false;
        paid(w,trial(wall),20,10);
        var projectile = new BehaviorEngine.Contact(w,w,point,"up",1,"projectile","spore:flesh_bomb",HardnessTier.MEDIUM,"mind",false);
        assert w.engine.attempt(w.engine.update(c,true).get(0),c,projectile,result -> {
            assert w.events.size() == 2;
            result.accept(new BehaviorEngine.Result(ContactOutcome.BROKEN,3));
            result.accept(new BehaviorEngine.Result(ContactOutcome.BROKEN,3));
        });
        assert w.events.size() == 3;
        w.connected = false;
        assert w.engine.update(c,false).isEmpty();
        w.connected = true;
        var ratio = hold.replace("'always','params':{}","'self_hp_ratio_lt','params':{'value':0.3}");
        paid(w,trial(ratio),6,3);
        assert w.engine.update(c,true).size() == 1;
        assert w.blocks.findCondition("self_net_hp_loss_ge").orElseThrow().evaluate(c,parse("{\"window_ticks\":20,\"ratio_or_hp\":0.3}"));
        assert !w.call("edit_behavior",trial(hold).replace("'u'","'v'")).accepted();
        paid(w,"{'action':'compare'}",0,0);
        System.out.println("BehaviorTest PASS");
    }
}
