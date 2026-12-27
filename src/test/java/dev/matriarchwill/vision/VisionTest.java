package dev.matriarchwill.vision;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.matriarchwill.config.GovernanceSnapshot;
import dev.matriarchwill.core.Envelope.*;
import dev.matriarchwill.registry.ToolRegistry;
import dev.matriarchwill.registry.ToolContext;
import dev.matriarchwill.core.ToolPipeline;
import dev.matriarchwill.core.IdempotencyLedger;
import dev.matriarchwill.forge.SessionAuthManager;
import dev.matriarchwill.api.EconomyService;
import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.concurrent.atomic.AtomicBoolean;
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

    private static VisionDesk current;
    private static void until(BooleanSupplier done) {
        long end = System.nanoTime()+5_000_000_000L;
        while (!done.getAsBoolean()) {
            if (System.nanoTime() >= end) throw new AssertionError("async vision timeout");
            current.tick(tick);
            java.util.concurrent.locks.LockSupport.parkNanos(1_000_000);
        }
    }
    private static void prepare(String image) {
        until(() -> current.prepareRead(image,"req",tick));
    }
    private static ToolOutcome read(String image) {
        prepare(image);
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

    private static void publish(Path dir, String image, int width, long stamp) throws Exception {
        until(() -> Files.isRegularFile(dir.resolve(image + ".json")));
        Files.writeString(dir.resolve(image + ".capture.json"), "{\"captured_tick\":\"" + stamp + "\"}");
        png(dir.resolve(image + ".png"),width);
        tick += 3;
        until(() -> current.readable(image,tick) != null || !current.canReplay(image,tick,false));
    }

    private static void pipeline(Path root, Path dir, VisionDesk.Eye eye, ExternalRendererBridge external) throws Exception {
        var auth = new SessionAuthManager();
        auth.setup(dev.matriarchwill.core.GriefMode.STANDARD);
        assert auth.claim(UUID.randomUUID(),eye.dimension(),false);
        var scope = auth.scopes();
        var tools = ToolRegistry.loadManifest();
        var allowed=new AtomicBoolean(true);
        try (var desk = new VisionDesk(scope,tools,()->gov,r->allowed.get()?Optional.of(eye):Optional.empty(),null,external,root,80,()->true)) {
            current = desk;
            desk.handlers().forEach(tools::register);
            until(desk::rendererAvailable);
            String image = desk.requestCapture("v",tick).orElseThrow();
            publish(dir,image,640,tick);
            Path session = root.resolve(scope.sessionEpoch());
            Path source = session.resolve("rendering").resolve(scope.queenEpoch()).resolve(image+".png");
            Path dest = session.resolve("images").resolve(image+".png");
            Path moved = session.resolve("missing.png");
            byte[] original=Files.readAllBytes(source);
            class Ledger implements EconomyService, ToolPipeline.Gates {
                int holds, charges, releases;
                float heat;
                public java.util.List<dev.matriarchwill.registry.QueenToolHandler> handlers() { return java.util.List.of(); }
                public void advance(long n,int m,int c) {}
                public void recordNaturalIncome(String r,IncomeSource s,String ref,int points,long n) {}
                public boolean renderer(ToolContext c) { return desk.rendererAvailable(); }
                public boolean canReplay(ToolContext c,ToolResult r) { return desk.canReplay(image,tick,true,c.request().requestId()); }
                public boolean heatFits(ToolContext c,float delta) { return true; }
                public boolean applyHeat(ToolContext c,float delta) {
                    assert Files.isRegularFile(dest);
                    heat+=delta;
                    return true;
                }
                public BudgetReservation reserve(ToolContext c, ToolQuote q) {
                    assert !Files.exists(dest);
                    holds++;
                    try {
                        switch (c.request().requestId()) {
                            case "missing" -> Files.move(source,moved);
                            case "crc" -> {
                                var bytes=original.clone();
                                bytes[bytes.length-1]^=1;
                                Files.write(source,bytes);
                            }
                            case "swap" -> {
                                var replacement=new BufferedImage(640,360,BufferedImage.TYPE_INT_RGB);
                                replacement.setRGB(7,5,0xffff00);
                                assert ImageIO.write(replacement,"png",source.toFile());
                            }
                            case "revoke" -> allowed.set(false);
                            default -> { }
                        }
                    } catch (java.io.IOException failed) { throw new AssertionError(failed); }
                    return new BudgetReservation("hold",c.request().requestId(),0,q.costE(),q.expiresTick());
                }
                public void settle(BudgetReservation hold,ToolOutcome out) {
                    assert out.chargedE()==toFixed(8) && Files.isRegularFile(dest);
                    charges++;
                }
                public void release(BudgetReservation hold) { releases++; }
            }
            var ledger = new Ledger();
            var pipeline = new ToolPipeline(tools,()->gov,auth,WORLD,e->true,new IdempotencyLedger(),ledger,ledger);
            var args = new JsonObject();
            args.addProperty("image_id",image);
            for (String id : new String[]{"missing","crc","swap","revoke","normal","normal","repeat"}) {
                var request = new ToolRequest(scope.sessionEpoch(),id,"read_image",null,null,null,null,tick+10,0,toFixed(8),args);
                until(()->desk.prepareRead(request,tick));
                var outcome = pipeline.submit(request,tick);
                if (!id.equals("normal") && !id.equals("repeat")) {
                    allowed.set(true);
                    assert !outcome.accepted() && outcome.error()==NOT_AVAILABLE && outcome.chargedE()==0
                            && outcome.heatDelta()==0 && !Files.exists(dest) : id;
                    assert ledger.releases==ledger.holds && ledger.charges==0 && ledger.heat==0 && !desk.readable(image,tick).read;
                    if (id.equals("missing")) Files.move(moved,source);
                    else if (!id.equals("revoke")) Files.write(source,original);
                    System.out.println("PASS R30 after reserve "+id+" accepted=false charged_e=0 heat_delta=0 released unread");
                } else {
                    assert outcome.accepted() && ledger.charges==1 && ledger.heat==4 && ledger.holds==5 && ledger.releases==4;
                    if (id.equals("repeat")) assert outcome.chargedE()==0;
                }
            }
            System.out.println("PASS R30 ToolPipeline release=4 holds=5 charges=1 heat=4 replay + free repeat");
        }
    }

    public static void main(String[] args) throws Exception {
        registry = ToolRegistry.loadManifest();
        Path root = Files.createTempDirectory("desk-");
        var eye = new VisionDesk.Eye(19, "minecraft:overworld", UUID.randomUUID());
        Thread owner = Thread.currentThread();
        AtomicBoolean wrongThread = new AtomicBoolean();
        var external = new ExternalRendererBridge(root, () -> {
            if (Thread.currentThread()==owner) wrongThread.set(true);
            return 100_000;
        }, 5000);
        Path dir = Files.createDirectory(root.resolve("renderer_bridge"));
        try (var desk = new VisionDesk(SCOPE, registry, () -> gov,
                ref -> {
                    if (Thread.currentThread()!=owner) wrongThread.set(true);
                    return linked && ref.equals("v") ? Optional.of(eye) : Optional.empty();
                }, null, external,
                root, 80, () -> multimodal)) {
            current = desk;
            desk.handlers().forEach(registry::register);
            assert !desk.rendererAvailable();
            var missing = call("capture_image", "{unit_ref:'v'}");
            assert missing.error() == RENDERER_UNAVAILABLE && missing.chargedE() == 0;
            assert read("missing").error() == NOT_AVAILABLE && read("missing").chargedE() == 0;
            assert call("list_images", "{}").accepted();
            Path beat = Files.createFile(dir.resolve("heartbeat"));
            Files.setLastModifiedTime(beat, FileTime.fromMillis(90_000));
            assert !desk.rendererAvailable();
            Files.setLastModifiedTime(beat, FileTime.fromMillis(99_000));
            until(desk::rendererAvailable);
            assert !wrongThread.get();
            var disabled = gov.toJson();
            disabled.addProperty("renderer_mode","disabled");
            gov = GovernanceSnapshot.fromJson(disabled);
            assert call("capture_image", "{unit_ref:'v'}").error() == RENDERER_UNAVAILABLE;
            gov = GovernanceSnapshot.defaults();
            assert call("capture_image", "{unit_ref:'n'}").error() == NOT_AVAILABLE;
            String bad = capture();
            assert read(bad).chargedE() == 0;
            publish(dir,bad,639,tick);
            assert read(bad).error() == NOT_AVAILABLE;
            String invalid = capture();
            until(() -> Files.exists(dir.resolve(invalid + ".json")));
            Files.writeString(dir.resolve(invalid + ".capture.json"),"{\"captured_tick\":\""+tick+"\"}");
            Files.writeString(dir.resolve(invalid + ".png"), "not png");
            until(() -> !desk.canReplay(invalid,tick,false));
            String stale = capture();
            publish(dir,stale,640,tick-1);
            assert read(stale).error()==NOT_AVAILABLE;
            assert read(invalid).chargedE() == 0 && read(invalid).error() == NOT_AVAILABLE;
            String image = capture();
            until(() -> Files.exists(dir.resolve(image + ".json")));
            String packet = Files.readString(dir.resolve(image + ".json"));
            assert !packet.contains("secret") && !packet.contains(eye.incarnation().toString())
                    && !packet.contains(root.toString());
            assert call("list_images", "{}").privateResult().getAsJsonArray("images").isEmpty();
            long actual = tick;
            publish(dir,image,640,actual);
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
            assert handler.quote(context,request).error()==NOT_AVAILABLE;
            until(() -> desk.prepareRead(context.request(), tick));
            assert handler.quote(context,request).costE() == toFixed(8);
            assert handler.execute(context,request,new BudgetReservation("r","req",0,0,tick+1)).error() == BUDGET_LIMIT;
            Path delivered = root.resolve("session/images").resolve(image + ".png");
            assert !Files.exists(delivered);
            assert !flag(desk.catalog(tick).get(0),"read");
            var first = read(image);
            assert first.heatDelta() == 4 && first.chargedE() == toFixed(8) && Boolean.TRUE.equals(first.delivered());
            assert id(first.privateResult(),"image_path_token").equals(image) && Files.isRegularFile(delivered);
            String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(delivered)));
            assert digest.equals(string(first.privateResult(),"sha256"));
            assert tick(first.privateResult(),"captured_tick")==actual && actual!=tick;
            assert read(image).chargedE() == 0 && read(image).accepted();
            prepare(image);
            assert !desk.canReplay(image,tick,true,"wrong");
            assert desk.canReplay(image,tick,true,"req");
            linked = false;
            assert read(image).error() == NOT_AVAILABLE;
            linked = true;
            Files.setLastModifiedTime(beat, FileTime.fromMillis(90_000));
            until(() -> !desk.rendererAvailable());
            assert read(image).error() == RENDERER_UNAVAILABLE && read(image).chargedE() == 0;
            linked = false;
            assert read(image).error() == NOT_AVAILABLE;
            assert call("capture_image", "{unit_ref:'v'}").error() == NOT_AVAILABLE;
            linked = true;
            Files.setLastModifiedTime(beat, FileTime.fromMillis(99_000));
            until(desk::rendererAvailable);
            prepare(image);
            Files.move(delivered, root.resolve("postcharge.png"));
            var lost = call("read_image", request.toString());
            assert lost.error() == NOT_AVAILABLE && lost.chargedE() == 0 && lost.heatDelta() == 0;
            assert read(image).error() == NOT_AVAILABLE && first.chargedE() == toFixed(8);
            assert flag(desk.catalog(tick).get(0),"read");
            System.out.println("PASS V06 revoked before heartbeat, R30 normal 8/4 repeat=0 postcharge=0");
            tick += 80;
            desk.tick(tick);
            until(() -> !Files.exists(delivered));
            assert read(image).error() == NOT_AVAILABLE;
            for (boolean corrupt : new boolean[]{true,false}) {
                String damaged = capture();
                publish(dir,damaged,640,tick);
                Path source = root.resolve("session/rendering/queen").resolve(damaged+".png");
                if (corrupt) {
                    byte[] content = Files.readAllBytes(source);
                    content[content.length-1] ^= 1;
                    Files.write(source,content);
                } else Files.move(source, root.resolve("missing.png"));
                var denied = read(damaged);
                assert !denied.accepted() && denied.chargedE()==0 && denied.error()==NOT_AVAILABLE;
                assert !flag(desk.catalog(tick).get(desk.catalog(tick).size()-1),"read");
            }
            for (String fault : new String[]{"missing_after_prepare","crc_after_prepare","swap_after_prepare","revoke_after_prepare"}) {
                String target = capture();
                publish(dir,target,640,tick);
                Path source = root.resolve("session/rendering/queen").resolve(target+".png");
                Path dest = root.resolve("session/images").resolve(target+".png");
                prepare(target);
                assert !Files.exists(dest);
                var argsRead = JsonParser.parseString("{image_id:'" + target + "'}").getAsJsonObject();
                var quoted = ctx(SCOPE, "read_image", argsRead, tick, gov);
                assert handler.quote(quoted,argsRead).costE() == toFixed(8);
                switch (fault) {
                    case "missing_after_prepare" -> Files.move(source, root.resolve("moved.png"));
                    case "crc_after_prepare" -> {
                        byte[] bytes = Files.readAllBytes(source);
                        bytes[bytes.length-1] ^= 1;
                        Files.write(source,bytes);
                    }
                    case "swap_after_prepare" -> {
                        BufferedImage other = new BufferedImage(640, 360, BufferedImage.TYPE_INT_RGB);
                        other.setRGB(3,3,0xff00ff);
                        assert ImageIO.write(other,"png",source.toFile());
                    }
                    default -> linked = false;
                }
                var denied = handler.execute(quoted,argsRead,new BudgetReservation("r","req",0,toFixed(8),tick+1));
                assert !denied.accepted() && denied.error() == NOT_AVAILABLE && denied.chargedE()==0 && denied.heatDelta()==0 : fault;
                linked = true;
                assert !Files.exists(dest) && !desk.readable(target,tick).read;
                System.out.println("PASS " + fault + " not_available 0/0 unread");
            }
            String revoked = capture();
            publish(dir,revoked,640,tick);
            prepare(revoked);
            linked = false;
            var refused = read(revoked);
            assert refused.error()==NOT_AVAILABLE && refused.chargedE()==0 && !refused.accepted();
            desk.revokeInvalid(tick);
            linked = true;
            var repeat = capture();
            publish(dir,repeat,640,tick);
            // Simulate file delivery refused by an existing destination.
            Path existing = Files.createDirectory(root.resolve("session/images").resolve(repeat + ".png"));
            assert read(repeat).chargedE() == 0 && !read(repeat).accepted() && Files.isDirectory(existing);
            assert !flag(call("list_images", "{}").privateResult().getAsJsonArray("images").get(0)
                    .getAsJsonObject(), "read");
        }
        assert !wrongThread.get();
        pipeline(root,dir,eye,external);
        System.out.println("PASS R30 async I/O, physical timestamp, CRC, SHA-256, first read 8, reread 0, lost/revoked 0");
    }
}
