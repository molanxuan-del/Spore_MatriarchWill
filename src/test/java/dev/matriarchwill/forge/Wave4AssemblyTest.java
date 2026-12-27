package dev.matriarchwill.forge;

import com.google.gson.JsonObject;
import dev.matriarchwill.api.EventBusSink;
import dev.matriarchwill.api.FeedbackService.Cue;
import dev.matriarchwill.config.GovernanceSnapshot;
import dev.matriarchwill.core.*;
import dev.matriarchwill.core.Envelope.ToolRequest;
import dev.matriarchwill.core.Envelope.ToolResult;
import dev.matriarchwill.registry.*;
import dev.matriarchwill.fire.BombardmentManager;
import dev.matriarchwill.fire.FireSupport;
import dev.matriarchwill.api.WorldBridgePort.BlockPos;
import dev.matriarchwill.tactics.FormationPlanner.Point;
import java.nio.file.*;
import java.util.*;
import static dev.matriarchwill.core.Protocol.*;
import static dev.matriarchwill.forge.LaneIAssemblyTest.*;

/** Cross-service regression cases on the same main-thread assembly that serves the file bridge. */
public final class Wave4AssemblyTest {
    private static final long S=FIXED_SCALE;
    private static final String DEPLOY="deploy_and_produce", EDIT="edit_behavior", INTEL="read_intel";
    private static final String MENTAL="{'mode':'mental_domain','target_ref':'p1'}";
    private static final String SEAT="{'action':'assign_direct','unit_ref':'u1'}";
    private static final String QUERY="{'unit_refs':['u1']}";
    private static final String RESEARCH="{'action':'assign','node_ref':'m1'}";
    private static final String RESERVE="{'action':'template_reserve','template_id':'tpl','expected_rev':1}";
    private static final String CUSTOM=PRODUCE.replace("'species':","'template_id':'tpl','template_ver':1,'species':");
    private static final String PLACE="{'mode':'program'}";
    private static final String SINKER="{'action':'deploy_organ','kind':'sinker','placement':"+PLACE+"}";
    private static final String UNIT_RULE="{'action':'unit_rule','unit_ref':'u1','rules':[{'priority':1,"
            +"'conditions':[{'id':'self_net_hp_loss_ge','params':{'window_ticks':20,'ratio_or_hp':0.3}}],"
            +"'actions':[{'id':'toggle_native_attack','params':{'melee':true,'ranged':false}},"
            +"{'id':'emit_alert','params':{'tag':'breach','cooldown_ticks':20}}]}]}";
    private static final String DAMAGE="{'hp_at_event':20,'hp_max':20,'net_hp_loss':6,'damage_kind':'melee'}";
    private Wave4AssemblyTest() {}
    private static DriverWorld.Actor actor(QueenAssembly a,String ref) {
        return (DriverWorld.Actor)a.world.entity(ref).orElseThrow();
    }
    private static JsonObject json(String text) { return parse(text.replace((char)39,'"')); }
    private static void configure(QueenAssembly a,String name,Object value) {
        var cfg=a.config.current().toJson();
        cfg.add(name,new com.google.gson.Gson().toJsonTree(value));
        ((GovernanceRegistry)a.config).register(GovernanceSnapshot.fromJson(cfg));
    }
    private static ToolResult limited(QueenAssembly a,String op,String id,String args,long b,long e) {
        return a.core.acceptDecoded(id,new ToolRequest(a.scope.sessionEpoch(),id,op,null,null,null,null,999,b,e,json(args)));
    }
    private static void domainAndSeats() {
        try (var a=assemble()) {
            a.core.start(1);
            var player=actor(a,"p1");
            var queen=actor(a,"queen");
            for (int x:List.of(256,-256)) for (int y:List.of(64,-64)) for (int z:List.of(256,-256)) {
                player.point=new Point(x,64+y,z);
                assert a.world.primary().isInMatriarchMentalDomain(queen,player);
                for (int i=0;i<3;i++) {
                    player.point=new Point(x+(i==0?Math.signum(x)*.001:0),64+y+(i==1?Math.signum(y)*.001:0),
                            z+(i==2?Math.signum(z)*.001:0));
                    assert !a.world.primary().isInMatriarchMentalDomain(queen,player);
                }
            }
            player.point=new Point(256,128,-256);
            var directory=ok(a,INTEL,"directory","{'mode':'mental_domain'}");
            assert directory.privateResult().getAsJsonArray("targets").size()==1 && directory.chargedE()==S;
            assert ok(a,INTEL,"corner",MENTAL).chargedE()==0;
            player.point=new Point(0,129,0);
            assert !send(a,INTEL,"tooHigh",MENTAL,201).accepted();
            assert !send(a,INTEL,"corner",MENTAL,201).accepted();
            player.point=new Point(0,64,0);
            player.spectator=true;
            assert !send(a,INTEL,"spectator",MENTAL,201).accepted();
            assert !send(a,INTEL,"directory","{'mode':'mental_domain'}",201).accepted();
            player.spectator=false;
            player.linked=false;
            assert !send(a,INTEL,"helmet",MENTAL,201).accepted();
            player.linked=true;
            player.dimension="minecraft:the_nether";
            assert !send(a,INTEL,"dimension",MENTAL,201).accepted();
            a.core.end();
            a.core.start(2);
            ok(a,"manage_direct","seat",SEAT);
            assert ok(a,"query_units","direct",QUERY).chargedE()==0;
            ok(a,"manage_direct","free",SEAT.replace("assign_direct","release_direct"));
            assert ok(a,"query_units","normal",QUERY).chargedE()==S;
            ok(a,"manage_direct","reseat",SEAT);
            actor(a,"u2").witnessed=false;
            a.core.end();
            a.core.start(3);
            var hidden=ok(a,"query_units","hidden","{'unit_refs':['u2']}");
            assert hidden.chargedE()==0 && hidden.privateResult().toString().contains("unknown");
            assert !hidden.privateResult().toString().contains("pos") && !hidden.privateResult().toString().contains("hp");
            configure(a,"cost_get_units_e",1);
            var view=Wire.view(a.core,3,"unavailable","manifest",new JsonObject());
            assert amount(object(parse(view.state()),"query_caps_e"),"get_units")==S;
            assert limited(a,"get_units","zero","{}",0,0).error()==PublicError.BUDGET_LIMIT;
            assert limited(a,"get_units","paid","{}",0,S).chargedE()==S;
            a.core.end();
        }
        System.out.println("PASS Q-02 R01 R03 R05 R48 corners, spectator, helmet, loss, seats, dynamic cap");
    }

