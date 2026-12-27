package dev.matriarchwill.core;

import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import dev.matriarchwill.core.Protocol.PublicError;
import static dev.matriarchwill.core.Protocol.*;

/**
 * Immutable domain values and explicit schema-1 codecs. Never serialize these records with
 * reflective Gson: long values on the bridge must be decimal strings. JSON trees are copied
 * on ingress and egress. Internal amounts always use FIXED_SCALE units per point.
 */
public final class Envelope {
    private Envelope() {}

    /** Internal idempotency scope. Epochs are supplied by the bridge, never by tool arguments. */
    public record ReignScopes(String worldKey, String sessionEpoch, String queenEpoch) {
        public ReignScopes {
            require(worldKey != null && !worldKey.isBlank());
            id(sessionEpoch);
            id(queenEpoch);
        }
    }

    /** Optimistic lock. A new order starts at revision zero. */
    public record OrderCursor(String orderId, int expectedRev) {
        public OrderCursor {
            id(orderId);
            require(expectedRev >= 0);
        }
    }

    /** The order pair and the half-open execution window are optional, each as a pair. */
    public record ToolRequest(String sessionEpoch, String requestId, String op, String orderId,
                              Integer expectedRev, Long startTick, Long endTick, long expiresTick,
                              long capB, long capE, JsonObject args) {
        public ToolRequest {
            id(sessionEpoch);
            id(requestId);
            id(op);
            require((orderId == null) == (expectedRev == null));
            if (orderId != null) new OrderCursor(orderId, expectedRev);
            require((startTick == null) == (endTick == null));
            if (startTick != null) require(startTick >= 0 && startTick < endTick);
            require(expiresTick >= 0 && capB >= 0 && capE >= 0);
            args = copy(args);
        }

        public int schema() { return SCHEMA; }
        public String kind() { return "tool_request"; }
        @Override public JsonObject args() { return args.deepCopy(); }

        public JsonObject toJson() {
            JsonObject out = header(kind(), sessionEpoch, requestId);
            out.addProperty("op", op);
            if (orderId != null) {
                out.addProperty("order_id", orderId);
                out.addProperty("expected_rev", expectedRev);
            }
            if (startTick != null) {
                out.addProperty("start_tick", encodeTick(startTick));
                out.addProperty("end_tick", encodeTick(endTick));
            }
            out.addProperty("expires_tick", encodeTick(expiresTick));
            out.addProperty("cap_b", encodeFixed(capB));
            out.addProperty("cap_e", encodeFixed(capE));
            out.add("args", args());
            return out;
        }

        public static ToolRequest parse(byte[] bytes) { return fromJson(Protocol.parse(bytes)); }
        public static ToolRequest parse(String json) { return fromJson(Protocol.parse(json)); }

        public static ToolRequest fromJson(JsonObject in) {
            only(in, "schema", "kind", "session_epoch", "request_id", "op", "order_id",
                    "expected_rev", "start_tick", "end_tick", "expires_tick", "cap_b", "cap_e", "args");
            checkHeader(in, "tool_request");
            return new ToolRequest(id(in, "session_epoch"), id(in, "request_id"), id(in, "op"),
                    in.has("order_id") ? id(in, "order_id") : null, optionalInt(in, "expected_rev"),
                    optionalTick(in, "start_tick"), optionalTick(in, "end_tick"), tick(in, "expires_tick"),
                    amount(in, "cap_b"), amount(in, "cap_e"), object(in, "args"));
        }

        @Override public String toString() { return "ToolRequest[" + requestId + ", " + op + "]"; }
    }

