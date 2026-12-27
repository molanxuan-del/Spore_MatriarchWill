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
    private int directed;
    public SpawnReceipt spawnDirectedWomb(DeploymentQuoter.Plan p, SpawnParams params) {
        assert p.directedWomb() && p.kind()==OrganKind.RECONSTRUCTOR && params.species().equals("spore:sieger");
        directed++;
        return new SpawnReceipt(params.orderId(),params.line(),1,true,"d"+directed,true,List.of("d"+directed),null);
    }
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
            case "spore:sieger" -> UnitTier.CALAMITY;
            case "spore:knight" -> UnitTier.EVOLVED;
            case "spore:inf_human" -> UnitTier.NORMAL;
            default -> UnitTier.UNKNOWN;
        };
    }
    private BlockPos moved;
    private boolean supported=true,protectedArea,safeImpact=true;
    public ProductionManager.Landing resolveLanding(DeploymentQuoter.Plan p,int line) {
        return new ProductionManager.Landing(moved==null?p.center():moved,supported,protectedArea,safeImpact);
    }
    public List<String> nativeCandidates(String pool) {
        return "spore:random".equals(pool)?List.of("spore:bad","spore:inf_human"):List.of();
    }
    public Optional<String> randomContent(String pool, String request) {
        return pool.equals("spore:random") ? Optional.of("spore:inf_human") : Optional.empty();
    }
    public boolean finalized(String s,String id,int ver) { return id.equals("t") && ver==1; }
    private final Set<String> facilities=new HashSet<>();
    public boolean discardOrgan(String ref) { return facilities.remove(ref); }
    private final Map<String,Integer> locked=new HashMap<>();
    public boolean lockTemplate(String order,String id,int ver,int count) {
        return finalized("spore:knight",id,ver) && locked.putIfAbsent(order,count)==null;
    }
    public boolean templateLocked(String order,String species,String id,int version) {
        return locked.getOrDefault(order,0)>0 && finalized(species,id,version);
    }
    public void releaseTemplate(String order,int count) {
        assert locked.get(order)>=count;
        locked.merge(order,-count,Integer::sum);
    }
    public boolean bind(String order,String ref,String species) {
        assert "spore:knight".equals(species);
        releaseTemplate(order,1);
        binds++;
        return true;
    }
    public String displayedSpecies(String species) { return species; }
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
    private void variantsAndSites() {
        for (String variant:List.of("unknown","-1","2147483648","1.2","+1")) {
            String content=",'species':'spore:knight','variant':'"+variant+"'";
            for (String action:List.of("quote","produce"))
                assert submit("invalid",action,content).error()==PublicError.INVALID_REQUEST;
        }
        assert production.queueLength()==0 && f.ledger.availableB()==120*S;
        assert submit("valid","quote",",'species':'spore:knight','variant':'0'").accepted();
        assert !submit("badpool","quote",",'species':'spore:knight','variant':'random'").accepted();
        String random=",'species':'spore:random','variant':'random'";
        var a=submit("pool","quote",random);
        var b=submit("pool","quote",random);
        assert a.privateResult().equals(b.privateResult());
        assert string(object(a.privateResult(),"quote"),"species").equals("spore:inf_human");
        String area="{'action':'deploy_organ','kind':'sinker','placement':{'mode':'area','radius':8,'pos':{'x':254,'y':0,'z':0}}}";
        moved=new BlockPos(265,0,0);
        assert !f.call("deploy_and_produce","outside",area).accepted();
        moved=new BlockPos(257,0,0);
        assert !f.call("deploy_and_produce","tier",area).accepted() && calls==0;
        moved=new BlockPos(256,0,0);
        var placed=f.call("deploy_and_produce","edge",area);
        assert placed.accepted() && last.radius()==8 && last.center().x()==254 && last.pos().x()==256;
        assert placed.chargedB()==29*S && placed.chargedE()==4*S;
        var recycled=submit("scrap","recycle_organ",",'unit_ref':'e1'");
        assert recycled.accepted() && f.ledger.biomass()==106*S;
        assert !submit("twice","recycle_organ",",'unit_ref':'e1'").accepted();
        var tree=f.config.toJson();
        tree.addProperty("structure_grief_mode","safe_base");
        f.config=dev.matriarchwill.config.GovernanceSnapshot.fromJson(tree);
        safeImpact=false;
        assert !submit("bed","deploy_organ",",'kind':'spore:sinker'").accepted();
        safeImpact=true;
        protectedArea=true;
        assert !submit("container","deploy_organ",",'kind':'spore:sinker'").accepted();
        protectedArea=false;
        supported=false;
        String exact=area.replace("'area','radius':8","'exact'");
        moved=null;
        assert !f.call("deploy_and_produce","air",exact).accepted();
        supported=true;
        moved=new BlockPos(253,0,0);
        assert !f.call("deploy_and_produce","movedExact",exact).accepted();
        moved=new BlockPos(257,0,0);
        assert !submit("tax","deploy_organ",",'kind':'sinker','count':2").accepted();
        f.minds.sample(new dev.matriarchwill.mind.MindNetworkManager.Sample("m","r","overworld",
                new BlockPos(512,0,0),true,false,S,0,1));
        moved=new BlockPos(513,0,0);
        assert !f.call("support_mind","tax2","{'ability':'deploy_organ','node_ref':'m','params':{'kind':'sinker'}}").accepted();
        assert calls==1;
    }
    private void calamity() {
        assert f.ledger.transferIn(200*S);
        var result=submit("cal","produce",",'species':'spore:sieger','count':2");
        var q=object(result.privateResult(),"quote");
        assert flag(q,"requires_shell") && flag(q,"native_maturation") && integer(q,"hatch_ticks")==2400;
        assert amount(q,"total_b")==200*S && f.ledger.availableB()==120*S;
        for (int i=1;i<2400;i++) production.tickStart(i);
        assert calls==0 && directed==0;
        production.tickStart(2400);
        assert calls==0 && directed==2 && f.ledger.biomass()==120*S;
        assert production.deliveries().deliveredCount()==0 && production.deliveries().pendingCount()==2;
        production.recordCarrierLost("d1",true);
        production.recordProduct("d1","dead","spore:sieger",2401);
        production.recordProduct("d2","child","spore:sieger",2700);
        production.recordProduct("d2","second","spore:sieger",2701);
        assert production.deliveries().deliveredCount()==1 && production.deliveries().failedCount()==1;
        assert f.ledger.biomass()==120*S && f.ledger.availableB()==120*S;
    }
    private void terminal() {
        String arg=",'species':'spore:knight','template_id':'t','template_ver':1";
        assert submit("grown","produce",arg+",'count':2").accepted();
        assert submit("plain","produce",",'species':'spore:knight'").accepted();
        for(int tick=1;tick<=400;tick++) production.tickStart(tick);
        assert f.ledger.biomass()==96*S && f.ledger.availableB()==56*S;
        production.recordCarrierOffline("e1");
        production.recordCarrierLost("e1",false);
        assert f.ledger.availableB()==56*S && production.deliveries().offlineCount()==1;
        production.recordCarrierReview("e1");
        assert production.deliveries().reviewCount()==1;
        production.recordCarrierFailed("e1","addition_cancelled");
        assert production.deliveries().reviewCount()==0;
        production.recordCarrierLost("e1",true);
        production.recordProduct("e3","z","spore:inf_human",401);
        assert f.ledger.availableB()==76*S && f.ledger.availableE()==12*S;
        assert production.deliveries().deliveredCount()==0 && production.deliveries().failedCount()==2;
        var gson=new com.google.gson.Gson();
        var wallet=new dev.matriarchwill.economy.QueenLedger(f.registry,()->f.config,f.ledger.save());
        var copy=new ProductionManager(f.registry,()->f.config,wallet,new DeploymentQuoter(f.minds,this),()->null,this);
        copy.restore(gson.fromJson(gson.toJson(production.save()),ProductionManager.State.class));
        copy.recordCarrierLost("e2",true);
        copy.recordProduct("e2","late","spore:knight",402);
        assert wallet.availableB()==96*S && wallet.availableE()==18*S && copy.save().orders().isEmpty();
        assert copy.deliveries().failedCount()==3 && copy.deliveries().delivery("e3").isEmpty();
        production.resetForNewReign(f.config);
        production.recordProduct("e2","late","spore:knight",403);
        assert binds==0 && f.ledger.availableB()==120*S && f.ledger.availableE()==18*S;
        assert f.ledger.save().archived().size()==1 && production.deliveries().pendingCount()==0;
    }
    private void nativeShellAndBlob() {
        var denied=new HatchOrders.ShellBatch(f.config);
        int[] writes={0};
        java.util.function.BooleanSupplier write=()->{ writes[0]++; return true; };
        assert denied.affordable(f.ledger,d->d==5) && !denied.affordable(f.ledger,d->d<5);
        assert !denied.place(1,()->false,List.of(write),()->true) && writes[0]==0;
        var zero=new HatchOrders.ShellBatch(f.config);
        assert !zero.place(1,()->true,List.of(write),()->false) && zero.receipt(1).chargedB()==0;
        var partial=new HatchOrders.ShellBatch(f.config);
        assert !partial.place(2,()->true,List.of(write,()->false),()->true);
        assert partial.receipt(2).written()==1 && partial.receipt(2).wombs()==0 && partial.receipt(2).chargedE()==0;
        var good=new HatchOrders.ShellBatch(f.config);
        assert good.place(1,()->true,List.of(write),()->true) && good.costB()==60*S;
        assert good.place(1,()->true,List.of(write),()->true) && good.receipt(1).chargedB()==160*S;
        assert good.receipt(1).chargedE()==14*S && good.receipt(1).written()==1;
        assert f.ledger.spend(30*S,0) && !new HatchOrders.ShellBatch(f.config).affordable(f.ledger,d->true);
        var children=production.deliveries();
        for (String id:List.of("a","b","c")) children.naturalBlob("cradle",id,true,1);
        children.naturalLost("a",false,2);
        assert children.natural("a").orElseThrow().status().equals("offline");
        children.naturalResult("a","worker","spore:worker",true,3);
        children.naturalLost("a",true,4);
        children.naturalResult("b",null,"spore:worker",false,3);
        children.naturalLost("c",true,4);
        assert children.natural("a").orElseThrow().status().equals("delivered");
        assert children.natural("b").orElseThrow().status().equals("cancelled");
        assert children.natural("c").orElseThrow().status().equals("killed");
        assert children.deliveredCount()==0 && children.failedCount()==0;
        children.shell(good.receipt(1));
        var restored=new HatchOrders();
        var gson=new com.google.gson.Gson();
        restored.restore(gson.fromJson(gson.toJson(children.save()),HatchOrders.State.class));
        assert restored.shellReceipts().size()==1 && restored.natural("a").orElseThrow().worker().equals("worker");
    }
    public static void main(String[] args) throws Exception {
        new ProductionTest().variantsAndSites();
        new ProductionTest().terminal();
        new ProductionTest().calamity();
        new ProductionTest().nativeShellAndBlob();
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
