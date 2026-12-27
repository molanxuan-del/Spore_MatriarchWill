package dev.matriarchwill.perception;

import com.google.gson.*;
import dev.matriarchwill.config.GovernanceSnapshot;
import dev.matriarchwill.core.Envelope.*;
import dev.matriarchwill.core.SensoryChannel;
import dev.matriarchwill.registry.*;
import java.util.*;
import static dev.matriarchwill.core.Protocol.*;
import static dev.matriarchwill.core.Protocol.PublicError.*;

/** Server handlers only. Rereads repeat authorization before consulting any paid marker. */
public record PerceptionToolHandlers(PerceptionEngine engine, ToolSpec spec) implements QueenToolHandler {
    static List<QueenToolHandler> create(PerceptionEngine engine, ToolRegistry registry) {
        return List.of("get_units", "query_units", "read_intel", "observe_unit").stream()
                .<QueenToolHandler>map(op -> new PerceptionToolHandlers(engine, registry.spec(op).orElseThrow())).toList();
    }

    private static List<String> refs(JsonObject args, String field, int max) {
        var entries = args.getAsJsonArray(field);
        require(entries != null && entries.size() >= 1 && entries.size() <= max);
        Set<String> refs = new LinkedHashSet<>();
        for (var item : entries) {
            require(item.isJsonPrimitive() && item.getAsJsonPrimitive().isString() && refs.add(id(item.getAsString())));
        }
        return List.copyOf(refs);
    }

    private record Result(double points, JsonObject data, Runnable mark) {
        Result(double points, JsonObject data) { this(points, data, null); }
    }

    private Result resolve(ToolContext ctx, JsonObject args, boolean preview) {
        ctx.world().requireMainThread();
        if (!engine.scopes.equals(ctx.scopes()) || ctx.nowTick() >= ctx.request().expiresTick()) return null;
        GovernanceSnapshot gov = ctx.governance();
        int max = Math.min(20, gov.batchMaxItems());
        return switch (op()) {
            case "get_units" -> new Result(gov.costGetUnitsE(), engine.list(args));
            case "observe_unit" -> new Result(0, engine.observe(id(args, "unit_ref")));
            case "query_units" -> {
                List<String> list = refs(args, "unit_refs", max);
                boolean paid = list.stream().anyMatch(ref -> engine.hasSample(ref) && !engine.direct(ref));
                boolean served = paid || list.stream().anyMatch(engine::hasSample);
                yield new Result(!served ? 0 : paid ? gov.costQueryNondirectBatchE() : gov.costQueryDirectE(),
                        preview ? new JsonObject() : engine.query(list, ctx.nowTick()));
            }
            default -> intel(ctx, args, max, preview);
        };
    }

    private Result intel(ToolContext ctx, JsonObject args, int max, boolean preview) {
        String mode = string(args, "mode");
        long now = ctx.nowTick();
        int price = ctx.governance().costReadIntelBatchE();
        if (mode.equals("mental_domain") && !args.has("target_ref")) {
            JsonObject out = new JsonObject();
            JsonArray rows = new JsonArray();
            List<String> receipts = new ArrayList<>();
            for (String ref : engine.domain.targets(ctx.world())) {
                if (!preview) {
                    var row = engine.domain.scan(ctx.world(), ref, now);
                    if (row == null) continue;
                    rows.add(row);
                }
                String key = mode + "/" + ref;
                if (!engine.seen(now, key)) receipts.add(key);
            }
            out.add("targets", rows);
            return new Result(receipts.isEmpty() ? 0 : price, out, () -> receipts.forEach(key -> engine.mark(now,key)));
        }
        if (mode.equals("mental_domain") || mode.equals("see_through")) {
            String target = id(args, "target_ref");
            String key = mode + "/" + target;
            JsonObject data;
            if (mode.equals("mental_domain")) {
                if (preview && !engine.domain.available(ctx.world(), target)) return null;
                data = preview ? new JsonObject() : engine.domain.scan(ctx.world(), target, now);
            } else {
                String eye = id(args, "observer_ref");
                if (!engine.authorized(eye, SensoryChannel.SEE_THROUGH)) return null;
                if (preview && !engine.sight.available(ctx.world(), eye, target, now)) return null;
                data = preview ? new JsonObject() : engine.sight.inspect(ctx.world(), eye, target, now);
                price = ctx.governance().costSeeThroughE();
                key += "/" + eye;
            }
            if (data == null) return null;
            String receipt = key;
            return new Result(engine.seen(now, receipt) ? 0 : price, data, () -> engine.mark(now, receipt));
        }
        require(Set.of("events", "region", "enemy", "block_contacts").contains(mode));
        List<String> ids = args.has("event_ids") ? refs(args, "event_ids", max) : List.of();
        int limit = args.has("limit") ? integer(args, "limit") : max;
        require(limit >= 1 && limit <= max);
        var hits = engine.select(mode, args, ids, limit, now);
        if (hits.isEmpty() && !ids.isEmpty()) return null;
        JsonArray events = new JsonArray();
        boolean fresh = false;
        for (var hit : hits) {
            var event = hit.event;
            var row = event.payload();
            row.addProperty("event_id", event.eventId());
            row.addProperty("unit_ref", event.sourceRef());
            row.addProperty("kind", event.kind());
            row.addProperty("seen_tick", encodeTick(event.seenTick()));
            row.addProperty("received_tick", encodeTick(hit.receivedTick));
            row.addProperty("expires_tick", encodeTick(hit.expiresTick));
            engine.discoveryReceipt(hit, row);
            events.add(row);
            fresh |= !hit.read;
        }
        JsonObject out = new JsonObject();
        out.add(mode.equals("block_contacts") ? mode : "events", events);
        out.addProperty("gap", engine.gap(args));
        return new Result(fresh ? price : 0, out, () -> hits.forEach(d -> d.read = true));
    }

    @Override public ToolQuote quote(ToolContext ctx, JsonObject args) {
        try {
            Result r = resolve(ctx, args, true);
            if (r == null || r.data == null) return ToolQuote.denied(NOT_AVAILABLE);
            return new ToolQuote(0, GovernanceSnapshot.toFixed(r.points),
                    (float) (r.points * ctx.governance().heatPerEnergy()), ctx.request().expiresTick(), null, new JsonObject());
        } catch (IllegalArgumentException | ArithmeticException | ClassCastException bad) {
            return ToolQuote.denied(INVALID_REQUEST);
        }
    }

    @Override public ToolOutcome execute(ToolContext ctx, JsonObject args, BudgetReservation ticket) {
        try {
            Result r = resolve(ctx, args, false);
            if (r == null || r.data == null) return ToolOutcome.rejected(NOT_AVAILABLE);
            long cost = GovernanceSnapshot.toFixed(r.points);
            if (!ticket.requestId().equals(ctx.request().requestId()) || ticket.expiresTick() <= ctx.nowTick()
                    || ticket.reservedE() < cost) return ToolOutcome.rejected(BUDGET_LIMIT);
            var outcome = new ToolOutcome(true, true, null, true, null, 0, cost,
                    (float) (r.points * ctx.governance().heatPerEnergy()), null, new JsonObject(), r.data);
            if (r.mark != null) r.mark.run();
            engine.acknowledge(r.data);
            return outcome;
        } catch (IllegalArgumentException | ArithmeticException | ClassCastException bad) {
            return ToolOutcome.rejected(INVALID_REQUEST);
        }
    }
}
