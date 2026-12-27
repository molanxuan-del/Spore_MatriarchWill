package dev.matriarchwill.forge;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.google.gson.JsonObject;
import dev.matriarchwill.config.GovernanceConfig;
import dev.matriarchwill.config.GovernanceSnapshot;
import dev.matriarchwill.core.GriefMode;
import net.minecraft.nbt.CompoundTag;
import java.util.UUID;

/** Exercises real Forge/NightConfig and NBT objects without creating a server or loading a world. */
public final class LaneAForgeTest {
    private LaneAForgeTest() {}
    public static void main(String[] args) {
        var config = new GovernanceConfig();
        var tree = CommentedConfig.inMemory();
        config.spec().correct(tree);
        config.spec().acceptConfig(tree);
        assert config.reload();
        assert config.current().equals(GovernanceSnapshot.defaults());
        assert tree.size() == 129;
        var toml=java.nio.file.Path.of("docs",GovernanceConfig.FILE);
        if (java.nio.file.Files.isRegularFile(toml)) {
            try {
                var parsed=new com.electronwill.nightconfig.toml.TomlParser().parse(java.nio.file.Files.readString(toml));
                assert parsed.valueMap().equals(tree.valueMap());
                System.out.println("NightConfig TOML 129/129 defaults equal Forge spec");
            } catch (java.io.IOException e) { throw new AssertionError(e); }
        }
        assert tree.valueMap().keySet().equals(config.current().toJson().keySet());
        tree.set("structure_grief_mode", "safe_base");
        tree.set("heat_per_energy", 0.875);
        tree.set("max_commands_per_tick", 3);
        tree.set("mind_cooling_per_sec", 2.5);
        tree.set("chest_open_bonus_cooling_per_sec", 7.5);
        tree.set("chest_close_delay_ticks", 60);
        tree.set("cradle_tribute_tier3_b_per_min", 1.25);
        tree.set("cradle_energy_upkeep_per_min", 1.5);
        tree.set("hatch_max_concurrent_slots", 5);
        tree.set("hatch_time_calamity_sec", 150);
        tree.set("relay_hop_loss",0.04);
        tree.set("transfer_min_delay_ticks",60);
        tree.set("transfer_abort_loss_ratio",0.75);
        config.spec().afterReload();
        assert config.reload();
        var good = config.current();
        assert good.structureGriefMode() == GriefMode.SAFE_BASE && good.heatPerEnergy() == 0.875;
        assert good.maxCommandsPerTick() == 3 && good.mindCoolingPerSec() == 2.5
                && good.chestOpenBonusCoolingPerSec() == 7.5 && good.chestCloseDelayTicks() == 60;
        assert good.relayHopLoss()==0.04 && good.transferMinDelayTicks()==60 && good.transferAbortLossRatio()==0.75;
        assert good.cradleTributeTier3BPerMin()==1.25 && good.cradleEnergyUpkeepPerMin()==1.5
                && good.hatchSlots(2,10)==5 && good.hatchTimeCalamitySec()==150;
        tree.set("cradle_recycle_refund_ratio", 0.61);
        config.spec().afterReload();
        assert !config.reload() && config.current()==good;
        tree.set("cradle_recycle_refund_ratio", 0.60);
        tree.set("energy_initial", 5000);
        config.spec().afterReload();
        assert !config.reload() && config.current() == good && config.rejectedReload();
        System.out.println("COMMON keys=" + tree.size() + " defaults, reload, rejected revision OK");

        var original = new QueenData();
        var queen = UUID.randomUUID();
        original.auth().setup(GriefMode.SAFE_BASE);
        original.auth().claim(queen, "overworld", false);
        original.setupSnapshot(good);
        original.pending("unverified");
        original.pending("missing");
        int[] loaded = {0};
        for (var section : QueenData.Section.values()) original.bind(section, storage(section, loaded));
        var tag = original.save(new CompoundTag());
        var restored = QueenData.load(tag);
        assert !restored.quarantined() && restored.setupSnapshot().equals(good);
        assert !restored.auth().active() && restored.auth().owner().equals(queen);
        assert !original.auth().scopes().sessionEpoch().equals(restored.auth().scopes().sessionEpoch());
        assert original.auth().scopes().queenEpoch().equals(restored.auth().scopes().queenEpoch());
        for (var section : QueenData.Section.values()) restored.bind(section, storage(section, loaded));
        assert loaded[0] == QueenData.Section.values().length;
        assert "awaiting_entity".equals(restored.pendingOrders().get("missing"));
        assert restored.ledger().needsReview(restored.auth().scopes(), "missing");
        restored.reconcile("missing", true);
        assert !restored.ledger().needsReview(restored.auth().scopes(), "missing");
        restored.reconcile("unverified", false);
        var after = QueenData.load(restored.save(new CompoundTag()));
        assert after.ledger().needsReview(after.auth().scopes(), "unverified");
        assert "needs_review".equals(after.pendingOrders().get("unverified"));
        assert after.auth().death(queen) && after.auth().claim(UUID.randomUUID(), "overworld", true);
        assert after.pendingOrders().isEmpty() && !after.ledger().needsReview(after.auth().scopes(), "unverified");
        tag.putInt("schema_version", 999);
        var blocked = QueenData.load(tag);
        assert blocked.quarantined() && blocked.save(new CompoundTag()).equals(tag);
        System.out.println("SavedData v2 partitions=" + loaded[0] + " restart, pending, needs_review, quarantine OK");
    }

    private static QueenData.Storage storage(QueenData.Section section, int[] loaded) {
        return new QueenData.Storage() {
            public JsonObject snapshot() {
                var value = new JsonObject();
                value.addProperty("key", section.name());
                value.addProperty("large", "x".repeat(70000));
                return value;
            }
            public void restore(JsonObject value) {
                assert value.equals(snapshot());
                loaded[0]++;
            }
        };
    }
}
