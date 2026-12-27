package dev.matriarchwill.config;

import com.google.gson.FieldNamingPolicy;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.annotations.SerializedName;
import dev.matriarchwill.core.EchoMode;
import dev.matriarchwill.core.GriefMode;
import dev.matriarchwill.core.Protocol;
import dev.matriarchwill.core.RendererMode;
import dev.matriarchwill.core.UnitTier;
import java.math.BigDecimal;
import java.math.RoundingMode;
import static dev.matriarchwill.core.Protocol.require;

/**
 * Immutable, validated governance revision. Numeric prices are in display points, rates and
 * ratios are in the units indicated by their names. Only the ledger and wire use fixed units.
 * TOML binding may publish a replacement snapshot after validating the whole revision.
 */
public record GovernanceSnapshot(
        // Server switches
        GriefMode structureGriefMode,
        boolean inheritMemoryOnRebirth,
        RendererMode rendererMode,
        boolean allowArmedNukeBombard,
        EchoMode mycelialEchoMode,
        // Biomass (points, rates per minute)
        int vaultInitialB,
        int vaultBaseCapB,
        int vaultPerMindCapB,
        int queenPassiveBPerMin,
        int mindTributeBPerMin,
        double cradleTributeTier1BPerMin,
        double cradleTributeTier2BPerMin,
        double cradleTributeTier3BPerMin,
        int chargeProtoConstructorBiomass,
        // Horizontal logistics, rates and in-transit settlement
        int supplyFreeRadiusBlocks,
        int supplyLossStepBlocks,
        double supplyLossPerStep,
        double supplyLossMax,
        double relayHopLoss,
        double relayLossMax,
        double transferSpeedBlocksPerSec,
        double relaySpeedBlocksPerSec,
        int transferMinDelayTicks,
        double transferAbortLossRatio,
        // Energy and command seats
        int energyInitial,
        int energyBaseCap,
        int energyPerMindCap,
        double energyBaseRegenPerSec,
        double energyPerMindRegenPerSec,
        int directBaseSlots,
        int directPerMindSlots,
        int directPerTowerSlots,
        // Observation and image delivery
        int costQueryDirectE,
        int costGetUnitsE,
        int costQueryNondirectBatchE,
        int costReadIntelBatchE,
        int batchMaxItems,
        int costReadImageFirstE,
        int costSeeThroughE,
        // Upkeep per minute and ratios
        double upkeepNormal,
        double upkeepEvolved,
        double upkeepHyper,
        double upkeepCalamity,
        double upkeepDirectAddon,
        double reenlistPrepRatio,
        double recycleRefundCap,
        // Production (biomass unless suffixed E)
        int costUnitNormal,
        int costUnitEvolved,
        int costUnitHyper,
        int costUnitSpecial,
        int costUnitCalamityMin,
        int costUnitCalamityMax,
        int costUnitCustomEvolvedB,
        int costUnitCustomEvolvedE,
        // Organs with published flat prices
        int costOrganMound,
        int costOrganVigil,
        int costOrganUsurper,
        int costOrganUmarmed,
        int costOrganBraurei,
        int costOrganDelusioner,
        int costOrganCradle,
        int costOrganCradleE,
        double cradleEnergyUpkeepPerMin,
        double cradleRecycleRefundRatio,
        int costOrganHivetumor,
        int costOrganProto,
        // Placement and out-of-range surcharge
        int placementProgramB,
        int placementProgramE,
        int placementAreaB,
        int placementAreaE,
        int placementExactB,
        int placementExactE,
        double outOfRangeBMult,
        int outOfRangeBMin,
        int outOfRangeE,
        // Shell, actual reconstructors and hatch capacity
        int shellBaseB,
        int shellBaseE,
        int wombUnitB,
        int wombUnitE,
        int hatchBaseSlots,
        int hatchSlotsPerMind,
        int hatchSlotsPerCradle,
        int hatchMaxConcurrentSlots,
        int hatchTimeNormalSec,
        int hatchTimeEvolvedSec,
        int hatchTimeSpecialSec,
        int hatchTimeHyperSec,
        int hatchTimeCalamitySec,
        // Mind transfers, local rules and management
        int costTransferE,
        int costAssignResearchE,
        int costDirectAssignE,
        int costOrganizeForceE,
        int costEliteMarkE,
        int costRallyE,
        int costRuleAlertE,
        int costRuleAutoCaptureE,
        int costRuleContingencyE,
        // Orders and bombardment per fired round
        int costOrderUnitE,
        int costOrderLegionE,
        @SerializedName("cost_bombard_2d_b") int costBombard2dB,
        @SerializedName("cost_bombard_2d_e") int costBombard2dE,
        @SerializedName("cost_bombard_2d_coord") int costBombard2dCoord,
        @SerializedName("cost_bombard_3d_b") int costBombard3dB,
        @SerializedName("cost_bombard_3d_e") int costBombard3dE,
        @SerializedName("cost_bombard_3d_coord") int costBombard3dCoord,
        // Behavior and mutation (factor times L times L+1)
        int costBehaviorTweakB,
        int costBehaviorTweakE,
        int costBehaviorRuleB,
        int costBehaviorRuleE,
        int costBehaviorAdvancedB,
        int costBehaviorAdvancedE,
        int templateFinalizeMult,
        int mutationBatchSize,
        double mutationTotalCap,
        int mutationCostFactorB,
        int mutationCostFactorE,
        // Heat and per-tick work limits
        double heatPerEnergy,
        double takeoverEPerSec,
        double takeoverHeatPerSec,
        double mindCoolingPerSec,
        double chestOpenBonusCoolingPerSec,
        int chestCloseDelayTicks,
        int maxCommandsPerTick,
        int maxPathOpsPerTick,
        int maxFeedbackPerTick,
        int ruleEvalIntervalTicks,
        int inboundCapacity,
        int outboundCapacity,
        int mindInboxCapacity,
        boolean blindSpeciesDiscovery, int costOrganSinker, int costOrganSinkerE) {
    private static final Gson GSON = new GsonBuilder()
            .setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES).create();

    private static final GovernanceSnapshot DEFAULTS = new GovernanceSnapshot(
            GriefMode.STANDARD, false, RendererMode.AUTO, false, EchoMode.ITEM,
            120, 1800, 300, 20, 4, 6.0, 3.0, 1.5, 20,
            256, 256, 0.08, 0.40, 0.03, 0.20, 40.0, 80.0, 40, 0.50,
            18, 100, 20, 0.2, 0.05, 2, 2, 0,
            0, 0, 1, 1, 20, 8, 4,
            0.03, 0.08, 0.2, 0.6, 0.3, 0.25, 0.6,
            2, 8, 24, 30, 100, 200, 28, 6,
            30, 40, 45, 35, 50, 55, 80, 10, 1.0, 0.60, 150, 300,
            0, 0, 4, 2, 10, 5, 0.5, 8, 6,
            40, 6, 60, 4, 3, 2, 1, 0, 10, 20, 25, 40, 120,
            1, 4, 15, 6, 2, 1, 1, 2, 3,
            4, 12, 8, 8, 8, 12, 12, 12,
            6, 3, 12, 6, 20, 10, 4, 20, 0.5, 6, 2,
            0.5, 1.0, 6.0, 1.5, 10.0, 80, 8, 12, 16, 5, 64, 128, 128, false, 25, 2);

    // One multiplier can be applied to as many as Integer.MAX_VALUE live sources.
    static final int MAX_PER_SOURCE = (int)(Long.MAX_VALUE / Protocol.FIXED_SCALE / Integer.MAX_VALUE) - 1;
    public int directSlots(int minds, int towers) {
        require(minds>=0 && towers>=0);
        return (int)Math.min(Integer.MAX_VALUE, directBaseSlots+(long)minds*directPerMindSlots+(long)towers*directPerTowerSlots);
    }

    public GovernanceSnapshot {
        require(structureGriefMode != null && rendererMode != null && mycelialEchoMode != null);
        nonNegative(
                vaultInitialB, vaultBaseCapB, vaultPerMindCapB, queenPassiveBPerMin,
                mindTributeBPerMin, cradleTributeTier1BPerMin, cradleTributeTier2BPerMin,
                cradleTributeTier3BPerMin, chargeProtoConstructorBiomass);
        require(supplyFreeRadiusBlocks>0 && supplyLossStepBlocks>0 && transferMinDelayTicks>0);
        require(Double.isFinite(transferSpeedBlocksPerSec) && transferSpeedBlocksPerSec>0
                && Double.isFinite(relaySpeedBlocksPerSec) && relaySpeedBlocksPerSec>0);
        for (double ratio : new double[]{supplyLossPerStep,supplyLossMax,relayHopLoss,relayLossMax,transferAbortLossRatio})
            require(ratio >= 0 && ratio <= 1);
        nonNegative(
                energyInitial, energyBaseCap, energyPerMindCap, energyBaseRegenPerSec,
                energyPerMindRegenPerSec, directBaseSlots, directPerMindSlots, directPerTowerSlots);
        nonNegative(
                costQueryDirectE, costGetUnitsE, costQueryNondirectBatchE, costReadIntelBatchE,
                batchMaxItems, costReadImageFirstE, costSeeThroughE);
        nonNegative(
                upkeepNormal, upkeepEvolved, upkeepHyper, upkeepCalamity,
                upkeepDirectAddon, reenlistPrepRatio, recycleRefundCap);
        nonNegative(
                costUnitNormal, costUnitEvolved, costUnitHyper, costUnitSpecial,
                costUnitCalamityMin, costUnitCalamityMax, costUnitCustomEvolvedB, costUnitCustomEvolvedE);
        nonNegative(
                costOrganMound, costOrganVigil, costOrganUsurper, costOrganUmarmed,
                costOrganBraurei, costOrganDelusioner, costOrganCradle, costOrganCradleE,
                cradleEnergyUpkeepPerMin, cradleRecycleRefundRatio, costOrganHivetumor,
                costOrganProto);
        nonNegative(
                placementProgramB, placementProgramE, placementAreaB, placementAreaE,
                placementExactB, placementExactE, outOfRangeBMult, outOfRangeBMin,
                outOfRangeE);
        nonNegative(
                shellBaseB, shellBaseE, wombUnitB, wombUnitE,
                hatchBaseSlots, hatchSlotsPerMind, hatchSlotsPerCradle, hatchMaxConcurrentSlots);
        nonNegative(
                costTransferE, costAssignResearchE, costDirectAssignE, costOrganizeForceE,
                costEliteMarkE, costRallyE, costRuleAlertE, costRuleAutoCaptureE,
                costRuleContingencyE);
        nonNegative(
                costOrderUnitE, costOrderLegionE, costBombard2dB, costBombard2dE,
                costBombard2dCoord, costBombard3dB, costBombard3dE, costBombard3dCoord);
        nonNegative(
                costBehaviorTweakB, costBehaviorTweakE, costBehaviorRuleB, costBehaviorRuleE,
                costBehaviorAdvancedB, costBehaviorAdvancedE, templateFinalizeMult, mutationBatchSize,
                mutationTotalCap, mutationCostFactorB, mutationCostFactorE);
        nonNegative(
                heatPerEnergy, takeoverEPerSec, takeoverHeatPerSec, mindCoolingPerSec,
                chestOpenBonusCoolingPerSec, chestCloseDelayTicks, maxCommandsPerTick,
                maxPathOpsPerTick, maxFeedbackPerTick, ruleEvalIntervalTicks, inboundCapacity,
                outboundCapacity, mindInboxCapacity);
        require(mindCoolingPerSec <= Float.MAX_VALUE / (2.0 * Integer.MAX_VALUE)
                && chestOpenBonusCoolingPerSec <= Float.MAX_VALUE / 2.0);
        nonNegative(costOrganSinker,costOrganSinkerE);
        for (int value : new int[]{directPerMindSlots,directPerTowerSlots,vaultPerMindCapB,
                energyPerMindCap,hatchSlotsPerMind,hatchSlotsPerCradle}) require(value<=MAX_PER_SOURCE);
        require(energyPerMindRegenPerSec<=MAX_PER_SOURCE && energyBaseRegenPerSec<=Integer.MAX_VALUE);
        require(vaultInitialB <= vaultBaseCapB && energyInitial <= energyBaseCap);
        require(costUnitCalamityMin <= costUnitCalamityMax);
        require(batchMaxItems >= 1 && batchMaxItems <= 20);
        require(reenlistPrepRatio <= 1 && recycleRefundCap <= 1 && mutationTotalCap <= 0.5);
        require(templateFinalizeMult >= 1 && mutationBatchSize > 0);
        require(cradleRecycleRefundRatio <= 0.60);
        require(cradleTributeTier1BPerMin <= 12 && cradleTributeTier2BPerMin <= cradleTributeTier1BPerMin
                && cradleTributeTier3BPerMin <= cradleTributeTier2BPerMin);
        // A roster can contain Integer.MAX_VALUE distinct members and carry 1199 fractional units.
        long memberLimit=(Long.MAX_VALUE-1199)/Integer.MAX_VALUE;
        long addon=toFixed(upkeepDirectAddon);
        for (double rate:new double[]{upkeepNormal,upkeepEvolved,upkeepHyper,upkeepCalamity})
            require(toFixed(rate)<=memberLimit-addon);
        toFixed(takeoverEPerSec);
        toFixed(energyBaseRegenPerSec+Integer.MAX_VALUE*energyPerMindRegenPerSec);
        require(Float.isFinite((float)(takeoverHeatPerSec/20))
                && Float.isFinite((float)(Long.MAX_VALUE*heatPerEnergy/Protocol.FIXED_SCALE)));
        for (int fee:new int[]{costBehaviorTweakB,costBehaviorTweakE,costBehaviorRuleB,costBehaviorRuleE,
                costBehaviorAdvancedB,costBehaviorAdvancedE})
            require((long)fee*templateFinalizeMult<=Long.MAX_VALUE/Protocol.FIXED_SCALE);
        long maxContent=32L*Math.max(Math.max(costUnitNormal,costUnitCustomEvolvedB),
                Math.max(Math.max(costUnitEvolved,costUnitHyper),Math.max(costUnitSpecial,costUnitCalamityMax)));
        long maxOrgan=Math.max(costOrganSinker,Math.max(costOrganCradle,Math.max(costOrganProto,costOrganHivetumor)));
        for (int organ:new int[]{costOrganMound,costOrganVigil,costOrganUsurper,costOrganUmarmed,
                costOrganBraurei,costOrganDelusioner}) maxOrgan=Math.max(maxOrgan,organ);
        maxContent=Math.max(maxContent,Math.max(32L*maxOrgan,shellBaseB+32L*wombUnitB));
        long maxPlacement=Math.max(placementProgramB,Math.max(placementAreaB,placementExactB));
        require(BigDecimal.valueOf(outOfRangeBMult).multiply(BigDecimal.valueOf(maxContent))
                .setScale(0,RoundingMode.CEILING).compareTo(BigDecimal.valueOf(
                        Long.MAX_VALUE/Protocol.FIXED_SCALE-maxContent-maxPlacement))<=0);
        require(toFixed(cradleEnergyUpkeepPerMin) <= (Long.MAX_VALUE-1200)/Integer.MAX_VALUE);
        for (int seconds : new int[]{hatchTimeNormalSec, hatchTimeEvolvedSec, hatchTimeSpecialSec,
                hatchTimeHyperSec, hatchTimeCalamitySec}) require(seconds > 0 && seconds <= Integer.MAX_VALUE/20);
        require(maxCommandsPerTick > 0 && maxPathOpsPerTick > 0 && ruleEvalIntervalTicks > 0);
        require(inboundCapacity > 0 && outboundCapacity > 0 && mindInboxCapacity > 0);
    }

    private static void nonNegative(double... numbers) {
        for (double value : numbers) require(Double.isFinite(value) && value >= 0);
    }

    public int hatchSlots(int onlineMinds, int maintainedCradles) {
        require(onlineMinds >= 0 && maintainedCradles >= 0);
        long slots = hatchBaseSlots + (long) onlineMinds * hatchSlotsPerMind
                + (long) maintainedCradles * hatchSlotsPerCradle;
        return (int)Math.min(slots, hatchMaxConcurrentSlots == 0 ? Integer.MAX_VALUE : hatchMaxConcurrentSlots);
    }

    public int hatchTicks(UnitTier tier) {
        return 20 * switch (tier) {
            case NORMAL -> hatchTimeNormalSec;
            case EVOLVED -> hatchTimeEvolvedSec;
            case SPECIAL -> hatchTimeSpecialSec;
            case HYPER -> hatchTimeHyperSec;
            case CALAMITY -> hatchTimeCalamitySec;
            default -> throw Protocol.invalid();
        };
    }

    public static GovernanceSnapshot defaults() { return DEFAULTS; }

    /** Decimal half-up at one internal unit, rejecting invalid inputs and signed-long overflow. */
    public static long toFixed(double points) {
        require(Double.isFinite(points) && points >= 0);
        try {
            return BigDecimal.valueOf(points).multiply(BigDecimal.valueOf(Protocol.FIXED_SCALE))
                    .setScale(0, RoundingMode.HALF_UP).longValueExact();
        } catch (ArithmeticException overflow) {
            throw Protocol.invalid();
        }
    }

    /** A new, caller-owned snake_case tree with the same names as the governance configuration. */
    public JsonObject toJson() { return GSON.toJsonTree(this).getAsJsonObject(); }

    public static GovernanceSnapshot fromJson(String json) { return fromJson(Protocol.parse(json)); }

    /** Only complete historical key sets qualify. Never fill arbitrary holes in a current revision. */
    private static JsonObject migrate(JsonObject input) {
        if (input.size()==132) return input;
        JsonObject tree=input.deepCopy(), defaults=DEFAULTS.toJson();
        if ((tree.size()==109 || tree.size()==112) && tree.has("hatch_base_rate")) {
            for (String key : java.util.List.of("cradle_tribute_b_per_min","hatch_base_rate","hatch_per_cradle",
                    "hatch_max_cradles","hatch_normal","hatch_evolved","hatch_hyper","hatch_calamity")) {
                require(Protocol.integer(tree,key)>=0);
                tree.remove(key);
            }
            for (String key : defaults.keySet()) {
                if (key.startsWith("hatch_") || key.startsWith("cradle_") || key.equals("cost_organ_cradle_e")
                        || input.size()==109 && java.util.Set.of("mind_cooling_per_sec","chest_open_bonus_cooling_per_sec",
                                "chest_close_delay_ticks").contains(key)) {
                    require(!tree.has(key));
                    tree.add(key,defaults.get(key));
                }
            }
            require(tree.size()==119);
        }
        if (tree.size()==119) {
            for (String key : defaults.keySet()) {
                if (key.startsWith("supply_") || key.startsWith("relay_") || key.startsWith("transfer_")) {
                    require(!tree.has(key));
                    tree.add(key,defaults.get(key));
                }
            }
        }
        require(tree.size()==129);
        for (String key : java.util.List.of("blind_species_discovery","cost_organ_sinker","cost_organ_sinker_e")) {
            require(!tree.has(key));
            tree.add(key,defaults.get(key));
        }
        return tree;
    }

    public static GovernanceSnapshot fromJson(JsonObject json) {
        require(json != null);
        try {
            json=migrate(json);
            GovernanceSnapshot snapshot = GSON.fromJson(json, GovernanceSnapshot.class);
            require(snapshot != null && json.equals(snapshot.toJson()));
            return snapshot;
        } catch (RuntimeException invalidConfiguration) {
            throw Protocol.invalid();
        }
    }
}