    private static void receipts() {
        try (var a=assemble()) {
            a.core.start(1);
            var event=new EventBusSink.Event("hurt","damage","u1","m1",1,json(DAMAGE));
            a.perception.stage(event);
            a.perception.stage(event);
            a.core.end();
            var world=(DriverWorld)a.world;
            assert world.cueTick(Cue.FIRST_RECEIPT,"m1").orElseThrow()==1 && world.cueTick(Cue.FIRST_RECEIPT,"m2").isEmpty();
            assert a.recent("u1").size()==1;
            a.core.start(2);
            String args="{'mode':'events','event_ids':['hurt']}";
            var first=send(a,INTEL,"fresh",args,2000);
            assert first.accepted() && first.chargedE()==S;
            assert ok(a,INTEL,"repeat",args).chargedE()==0;
            assert world.cueTick(Cue.FIRST_RECEIPT,"m1").orElseThrow()==1;
            a.core.end();
            a.core.start(1201);
            assert integer(ok(a,"catalog","catalog","{}").publicResult(),"total")==0;
            assert !send(a,INTEL,"expired",args,2000).accepted();
            assert !send(a,INTEL,"fresh",args,2000).accepted();
            var pulse=ok(a,"support_mind","pulse","{'node_ref':'m1','ability':'observe_pulse','params':{}}");
            assert pulse.privateResult().getAsJsonArray("events").isEmpty() && pulse.chargedE()==0;
            a.core.end();
        }
        System.out.println("PASS R04 R34 first receipt at actual mind, read/replay/pulse expire together");
    }

