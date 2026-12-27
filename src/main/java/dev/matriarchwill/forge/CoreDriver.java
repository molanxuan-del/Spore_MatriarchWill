package dev.matriarchwill.forge;

import dev.matriarchwill.core.*;
import java.io.IOException;
import java.nio.file.Path;
import java.util.*;

/** Offline file-bridge host. Only the game boundary is simulated by DriverWorld. */
public final class CoreDriver implements AutoCloseable {
    private QueenCore core;
    private QueenAssembly assembly;
    private final FileBridge bridge;
    private final String hash;
    private final boolean inherit;
    private long tick;

    public CoreDriver(Path world, boolean waiting, boolean inherit) throws IOException {
        this.inherit = inherit;
        hash = Wire.digest(Wire.manifest());
        var host = new DriverWorld(world);
        assembly = new QueenAssembly(host,new IdempotencyLedger(),Map.of());
        core = assembly.core;
        var settings = host.config.current();
        bridge = new FileBridge(world,settings.inboundCapacity(),settings.outboundCapacity());
        if (!waiting) birth();
    }

    /** Alternative host with externally managed services and renderer. */
    public CoreDriver(Path world, QueenCore core, String manifestHash, boolean inherit) {
        this.core = core;
        this.hash = manifestHash;
        this.inherit = inherit;
        bridge = new FileBridge(world);
    }

    private void refresh() {
        if (assembly != null) {
            assembly = assembly.current();
            core = assembly.core;
        }
    }

    QueenAssembly assembly() { return Objects.requireNonNull(assembly); }
    public QueenCore core() { return core; }
    public long tick() { return tick; }

    public void birth() {
        var auth = core.auth();
        if (!auth.claim(UUID.randomUUID(), "minecraft:overworld", inherit)) throw new IllegalStateException("Owner exists");
        refresh();
        core.overview().reign(auth.scopes().queenEpoch());
    }

    public void death() {
        var auth = core.auth();
        var prior = auth.scopes();
        if (auth.owner() != null && auth.death(auth.owner())) core.revoke(prior, tick);
        refresh();
    }

    public void step() { step(null); }
    public void step(String renderer) {
        refresh();
        core.start(++tick);
        bridge.drainStart(core);
        var brief = core.end();
        if (assembly != null) renderer = assembly.active() ? assembly.vision.rendererStatus() : "unavailable";
        else if (renderer == null) renderer = "unavailable";
        bridge.flushEnd(Wire.view(core, tick, renderer, hash, brief));
    }

    @Override public void close() {
        bridge.close();
        if (assembly != null) assembly.close();
    }

    public static void main(String[] args) throws Exception {
        Path world = null;
        boolean waiting = false, inherit = false;
        long ticks = Long.MAX_VALUE, delay = 50, birth = -1, death = -1, rebirth = -1, unlink = Long.MAX_VALUE;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--world" -> world = Path.of(args[++i]);
                case "--ticks" -> ticks = Protocol.decodeLong(args[++i]);
                case "--tick-ms" -> delay = Protocol.decodeLong(args[++i]);
                case "--waiting" -> waiting = true;
                case "--inherit" -> inherit = true;
                case "--birth-tick" -> { waiting = true; birth = Protocol.decodeLong(args[++i]); }
                case "--unlink-tick" -> unlink = Protocol.decodeLong(args[++i]);
                case "--death-tick" -> death = Protocol.decodeLong(args[++i]);
                case "--rebirth-tick" -> rebirth = Protocol.decodeLong(args[++i]);
                default -> {
                    if (args[i].startsWith("-") || world != null) throw Protocol.invalid();
                    world = Path.of(args[i]);
                }
            }
        }
        if (world == null) throw new IllegalArgumentException("CoreDriver --world <temporary-world> [--ticks N]");
        try (var driver = new CoreDriver(world, waiting, inherit)) {
            ((DriverWorld)driver.assembly.world).unlinkTick = unlink;
            long failedSince = 0;
            while (driver.tick < ticks) {
                long now = driver.tick + 1;
                if (now == death) driver.death();
                if (now == birth || now == rebirth) driver.birth();
                driver.step();
                if (!driver.bridge.faulted()) failedSince = 0;
                else if (failedSince == 0) failedSince = System.nanoTime();
                else if (System.nanoTime() - failedSince >= 3_000_000_000L)
                    throw new IOException("Persistent bridge I/O failure");
                Thread.sleep(delay);
            }
        }
    }
}
