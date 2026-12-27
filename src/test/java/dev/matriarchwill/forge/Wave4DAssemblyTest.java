package dev.matriarchwill.forge;

import com.google.gson.JsonObject;
import dev.matriarchwill.config.GovernanceSnapshot;
import dev.matriarchwill.core.*;
import dev.matriarchwill.core.Envelope.*;
import dev.matriarchwill.perception.MentalDomainScanner.Item;
import dev.matriarchwill.registry.GovernanceRegistry;
import dev.matriarchwill.tactics.FormationPlanner.Point;
import java.nio.file.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import static dev.matriarchwill.core.Protocol.*;
import static dev.matriarchwill.core.Protocol.PublicError.*;
import static dev.matriarchwill.forge.LaneIAssemblyTest.*;

/** Exercise the production assembly, real file queues and private partitions without loading game classes. */
public final class Wave4DAssemblyTest {
    private static final String INTEL="read_intel", DEPLOY="deploy_and_produce", TRANSFER="transfer_biomass";
    private static final String SINGLE="{'mode':'mental_domain','target_ref':'p1'}";
    private static final String GUARD="{'order_type':'guard','scope':{'unit_refs':['u1']},'takeover_ticks':12}";
    private static final String PAY="{'transfers':[{'from':'m1','to':'m2','amount_b':'120000'}]}";
    private static final String TRIAL=RULE.replace("'template_create','template_id':'tpl','species':'spore:knight'",
            "'unit_rule','unit_ref':'u1'");
    private static final String RANDOM=PRODUCE.replace("'spore:knight'","'spore:random','variant':'random'");
    private Wave4DAssemblyTest() {}

    private static DriverWorld.Actor actor(QueenAssembly a,String ref) {
        return (DriverWorld.Actor)a.world.entity(ref).orElseThrow();
    }
    private static JsonObject json(String args) { return parse(args.replace((char)39,'"')); }
    private static ToolRequest request(QueenAssembly a,String op,String id,String args,long b,long e) {
        boolean order=op.equals("order_force");
        return new ToolRequest(a.scope.sessionEpoch(),id,op,order ? "o"+id : null,order ? 0 : null,
                null,null,1000,b,e,json(args));
    }
    private static ToolResult limited(QueenAssembly a,String op,String id,String args,long b,long e) {
        return a.core.acceptDecoded(id,request(a,op,id,args,b,e));
    }
    private static void rejected(ToolResult r,PublicError error) {
        assert !r.accepted() && r.error()==error && r.chargedB()==0 && r.chargedE()==0
                && r.heatDelta()==0 && r.privateResult().size()==0 : r.toJson();
    }
    private static void until(BooleanSupplier ready) throws Exception {
        long limit=System.nanoTime()+5_000_000_000L;
        while (!ready.getAsBoolean()) {
            if (System.nanoTime()>=limit) throw new AssertionError("FileBridge timeout");
            Thread.sleep(2);
        }
    }
    private static ToolResult fileRead(QueenAssembly a,FileBridge bridge,int tick,String id,String args,
                                       Runnable between) throws Exception {
        Path dir=a.world.root.resolve(a.scope.sessionEpoch());
        Path inbox=dir.resolve("inbox"),result=dir.resolve("outbox").resolve(id+".json");
        until(() -> Files.isDirectory(inbox));
        if (Files.exists(result)) Files.move(result,dir.resolve(id+".previous"));
        var r=request(a,INTEL,id,args,0,FIXED_SCALE);
        Files.move(Files.writeString(inbox.resolve(id+".tmp"),r.toJson().toString()),inbox.resolve(id+".json"));
        until(() -> bridge.waiting()==1);
        a.core.start(tick);
        long before=a.ledger.energy();
        bridge.drainStart(a.core);
        assert a.core.pendingReads()==1 && !Files.exists(result) && a.core.balance().reservedE()==0;
        between.run();
        var wake=a.core.end();
        assert a.core.pendingReads()==0;
        bridge.flushEnd(Wire.view(a.core,tick,"unavailable","manifest",wake));
        until(() -> Files.isRegularFile(result));
        var out=ToolResult.parse(Files.readAllBytes(result));
        assert out.receivedTick()==tick && before-a.ledger.energy()==out.chargedE() && a.core.balance().reservedE()==0;
        return out;
    }

