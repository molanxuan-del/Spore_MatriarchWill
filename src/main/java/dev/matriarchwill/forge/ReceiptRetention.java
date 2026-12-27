package dev.matriarchwill.forge;

import dev.matriarchwill.core.Envelope.ToolResult;
import dev.matriarchwill.core.Protocol;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** The bridge I/O thread owns this index. The durable debit ledger is independent of file retention. */
final class ReceiptRetention {
    private static final int LIMIT=128;
    private static final long TICKS=1200;
    private final LinkedHashMap<String,Long> completed=new LinkedHashMap<>();
    private final Path root;
    private String session;

    ReceiptRetention(Path root) { this.root=root; }
    void claimed(String id) { completed.remove(id); }

    private static boolean regular(Path file) { return Files.isRegularFile(file,NOFOLLOW_LINKS); }
    private static boolean directory(Path dir) { return Files.isDirectory(dir,NOFOLLOW_LINKS); }
    private static byte[] read(Path file) throws IOException {
        try (var in=Files.newInputStream(file,NOFOLLOW_LINKS)) {
            return in.readNBytes(Protocol.MAX_JSON_BYTES+1);
        }
    }
    private static boolean settled(ToolResult result) { return result.error()!=Protocol.PublicError.PENDING_REVIEW; }

    /** Only matched, successfully published pairs can be retired. Leave incomplete and review files intact. */
    private static void retire(Path folder,String id) throws IOException {
        var name=id+".json";
        var output=folder.resolve("outbox");
        var input=folder.resolve("received");
        var inbox=folder.resolve("inbox");
        if (!directory(folder) || !directory(output) || !directory(input) || !directory(inbox)
                || Files.exists(inbox.resolve(name),NOFOLLOW_LINKS) || !regular(output.resolve(name))
                || !regular(input.resolve(name))) return;
        var ticket=ToolResult.parse(read(output.resolve(name)));
        if (!ticket.requestId().equals(id) || !ticket.sessionEpoch().equals(folder.getFileName().toString())
                || !settled(ticket)) return;
        Files.deleteIfExists(output.resolve(name));
        Files.deleteIfExists(input.resolve(name));
    }
    void published(Wire.Output output,long tick) {
        var ticket=ToolResult.parse(output.json());
        completed.remove(output.fileId());
        if (settled(ticket)) completed.put(output.fileId(),tick);
    }

    long advance(Wire.View view) throws IOException {
        var header=Protocol.parse(view.header());
        long tick=Protocol.tick(header,"tick");
        if (!view.session().equals(session)) {
            completed.clear();
            try (var sessions=Files.newDirectoryStream(root)) {
                for (var folder:sessions) {
                    if (!directory(folder) || !Protocol.alias(folder.getFileName().toString())
                            || !regular(folder.resolve("state.json")) || !directory(folder.resolve("outbox"))) continue;
                    try {
                        var state=Protocol.parse(read(folder.resolve("state.json")));
                        if (!folder.getFileName().toString().equals(Protocol.id(state,"session_epoch"))
                                || !Protocol.id(header,"world_key").equals(Protocol.id(state,"world_key"))) continue;
                        recover(folder,view.session(),tick);
                    } catch (IllegalArgumentException | IOException invalidState) {
                        // Unknown folders or unreadable receipts never constitute deletion authority.
                    }
                }
            }
            session=view.session();
        }
        trim(tick);
        return tick;
    }

    private void recover(Path folder,String active,long tick) throws IOException {
        String scope=folder.getFileName().toString();
        record Stamp(String id,long received) {}
        var found=new PriorityQueue<Stamp>(Comparator.comparingLong(Stamp::received).thenComparing(Stamp::id));
        try (var files=Files.newDirectoryStream(folder.resolve("outbox"))) {
            for (var path:files) {
                String name=path.getFileName().toString();
                if (!regular(path) || !(name.endsWith(".json") || name.endsWith(".prior"))) continue;
                try {
                    var ticket=ToolResult.parse(read(path));
                    if (!scope.equals(ticket.sessionEpoch()) || !settled(ticket)) continue;
                    String expected=ticket.requestId()+".json";
                    if (name.equals(expected)) {
                        if (scope.equals(active)) {
                            found.add(new Stamp(ticket.requestId(),ticket.receivedTick()==null ? tick : ticket.receivedTick()));
                            if (found.size()>LIMIT) retire(folder,found.remove().id());
                        } else retire(folder,ticket.requestId());
                    } else if (name.startsWith(expected+".") && name.endsWith(".prior")) {
                        UUID.fromString(name.substring(expected.length()+1,name.length()-6));
                        Files.deleteIfExists(path);
                    }
                } catch (IOException | IllegalArgumentException malformed) {
                    // Never remove an unrecognized document.
                }
            }
        }
        while (!found.isEmpty()) {
            var stamp=found.remove();
            completed.put(stamp.id(),stamp.received());
        }
    }

    void trim(long tick) {
        var entries=completed.entrySet().iterator();
        while (entries.hasNext()) {
            var row=entries.next();
            if (completed.size()<=LIMIT && tick-row.getValue()<TICKS) break;
            try {
                retire(root.resolve(session),row.getKey());
                entries.remove();
            } catch (IOException | IllegalArgumentException busy) {
                // Retry a locked pair on the next pass. Never let cleanup hold the bridge open.
                if (completed.size()>2*LIMIT) entries.remove();
            }
        }
    }
}
