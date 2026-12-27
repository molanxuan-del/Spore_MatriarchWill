package dev.matriarchwill.economy;

import com.google.gson.JsonObject;
import dev.matriarchwill.api.EconomyService.IncomeSource;
import dev.matriarchwill.config.GovernanceSnapshot;
import dev.matriarchwill.core.Envelope.ToolQuote;
import static dev.matriarchwill.core.Protocol.*;

/** Real fixed-point ledger. Income is contingent on a witnessed, debitable native gain. */
public final class CradleEconomyTest {
    private static final long S=FIXED_SCALE;
    private CradleEconomyTest() {}
    private static void refundCaps() throws Exception {
        for (int base:new int[]{25,80,40}) for (int tenths:new int[]{0,1,6}) {
            var f=new Fixture();
            var tree=f.config.toJson();
            tree.addProperty("recycle_refund_cap",tenths/10.0);
            f.config=GovernanceSnapshot.fromJson(tree);
            var l=f.ledger;
            long before=l.biomass(), expected=base*S*tenths/10;
            l.recycling().produced("paid",base*S);
            l.recycledOrgan("paid",base==80);
            assert l.biomass()==before+expected && amount(l.productionTelemetry(),"refunded_b")==expected;
            l.recycling().produced("paid",base*S);
            l.recycledOrgan("paid",false);
            assert l.biomass()==before+expected;
            l.recycling().produced("lost",base*S);
            l.recycle("lost",true);
            l.recycledOrgan("lost",false);
            assert l.biomass()==before+expected;
            assert l.transferIn(l.space()-1);
            l.recycling().produced("full",base*S);
            l.recycledOrgan("full",false);
            assert amount(l.productionTelemetry(),"refunded_b")==Math.min(1,expected);
            if (l.space()>0) assert l.transferIn(l.space());
            l.recycling().produced("none",base*S);
            l.recycledOrgan("none",false);
            assert amount(l.productionTelemetry(),"refunded_b")==0 && !l.recycling().holds("none");
        }
    }
    private static void minute(int minds,int count,int net) throws Exception {
        var f=new Fixture();
        var l=f.ledger;
        for (int i=0;i<count;i++) l.cradle("c"+i,true);
        long initial=l.energy();
        for(int tick=1;tick<=1200;tick++) {
            l.advance(tick,minds,count);
            l.advance(tick,minds,count);
            assert l.energy()==initial+tick*(1200L+300L*minds-100L*count);
            assert l.sustainedCradles()==count;
        }
        assert l.energy()==initial+net*S;
        assert amount(l.productionTelemetry(),"cradle_energy_upkeep_per_min")==count*S;
        assert l.maxHatchSlots()==3+2*minds+count;
    }
    private static void shortage() throws Exception {
        var f=new Fixture();
        var l=f.ledger;
        for(int i=20;i>=1;i--) l.cradle("c"+(100+i),true);
        var ticket=l.reserve(f.context("balance","hold",new JsonObject()),new ToolQuote(0,l.energy(),0,400,null,new JsonObject()));
        l.advance(1,0,20);
        assert l.availableE()==0 && l.energy()==18*S && l.sustainedCradles()==12;
        assert integer(l.productionTelemetry(),"suspended_cradles")==8 && l.maxHatchSlots()==15;
        assert l.sustained("c101") && l.sustained("c112") && !l.sustained("c113");
        for (int i=1;i<=24;i++) {
            assert !l.tribute(IncomeSource.CRADLE,"c113",i,()->{throw new AssertionError("suspended debit");});
        }
        l.advance(2,2,20);
        assert l.availableE()==0 && l.sustainedCradles()==18 && l.sustained("c113");
        l.cradle("c101",false);
        assert l.sustainedCradles()==17 && !l.sustained("c101") && l.maxHatchSlots()==24;
        l.advance(3,2,19);
        assert l.sustainedCradles()==18 && l.sustained("c119");
        l.release(ticket);
        l.advance(4,2,19);
        assert l.sustainedCradles()==19 && l.availableE()==18*S-100;
        assert integer(l.productionTelemetry(),"suspended_cradles")==0;
        assert l.spend(0,l.energy());
        var json=f.config.toJson();
        json.addProperty("energy_base_regen_per_sec",0);
        f.config=GovernanceSnapshot.fromJson(json);
        l.advance(5,0,19);
        assert l.energy()==0 && l.sustainedCradles()==0 && l.maxHatchSlots()==3;
        json.addProperty("cradle_energy_upkeep_per_min",0);
        f.config=GovernanceSnapshot.fromJson(json);
        l.advance(6,0,19);
        assert l.sustainedCradles()==19 && l.energy()==0;
    }
    private static void tiers() throws Exception {
        var f=new Fixture();
        var l=f.ledger;
        int[] debit=new int[8];
        for (int i=7;i>=0;i--) l.cradle("c"+i,true);
        l.advance(1,0,8);
        long initial=l.biomass();
        for (int gain=1;gain<=24;gain++) {
            for (int i=0;i<8;i++) {
                int index=i;
                l.tribute(IncomeSource.CRADLE,"c"+i,gain*100,()->{debit[index]++;return true;});
                assert !l.tribute(IncomeSource.CRADLE,"c"+i,gain*100,()->{throw new AssertionError("duplicate credit");});
            }
            if (gain==11) {
                l=new QueenLedger(f.registry,()->f.config,l.save());
                l.incomeRoute((ref,g) -> f.minds.toVault(new dev.matriarchwill.api.WorldBridgePort.BlockPos(0,0,0),g));
                for (int i=0;i<8;i++) l.cradle("c"+i,true);
                l.advance(2,0,8);
            }
        }
        assert java.util.Arrays.equals(debit,new int[]{12,12,12,6,6,6,3,3});
        assert l.biomass()==initial+60*S+2000;
        assert !l.tribute(IncomeSource.CRADLE,"missing",3000,()->{throw new AssertionError("unknown source");});
        assert l.transferIn(l.space());
        for(int i=1;i<=24;i++) {
            assert !l.tribute(IncomeSource.CRADLE,"c0",3000+i,()->{throw new AssertionError("capacity");});
        }
    }
    private static void fractions() throws Exception {
        var f=new Fixture();
        var json=f.config.toJson();
        json.addProperty("cradle_energy_upkeep_per_min",0.12345);
        f.config=GovernanceSnapshot.fromJson(json);
        var l=f.ledger;
        for (int i=1;i<=1200;i++) {
            l.advance(i,0,7);
            if (i==659) l=new QueenLedger(f.registry,()->f.config,l.save());
        }
        assert l.energy()==30*S-7*GovernanceSnapshot.toFixed(0.12345);
    }
    public static void main(String[] args) throws Exception {
        refundCaps();
        minute(0,8,4);
        minute(0,12,0);
        minute(2,8,10);
        minute(2,18,0);
        shortage();
        tiers();
        fractions();
        System.out.println("CradleEconomyTest PASS 100/tick, 4/0/10/0 net, reserved protection, stable sleep and wake, 6/3/1.5 over two minutes, restart carry");
    }
}
