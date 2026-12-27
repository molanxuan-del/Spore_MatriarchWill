package dev.matriarchwill.core;

import com.google.gson.*;
import dev.matriarchwill.api.*;
import dev.matriarchwill.core.Envelope.*;
import dev.matriarchwill.forge.SessionAuthManager;
import dev.matriarchwill.registry.*;
import java.util.*;
import static dev.matriarchwill.core.Protocol.*;
import static dev.matriarchwill.core.Protocol.PublicError.*;

/** The sole admission/commit boundary. All ports, including read probes, are server-thread only. */
public final class ToolPipeline {
    public interface Gates {
        default boolean capable(ToolContext ctx) { return true; }
        default boolean renderer(ToolContext ctx) { return false; }
        /** Must revalidate evidence ownership, lifetime and access for private rereads. */
        default boolean canReplay(ToolContext ctx, ToolResult receipt) {
            return ctx.request().op().equals("schedule_wakeup") || receipt.privateResult().size() == 0;
        }
        /** Pure probe, independent of the native consuming method. */
        default boolean heatFits(ToolContext ctx, float delta) { return delta == 0; }
        default boolean applyHeat(ToolContext ctx, float delta) { return delta == 0; }
        /** Reverse only confirmed debits of an image that never became public. */
        default boolean undoImageCharge(ToolContext ctx,long energy,float heat) { return energy==0 && heat==0; }
    }

    /** Native limits belong to the adapter, not a hard-coded heat constant in the core. */
    public static class NativeGates implements Gates {
        private final ModAdapter adapter;
        private final java.util.function.Supplier<Optional<Object>> owner;
        private final java.util.function.DoubleSupplier limit;
        private final VisionService vision;

        public NativeGates(ModAdapter adapter, java.util.function.Supplier<Optional<Object>> owner,
                           java.util.function.DoubleSupplier limit, VisionService vision) {
            this.adapter = adapter;
            this.owner = owner;
            this.limit = limit;
            this.vision = vision;
        }

        @Override public boolean renderer(ToolContext ctx) { return vision != null && vision.rendererAvailable(); }

        @Override public boolean heatFits(ToolContext ctx, float delta) {
            ctx.world().requireMainThread();
            double cap = limit.getAsDouble();
            if (!Double.isFinite(cap) || !adapter.isAvailable()) return false;
            return owner.get().flatMap(adapter::readMatriarchHeat)
                    .filter(current -> Float.isFinite(current) && current >= 0 && current + (double) delta <= cap)
                    .isPresent();
        }

        @Override public boolean applyHeat(ToolContext ctx, float delta) {
            ctx.world().requireMainThread();
            return owner.get().map(queen -> adapter.tryAddMatriarchHeat(queen, delta)).orElse(false);
        }
    }

    private final ToolRegistry tools;
    private final GovernanceProvider config;
    private final SessionAuthManager auth;
    private final WorldBridgePort world;
    private final EventBusSink events;
    private final IdempotencyLedger ledger;
    private final EconomyService economy;
    private final Gates gates;
    private boolean committing;

    public ToolPipeline(ToolRegistry tools, GovernanceProvider config, SessionAuthManager auth,
                        WorldBridgePort world, EventBusSink events, IdempotencyLedger ledger,
                        EconomyService economy, Gates gates) {
        this.tools = tools;
        this.config = config;
        this.auth = auth;
        this.world = world;
        this.events = events;
        this.ledger = ledger;
        this.economy = economy;
        this.gates = gates;
    }

    public ToolResult submit(String fileId, byte[] bytes, long now) {
        world.requireMainThread();
        try {
            ToolRequest request = ToolRequest.parse(bytes);
            require(request.requestId().equals(fileId));
            return submit(request, now);
        } catch (IllegalArgumentException invalid) {
            return rejection(auth.scopes(), fileId, now, INVALID_REQUEST);
        }
    }

    public static ToolResult rejection(ReignScopes scopes, String id, long now, PublicError error) {
        return new ToolResult(scopes.sessionEpoch(), id, false, null, null, null, false,
                null, 0, 0, 0, now, null, error, new JsonObject(), new JsonObject());
    }

