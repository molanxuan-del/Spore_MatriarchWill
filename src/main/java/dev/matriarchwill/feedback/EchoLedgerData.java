package dev.matriarchwill.feedback;

import dev.matriarchwill.core.EchoMode;
import dev.matriarchwill.feedback.FeedbackServiceImpl.*;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/** Private overworld ledger. Damaged data stays quarantined, never reissued as a new ledger. */
public final class EchoLedgerData extends SavedData {
    public static final String KEY = "mw_echo_v1";
    private final Ledger ledger = new Ledger(this::setDirty);
    private CompoundTag damaged;
    private final Map<String, Lure> lures = new HashMap<>();
    private record Lure(String queenEpoch, String dimension, BlockPos pos) {}
    private long lastSweep = -1;

    void expire(long now) {
        if (damaged != null || now <= lastSweep) return;
        lastSweep = now;
        ledger.expire(now);
        if (lures.keySet().removeIf(token -> !ledger.placed(token))) setDirty();
    }

    public static EchoLedgerData get(MinecraftServer server) {
        if (!server.isSameThread()) throw new IllegalStateException("echo thread");
        return server.overworld().getDataStorage().computeIfAbsent(EchoLedgerData::load, EchoLedgerData::new, KEY);
    }
    Optional<Entry> issue(Key key, Guess guess, EchoMode mode, long now) {
        expire(now);
        return damaged == null ? ledger.issue(key, guess, mode, now) : Optional.empty();
    }
    boolean spawned(String token, long now) { return damaged == null && ledger.spawned(token, now); }
    Optional<String> read(String token, EchoMode mode, long now) {
        return damaged == null ? ledger.read(token, mode, now) : Optional.empty();
    }
    boolean place(String token, ServerLevel level, BlockPos pos, long now) {
        if (damaged != null) return false;
        var placed = ledger.place(token, now);
        if (placed.isEmpty()) return false;
        lures.put(token, new Lure(placed.get().key().queenEpoch(), level.dimension().location().toString(), pos.immutable()));
        return true;
    }

    /** Caller provides one authorized, online receiver. Never load a chunk or search for minds. */
    public boolean receive(ServerLevel level, BlockPos mind, int radius) {
        return receive(level,mind,radius,null);
    }
    public boolean receive(ServerLevel level, BlockPos mind, int radius, String queenEpoch) {
        if (damaged != null || queenEpoch == null || queenEpoch.isBlank() || radius < 0 || radius > 128
                || !level.getChunkSource().hasChunk(mind.getX() >> 4, mind.getZ() >> 4)) return false;
        long now = level.getServer().overworld().getGameTime();
        expire(now);
        var it = lures.entrySet().iterator();
        while (it.hasNext()) {
            var line = it.next();
            Lure lure = line.getValue();
            if (!lure.queenEpoch.equals(queenEpoch) || !lure.dimension.equals(level.dimension().location().toString())
                    || lure.pos.distSqr(mind) > (double) radius * radius
                    || !level.getChunkSource().hasChunk(lure.pos.getX() >> 4, lure.pos.getZ() >> 4)) continue;
            if (ledger.consume(line.getKey(), queenEpoch, now)) {
                it.remove();
                return true;
            }
        }
        return false;
    }

    static EchoLedgerData load(CompoundTag tag) {
        var data = new EchoLedgerData();
        try {
            if (tag.getInt("version") != 1 || !tag.contains("entries", Tag.TAG_LIST))
                throw new IllegalArgumentException("version");
            ListTag rows = tag.getList("entries", Tag.TAG_COMPOUND);
            if (rows.size() != ((ListTag) tag.get("entries")).size()) throw new IllegalArgumentException("rows");
            if (tag.contains("cooldowns")) {
                ListTag timers = tag.getList("cooldowns", Tag.TAG_COMPOUND);
                if (timers.size() != ((ListTag) tag.get("cooldowns")).size()) throw new IllegalArgumentException("timers");
                for (Tag timer : timers) {
                    var n = (CompoundTag) timer;
                    if (!n.contains("until", Tag.TAG_LONG)) throw new IllegalArgumentException("until");
                    data.ledger.restoreCooldown(n.getString("epoch"), n.getLong("until"));
                }
            }
            for (Tag row : rows) {
                var n = (CompoundTag) row;
                Key key = new Key(n.getString("epoch"), n.getString("source"), Kind.valueOf(n.getString("kind")));
                Entry e = new Entry(key, n.getString("token"), Guess.valueOf(n.getString("guess")),
                        EchoMode.valueOf(n.getString("mode")), Phase.valueOf(n.getString("phase")), n.getLong("deadline"));
                data.ledger.restore(e);
                if (e.phase() == Phase.PLACED && n.contains("pos", Tag.TAG_LONG))
                    data.lures.put(e.token(), new Lure(key.queenEpoch(), n.getString("dimension"), BlockPos.of(n.getLong("pos"))));
            }
        } catch (RuntimeException malformed) {
            data.damaged = tag.copy();
        }
        return data;
    }

    @Override public CompoundTag save(CompoundTag tag) {
        if (damaged != null) return damaged.copy();
        tag.putInt("version", 1);
        ListTag rows = new ListTag();
        for (Entry e : ledger.entries()) {
            var n = new CompoundTag();
            n.putString("epoch", e.key().queenEpoch());
            n.putString("source", e.key().source());
            n.putString("kind", e.key().kind().name());
            n.putString("token", e.token());
            n.putString("guess", e.guess().name());
            n.putString("mode", e.mode().name());
            n.putString("phase", e.phase().name());
            n.putLong("deadline", e.deadline());
            Lure lure = lures.get(e.token());
            if (lure != null) {
                n.putString("dimension", lure.dimension);
                n.putLong("pos", lure.pos.asLong());
            }
            rows.add(n);
        }
        tag.put("entries", rows);
        ListTag timers = new ListTag();
        ledger.cooldowns().forEach((epoch, until) -> {
            var timer = new CompoundTag();
            timer.putString("epoch", epoch);
            timer.putLong("until", until);
            timers.add(timer);
        });
        tag.put("cooldowns", timers);
        return tag;
    }
}
