package dev.matriarchwill.core;

import com.google.gson.*;
import dev.matriarchwill.core.Envelope.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import static dev.matriarchwill.core.Protocol.*;

/** One server thread, private save only. Never evict a debit just because the agent is busy. */
public final class IdempotencyLedger {
    private record Key(String world, String queen, String id) {}
    private record Entry(String fingerprint, ToolResult result, boolean pruned) {}
    // Keep the immutable debit/fingerprint forever. Only recent payloads may be re-authorized.
    static final int MAX_DETAILS = 128;
    static final long DETAIL_TICKS = 1200;
    private final LinkedHashSet<Key> details = new LinkedHashSet<>();
    // Only zero-effect refusals and free read-only receipts can leave the ledger entirely.
    private final LinkedHashSet<Key> temporary = new LinkedHashSet<>();
    private final Map<Key, Entry> tickets = new LinkedHashMap<>();
    private final Map<Key, Integer> revisions = new HashMap<>();
    private final Set<Key> frozen = new HashSet<>();
    private final Set<Key> awaiting = new HashSet<>();
    private final Map<Key, Lease> leases = new LinkedHashMap<>();

    record Lease(String order, String operation, long deadline, BudgetReservation hold) {}

    void track(ReignScopes scopes, ToolRequest request, ToolOutcome outcome, BudgetReservation hold) {
        // A confirmed production queue owns its reservation through the native result.
        // An admission deadline cannot release a live carrier or a pending-review attempt.
        if (outcome.error() == PublicError.PENDING_REVIEW) {
            pending(scopes, request, request.orderId() == null ? null : new OrderCursor(request.orderId(), request.expectedRev()), hold);
            return;
        }
        boolean order = request.op().equals("order_force") || request.op().equals("bombard_point");
        boolean deferred = hold != null && (outcome.chargedB() < hold.reservedB()
                || outcome.chargedE() < hold.reservedE()) && !Boolean.TRUE.equals(outcome.applied());
        if (!order && !deferred) return;
        long deadline = request.endTick() == null ? request.expiresTick() : Math.min(request.endTick(), request.expiresTick());
        if (deferred) deadline = Math.min(deadline, hold.expiresTick());
        leases.put(key(scopes, request.requestId()), new Lease(request.orderId(), request.op(), deadline, deferred ? hold : null));
    }

    /** Expire before income/admission. Never release a ticket whose native side is still uncertain. */
    void expire(ReignScopes scopes, long now, boolean revoke, java.util.function.Consumer<Lease> cancel) {
        for (var key : List.copyOf(temporary)) {
            if (key.world.equals(scopes.worldKey()) && key.queen.equals(scopes.queenEpoch())
                    && (revoke || expired(scopes, tickets.get(key).result, now))) discard(key);
        }
        for (var key : List.copyOf(details)) {
            var tick = tickets.get(key).result.receivedTick();
            if (tick == null || now - tick >= DETAIL_TICKS || revoke && key.world.equals(scopes.worldKey())
                    && key.queen.equals(scopes.queenEpoch())) prune(key);
        }
        for (var entry : List.copyOf(leases.entrySet())) {
            Key key = entry.getKey();
            Lease lease = entry.getValue();
            if (!key.world.equals(scopes.worldKey()) || !key.queen.equals(scopes.queenEpoch())
                    || !revoke && now < lease.deadline) continue;
            if (lease.deadline == Long.MAX_VALUE && lease.order != null && needsReview(scopes, lease.order)) continue;
            // The bombardment state machine knows how to preserve only the ambiguous rounds.
            if (lease.order != null && needsReview(scopes, lease.order) && !lease.operation.equals("bombard_point")) continue;
            cancel.accept(lease);
            leases.remove(key);
        }
    }

    void pending(ReignScopes scope, ToolRequest request, OrderCursor cursor, BudgetReservation hold) {
        String owner = cursor == null ? request.requestId() : cursor.orderId();
        freeze(scope, owner);
        leases.put(key(scope, request.requestId()), new Lease(owner, request.op(), Long.MAX_VALUE, hold));
    }

    public void awaitingEntity(ReignScopes scopes, String order) { awaiting.add(key(scopes, order)); }
    public void verified(ReignScopes scopes, String order) { awaiting.remove(key(scopes, order)); }