    public ToolResult submit(ToolRequest request, long now) {
        return submit(request,now,false);
    }

    /** Pin only the authorized candidate identities. A null result still needs full END admission. */
    ToolResult pinDomainRead(ToolRequest request,long now) {
        require(dev.matriarchwill.perception.PerceptionEngine.requiresDomainRecheck(request));
        return submit(request,now,true);
    }

    private ToolResult submit(ToolRequest request, long now,boolean pinOnly) {
        world.requireMainThread();
        var scopes = auth.scopes();
        var id = request.requestId();
        if (committing) return rejection(scopes, id, now, PENDING_REVIEW);
        committing = true;
        try {
            var spec = tools.spec(request.op()).orElseThrow(Protocol::invalid);
            require(ToolSpec.JAVA_BRIDGE.equals(spec.layer()));
            if (!matches(spec.parameters(), request.args())) {
                var details=new JsonObject();
                details.addProperty("reason","INVALID_ARGUMENT");
                return new ToolResult(scopes.sessionEpoch(),id,false,null,null,null,false,null,0,0,0,
                        now,null,INVALID_REQUEST,details,new JsonObject());
            }
            OrderCursor cursor = cursor(request);
            require(scopes.sessionEpoch().equals(request.sessionEpoch()));
            if (!auth.active()) return rejection(scopes, id, now, NOT_AVAILABLE);
            String hash = IdempotencyLedger.fingerprint(request);
            var old = ledger.lookup(scopes, id, hash, now);
            var ctx = new ToolContext(scopes, request, now, config.current(), world, events);
            if (old != null) {
                if (pinOnly) return null; // even a valid private replay must wait for END authorization
                try {
                    if ((old.accepted() || old.privateResult().size() != 0)
                            && (!gates.capable(ctx) || !gates.canReplay(ctx, old)))
                        return rejection(scopes, id, now, NOT_AVAILABLE);
                } catch (ProtocolException denied) {
                    return rejection(scopes, id, now, denied.error());
                }
                if (old.accepted() && spec.requiresRenderer()
                        && (ctx.governance().rendererMode() == RendererMode.DISABLED || !gates.renderer(ctx)))
                    return rejection(scopes, id, now, RENDERER_UNAVAILABLE);
                var replay = old.toJson();
                replay.addProperty("session_epoch", scopes.sessionEpoch());
                replay.addProperty("replay", true);
                try { return ToolResult.parse(replay.toString()); }
                catch (IllegalArgumentException tooLarge) { return rejection(scopes, id, now, NOT_AVAILABLE); }
            }
            ToolResult result;
            try {
                result = admit(ctx, spec, cursor,pinOnly);
                if (pinOnly) return null;
            } catch (ProtocolException denied) {
                result = rejection(scopes, id, now, denied.error());
            } catch (RuntimeException unavailable) {
                result = rejection(scopes, id, now, CAPABILITY_UNAVAILABLE);
            }
            ledger.record(scopes, hash, result, mutating(spec, request));
            return result;
        } catch (IllegalArgumentException invalid) {
            return rejection(scopes, id, now, INVALID_REQUEST);
        } catch (RuntimeException unavailable) {
            return rejection(scopes, id, now, NOT_AVAILABLE);
        } finally { committing = false; }
    }

    // Mixed tools also expose pure list actions. An attached order cursor can still advance a revision.
    private static boolean mutating(ToolSpec spec, ToolRequest request) {
        if (!spec.mutatesState()) return false;
        if (request.orderId() != null) return true;
        return switch (spec.op()) {
            case "set_mind_rule","manage_direct" -> !"list".equals(string(request.args(),"action"));
            case "order_status" -> !Set.of("status","battle_log").contains(string(request.args(),"action"));
            case "edit_behavior" -> !Set.of("list_blocks","compare").contains(string(request.args(),"action"));
            case "vent_heat" -> !"status".equals(string(request.args(),"action"));
            case "deploy_and_produce" -> !Set.of("queue_list", "quote").contains(string(request.args(), "action"));
            case "schedule_wakeup" -> !"read".equals(string(request.args(),"action"));
            case "tune_mutation" -> !"quote".equals(string(request.args(), "action"));
            default -> true;
        };
    }

