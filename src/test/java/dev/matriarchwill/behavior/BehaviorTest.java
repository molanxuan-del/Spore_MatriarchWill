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
        w.priorityContainer = false;
        assert !w.engine.permitsGrief(w,point,w,1,true);
        w.priorityContainer = true;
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
        assert w.events.size() == 1; // No physical contact, no hardness oracle.
        w.claim = false;
        paid(w,trial(wall),20,10);
        var projectile = new BehaviorEngine.Contact(w,w,point,"up",1,"projectile","spore:flesh_bomb",HardnessTier.MEDIUM,"mind",false);
        assert w.engine.attempt(w.engine.update(c,true).get(0),c,projectile,result -> {
            assert w.events.size() == 1;
            result.accept(new BehaviorEngine.Result(ContactOutcome.BROKEN,3));
            result.accept(new BehaviorEngine.Result(ContactOutcome.BROKEN,3));
        });
        assert w.events.size() == 2;
        w.connected = false;
        assert w.engine.update(c,false).isEmpty();
        w.connected = true;
        var ratio = hold.replace("'always','params':{}","'self_hp_ratio_lt','params':{'value':0.3}");
        paid(w,trial(ratio),6,3);
        assert w.engine.update(c,true).size() == 1;
        assert w.blocks.findCondition("self_net_hp_loss_ge").orElseThrow().evaluate(c,parse("{\"window_ticks\":20,\"ratio_or_hp\":0.3}"));
        assert !w.call("edit_behavior",trial(hold).replace("'u'","'v'")).accepted();
        paid(w,"{'action':'compare'}",0,0);
        reservation();
        history();
        gates();
        specificBlocks();
        System.out.println("BehaviorTest PASS");
    }

    static void specificBlocks() throws Exception {
        var w=new LaneDWorld();
        String pref="{'target_preference':'specific_blocks','target_blocks':";
        String selectors="['create:andesite_casing','#forge:ores']";
        String specific=pref+selectors+"}";
        for (var action:List.of("breach_path","bombard_wall")) {
            var schema=w.blocks.findAction(action).orElseThrow().paramSchema();
            var names=object(object(schema,"properties"),"target_blocks");
            assert integer(names,"maxItems")==16 && integer(object(names,"items"),"maxLength")==128;
            String atLimit="a:"+"b".repeat(126);
            for (var invalid:List.of("{'target_preference':'specific_blocks'}",pref+"[]}",pref+"['bad id']}",
                    pref+"['UPPER:block']}",pref+"['#forge:']}",pref+"[':stone']}",pref+"[true]}",
                    pref+"['"+atLimit+"c']}",pref+"["+"'a:b',".repeat(16)+"'a:b']}",
                    "{'target_blocks':"+selectors+"}",
                    "{'target_preference':'blocking_only','target_blocks':"+selectors+"}")) {
                var rejected=w.call("edit_behavior",trial(rule(action,invalid)));
                assert rejected.error()==PublicError.INVALID_REQUEST && rejected.chargedE()==0 : invalid;
            }
            w.ok("edit_behavior",trial(rule(action,"{'target_preference':'blocking_only','target_blocks':[]}")));
            w.ok("edit_behavior",trial(rule(action,pref+"["+"'a:b',".repeat(15)+"'"+atLimit+"']}")));
            w.caps=Set.of(CAN_MOVE,HAS_RANGED);
            assert w.call("edit_behavior",trial(rule(action,specific))).error()==PublicError.CAPABILITY_UNAVAILABLE;
            w.caps=EnumSet.allOf(UnitCapability.class);
            w.ok("edit_behavior",trial(rule(action,specific)));
        }
        var params=parse(specific.replace((char)39,'"'));
        var point=new BlockPos(0,0,0);
        var adjacent=new BlockPos(1,0,0);
        assert StructureGriefGuard.sightRange(false,48)==12 && StructureGriefGuard.sightRange(true,48)==24;
        assert StructureGriefGuard.sightRange(false,8)==8 && StructureGriefGuard.sightRange(true,16)==16;
        assert StructureGriefGuard.exposed(point,point,12,12,.5);
        assert !StructureGriefGuard.exposed(point,adjacent,4,12,1);
        assert !StructureGriefGuard.exposed(point,null,4,12,1);
        assert !StructureGriefGuard.exposed(point,point,12.1,12,1);
        assert !StructureGriefGuard.exposed(point,point,6,12,-1);
        for (var mode:GriefMode.values()) {
            w.mode(mode.wire());
            w.material="create:andesite_casing";
            w.inventory=false;
            w.proof=StructureGriefGuard.Evidence.VISIBLE;
            assert w.guard.permitsAction(w,point,w,1,params,mode);
            int reads=w.materialReads;
            for (var lack:List.of(StructureGriefGuard.Evidence.NONE,StructureGriefGuard.Evidence.OBSTRUCTION,
                    StructureGriefGuard.Evidence.AUTHORIZED_POINT)) {
                w.proof=lack;
                assert !w.guard.permitsAction(w,point,w,0,params,mode);
            }
            w.proof=StructureGriefGuard.Evidence.VISIBLE;
            w.loaded=false;
            assert !w.guard.permitsAction(w,point,w,0,params,mode);
            w.loaded=true;
            assert w.materialReads==reads;
            w.grief=false;
            assert !w.guard.permitsAction(w,point,w,0,params,mode);
            w.grief=true;
            w.claim=true;
            assert !w.guard.permitsAction(w,point,w,0,params,mode);
            w.claim=false;
            w.material="minecraft:iron_ore";
            assert !w.guard.permitsAction(w,point,w,0,params,mode);
            w.tags=Set.of("forge:ores");
            assert w.guard.permitsAction(w,point,w,0,params,mode);
            w.strength=-1;
            assert !w.guard.permitsAction(w,point,w,0,params,mode);
            w.strength=1;
            for (var id:List.of("bedrock","barrier","command_block","end_portal_frame")) {
                w.material="minecraft:"+id;
                assert !w.guard.permitsAction(w,point,w,0,params,mode);
            }
            w.tags=Set.of();
            w.material="create:andesite_casing";
            w.inventory=true;
            assert w.guard.permitsAction(w,point,w,1,params,mode)==(mode!=GriefMode.SAFE_BASE);
            assert w.guard.permitsAction(w,point,w,0,params,mode);
            for (var id:List.of("minecraft:chest","minecraft:red_bed","minecraft:respawn_anchor","mod:protected_core")) {
                w.material=id;
                var core=parse(specific.replace("create:andesite_casing",id).replace((char)39,'"'));
                w.proof=StructureGriefGuard.Evidence.VISIBLE;
                assert w.guard.permitsAction(w,adjacent,w,0,core,mode)==(mode==GriefMode.HARDCORE);
                w.proof=StructureGriefGuard.Evidence.VISIBLE_OBSTRUCTION;
                assert w.guard.permitsAction(w,adjacent,w,0,core,mode)==(mode!=GriefMode.SAFE_BASE);
            }
        }
        w.mode("standard");
        w.material="create:andesite_casing";
        w.inventory=false;
        for (var action:List.of("breach_path","bombard_wall")) {
            w.ok("edit_behavior",trial(rule(action,specific)));
            var c=context(w);
            var d=w.engine.update(c,true).get(0);
            boolean shot=action.equals("bombard_wall");
            var actual=new BehaviorEngine.Contact(w,w,point,"north",shot?1:0,shot?"projectile":"break",
                    shot?"spore:flesh_bomb":null,HardnessTier.HARD,"mind",false);
            w.proof=StructureGriefGuard.Evidence.NONE;
            int before=w.events.size();
            assert !w.engine.attempt(d,c,actual,result -> { throw new AssertionError(); });
            assert w.events.size()==before;
            w.proof=StructureGriefGuard.Evidence.VISIBLE;
            assert w.engine.attempt(d,c,actual,result -> result.accept(new BehaviorEngine.Result(ContactOutcome.BROKEN,1)));
            assert w.events.size()==before+1;
        }
        System.out.println("PASS specific_blocks 2 actions, ID/tag, first hit, 12/24, 3 modes, 4 protected cores, vetoes");
    }

    static void reservation() throws Exception {
        var w = new LaneDWorld();
        String hold = rule("hold_position","{}");
        paid(w,template("tpl",hold),24,12);
        var auth = new dev.matriarchwill.forge.SessionAuthManager();
        auth.setup(null);
        assert auth.claim(UUID.randomUUID(),"minecraft:overworld",false);
        var pipeline = new ToolPipeline(w.tools,() -> w.config,auth,w,event -> true,new IdempotencyLedger(),null,
                new ToolPipeline.Gates() {
                    public boolean canReplay(ToolContext c,Envelope.ToolResult r) { return true; }
                });
        var args = parse("{\"action\":\"template_reserve\",\"template_id\":\"tpl\",\"expected_rev\":1}");
        for (int i=1;i<=2;i++) {
            var req = new Envelope.ToolRequest(auth.scopes().sessionEpoch(),"reserve"+i,"edit_behavior",null,
                    null,null,null,100,0,0,args);
            var result = pipeline.submit(req,i);
            assert result.accepted() && flag(result.privateResult(),"available")
                    && integer(result.privateResult(),"reserved_count")==i : result;
            assert pipeline.submit(req,i+1).replay() && w.engine.reservedCount("tpl",1)==i;
        }
        assert !w.engine.lockForProduction("job","tpl",2,1);
        assert !w.engine.lockForProduction("job","tpl",1,3);
        assert w.engine.lockForProduction("job","tpl",1,2);
        assert w.engine.lockForProduction("job","tpl",1,2) && !w.engine.lockForProduction("other","tpl",1,1);
        var restored = new LaneDWorld();
        restored.engine.restore(w.engine.snapshot());
        assert !restored.engine.consumeProductionLock("job","u","spore:knight");
        assert restored.engine.consumeProductionLock("job","u",w.kind);
        assert !restored.engine.consumeProductionLock("job","u",w.kind);
        assert restored.engine.releaseProductionLock("job") && !restored.engine.releaseProductionLock("job");
        assert restored.engine.reservedCount("tpl",1)==1 && !restored.engine.consumeProductionLock("job","v",w.kind);
        var off = w.ok("edit_behavior","{'action':'template_withdraw','template_id':'tpl','expected_rev':1}");
        assert !flag(off,"available") && integer(off,"rev")==2;
        assert w.call("edit_behavior",args.toString()).error()==PublicError.STALE_ORDER;
        var on = w.ok("edit_behavior","{'action':'template_update','template_id':'tpl','expected_rev':2,'rules':"+hold+"}");
        assert flag(on,"available") && integer(on,"rev")==3 && !w.engine.templateAvailable("tpl",1);
        assert !w.engine.consumeProductionLock("job","u",w.kind);
    }
    static RuleEvalContext facts(LaneDWorld w,long now,String json) {
        return new RuleEvalContext("u",now,EnumSet.allOf(SensoryChannel.class),w.caps,w.config,
                parse(json.replace((char)39,(char)34)));
    }
    static void history() throws Exception {
        var w = new LaneDWorld();
        var hold = rule("hold_position","{}");
        String unseen = hold.replace("'always','params':{}","'target_unseen_ticks_ge','params':{'ticks':40}");
        w.ok("edit_behavior",trial(unseen));
        assert w.engine.update(facts(w,1,"{'target_ref':'a','unseen_ticks':80}"),true).isEmpty();
        assert w.engine.update(facts(w,2,"{'visible':true,'target_ref':'a'}"),true).isEmpty();
        for (int i=3;i<42;i++) assert w.engine.update(facts(w,i,"{}"),true).isEmpty();
        assert w.engine.update(facts(w,42,"{}"),true).size()==1;
        assert w.engine.update(facts(w,43,"{'target_ref':'b'}"),true).isEmpty();
        assert w.engine.update(facts(w,44,"{'target_ref':'a'}"),true).size()==1;
        w.connected=false;
        assert w.engine.update(facts(w,45,"{}"),false).isEmpty();
        w.connected=true;
        assert w.engine.update(facts(w,46,"{'target_ref':'a'}"),true).isEmpty();
        String first=hold.replace("'always','params':{}","'cooldown_elapsed','params':{'ticks':20}");
        String second=first.replace("priority':1","priority':2").replace("'hold_position','params':{}",
                "'emit_alert','params':{'tag':'breach','cooldown_ticks':20}");
        w.ok("edit_behavior",trial(first.substring(0,first.length()-1)+","+second.substring(1)));
        assert w.engine.update(facts(w,50,"{}"),true).isEmpty();
        assert w.engine.update(facts(w,69,"{'elapsed_ticks':999}"),true).isEmpty();
        var skipped = w.engine.update(facts(w,70,"{}"),true).get(0);
        var fired = w.engine.update(facts(w,71,"{}"),true).get(0);
        assert !w.engine.executed(skipped,71) && fired.actionId().equals("hold_position") && w.engine.executed(fired,71);
        var alert = w.engine.update(facts(w,72,"{}"),true).get(0);
        assert !w.engine.emitAlert(alert,"mind",72,(node,unit,tag,now) -> false);
        assert w.engine.emitAlert(alert,"mind",72,(node,unit,tag,now) ->
                node.equals("mind") && unit.equals("u") && tag.equals("breach") && now==72);
        assert !w.engine.emitAlert(alert,"mind",72,(node,unit,tag,now) -> { throw new AssertionError(); });
        assert w.engine.update(facts(w,73,"{}"),true).isEmpty();
        assert w.engine.update(facts(w,91,"{}"),true).get(0).actionId().equals("hold_position");
    }
    static void gates() throws Exception {
        var w = new LaneDWorld();
        w.engine.speciesDiscovered(s -> false);
        var hidden = w.ok("edit_behavior","{'action':'list_blocks','species':'spore:howitzer'}").toString();
        assert !hidden.contains("supported") && !hidden.contains("bombard_wall") && !hidden.contains("kite_at_range");
        w.engine.speciesDiscovered(s -> true);
        assert w.ok("edit_behavior","{'action':'list_blocks','species':'spore:howitzer'}").toString().contains("bombard_wall");
        w.caps=Set.of(CAN_MOVE);
        String los = rule("hold_position","{}").replace("'always'","'path_or_los_blocked'");
        assert w.call("edit_behavior",trial(los)).error()==PublicError.CAPABILITY_UNAVAILABLE;
        w.caps=EnumSet.allOf(UnitCapability.class);
        w.ok("edit_behavior",trial(los));
        assert w.engine.update(facts(w,1,"{'block_distance':1}"),true).isEmpty();
        assert !w.engine.update(facts(w,2,"{'los_blocked':true,'block_distance':1}"),true).isEmpty();
        var mind=w.blocks.findCondition("mind_contact_burst_ge").orElseThrow();
        var evidence=facts(w,2,"{'mind_contacts':[{'event_id':'a','kind':'block_contact','age':1},"
                +"{'event_id':'a','kind':'block_contact','age':1},{'event_id':'b','kind':'vibration','age':2}]}");
        assert mind.evaluate(evidence,parse("{\"window_ticks\":3,\"count\":2}"));
        assert !mind.evaluate(evidence,parse("{\"window_ticks\":2,\"count\":2}"));
        for (boolean melee : List.of(true,false)) for (boolean ranged : List.of(true,false)) {
            w.ok("edit_behavior",trial(rule("toggle_native_attack","{'melee':"+melee+",'ranged':"+ranged+"}")));
            var policy=DefaultBehaviorBlocks.AttackPolicy.from(w.engine.update(facts(w,3,"{}"),true).get(0));
            assert policy.meleeAllowed()==melee && policy.rangedAllowed()==ranged;
        }
        w.ok("edit_behavior",trial(rule("bombard_wall","{'max_salvos':1}")));
        var c=facts(w,4,"{}");
        var d=w.engine.update(c,true).get(0);
        var contact=new BehaviorEngine.Contact(w,w,new BlockPos(0,0,0),"up",1,"projectile","bolt",HardnessTier.HARD,"m",false);
        assert !w.engine.attemptConfirmed(d,c,"jobA",contact,report -> false);
        assert w.engine.attemptConfirmed(d,c,"jobA",contact,report -> true);
        assert !w.engine.attemptConfirmed(d,c,"jobA",contact,report -> true);
        assert w.engine.attemptConfirmed(d,c,"jobB",contact,report -> true) && w.events.isEmpty();
        assert w.call("edit_behavior",template("mine",rule("breach_path","{}")).replace("howitzer","sinker"))
                .error()==PublicError.CAPABILITY_UNAVAILABLE;
    }
}
