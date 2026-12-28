package dev.matriarchwill.forge;

import com.google.gson.*;
import dev.matriarchwill.core.*;
import dev.matriarchwill.core.Envelope.*;
import java.io.IOException;
import java.nio.file.*;
import java.security.*;
import java.util.HexFormat;
import java.util.Set;
import static dev.matriarchwill.core.Protocol.*;

/** File boundary. No record in the queues can hold a live context, mutable tree or native handle. */
public final class Wire {
    private Wire() {}
    public record Input(String session, String fileId, ToolRequest request) {
        public Input { id(session); id(fileId); }
    }
    public record Output(String session, String fileId, String json) {
        public Output { id(session); id(fileId); }
        public static Output of(ToolResult result) {
            return new Output(result.sessionEpoch(), result.requestId(), result.toJson().toString());
        }
    }
    public record View(String session, String header, String state, String wake, String desk, String spectator) {
        public View(String session, String header, String state, String wake, String desk) {
            this(session, header, state, wake, desk, null);
        }
        public View { id(session); }
    }

    public static Input decode(String session, String fileId, byte[] bytes) {
        try {
            var request = ToolRequest.parse(bytes);
            require(request.requestId().equals(fileId));
            return new Input(session, fileId, request);
        } catch (IllegalArgumentException invalid) {
            return new Input(session, fileId, null);
        }
    }

    public static byte[] manifest() throws IOException {
        try (var input = Wire.class.getResourceAsStream("/shared/tools-manifest.json")) {
            if (input != null) return input.readNBytes(MAX_JSON_BYTES + 1);
        }
        // Standalone javac fixture, launched from the source root.
        return Files.readAllBytes(Path.of("shared", "tools-manifest.json"));
    }

    public static String digest(byte[] manifest) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(manifest));
        } catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    /** Explicit allowlist for the desk: never merge the private receipt, setup snapshot, or plan. */
    public static View view(QueenCore core, long tick, String renderer, String hash, JsonObject brief) {
        require(Set.of("local_client", "external", "unavailable").contains(renderer));
        var auth = core.auth();
        var scope = auth.scopes();
        var header = new JsonObject();
        header.addProperty("schema", SCHEMA);
        header.addProperty("world_key", scope.worldKey());
        header.addProperty("session_epoch", scope.sessionEpoch());
        header.addProperty("queen_epoch", scope.queenEpoch());
        header.addProperty("tick", encodeTick(tick));
        header.addProperty("reign_mode", auth.reignMode());
        header.addProperty("renderer_status", renderer);
        header.addProperty("memory_policy", auth.memoryPolicy());
        header.addProperty("requires_setup", auth.requiresSetup());
        header.addProperty("tools_manifest_sha256", hash);
        var state = header.deepCopy();
        var desk = header.deepCopy();
        var panels = new JsonObject();
        if (auth.active()) {
            var balance = core.balance().json();
            state.add("balance", balance);
            state.add("query_caps_e",core.queryCaps());
            panels = core.panels();
            panels.add("balance", balance);
        }
        desk.add("panels", panels);
        JsonObject spectatorObj = core.spectator(tick, scope.sessionEpoch(), renderer, brief);
        String spectatorJson = spectatorObj == null ? null : spectatorObj.toString();
        return new View(scope.sessionEpoch(), header.toString(), state.toString(), brief.toString(), desk.toString(), spectatorJson);
    }
}
