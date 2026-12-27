package dev.matriarchwill.economy;

import com.google.gson.JsonObject;
import dev.matriarchwill.config.GovernanceSnapshot;
import dev.matriarchwill.core.Envelope.*;
import dev.matriarchwill.core.UnitTier;
import static dev.matriarchwill.core.Protocol.*;

public final class QueenLedgerTest {
    public static void main(String[] args) throws Exception {
        Fixture f = new Fixture();
        var l = f.ledger;
        long s = FIXED_SCALE;
        assert l.biomass()==120*s && l.energy()==18*s;
        l.advance(5,2,4);
        l.advance(5,2,4);
        assert l.biomass()==120*s+2000 && l.energy()==18*s+1800-4*100;
        assert l.slots(f.config)==6;
        var t = l.reserve(f.context("balance","req",new JsonObject()),new ToolQuote(5*s,2*s,0,100,null,new JsonObject()));
        assert !l.spend(l.biomass(),0);
        var loaded = new QueenLedger(f.registry,GovernanceSnapshot::defaults,l.save());
        assert loaded.availableB()==115*s+2000;
        var paid = new ToolOutcome(true,true,true,null,null,s,s,0,null,new JsonObject(),new JsonObject());
        loaded.settle(t,paid); loaded.settle(t,paid); loaded.release(t);
        assert loaded.availableB()==119*s+2000;
        loaded.advance(6,2,4);
        assert loaded.transferIn(loaded.space());
        long over = loaded.biomass();
        loaded.advance(7,0,0);
        assert loaded.biomass()==over && loaded.space()==0 && !loaded.transferIn(1);
        var member = new UpkeepTracker.Member(UnitTier.EVOLVED,true,true,3);
        assert l.enroll("a",member) && l.enroll("a",member);
        assert l.upkeep().rate(f.config)==45600;
        l.upkeep().leave("a",true);
        long before = l.biomass();
        assert l.enroll("a",member) && before-l.biomass()==11400;
        assert l.enroll("b",new UpkeepTracker.Member(UnitTier.NORMAL,true,true,1));
        assert l.enroll("c",new UpkeepTracker.Member(UnitTier.CALAMITY,false,true,2));
        l.advance(6,0,0);
        assert l.upkeep().frozen(l.slots(f.config)).equals(java.util.List.of("a"));
        assert l.upkeep().used()==3;
        long rate=l.upkeep().rate(f.config);
        before=l.biomass();
        for(int i=7;i<1207;i++) l.advance(i,0,0);
        assert l.biomass()==before+20*s-rate;
        l.recycling().produced("p",10*s);
        assert l.recycle("p",false)==6*s && l.recycle("p",false)==0;
        l.recycling().produced("q",10*s);
        assert l.recycle("q",true)==0 && l.recycle("q",false)==0;
        l.release(t);
        assert l.spend(l.availableB(),l.availableE()) && !l.spend(1,0);
        assert l.upkeep().used()==3;
        assert f.call("balance","bal","{}").privateResult().get("vault_b").getAsString().equals("0");
        System.out.println("QueenLedgerTest passed");
    }
}