    private static void domain() throws Exception {
        Path root=Files.createTempDirectory("domain-");
        var auth=new SessionAuthManager();
        auth.setup(GriefMode.STANDARD);
        assert auth.claim(UUID.randomUUID(),"minecraft:overworld",false);
        var world=new DriverWorld(root,auth,configuration());
        try (var a=new QueenAssembly(world,new IdempotencyLedger(),Map.of());var bridge=new FileBridge(root)) {
            var player=actor(a,"p1");
            bridge.publish(Wire.view(a.core,0,"unavailable","manifest",new JsonObject()));
            int tick=0;
            for (String fault:List.of("helmet","spectator","outside","dimension")) {
                player.linked=true;
                player.spectator=false;
                player.dimension=auth.dimension();
                player.point=new Point(16,64,0);
                player.inventory=List.of(new Item("minecraft:diamond",7));
                var bad=fileRead(a,bridge,++tick,fault,SINGLE,() -> {
                    switch (fault) {
                        case "helmet" -> player.linked=false;
                        case "spectator" -> player.spectator=true;
                        case "outside" -> player.point=new Point(257,64,0);
                        default -> player.dimension="minecraft:the_nether";
                    }
                });
                rejected(bad,NOT_AVAILABLE);
                assert !bad.toJson().toString().contains("diamond");
            }
            player.dimension=auth.dimension();
            var good=fileRead(a,bridge,++tick,"change",SINGLE,() -> {
                player.point=new Point(17,64,0);
                player.inventory=List.of(new Item("minecraft:apple",2));
            });
            assert good.accepted() && good.chargedE()==FIXED_SCALE && !good.privateResult().toString().contains("diamond")
                    && good.privateResult().toString().contains("apple")
                    && reading(object(good.privateResult(),"pos"),"x")==17 : good.toJson();
            rejected(fileRead(a,bridge,++tick,"change",SINGLE,() -> player.linked=false),NOT_AVAILABLE);
            player.linked=true;
            for (int i=2;i<=23;i++) world.add("p"+i,"minecraft:player",new Point(i,64,0)).linked=i!=23;
            var cfg=a.config.current().toJson();
            cfg.addProperty("batch_max_items",3);
            ((GovernanceRegistry)a.config).register(GovernanceSnapshot.fromJson(cfg));
            var first=fileRead(a,bridge,++tick,"first","{'mode':'mental_domain','limit':1}",() -> {});
            var page=first.privateResult();
            assert first.accepted() && page.getAsJsonArray("targets").size()==1 && integer(page,"remaining")==21;
            String cursor=id(page,"next_cursor");
            var next=fileRead(a,bridge,++tick,"next","{'mode':'mental_domain','limit':20,'cursor':'"+cursor+"'}",
                    () -> actor(a,"p10").linked=false);
            var rows=next.privateResult().getAsJsonArray("targets");
            assert rows.size()==2 && id(rows.get(0).getAsJsonObject(),"target_ref").equals("p11")
                    && id(next.privateResult(),"next_cursor").equals("p12") : next.toJson();
            var empty=fileRead(a,bridge,++tick,"empty","{'mode':'mental_domain','limit':1}",() -> {
                player.linked=false;
                actor(a,"p11").linked=false;
            });
            assert empty.accepted() && empty.chargedE()==0 && empty.privateResult().getAsJsonArray("targets").isEmpty();
            assert integer(empty.privateResult(),"remaining")==19 && !empty.privateResult().toString().contains("\"p1\"");
            var resumed=fileRead(a,bridge,++tick,"resumed","{'mode':'mental_domain','limit':1,'cursor':'"
                    +id(empty.privateResult(),"next_cursor")+"'}",() -> {});
            assert id(resumed.privateResult().getAsJsonArray("targets").get(0).getAsJsonObject(),"target_ref").equals("p12");
            player.linked=true;
            player.inventory=Collections.nCopies(2000,new Item("minecraft:diamond",1));
            rejected(fileRead(a,bridge,++tick,"oversize",SINGLE,() -> {}),NOT_AVAILABLE);
            assert a.core.balance().reservedE()==0;
            player.inventory=List.of(new Item("minecraft:apple",1));
            assert fileRead(a,bridge,++tick,"smaller",SINGLE,() -> {}).chargedE()==FIXED_SCALE;
        }
        System.out.println("PASS A02 A03 A04 real END, 23 players, cap 3, no refill, empty page resumes at p12, oversized refused and released");
    }

