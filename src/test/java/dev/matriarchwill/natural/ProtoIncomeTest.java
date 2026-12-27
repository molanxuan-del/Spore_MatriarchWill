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
    public static void main(String[] args) throws Exception {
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
