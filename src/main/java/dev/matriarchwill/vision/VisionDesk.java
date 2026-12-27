package dev.matriarchwill.vision;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.matriarchwill.api.VisionService;
import dev.matriarchwill.config.GovernanceSnapshot;
import dev.matriarchwill.core.Envelope.ReignScopes;
import dev.matriarchwill.core.RendererMode;
import dev.matriarchwill.registry.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import static dev.matriarchwill.core.Protocol.*;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Reign-scoped catalogue. Only the server consumes completions or issues private tokens. */
public final class VisionDesk implements VisionService, AutoCloseable {
    public static final int WIDTH = 640, HEIGHT = 360;
    private static final int MAX_BYTES = 2_000_000;
    public record Eye(int entityId, String dimension, UUID incarnation) {
        public Eye { Objects.requireNonNull(dimension); Objects.requireNonNull(incarnation); }
    }
    public record Job(String imageId, Eye eye, Path output, long submitted) {}
    public interface Renderer {
        boolean available();
        boolean submit(Job job);
        Optional<Boolean> poll(Job job);
        void cancel(Job job);
    }
    static final class Frame {
        final Job job;
        final String ref;
        final Renderer renderer;
        long captured = -1, expires;
        boolean read;

        Frame(Job job, String ref, Renderer renderer, long expires) {
            this.job = job;
            this.ref = ref;
            this.renderer = renderer;
            this.expires = expires;
        }
    }

    final ReignScopes scopes;
    private final ToolRegistry registry;
    private final GovernanceProvider governance;
    private final Function<String, Optional<Eye>> authorizedEye;
    private final Renderer local, external;
    private final Path spool, images;
    private final long lifetime;
    private final BooleanSupplier multimodal;
    private final Map<String, Frame> frames = new LinkedHashMap<>();
    private boolean closed;

    /** root is the world's matriarchwill directory. eye must recheck EYE_VIEW, identity and loaded state. */
    public VisionDesk(ReignScopes scopes, ToolRegistry registry, GovernanceProvider governance,
                      Function<String, Optional<Eye>> eye, Renderer local, Renderer external,
                      Path root, long lifetime, BooleanSupplier multimodal) {
        require(lifetime > 0);
        this.scopes = scopes;
        this.registry = registry;
        this.governance = governance;
        this.authorizedEye = eye;
        this.local = local;
        this.external = external;
        this.lifetime = lifetime;
        this.multimodal = multimodal;
        Path session = root.resolve(scopes.sessionEpoch());
        this.spool = session.resolve("rendering").resolve(scopes.queenEpoch());
        this.images = session.resolve("images");
    }

    @Override public List<QueenToolHandler> handlers() { return VisionToolHandlers.create(this, registry); }

    private Renderer provider(GovernanceSnapshot gov) {
        if (closed) return null;
        RendererMode mode = gov.rendererMode();
        if ((mode == RendererMode.AUTO || mode == RendererMode.LOCAL_CLIENT)
                && local != null && local.available()) return local;
        if ((mode == RendererMode.AUTO || mode == RendererMode.EXTERNAL)
                && external != null && external.available()) return external;
        return null;
    }
    @Override public boolean rendererAvailable() { return provider(governance.current()) != null; }
    public String rendererStatus() {
        Renderer current = provider(governance.current());
        return current == null ? "unavailable" : current == local ? "local_client" : "external";
    }
    public boolean canReplay(String image, long now, boolean delivered) {
        var f = frames.get(image);
        if (f == null || now >= f.expires || !authorized(f) || provider(governance.current()) != f.renderer) return false;
        if (!delivered) return true;
        if (!f.read || readable(image, now) != f) return false;
        var bytes = png(f.job.output());
        return bytes != null && Arrays.equals(bytes, png(images.resolve(image + ".png")));
    }
    public List<JsonObject> catalog(long now) {
        var gov = governance.current();
        return frames.values().stream().filter(f -> f.captured >= 0 && now < f.expires && authorized(f))
                .map(f -> metadata(f,gov)).toList();
    }
    boolean available(GovernanceSnapshot gov) { return provider(gov) != null; }
    boolean canCapture(String ref) { return !closed && authorizedEye.apply(id(ref)).isPresent(); }