    /** Null stage flags mean unknown. An absent timestamp never implies completion. */
    public record ToolResult(String sessionEpoch, String requestId, boolean accepted, Boolean delivered,
                             Boolean applied, Boolean observed, boolean replay, Integer rev, long chargedB,
                             long chargedE, float heatDelta, Long receivedTick, Long deliveredTick,
                             PublicError error, JsonObject publicResult, JsonObject privateResult) {
        public ToolResult {
            id(sessionEpoch);
            id(requestId);
            checkOutcome(accepted, rev, chargedB, chargedE, heatDelta, error);
            require(receivedTick == null || receivedTick >= 0);
            require(deliveredTick == null || (Boolean.TRUE.equals(delivered) && deliveredTick >= 0
                    && (receivedTick == null || receivedTick <= deliveredTick)));
            publicResult = copy(publicResult);
            privateResult = copy(privateResult);
        }

        public int schema() { return SCHEMA; }
        public String kind() { return "tool_result"; }
        @Override public JsonObject publicResult() { return publicResult.deepCopy(); }
        @Override public JsonObject privateResult() { return privateResult.deepCopy(); }

        /** Replays retain the original receipt values. They never trigger an additional debit. */
        public static ToolResult of(ToolRequest request, ToolOutcome outcome, boolean replay,
                                    Long receivedTick, Long deliveredTick) {
            return new ToolResult(request.sessionEpoch, request.requestId, outcome.accepted,
                    outcome.delivered, outcome.applied, outcome.observed, replay, outcome.rev,
                    outcome.chargedB, outcome.chargedE, outcome.heatDelta, receivedTick, deliveredTick,
                    outcome.error, outcome.publicResult, outcome.privateResult);
        }

        /** Only this projection is eligible for further public redaction. */
        public JsonObject toPublicJson() {
            JsonObject out = header(kind(), sessionEpoch, requestId);
            out.addProperty("accepted", accepted);
            if (delivered != null) out.addProperty("delivered", delivered);
            if (applied != null) out.addProperty("applied", applied);
            if (observed != null) out.addProperty("observed", observed);
            out.addProperty("replay", replay);
            if (rev != null) out.addProperty("rev", rev);
            out.addProperty("charged_b", encodeFixed(chargedB));
            out.addProperty("charged_e", encodeFixed(chargedE));
            out.addProperty("heat_delta", heatDelta);
            if (receivedTick != null) out.addProperty("received_tick", encodeTick(receivedTick));
            if (deliveredTick != null) out.addProperty("delivered_tick", encodeTick(deliveredTick));
            if (error == null) out.add("error", JsonNull.INSTANCE);
            else out.addProperty("error", error.code());
            out.add("public_result", publicResult());
            return out;
        }

        /** Private outbox only, after the current reign has been reauthorized. */
        public JsonObject toJson() {
            JsonObject out = toPublicJson();
            out.add("private_result", privateResult());
            return out;
        }

        public static ToolResult parse(byte[] bytes) { return fromJson(Protocol.parse(bytes)); }
        public static ToolResult parse(String json) { return fromJson(Protocol.parse(json)); }

        public static ToolResult fromJson(JsonObject in) {
            only(in, "schema", "kind", "session_epoch", "request_id", "accepted", "delivered",
                    "applied", "observed", "replay", "rev", "charged_b", "charged_e", "heat_delta",
                    "received_tick", "delivered_tick", "error", "public_result", "private_result");
            checkHeader(in, "tool_result");
            PublicError code = in.has("error") && !in.get("error").isJsonNull()
                    ? PublicError.fromCode(string(in, "error")) : null;
            return new ToolResult(id(in, "session_epoch"), id(in, "request_id"), flag(in, "accepted"),
                    optionalFlag(in, "delivered"), optionalFlag(in, "applied"), optionalFlag(in, "observed"),
                    flag(in, "replay"), optionalInt(in, "rev"), amount(in, "charged_b"), amount(in, "charged_e"),
                    reading(in, "heat_delta"), optionalTick(in, "received_tick"), optionalTick(in, "delivered_tick"),
                    code, object(in, "public_result"), in.has("private_result") ? object(in, "private_result") : new JsonObject());
        }

        @Override public String toString() { return "ToolResult[" + requestId + ", " + accepted + "]"; }
    }

    /** Read-only quote including the latest permissible reuse tick (exclusive). */
    public record ToolQuote(long costB, long costE, float heatDelta, long expiresTick,
                            PublicError error, JsonObject details) {
        public ToolQuote {
            require(costB >= 0 && costE >= 0 && expiresTick >= 0 && Float.isFinite(heatDelta) && heatDelta >= 0);
            details = copy(details);
        }

        public boolean permitted() { return error == null; }
        @Override public JsonObject details() { return details.deepCopy(); }

        public static ToolQuote free(long expiresTick) {
            return new ToolQuote(0, 0, 0, expiresTick, null, new JsonObject());
        }

        public static ToolQuote denied(PublicError error) {
            require(error != null);
            return new ToolQuote(0, 0, 0, 0, error, new JsonObject());
        }
    }

    /** Ledger ticket, never an externally supplied authorization or an actual debit. */
    public record BudgetReservation(String reservationId, String requestId, long reservedB,
                                    long reservedE, long expiresTick) {
        public BudgetReservation {
            id(reservationId);
            id(requestId);
            require(reservedB >= 0 && reservedE >= 0 && expiresTick >= 0);
        }
    }

    /** Handler result before the bridge attaches request identity, timestamps and replay state. */
    public record ToolOutcome(boolean accepted, Boolean delivered, Boolean applied, Boolean observed,
                              Integer rev, long chargedB, long chargedE, float heatDelta, PublicError error,
                              JsonObject publicResult, JsonObject privateResult) {
        public ToolOutcome {
            checkOutcome(accepted, rev, chargedB, chargedE, heatDelta, error);
            publicResult = copy(publicResult);
            privateResult = copy(privateResult);
        }

        @Override public JsonObject publicResult() { return publicResult.deepCopy(); }
        @Override public JsonObject privateResult() { return privateResult.deepCopy(); }
        @Override public String toString() { return "ToolOutcome[" + accepted + ", " + error + "]"; }

        public static ToolOutcome rejected(PublicError error) {
            return new ToolOutcome(false, null, null, null, null, 0, 0, 0, error, new JsonObject(), new JsonObject());
        }
    }

    private static void checkOutcome(boolean accepted, Integer rev, long b, long e, float heat, PublicError error) {
        require(rev == null || rev >= 0);
        require(b >= 0 && e >= 0 && Float.isFinite(heat) && heat >= 0);
        require(accepted || (error != null && b == 0 && e == 0 && heat == 0));
    }

    private static JsonObject header(String kind, String epoch, String request) {
        var obj = new JsonObject();
        obj.addProperty("schema", SCHEMA);
        obj.addProperty("kind", kind);
        obj.addProperty("session_epoch", epoch);
        obj.addProperty("request_id", request);
        return obj;
    }

    private static void checkHeader(JsonObject in, String kind) {
        require(integer(in, "schema") == SCHEMA && kind.equals(string(in, "kind")));
    }

    private static JsonObject copy(JsonObject value) {
        require(value != null);
        return value.deepCopy();
    }

    private static Integer optionalInt(JsonObject in, String key) { return in.has(key) ? integer(in, key) : null; }
    private static Boolean optionalFlag(JsonObject in, String key) { return in.has(key) ? flag(in, key) : null; }
    private static Long optionalTick(JsonObject in, String key) { return in.has(key) ? tick(in, key) : null; }
}