    private static void prepare(QueenAssembly a) {
        ok(a,"assign_research","lab",RESEARCH);
        assert flag(ok(a,EDIT,"tpl",RULE).privateResult(),"available");
    }
    private static void templates() {
        var a=assemble();
        try {
            a.core.start(1);
            prepare(a);
            assert send(a,DEPLOY,"noQuota",CUSTOM,201).error()==PublicError.NOT_AVAILABLE;
            assert a.core.balance().reservedB()==0;
            var first=ok(a,EDIT,"r1",RESERVE);
            assert flag(first.privateResult(),"available") && integer(first.privateResult(),"reserved_count")==1;
            assert send(a,EDIT,"r1",RESERVE,201).replay();
            assert integer(ok(a,EDIT,"r2",RESERVE).privateResult(),"reserved_count")==2;
            assert !send(a,EDIT,"stale",RESERVE.replace(":1}",":2}"),201).accepted();
            assert a.publicationErrors()==0 && a.behavior.reservedCount("tpl",1)==2;
            var order=ok(a,DEPLOY,"custom",CUSTOM);
            assert integer(order.privateResult(),"template_locked")==1 && a.behavior.reservedCount("tpl",1)==1;
            a.core.end();
            a.core.start(2);
            ok(a,DEPLOY,"waiting",CUSTOM);
            ok(a,DEPLOY,"cancel","{'action':'queue_cancel','queue_id':'waiting'}");
            assert a.behavior.reservedCount("tpl",1)==1;
            a.core.end();
            run(a,3,401);
            assert a.production.deliveries().pendingCount()==1;
            assert a.core.balance().reservedB()==20*S && a.core.balance().reservedE()==6*S;
            var saved=DomainState.snapshot(a);
            assert saved.size()==13;
            var tickets=a.core.ledger();
            var world=a.world;
            a.close();
            a=new QueenAssembly(world,tickets,saved);
            run(a,402,422);
            var receipt=a.production.deliveries().templates().get(0);
            assert receipt.applied() && receipt.contentB()==28*S && receipt.contentE()==6*S;
            assert a.behavior.managed().contains(receipt.product()) && !a.behavior.lockedFor("custom","spore:knight","tpl",1);
            assert a.core.balance().reservedB()==0 && a.core.balance().reservedE()==0;
            a.core.start(423);
            var list=ok(a,DEPLOY,"report","{'action':'queue_list'}").privateResult();
            assert flag(list.getAsJsonArray("template_receipts").get(0).getAsJsonObject(),"template_applied");
            ok(a,DEPLOY,"lost",CUSTOM);
            a.core.end();
            run(a,424,823);
            String carrier=a.production.save().orders().get("lost").pending().iterator().next();
            a.production.recordCarrierOffline(carrier);
            assert a.production.deliveries().offlineCount()==1 && a.core.balance().reservedB()==20*S;
            a.production.recordCarrierLost(carrier,true);
            a.production.recordCarrierLost(carrier,true);
            assert a.production.deliveries().offlineCount()==0 && a.behavior.reservedCount("tpl",1)==1;
            assert a.core.balance().reservedB()==0 && a.core.balance().reservedE()==0;
            assert a.production.deliveries().failure(carrier).orElseThrow().reason().equals("killed");
        } finally { a.close(); }
        try (var f=assemble()) {
            f.core.start(1);
            prepare(f);
            ok(f,EDIT,"quota",RESERVE);
            ok(f,DEPLOY,"withdrawn",CUSTOM);
            f.core.end();
            run(f,2,401);
            f.core.start(402);
            ok(f,EDIT,"stop","{'action':'template_withdraw','template_id':'tpl','expected_rev':1}");
            f.core.end();
            run(f,403,423);
            assert f.production.deliveries().deliveredCount()==0 && f.production.deliveries().failedCount()==1;
            assert f.production.deliveries().templates().get(0).status().equals("template_not_available");
            assert f.core.balance().reservedB()==0 && f.core.balance().reservedE()==0;
        }
        System.out.println("PASS R17 R23 R24 lock, stale, replay, cancel, restart, bind, carrier loss, withdrawal");
    }

