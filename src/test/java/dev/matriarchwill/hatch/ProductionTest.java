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
            case "spore:knight","spore:griefer" -> UnitTier.EVOLVED;
            case "spore:inf_human" -> UnitTier.NORMAL;
            default -> UnitTier.UNKNOWN;
        };
    }
    private BlockPos moved;
    private boolean supported=true,protectedArea,safeImpact=true;
    public ProductionManager.Landing resolveLanding(DeploymentQuoter.Plan p,int line) {
        return new ProductionManager.Landing(moved==null?p.center():moved,supported,protectedArea,safeImpact);
    }
    private List<String> pool=List.of("spore:bad","spore:inf_human");
    private boolean blind,throwAfterBind,refuseBind;
    private final Set<String> applied=new HashSet<>();
    public boolean discovered(String species) { return !blind; }
    public List<String> nativeCandidates(String name) { return "spore:random".equals(name)?pool:List.of(); }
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
        if (refuseBind) return false;
        releaseTemplate(order,1);
        binds++;
        applied.add(order+"/"+ref);
        if (throwAfterBind) throw new IllegalStateException("lost receipt");
        return true;
    }
    public Boolean bindingApplied(String order,String product,String template,int version) {
        return applied.contains(order+"/"+product);
    }
    public String displayedSpecies(String species) { return blind?"unknown":species; }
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
        assert rows.size()==3 && id(rows.get(2).getAsJsonObject(),"queue_id").equals("other");
        assert flag(rows.get(2).getAsJsonObject(),"locked") && integer(rows.get(2).getAsJsonObject(),"priority")==0;
        for (int i=0;i<2;i++) assert !flag(rows.get(i).getAsJsonObject(),"locked")
                && id(rows.get(i).getAsJsonObject(),"queue_id").equals("batch");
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
    private ProductionManager restore(com.google.gson.JsonObject data,dev.matriarchwill.economy.QueenLedger wallet) {
        var copy=new ProductionManager(f.registry,()->f.config,wallet,new DeploymentQuoter(f.minds,this),
                ()->new DeploymentQuoter.Site("queen","overworld",new BlockPos(0,0,0)),this);
        copy.restore(new com.google.gson.Gson().fromJson(data,ProductionManager.State.class));
        return copy;
    }
    private void legacy(int keys,boolean area,boolean custom) {
        var config=f.config.toJson();
        config.keySet().removeAll(Set.of("blind_species_discovery","cost_organ_sinker","cost_organ_sinker_e"));
        if (keys<=119) config.keySet().removeIf(k->k.startsWith("supply_") || k.startsWith("relay_") || k.startsWith("transfer_"));
        if (keys<=112) {
            config.keySet().removeIf(k->k.startsWith("hatch_") || k.startsWith("cradle_") || k.equals("cost_organ_cradle_e"));
            for (String k:List.of("cradle_tribute_b_per_min","hatch_base_rate","hatch_per_cradle","hatch_max_cradles",
                    "hatch_normal","hatch_evolved","hatch_hyper","hatch_calamity")) config.addProperty(k,1);
        }
        if (keys==109) config.keySet().removeAll(Set.of("mind_cooling_per_sec","chest_open_bonus_cooling_per_sec","chest_close_delay_ticks"));
        assert config.size()==keys;
        f.config=dev.matriarchwill.config.GovernanceSnapshot.fromJson(config);
        String placement=area?"{'mode':'area','radius':8,'pos':{'x':10,'y':0,'z':0}}":"{'mode':'program'}";
        assert f.call("deploy_and_produce","old","{'action':'produce','species':'spore:knight','placement':"+placement
                +(custom?",'template_id':'t','template_ver':1":"")+"}").accepted();
        for(int i=1;i<400;i++) production.tickStart(i);
        var gson=new com.google.gson.Gson();
        var data=gson.toJsonTree(production.save()).getAsJsonObject();
        var plan=object(object(object(data,"orders"),"old"),"plan");
        var d=object(object(plan,"price"),"details");
        plan.keySet().removeAll(Set.of("radius","center","local"));
        if (keys<129) d.keySet().removeAll(Set.of("zone_tier","route_mode","distance_blocks","relay_hops",
                "distance_surcharge_b","loss_ratio","in_coverage"));
        if (area) d.remove("radius");
        if (custom) locked.clear();
        var wallet=new dev.matriarchwill.economy.QueenLedger(f.registry,()->f.config,f.ledger.save());
        var copy=restore(data,wallet);
        copy.tickStart(400);
        if (area || custom) {
            assert calls==0 && copy.needsReview("old") && copy.queueLength()==1 && copy.deliveries().failedCount()==0;
            assert wallet.availableB()==f.ledger.availableB() && wallet.biomass()==120*S;
            var again=restore(gson.toJsonTree(copy.save()).getAsJsonObject(),wallet);
            again.tickStart(401);
            assert calls==0 && again.needsReview("old");
            var cancel=parse("{'action':'queue_cancel','queue_id':'old'}".replace((char)39,(char)34));
            var context=f.context("deploy_and_produce","cancel",cancel);
            assert again.submit(context,cancel,new dev.matriarchwill.core.Envelope.BudgetReservation("cancel","cancel",0,0,2000),null).accepted();
            assert wallet.availableB()==120*S && wallet.availableE()==18*S && again.save().orders().isEmpty();
            return;
        }
        assert calls==1 && wallet.biomass()==112*S && !copy.needsReview("old");
        assert string(last.price().details(),"zone_tier").equals("queen_core");
        copy.recordProduct("e1","product","spore:knight",401);
        var again=restore(gson.toJsonTree(copy.save()).getAsJsonObject(),wallet);
        again.recordProduct("e1","duplicate","spore:knight",402);
        assert again.deliveries().deliveredCount()==1 && again.save().orders().isEmpty() && wallet.availableB()==112*S;
    }
    private void mixedLegacy(boolean custom,boolean killed,boolean cancelFirst) {
        singleSlot();
        var config=f.config.toJson();
        config.keySet().removeAll(Set.of("blind_species_discovery","cost_organ_sinker","cost_organ_sinker_e"));
        assert config.size()==129;
        f.config=dev.matriarchwill.config.GovernanceSnapshot.fromJson(config);
        String area="{'action':'produce','count':2,'species':'spore:knight','placement':"
                +"{'mode':'area','radius':8,'pos':{'x':10,'y':0,'z':0}}";
        assert f.call("deploy_and_produce","mixed",area+(custom?",'template_id':'t','template_ver':1":"")+"}").accepted();
        for(int i=1;i<=400;i++) production.tickStart(i);
        assert calls==1 && production.queueLength()==1;
        var gson=new com.google.gson.Gson();
        var data=gson.toJsonTree(production.save()).getAsJsonObject();
        var plan=object(object(object(data,"orders"),"mixed"),"plan");
        plan.keySet().removeAll(Set.of("radius","center","local"));
        object(object(plan,"price"),"details").remove("radius");
        var wallet=new dev.matriarchwill.economy.QueenLedger(f.registry,()->f.config,f.ledger.save());
        var copy=restore(data,wallet);
        for(int i=401;i<=810;i++) copy.tickStart(i);
        assert calls==1 && copy.needsReview("mixed") && copy.beforeProduct("e1","spore:knight",custom);
        for (int step=0;step<2;step++) {
            if (cancelFirst==(step==0)) {
                var cancel=parse("{'action':'queue_cancel','queue_id':'mixed'}".replace((char)39,(char)34));
                var result=copy.submit(f.context("deploy_and_produce","cancel",cancel),cancel,
                        new dev.matriarchwill.core.Envelope.BudgetReservation("cancel","cancel",0,0,2000),null);
                assert result.accepted() && integer(result.privateResult(),"cancelled_lines")==1;
                assert integer(result.privateResult(),"native_carriers_kept")==(cancelFirst?1:0);
                assert copy.queueLength()==0 && !copy.needsReview("mixed");
                assert wallet.biomass()-wallet.availableB()==(custom&&cancelFirst?20*S:0);
                assert wallet.energy()-wallet.availableE()==(custom&&cancelFirst?6*S:0);
            } else {
                if (killed) copy.recordCarrierLost("e1",true);
                else copy.recordProduct("e1","child","spore:knight",811);
                assert copy.deliveries().deliveredCount()==(killed?0:1) && copy.deliveries().failedCount()==(killed?1:0);
            }
            wallet=new dev.matriarchwill.economy.QueenLedger(f.registry,()->f.config,wallet.save());
            copy=restore(gson.toJsonTree(copy.save()).getAsJsonObject(),wallet);
        }
        copy.recordCarrierLost("e1",true);
        copy.recordProduct("e1","duplicate","spore:knight",812);
        assert calls==1 && copy.save().orders().isEmpty() && wallet.save().holds().isEmpty();
        assert wallet.biomass()==(custom&&!killed?88:108)*S && wallet.energy()==(custom&&!killed?10:16)*S;
        assert binds==(custom&&!killed?1:0) && locked.getOrDefault("mixed",0)==0;
    }
    private void paused() {
        assert submit("running","produce",",'species':'spore:inf_human'").accepted();
        production.tickStart(1);
        var children=production.deliveries();
        for (String id:List.of("blob","cancel","offline")) children.naturalBlob("cradle",id,true,0);
        children.register("native","verwa");
        children.register("native","womb");
        production.pause();
        assert !submit("blocked","produce",",'species':'spore:inf_human'").accepted();
        for(int i=2;i<=2400;i++) production.tickStart(i);
        assert production.queueLength()==1 && calls==0;
        children.naturalResult("blob","worker","spore:worker",true,2400);
        children.naturalResult("blob",null,null,false,2400);
        children.naturalResult("cancel",null,"spore:worker",false,2400);
        children.naturalLost("offline",false,2400);
        for (String id:List.of("verwa","womb")) {
            production.recordProduct(id,"uuid"+id,"child"+id,"spore:knight",2400);
            production.recordCarrierFailed(id,"discarded");
        }
        production.resume();
        var copy=restore(new com.google.gson.Gson().toJsonTree(production.save()).getAsJsonObject(),f.ledger);
        var orders=copy.deliveries();
        orders.naturalResult("blob","again","spore:worker",true,2401);
        assert orders.natural("blob").orElseThrow().worker().equals("worker");
        assert orders.save().natural().values().stream().filter(v->v.status().equals("delivered")).count()==1;
        assert orders.natural("cancel").orElseThrow().status().equals("cancelled");
        assert orders.natural("offline").orElseThrow().status().equals("offline");
        assert orders.deliveredCount()==2 && orders.failedCount()==0;
        for(int i=2401;i<2599;i++) copy.tickStart(i);
        assert calls==0;
        copy.tickStart(2599);
        assert calls==1;
    }
    private void lostBinding() {
        assert submit("paid","produce",",'species':'spore:knight','template_id':'t','template_ver':1").accepted();
        for(int i=1;i<=400;i++) production.tickStart(i);
        throwAfterBind=true;
        production.recordProduct("e1","uuid","child","spore:knight",401);
        production.recordCarrierFailed("e1","discarded");
        production.recordCarrierOffline("e1");
        assert binds==1 && production.deliveries().reviewCount()==1 && production.deliveries().offlineCount()==0;
        assert f.ledger.biomass()==112*S && f.ledger.availableB()==92*S && f.ledger.availableE()==12*S;
        var wallet=new dev.matriarchwill.economy.QueenLedger(f.registry,()->f.config,f.ledger.save());
        var copy=restore(new com.google.gson.Gson().toJsonTree(production.save()).getAsJsonObject(),wallet);
        assert !copy.reconcileProduct("paid","e1","uuid","other","spore:knight");
        assert copy.reconcileProduct("paid","e1","uuid","child","spore:knight");
        assert !copy.reconcileProduct("paid","e1","uuid","child","spore:knight");
        assert binds==1 && wallet.biomass()==92*S && wallet.energy()==12*S;
        assert copy.deliveries().templates().size()==1 && copy.deliveries().reviewCount()==0;
        assert copy.deliveries().deliveredCount()==1 && copy.deliveries().failedCount()==0;
    }
    private void organRefund(String kind,int base,int tenths) {
        var conf=f.config.toJson();
        conf.addProperty("recycle_refund_cap",tenths/10.0);
        f.config=dev.matriarchwill.config.GovernanceSnapshot.fromJson(conf);
        assert f.ledger.transferIn(300*S);
        String content=",'kind':'spore:"+kind+"'";
        assert submit("build","deploy_organ",content).chargedB()==base*S;
        var recycle=submit("recycle","recycle_organ",",'unit_ref':'e1'");
        assert recycle.accepted() && amount(recycle.privateResult(),"refunded_b")==base*S*tenths/10;
        long after=f.ledger.biomass();
        assert !submit("recycle","recycle_organ",",'unit_ref':'e1'").accepted() && f.ledger.biomass()==after;
        if ("cradle".equals(kind)) for (int tick=1;tick<=200;tick++) f.ledger.advance(tick,0,0);
        assert submit("dead","deploy_organ",content).accepted();
        facilities.remove("e2");
        f.ledger.recycle("e2",true);
        assert !submit("lost","recycle_organ",",'unit_ref':'e2'").accepted();
    }
    private void quotedDraw() {
        pool=List.of("spore:inf_human","spore:knight","spore:knight");
        assert new DeploymentQuoter(f.minds,this).candidates("spore:random").equals(pool);
        String random=",'species':'spore:random','variant':'random'";
        var q=object(submit("first","quote",random).privateResult(),"quote");
        String token=string(q,"quote_token");
        var offer=random.replace("'random'","'"+token+"'");
        assert !submit("tamper","produce",offer+",'count':2").accepted();
        assert !submit("forged","produce",random.replace("'random'","'random:bad'")).accepted();
        var conf=f.config.toJson();
        conf.addProperty("cost_unit_normal",3);
        conf.addProperty("cost_unit_evolved",9);
        f.config=dev.matriarchwill.config.GovernanceSnapshot.fromJson(conf);
        assert submit("changed","produce",offer).error()==PublicError.STALE_ORDER;
        f.config=dev.matriarchwill.config.GovernanceSnapshot.defaults();
        var out=submit("second","produce",offer);
        assert out.accepted() && object(out.privateResult(),"quote").equals(q);
        assert !submit("reused","produce",offer).accepted();
        assert production.save().orders().get("second").plan().species().equals(string(q,"species"));
        assert f.ledger.availableB()==120*S-amount(q,"total_b");
        var implicit=object(submit("third","quote",random).privateResult(),"quote");
        assert object(submit("fourth","produce",random).privateResult(),"quote").equals(implicit);
        blind=true;
        conf=f.config.toJson();
        conf.addProperty("blind_species_discovery",true);
        f.config=dev.matriarchwill.config.GovernanceSnapshot.fromJson(conf);
        pool=List.of("spore:knight");
        var hidden=object(submit("hidden","quote",random).privateResult(),"quote");
        assert !hidden.toString().contains("knight");
        assert !submit("secret","produce",",'species':'spore:knight'").accepted();
        f.now=100000;
        assert submit("expired","produce",random.replace("'random'","'"+string(hidden,"quote_token")+"'")).error()==PublicError.STALE_ORDER;
    }
    private void variantsAndSites() {
        for (String variant:List.of("unknown","-1","2147483648","1.2","+1")) {
            String content=",'species':'spore:knight','variant':'"+variant+"'";
            for (String action:List.of("quote","produce"))
                assert submit("invalid",action,content).error()==PublicError.INVALID_REQUEST;
        }
        assert production.queueLength()==0 && f.ledger.availableB()==120*S;
        assert submit("valid","quote",",'species':'spore:griefer','variant':'4'").accepted();
        assert !submit("upper","quote",",'species':'spore:griefer','variant':'5'").accepted();
        assert !submit("unsupported","quote",",'species':'spore:knight','variant':'0'").accepted();
        assert submit("organ","quote",",'kind':'spore:vigil','variant':'3'").accepted();
        assert !submit("over","quote",",'kind':'spore:vigil','variant':'4'").accepted();
        assert !submit("variant","quote",",'species':'spore:knight','variant':'1'").accepted();
        assert !submit("sinker","quote",",'kind':'sinker','variant':'1'").accepted();
        assert !submit("sinker","deploy_organ",",'kind':'sinker','variant':'0'").accepted();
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
        production.recordCarrierReview("e1","uuid1","spore:knight");
        assert production.deliveries().reviewCount()==1;
        production.recordCarrierFailed("e1","addition_cancelled");
        assert production.deliveries().reviewCount()==1;
        production.recordCarrierLost("e1",true);
        production.recordProduct("e3","z","spore:inf_human",401);
        assert f.ledger.availableB()==56*S && f.ledger.availableE()==6*S;
        assert production.deliveries().deliveredCount()==0 && production.deliveries().failedCount()==1;
        var gson=new com.google.gson.Gson();
        var wallet=new dev.matriarchwill.economy.QueenLedger(f.registry,()->f.config,f.ledger.save());
        var copy=new ProductionManager(f.registry,()->f.config,wallet,new DeploymentQuoter(f.minds,this),()->null,this);
        copy.restore(gson.fromJson(gson.toJson(production.save()),ProductionManager.State.class));
        copy.recordCarrierLost("e2",true);
        copy.recordProduct("e2","late","spore:knight",402);
        assert wallet.availableB()==76*S && wallet.availableE()==12*S && !copy.save().orders().isEmpty();
        copy.recordCarrierFailed("e1","discarded");
        assert copy.deliveries().failedCount()==2 && copy.deliveries().delivery("e3").isEmpty();
        assert !copy.reconcileProduct("other","e1","uuid1","late","spore:knight");
        assert !copy.reconcileProduct("grown","e1","wrong","late","spore:knight");
        assert copy.reconcileProduct("grown","e1","uuid1","late","spore:knight");
        assert !copy.reconcileProduct("grown","e1","uuid1","late","spore:knight");
        assert copy.deliveries().reviewCount()==0 && copy.deliveries().deliveredCount()==1 && binds==1;
        assert wallet.biomass()==76*S && wallet.energy()==12*S && copy.save().orders().isEmpty();
        production.resetForNewReign(f.config);
        production.recordProduct("e2","late","spore:knight",403);
        assert binds==1 && f.ledger.availableB()==120*S && f.ledger.availableE()==18*S;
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
    private void queuePages() {
        assert f.ledger.transferIn(500*S);
        for (String id : List.of("w","z","b","a"))
            assert submit(id,"produce",",'species':'spore:inf_human','count':32").accepted();
        var records=production.deliveries();
        for (int i=101;i>=1;i--) {
            assert records.register("order","c"+i);
            records.review("c"+i,"uuid"+i,"p"+i,"spore:knight","binding_pending");
        }
        Set<String> keys=new LinkedHashSet<>();
        int page=0;
        String after="";
        do {
            var data=submit("page"+(++page),"queue_list",after).privateResult();
            var waiting=data.getAsJsonArray("queue");
            var reviews=data.getAsJsonArray("product_reviews");
            assert waiting.size()+reviews.size()==(page<3?100:29);
            for (var item:waiting) {
                var row=item.getAsJsonObject();
                assert keys.add(id(row,"queue_id")+"/"+integer(row,"line"));
            }
            for (var item:reviews) assert keys.add(id(item.getAsJsonObject(),"carrier_ref"));
            assert integer(data,"remaining")==229-keys.size();
            if (page==1) {
                assert keys.iterator().next().equals("a/1");
                assert submit("offset","queue_list",",'cursor':'100','limit':1").privateResult()
                        .getAsJsonArray("queue").get(0).getAsJsonObject().get("line").getAsInt()==5;
                assert submit("priority","queue_reorder",",'queue_id':'z','new_priority':0").accepted();
            }
            after=data.has("next_cursor")?",'cursor':'"+string(data,"next_cursor")+"'":"";
        } while (!after.isEmpty());
        assert page==3 && keys.size()==229 && keys.contains("z/32") && keys.contains("c101");
        assert !submit("overflow","queue_list",",'limit':101").accepted();
        System.out.println("PASS A04 128 queue lines and 101 product reviews, stable 100/100/29 after reorder");
    }
    private void deferredBinding(boolean pause) {
        assert submit("held","produce",",'species':'spore:knight','template_id':'t','template_ver':1").accepted();
        for(int tick=1;tick<=400;tick++) production.tickStart(tick);
        if (pause) production.pause();
        else refuseBind=true;
        assert production.beforeProduct("e1","spore:knight",true);
        String uuid=UUID.randomUUID().toString();
        production.recordProduct("e1",uuid,"child","spore:knight",401);
        production.recordCarrierFailed("e1","discarded");
        assert production.needsReview("held") && locked.get("held")==1 && binds==0;
        assert f.ledger.biomass()==112*S && f.ledger.availableB()==92*S && f.ledger.availableE()==12*S;
        assert !production.beforeProduct("e1","spore:knight",true);
        if (pause) for (int tick=402;tick<1700;tick++) production.tickStart(tick);
        var restored=restore(new com.google.gson.Gson().toJsonTree(production.save()).getAsJsonObject(),f.ledger);
        assert restored.deliveries().reviewedIdentities().equals(Set.of(uuid,"child"));
        restored.resume();
        refuseBind=false;
        assert !restored.reconcileProduct("held","e1",uuid,"other","spore:knight");
        assert !restored.reconcileProduct("held","e1","other","child","spore:knight");
        assert restored.reconcileProduct("held","e1",uuid,"child","spore:knight");
        assert !restored.needsReview("held") && binds==1 && f.ledger.biomass()==92*S;
        assert !restored.beforeProduct("e1","spore:knight",true) && restored.deliveries().reviewedIdentities().isEmpty();
        if (pause) System.out.println("PASS E10 paused birth + 1298 ticks unloaded, UUID and alias roots, reload and one binding");
    }
    public static void main(String[] args) throws Exception {
        new ProductionTest().queuePages();
        for (boolean custom:List.of(true,false)) for (boolean killed:List.of(true,false))
            for (boolean first:List.of(true,false)) new ProductionTest().mixedLegacy(custom,killed,first);
        System.out.println("PASS E03 129-key mixed area, 8 combinations of cancel/birth/death/template and two reloads");
        new ProductionTest().deferredBinding(true);
        new ProductionTest().deferredBinding(false);
        for (int cap:new int[]{0,1,6}) {
            new ProductionTest().organRefund("sinker",25,cap);
            new ProductionTest().organRefund("cradle",80,cap);
            new ProductionTest().organRefund("vigil",40,cap);
        }
        for(int keys:new int[]{109,112,119}) new ProductionTest().legacy(keys,false,false);
        new ProductionTest().legacy(129,true,false);
        new ProductionTest().legacy(129,false,true);
        new ProductionTest().lostBinding();
        new ProductionTest().paused();
        new ProductionTest().quotedDraw();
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
