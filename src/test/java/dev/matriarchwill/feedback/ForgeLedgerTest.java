package dev.matriarchwill.feedback;

import dev.matriarchwill.core.EchoMode;
import dev.matriarchwill.feedback.FeedbackServiceImpl.*;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;

public final class ForgeLedgerTest {
    public static void main(String[] args) {
        var data = new EchoLedgerData();
        var key = new Key("reign","member",Kind.DIRECT_DEATH);
        String token = data.issue(key,Guess.WATCH,EchoMode.ITEM,1).orElseThrow().token();
        assert data.spawned(token,2) && data.isDirty();
        var saved = data.save(new CompoundTag());
        var copy = EchoLedgerData.load(saved);
        assert copy.issue(key,Guess.WATCH,EchoMode.ITEM,3).isEmpty();
        assert copy.read(token,EchoMode.ITEM,4).isPresent();
        assert EchoLedgerData.load(copy.save(new CompoundTag())).read(token,EchoMode.ITEM,5).isEmpty();
        saved.getList("entries",Tag.TAG_COMPOUND).getCompound(0).putString("guess","bad");
        var broken = EchoLedgerData.load(saved);
        assert broken.issue(key,Guess.WATCH,EchoMode.ITEM,5).isEmpty();
        assert saved.equals(broken.save(new CompoundTag()));
        System.out.println("Forge mw_echo_v1 CompoundTag roundtrip, duplicate and corrupt quarantine OK");
    }
}