    private static void discovery() {
        var a=assemble();
        try {
            actor(a,"u1").witnessed=false;
            configure(a,"blind_species_discovery",true);
            a.core.start(1);
            String quote=PRODUCE.replace("knight","howitzer").replace("produce","quote");
            assert !a.perception.discovered("spore:howitzer");
            var masked=ok(a,"get_units","masked","{}").privateResult().toString();
            assert masked.contains("unknown_sample_") && !masked.contains("howitzer") : masked;
            var hidden=ok(a,EDIT,"hidden","{'action':'list_blocks','species':'spore:howitzer'}");
            assert !hidden.privateResult().toString().contains("bombard_wall");
            assert send(a,DEPLOY,"locked",quote,201).error()==PublicError.NOT_AVAILABLE;
            var tap=new EventBusSink.Event("damage","damage","u1","m1",1,json(DAMAGE));
            a.perception.stage(tap);
            a.core.end();
            a.core.start(2);
            assert a.perception.discovered("spore:howitzer");
            var fresh=ok(a,"get_units","known","{}").privateResult().toString();
            assert fresh.contains("howitzer") && fresh.contains("newly_discovered");
            ok(a,DEPLOY,"unlocked",quote);
            assert a.perception.recordObservedSpecies("spore:griefer");
            a.core.end();
            var snapshot=DomainState.snapshot(a);
            assert snapshot.size()==13 && snapshot.get("research").toString().contains("spore:griefer");
            var world=a.world;
            var tickets=a.core.ledger();
            a.close();
            a=new QueenAssembly(world,tickets,snapshot);
            assert a.perception.discovered("spore:griefer");
            var auth=world.auth;
            for (boolean inherit:List.of(true,false)) {
                var scope=auth.scopes();
                assert auth.death(auth.owner());
                a.core.revoke(scope,3);
                assert auth.claim(UUID.randomUUID(),"minecraft:overworld",inherit);
                a=a.current();
                assert a.perception.discovered("spore:griefer")==inherit;
            }
        } finally { a.close(); }
        System.out.println("PASS blind discovery masks, paid paths, net damage, private snapshot, inherit/reset");
    }
    private static void sinker() {
        try (var a=assemble()) {
            configure(a,"structure_grief_mode","safe_base");
            a.core.start(1);
            String near="{'mode':'exact','pos':{'x':95,'y':64,'z':96}}";
            var before=a.core.balance();
            for (String denied:List.of(near,near.replace("95","96"),near.replace("95","42").replace("64","67"))) {
                var result=send(a,DEPLOY,"fail"+denied.hashCode(),SINKER.replace(PLACE,denied),201);
                assert !result.accepted() && result.chargedB()==0 && result.chargedE()==0;
            }
            assert before.energy()==a.ledger.energy() && before.vaultB()==a.ledger.biomass();
            var placed=ok(a,DEPLOY,"mine",SINKER);
            assert placed.chargedB()==25*S && placed.chargedE()==2*S && placed.heatDelta()==1f;
            var id=id(placed.privateResult(),"entity_ref");
            assert a.world.species(id).equals("spore:sinker");
            String recycle="{'action':'recycle_organ','unit_ref':'"+id+"'}";
            var refund=ok(a,DEPLOY,"recycle",recycle);
            assert amount(refund.privateResult(),"refunded_b")==15*S && refund.chargedE()==0;
            assert a.world.entity(id).isEmpty() && send(a,DEPLOY,"recycle",recycle,201).replay();
            assert !send(a,DEPLOY,"twice",recycle,201).accepted() && before.vaultB()-a.ledger.biomass()==10*S;
            a.core.end();
        }
        System.out.println("PASS R18 Sinker rejects floating and protected volume, 25/2, one 60% refund");
    }
    private static void extension() {
        try (var a=assemble()) {
            var world=(DriverWorld)a.world;
            var addon=world.add("addon","test:artillery",new Point(11,64,4));
            var kind=new SpeciesClassification(addon.type,UnitTier.HYPER,
                    Set.of(UnitCapability.HAS_EXPLOSIVE_RANGED,UnitCapability.CAN_MOVE),false,false,false,true);
            class Battery implements BombardmentManager.WeaponAdapter {
                int advances,shots;
                boolean authorized=true;
                public String adapterId() { return "extra"; }
                public boolean isAvailable() { return authorized; }
                public Optional<SpeciesClassification> describe(String id) {
                    return kind.species().equals(id) ? Optional.of(kind) : Optional.empty();
                }
                public SpeciesClassification classify(Object value) { return value==addon ? kind : null; }
                public boolean isProtectedBlock(Object level,BlockPos pos,Object actor) { return pos.x()==50; }
                public Optional<BombardmentManager.Mount> inspectWeapon(Object actor,FireSupport.Point p) {
                    assert actor==addon;
                    return Optional.of(new BombardmentManager.Mount(this,world,actor,true,advances>0,false,1));
                }
                public void advanceWeapon(Object actor,FireSupport.Point point,BombardConfig cfg) {
                    assert actor==addon && a.fire.authorized(addon.ref,point,cfg,world.now);
                    advances++;
                }
                public BombardReceipt fireEmptyPoint(Object level,Object shooter,BombardAim aim,BombardConfig cfg) {
                    assert level==world && shooter==addon && aim.kind()==AimKind.XYZ && advances==1;
                    shots++;
                    return new BombardReceipt(cfg.orderId(),addon.ref,cfg.round(),true,false,null);
                }
                public boolean isInMatriarchMentalDomain(Object q,Object p) { throw new AssertionError(); }
                public boolean wearsMentalProtectionHelmet(Object p) { throw new AssertionError(); }
                public Optional<Float> readMatriarchHeat(Object q) { throw new AssertionError(); }
                public boolean tryAddMatriarchHeat(Object q,float d) { throw new AssertionError(); }
                public SpawnReceipt spawnControlledOrgan(Object l,OrganKind k,BlockPos p,SpawnParams params) {
                    throw new AssertionError();
                }
            }
            var battery=new Battery();
            a.adapters.register(battery);
            a.blocks.register(new ConditionBlock() {
                public String id() { return "registered"; }
                public JsonObject paramSchema() { return json("{'type':'object','properties':{}}"); }
                public Set<SensoryChannel> requiredChannels() { return Set.of(); }
                public boolean evaluate(RuleEvalContext c,JsonObject p) { return c.unitRef().equals(addon.ref); }
            });
            a.core.start(1);
            assert a.world.tier(addon.type)==UnitTier.HYPER && world.unit(addon.ref).orElseThrow().connected();
            assert a.core.panels().getAsJsonArray("blocks").size()==29;
            assert a.core.panels().getAsJsonArray("registries").toString().contains("BehaviorBlockRegistry");
            ok(a,"manage_direct","seat",SEAT.replace("u1",addon.ref));
            var extra="{'action':'unit_rule','unit_ref':'addon','rules':[{'priority':1,"
                    +"'conditions':[{'id':'registered','params':{}}],'actions':[{'id':'hold_position','params':{}}]}]}";
            ok(a,EDIT,"extra",extra);
            assert a.behavior.update(a.ruleContext(addon.ref,new JsonObject()),true).get(0).actionId().equals("hold_position");
            String aim=SHOT.replace("u1",addon.ref).replace("'max_rounds':2","'max_rounds':1");
            assert send(a,"bombard_point","veto",aim.replace("'x':14","'x':50"),201).error()==PublicError.PROTECTED_TARGET;
            ok(a,"bombard_point","addonShot",aim);
            assert battery.advances==0 && battery.shots==0;
            a.core.end();
            assert battery.shots==1 && battery.advances==1;
            battery.authorized=false;
            assert world.inspect(addon.ref,new FireSupport.Point(14,64,2)).isEmpty();
        }
        System.out.println("PASS R06 registered IF, 29 blocks, non-Spore adapter ownership, veto, advance, fire and withdrawal");
    }

