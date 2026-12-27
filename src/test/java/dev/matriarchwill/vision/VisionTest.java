package dev.matriarchwill.vision;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.matriarchwill.config.GovernanceSnapshot;
import dev.matriarchwill.core.Envelope.*;
import dev.matriarchwill.registry.ToolRegistry;
import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.util.Optional;
import java.util.UUID;
import javax.imageio.ImageIO;
import static dev.matriarchwill.config.GovernanceSnapshot.toFixed;
import static dev.matriarchwill.core.Protocol.*;
import static dev.matriarchwill.core.Protocol.PublicError.*;
import static dev.matriarchwill.perception.PerceptionTest.*;

public final class VisionTest {
    private static ToolRegistry registry;
    private static GovernanceSnapshot gov = GovernanceSnapshot.defaults();
    private static boolean linked = true, multimodal = true;
    private static long tick = 100;

    private static ToolOutcome call(String op, String json) {
        return run(registry, ctx(SCOPE, op, JsonParser.parseString(json).getAsJsonObject(), tick, gov));
    }

    private static ToolOutcome read(String image) {
        return call("read_image", "{image_id:'" + image + "'}");
    }

    private static String capture() {
        var receipt = call("capture_image", "{unit_ref:'v',reason:'secret'}");
        assert receipt.accepted() && receipt.delivered() == null && receipt.chargedE() == 0;
        assert !receipt.privateResult().has("captured_tick");
        return id(receipt.privateResult(), "image_id");
    }

    private static void png(Path file, int width) throws Exception {
        // A uniform wall is valid. No brightness, edge or object classifier may veto it.
        BufferedImage wall = new BufferedImage(width, 360, BufferedImage.TYPE_INT_RGB);
        assert ImageIO.write(wall, "png", file.toFile());
    }

    public static void main(String[] args) throws Exception {
        registry = ToolRegistry.loadManifest();
        Path root = Files.createTempDirectory(Files.createDirectories(Path.of("build-work/lane-c")), "desk-");
        var eye = new VisionDesk.Eye(19, "minecraft:overworld", UUID.randomUUID());
        var external = new ExternalRendererBridge(root, () -> 100_000, 5000);
        Path dir = Files.createDirectory(root.resolve("renderer_bridge"));
        try (var desk = new VisionDesk(SCOPE, registry, () -> gov,
                ref -> linked && ref.equals("v") ? Optional.of(eye) : Optional.empty(), null, external,
                root, 80, () -> multimodal)) {
            desk.handlers().forEach(registry::register);
            assert !desk.rendererAvailable();
            var missing = call("capture_image", "{unit_ref:'v'}");
            assert missing.error() == RENDERER_UNAVAILABLE && missing.chargedE() == 0;
            assert read("missing").error() == RENDERER_UNAVAILABLE && read("missing").chargedE() == 0;
            assert call("list_images", "{}").accepted();
            Path beat = Files.createFile(dir.resolve("heartbeat"));
            Files.setLastModifiedTime(beat, FileTime.fromMillis(90_000));
            assert !desk.rendererAvailable();
            Files.setLastModifiedTime(beat, FileTime.fromMillis(99_000));
            assert desk.rendererAvailable();
            var disabled = gov.toJson();
            disabled.addProperty("renderer_mode","disabled");
            gov = GovernanceSnapshot.fromJson(disabled);
            assert call("capture_image", "{unit_ref:'v'}").error() == RENDERER_UNAVAILABLE;
            gov = GovernanceSnapshot.defaults();
            assert call("capture_image", "{unit_ref:'n'}").error() == NOT_AVAILABLE;
            String bad = capture();
            assert read(bad).chargedE() == 0;
            png(dir.resolve(bad + ".png"), 639);
            desk.tick(++tick);
            assert read(bad).error() == NOT_AVAILABLE;
            String invalid = capture();
            Files.writeString(dir.resolve(invalid + ".png"), "not png");
            desk.tick(++tick);
            assert read(invalid).chargedE() == 0 && read(invalid).error() == NOT_AVAILABLE;
            String image = capture();
            String packet = Files.readString(dir.resolve(image + ".json"));
            assert !packet.contains("secret") && !packet.contains(eye.incarnation().toString())
                    && !packet.contains(root.toString());
            assert call("list_images", "{}").privateResult().getAsJsonArray("images").isEmpty();
            png(dir.resolve(image + ".png"), 640);
            desk.tick(++tick);
            var list = call("list_images", "{}");
            assert list.chargedE() == 0 && list.privateResult().getAsJsonArray("images").size() == 1;
            var row = list.privateResult().getAsJsonArray("images").get(0).getAsJsonObject();
            only(row, "image_id", "unit_ref", "captured_tick", "expires_tick", "price_e", "read");
            assert !flag(row,"read") && amount(row,"price_e") == toFixed(8);
            multimodal = false;
            assert read(image).error() == NOT_AVAILABLE && read(image).chargedE() == 0;
            multimodal = true;
            JsonObject request = new JsonObject();
            request.addProperty("image_id", image);
            for (var wrong : new ReignScopes[]{new ReignScopes("other","session","queen"),
                    new ReignScopes("world","session","next"), new ReignScopes("world","new","queen")}) {
                assert run(registry, ctx(wrong,"read_image",request,tick,gov)).error() == NOT_AVAILABLE;
            }
            var context = ctx(SCOPE, "read_image", request, tick, gov);
            var handler = registry.find("read_image").orElseThrow();
            assert handler.quote(context,request).costE() == toFixed(8);
            assert handler.execute(context,request,new BudgetReservation("r","req",0,0,tick+1)).error() == BUDGET_LIMIT;
            Path delivered = root.resolve("session/images").resolve(image + ".png");
            assert !Files.exists(delivered);
            var first = read(image);
            assert first.chargedE() == toFixed(8) && Boolean.TRUE.equals(first.delivered());
            assert id(first.privateResult(),"image_path_token").equals(image) && Files.isRegularFile(delivered);
            assert read(image).chargedE() == 0 && read(image).accepted();
            linked = false;
            assert read(image).error() == NOT_AVAILABLE;
            linked = true;
            Files.setLastModifiedTime(beat, FileTime.fromMillis(90_000));
            assert read(image).error() == RENDERER_UNAVAILABLE && read(image).chargedE() == 0;
            Files.setLastModifiedTime(beat, FileTime.fromMillis(99_000));
            tick += 80;
            desk.tick(tick);
            assert read(image).error() == NOT_AVAILABLE && !Files.exists(delivered);
            var repeat = capture();
            png(dir.resolve(repeat + ".png"), 640);
            desk.tick(++tick);
            // Simulate file delivery refused by an existing destination.
            Path existing = Files.createDirectory(root.resolve("session/images").resolve(repeat + ".png"));
            assert read(repeat).chargedE() == 0 && !read(repeat).accepted() && Files.isDirectory(existing);
            assert !flag(call("list_images", "{}").privateResult().getAsJsonArray("images").get(0)
                    .getAsJsonObject(), "read");
        }
        System.out.println("PASS external/offline, PNG, private first-read, expiry, revocation, delivery failure");
    }
}