    private static OrderCursor cursor(ToolRequest request) {
        var args = request.args();
        OrderCursor cursor = request.orderId() == null ? null : new OrderCursor(request.orderId(), request.expectedRev());
        if (request.op().equals("order_status") && "cancel".equals(string(args, "action"))) {
            var nested = new OrderCursor(id(args, "order_id"), integer(args, "expected_rev"));
            require(cursor == null || cursor.equals(nested));
            return nested;
        }
        if (request.op().equals("order_force") || request.op().equals("bombard_point")) require(cursor != null);
        return cursor;
    }

    private ToolResult admit(ToolContext ctx, ToolSpec spec, OrderCursor cursor,boolean pinOnly) {
        var request = ctx.request();
        long now = ctx.nowTick();
        if (now >= request.expiresTick() || (request.startTick() != null
                && (now < request.startTick() || now >= request.endTick()))) throw new ProtocolException(NOT_AVAILABLE);
        if (!gates.capable(ctx)) throw new ProtocolException(CAPABILITY_UNAVAILABLE);
        var handler = tools.find(spec.op()).orElseThrow(() -> new ProtocolException(CAPABILITY_UNAVAILABLE));
        var quote = handler.quote(ctx, request.args());
        if (!quote.permitted()) throw new ProtocolException(quote.error());
        // Resolve live eye/image authorization before revealing the renderer's heartbeat.
        if (spec.requiresRenderer() && (ctx.governance().rendererMode() == RendererMode.DISABLED
                || !gates.renderer(ctx))) throw new ProtocolException(RENDERER_UNAVAILABLE);
        if (now >= quote.expiresTick()) throw new ProtocolException(NOT_AVAILABLE);
        if (pinOnly) return null; // re-quote the shrinking set, reserve and settle exactly once at END
        if (quote.costB() > request.capB() || quote.costE() > request.capE()) throw new ProtocolException(BUDGET_LIMIT);

        boolean paid = quote.costB() != 0 || quote.costE() != 0;
        if (paid && economy == null) throw new ProtocolException(CAPABILITY_UNAVAILABLE);
        var reservation = paid ? economy.reserve(ctx, quote)
                : new BudgetReservation(request.requestId(), request.requestId(), 0, 0,
                        Math.min(request.expiresTick(), quote.expiresTick()));
        if (reservation == null) throw new ProtocolException(BUDGET_LIMIT);
        boolean uncertain = false;
        var marks = new ToolContext.ReadBatch();
        float postedHeat=0;
        long settledEnergy=0;
        try {
            if (!reservation.requestId().equals(request.requestId()) || reservation.expiresTick() <= now
                    || reservation.reservedB() != quote.costB() || reservation.reservedE() != quote.costE())
                throw new ProtocolException(BUDGET_LIMIT);
            if (quote.heatDelta() > 0 && !gates.heatFits(ctx, quote.heatDelta())) throw new ProtocolException(HEAT_LIMIT);
            boolean changes = cursor != null && spec.mutatesState()
                    && (!"order_status".equals(spec.op()) || "cancel".equals(string(request.args(), "action")));
            if (cursor != null) {
                boolean cancelling = "order_status".equals(spec.op()) && "cancel".equals(string(request.args(),"action"));
                if (!cancelling && ledger.needsReview(ctx.scopes(), cursor.orderId())) throw new ProtocolException(PENDING_REVIEW);
                if (ledger.revision(ctx.scopes(), cursor.orderId()) != cursor.expectedRev()
                        || (changes && cursor.expectedRev() == Integer.MAX_VALUE)) throw new ProtocolException(STALE_ORDER);
            }
            if (!auth.active() || !auth.scopes().equals(ctx.scopes())) throw new ProtocolException(NOT_AVAILABLE);
            var preview = new ToolContext(ctx.scopes(), request, now, ctx.governance(), world, events, marks);
            uncertain = mutating(spec, request);
            var outcome = handler.execute(preview, request.args(), reservation);
            if (!marks.isEmpty() && outcome.error() != PENDING_REVIEW) uncertain = false;
            if (!outcome.accepted()) {
                if (outcome.error() == PENDING_REVIEW) {
                    uncertain = true;
                    ledger.pending(ctx.scopes(), request, cursor, paid ? reservation : null);
                    return rejection(ctx.scopes(), request.requestId(), now, PENDING_REVIEW);
                }
                uncertain = false;
                var rejected = ToolResult.of(request, outcome, false, now, null);
                Protocol.parse(rejected.toJson().toString());
                return rejected;
            }
            require(outcome.chargedB() <= quote.costB() && outcome.chargedE() <= quote.costE()
                    && outcome.heatDelta() <= quote.heatDelta());
            Integer revision = outcome.rev();
            if (changes) {
                int next = cursor.expectedRev() + 1;
                require(revision == null || revision == next);
                revision = next;
            }
            var result = new ToolResult(request.sessionEpoch(), request.requestId(), true,
                    outcome.delivered(), outcome.applied(), outcome.observed(), false, revision,
                    outcome.chargedB(), outcome.chargedE(), outcome.heatDelta(), now,
                    Boolean.TRUE.equals(outcome.delivered()) ? now : null, outcome.error(),
                    publicReceipt(spec, outcome), outcome.privateResult());
            // Validate the actual envelope, including revision, private data, ticks and UTF-8 expansion.
            try { Protocol.parse(result.toJson().toString()); }
            catch (IllegalArgumentException invalid) {
                if (uncertain) throw invalid;
                return rejection(ctx.scopes(), request.requestId(), now, NOT_AVAILABLE);
            }
            if (!auth.active() || !auth.scopes().equals(ctx.scopes())) throw new ProtocolException(NOT_AVAILABLE);
            marks.validate();
            uncertain = !marks.staged();
            if (outcome.heatDelta() > 0) {
                if (!gates.applyHeat(ctx, outcome.heatDelta())) throw new ProtocolException(HEAT_LIMIT);
                postedHeat=outcome.heatDelta();
                marks.validate();
            }
            if (paid) {
                economy.settle(reservation, outcome);
                settledEnergy=outcome.chargedE();
            }
            // A smaller END read owns no future work. Release any unused quote immediately.
            boolean completedRead = paid && request.op().equals("read_intel") && outcome.error()==null
                    && outcome.chargedE()<reservation.reservedE();
            if (completedRead) economy.release(reservation);
            marks.mark();
            marks.publish();
            uncertain = true;
            ledger.track(ctx.scopes(), request, outcome, paid && !completedRead ? reservation : null);
            if (changes) ledger.advance(ctx.scopes(), cursor.orderId(), revision);
            return result;
        } catch (RuntimeException failure) {
            if (!uncertain && marks.staged()) {
                if ((settledEnergy!=0 || postedHeat!=0) && !gates.undoImageCharge(ctx,settledEnergy,postedHeat)) {
                    ledger.pending(ctx.scopes(),request,cursor,null);
                    return rejection(ctx.scopes(),request.requestId(),now,PENDING_REVIEW);
                }
                return rejection(ctx.scopes(),request.requestId(),now,
                        failure instanceof ProtocolException denied ? denied.error() : NOT_AVAILABLE);
            }
            if (!uncertain) throw failure;
            // Unknown native effects must not be retried or refunded on a guess.
            ledger.pending(ctx.scopes(), request, cursor, paid ? reservation : null);
            return rejection(ctx.scopes(), request.requestId(), now, PENDING_REVIEW);
        } finally {
            try { marks.abort(); }
            finally { if (paid && !uncertain) economy.release(reservation); }
        }
    }