    private static void rulesAndPulse() {
        try (var a=assemble()) {
            String upsert="{'action':'upsert','node_ref':'m1','rule_kind':'alert','condition':{}}";
            String list="{'action':'list','node_ref':'m1'}";
            for (int i=0;i<51;i++) {
                if (i%8==0) a.core.start(i/8+1);
                ok(a,"set_mind_rule","r"+(100+i),upsert);
                if (i%8==7) a.core.end();
            }
            var first=ok(a,"set_mind_rule","rules",list).privateResult();
            assert first.getAsJsonArray("rules").size()==50 && integer(first,"remaining")==1;
            String last=id(first,"next_cursor");
            var second=ok(a,"set_mind_rule","tail",list.replace("}",",'cursor':'"+last+"','limit':1}")).privateResult();
            assert second.getAsJsonArray("rules").size()==1 && !second.has("next_cursor");
            assert id(second.getAsJsonArray("rules").get(0).getAsJsonObject(),"rule_id").equals("r150");
            rejected(send(a,"set_mind_rule","bad",list.replace("}",",'limit':51}"),500),INVALID_REQUEST);
            a.perception.stage(new dev.matriarchwill.api.EventBusSink.Event("wound","damage","u1","m1",7,
                    json("{'hp_at_event':14,'hp_max':20,'net_hp_loss':6,'damage_kind':'melee'}")));
            a.core.end();
            a.core.start(8);
            String args="{'node_ref':'m1','ability':'observe_pulse','params':{}}";
            var pulse=ok(a,"support_mind","signal",args);
            assert pulse.chargedE()==FIXED_SCALE && pulse.privateResult().getAsJsonArray("events").size()==1;
            var meta=object(pulse.privateResult(),"receipt");
            assert integer(meta,"event_count")==1 && !meta.has("events");
            assert ok(a,"support_mind","repeat",args).chargedE()==0;
            assert send(a,"support_mind","signal",args,208).replay();
            a.core.end();
        }
        System.out.println("PASS A04 V02 51 rules 50+1, limit 51 refused, nested pulse charged once with one event body");
    }

    private static void cameraAndRevocation() throws Exception {
        Path root=Files.createTempDirectory("eyes-");
        var auth=new SessionAuthManager();
        auth.setup(GriefMode.STANDARD);
        assert auth.claim(UUID.randomUUID(),"minecraft:overworld",false);
        var world=new DriverWorld(root,auth,configuration());
        Path renderer=Files.createDirectories(world.root.resolve("renderer_bridge"));
        Path heartbeat=Files.writeString(renderer.resolve("heartbeat"),"alive");
        try (var a=new QueenAssembly(world,new IdempotencyLedger(),Map.of());var bridge=new FileBridge(root)) {
            Path session=world.root.resolve(a.scope.sessionEpoch());
            a.core.start(1);
            until(() -> { a.vision.tick(1); return a.vision.rendererAvailable(); });
            String rule="{'action':'upsert','node_ref':'m1','rule_kind':'auto_capture','condition':{'camera_ref':'u1'}}";
            assert world.captureAvailable("m1","u1") && !world.captureAvailable("m2","u1");
            rejected(send(a,"set_mind_rule","badEye",rule.replace("u1","missing"),500),CAPABILITY_UNAVAILABLE);
            rejected(send(a,"set_mind_rule","wrongRegion",rule.replace("m1","m2"),500),CAPABILITY_UNAVAILABLE);
            ok(a,"set_mind_rule","camera",rule);
            var photo=ok(a,"capture_image","capture","{'unit_ref':'u1'}");
            String image=id(photo.privateResult(),"image_id");
            until(() -> Files.isRegularFile(renderer.resolve(image+".json")));
            Files.writeString(renderer.resolve(image+".capture.json"),"{\"captured_tick\":\"1\"}");
            var raster=new java.awt.image.BufferedImage(640,360,java.awt.image.BufferedImage.TYPE_INT_RGB);
            assert javax.imageio.ImageIO.write(raster,"png",renderer.resolve(image+".png").toFile());
            until(() -> { a.vision.tick(1); return !a.vision.catalog(1).isEmpty(); });
            bridge.flushEnd(Wire.view(a.core,1,"external","manifest",a.core.end()));
            Path inbox=session.resolve("inbox"),result=session.resolve("outbox/revoke.json");
            until(() -> Files.isDirectory(inbox));
            String args="{'image_id':'"+image+"'}";
            var r=request(a,"read_image","revoke",args,0,8*FIXED_SCALE);
            Files.move(Files.writeString(inbox.resolve("revoke.tmp"),r.toJson().toString()),inbox.resolve("revoke.json"));
            until(() -> bridge.waiting()==1);
            a.core.start(2);
            until(() -> { bridge.drainStart(a.core); return a.core.pendingReads()==1; });
            var dest=session.resolve("images").resolve(image+".png");
            assert !Files.exists(result) && !Files.exists(dest) && !flag(a.vision.catalog(2).get(0),"read");
            long energy=a.ledger.energy();
            float heat=a.core.balance().heat();
            actor(a,"u1").linked=false;
            Files.setLastModifiedTime(heartbeat,java.nio.file.attribute.FileTime.fromMillis(1));
            until(() -> { a.vision.tick(2); return !a.vision.rendererAvailable(); });
            bridge.flushEnd(Wire.view(a.core,2,"unavailable","manifest",a.core.end()));
            until(() -> Files.isRegularFile(result));
            rejected(ToolResult.parse(Files.readAllBytes(result)),NOT_AVAILABLE);
            assert !Files.exists(dest) && energy==a.ledger.energy() && heat==a.core.balance().heat()
                    && a.core.balance().reservedE()==0 && a.vision.catalog(2).isEmpty();
            a.core.start(3);
            rejected(send(a,"capture_image","capture","{'unit_ref':'u1'}",201),NOT_AVAILABLE);
            rejected(send(a,"read_image","stale",args,201),NOT_AVAILABLE);
            rejected(send(a,"capture_image","valid","{'unit_ref':'v1'}",201),RENDERER_UNAVAILABLE);
            a.core.end();
        }
        System.out.println("PASS E06 V01 V06 real bridge revocation after preflight plus heartbeat loss, 0/0 released and withheld");
    }