    private static Key key(ReignScopes scope, String ref) {
        return new Key(scope.worldKey(), scope.queenEpoch(), id(ref));
    }

    /** Ignore transport rotation and object key order, preserve array order and precise numbers. */
    static String fingerprint(ToolRequest request) {
        var tree = request.toJson();
        tree.remove("session_epoch");
        try {
            byte[] bytes = sorted(tree).toString().getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    private static JsonElement sorted(JsonElement node) {
        if (node.isJsonObject()) {
            var out = new JsonObject();
            var obj = node.getAsJsonObject();
            for (String name : new TreeSet<>(obj.keySet())) out.add(name, sorted(obj.get(name)));
            return out;
        }
        if (node.isJsonArray()) {
            var out = new JsonArray();
            node.getAsJsonArray().forEach(item -> out.add(sorted(item)));
            return out;
        }
        if (node.isJsonPrimitive() && node.getAsJsonPrimitive().isNumber())
            return new JsonPrimitive(node.getAsBigDecimal().stripTrailingZeros());
        return node;
    }

    ToolResult lookup(ReignScopes scopes, String request, String hash, long now) {
        var key = key(scopes, request);
        Entry entry = tickets.get(key);
        if (entry == null) return null;
        if (temporary.contains(key) && expired(scopes, entry.result, now)) {
            discard(key);
            return null;
        }
        require(entry.fingerprint.equals(hash));
        var received = entry.result.receivedTick();
        if (details.contains(key) && (received == null || now - received >= DETAIL_TICKS)) {
            prune(key);
            entry = tickets.get(key);
        }
        if (!entry.pruned) return entry.result;
        var error = entry.result.error() == PublicError.PENDING_REVIEW ? PublicError.PENDING_REVIEW : PublicError.NOT_AVAILABLE;
        return ToolPipeline.rejection(scopes, request, now, error);
    }

    private static boolean expired(ReignScopes scopes, ToolResult r, long now) {
        return !scopes.sessionEpoch().equals(r.sessionEpoch()) || r.receivedTick() == null
                || now - r.receivedTick() >= DETAIL_TICKS;
    }

    private void discard(Key key) {
        temporary.remove(key);
        details.remove(key);
        tickets.remove(key);
    }

    private static boolean free(ToolResult r) {
        return r.error() != PublicError.PENDING_REVIEW && r.chargedB() == 0 && r.chargedE() == 0
                && r.heatDelta() == 0 && r.rev() == null;
    }

    private void rememberTemporary(Key key) {
        temporary.add(key);
        if (temporary.size() > MAX_DETAILS) discard(temporary.iterator().next());
    }

    void record(ReignScopes scopes, String hash, ToolResult result, boolean mutates) {
        Key key = key(scopes, result.requestId());
        insert(key, new Entry(hash, result, false));
        if (free(result) && (!result.accepted() || !mutates) && !leases.containsKey(key))
            rememberTemporary(key);
    }

    private void insert(Key key, Entry entry) {
        require(tickets.putIfAbsent(key, entry) == null);
        if (!entry.pruned && (entry.result.privateResult().size() > 0 || entry.result.publicResult().size() > 0)) {
            details.add(key);
            if (details.size() > MAX_DETAILS) prune(details.iterator().next());
        }
    }

    private void prune(Key key) {
        details.remove(key);
        var entry = tickets.get(key);
        var r = entry.result;
        var receipt = new ToolResult(r.sessionEpoch(), r.requestId(), r.accepted(), r.delivered(), r.applied(),
                r.observed(), r.replay(), r.rev(), r.chargedB(), r.chargedE(), r.heatDelta(), r.receivedTick(),
                r.deliveredTick(), r.error(), new JsonObject(), new JsonObject());
        tickets.put(key, new Entry(entry.fingerprint, receipt, true));
    }

    public int revision(ReignScopes scopes, String order) {
        return revisions.getOrDefault(key(scopes, order), 0);
    }

    void advance(ReignScopes scopes, String order, int revision) {
        revisions.put(key(scopes, order), revision);
    }

    public void freeze(ReignScopes scopes, String order) { frozen.add(key(scopes, order)); }
    public boolean needsReview(ReignScopes scopes, String order) {
        var key = key(scopes, order);
        return frozen.contains(key) || awaiting.contains(key);
    }
    public int size() { return tickets.size(); }

    /** Save one independent row per receipt/order. The aggregate is not a wire envelope. */
    public JsonObject save() {
        var data = new JsonObject();
        var receipts = new JsonArray();
        tickets.forEach((key, entry) -> {
            if (temporary.contains(key)) return; // session-only, never serialize free read bodies
            var row = row(key);
            row.addProperty("fingerprint", entry.fingerprint);
            if (entry.pruned) row.addProperty("pruned", true);
            row.add("result", entry.pruned ? entry.result.toPublicJson() : entry.result.toJson());
            receipts.add(row);
        });
        var orders = new JsonArray();
        var keys = new HashSet<>(revisions.keySet());
        keys.addAll(frozen);
        keys.addAll(awaiting);
        for (var key : keys) {
            var row = row(key);
            row.addProperty("rev", revisions.getOrDefault(key, 0));
            row.addProperty("needs_review", frozen.contains(key));
            row.addProperty("awaiting_entity", awaiting.contains(key));
            orders.add(row);
        }
        data.add("receipts", receipts);
        data.add("orders", orders);
        var pending = new JsonArray();
        leases.forEach((key, lease) -> {
            var item = row(key);
            item.addProperty("op", lease.operation);
            item.addProperty("deadline", encodeTick(lease.deadline));
            if (lease.order != null) item.addProperty("order_id", lease.order);
            if (lease.hold != null) {
                item.addProperty("reservation_id", lease.hold.reservationId());
                item.addProperty("reserved_b", encodeFixed(lease.hold.reservedB()));
                item.addProperty("reserved_e", encodeFixed(lease.hold.reservedE()));
                item.addProperty("expires_tick", encodeTick(lease.hold.expiresTick()));
            }
            pending.add(item);
        });
        data.add("leases", pending);
        return data;
    }

    private static JsonObject row(Key key) {
        var row = new JsonObject();
        row.addProperty("world_key", key.world);
        row.addProperty("queen_epoch", key.queen);
        row.addProperty("id", key.id);
        return row;
    }

    private static Key key(JsonObject row) {
        return new Key(string(row, "world_key"), id(row, "queen_epoch"), id(row, "id"));
    }

    public static IdempotencyLedger restore(JsonObject data) {
        var ledger = new IdempotencyLedger();
        for (var item : data.getAsJsonArray("receipts")) {
            var row = item.getAsJsonObject();
            var result = ToolResult.fromJson(object(row, "result"));
            require(result.requestId().equals(id(row, "id")));
            ledger.insert(key(row), new Entry(string(row, "fingerprint"), result, row.has("pruned") && flag(row,"pruned")));
        }
        for (var item : data.getAsJsonArray("orders")) {
            var row = item.getAsJsonObject();
            require(ledger.revisions.putIfAbsent(key(row), integer(row, "rev")) == null);
            if (flag(row, "needs_review")) ledger.frozen.add(key(row));
            if (flag(row, "awaiting_entity")) ledger.awaiting.add(key(row));
        }
        for (var item : data.getAsJsonArray("leases")) {
            var row = item.getAsJsonObject();
            BudgetReservation hold = row.has("reservation_id") ? new BudgetReservation(id(row,"reservation_id"),
                    id(row,"id"), amount(row,"reserved_b"), amount(row,"reserved_e"), tick(row,"expires_tick")) : null;
            var lease = new Lease(row.has("order_id") ? id(row,"order_id") : null, id(row,"op"), tick(row,"deadline"), hold);
            require(ledger.leases.putIfAbsent(key(row), lease) == null);
        }
        // Old successes have no operation metadata. Keep them even at zero price.
        for (var item : data.getAsJsonArray("receipts")) {
            var row = item.getAsJsonObject();
            var key = key(row);
            var r = ledger.tickets.get(key).result;
            if (free(r) && (!r.accepted() || row.has("temporary") && flag(row,"temporary"))
                    && !ledger.leases.containsKey(key)) ledger.rememberTemporary(key);
        }
        return ledger;
    }
}
