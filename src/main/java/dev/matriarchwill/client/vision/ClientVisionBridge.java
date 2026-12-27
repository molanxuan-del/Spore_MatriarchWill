package dev.matriarchwill.client.vision;

import dev.matriarchwill.vision.VisionDesk;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.Minecraft;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;

/** Installed by the physical client gate. Neither this queue nor the render thread holds a server entity. */
public final class ClientVisionBridge implements VisionDesk.Renderer {
    private static final ClientVisionBridge INSTANCE = new ClientVisionBridge();
    private final ArrayBlockingQueue<VisionDesk.Job> queue = new ArrayBlockingQueue<>(4);
    private final ConcurrentHashMap<String, Optional<Boolean>> results = new ConcurrentHashMap<>();
    private final EyeOffscreenRenderer renderer = new EyeOffscreenRenderer();
    private volatile long heartbeat;
    private long previousFrame;
    private static boolean installed;

    private ClientVisionBridge() {}

    public static synchronized ClientVisionBridge installClient() {
        if (!installed) {
            MinecraftForge.EVENT_BUS.addListener(INSTANCE::frame);
            installed = true;
        }
        return INSTANCE;
    }

    @Override public boolean available() {
        long beat = heartbeat;
        return beat != 0 && System.nanoTime() - beat < 3_000_000_000L;
    }

    @Override public boolean submit(VisionDesk.Job job) {
        if (!available()) return false;
        results.put(job.imageId(), Optional.empty());
        if (queue.offer(job)) return true;
        results.remove(job.imageId());
        return false;
    }

    @Override public Optional<Boolean> poll(VisionDesk.Job job) {
        var result = results.get(job.imageId());
        if (result == null) return Optional.of(false);
        if (result.isPresent()) results.remove(job.imageId());
        return result;
    }

    @Override public void cancel(VisionDesk.Job job) {
        queue.remove(job);
        results.remove(job.imageId());
    }

    private void frame(TickEvent.RenderTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        Minecraft mc = Minecraft.getInstance();
        long now = System.nanoTime();
        if (!mc.hasSingleplayerServer() || mc.level == null || Minecraft.useShaderTransparency()) {
            heartbeat = 0;
            return;
        }
        heartbeat = now;
        if (previousFrame != 0 && now - previousFrame < 1_000_000_000L) return;
        var job = queue.poll();
        if (job == null || !results.containsKey(job.imageId())) return;
        previousFrame = now;
        boolean ok;
        try {
            ok = renderer.render(job,event.renderTickTime) && mc.level!=null && job.markCaptured(mc.level.getGameTime());
        }
        catch (IOException | RuntimeException | LinkageError failure) { ok = false; }
        if (results.replace(job.imageId(), Optional.of(ok)) == null) {
            try { Files.deleteIfExists(job.output()); } catch (IOException ignored) { /* revoked */ }
        }
    }
}
