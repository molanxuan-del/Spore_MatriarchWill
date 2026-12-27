package dev.matriarchwill.feedback;

import com.electronwill.nightconfig.toml.TomlParser;
import dev.matriarchwill.core.EchoMode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** One read before COMMON loading. Never create or rewrite a user's config. */
final class EchoStartup {
    private EchoStartup() {}
    static EchoMode read(Path file, EchoMode fallback) {
        if (Files.notExists(file)) return fallback;
        try (var reader = Files.newBufferedReader(file)) {
            Object mode = new TomlParser().parse(reader).get("mycelial_echo_mode");
            if (mode == null) return fallback;
            return "item".equals(mode) ? EchoMode.ITEM : EchoMode.RECORD_ONLY;
        } catch (IOException | RuntimeException invalid) {
            return EchoMode.RECORD_ONLY;
        }
    }
}
