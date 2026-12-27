package dev.matriarchwill.economy;

import com.google.gson.JsonObject;
import dev.matriarchwill.config.GovernanceSnapshot;
import dev.matriarchwill.core.Envelope.*;
import dev.matriarchwill.core.UnitTier;
import static dev.matriarchwill.core.Protocol.*;

public final class QueenLedgerTest {
    private static void preparationAndReign() throws Exception {
        var f=new Fixture();
        var l=f.ledger;
        f.node("n1",30,0,false);
        for (String ref:java.util.List.of("a","b")) {
            assert l.enroll(ref,new UpkeepTracker.Member(UnitTier.NORMAL,true,false,0));
            l.upkeep().leave(ref,true);
        }
        var old=l.save();
        var refs=java.util.List.of("a","a","b","fresh");
        var types=java.util.Map.of("a",UnitTier.NORMAL,"b",UnitTier.EVOLVED);
        assert l.upkeep().quotePreparation(refs,types,f.config)==3300;
        assert l.upkeep().quotePreparation(refs,java.util.Set.of("b"),types,f.config)==12300;
        assert l.upkeep().quotePreparation(java.util.List.of("a"),types,f.config)==900 && l.save().equals(old);
        assert !l.upkeep().replace(java.util.Set.of("a"),java.util.Set.of(),java.util.Set.of(),types::get,f.config,fee->fee==0);
        assert l.save().equals(old);
        var t=l.reserve(f.context("balance","old",new JsonObject()),new ToolQuote(20*FIXED_SCALE,6*FIXED_SCALE,0,500,null,new JsonObject()));
        assert l.spend(l.availableB(),l.availableE());
        var tree=f.config.toJson();
        tree.addProperty("vault_initial_b",31);
        tree.addProperty("energy_initial",9);
        for (boolean inherit:new boolean[]{false,true}) {
            tree.addProperty("inherit_memory_on_rebirth",inherit);
            var g=GovernanceSnapshot.fromJson(tree);
            var copy=new QueenLedger(f.registry,()->g,l.save());
            copy.newReign();
            assert copy.availableB()==31*FIXED_SCALE && copy.availableE()==9*FIXED_SCALE;
            assert !copy.holds(t) && copy.save().holds().isEmpty() && copy.save().archived().size()==1;
            assert copy.upkeep().quotePreparation(refs,types,g)==0;
            assert f.minds.activeSample("n1").orElseThrow().balance()==30*FIXED_SCALE;
        }
        try { l.recordNaturalIncome("fake",dev.matriarchwill.api.EconomyService.IncomeSource.MIND,"n1",1,500); throw new AssertionError(); }
        catch (ProtocolException expected) { assert expected.error()==PublicError.CAPABILITY_UNAVAILABLE; }
    }
    private static void configAndHeat() throws Exception {
        var f=new Fixture();
        var l=f.ledger;
        var defaults=f.config.toJson();
        assert defaults.size()==132 && !f.config.blindSpeciesDiscovery() && f.config.costOrganSinker()==25 && f.config.costOrganSinkerE()==2;
        var old=defaults.deepCopy();
        for (String key:java.util.List.of("blind_species_discovery","cost_organ_sinker","cost_organ_sinker_e")) old.remove(key);
        assert old.size()==129 && GovernanceSnapshot.fromJson(old).equals(f.config);
        old.keySet().removeIf(key->key.startsWith("relay_") || key.startsWith("transfer_") || key.startsWith("supply_"));
        assert old.size()==119 && GovernanceSnapshot.fromJson(old).equals(f.config);
        old.keySet().removeIf(key->key.startsWith("hatch_") || key.startsWith("cradle_") || key.equals("cost_organ_cradle_e"));
        for (String key:java.util.List.of("cradle_tribute_b_per_min","hatch_base_rate","hatch_per_cradle","hatch_max_cradles",
                "hatch_normal","hatch_evolved","hatch_hyper","hatch_calamity")) old.addProperty(key,1);
        assert old.size()==112 && GovernanceSnapshot.fromJson(old).equals(f.config);
        old.keySet().removeAll(java.util.Set.of("mind_cooling_per_sec","chest_open_bonus_cooling_per_sec","chest_close_delay_ticks"));
        assert old.size()==109 && GovernanceSnapshot.fromJson(old).equals(f.config);
        for (String key:java.util.List.of("direct_per_mind_slots","direct_per_tower_slots","vault_per_mind_cap_b","energy_per_mind_cap",
                "hatch_slots_per_mind","hatch_slots_per_cradle")) {
            var bad=defaults.deepCopy();
            bad.addProperty(key,1073741824);
            try { GovernanceSnapshot.fromJson(bad); throw new AssertionError(key); }
            catch (ProtocolException expected) { assert expected.error()==PublicError.INVALID_REQUEST; }
        }
        assert f.config.directSlots(2,0)==6 && f.config.directSlots(Integer.MAX_VALUE,Integer.MAX_VALUE)==Integer.MAX_VALUE;
        l.advance(10,Integer.MAX_VALUE,0);
        assert l.slots(f.config)==Integer.MAX_VALUE && l.capacityB()>0 && l.capacityE()>0;
        l.telemetry(()->0,()->Float.NaN,()->true);
        var unknown=l.balance(f.config);
        assert !flag(unknown,"heat_readable") && unknown.get("heat").isJsonNull() && unknown.get("heat_opening").isJsonNull();
        l.telemetry(()->0,()->7f,()->true);
        l.cooling(()->parse("{'vent_state':'open','cooling_breakdown':{'total_per_sec':2.5}}".replace((char)39,(char)34)));
        var known=l.balance(f.config);
        assert flag(known,"heat_readable") && reading(known,"heat")==7 && reading(known,"cooling_per_sec")==2.5;
        assert string(known,"active_vent_state").equals("open");
    }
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
        preparationAndReign();
        configAndHeat();
        System.out.println("QueenLedgerTest passed");
    }
}
