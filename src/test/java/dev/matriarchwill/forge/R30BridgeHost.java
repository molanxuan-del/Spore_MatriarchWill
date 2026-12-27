package dev.matriarchwill.forge;

import dev.matriarchwill.core.IdempotencyLedger;
import java.nio.file.*;
import java.util.Map;
import java.util.UUID;

/** Offline host. Only next-inbox admission is gated, never the clock, I/O worker, START or END. */
public final class R30BridgeHost {
    private R30BridgeHost() {}

    private static boolean staged(Path spool) throws java.io.IOException {
        if (!Files.isDirectory(spool)) return false;
        try (var parts=Files.newDirectoryStream(spool,"read-*.part")) {
            return parts.iterator().hasNext();
        }
    }

    public static void main(String[] args) throws Exception {
        Path root=Path.of(args[0]);
        long ms=Long.parseLong(args[1]);
        if (ms!=50 && ms!=100) throw new IllegalArgumentException("tick interval");
        var world=new DriverWorld(root);
        if (!world.auth.claim(UUID.randomUUID(),"minecraft:overworld",false)) throw new IllegalStateException("owner");
        String hash=Wire.digest(Wire.manifest());
        try (var assembly=new QueenAssembly(world,new IdempotencyLedger(),Map.of());
             var bridge=new FileBridge(root)) {
            var core=assembly.core;
            core.overview().reign(assembly.scope.queenEpoch());
            Path spool=root.resolve("matriarchwill").resolve(assembly.scope.sessionEpoch())
                    .resolve("rendering").resolve(assembly.scope.queenEpoch());
            for (long tick=1;tick<=500;tick++) {
                if (Files.exists(root.resolve("stop"))) return;
                boolean held=Files.exists(root.resolve("hold")) && staged(spool);
                if (!held && Files.exists(root.resolve("unlink"))) world.unlinkTick=tick;
                core.start(tick);
                if (!held) bridge.drainStart(core);
                var brief=core.end();
                bridge.flushEnd(Wire.view(core,tick,assembly.vision.rendererStatus(),hash,brief));
                Thread.sleep(ms);
            }
            throw new AssertionError("R30 fixture did not finish");
        }
    }
}
