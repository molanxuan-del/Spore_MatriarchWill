package dev.matriarchwill.natural;

import dev.matriarchwill.api.EconomyService.IncomeSource;
import dev.matriarchwill.economy.Fixture;
import static dev.matriarchwill.core.Protocol.*;

public final class ProtoIncomeTest implements ProtoIncome.Access {
    private long tick = 1;
    private int balance = 100;
    private boolean dormant;
    public ProtoIncome.Observation read(Object source, IncomeSource kind) {
        return new ProtoIncome.Observation("ref",tick,balance,dormant);
    }
    public boolean takePoint(Object source, IncomeSource kind, int expected) {
        assert expected==balance;
        balance--;
        return true;
    }
    void receive(IncomeSource kind,int amount) {
        ProtoIncome.observe(this,kind,false);
        balance+=amount;
        ProtoIncome.observe(this,kind,true);
    }
    private static void constructors() {
        var accounts=new NativeAccounts(null,null,()->20);
        var sample=new ProtoIncome.Observation("node",20,30,false);
        int[] writes={0};
        dev.matriarchwill.mind.MindNetworkManager.Accounts store=(before,after)->{
            writes[0]++;
            assert before.get("node")==30*FIXED_SCALE && after.get("node")==10*FIXED_SCALE;
            return true;
        };
        var paid=accounts.settleConstructor("node","w",20,true,sample,store);
        assert paid.status().equals("paid") && paid.debitedB()==20*FIXED_SCALE && paid.afterB()==10*FIXED_SCALE;
        assert accounts.settleConstructor("node","w2",40,true,sample,store).status().equals("insufficient");
        assert accounts.settleConstructor("node","w3",20,false,sample,store).status().equals("not_added");
        assert accounts.settleConstructor("node","w4",20,true,sample,(a,b)->false).debitedB()==0;
        var review=accounts.settleConstructor("node","w5",20,true,sample,(a,b)->{throw new ProtocolException(PublicError.PENDING_REVIEW);});
        assert review.status().equals("pending_review") && review.afterB()==null && review.debitedB()==null;
        var copy=new NativeAccounts(null,null,()->21);
        copy.restoreAudit(accounts.auditState());
        assert copy.frozen("node") && copy.audit().constructors().size()==5;
        assert copy.settleConstructor("node","w",20,true,sample,store).equals(paid);
        assert copy.settleConstructor("node","w6",20,true,sample,store).status().equals("frozen") && writes[0]==1;
    }
    public static void main(String[] args) throws Exception {
        constructors();
        Fixture f = new Fixture();
        ProtoIncomeTest nativeStore = new ProtoIncomeTest();
        ProtoIncome.install(new ProtoIncome(f.ledger,nativeStore));
        var mind = IncomeSource.MIND;
        nativeStore.receive(mind,1000);
        nativeStore.receive(mind,0);
        nativeStore.dormant=true;
        nativeStore.receive(mind,1);
        nativeStore.dormant=false;
        assert f.ledger.biomass()==120*FIXED_SCALE;
        for(int i=0;i<6;i++) {
            nativeStore.tick+=200;
            nativeStore.receive(mind,1);
            if(i==0) assert f.ledger.biomass()==120*FIXED_SCALE;
            nativeStore.receive(mind,1);
        }
        assert f.ledger.biomass()==124*FIXED_SCALE && nativeStore.balance==1109;
        f.ledger.cradle("ref",true);
        f.ledger.advance(1,0,1);
        for(int i=0;i<12;i++) {
            nativeStore.tick+=100;
            nativeStore.receive(IncomeSource.CRADLE,1);
        }
        assert f.ledger.biomass()==130*FIXED_SCALE+2000 && nativeStore.balance==1115;
        assert f.ledger.transferIn(f.ledger.space());
        nativeStore.tick++;
        nativeStore.receive(mind,1);
        nativeStore.tick++;
        nativeStore.receive(mind,1);
        assert nativeStore.balance==1117;
        ProtoIncome.install(null);
        nativeStore.receive(mind,1);
        assert nativeStore.balance==1118;
        System.out.println("ProtoIncomeTest passed");
    }
}