    @Override public Optional<String> requestCapture(String ref, long now) {
        return request(ref, now, governance.current());
    }

    Optional<String> request(String ref, long now, GovernanceSnapshot gov) {
        Renderer renderer = provider(gov);
        if (renderer == null || frames.size() >= 128 || now > Long.MAX_VALUE - 200) return Optional.empty();
        Eye eye = authorizedEye.apply(id(ref)).orElse(null);
        if (eye == null) return Optional.empty();
        String image = "i" + UUID.randomUUID().toString().replace("-", "").substring(0, 24);
        try {
            Files.createDirectories(spool);
            if (!Files.isDirectory(spool, NOFOLLOW_LINKS)) return Optional.empty();
            Job job = new Job(image, eye, spool.resolve(image + ".png"), now);
            if (!renderer.submit(job)) return Optional.empty();
            frames.put(image, new Frame(job, ref, renderer, now + 200));
            return Optional.of(image);
        } catch (IOException | RuntimeException unavailable) { return Optional.empty(); }
    }

    /** END revalidates authority without polling a renderer a second time. */
    public void revokeInvalid(long now) {
        for (Frame frame : List.copyOf(frames.values()))
            if (now >= frame.expires || !authorized(frame)) discard(frame);
    }

    /** Pump once per tick on the server, after refreshing permissions. */
    public void tick(long now) {
        Renderer current = provider(governance.current());
        for (Frame frame : List.copyOf(frames.values())) {
            if (now >= frame.expires || !authorized(frame)) {
                discard(frame);
            } else if (frame.captured < 0) {
                if (current != frame.renderer) discard(frame);
                else current.poll(frame.job).ifPresent(ok -> completeCapture(frame.job.imageId(), ok, now));
            }
        }
    }

    private boolean authorized(Frame f) {
        return !closed && authorizedEye.apply(f.ref).filter(f.job.eye()::equals).isPresent();
    }

    @Override public void completeCapture(String imageId, boolean success, long capturedTick) {
        Frame f = frames.get(imageId);
        if (f == null || f.captured >= 0) return;
        if (!success || capturedTick < f.job.submitted() || capturedTick >= f.expires
                || capturedTick > Long.MAX_VALUE - lifetime || !authorized(f)
                || provider(governance.current()) != f.renderer || png(f.job.output()) == null) {
            discard(f);
            return;
        }
        f.captured = capturedTick;
        f.expires = capturedTick + lifetime;
    }

