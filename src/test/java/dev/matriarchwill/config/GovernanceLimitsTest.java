package dev.matriarchwill.config;

import dev.matriarchwill.registry.GovernanceRegistry;
import static dev.matriarchwill.core.Protocol.FIXED_SCALE;

public final class GovernanceLimitsTest {
    public static void main(String[] args) {
        var live=new GovernanceRegistry();
        var tree=live.current().toJson();
        long limit=(Long.MAX_VALUE-1199)/Integer.MAX_VALUE;
        tree.addProperty("upkeep_direct_addon",1);
        tree.addProperty("upkeep_normal",(limit-FIXED_SCALE)/(double)FIXED_SCALE);
        live.register(GovernanceSnapshot.fromJson(tree));
        var accepted=live.current();
        assert GovernanceSnapshot.toFixed(accepted.upkeepNormal())+FIXED_SCALE==limit;
        for (String key:new String[]{"upkeep_normal","upkeep_evolved","upkeep_hyper","upkeep_calamity",
                "upkeep_direct_addon","cradle_energy_upkeep_per_min","takeover_e_per_sec","out_of_range_b_mult"}) {
            var bad=tree.deepCopy();
            bad.addProperty(key,1e14);
            reject(live,bad);
            assert live.current()==accepted;
        }
        var combined=tree.deepCopy();
        combined.addProperty("template_finalize_mult",Integer.MAX_VALUE);
        combined.addProperty("cost_behavior_advanced_e",Integer.MAX_VALUE);
        reject(live,combined);
        tree.addProperty("upkeep_direct_addon",1+1.0/FIXED_SCALE);
        reject(live,tree);
        assert live.current()==accepted;
    }
    private static void reject(GovernanceRegistry live,com.google.gson.JsonObject tree) {
        try {
            live.register(GovernanceSnapshot.fromJson(tree));
            throw new AssertionError("invalid rate published");
        } catch (IllegalArgumentException expected) { }
    }
}
