package dev.matriarchwill.vision;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.matriarchwill.api.VisionService;
import dev.matriarchwill.config.GovernanceSnapshot;
import dev.matriarchwill.core.Envelope.ReignScopes;
import dev.matriarchwill.core.Envelope.ToolRequest;
import dev.matriarchwill.core.RendererMode;
import dev.matriarchwill.registry.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.function.Consumer;
import java.util.function.Supplier;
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
    public record Job(String imageId, Eye eye, Path output, long submitted, AtomicLong capture) {
        public Job(String imageId, Eye eye, Path output, long submitted) {
            this(imageId, eye, output, submitted, new AtomicLong(-1));
        }
        /** Renderer stamps the physical frame before publishing success. */
        public boolean markCaptured(long tick) { return tick >= submitted && capture.compareAndSet(-1, tick); }
    }
    private record Capture(long tick, String digest) {}
    private record Check(String request, CompletableFuture<Boolean> valid) {}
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
        volatile boolean revoked, published;
        CompletableFuture<Capture> pending;
        Check check;
        long readyAt = -1;
        String digest;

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
    private final ExecutorService io = Executors.newSingleThreadExecutor(task -> {
        Thread worker = new Thread(task, "mw-vision-io");
        worker.setDaemon(true);
        return worker;
    });
    private boolean externalOnline;
    private CompletableFuture<Boolean> heartbeat;
    private Consumer<String> observed;

    public void onCaptured(Consumer<String> callback) { observed = Objects.requireNonNull(callback); }

    private <T> CompletableFuture<T> async(Supplier<T> task, T failed) {
        return CompletableFuture.supplyAsync(task, io).exceptionally(error -> failed);
    }
    private void refreshHeartbeat() {
        if (external == null || closed) return;
        if (heartbeat != null) {
            if (!heartbeat.isDone()) return;
            externalOnline = heartbeat.getNow(false);
        }
        heartbeat = async(external::available, false);
    }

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
        refreshHeartbeat();
    }

    @Override public List<QueenToolHandler> handlers() { return VisionToolHandlers.create(this, registry); }

    private Renderer provider(GovernanceSnapshot gov) {
        if (closed) return null;
        RendererMode mode = gov.rendererMode();
        if ((mode == RendererMode.AUTO || mode == RendererMode.LOCAL_CLIENT)
                && local != null && local.available()) return local;
        if ((mode == RendererMode.AUTO || mode == RendererMode.EXTERNAL)
                && external != null && externalOnline) return external;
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
        boolean valid = f.read && readable(image, now) == f && f.readyAt == now && f.check != null
                && f.check.valid.getNow(false);
        if (valid) f.check = null;
        return valid;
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
        Job job = new Job(image, eye, spool.resolve(image + ".png"), now);
        Frame frame = new Frame(job, ref, renderer, now + 200);
        frames.put(image, frame);
        frame.pending = async(() -> {
            try {
                Files.createDirectories(spool);
                if (!Files.isDirectory(spool, NOFOLLOW_LINKS) || frame.revoked || !renderer.submit(job))
                    return FAILED;
                return null;
            } catch (IOException unavailable) { return FAILED; }
        }, FAILED);
        return Optional.of(image);
    }

    private static final Capture FAILED = new Capture(-1, null);
    private static Capture verify(Job job, long stamp) {
        if (stamp < job.submitted() || stamp >= job.submitted() + 200) return FAILED;
        byte[] bytes = png(job.output());
        return bytes == null ? FAILED : new Capture(stamp, digest(bytes));
    }
    private static String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException unavailable) { throw new IllegalStateException(unavailable); }
    }

    /** END revalidates authority without polling a renderer a second time. */
    public void revokeInvalid(long now) {
        for (Frame frame : List.copyOf(frames.values()))
            if (now >= frame.expires || !authorized(frame)) discard(frame);
    }

    /** Pump once per tick on the server, after refreshing permissions. */
    public void tick(long now) {
        refreshHeartbeat();
        Renderer current = provider(governance.current());
        for (Frame frame : List.copyOf(frames.values())) {
            if (now >= frame.expires || !authorized(frame)) {
                discard(frame);
            } else if (frame.captured >= 0 && !frame.read && frame.readyAt >= 0 && frame.readyAt < now
                    && frame.published && frame.check != null && frame.check.valid.isDone()) {
                // Admission or payment failed. Withdraw the unused private copy before another preflight.
                frame.check = null;
                frame.published = false;
                io.execute(() -> cleanup(images.resolve(frame.job.imageId() + ".png")));
            } else if (frame.captured < 0) {
                if (current != frame.renderer) { discard(frame); continue; }
                if (!frame.pending.isDone()) continue;
                Capture capture = frame.pending.getNow(FAILED);
                if (capture == null) {
                    frame.pending = async(() -> {
                        if (frame.revoked) return FAILED;
                        var done = current.poll(frame.job);
                        if (done.isEmpty()) return null;
                        return done.get() ? verify(frame.job, frame.job.capture().get()) : FAILED;
                    }, FAILED);
                } else if (capture.digest == null || capture.tick > now || capture.tick > Long.MAX_VALUE - lifetime
                        || now >= capture.tick + lifetime) {
                    discard(frame);
                } else {
                    frame.captured = capture.tick;
                    frame.digest = capture.digest;
                    frame.expires = capture.tick + lifetime;
                    if (observed!=null) observed.accept(frame.ref);
                }
            }
        }
    }

    private boolean authorized(Frame f) {
        return !closed && authorizedEye.apply(f.ref).filter(f.job.eye()::equals).isPresent();
    }

    @Override public void completeCapture(String imageId, boolean success, long capturedTick) {
        Frame f = frames.get(imageId);
        if (f == null || f.captured >= 0) return;
        if (!success || !authorized(f) || provider(governance.current()) != f.renderer) {
            discard(f);
            return;
        }
        f.pending = async(() -> verify(f.job, capturedTick), FAILED);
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

    /** For FileBridge.inbound.peek(). Malformed and stale requests follow normal rejection. */
    @Override public boolean prepareRead(ToolRequest request, long now) {
        if (request == null || !"read_image".equals(request.op()) || !scopes.sessionEpoch().equals(request.sessionEpoch())
                || now >= request.expiresTick() || request.startTick() != null
                && (now < request.startTick() || now >= request.endTick())) return true;
        String image;
        try { image = id(request.args(), "image_id"); }
        catch (IllegalArgumentException malformed) { return true; }
        return prepareRead(image, request.requestId(), now);
    }

    /** Call before admission. False means defer the same request without reserving or settling anything.
     * True means the normal quote path can now accept or reject it on this tick. */
    public boolean prepareRead(String image, String requestId, long now) {
        Frame f = readable(image, now);
        if (f == null || provider(governance.current()) != f.renderer) return true;
        if (f.check != null && f.check.request.equals(requestId) && (f.readyAt < 0 || f.readyAt == now)) {
            if (!f.check.valid.isDone()) return false;
            f.readyAt = now;
            return true;
        }
        if (f.check != null && !f.check.valid.isDone()) return false;
        f.readyAt = -1;
        f.check = new Check(requestId, async(() -> preflight(f), false));
        return false;
    }

    private boolean preflight(Frame f) {
        if (f.revoked) return false;
        byte[] bytes = png(f.job.output());
        if (bytes == null || !f.digest.equals(digest(bytes))) return false;
        String image = f.job.imageId();
        Path dest = images.resolve(image + ".png");
        try {
            if (!f.published) {
                Files.createDirectories(images);
                if (!Files.isDirectory(images, NOFOLLOW_LINKS)) return false;
                Path tmp = images.resolve(image + ".part");
                Files.createFile(tmp);
                try {
                    Files.write(tmp, bytes, StandardOpenOption.WRITE, NOFOLLOW_LINKS);
                    if (f.revoked) return false;
                    Files.move(tmp, dest);
                    f.published = true;
                } finally { cleanup(tmp); }
            }
            return !f.revoked && Files.isDirectory(images, NOFOLLOW_LINKS) && Arrays.equals(bytes, png(dest));
        } catch (IOException | RuntimeException failure) { return false; }
    }

    boolean ready(Frame f, String requestId, long now) {
        return f != null && f.renderer == provider(governance.current()) && f.check != null
                && f.check.request.equals(requestId) && f.readyAt == now && f.check.valid.getNow(false);
    }
    JsonObject deliver(Frame f, String requestId, long now) {
        if (!ready(f, requestId, now) || !authorized(f)) return null;
        String image = f.job.imageId();
        JsonObject out = new JsonObject();
        out.addProperty("image_id", image);
        out.addProperty("mime", "image/png");
        out.addProperty("image_path_token", image);
        out.addProperty("captured_tick", encodeTick(f.captured));
        out.addProperty("width", WIDTH);
        out.addProperty("height", HEIGHT);
        out.addProperty("sha256", f.digest);
        out.addProperty("expires_tick", encodeTick(f.expires));
        f.check = null;
        f.read = true;
        return out;
    }

    private void discard(Frame f) {
        frames.remove(f.job.imageId());
        f.revoked = true;
        io.execute(() -> {
            try { f.renderer.cancel(f.job); }
            finally {
                cleanup(f.job.output());
                if (f.published) cleanup(images.resolve(f.job.imageId() + ".png"));
            }
        });
    }

    static void cleanup(Path file) {
        try {
            if (Files.isRegularFile(file, NOFOLLOW_LINKS)) Files.deleteIfExists(file);
        } catch (IOException ignored) { /* scope revoked regardless */ }
    }

    @Override public void close() {
        closed = true;
        List.copyOf(frames.values()).forEach(this::discard);
        io.shutdown();
    }
}