    private static void specificBlocks() {
        try (var a=assemble()) {
            a.core.start(1);
            ok(a,"manage_direct","seat",SEAT);
            String p="{'target_preference':'specific_blocks','target_blocks':['create:andesite_casing','#forge:ores']}";
            String trial="{'action':'unit_rule','unit_ref':'u1','rules':[{'priority':1,'conditions':[{'id':'always',"
                    +"'params':{}}],'actions':[{'id':'bombard_wall','params':"+p+"}]}]}";
            for (String mode:List.of("blocking_only","visible_containers_or_beds")) {
                var refused=send(a,EDIT,mode,trial.replace("specific_blocks",mode),201);
                assert refused.error()==PublicError.INVALID_REQUEST && refused.chargedB()+refused.chargedE()==0 : refused;
                assert string(refused.publicResult(),"reason").equals("INVALID_ARGUMENT");
            }
            var saved=ok(a,EDIT,"specific",trial);
            assert saved.chargedE()>0 && send(a,EDIT,"specific",trial,201).replay();
            var snapshot=a.behavior.snapshot();
            assert snapshot.toString().contains("create:andesite_casing") && snapshot.toString().contains("#forge:ores");
            assert !a.core.panels().toString().contains("create:andesite_casing");
            a.core.end();
            try (var b=assemble()) {
                b.behavior.restore(snapshot);
                assert b.behavior.snapshot().equals(snapshot);
            }
        }
        System.out.println("PASS real pipeline specific_blocks persisted unknown selectors, INVALID_ARGUMENT, no public leak");
    }
    private static void sameTick() {
        try (var a=assemble()) {
            var world=(DriverWorld)a.world;
            a.core.start(1);
            ok(a,"manage_direct","seat",SEAT);
            ok(a,EDIT,"toggle",UNIT_RULE);
            assert world.rangedAllowed("u1");
            a.perception.stage(new EventBusSink.Event("hurt","damage","u1","m1",1,json(DAMAGE)));
            a.core.end();
            assert !world.rangedAllowed("u1") && world.inspect("u1",new dev.matriarchwill.fire.FireSupport.Point(14,64,2)).isEmpty();
            a.core.start(2);
            var report=ok(a,"query_minds","minds","{}").privateResult();
            assert report.toString().contains("\"tag\":\"breach\"") : report;
            assert !a.core.panels().toString().contains("\"tag\":\"breach\"");
            world.unlinkTick=2;
            a.core.end();
            assert world.rangedAllowed("u1");
            a.core.start(3);
            var rejected=send(a,"order_force","disconnected","{'order_type':'guard','scope':{'unit_refs':['u1']}}",100);
            assert !rejected.accepted() && rejected.chargedE()==0;
            a.core.end();
        }
        System.out.println("PASS R25 R26 R27 R38 same-tick 30% net loss, ranged gate, private alert, unlinked denial");
    }
    private static void pause() {
        var a=assemble();
        try {
            a.core.start(1);
            ok(a,"vent_heat","open","{'action':'open'}");
            ok(a,"vent_heat","close","{'action':'close'}");
            a.core.end();
            run(a,2,21);
            assert a.saveVent().remaining()==60;
            var auth=a.world.auth;
            var scope=auth.scopes();
            auth.pause();
            a.core.revoke(scope,21);
            a=a.current();
            run(a,22,102);
            assert a.saveVent().remaining()==60;
            auth.resume();
            a=a.current();
            run(a,103,161);
            var vent=object(a.core.panels(),"vent_heat");
            assert string(vent,"active_vent_state").equals("closing") && flag(vent,"heat_opening");
            assert flag(vent,"heat_readable") && reading(vent,"cooling_per_sec")==13;
            run(a,162,162);
            assert string(a.core.balance().json(),"active_vent_state").equals("closed");
        } finally { a.close(); }
        System.out.println("PASS R36 R48 pause preserves 60/80 closing ticks, public vent projection");
    }
    private static void mutation() {
        try (var a=assemble()) {
            a.core.start(1);
            prepare(a);
            String locked=MUTATE.replace("'level':1","'level':1,'template_id':'tpl','template_ver':1");
            var before=a.ledger.biomass();
            assert !send(a,"tune_mutation","wrong",locked.replace("'template_ver':1","'template_ver':2"),201).accepted();
            var bias=ok(a,"tune_mutation","bias",locked);
            assert integer(bias.privateResult(),"template_ver")==1 && before-a.ledger.biomass()==12*S;
            var withdrawal="{'action':'withdraw','node_ref':'m1','batch_id':'bias'}";
            assert ok(a,"tune_mutation","refund",withdrawal).chargedB()==0 && a.ledger.biomass()==before;
            assert send(a,"tune_mutation","refund",withdrawal,201).replay();
            assert !send(a,"tune_mutation","again",withdrawal,201).accepted() && a.ledger.biomass()==before;
            a.core.end();
        }
        System.out.println("PASS R42 template version, withdrawal and exactly-once undrawn refund");
    }

