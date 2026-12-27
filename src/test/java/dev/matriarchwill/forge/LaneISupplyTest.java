package dev.matriarchwill.forge;

import com.google.gson.*;
import dev.matriarchwill.api.EconomyService.IncomeSource;
import dev.matriarchwill.api.WorldBridgePort.BlockPos;
import dev.matriarchwill.config.GovernanceSnapshot;
import dev.matriarchwill.core.*;
import dev.matriarchwill.core.Envelope.*;
import dev.matriarchwill.mind.SupplyNetwork;
import dev.matriarchwill.natural.ProtoIncome;
import dev.matriarchwill.registry.GovernanceRegistry;
import java.nio.file.Path;
import java.util.*;
import static dev.matriarchwill.core.Protocol.*;

/** Uses the shared service graph. Only the host's loaded locations and natural +1 events are fixtures. */
public final class LaneISupplyTest {
    private static final String DEPLOY="deploy_and_produce";
    private static final long S=FIXED_SCALE, AMOUNT=120001;
    private static final String SEND="{'transfers':[{'from':'vault','to':'m4','amount_b':'120001'}]}";
    private static final JsonObject evidence=new JsonObject();
    private LaneISupplyTest() {}
    private static QueenAssembly host(SessionAuthManager auth,IdempotencyLedger tickets,Map<String,JsonObject> state) {
        if (auth.requiresSetup()) auth.setup(GriefMode.STANDARD);
        require(auth.claim(auth.owner()==null ? UUID.randomUUID() : auth.owner(),"minecraft:overworld",false));
        var config=new GovernanceRegistry();
        var json=config.current().toJson();
        json.addProperty("vault_initial_b",1000);
        config.register(GovernanceSnapshot.fromJson(json));
        return new QueenAssembly(new DriverWorld(Path.of("build-work","offline"),auth,config),tickets,state);
    }
    private static QueenAssembly start(boolean relay) {
        var a=host(new SessionAuthManager(),new IdempotencyLedger(),Map.of());
        var state=a.world.privateState();
        var old=state.getAsJsonArray("facilities").get(0).getAsJsonObject();
        var facilities=new JsonArray();
        for(int i=1;i<=6;i++) {
            var actor=old.deepCopy();
            actor.addProperty("incarnation",UUID.randomUUID().toString());
            actor.addProperty("id",100+i);
            actor.addProperty("ref",i==6?"c1":"m"+i);
            actor.addProperty("type",i==6?"spore:cradle":"spore:proto");
            actor.addProperty("balance",20*S);
            actor.addProperty("linked",relay || i>=4);
            object(actor,"point").addProperty("x",i<=4?250*i:i==5?1180:1000);
            object(actor,"point").addProperty("z",0);
            facilities.add(actor);
        }
        state.add("facilities",facilities);
        state.add("balances",new JsonObject());
        a.world.restorePrivate(state);
        a.core.start(1);
        return a;
    }
    private static ToolResult request(QueenAssembly a,String op,String id,String args) {
        return a.core.acceptDecoded(id,new ToolRequest(a.scope.sessionEpoch(),id,op,null,null,null,null,5000,
                Long.MAX_VALUE,Long.MAX_VALUE,parse(args.replace((char)39,'"'))));
    }
    private static JsonObject ok(QueenAssembly a,String op,String id,String args) {
        var r=request(a,op,id,args);
        assert r.accepted() && r.error()==null:r.toJson();
        return r.privateResult();
    }
    private static JsonObject quote(QueenAssembly a,String key,int x,int y,int z,String tier,int rate,int energy) {
        var r=ok(a,DEPLOY,key,"{'action':'quote','species':'spore:sieger','placement':{'mode':'exact','pos':{"
                +"'x':"+x+",'y':"+y+",'z':"+z+"}}}");
        var q=object(r,"quote");
        assert string(q,"zone_tier").equals(tier) && amount(q,"distance_surcharge_b")==rate*S:q;
        assert amount(q,"out_of_range_e")==energy*S && amount(q,"total_b")==(110+rate)*S;
        assert amount(q,"total_e")==(5+energy)*S;
        evidence.add(key,q);
        return q;
    }
    private static void pricing() {
        try(var a=start(false)) {
            quote(a,"core",256,128,0,"queen_core",0,0);
            quote(a,"high",10,129,0,"out_of_range",50,6);
            quote(a,"corner",200,64,200,"out_of_range",50,6);
            quote(a,"blind",2000,64,0,"out_of_range",50,6);
            var direct=quote(a,"directPrice",1000,64,0,"mind_zone",24,0);
            assert string(direct,"route_mode").equals("direct");
            var support=request(a,"support_mind","isolated","{'node_ref':'m4','ability':'deploy_organ','params':{'kind':'spore:mound'}}");
            assert support.accepted() && support.chargedB()==30*S*124/100 && support.chargedE()==0:support.toJson();
            evidence.add("isolatedSupport",support.toJson().get("charged_b"));
            a.core.end();
        }
        try(var a=start(true)) {
            var relay=quote(a,"relayPrice",1000,64,0,"mind_zone",9,0);
            assert integer(relay,"relay_hops")==3 && string(relay,"route_mode").equals("relay");
            var support=request(a,"support_mind","front","{'node_ref':'m4','ability':'deploy_organ','params':{'kind':'spore:mound'}}");
            assert support.accepted() && support.chargedB()==30*S*109/100 && support.chargedE()==0;
            evidence.add("connectedSupport",support.toJson().get("charged_b"));
            var queue=ok(a,DEPLOY,"queue","{'action':'produce','species':'spore:inf_human','count':2,"
                    +"'placement':{'mode':'exact','pos':{'x':1000,'y':64,'z':0}}}");
            assert amount(object(queue,"quote"),"distance_surcharge_b")==4*S*9/100;
            long before=a.ledger.biomass();
            assert a.core.balance().reservedB()==10*S+4*S*109/100;
            a.core.end();
            a.minds.lost("m2");
            for(int i=2;i<=201;i++) { a.core.start(i);a.core.end(); }
            assert a.core.balance().reservedB()==0;
            // The network changed during incubation. Do not spawn against an obsolete 9% quote.
            assert a.ledger.biomass()==before+200L*2000 && a.production.deliveries().failedCount()==2;
            a.core.start(202);
            var renewed=ok(a,DEPLOY,"renewed","{'action':'produce','species':'spore:inf_human','count':2,"
                    +"'placement':{'mode':'exact','pos':{'x':1000,'y':64,'z':0}}}");
            assert amount(object(renewed,"quote"),"distance_surcharge_b")==4*S*24/100;
            a.core.end();
            for(int i=203;i<=402;i++) { a.core.start(i); a.core.end(); }
            assert a.ledger.biomass()==before+401L*2000-10*S-4*S*124/100;
        }
    }
    private static final class Store implements ProtoIncome.Access {
        int points=30;
        long tick;
        @Override public ProtoIncome.Observation read(Object source,IncomeSource kind) {
            return new ProtoIncome.Observation((String)source,tick,points,false);
        }
        @Override public boolean takePoint(Object source,IncomeSource kind,int expected) {
            if(expected!=points || points<=0) return false;
            points--;
            return true;
        }
        void gain(String ref,IncomeSource kind) {
            tick+=100;
            ProtoIncome.observe(ref,kind,false);
            points++;
            ProtoIncome.observe(ref,kind,true);
        }
    }
    private static void tribute(IncomeSource kind) {
        try(var a=start(true)) {
            String ref=kind==IncomeSource.MIND?"m4":"c1";
            var store=new Store();
            ProtoIncome.install(new ProtoIncome(a.ledger,store));
            long initial=a.ledger.biomass();
            store.gain(ref,kind);
            assert store.points==31 && a.ledger.biomass()==initial;
            store.gain(ref,kind);
            assert store.points==31 && a.ledger.biomass()==initial+109200;
            var paid=a.ledger.lastTribute().orElseThrow();
            assert paid.gross()==S && paid.loss()==10800 && paid.credited()==109200;
            evidence.add(kind.name()+"Relay",paid.json());
            a.minds.lost("m2");
            store.gain(ref,kind);
            if(kind==IncomeSource.CRADLE) store.gain(ref,kind);
            var isolated=a.ledger.lastTribute().orElseThrow();
            assert isolated.loss()==28800 && isolated.credited()==91200 && isolated.mode().equals("direct");
            assert store.points==(kind==IncomeSource.MIND?31:32);
            assert a.ledger.biomass()==initial+109200+91200;
            evidence.add(kind.name()+"Direct",isolated.json());
            a.core.end();
        } finally { ProtoIncome.install(null); }
    }
    private static QueenAssembly restart(QueenAssembly a) {
        var auth=SessionAuthManager.restore(a.world.auth.save());
        var tickets=IdempotencyLedger.restore(a.core.ledger().save());
        var sections=DomainState.snapshot(a);
        a.close();
        return host(auth,tickets,sections);
    }
    private static JsonObject latest(QueenAssembly a) {
        return a.core.balance().json().getAsJsonArray("transfers").get(0).getAsJsonObject();
    }
    private static void shipment(boolean relay,String victim) {
        String name=!relay ? "direct" : victim==null ? "normal" : "lost"+victim;
        var a=start(relay);
        try {
            long before=a.ledger.biomass();
            var sent=ok(a,"transfer_biomass","shipment",SEND).getAsJsonArray("results").get(0).getAsJsonObject();
            assert a.ledger.biomass()==before-AMOUNT;
            int due=relay?251:501;
            assert tick(sent,"arrive_tick")==due && amount(sent,"distance_loss_b")== (relay?10800:28800);
            assert sent.getAsJsonArray("relay_node_refs").size()==(relay?3:0);
            evidence.add(name+"Sent",sent);
            var live=ok(a,"query_minds","query","{}");
            assert integer(live,"in_transit_count")==1;
            assert integer(a.core.panels(),"in_transit_count")==1;
            assert integer(a.core.balance().json(),"in_transit_count")==1;
            assert request(a,"transfer_biomass","shipment",SEND).replay() && a.ledger.biomass()==before-AMOUNT;
            a.core.end();
            if(victim!=null) a.minds.lost(victim);
            a=restart(a);
            assert a.minds.transfers().save().pending().size()==1;
            a.core.start(2);
            long locked=a.ledger.biomass();
            var retry=request(a,"transfer_biomass","shipment",SEND);
            assert (retry.replay() || !retry.accepted()) && a.ledger.biomass()==locked;
            if (victim!=null) {
                assert !a.minds.online(victim);
                var dead=a.minds.save(a.scope.queenEpoch()).nodes().stream()
                        .filter(n -> n.sample().ref().equals(victim)).findFirst().orElseThrow().sample();
                assert dead.balance()==0 && dead.reserved()==0;
                assert string(latest(a),"status").equals("aborted") && locked==before-AMOUNT+2000+54600;
            } else assert locked==before-AMOUNT+2000;
            a.core.end();
            if (victim==null) {
                a.core.start(due-1);
                assert string(latest(a),"status").equals("in_transit");
                a.core.end();
                a.core.start(due);
                assert string(latest(a),"status").equals("arrived");
                assert amount(latest(a),"destination_credited_b")==AMOUNT-(relay?10800:28800);
                a.core.end();
            }
            evidence.add(name+"Settled",latest(a));
            long settled=a.ledger.biomass();
            a=restart(a);
            a.core.start(due+1);
            assert a.ledger.biomass()==settled+2000;
            assert a.minds.transfers().save().pending().isEmpty() && a.minds.transfers().save().recent().size()==1;
            assert latest(a).equals(evidence.get(name+"Settled"));
            if(victim==null) assert a.minds.activeSample("m4").orElseThrow().balance()==20*S+AMOUNT-(relay?10800:28800);
            a.core.end();
        } finally { a.close(); }
    }
    private static void pauseAndReplace() {
        var a=start(true);
        try {
            ok(a,"transfer_biomass","pause",SEND);
            a.core.end();
            var auth=a.world.auth;
            var prior=auth.scopes();
            auth.pause();
            a.core.revoke(prior,1);
            a=a.current();
            assert a.minds.transfers().save().pending().size()==1;
            auth.resume();
            a=a.current();
            a.core.start(2);
            assert integer(a.core.balance().json(),"in_transit_count")==1;
            a.core.end();
            prior=auth.scopes();
            assert auth.death(auth.owner());
            a.core.revoke(prior,2);
            assert auth.claim(UUID.randomUUID(),"minecraft:overworld",true);
            a=a.current();
            assert !a.scope.queenEpoch().equals(prior.queenEpoch());
            a.core.start(500);
            assert a.minds.transfers().save().pending().isEmpty();
            assert a.minds.transfers().save().recent().isEmpty();
            assert a.ledger.biomass()==1000*S+2000 && a.core.balance().reservedB()==0;
            assert a.ledger.energy()==a.config.current().energyInitial()*S+1800;
            a.core.end();
        } finally { a.close(); }
    }
    private static void neighbours() {
        try(var a=start(true)) {
            var near=ok(a,"transfer_biomass","near","{'transfers':[{'from':'m4','to':'m5','amount_b':'120001'}]}")
                    .getAsJsonArray("results").get(0).getAsJsonObject();
            assert amount(near,"distance_loss_b")==0 && tick(near,"arrive_tick")==91;
            evidence.add("neighbours",near);
            a.core.end();
            a.minds.offline("m5");
            a.minds.tickStart(120);
            assert string(latest(a),"status").equals("in_transit");
            evidence.add("unloaded",latest(a));
            a.core.start(121);
            assert string(latest(a),"status").equals("arrived");
            evidence.add("resumed",latest(a));
            a.core.end();
        }
    }
    public static void main(String[] args) {
        if(!LaneISupplyTest.class.desiredAssertionStatus()) throw new IllegalStateException("Enable assertions");
        pricing();
        tribute(IncomeSource.MIND);
        tribute(IncomeSource.CRADLE);
        shipment(false,null);
        shipment(true,null);
        shipment(true,"m2");
        shipment(true,"m4");
        neighbours();
        pauseAndReplace();
        JsonArray distances=new JsonArray();
        for(int d:new int[]{0,256,257,512,768,1024,1280,2000}) {
            distances.add(SupplyNetwork.resolveRoute(new BlockPos(0,0,0),new BlockPos(d,64,0),Map.of(),
                    GovernanceSnapshot.defaults()).loss(100));
        }
        evidence.add("steps",distances);
        if (args.length==1 && args[0].equals("--json")) System.out.println(evidence);
        else System.out.println("LaneISupplyTest PASS three zones, local and relay receipts, both losses, recovery and replay");
    }
}
