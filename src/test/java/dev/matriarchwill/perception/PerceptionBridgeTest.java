package dev.matriarchwill.perception;

import com.google.gson.JsonObject;
import dev.matriarchwill.core.Envelope.ToolRequest;
import dev.matriarchwill.core.Envelope.ToolResult;
import dev.matriarchwill.forge.CoreDriver;
import dev.matriarchwill.tactics.FormationPlanner.Point;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import static dev.matriarchwill.core.Protocol.*;

/** Actual inbox -> START/END -> outbox. Reflection only seeds the package-private offline world fixture. */
public final class PerceptionBridgeTest {
    private static ToolResult page(CoreDriver host, Path directory, String id, String cursor) throws Exception {
        var args = new JsonObject();
        args.addProperty("species","spore:inf_human");
        if (cursor != null) args.addProperty("cursor",cursor);
        var request = new ToolRequest(host.core().auth().scopes().sessionEpoch(),id,"get_units",
                null,null,null,null,1000,0,0,args);
        Path inbox = directory.resolve("inbox");
        Path result = directory.resolve("outbox").resolve(id + ".json");
        long end = System.nanoTime() + 10_000_000_000L;
        while (!Files.isDirectory(inbox)) {
            if (System.nanoTime() > end) throw new AssertionError("inbox timeout");
            Thread.sleep(5);
        }
        Path tmp = Files.writeString(inbox.resolve(id+".tmp"),request.toJson().toString());
        Files.move(tmp,inbox.resolve(id+".json"));
        while (!Files.isRegularFile(result)) {
            if (System.nanoTime() > end) throw new AssertionError("outbox timeout");
            host.step();
            Thread.sleep(15);
        }
        return ToolResult.parse(Files.readAllBytes(result));
    }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("pages-");
        try (var host = new CoreDriver(root,false,false)) {
            var worldField = host.core().getClass().getDeclaredField("world");
            worldField.setAccessible(true);
            Object world = worldField.get(host.core());
            var add = world.getClass().getDeclaredMethod("add",String.class,String.class,Point.class);
            add.setAccessible(true);
            Object last = null;
            for (int i=0; i<50; i++) last = add.invoke(world,"extra"+i,"spore:inf_human",new Point(1,64,1));
            host.step();
            var session = root.resolve("matriarchwill").resolve(host.core().auth().scopes().sessionEpoch());
            var first = page(host,session,"first",null);
            assert first.accepted() : first;
            var seen = new HashSet<String>();
            for (var row : first.privateResult().getAsJsonArray("units")) assert seen.add(id(row.getAsJsonObject(),"unit_ref"));
            assert seen.size()==50 : first.privateResult().get("summary");
            String cursor = string(first.privateResult(),"next_cursor");
            host.step();
            host.step();
            var next = page(host,session,"second",cursor);
            assert next.accepted() && next.receivedTick()>first.receivedTick() : next;
            for (var row : next.privateResult().getAsJsonArray("units")) assert seen.add(id(row.getAsJsonObject(),"unit_ref"));
            assert seen.size()==51 && !next.privateResult().has("next_cursor");
            var linked = last.getClass().getDeclaredField("linked");
            linked.setAccessible(true);
            linked.setBoolean(last,false);
            var denied = page(host,session,"revoked",cursor);
            assert !denied.accepted() && denied.privateResult().size()==0;
            System.out.println("PASS R53 CoreDriver/FileBridge 50+1 ticks "+first.receivedTick()+" -> "
                    +next.receivedTick()+" revoked="+denied.error());
        }
    }
}