    private static void legion() {
        try (var a=assemble()) {
            a.core.start(1);
            String create="{'action':'create_team','team_ref':'team','unit_refs':['u2']}";
            ok(a,"manage_force","create",create);
            ok(a,"manage_force","retire","{'action':'retire_units','unit_refs':['u2']}");
            var balance=a.ledger.biomass();
            String next=create.replace("'team'","'late'");
            assert limited(a,"manage_force","cap",next,0,100*S).error()==PublicError.BUDGET_LIMIT;
            assert a.ledger.biomass()==balance;
            var reenlist=limited(a,"manage_force","paid",next,900,100*S);
            assert reenlist.accepted() && reenlist.chargedB()==900 && amount(reenlist.privateResult(),"preparation_b")==900;
            assert a.ledger.biomass()==balance-900;
            assert limited(a,"manage_force","paid",next,900,100*S).replay() && a.ledger.biomass()==balance-900;
            a.core.end();
        }
        try (var a=assemble()) {
            a.core.start(1);
            var frozen=ok(a,"manage_force","privateRef","{'action':'select_snapshot','unit_refs':['u1']}");
            String snap=id(frozen.privateResult(),"snapshot_id");
            String march="{'order_type':'march','destination':{'pos':{'x':212,'y':64,'z':6}},'scope':{'snapshot_id':'"+snap+"'}}";
            var order=ok(a,"order_force","march",march);
            assert order.chargedE()==4*S;
            a.core.end();
            assert actor(a,"u1").point.equals(new Point(36,64,6));
            run(a,2,9);
            assert actor(a,"u1").point.equals(new Point(212,64,6));
            var panels=a.core.panels();
            var force=panels.getAsJsonArray("forces").get(0).getAsJsonObject();
            var row=panels.getAsJsonArray("orders").get(0).getAsJsonObject();
            assert !force.has("team_ref") && id(force,"snapshot_id").equals(id(row,"snapshot_id"));
            assert !panels.toString().contains(snap) && integer(row,"arrived_count")==1 && integer(row,"blocked_count")==0;
            assert integer(row,"observed_count")==1 && !a.legion.observed("omarch",2,"u1","arrived",null,1);
            assert !a.legion.observed("omarch",1,"u1","target_hit","p1",1);
            assert !a.legion.observed("omarch",1,"u1","arrived",null,0);
        }
        try (var a=assemble()) {
            a.core.start(1);
            long before=a.ledger.energy();
            for (String ref:List.of("u1","u3")) {
                var takeover=ok(a,"order_force",ref,"{'order_type':'guard','scope':{'unit_refs':['"+ref+"']},'takeover_ticks':37}");
                assert takeover.chargedE()==0 && takeover.heatDelta()==0;
            }
            a.core.end();
            assert a.ledger.energy()==before-12000 && Math.abs(a.core.balance().heat()-.6)<.00001;
            run(a,2,37);
            assert a.ledger.energy()==before+36*1800-444000;
            for (var raw:a.legion.reports()) {
                var row=raw.getAsJsonObject();
                assert integer(row,"controlled_ticks")==37 && amount(row,"takeover_e")==222000;
                assert Math.abs(reading(row,"takeover_heat")-11.1)<.0001;
            }
            run(a,38,38);
            assert a.ledger.energy()==before+37*1800-444000;
        }
        try (var a=assemble()) {
            a.core.start(1);
            var hyper=ok(a,DEPLOY,"hyper",PRODUCE.replace("knight","ogre"));
            assert hyper.accepted();
            a.core.end();
            run(a,2,822);
            String unit=a.production.save().deliveries().delivered().values().iterator().next().product();
            a.core.start(823);
            var expedition=ok(a,"order_force","expand","{'order_type':'expedition','expedition_mode':'expand',"
                    +"'destination':{'pos':{'x':4,'y':64,'z':0}},'scope':{'unit_refs':['"+unit+"']}}");
            assert expedition.accepted();
            a.core.end();
            assert actor(a,unit).nest!=null && a.legion.reports().toString().contains("\"expanded_refs\":[\""+unit+"\"]");
            a.core.start(824);
            ok(a,"bombard_point","artillery",SHOT);
            a.core.end();
            var orders=a.core.panels().getAsJsonArray("orders");
            var fire=orders.get(orders.size()-1).getAsJsonObject();
            assert string(fire,"order_type").equals("bombard_point") && integer(fire,"rounds_fired")==1;
        }
        try (var a=assemble()) {
            a.core.start(1);
            ok(a,DEPLOY,"wing",PRODUCE.replace("knight","ptero"));
            a.core.end();
            run(a,2,822);
            String ref=a.production.save().deliveries().delivered().values().iterator().next().product();
            a.core.start(823);
            ok(a,"order_force","climb","{'order_type':'march','destination':{'pos':{'x':3,'y':224,'z':0}},"
                    +"'scope':{'unit_refs':['"+ref+"']}}");
            a.core.end();
            assert actor(a,ref).point.equals(new Point(3,88,0));
            run(a,824,829);
            assert actor(a,ref).point.equals(new Point(3,224,0));
            assert a.legion.orderOf(ref).equals("oclimb");
        }
        System.out.println("PASS R33 R37 R38 R39 R40 R47 preparation, parallel takeover, snapshot, expansion, rounds, 200/+160 legs");
    }