    /** Validate dimension before allocating a raster. Never accept arbitrary file types or follow a leaf symlink. */
    private static byte[] png(Path file) {
        try {
            if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || Files.size(file) > MAX_BYTES) return null;
            byte[] bytes;
            try (InputStream stream = Files.newInputStream(file, NOFOLLOW_LINKS)) {
                bytes = stream.readNBytes(MAX_BYTES + 1);
            }
            if (bytes.length > MAX_BYTES || bytes.length < 45) return null;
            var header = java.nio.ByteBuffer.wrap(bytes);
            if (header.getLong() != 0x89504e470d0a1a0aL || header.getInt() != 13 || header.getInt() != 0x49484452
                    || header.getInt() != WIDTH || header.getInt() != HEIGHT) return null;
            var crc = new java.util.zip.CRC32();
            header.position(8);
            boolean end = false;
            while (header.remaining() >= 12 && !end) {
                int size = header.getInt();
                if (size < 0 || size > header.remaining() - 8) return null;
                crc.reset();
                crc.update(bytes, header.position(), size + 4);
                int type = header.getInt();
                header.position(header.position() + size);
                if ((int) crc.getValue() != header.getInt()) return null;
                end = type == 0x49454e44 && size == 0;
            }
            if (!end || header.hasRemaining()) return null;
            try (var stream = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
                var reader = ImageIO.getImageReadersByFormatName("PNG").next();
                try {
                    reader.setInput(stream, true, true);
                    return reader.read(0) == null ? null : bytes;
                } finally { reader.dispose(); }
            }
        } catch (IOException | RuntimeException invalid) { return null; }
    }

    Frame readable(String image, long now) {
        Frame f = frames.get(image);
        return f != null && f.captured >= 0 && f.captured <= now && now < f.expires
                && multimodal.getAsBoolean() && authorized(f) ? f : null;
    }

    JsonObject metadata(Frame f, GovernanceSnapshot gov) {
        JsonObject row = new JsonObject();
        row.addProperty("image_id", f.job.imageId());
        row.addProperty("unit_ref", f.ref);
        if (f.captured >= 0) row.addProperty("captured_tick", encodeTick(f.captured));
        row.addProperty("expires_tick", encodeTick(f.expires));
        row.addProperty("price_e", encodeFixed(f.read ? 0 : GovernanceSnapshot.toFixed(gov.costReadImageFirstE())));
        row.addProperty("read", f.read);
        return row;
    }

    JsonObject receipt(String image, GovernanceSnapshot gov) { return metadata(frames.get(image), gov); }

    JsonObject list(JsonObject args, long now, GovernanceSnapshot gov) {
        long offset = args.has("cursor") ? decodeLong(string(args, "cursor")) : 0;
        int limit = args.has("limit") ? integer(args, "limit") : 30;
        require(limit >= 1 && limit <= 30);
        JsonObject out = new JsonObject();
        JsonArray rows = new JsonArray();
        int index = 0;
        for (Frame f : frames.values()) {
            if (f.captured < 0 || f.captured > now || now >= f.expires || !authorized(f) || index++ < offset) continue;
            if (rows.size() == limit) {
                out.addProperty("next_cursor", Long.toString(offset + limit));
                break;
            }
            rows.add(metadata(f, gov));
        }
        out.add("images", rows);
        return out;
    }

    JsonObject deliver(Frame f) {
        byte[] bytes = png(f.job.output());
        if (bytes == null) return null;
        String image = f.job.imageId();
        Path dest = images.resolve(image + ".png");
        try {
            Files.createDirectories(images);
            if (!Files.isDirectory(images, NOFOLLOW_LINKS)) return null;
            if (!f.read) {
                Path tmp = images.resolve(image + ".part");
                Files.createFile(tmp);
                try {
                    Files.write(tmp, bytes, StandardOpenOption.WRITE, NOFOLLOW_LINKS);
                    Files.move(tmp, dest);
                } finally { cleanup(tmp); }
            } else if (!Arrays.equals(bytes, png(dest))) return null;
        } catch (IOException | RuntimeException failure) { return null; }
        JsonObject out = new JsonObject();
        out.addProperty("image_id", image);
        out.addProperty("mime", "image/png");
        out.addProperty("image_path_token", image);
        out.addProperty("captured_tick", encodeTick(f.captured));
        out.addProperty("width", WIDTH);
        out.addProperty("height", HEIGHT);
        f.read = true;
        return out;
    }

    private void discard(Frame f) {
        frames.remove(f.job.imageId());
        f.renderer.cancel(f.job);
        cleanup(f.job.output());
        if (f.read) cleanup(images.resolve(f.job.imageId() + ".png"));
    }

    static void cleanup(Path file) {
        try {
            if (Files.isRegularFile(file, NOFOLLOW_LINKS)) Files.deleteIfExists(file);
        } catch (IOException ignored) { /* scope revoked regardless */ }
    }

    @Override public void close() {
        closed = true;
        List.copyOf(frames.values()).forEach(this::discard);
    }
}
