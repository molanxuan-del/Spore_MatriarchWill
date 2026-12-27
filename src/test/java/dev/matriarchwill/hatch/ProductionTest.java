package dev.matriarchwill.hatch;

import dev.matriarchwill.api.WorldBridgePort.BlockPos;
import dev.matriarchwill.core.*;
import dev.matriarchwill.core.Envelope.ToolOutcome;
import dev.matriarchwill.economy.Fixture;
import dev.matriarchwill.registry.*;
import java.util.*;
import static dev.matriarchwill.core.Protocol.*;

public final class ProductionTest implements DeploymentQuoter.Catalog, ProductionManager.Port {
    private static final long S=FIXED_SCALE;
    private final Fixture f;
    private final ProductionManager production;
    private int calls, binds, wombs=1;
    private boolean unknown;
    private DeploymentQuoter.Plan last;
    private ProductionTest() throws Exception {
        f=new Fixture();
        production=new ProductionManager(f.registry,()->f.config,f.ledger,new DeploymentQuoter(f.minds,this),
                ()->new DeploymentQuoter.Site("queen","overworld",new BlockPos(0,0,0)),this);
        production.handlers().forEach(f.registry::register);
        f.minds.support(production);
    }
    public UnitTier tier(String species) {
        return switch(species) {
            case "spore:knight" -> UnitTier.EVOLVED;
            case "spore:inf_human" -> UnitTier.NORMAL;
            default -> UnitTier.UNKNOWN;
        };
    }
    public Optional<String> randomContent(String pool, String request) {
        return pool.equals("spore:random") ? Optional.of("spore:inf_human") : Optional.empty();
    }
    public boolean finalized(String s,String id,int ver) { return id.equals("t") && ver==1; }
    private final Set<String> facilities=new HashSet<>();
    public boolean discardOrgan(String ref) { return facilities.remove(ref); }
    public boolean bind(String ref,String id,int ver) { binds++; return true; }
    private float posted;
    public boolean heatFits(float delta) { return Float.isFinite(delta) && delta >= 0 && posted + delta < 100; }
    public boolean heat(float delta) { if (!heatFits(delta)) return false; posted += delta; return true; }
    public SpawnReceipt spawn(DeploymentQuoter.Plan p, SpawnParams params) {
        calls++;
        last=p;
        if(unknown) return new SpawnReceipt(params.orderId(),params.line(),1,null,null,false,List.of(),PublicError.PENDING_REVIEW);
        if (!p.shell() && !p.carrier()) facilities.add("e"+calls);
        return new SpawnReceipt(params.orderId(),params.line(),1,true,"e"+calls,p.shell(),
                p.shell() ? List.of("w1","w2").subList(0,wombs) : List.of(),null);
    }
    private ToolOutcome submit(String id,String action,String args) {
        return f.call("deploy_and_produce",id,"{'action':'"+action+"','placement':{'mode':'program'}"+args+"}");
    }
    private void shells() {
        assert !submit("bad","build_shell",",'kind':'spore:verva'").accepted();
        assert !submit("missing","deploy_organ",",'kind':'spore:verva'").accepted();
        assert calls==0;
        var shell=submit("shell","build_shell",",'count':5");
        assert last.count()==1 && last.kind()==OrganKind.RECONSTRUCTOR;
        assert shell.accepted() && shell.chargedB()==100*S && shell.chargedE()==10*S;
        assert f.ledger.biomass()==20*S && f.ledger.energy()==8*S;
        assert !submit("broke","build_shell","").accepted() && calls==1;
        assert !HatchOrders.wombReady(50,100,true) && HatchOrders.wombReady(51,100,true);
        assert HatchOrders.wombReady(100,100,false);
        assert !HatchOrders.cradleReady(20,20) && HatchOrders.cradleReady(21,20);
        production.recordProduct("w1","first","spore:sieger",2);
        production.recordProduct("w1","second","spore:sieger",3);
        assert production.deliveries().delivery("w1").orElseThrow().product().equals("first");
        assert f.ledger.biomass()==20*S && f.ledger.energy()==8*S;
    }
    private void partial() {
        assert f.ledger.transferIn(200*S);
        var shell=submit("shell","build_shell",",'count':3");
        assert last.count()==3 && shell.privateResult().get("built_wombs").getAsInt()==1;
        assert shell.chargedB()==100*S && f.ledger.availableB()==220*S && f.ledger.availableE()==8*S;
    }
    private void deployment() {
        String far="{'action':'quote','kind':'spore:usurper','placement':{'mode':'exact','pos':{'x':-1.2,'y':65,'z':0}}}";
        var q=f.call("deploy_and_produce","quote",far);
        var details=q.privateResult().getAsJsonObject("quote");
        assert amount(details,"total_b")==78*S && amount(details,"total_e")==11*S;
        assert q.chargedB()==0 && q.chargedE()==0 && calls==0;
        assert !f.call("deploy_and_produce","blocked",far.replace("quote","deploy_organ")).accepted();
        var blind=f.call("deploy_and_produce","blind",far.replace("'action':'quote'","'action':'deploy_organ','allow_out_of_range':true"));
        assert blind.accepted() && last.pos().equals(new BlockPos(-2,65,0));
        f.node("n1",50,0,false);
        String request="{'ability':'deploy_organ','node_ref':'n1','params':{'kind':'spore:vigil'}}";
        try {
            f.call("support_mind","underfunded",request);
            throw new AssertionError("remote support must include the 16% surcharge");
        } catch (ProtocolException expected) { assert expected.error()==PublicError.BUDGET_LIMIT; }
        assert f.ledger.biomass()==42*S && f.ledger.transferIn(10*S);
        var support=f.call("support_mind","support",request);
        assert support.accepted() && support.chargedB()==40*S+40*S*16/100 && last.pos().x()==600;
        assert string(object(support.privateResult(),"quote"),"zone_tier").equals("mind_zone");
        assert f.ledger.upkeep().used()==0;
        assert !f.call("support_mind","pulse","{'ability':'observe_pulse','node_ref':'n1','params':{}}").accepted();
        for(var kind:OrganKind.values()) {
            if (kind==OrganKind.RECONSTRUCTOR || kind==OrganKind.VERVA) continue;
            assert submit("q"+kind.name(),"quote",",'kind':'"+kind.id()+"'").accepted();
        }
        assert calls==2;
    }
    private void singleSlot() {
        var json=f.config.toJson();
        json.addProperty("hatch_max_concurrent_slots",1);
        f.config=dev.matriarchwill.config.GovernanceSnapshot.fromJson(json);
    }
    private void carriers() {
        singleSlot();
        String args=",'species':'spore:knight','template_id':'t','template_ver':1";
        var queued=submit("batch","produce",args+",'count':2");
        assert queued.accepted() && queued.applied()==null && queued.chargedB()==0;
        assert f.ledger.availableB()==64*S && f.ledger.availableE()==6*S;
        assert submit("other","deploy_organ",",'kind':'spore:verva','species':'spore:random','variant':'random'").accepted();
        assert submit("reorder","queue_reorder",",'queue_id':'other','new_priority':0").accepted();
        for(int i=0;i<5;i++) production.cradle("cradle"+i,true);
        production.tickStart(1);
        var rows=submit("list","queue_list","").privateResult().getAsJsonArray("queue");
        assert rows.size()==3 && rows.get(0).getAsJsonObject().get("queue_id").getAsString().equals("other");
        assert rows.get(0).getAsJsonObject().get("locked").getAsBoolean();
        assert !rows.get(1).getAsJsonObject().get("locked").getAsBoolean();
        assert !submit("locked","queue_reorder",",'queue_id':'other','new_priority':10").accepted();
        assert submit("cancel","queue_cancel",",'queue_id':'batch'").accepted();
        assert f.ledger.availableB()==118*S && f.ledger.availableE()==18*S;
        for(int i=2;i<=199;i++) production.tickStart(i);
        assert calls==0;
        production.tickStart(200); production.tickStart(200);
        assert last.species().equals("spore:inf_human");
        assert calls==1 && f.ledger.biomass()==118*S && production.queueLength()==0;
        var leave = submit("leave","queue_cancel",",'queue_id':'other'");
        assert leave.accepted() && integer(leave.privateResult(),"native_carriers_kept")==1;
        production.recordProduct("e1","p1","spore:inf_human",201);
        assert f.ledger.biomass()==118*S;
        assert submit("wrong","produce",args).accepted();
        for(int i=201;i<=600;i++) production.tickStart(i);
        assert f.ledger.biomass()==110*S && f.ledger.availableB()==90*S;
        production.recordProduct("e2","p2","spore:griefer",601);
        production.recordProduct("e2","p3","spore:knight",602);
        assert binds==0 && f.ledger.availableB()==110*S && f.ledger.availableE()==18*S;
        assert submit("right","produce",args).accepted();
        for(int i=601;i<=1000;i++) production.tickStart(i);
        production.recordProduct("e3","p4","spore:knight",1001);
        production.recordProduct("e3","p5","spore:knight",1002);
        assert binds==1 && f.ledger.availableB()==82*S && f.ledger.availableE()==12*S;
        assert f.ledger.recycle("p4",false)==576000;
        unknown=true;
        var uncertain=submit("pending","deploy_organ",",'kind':'spore:mound'");
        assert uncertain.error()==PublicError.PENDING_REVIEW && production.needsReview("pending");
        assert f.ledger.availableB()==f.ledger.biomass()-30*S;
    }
    private void perLineReservations() {
        var json=f.config.toJson();
        json.addProperty("hatch_max_concurrent_slots",2);
        f.config=dev.matriarchwill.config.GovernanceSnapshot.fromJson(json);
        var batch=submit("held","produce",",'species':'spore:knight','template_id':'t','template_ver':1,'count':3");
        assert batch.accepted() && f.ledger.availableB()==36*S && f.ledger.availableE()==0;
        production.tickStart(1);
        var cancelled=submit("trim","queue_cancel",",'queue_id':'held'").privateResult();
        assert integer(cancelled,"cancelled_lines")==1 && flag(cancelled,"running_locked");
        assert f.ledger.availableB()==64*S && f.ledger.availableE()==6*S;
        for(int i=2;i<=399;i++) production.tickStart(i);
        assert calls==0;
        production.tickStart(400);
        assert calls==2 && f.ledger.biomass()==104*S && f.ledger.availableB()==64*S;
        assert f.ledger.energy()==18*S && f.ledger.availableE()==6*S;
        production.recordProduct("e1","p1","spore:knight",401);
        assert f.ledger.energy()==12*S && f.ledger.availableE()==6*S;
        production.recordProduct("e2","p2","spore:griefer",402);
        assert f.ledger.biomass()==84*S && f.ledger.availableB()==84*S;
        assert f.ledger.energy()==12*S && f.ledger.availableE()==12*S;
        assert binds==1 && posted==3;
    }
    private void cancelFar() {
        singleSlot();
        var far=f.call("deploy_and_produce","far","{'action':'produce','species':'spore:knight','count':4,"
                +"'allow_out_of_range':true,'placement':{'mode':'exact','pos':{'x':257,'y':0,'z':0}}}");
        assert far.accepted() && f.ledger.availableB()==62*S;
        production.tickStart(1);
        assert submit("cancelFar","queue_cancel",",'queue_id':'far'").accepted();
        assert f.ledger.availableB()==94*S && production.queueLength()==1;
        for(int i=2;i<=400;i++) production.tickStart(i);
        assert calls==1 && f.ledger.biomass()==94*S && f.ledger.energy()==7*S;
    }
    private void reload() {
        assert submit("persist","produce",",'species':'spore:knight'").accepted();
        for (int i=1;i<400;i++) production.tickStart(i);
        var wallet = new dev.matriarchwill.economy.QueenLedger(f.registry,()->f.config,f.ledger.save());
        var copy = new ProductionManager(f.registry,()->f.config,wallet,new DeploymentQuoter(f.minds,this),
                ()->null,this);
        copy.restore(production.save());
        assert calls==0 && wallet.availableB()==112*S;
        copy.tickStart(400);
        assert calls==1 && wallet.biomass()==112*S;
        copy.recordProduct("e1","p1","spore:knight",401);
        assert wallet.biomass()==112*S && wallet.availableB()==112*S;
    }
    public static void main(String[] args) throws Exception {
        new ProductionTest().perLineReservations();
        new ProductionTest().cancelFar();
        new ProductionTest().reload();
        var many = new ProductionTest();
        var organs = many.submit("many","deploy_organ",",'kind':'spore:mound','count':3");
        assert organs.chargedB()==90*S && many.calls==3 && organs.privateResult().getAsJsonArray("entity_refs").size()==3;
        new ProductionTest().shells();
        new ProductionTest().partial();
        new ProductionTest().deployment();
        new ProductionTest().carriers();
        System.out.println("ProductionTest passed");
    }
}
