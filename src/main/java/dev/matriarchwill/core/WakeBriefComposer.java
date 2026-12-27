package dev.matriarchwill.core;

import com.google.gson.*;
import dev.matriarchwill.core.OverviewToolHandlers.Totals;
import static dev.matriarchwill.core.Protocol.*;

/** Coalesces changes into a single wake. Free-form reasons and hypotheses stay behind schedule_wakeup/read. */
public final class WakeBriefComposer {
    static final int MAX_BYTES = 2048;
    static final int MAX_ENTRIES = 4;
    private String lastSession;
    private boolean low, gap;
    private int sequence;
    private JsonObject latest = new JsonObject();

    public JsonObject compose(Envelope.ReignScopes scope, boolean active, long now, Totals totals,
                              OverviewToolHandlers overview) {
        boolean first = !scope.sessionEpoch().equals(lastSession);
        if (!active) {
            if (first || !latest.has("wake") || flag(latest, "wake")) {
                lastSession = scope.sessionEpoch();
                latest = new JsonObject();
                latest.addProperty("schema", SCHEMA);
                latest.addProperty("session_epoch", lastSession);
                latest.addProperty("queen_epoch", scope.queenEpoch());
                latest.addProperty("tick", encodeTick(now));
                latest.addProperty("wake", false);
            }
            return latest.deepCopy();
        }
        boolean lowB = totals.capB() > 0 && totals.vaultB() - totals.reservedB() <= totals.capB() / 100;
        boolean lowE = totals.capE() > 0 && totals.energy() - totals.reservedE() <= totals.capE() / 100;
        boolean lowChanged = (lowB || lowE) && !low;
        boolean timer = overview.due(now);
        low = lowB || lowE;
        if (!first && !timer && !lowChanged && overview.newCount() == 0
                && (gap || !overview.gap())) return latest.deepCopy();
        lastSession = scope.sessionEpoch();
        gap = overview.gap();
        latest = new JsonObject();
        latest.addProperty("schema", SCHEMA);
        latest.addProperty("session_epoch", lastSession);
        latest.addProperty("queen_epoch", scope.queenEpoch());
        latest.addProperty("tick", encodeTick(now));
        latest.addProperty("wake", true);
        latest.addProperty("wake_id", "wake_" + ++sequence);
        var reasons = new JsonArray();
        if (first) reasons.add("reign_active");
        if (timer) { reasons.add("scheduled"); overview.fired(); }
        if (lowChanged) reasons.add("low_balance");
        if (gap) reasons.add("gap");
        if (overview.newCount() > 0) reasons.add("new_entries");
        latest.add("reasons", reasons);
        latest.addProperty("catalog_total", overview.total());
        latest.addProperty("new_count", overview.newCount());
        latest.addProperty("gap", gap);
        var entries = overview.takeNew();
        latest.add("new_entries", entries);
        latest.addProperty("entry_budget", MAX_ENTRIES);
        latest.addProperty("byte_budget", MAX_BYTES);
        latest.addProperty("low_b", lowB);
        latest.addProperty("low_e", lowE);
        latest.add("balance", totals.summary());
        latest.addProperty("summary", "账目为定点整数，120000 单位为一点，余额须扣除预留。目录只列新送达索引，完整分页用 catalog，缺口不代表没有事件。定时原因与待验证假设用 schedule_wakeup 的 read 读取。未确认送达、执行或观察的阶段请勿推断为成功。");
        int count = integer(latest, "new_count");
        while (true) {
            boolean truncated = entries.size() < count;
            latest.addProperty("truncated", truncated);
            latest.addProperty("gap", gap || truncated);
            if (entries.size() <= MAX_ENTRIES && latest.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= MAX_BYTES) break;
            if (entries.isEmpty()) { latest.remove("summary"); break; }
            entries.remove(entries.size() - 1);
        }
        return latest.deepCopy();
    }
}