    private static void membership() {
        try (var a=assemble()) {
            a.core.start(1);
            ok(a,"assign_research","lab","{'action':'assign','node_ref':'m1'}");
            ok(a,"edit_behavior","first",TRIAL);
            String seat=a.world.trialSeat("u1");
            assert seat!=null && a.behavior.trialUnits().equals(Set.of("u1"));
            String team="{'action':'create_team','team_ref':'x','unit_refs':['u1','u3'],'leader_ref':'u1'}";
            rejected(send(a,"manage_force","leader",team,99),NOT_AVAILABLE);
            String away="{'order_type':'expedition','expedition_mode':'expand','scope':{'unit_refs':['u1']},"
                    +"'destination':{'pos':{'x':64,'y':64,'z':0}}}";
            rejected(send(a,"order_force","away",away,99),NOT_AVAILABLE);
            assert !send(a,"edit_behavior","second",TRIAL.replace("u1","u3"),99).accepted();
            actor(a,"u1").linked=false;
            a.core.end();
            a.core.start(2);
            assert a.world.trialFree();
            ok(a,"edit_behavior","successor",TRIAL.replace("u1","u3"));
            actor(a,"u1").linked=true;
            a.core.end();
            a.core.start(3);
            assert a.behavior.trialUnits().equals(Set.of("u3")) && !a.world.directOrTrial("u1");
            assert seat.equals(a.world.trialSeat("u3"));
            a.core.end();
        }
        for (boolean salvaged:List.of(false,true)) try (var a=assemble()) {
            a.core.start(1);
            ok(a,"manage_direct","seat","{'action':'assign_direct','unit_ref':'u1'}");
            ok(a,"manage_force","team","{'action':'create_team','team_ref':'one','unit_refs':['u1']}");
            ok(a,"order_force","guard","{'order_type':'guard','scope':{'unit_refs':['u1']}}");
            a.core.end();
            assert a.ledger.upkeep().used()==1 && a.ledger.upkeep().rate(a.config.current())>0;
            if (salvaged) a.legion.retireMember("u1");
            else a.legion.lost("u1",false);
            a.legion.retireMember("u1");
            run(a,2,4);
            assert a.legion.teamOf("u1").isEmpty() && !a.legion.isDirect("u1") && a.legion.orderOf("u1")==null;
            assert a.ledger.upkeep().used()==0 && a.ledger.upkeep().rate(a.config.current())==0;
            assert !a.legion.reports().toString().contains("death_confirmed");
        }
        System.out.println("PASS A01 single research seat and leader/expedition denial. E09 E11 hidden death and salvage stop upkeep");
    }

