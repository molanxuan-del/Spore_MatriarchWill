package dev.matriarchwill.registry;

import com.google.gson.JsonObject;
import dev.matriarchwill.core.Protocol;
import dev.matriarchwill.core.Protocol.PublicError;
import java.io.IOException;
import java.io.InputStream;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import static dev.matriarchwill.core.Protocol.*;

/**
 * Manifest declarations and installed handlers have distinct lifecycles. All specs, including
 * local docs, are visible to introspection. Only Java bridge ops can receive a server handler.
 */
public final class ToolRegistry {
    private final Map<String, ToolSpec> specs = new LinkedHashMap<>();
    private final Map<String, QueenToolHandler> handlers = new LinkedHashMap<>();
    private final boolean manifestBound;

    /** Empty registry for extensions and isolated tests. Production uses loadManifest(). */
    public ToolRegistry() { manifestBound = false; }

    private ToolRegistry(JsonObject manifest) {
        manifestBound = true;
        only(manifest, "schema", "version", "fixed_point_scale", "public_errors", "tools");
        require(integer(manifest, "schema") == SCHEMA && integer(manifest, "fixed_point_scale") == FIXED_SCALE);
        require("0.2.0-b3.1".equals(string(manifest, "version")));
        require(ToolSpec.errors(manifest).equals(EnumSet.allOf(PublicError.class)));
        require(manifest.has("tools") && manifest.get("tools").isJsonArray());
        for (var entry : manifest.getAsJsonArray("tools")) {
            require(entry.isJsonObject());
            ToolSpec spec = ToolSpec.fromJson(entry.getAsJsonObject());
            require(specs.putIfAbsent(spec.op(), spec) == null);
        }
        require(!specs.isEmpty());
    }

    public static ToolRegistry fromManifest(byte[] json) { return new ToolRegistry(Protocol.parse(json)); }

    /** Load the exact same bytes used by the Pi host. No filesystem or network fallback in a mod. */
    public static ToolRegistry loadManifest() throws IOException {
        try (InputStream input = ToolRegistry.class.getResourceAsStream("/shared/tools-manifest.json")) {
            if (input == null) throw new IOException("Missing tools manifest");
            return fromManifest(input.readNBytes(MAX_JSON_BYTES + 1));
        }
    }

    public synchronized void register(QueenToolHandler handler) {
        ToolSpec spec = handler.spec();
        require(spec.op().equals(handler.op()) && spec.group() == handler.group());
        require(ToolSpec.JAVA_BRIDGE.equals(spec.layer()));
        require(!manifestBound || spec.equals(specs.get(spec.op())));
        require(!handlers.containsKey(spec.op()));
        specs.putIfAbsent(spec.op(), spec);
        handlers.put(spec.op(), handler);
    }

    public synchronized Optional<QueenToolHandler> find(String op) { return Optional.ofNullable(handlers.get(op)); }
    public synchronized Optional<ToolSpec> spec(String op) { return Optional.ofNullable(specs.get(op)); }
    public synchronized List<ToolSpec> listSpecs() { return List.copyOf(specs.values()); }

    public synchronized Set<String> manifestNames() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(specs.keySet()));
    }
}