    /** Publish only confirmed counts. A rejected leg after a review is not another ambiguous debit. */
    private static JsonObject publicReceipt(ToolSpec spec, ToolOutcome outcome) {
        var out = outcome.publicResult();
        if (!spec.op().equals("transfer_biomass")) return out;
        var data = outcome.privateResult();
        if (!data.has("results")) return out;
        int sent = 0, review = 0;
        for (var leg : data.getAsJsonArray("results")) {
            switch (string(leg.getAsJsonObject(), "status")) {
                case "in_transit" -> sent++;
                case "pending_review" -> review++;
                default -> { }
            }
        }
        out.addProperty("in_transit_count", sent);
        out.addProperty("transfer_review_count", review);
        return out;
    }

    /** Draft-7 subset used by the frozen manifest, including conditional required fields and axis exclusions. */
    private static boolean matches(JsonObject schema, JsonElement value) {
        return matches(schema.getAsJsonObject("definitions"),schema,value);
    }
    private static boolean matches(JsonObject definitions, JsonObject schema, JsonElement value) {
        // The manifest gate verifies local, acyclic references inside this tool only.
        if (schema.has("$ref")) {
            String ref=string(schema,"$ref");
            if (definitions==null || !ref.startsWith("#/definitions/")) return false;
            return matches(definitions,object(definitions,ref.substring("#/definitions/".length())),value);
        }
        if (schema.has("const") && !value.equals(schema.get("const"))) return false;
        if (schema.has("enum") && !schema.getAsJsonArray("enum").contains(value)) return false;
        if (schema.has("type")) {
            boolean valid = switch (string(schema, "type")) {
                case "object" -> value.isJsonObject();
                case "array" -> value.isJsonArray();
                case "string" -> value.isJsonPrimitive() && value.getAsJsonPrimitive().isString();
                case "boolean" -> value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean();
                case "integer", "number" -> value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber()
                        && Double.isFinite(value.getAsDouble()) && (!"integer".equals(string(schema, "type"))
                        || value.getAsBigDecimal().stripTrailingZeros().scale() <= 0);
                default -> false;
            };
            if (!valid) return false;
        }
        if (value.isJsonObject()) {
            var obj = value.getAsJsonObject();
            if (schema.has("maxProperties") && obj.size() > integer(schema, "maxProperties")) return false;
            if (schema.has("required")) for (var name : schema.getAsJsonArray("required"))
                if (!obj.has(name.getAsString())) return false;
            var props = schema.getAsJsonObject("properties");
            for (var field : obj.entrySet()) {
                if (props != null && props.has(field.getKey())) {
                    var rule=props.get(field.getKey());
                    if (!rule.isJsonObject() || !matches(definitions,rule.getAsJsonObject(),field.getValue())) return false;
                } else if (schema.has("additionalProperties") && !flag(schema, "additionalProperties")) return false;
            }
        } else if (value.isJsonArray()) {
            var list = value.getAsJsonArray();
            if (schema.has("maxItems") && list.size() > integer(schema, "maxItems")
                    || schema.has("minItems") && list.size() < integer(schema, "minItems")) return false;
            if (schema.has("uniqueItems") && flag(schema, "uniqueItems") && new HashSet<>(list.asList()).size() != list.size()) return false;
            if (schema.has("items")) for (var item : list) if (!matches(definitions,object(schema, "items"), item)) return false;
        } else if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()) {
            String text = value.getAsString();
            int length = text.codePointCount(0, text.length());
            if (schema.has("minLength") && length < integer(schema, "minLength")
                    || schema.has("maxLength") && length > integer(schema, "maxLength")
                    || schema.has("pattern") && !text.matches(string(schema, "pattern"))) return false;
        } else if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber()) {
            var number = value.getAsBigDecimal();
            if (schema.has("minimum") && number.compareTo(schema.get("minimum").getAsBigDecimal()) < 0
                    || schema.has("maximum") && number.compareTo(schema.get("maximum").getAsBigDecimal()) > 0
                    || schema.has("exclusiveMinimum") && number.compareTo(schema.get("exclusiveMinimum").getAsBigDecimal()) <= 0)
                return false;
        }
        if (schema.has("not") && matches(definitions,object(schema, "not"), value)) return false;
        if (schema.has("if")) {
            String branch=matches(definitions,object(schema,"if"),value) ? "then" : "else";
            if (schema.has(branch) && !matches(definitions,object(schema,branch),value)) return false;
        }
        for (String key : List.of("allOf", "anyOf", "oneOf")) {
            if (!schema.has(key)) continue;
            int hits = 0;
            var alternatives = schema.getAsJsonArray(key);
            for (var item : alternatives) if (matches(definitions,item.getAsJsonObject(), value)) hits++;
            if (hits == 0 || key.equals("allOf") && hits != alternatives.size() || key.equals("oneOf") && hits != 1) return false;
        }
        return true;
    }
}