    private static void retention() throws Exception {
        Path root=Files.createTempDirectory(Path.of("build-work"),"test-receipts-");
        try (var a=assemble()) {
            a.core.start(1);
            var view=Wire.view(a.core,1,"unavailable","manifest",new JsonObject());
            var path=root.resolve(view.session());
            Path in=Files.createDirectories(path.resolve("received"));
            Path out=Files.createDirectories(path.resolve("outbox"));
            Files.createDirectories(path.resolve("inbox"));
            Files.writeString(path.resolve("state.json"),view.state());
            var history=new ReceiptRetention(root);
            history.advance(view);
            for (int i=0;i<230;i++) {
                String ref="r"+i;
                boolean review=i==1;
                var ticket=new ToolResult(view.session(),ref,!review,null,null,null,false,null,0,0,0,1L,null,
                        review?PublicError.PENDING_REVIEW:null,new JsonObject(),new JsonObject());
                var output=Wire.Output.of(ticket);
                Files.writeString(in.resolve(ref+".json"),"{}");
                Files.writeString(out.resolve(ref+".json"),output.json());
                history.published(output,1);
                history.trim(1);
            }
            try (var files=Files.list(out)) { assert files.count()==129; }
            assert !Files.exists(in.resolve("r0.json")) && !Files.exists(out.resolve("r0.json"));
            assert Files.exists(in.resolve("r1.json")) && Files.exists(out.resolve("r1.json"));
            Files.writeString(in.resolve("incomplete.json"),"{}");
            var retry=out.resolve("r229.json."+UUID.randomUUID()+".prior");
            Files.copy(out.resolve("r229.json"),retry);
            history=new ReceiptRetention(root);
            history.advance(view);
            assert !Files.exists(retry);
            history.trim(1201);
            try (var files=Files.list(out)) { assert files.count()==1; }
            assert Files.exists(in.resolve("incomplete.json")) && Files.exists(out.resolve("r1.json"));
            Files.writeString(in.resolve("old.json"),"{}");
            Files.writeString(out.resolve("old.json"),ok(a,"balance","old","{}").toJson().toString());
            a.core.end();
            a.world.auth.pause();
            history.advance(Wire.view(a.core,1202,"unavailable","manifest",new JsonObject()));
            assert !Files.exists(in.resolve("old.json")) && !Files.exists(out.resolve("old.json"));
            assert Files.exists(in.resolve("incomplete.json")) && Files.exists(out.resolve("r1.json"));
        } finally {
            try (var stream=Files.walk(root)) {
                for (var path:stream.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
            }
        }
        System.out.println("PASS R07 230 pairs, latest 128, TTL, previous session, orphan and pending review");
    }

    private static void sightingsAndRelays() {
        var probes=new SightBudget<Object>(1024);
        var actors=new Object[1100];
        Arrays.setAll(actors,i -> new Object());
        int[] calls={0};
        java.util.function.BiPredicate<Object,Object> trace=(source,target) -> {
            calls[0]++;
            return source==actors[0];
        };
        assert probes.test(actors[0],actors[100],trace);
        assert !probes.test(actors[1],actors[100],trace);
        for (int pass=0;pass<2;pass++) for (int i=0;i<100;i++) for (int j=100;j<1100;j++)
            assert probes.test(actors[i],actors[j],trace)==(i==0);
        assert calls[0]==1024 && probes.partial();
        probes.reset();
        assert !probes.partial() && !probes.test(actors[1],actors[100],trace) && calls[0]==1025;
        var nodes=new LinkedHashMap<String,dev.matriarchwill.api.WorldBridgePort.BlockPos>();
        for (int i:List.of(1000,750,500,250,2000)) nodes.put("m"+i,
                new dev.matriarchwill.api.WorldBridgePort.BlockPos(i,64,0));
        var connected=new HashSet<String>();
        var queen=new dev.matriarchwill.api.WorldBridgePort.BlockPos(0,64,0);
        RelayCoverage.connect(queen,256,nodes,k -> k.equals("m2000"),connected::add);
        assert connected.size()==5;
        connected.clear();
        RelayCoverage.connect(queen,256,nodes,k -> false,k -> !k.equals("m500") && connected.add(k));
        assert connected.equals(Set.of("m250"));
        System.out.println("PASS R09 R50 R53 R58 two-source LOS, 100 x 1000 x 2 bounded to 1024 rays, relays and loss");
    }

    public static void main(String[] args) throws Exception {
        if (!Wave4AssemblyTest.class.desiredAssertionStatus()) throw new IllegalStateException("Enable assertions");
        domainAndSeats();
        receipts();
        templates();
        discovery();
        sinker();
        extension();
        specificBlocks();
        sameTick();
        pause();
        mutation();
        legion();
        retention();
        sightingsAndRelays();
    }
}
