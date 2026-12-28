package dev.matriarchwill.forge;

import dev.matriarchwill.core.Protocol;
import dev.matriarchwill.core.Envelope.ToolResult;
import dev.matriarchwill.core.QueenCore;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.AtomicReference;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.*;

/** One I/O owner per world. Only immutable queue entries cross the thread boundary. */
public final class FileBridge implements AutoCloseable {
    private final Path root;
    private final ArrayBlockingQueue<Wire.Input> inbound;
    private final ArrayBlockingQueue<Wire.Output> outbound;
    private final AtomicReference<Wire.View> latest = new AtomicReference<>();
    private final List<ToolResult> staged = new ArrayList<>();
    private final Thread io;
    private final ReceiptRetention retention;
    private volatile boolean running = true;
    private volatile boolean fault;

    public FileBridge(Path world) { this(world, 64, 128); }

    public FileBridge(Path world, int in, int out) {
        root = world.toAbsolutePath().normalize().resolve("matriarchwill");
        inbound = new ArrayBlockingQueue<>(in);
        outbound = new ArrayBlockingQueue<>(out);
        retention=new ReceiptRetention(root);
        io = new Thread(this::loop, "MatriarchWill-file-bridge");
        io.setDaemon(true);
        io.start();
    }

    public boolean faulted() { return fault; }
    public int waiting() { return inbound.size(); }
    public Wire.Input poll() { return inbound.poll(); }
    public boolean send(ToolResult result) { return outbound.offer(Wire.Output.of(result)); }
    public void publish(Wire.View view) { latest.set(view); }

    /** Reserve outbox room before admitting work. A saturated disk cannot silently lose a paid receipt. */
    public void drainStart(QueenCore core) {
        while (core.hasCapacity() && staged.size()+core.pendingReads() < outbound.remainingCapacity()) {
            var input=inbound.peek();
            if (input==null) break;
            var request=input.request();
            boolean current=core.auth().scopes().sessionEpoch().equals(input.session());
            if (current && core.auth().active() && request!=null
                    && input.fileId().equals(request.requestId()) && !core.prepareRead(request)) break;
            inbound.remove();
            if (current) {
                core.acceptBridge(input.fileId(),request,staged::add);
                // The prepared image is bound to this request until END, including on a paid replay.
                if (request!=null && "read_image".equals(request.op())) break;
            }
        }
    }

    public void flushEnd(Wire.View view) {
        publish(view);
        staged.removeIf(result -> !view.session().equals(result.sessionEpoch()) || send(result));
    }

    private void loop() {
        Wire.View published = null;
        long tick=0;
        while (running || !outbound.isEmpty() || published != latest.get()) {
            var view = latest.get();
            try {
                if (view != null) {
                    directory(root);
                    Path folder = directory(root.resolve(view.session()));
                    if (published != view) {
                        if (published == null || !published.session().equals(view.session())) {
                            for (String name : List.of("inbox", "received", "outbox", "images"))
                                directory(folder.resolve(name));
                        }
                        write(folder, "state.json", view.state());
                        write(folder, "desk.json", view.desk());
                        if (view.spectator() != null)
                            write(folder, "spectator.json", view.spectator());
                        if (published == null || !published.wake().equals(view.wake()))
                            write(folder, "wake.json", view.wake());
                        write(root, "session.json", view.header());
                        tick=retention.advance(view);
                        published = view;
                    }
                    for (int i = 0; i < 128; i++) {
                        var next = outbound.peek();
                        if (next == null) break;
                        if (!next.session().equals(view.session())) {
                            if (next.session().equals(latest.get().session())) break;
                        } else {
                            write(directory(folder.resolve("outbox")), next.fileId() + ".json", next.json());
                            retention.published(next,tick);
                        }
                        outbound.remove();
                    }
                    retention.trim(tick);
                    if (running) read(folder, view.session());
                    fault = false;
                } else if (!running) return;
            } catch (IOException | RuntimeException error) {
                fault = true;
                if (!running) return;
            }
            if (running) {
                try { Thread.sleep(fault ? 100 : 15); }
                catch (InterruptedException stop) { if (running) Thread.currentThread().interrupt(); }
            }
        }
    }

    private void read(Path folder, String session) throws IOException {
        if (inbound.remainingCapacity() == 0) return;
        Path inbox = directory(folder.resolve("inbox"));
        Path received = directory(folder.resolve("received"));
        try (var files = Files.newDirectoryStream(inbox, "*.json")) {
            for (Path file : files) {
                if (inbound.remainingCapacity() == 0 || !session.equals(latest.get().session())) break;
                String name = file.getFileName().toString();
                String id = name.substring(0, name.length() - 5);
                if (!Protocol.alias(id) || !Files.isRegularFile(file, NOFOLLOW_LINKS)) continue;
                Path claimed = received.resolve(name);
                try {
                    Files.move(file, claimed, ATOMIC_MOVE, REPLACE_EXISTING);
                } catch (NoSuchFileException | AccessDeniedException busy) { continue; }
                byte[] bytes;
                try (var stream = Files.newInputStream(claimed, NOFOLLOW_LINKS)) {
                    bytes = stream.readNBytes(Protocol.MAX_JSON_BYTES + 1);
                } catch (IOException unreadable) {
                    bytes = new byte[0];
                }
                retention.claimed(id);
                inbound.add(Wire.decode(session, id, bytes));
            }
        }
    }

    private static Path directory(Path path) throws IOException {
        if (!Files.exists(path, NOFOLLOW_LINKS)) Files.createDirectories(path);
        if (!Files.isDirectory(path, NOFOLLOW_LINKS) || Files.isSymbolicLink(path))
            throw new IOException("Unsafe bridge directory");
        return path;
    }

    private static void write(Path folder, String name, String json) throws IOException {
        Path tmp = Files.createTempFile(folder, "mw-", ".tmp");
        Files.writeString(tmp, json, StandardOpenOption.WRITE, NOFOLLOW_LINKS);
        Path target = folder.resolve(name);
        // A Windows reader can briefly hold a non-delete-sharing handle. Retry the same complete file.
        for (int attempt = 0; ; attempt++) {
            try {
                Files.move(tmp, target, ATOMIC_MOVE, REPLACE_EXISTING);
                return;
            } catch (FileSystemException busy) {
                if (attempt >= 6 || busy instanceof AtomicMoveNotSupportedException) throw busy;
                try { Thread.sleep(1L << attempt); }
                catch (InterruptedException stop) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Interrupted during atomic publication", stop);
                }
            }
        }
    }

    @Override public void close() {
        running = false;
        try { io.join(3000); }
        catch (InterruptedException stop) { Thread.currentThread().interrupt(); }
    }
}
