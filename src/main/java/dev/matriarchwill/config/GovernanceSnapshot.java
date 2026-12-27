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
        int cradleTributeBPerMin,
        int chargeProtoConstructorBiomass,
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
        int hatchBaseRate,
        int hatchPerCradle,
        int hatchMaxCradles,
        int hatchNormal,
        int hatchEvolved,
        int hatchHyper,
        int hatchCalamity,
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
        int mindInboxCapacity) {
    private static final Gson GSON = new GsonBuilder()
            .setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES).create();

    private static final GovernanceSnapshot DEFAULTS = new GovernanceSnapshot(
            GriefMode.STANDARD, false, RendererMode.AUTO, false, EchoMode.ITEM,
            120, 1800, 300, 20, 4, 6, 20,
            18, 100, 20, 0.2, 0.05, 2, 2, 0,
            0, 0, 1, 1, 20, 8, 4,
            0.03, 0.08, 0.2, 0.6, 0.3, 0.25, 0.6,
            2, 8, 24, 30, 100, 200, 28, 6,
            30, 40, 45, 35, 50, 55, 80, 150, 300,
            0, 0, 4, 2, 10, 5, 0.5, 8, 6,
            40, 6, 60, 4, 6, 2, 3, 1, 2, 4, 12,
            1, 4, 15, 6, 2, 1, 1, 2, 3,
            4, 12, 8, 8, 8, 12, 12, 12,
            6, 3, 12, 6, 20, 10, 4, 20, 0.5, 6, 2,
            0.5, 1.0, 6.0, 1.5, 10.0, 80, 8, 12, 16, 5, 64, 128, 128);

    public GovernanceSnapshot {
        require(structureGriefMode != null && rendererMode != null && mycelialEchoMode != null);
        nonNegative(
                vaultInitialB, vaultBaseCapB, vaultPerMindCapB, queenPassiveBPerMin,
                mindTributeBPerMin, cradleTributeBPerMin, chargeProtoConstructorBiomass);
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
                costOrganBraurei, costOrganDelusioner, costOrganCradle, costOrganHivetumor,
                costOrganProto);
        nonNegative(
                placementProgramB, placementProgramE, placementAreaB, placementAreaE,
                placementExactB, placementExactE, outOfRangeBMult, outOfRangeBMin,
                outOfRangeE);
        nonNegative(
                shellBaseB, shellBaseE, wombUnitB, wombUnitE,
                hatchBaseRate, hatchPerCradle, hatchMaxCradles, hatchNormal,
                hatchEvolved, hatchHyper, hatchCalamity);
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
        require(vaultInitialB <= vaultBaseCapB && energyInitial <= energyBaseCap);
        require(costUnitCalamityMin <= costUnitCalamityMax);
        require(batchMaxItems >= 1 && batchMaxItems <= 20);
        require(reenlistPrepRatio <= 1 && recycleRefundCap <= 1 && mutationTotalCap <= 0.5);
        require(templateFinalizeMult >= 1 && mutationBatchSize > 0);
        require(hatchNormal > 0 && hatchEvolved > 0 && hatchHyper > 0 && hatchCalamity > 0);
        require(maxCommandsPerTick > 0 && maxPathOpsPerTick > 0 && ruleEvalIntervalTicks > 0);
        require(inboundCapacity > 0 && outboundCapacity > 0 && mindInboxCapacity > 0);
    }

    private static void nonNegative(double... numbers) {
        for (double value : numbers) require(Double.isFinite(value) && value >= 0);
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

    /** Full snapshots only. Reject extra fields, omitted prices and Gson's scalar coercions. */
    public static GovernanceSnapshot fromJson(JsonObject json) {
        require(json != null);
        try {
            GovernanceSnapshot snapshot = GSON.fromJson(json, GovernanceSnapshot.class);
            require(snapshot != null && json.equals(snapshot.toJson()));
            return snapshot;
        } catch (RuntimeException invalidConfiguration) {
            throw Protocol.invalid();
        }
    }
}
