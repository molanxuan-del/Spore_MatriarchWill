package dev.matriarchwill.vision;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.*;
import java.util.Optional;
import java.util.function.LongSupplier;
import static dev.matriarchwill.core.Protocol.encodeTick;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Trusted external renderer. Publish the finished PNG by rename, never write into the private image directory. */
public final class ExternalRendererBridge implements VisionDesk.Renderer {
    private final Path dir;
    private final LongSupplier millis;
    private final long timeout;

    public ExternalRendererBridge(Path root, LongSupplier millis, long timeoutMillis) {
        dir = root.resolve("renderer_bridge");
        this.millis = millis;
        timeout = timeoutMillis;
    }

    @Override public boolean available() {
        try {
            Path beat = dir.resolve("heartbeat");
            if (!Files.isDirectory(dir, NOFOLLOW_LINKS) || !Files.isRegularFile(beat, NOFOLLOW_LINKS)) return false;
            long age = millis.getAsLong() - Files.getLastModifiedTime(beat, NOFOLLOW_LINKS).toMillis();
            return age >= 0 && age < timeout;
        } catch (IOException | RuntimeException missing) { return false; }
    }

    @Override public boolean submit(VisionDesk.Job job) {
        if (!available()) return false;
        JsonObject data = new JsonObject();
        data.addProperty("image_id", job.imageId());
        data.addProperty("entity_id", job.eye().entityId());
        data.addProperty("dimension", job.eye().dimension());
        data.addProperty("submitted_tick", encodeTick(job.submitted()));
        data.addProperty("width", VisionDesk.WIDTH);
        data.addProperty("height", VisionDesk.HEIGHT);
        Path tmp = dir.resolve(job.imageId() + ".tmp");
        try {
            Files.writeString(tmp, data.toString(), StandardOpenOption.CREATE_NEW);
            Files.move(tmp, dir.resolve(job.imageId() + ".json"));
            return true;
        } catch (IOException failure) { return false; }
    }

    @Override public Optional<Boolean> poll(VisionDesk.Job job) {
        if (!available()) return Optional.of(false);
        Path result = dir.resolve(job.imageId() + ".png");
        if (!Files.exists(result, NOFOLLOW_LINKS)) return Optional.empty();
        if (!Files.isRegularFile(result, NOFOLLOW_LINKS)) return Optional.of(false);
        try {
            Files.move(result, job.output());
            VisionDesk.cleanup(dir.resolve(job.imageId() + ".json"));
            return Optional.of(true);
        } catch (IOException failed) { return Optional.of(false); }
    }

    @Override public void cancel(VisionDesk.Job job) {
        if (!Files.isDirectory(dir, NOFOLLOW_LINKS)) return;
        VisionDesk.cleanup(dir.resolve(job.imageId() + ".json"));
        VisionDesk.cleanup(dir.resolve(job.imageId() + ".png"));
    }
}