    private static void capsAndPersistence() {
        try (var a=assemble()) {
            a.core.start(1);
            long start=a.ledger.energy();
            for (long cap:List.of(0L,FIXED_SCALE-1)) {
                rejected(limited(a,TRANSFER,"low"+cap,PAY,cap,Long.MAX_VALUE),BUDGET_LIMIT);
                assert actor(a,"m1").balance==12*FIXED_SCALE && a.ledger.energy()==start;
            }
            rejected(limited(a,"order_force","zero",GUARD,0,0),BUDGET_LIMIT);
            assert a.ledger.energy()==start && !a.legion.takeover("u1");
            var sent=limited(a,TRANSFER,"exact",PAY,FIXED_SCALE,Long.MAX_VALUE);
            assert sent.accepted() && actor(a,"m1").balance==11*FIXED_SCALE : sent.toJson();
            assert integer(sent.publicResult(),"in_transit_count")==1 && integer(sent.publicResult(),"transfer_review_count")==0;
            a.core.end();
        }
        var a=assemble();
        try {
            a.core.start(1);
            long before=a.ledger.energy();
            assert limited(a,"order_force","short",GUARD,Long.MAX_VALUE,12000).accepted();
            a.core.end();
            run(a,2,5);
            assert a.ledger.energy()==before+4*1800-12000;
            var summary=a.legion.reports().get(0).getAsJsonObject();
            assert amount(summary,"takeover_e")==12000 && amount(summary,"remaining_cap_e")==0
                    && integer(summary,"controlled_ticks")==2 : summary;
            var shooter=actor(a,"u1").incarnation;
            a.fire.roundClock().fired(shooter,5,20);
            a.core.start(6);
            ok(a,DEPLOY,"kept",PRODUCE);
            a.core.end();
            var auth=a.world.auth;
            var scope=auth.scopes();
            auth.pause();
            a.core.revoke(scope,6);
            var saved=DomainState.snapshot(a);
            assert saved.size()==13 && saved.get("orders").toString().contains(shooter.toString());
            a=a.current();
            var queue=a.production.save().queue();
            run(a,7,12);
            assert a.production.save().queue().equals(queue) && a.production.save().orders().containsKey("kept");
            auth.resume();
            a=a.current();
            assert a.production.save().orders().containsKey("kept") && a.core.balance().reservedB()>0;
            assert !a.fire.roundClock().ready(shooter,null,24,0,true,null);
            assert a.fire.roundClock().ready(shooter,null,25,0,true,null);
            assert a.legion.reports().toString().contains("remaining_cap_e")
                    && a.legion.reports().toString().contains("\"takeover_e\":\"12000\"");
            run(a,13,14);
            assert !queue.equals(a.production.save().queue());
        } finally { a.close(); }
        System.out.println("PASS E01 exact mind principal, E08 cap 0 and 12000. B07 E10 cooldown and hatch across pause/reload");
    }

    private static void behaviorContract() {
        try (var a=assemble()) {
            String edit="edit_behavior", blocks="{'action':'list_blocks'}";
            for (int limit : List.of(128,3)) {
                var cfg=a.config.current().toJson();
                cfg.addProperty("mind_inbox_capacity",limit);
                ((GovernanceRegistry)a.config).register(GovernanceSnapshot.fromJson(cfg));
                int now=limit==128?1:2;
                a.core.start(now);
                if (now==1) ok(a,"assign_research","research","{'action':'assign','node_ref':'m1'}");
                var list=ok(a,edit,"blocks"+limit,blocks).privateResult().getAsJsonArray("if");
                var hit=list.asList().stream().map(e -> e.getAsJsonObject())
                        .filter(b -> string(b,"id").equals("self_hit_count_ge")).findFirst().orElseThrow();
                var count=object(object(object(hit,"params"),"properties"),"count");
                assert count.get("minimum").getAsDouble()==1 && integer(count,"maximum")==limit;
                String rule=TRIAL.replace("'always','params':{}","'self_hit_count_ge','params':{'window_ticks':200,'count':"+limit+"}");
                var before=a.core.balance();
                rejected(send(a,edit,"over"+limit,rule.replace("'count':"+limit,"'count':"+(limit+1)),800),INVALID_REQUEST);
                assert a.core.balance().equals(before);
                ok(a,edit,"within"+limit,rule);
                var params=json("{'count':"+limit+",'window_ticks':200}");
                var test=a.blocks.findCondition("self_hit_count_ge").orElseThrow();
                for (int i=0;i<limit;i++) {
                    var e=new dev.matriarchwill.api.EventBusSink.Event("hit"+now+"x"+i,"damage","u1",null,now,
                            json("{'net_hp_loss':1}"));
                    assert a.offer(e);
                    assert a.offer(new dev.matriarchwill.api.EventBusSink.Event("noise"+now+"x"+i,"vibration","u1",null,
                            now,new JsonObject()));
                    if (now==1 && i==limit-2) assert !test.evaluate(a.ruleContext("u1",new JsonObject()),params);
                }
                var facts=a.ruleContext("u1",new JsonObject());
                assert facts.evidence().getAsJsonArray("hits").size()==limit && test.evaluate(facts,params);
                a.core.end();
            }
        }
        System.out.println("PASS X01 list and quotes 128/129 and 3/4, zero charge, mixed damage/vibration at capacity");
    }

