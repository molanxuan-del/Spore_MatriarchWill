package dev.matriarchwill.feedback;

import dev.matriarchwill.core.EchoMode;
import dev.matriarchwill.feedback.FeedbackServiceImpl.*;
import java.util.List;
import java.nio.file.Files;
import dev.matriarchwill.api.FeedbackService.Cue;

public final class FeedbackTest {
    private static void gate() {
        var gate = new FeedbackGate<Object, Object>();
        Object node = new Object(), p = new Object(), muted = new Object(), dim = new Object();
        assert gate.recipients(node, 0, a -> true).isEmpty();
        gate.start(node,p);
        gate.start(node,p);
        gate.start(node,muted);
        gate.start(node,dim);
        assert gate.nearest(node, a -> a != muted, a -> a == dim ? 4 : 1).orElseThrow() == p;
        assert gate.nearest(new Object(), a -> true, a -> 0).isEmpty();
        assert gate.recipients(node, 0, a -> a != muted && a != dim).equals(List.of(p));
        gate.stop(node, p);
        assert gate.recipients(node, 19, a -> true).isEmpty();
        assert gate.recipients(node, 20, a -> true).equals(List.of(muted, dim));
        gate.disconnect(muted);
        gate.disconnect(dim);
        assert gate.recipients(node, 40, a -> true).isEmpty();
        Object reconnect = new Object();
        gate.start(node,reconnect);
        assert gate.recipients(node, 40, a -> true).equals(List.of(reconnect));
        gate.unload(node);
        assert gate.recipients(node, 60, a -> true).isEmpty();
        for (int i = 0; i < 5; i++) {
            Object other = new Object();
            for (int j = 0; j < 8; j++) gate.start(other, new Object());
            assert gate.recipients(other,60,a -> true).size() == (i < 4 ? 4 : 0);
            if (i == 4) assert gate.recipients(other,61,a -> true).size() == 4;
        }
        System.out.println("Tracking, session rotation, eligibility, unload, 20 ticks, 4/node, 16/server OK");
    }
    private static void ledger() {
        int[] dirty = {0};
        Ledger l = new Ledger(() -> dirty[0]++);
        Key key = new Key("epoch","incarnation",Kind.DIRECT_DEATH);
        var e = l.issue(key, Guess.WATCH,EchoMode.ITEM,10).orElseThrow();
        assert e.deadline() == 18010 && e.token().length() == 32;
        assert l.issue(key,Guess.RETREAT,EchoMode.ITEM,11).isEmpty();
        assert l.read(e.token(),EchoMode.ITEM,11).isEmpty() && l.place(e.token(),11).isEmpty();
        assert l.spawned(e.token(),12) && !l.spawned(e.token(),12);
        assert l.read("deadbeef", EchoMode.ITEM,13).isEmpty();
        assert l.read(e.token(),EchoMode.RECORD_ONLY,13).isEmpty();
        var text = l.read(e.token(),EchoMode.ITEM,13).orElseThrow();
        assert text.startsWith("母皇当时的残缺推测") && !text.contains(e.token()) && !text.matches(".*[0-9].*");
        assert l.read(e.token(),EchoMode.ITEM,14).isEmpty();
        assert l.place(e.token(),15).orElseThrow().deadline() == 2415;
        assert l.place(e.token(),16).isEmpty() && !l.consume(e.token(),16) && !l.consume(e.token(),"next",16);
        assert l.consume(e.token(),"epoch",16) && !l.consume(e.token(),"epoch",17);
        assert dirty[0] == 5;
        var copy = new Ledger(() -> {});
        l.entries().forEach(copy::restore);
        l.cooldowns().forEach(copy::restoreCooldown);
        var other = new Key("epoch","other",Kind.DIRECT_DEATH);
        String lure = copy.issue(other,Guess.NONE,EchoMode.ITEM,17).orElseThrow().token();
        assert copy.spawned(lure,18) && copy.place(lure,19).isPresent();
        assert !copy.consume(lure, "epoch", 35) && copy.consume(lure, "epoch", 36);
        assert copy.issue(key,Guess.WATCH,EchoMode.ITEM,2414).isEmpty();
        copy.expire(19000);
        assert copy.entries().isEmpty() && copy.cooldowns().isEmpty();
        assert copy.issue(key,Guess.WATCH,EchoMode.ITEM,19000).isPresent();
        var second = new Key("epoch","settlement",Kind.RESEARCH_SETTLED);
        String t = copy.issue(second,Guess.PASSAGE,EchoMode.ITEM,0).orElseThrow().token();
        assert copy.spawned(t,1);
        assert copy.place(t,17999).orElseThrow().deadline() == 18000 && !copy.consume(t,"epoch",18000);
        String record = copy.issue(new Key("epoch2","incarnation",Kind.DIRECT_DEATH),Guess.RETREAT,EchoMode.RECORD_ONLY,2)
                .orElseThrow().token();
        assert !copy.spawned(record,2) && copy.place(record,3).isEmpty();
        assert copy.read(record,EchoMode.RECORD_ONLY,3).isPresent() && copy.read(record,EchoMode.RECORD_ONLY,3).isEmpty();
        System.out.println("Echo death/settlement, scope, restore, orphan, replay, expiry, lure, record_only OK");
    }
    private static void cues() throws Exception {
        var calls = new java.util.ArrayList<String>();
        var service = new FeedbackServiceImpl(new FeedbackServiceImpl.Port() {
            public void send(Cue cue, String ref, long tick) { calls.add(cue + "/" + ref); }
            public void finish(long tick) {}
            public void issue(String key, String ref, long tick) {}
        });
        service.firstReceipt("mind1",10);
        service.firstReceipt("mind2",10);
        service.cue(Cue.FIRST_RECEIPT,"soldier",20);
        assert calls.equals(List.of("FIRST_RECEIPT/mind1","FIRST_RECEIPT/mind2"));
        assert Guess.from(null) == Guess.NONE && !Guess.NONE.display().contains("母皇");
        assert Guess.from(Evidence.WITHDRAWAL_SEEN) == Guess.RETREAT;
        var root = Files.createTempDirectory("echo-config");
        var file = root.resolve("matriarchwill-common.toml");
        assert EchoStartup.read(file,EchoMode.ITEM) == EchoMode.ITEM && Files.notExists(file);
        var content = "# item\nmycelial_echo_mode = 'record_only' # private\n";
        Files.writeString(file,content);
        assert EchoStartup.read(file,EchoMode.ITEM) == EchoMode.RECORD_ONLY && Files.readString(file).equals(content);
        System.out.println("PASS Q-01 R07 R34 R35 R57 cooldown, expiry, first receipt, startup mode and evidence");
    }
    public static void main(String[] args) throws Exception { gate(); ledger(); cues(); }
}
