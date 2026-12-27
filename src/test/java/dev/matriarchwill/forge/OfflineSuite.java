package dev.matriarchwill.forge;

/** Standalone assertion entry points. No game client, server, launcher or external model. */
public final class OfflineSuite {
    private OfflineSuite() {}
    public static void main(String[] args) throws Exception {
        if (!OfflineSuite.class.desiredAssertionStatus()) throw new IllegalStateException("Enable Java assertions");
        dev.matriarchwill.core.LaneACoreTest.main(args);
        dev.matriarchwill.core.Wave4CoreTest.main(args);
        LaneAForgeTest.main(args);
        dev.matriarchwill.config.GovernanceLimitsTest.main(args);
        dev.matriarchwill.economy.QueenLedgerTest.main(args);
        dev.matriarchwill.economy.CradleEconomyTest.main(args);
        dev.matriarchwill.mind.MindNetworkTest.main(args);
        dev.matriarchwill.mind.SupplyNetworkTest.main(args);
        dev.matriarchwill.mind.ShipmentTest.main(args);
        dev.matriarchwill.hatch.ProductionTest.main(args);
        dev.matriarchwill.natural.ProtoIncomeTest.main(args);
        dev.matriarchwill.perception.PerceptionTest.main(args);
        dev.matriarchwill.perception.PerceptionBridgeTest.main(args);
        dev.matriarchwill.vision.VisionTest.main(args);
        dev.matriarchwill.compat.CompatTest.main(args);
        dev.matriarchwill.tactics.LegionTest.main(args);
        dev.matriarchwill.tactics.WaypointTest.main(args);
        dev.matriarchwill.fire.BombardmentTest.main(args);
        dev.matriarchwill.behavior.BehaviorTest.main(args);
        dev.matriarchwill.evolution.EvolutionTest.main(args);
        dev.matriarchwill.spore.SporeLaneTest.main(args);
        dev.matriarchwill.feedback.FeedbackTest.main(args);
        dev.matriarchwill.feedback.ForgeLedgerTest.main(args);
        LaneIAssemblyTest.main(args);
        Wave4AssemblyTest.main(args);
        Wave4DAssemblyTest.main(args);
        LaneISlotsTest.main(args);
        LaneISupplyTest.main(args);
        LaneIForgeTest.main(args);
        System.out.println("OfflineSuite PASS 29 assertion entry points plus separate Wave0ContractTest");
    }
}