    private static void hiddenVariants() {
        try (var a=assemble()) {
            for (String ref:List.of("u1","u2","u3")) actor(a,ref).witnessed=false;
            a.core.start(1);
            ok(a,"assign_research","research","{'action':'assign','node_ref':'m1'}");
            ok(a,"edit_behavior","create",RULE);
            a.core.end();
            var cfg=a.config.current().toJson();
            cfg.addProperty("blind_species_discovery",true);
            cfg.addProperty("max_commands_per_tick",64);
            ((GovernanceRegistry)a.config).register(GovernanceSnapshot.fromJson(cfg));
            a.core.start(2);
            int n=0;
            var before=a.core.balance();
            for (String species : List.of("spore:knight","spore:griefer","spore:unlisted")) {
                assert !a.perception.discovered(species);
                for (String variant : List.of("0","5","2147483648","random")) {
                    String args="'species':'"+species+"','variant':'"+variant+"'";
                    rejected(send(a,DEPLOY,"d"+(++n),PRODUCE.replace("'species':'spore:knight'",args),300),NOT_AVAILABLE);
                    rejected(send(a,"support_mind","m"+n,"{'node_ref':'m1','ability':'reinforce','params':{"+args+"}}",300),NOT_AVAILABLE);
                }
                String update="{'action':'template_update','expected_rev':1,'template_id':'tpl'";
                rejected(send(a,"edit_behavior","t"+n,update+",'species':'"+species+"'}",300),NOT_AVAILABLE);
                rejected(send(a,"edit_behavior","u"+n,update+"}",300),NOT_AVAILABLE);
                rejected(send(a,"edit_behavior","s"+n,update.replace("rev':1","rev':2")+"}",300),NOT_AVAILABLE);
            }
            assert a.core.balance().equals(before);
            a.core.end();
        }
        System.out.println("PASS D01 undiscovered species, numeric and random variants, support and omitted template rules");
    }
    private static void mixedReadRetention() {
        try (var a=assemble()) {
            var cfg=a.config.current().toJson();
            cfg.addProperty("max_commands_per_tick",64);
            ((GovernanceRegistry)a.config).register(GovernanceSnapshot.fromJson(cfg));
            a.core.start(1);
            String assignment="{'action':'assign','node_ref':'m1'}";
            assert send(a,"assign_research","paid",assignment,900).chargedE()>0;
            a.core.end();
            String[] tools={"manage_direct","order_status","order_status","edit_behavior","edit_behavior","vent_heat",
                    DEPLOY,DEPLOY,DEPLOY,"tune_mutation"};
            String[] payloads={"{'action':'list'}","{'action':'status'}","{'action':'battle_log'}",
                    "{'action':'list_blocks'}","{'action':'compare'}","{'action':'status'}",
                    "{'action':'queue_list'}",PRODUCE.replace("produce","quote"),
                    RANDOM.replace("produce","quote"),MUTATE.replace("bias","quote")};
            int n=0;
            String lastRandomId=null;
            long lastRandomExpiry=0;
            JsonObject lastRandomQuote=null;
            var tickets=a.core.ledger();
            for (int tick=2;tick<=49;tick++) {
                a.core.start(tick);
                for (int i=0;i<64;i++,n++) {
                    int k=n%tools.length;
                    String id="free"+n;
                    var receipt=ok(a,tools[k],id,payloads[k]);
                    assert receipt.chargedB()==0 && receipt.chargedE()==0 && receipt.heatDelta()==0;
                    if (k==8) {
                        lastRandomId=id;
                        lastRandomExpiry=tick+200L;
                        lastRandomQuote=object(receipt.privateResult(),"quote");
                        assert lastRandomQuote.has("quote_token");
                    }
                }
                a.core.end();
                assert tickets.size()<=129;
            }
            var saved=tickets.save();
            String dump=saved.toString();
            int bytes=dump.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
            assert saved.getAsJsonArray("receipts").size()==1 && !dump.contains("free") && bytes<2048;
            assert IdempotencyLedger.restore(saved).size()==1;
            a.core.start(50);
            var replay=send(a,DEPLOY,lastRandomId,payloads[8],lastRandomExpiry);
            assert replay.accepted() && replay.replay() && object(replay.privateResult(),"quote").equals(lastRandomQuote);
            String bound=RANDOM.replace("'random'","'"+string(lastRandomQuote,"quote_token")+"'");
            assert object(ok(a,DEPLOY,"useBound",bound).privateResult(),"quote").equals(lastRandomQuote);
            long energy=a.ledger.energy();
            rejected(send(a,"assign_research","paid",assignment,900),NOT_AVAILABLE);
            assert a.ledger.energy()==energy;
            a.core.end();
            a.core.start(1249);
            assert tickets.size()==2;
            a.core.end();
            System.out.println("PASS A06 "+n+" mixed reads, 128 temporary, TTL, 1 paid fingerprint, "+bytes+" saved bytes");
        }
    }
    private static void disconnectFire() {
        for (boolean unknown:List.of(false,true)) try (var a=assemble()) {
            var world=(DriverWorld)a.world;
            world.uncertainShot=unknown;
            a.core.start(1);
            ok(a,"bombard_point","cold",SHOT);
            a.core.end();
            var gun=actor(a,"u1");
            assert gun.ready==20;
            gun.linked=false;
            run(a,2,2);
            assert a.fire.stopped("ocold") && a.fire.unknown("ocold")==unknown;
            assert a.core.balance().reservedB()==(unknown?12*FIXED_SCALE:0);
            assert a.core.balance().reservedE()==(unknown?24*FIXED_SCALE:0);
            gun.linked=true;
            gun.ready=0;
            run(a,3,30);
            assert gun.ready==0 && a.fire.roundsFired("ocold")==(unknown?0:1);
            var proof=new dev.matriarchwill.registry.BombardReceipt("ocold","u1",1,true,false,null);
            a.fire.recordShot(proof,31);
            a.fire.recordShot(proof,31);
            assert a.fire.roundsFired("ocold")==1 && a.core.balance().reservedB()==0 && a.core.balance().reservedE()==0;
        }
        try (var a=assemble()) {
            var world=(DriverWorld)a.world;
            var other=world.add("gun","spore:howitzer",new Point(2,64,0));
            a.core.start(1);
            ok(a,"bombard_point","pair",SHOT.replace("'u1'","'u1','gun'"));
            a.core.end();
            assert actor(a,"u1").ready==20 && other.ready==20;
            actor(a,"u1").linked=false;
            run(a,2,2);
            assert !a.fire.stopped("opair");
            actor(a,"u1").linked=true;
            actor(a,"u1").ready=0;
            other.ready=0;
            run(a,3,3);
            assert a.fire.stopped("opair") && a.fire.roundsFired("opair")==2;
            assert actor(a,"u1").ready==0 && other.ready==20 && a.core.balance().reservedB()==0;
        }
        System.out.println("PASS N01 real disconnect during cooldown, reconnect, second shooter, unresolved and paid launches");
    }
    private static void quoteUnderLoad() {
        try (var a=assemble()) {
            a.core.start(1);
            var binding=object(ok(a,DEPLOY,"kept",RANDOM.replace("produce","quote")).privateResult(),"quote");
            a.core.end();
            String pair=RANDOM.replace("'placement'","'count':2,'placement'");
            int refused=0;
            for (int tick=2;tick<=33;tick++) {
                a.core.start(tick);
                var before=a.core.balance();
                for (int i=0;i<8;i++) rejected(limited(a,DEPLOY,"deny"+(++refused),pair,0,Long.MAX_VALUE),BUDGET_LIMIT);
                assert before.equals(a.core.balance()) && a.production.queueLength()==0;
                a.core.end();
            }
            a.core.start(34);
            String bound=RANDOM.replace("'random'","'"+string(binding,"quote_token")+"'");
            assert refused==256 && object(ok(a,DEPLOY,"use",bound).privateResult(),"quote").equals(binding);
            rejected(send(a,DEPLOY,"reuse",bound,201),STALE_ORDER);
            a.core.end();
        }
        System.out.println("PASS E05 explicit K survives 32 x 8 zero-cap rejections and is consumed once");
    }
    private static void discovery() {
        try (var a=assemble()) {
            var world=(DriverWorld)a.world;
            for (String ref:List.of("u1","u2","u3")) actor(a,ref).witnessed=false;
            a.core.start(1);
            ok(a,DEPLOY,"known",PRODUCE);
            String list="{'action':'queue_list'}";
            var clear=send(a,DEPLOY,"old",list,900);
            assert clear.accepted() && clear.privateResult().toString().contains("spore:knight");
            a.core.end();
            var cfg=a.config.current().toJson();
            cfg.addProperty("blind_species_discovery",true);
            ((GovernanceRegistry)a.config).register(GovernanceSnapshot.fromJson(cfg));
            a.core.start(2);
            rejected(send(a,DEPLOY,"old",list,900),NOT_AVAILABLE);
            assert !ok(a,DEPLOY,"new",list).privateResult().toString().contains("spore:knight");
            String code=a.perception.displayedSpecies("spore:howitzer");
            assert code.matches("unknown_sample_[0-9]{2,}");
            for (String op:List.of("get_units","query_units")) {
                String prefix=op.equals("get_units") ? "{" : "{'unit_refs':['u1','u3'],";
                var data=ok(a,op,op,prefix+"'species':'"+code+"'}").privateResult();
                var rows=data.getAsJsonArray("units");
                assert rows.size()==1 && id(rows.get(0).getAsJsonObject(),"unit_ref").equals("u1")
                        && !data.toString().contains("howitzer") : data;
            }
            rejected(send(a,DEPLOY,"direct",PRODUCE,900),NOT_AVAILABLE);
            rejected(send(a,DEPLOY,"code",PRODUCE.replace("spore:knight",code),900),INVALID_REQUEST);
            var heir=world.add("heir","spore:griefer",new Point(400,64,0));
            heir.witnessed=false;
            a.evolution.recordSuccessor("u2","heir",2);
            assert a.perception.discovered("spore:griefer");
            a.evolution.recordSuccessor("u2","u3",2);
            assert !a.perception.discovered("spore:knight");
            a.core.end();
            a.core.start(3);
            String inquiry=RANDOM.replace("produce","quote");
            var offer=ok(a,DEPLOY,"draw",inquiry);
            var quote=object(offer.privateResult(),"quote");
            assert string(quote,"species").equals("unknown") && !quote.toString().contains("knight") : quote;
            assert send(a,DEPLOY,"draw",inquiry,203).replay();
            String bound=RANDOM.replace("'random'","'"+string(quote,"quote_token")+"'");
            var made=ok(a,DEPLOY,"made",bound);
            assert object(made.privateResult(),"quote").equals(quote);
            rejected(send(a,DEPLOY,"spent",bound,900),STALE_ORDER);
            String actual=a.production.save().orders().get("made").plan().species();
            assert !a.perception.discovered(actual);
            a.core.end();
            // Observe the delivery before another sight refresh can count the newborn as witnessed.
            int tick=3;
            while (a.production.deliveries().deliveredCount()<2 && tick<500) run(a,++tick,tick);
            assert a.production.deliveries().deliveredCount()==2 && a.perception.discovered(actual)
                    && a.perception.discovered("spore:knight") : a.production.save();
            assert a.core.balance().reservedB()==0 && a.core.balance().reservedE()==0;
        }
        System.out.println("PASS D01 D02 D03 E05 live blind switch, aliases, hidden bound draw, joined child and one successor");
    }

