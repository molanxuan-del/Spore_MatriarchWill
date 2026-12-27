package dev.matriarchwill.vision;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.*;
import java.util.Optional;
import java.util.function.LongSupplier;
import static dev.matriarchwill.core.Protocol.*;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Trusted external renderer. Publish the finished PNG by rename, never write into the private image directory. */
public final class ExternalRendererBridge implements VisionDesk.Renderer {
    private final Path dir;
    private final LongSupplier millis;
    private final long timeout;
    private volatile long externalExpiresAtMs = Long.MIN_VALUE;

    public ExternalRendererBridge(Path root, LongSupplier millis, long timeoutMillis) {
        dir = root.resolve("renderer_bridge");
        this.millis = millis;
        require(timeoutMillis>0);
        timeout = timeoutMillis;
    }

    @Override public boolean available() {
        long expires = Long.MIN_VALUE;
        try {
            Path beat = dir.resolve("heartbeat");
            if (!Files.isDirectory(dir, NOFOLLOW_LINKS) || !Files.isRegularFile(beat, NOFOLLOW_LINKS)) return false;
            long modified = Files.getLastModifiedTime(beat, NOFOLLOW_LINKS).toMillis();
            long age = Math.subtractExact(millis.getAsLong(), modified);
            if (age < 0 || age >= timeout) return false;
            expires = Math.addExact(modified, timeout);
            return true;
        } catch (IOException | RuntimeException missing) { return false; }
        finally { externalExpiresAtMs = expires; }
    }

    /** Main-thread probe. No file access and no extension by a late I/O completion. */
    boolean current() {
        long expires = externalExpiresAtMs;
        if (expires == Long.MIN_VALUE) return false;
        long now = millis.getAsLong();
        return now < expires && now >= expires-timeout;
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
        Path stamp = dir.resolve(job.imageId() + ".capture.json");
        if (!Files.isRegularFile(stamp, NOFOLLOW_LINKS)) return Optional.of(false);
        try (var stream = Files.newInputStream(stamp, NOFOLLOW_LINKS)) {
            byte[] bytes = stream.readNBytes(513);
            if (bytes.length > 512) return Optional.of(false);
            var meta = com.google.gson.JsonParser.parseString(new String(bytes, java.nio.charset.StandardCharsets.UTF_8))
                    .getAsJsonObject();
            only(meta, "captured_tick");
            if (!job.markCaptured(tick(meta,"captured_tick"))) return Optional.of(false);
            Files.move(result, job.output());
        } catch (IOException | RuntimeException failed) { return Optional.of(false); }
        VisionDesk.cleanup(dir.resolve(job.imageId() + ".json"));
        VisionDesk.cleanup(stamp);
        return Optional.of(true);
    }

    @Override public void cancel(VisionDesk.Job job) {
        if (!Files.isDirectory(dir, NOFOLLOW_LINKS)) return;
        VisionDesk.cleanup(dir.resolve(job.imageId() + ".json"));
        VisionDesk.cleanup(dir.resolve(job.imageId() + ".png"));
        VisionDesk.cleanup(dir.resolve(job.imageId() + ".capture.json"));
        VisionDesk.cleanup(dir.resolve(job.imageId() + ".tmp"));
    }
}
