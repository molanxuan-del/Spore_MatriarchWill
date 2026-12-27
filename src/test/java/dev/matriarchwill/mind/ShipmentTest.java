package dev.matriarchwill.mind;

import com.google.gson.JsonObject;
import dev.matriarchwill.api.WorldBridgePort.BlockPos;
import dev.matriarchwill.config.GovernanceSnapshot;
import dev.matriarchwill.economy.Fixture;
import static dev.matriarchwill.core.Protocol.*;

public final class ShipmentTest {
    private static final long S=FIXED_SCALE, B=S+1;
    private ShipmentTest() {}
    private static void sample(Fixture f,String ref,int x,long balance,long reserved,boolean dormant) {
        f.minds.sample(new MindNetworkManager.Sample(ref,"r","overworld",new BlockPos(x,0,0),true,dormant,
                balance,reserved,f.now));
    }
    private static Fixture network() throws Exception {
        var f=new Fixture();
        for (int i=1;i<=4;i++) sample(f,"m"+i,i*250,5*S,S,false);
        return f;
    }
    private static String args(String from,String to,long amount) {
        return "{'transfers':[{'from':'"+from+"','to':'"+to+"','amount_b':'"+amount+"'}]}";
    }
    private static JsonObject send(Fixture f,String key,String from,String to,long amount) {
        var result=f.call("transfer_biomass",key,args(from,to,amount));
        assert result.accepted() && result.applied()==null && result.chargedE()==S;
        assert flag(result.privateResult(),"total_conserved");
        var r=result.privateResult().getAsJsonArray("results").get(0).getAsJsonObject();
        assert string(r,"status").equals("in_transit") && amount(r,"in_transit_b")==amount(r,"net_deliver_b");
        conserved(r);
        return r;
    }
    private static JsonObject last(Fixture f) {
        var r=f.minds.transfers().summary().getAsJsonArray("transfers").get(0).getAsJsonObject();
        conserved(r);
        return r;
    }
    private static void conserved(JsonObject r) {
        assert amount(r,"origin_debited_b")==amount(r,"distance_loss_b")+amount(r,"in_transit_b")
                +amount(r,"abort_loss_b")+amount(r,"refund_b")+amount(r,"destination_credited_b"):r;
    }
    private static void intercepted(String victim) throws Exception {
        var f=network();
        long original=f.ledger.biomass();
        var r=send(f,"relay","vault","m4",B);
        assert f.ledger.biomass()==original-B && f.minds.node("m4").balance==5*S;
        assert integer(r,"relay_hops")==3 && amount(r,"distance_loss_b")==10800 && tick(r,"arrive_tick")==251;
        assert f.call("set_mind_rule","guard","{'action':'upsert','node_ref':'"+victim
                +"','rule_kind':'local_contingency','condition':{},'contingency_action':{'kind':'local_reinforce',"
                +"'species':'spore:inf_human','count':1},'budget_cap_b':'120000','expires_tick':'200',"
                +"'max_uses':1,'cooldown_ticks':1}").accepted();
        assert f.minds.node(victim).reserved()==2*S;
        f.minds.lost(victim);
        f.minds.lost(victim);
        var dead=f.minds.node(victim);
        assert dead.balance==0 && dead.free()==0 && dead.reserved()==0 && dead.earmarked==0;
        assert dead.sample.balance()==0 && dead.sample.reserved()==0 && !f.minds.online(victim);
        f.now=2;
        sample(f,victim,500,50*S,0,false);
        assert dead.balance==0 && !f.minds.online(victim);
        f.minds.tickStart(2);
        var receipt=last(f);
        assert string(receipt,"status").equals("aborted");
        assert amount(receipt,"abort_loss_b")==54601 && amount(receipt,"refund_b")==54600;
        assert f.ledger.biomass()==original-B+54600 && !f.minds.transfers().summary().toString().contains("world");
        f.minds.tickStart(500);
        assert f.ledger.biomass()==original-B+54600;
        f.now=501;
        var direct=send(f,"fallback","vault",victim.equals("m4")?"m3":"m4",B);
        assert string(direct,"route_mode").equals(victim.equals("m4")?"relay":"direct");
    }
    private static void unload() throws Exception {
        var f=network();
        var r=send(f,"hold","vault","m4",B);
        f.minds.offline("m2");
        f.minds.offline("m4");
        f.minds.tickStart(1000);
        assert string(last(f),"status").equals("in_transit");
        f.now=1001;
        sample(f,"m4",1000,5*S,S,false);
        sample(f,"m2",500,5*S,S,true);
        f.minds.tickStart(1001);
        assert amount(last(f),"in_transit_b")==109201;
        f.now++;
        sample(f,"m2",500,5*S,S,false);
        f.writable=false;
        f.minds.tickStart(1002);
        assert f.minds.node("m4").balance==5*S && !f.minds.transfers().save().pending().isEmpty();
        f.writable=true;
        f.minds.tickStart(1003);
        f.minds.tickStart(1004);
        assert f.minds.node("m4").balance==5*S+109201;
        assert string(last(f),"status").equals("arrived") && amount(last(f),"destination_credited_b")==109201;
        assert id(last(f),"transfer_id").equals(id(r,"transfer_id"));
        f.now=1005;
        var neighbour=send(f,"near","m4","m3",B);
        assert amount(neighbour,"distance_loss_b")==0 && tick(neighbour,"arrive_tick")==1130;
        assert f.minds.node("m4").balance==5*S+109201-B;
        f.minds.tickStart(1129);
        assert f.minds.node("m3").balance==5*S;
        f.minds.tickStart(1130);
        assert f.minds.node("m3").balance==5*S+B;
    }
    private static void endpoints() throws Exception {
        var f=network();
        var r=send(f,"home","m4","vault",B);
        long net=amount(r,"net_deliver_b");
        assert f.ledger.transferIn(f.ledger.space());
        assert f.ledger.biomass()==f.ledger.capacityB()-net && f.ledger.space()==0;
        assert !f.call("transfer_biomass","over",args("m3","vault",S)).accepted();
        f.minds.tickStart(251);
        assert f.ledger.biomass()==f.ledger.capacityB() && f.ledger.space()==0;
        assert amount(last(f),"destination_credited_b")==net;
        var both=network();
        send(both,"gone","m1","m4",B);
        both.minds.lost("m1");
        both.minds.lost("m4");
        both.minds.tickStart(2);
        assert amount(last(both),"refund_b")==0 && amount(last(both),"abort_loss_b")==amount(last(both),"net_deliver_b");
        var lostOrigin=network();
        send(lostOrigin,"refund","m1","m4",B);
        lostOrigin.minds.lost("m2");
        lostOrigin.minds.offline("m1");
        lostOrigin.minds.tickStart(3);
        assert string(last(lostOrigin),"status").equals("pending_refund");
        lostOrigin.now=4;
        sample(lostOrigin,"m1",250,5*S-B,S,false);
        lostOrigin.minds.tickStart(4);
        assert amount(last(lostOrigin),"refund_b")==56400 && lostOrigin.minds.node("m1").balance==5*S-B+56400;
        var interrupted=network();
        send(interrupted,"pending","m1","m4",B);
        interrupted.minds.lost("m2");
        interrupted.minds.offline("m1");
        interrupted.minds.tickStart(2);
        assert amount(last(interrupted),"pending_refund_b")==56400;
        interrupted.minds.lost("m1");
        interrupted.minds.tickStart(3);
        assert interrupted.minds.transfers().save().pendingRefunds().isEmpty();
        assert amount(last(interrupted),"origin_refunded_b")==0 && amount(last(interrupted),"refund_b")==0;
        assert amount(last(interrupted),"abort_loss_b")==amount(last(interrupted),"net_deliver_b");
        var clipped=network();
        send(clipped,"clipped","vault","m4",B);
        assert clipped.ledger.transferIn(clipped.ledger.space()-3);
        clipped.minds.lost("m3");
        clipped.minds.tickStart(2);
        assert amount(last(clipped),"refund_b")==54600 && amount(last(clipped),"abort_loss_b")==54601;
        assert amount(last(clipped),"origin_refunded_b")==3 && amount(last(clipped),"pending_refund_b")==54597;
        var json=new com.google.gson.Gson();
        var saved=json.toJson(clipped.minds.save("queen"));
        assert saved.contains("pending_refunds");
        var changed=new Fixture();
        changed.minds.restore("other",json.fromJson(saved,MindNetworkManager.State.class));
        changed.minds.tickStart(3);
        assert changed.ledger.biomass()==120*S && changed.minds.transfers().save().pendingRefunds().isEmpty();
        for (int part:new int[]{97,54500}) {
            var restarted=new Fixture();
            restarted.minds.restore("queen",json.fromJson(saved,MindNetworkManager.State.class));
            assert restarted.ledger.transferIn(restarted.ledger.space()-part);
            restarted.minds.tickStart(4);
            assert restarted.ledger.space()==0;
            saved=json.toJson(restarted.minds.save("queen"));
            assert amount(last(restarted),"pending_refund_b")== (part==97?54500:0);
            assert restarted.ledger.spend(100,0);
            restarted.minds.tickStart(5);
            assert restarted.ledger.space()==(part==97?0:100);
        }
        assert clipped.ledger.space()==0;
        var revoked=network();
        send(revoked,"prior","vault","m4",B);
        revoked.minds.reignChanged();
        revoked.minds.connected(true);
        revoked.minds.tickStart(501);
        assert revoked.minds.transfers().save().pending().isEmpty() && revoked.ledger.biomass()==120*S-B;
        assert revoked.minds.node("m4").balance==5*S;
    }
    private static void limits() throws Exception {
        var f=network();
        f.ledger.advance(1,4,0);
        var home=send(f,"home","m4","vault",B);
        long promised=amount(home,"net_deliver_b");
        assert promised==109201 && f.ledger.transferIn(f.ledger.space());
        assert !f.ledger.transferIn(1);
        f.ledger.advance(250,0,0);
        f.minds.tickStart(251);
        assert string(last(f),"status").equals("in_transit") && f.ledger.space()==0;
        assert f.ledger.spend(f.ledger.biomass()-f.ledger.capacityB()+promised,0);
        f.minds.tickStart(252);
        assert f.ledger.biomass()==f.ledger.capacityB() && f.ledger.space()==0;
        assert string(last(f),"status").equals("arrived");
        var split=network();
        var mixed=split.call("transfer_biomass","batch","{'transfers':[{'from':'m1','to':'m2','amount_b':'480000'},"
                +"{'from':'m1','to':'m3','amount_b':'1'},{'from':'m2','to':'vault','amount_b':'480001'}]}");
        assert !mixed.accepted() && mixed.error()==PublicError.BUDGET_LIMIT && mixed.chargedE()==0;
        assert split.minds.node("m1").free()==4*S && split.minds.node("m2").balance==5*S && split.writes==0;
        send(split,"within","m1","m2",4*S);
        split.minds.sample(new MindNetworkManager.Sample("m2","r","other",new BlockPos(500,0,0),true,false,5*S,S,2));
        split.minds.tickStart(150);
        assert !split.minds.online("m2") && string(last(split),"status").equals("in_transit");
        split.now=151;
        sample(split,"m2",500,5*S,S,false);
        split.minds.tickStart(151);
        assert split.minds.node("m2").balance==9*S;
    }
    private static void principalCaps() throws Exception {
        for (String request:java.util.List.of(args("m1","m2",S),args("m1","vault",S),args("vault","m2",S),
                "{'transfers':[{'from':'vault','to':'m2','amount_b':'120000'},{'from':'m1','to':'vault','amount_b':'120000'}]}")) {
            var input=parse(request.replace((char)39,(char)34));
            int legs=input.getAsJsonArray("transfers").size();
            long total=legs*S;
            for (long cap:new long[]{0,total-1,total,total+1}) {
                var f=network();
                var original=f.context("transfer_biomass","caps",input);
                var req=new dev.matriarchwill.core.Envelope.ToolRequest("session","caps","transfer_biomass",
                        null,null,null,null,1000,cap,S,input);
                var ctx=new dev.matriarchwill.registry.ToolContext(original.scopes(),req,1,f.config,f,event->true);
                var handler=f.registry.find("transfer_biomass").orElseThrow();
                var quote=handler.quote(ctx,input);
                if (cap<total) {
                    assert quote.error()==PublicError.BUDGET_LIMIT;
                    assert f.ledger.biomass()==120*S && f.ledger.energy()==18*S && f.writes==0;
                    assert f.minds.transfers().save().pending().isEmpty();
                } else {
                    var ticket=f.ledger.reserve(ctx,quote);
                    var result=handler.execute(ctx,input,ticket);
                    f.ledger.settle(ticket,result);
                    assert result.accepted() && result.chargedE()==S;
                    assert amount(result.privateResult(),"principal_sent_b")==total;
                    assert f.minds.transfers().save().pending().size()==legs;
                }
            }
        }
    }
    private static void ambiguity() throws Exception {
        for (String target:new String[]{"vault","m4"}) {
            var pair=network();
            pair.uncertainAt=2;
            var body="{'transfers':[{'from':'m1','to':'m2','amount_b':'120000'},"
                    +"{'from':'m3','to':'"+target+"','amount_b':'120000'}]}";
            var result=pair.call("transfer_biomass","split",body);
            assert result.error()==PublicError.PENDING_REVIEW && result.chargedE()==S;
            var parts=result.privateResult().getAsJsonArray("results");
            assert string(parts.get(0).getAsJsonObject(),"status").equals("in_transit");
            assert string(parts.get(1).getAsJsonObject(),"status").equals("pending_review");
            assert amount(result.privateResult(),"principal_sent_b")==S && pair.writes==2;
            assert pair.minds.transfers().save().pending().size()==1 && pair.minds.transfers().save().debitReviews().size()==1;
            assert pair.call("transfer_biomass","split",body).chargedE()==0 && pair.writes==2;
        }
        var first=network();
        first.uncertain=true;
        var only=first.call("transfer_biomass","just",args("m1","vault",S));
        assert only.accepted() && only.error()==PublicError.PENDING_REVIEW && only.chargedE()==0;
        assert first.ledger.availableE()==18*S && first.minds.transfers().save().pending().isEmpty();
        var split=network();
        split.uncertain=true;
        var batch="{'transfers':[{'from':'vault','to':'m2','amount_b':'120000'},{'from':'m1','to':'vault','amount_b':'120000'}]}";
        var input=parse(batch.replace((char)39,(char)34));
        var ctx=split.context("transfer_biomass","limit",input);
        for (long cap:new long[]{0,2*S-1}) {
            var request=new dev.matriarchwill.core.Envelope.ToolRequest("session","limit","transfer_biomass",null,null,null,null,
                    1000,cap,S,input);
            var capped=new dev.matriarchwill.registry.ToolContext(ctx.scopes(),request,1,split.config,split,event->true);
            assert split.registry.find("transfer_biomass").orElseThrow().quote(capped,input).error()==PublicError.BUDGET_LIMIT;
            assert split.ledger.biomass()==120*S && split.writes==0;
        }
        var out=split.call("transfer_biomass","mixed",batch);
        assert out.accepted() && out.error()==PublicError.PENDING_REVIEW && out.chargedE()==S;
        assert split.ledger.biomass()==119*S && split.ledger.energy()==17*S && split.writes==1;
        var rows=out.privateResult().getAsJsonArray("results");
        assert string(rows.get(0).getAsJsonObject(),"status").equals("in_transit");
        assert string(rows.get(1).getAsJsonObject(),"status").equals("pending_review");
        var copy=new Fixture();
        var gson=new com.google.gson.Gson();
        copy.minds.restore("queen",gson.fromJson(gson.toJson(split.minds.save("queen")),MindNetworkManager.State.class));
        sample(copy,"m1",250,5*S,0,false);
        assert copy.call("transfer_biomass","mixed",batch).chargedE()==0;
        assert copy.call("transfer_biomass","again",args("m1","vault",1)).error()==PublicError.PENDING_REVIEW;
        assert copy.writes==0 && copy.minds.transfers().save().debitReviews().size()==1;
        assert copy.ledger.biomass()==120*S && copy.minds.transfers().save().pending().size()==1;
        var f=network();
        send(f,"ambiguous","vault","m4",B);
        f.uncertain=true;
        f.minds.tickStart(251);
        f.minds.tickStart(252);
        assert f.writes==1 && string(last(f),"status").equals("pending_review");
        var restored=new Fixture();
        restored.minds.restore("queen",f.minds.save("queen"));
        for(int i=1;i<=4;i++) sample(restored,"m"+i,250*i,5*S,S,false);
        restored.minds.tickStart(500);
        assert restored.writes==0 && integer(restored.minds.transfers().summary(),"transfer_review_count")==1;
        assert string(last(restored),"status").equals("pending_review");
    }
    private static void pipeline() throws Exception {
        var f=network();
        f.uncertain=true;
        var auth=new dev.matriarchwill.forge.SessionAuthManager();
        auth.setup(null);
        assert auth.claim(java.util.UUID.randomUUID(),"overworld",false);
        var receipts=new dev.matriarchwill.core.IdempotencyLedger();
        var pipe=new dev.matriarchwill.core.ToolPipeline(f.registry,()->f.config,auth,f,e->true,receipts,f.ledger,
                new dev.matriarchwill.core.ToolPipeline.Gates() {
                    public boolean heatFits(dev.matriarchwill.registry.ToolContext c,float delta) { return true; }
                    public boolean applyHeat(dev.matriarchwill.registry.ToolContext c,float delta) { return true; }
                    public boolean canReplay(dev.matriarchwill.registry.ToolContext c,dev.matriarchwill.core.Envelope.ToolResult r) { return true; }
                });
        var input=parse(("{'transfers':[{'from':'vault','to':'m2','amount_b':'120000'},"
                +"{'from':'m1','to':'vault','amount_b':'120000'}]}").replace((char)39,(char)34));
        for (long cap:new long[]{0,2*S}) {
            var request=new dev.matriarchwill.core.Envelope.ToolRequest(auth.scopes().sessionEpoch(),"case"+cap,
                    "transfer_biomass",null,null,null,null,1000,cap,S,input);
            var out=pipe.submit(request,1);
            if (cap==0) {
                assert !out.accepted() && out.error()==PublicError.BUDGET_LIMIT && f.writes==0;
                assert f.ledger.availableB()==120*S && f.ledger.availableE()==18*S;
            } else {
                assert out.accepted() && out.error()==PublicError.PENDING_REVIEW && out.chargedE()==S && out.chargedB()==0;
                assert out.privateResult().getAsJsonArray("results").size()==2;
                assert pipe.submit(request,2).replay() && f.writes==1 && receipts.needsReview(auth.scopes(),request.requestId());
                assert f.ledger.energy()==17*S && f.ledger.availableE()==17*S && f.ledger.biomass()==119*S;
                assert f.minds.transfers().save().pending().size()==1;
            }
        }
    }
    private static void replayRetention() throws Exception {
        var f=network();
        var config=f.config.toJson();
        config.addProperty("cost_transfer_e",0);
        f.config=GovernanceSnapshot.fromJson(config);
        var service=f.minds.transfers();
        var input=parse(args("m1","m2",1).replace((char)39,(char)34));
        for (int i=0;i<1000;i++) {
            assert f.call("transfer_biomass","move"+i,args("m1","m2",1)).accepted();
        }
        assert service.replay(f.context("transfer_biomass","move0",input),input);
        long arrival=service.save().pending().get(0).arrive();
        service.advance(arrival);
        var state=service.save();
        assert state.pending().isEmpty() && state.recent().size()==16;
        assert !service.replay(f.context("transfer_biomass","move0",input),input);
        assert service.replay(f.context("transfer_biomass","move999",input),input);
        service.advance(arrival+1200);
        assert service.save().recent().isEmpty() && !service.replay(f.context("transfer_biomass","move999",input),input);
        System.out.println("PASS A06 1000 settled transfers, latest 16, expired payloads trimmed");
    }
    private static void lock() throws Exception {
        var f=network();
        var x=f.config.toJson();
        x.addProperty("transfer_abort_loss_ratio",0.25);
        f.config=GovernanceSnapshot.fromJson(x);
        var r=send(f,"honour","vault","m4",B);
        f.config=GovernanceSnapshot.defaults();
        f.minds.lost("m3");
        f.minds.tickStart(2);
        assert amount(last(f),"abort_loss_b")==27301 && amount(last(f),"refund_b")==81900;
        assert f.minds.transfers().save().pending().isEmpty();
        assert !f.call("transfer_biomass","reserve",args("m1","m2",4*S+1)).accepted();
        assert !f.call("transfer_biomass","self",args("m2","m2",1)).accepted();
        assert !f.call("transfer_biomass","bad",args("vault","dead",1)).accepted();
        assert amount(r,"distance_loss_b")==10800;
    }
    public static void main(String[] args) throws Exception {
        replayRetention();
        principalCaps();
        intercepted("m4");
        intercepted("m2");
        unload();
        endpoints();
        limits();
        ambiguity();
        pipeline();
        lock();
        System.out.println("ShipmentTest PASS both intercepts, reserves, clipped and dead origins, CAS retry, offline/dormant, locked rates, inbound capacity and reign");
    }
}