    private static void projection() {
        try (var a=assemble()) {
            a.core.start(1);
            var desk=new DeskProjection(a);
            int n=0;
            for (int[] counts:new int[][]{{0,1},{1,1},{1,0},{0,0},{9,9},{0,11},{-1,1}}) {
                int sent=counts[0],review=counts[1];
                var request=request(a,TRANSFER,"r"+n,PAY,FIXED_SCALE,FIXED_SCALE);
                var data=new JsonObject();
                data.addProperty("in_transit_count",sent);
                data.addProperty("transfer_review_count",review);
                var r=new ToolResult(a.scope.sessionEpoch(),request.requestId(),true,true,null,null,false,null,0,0,0,
                        1L,1L,review>0 && sent==0 ? PENDING_REVIEW : null,data,json("{'secret':'never_publish'}"));
                desk.record(request,r,9);
                var row=desk.panels().getAsJsonArray("tools").get(n++).getAsJsonObject();
                boolean valid=sent>=0 && review>=0 && sent+review<=10;
                String stage=!valid ? "unknown" : review>0 ? "pending_review" : sent>0 ? "in_transit" : "unknown";
                assert string(row,"stage").equals(stage) && flag(row,"ok")==stage.equals("in_transit") : row;
                assert !row.toString().contains("never_publish") && tick(row,"tick")==1;
                assert valid ? integer(row,"in_transit_count")==sent && integer(row,"transfer_review_count")==review
                        : !row.has("in_transit_count") && !row.has("transfer_review_count");
            }
            a.core.end();
        }
        System.out.println("PASS V04 zero-sent review, partial, confirmed, empty and impossible public counts");
    }

    public static void main(String[] args) throws Exception {
        behaviorContract();
        hiddenVariants();
        domain();
        rulesAndPulse();
        cameraAndRevocation();
        membership();
        capsAndPersistence();
        mixedReadRetention();
        disconnectFire();
        quoteUnderLoad();
        discovery();
        projection();
    }
}
