package dev.matriarchwill.evolution;

import com.google.gson.JsonObject;
import dev.matriarchwill.api.*;
import dev.matriarchwill.registry.*;
import dev.matriarchwill.tactics.MilitaryToolHandlers.Plan;
import java.util.*;
import java.util.random.RandomGenerator;
import static dev.matriarchwill.core.Protocol.*;
import static dev.matriarchwill.tactics.MilitaryToolHandlers.check;

/** Per-reign natural mutation authorization. No entity handles or generated offspring. */
public final class EvolutionLab implements EvolutionService {
    public interface Authority {
        boolean online(String node);
        boolean authorized(String source, String node, long tick);
        boolean templateAvailable(String species, String template);
        void inherit(String successor, String template);
    }
    private record Batch(String id, String target, String template, int level, int left, double cap) {}
    private record Candidate(String template, String target, long tick) {}
    private final Map<String, Batch> batches = new HashMap<>();
    private final Map<String, Candidate> candidates = new HashMap<>();
    private final Set<String> migrated = new HashSet<>();
    private final List<QueenToolHandler> handlers;
    private final Authority authority;
    private final LegionService legion;
    private final RandomGenerator random;

    public EvolutionLab(ToolRegistry tools, Authority authority, LegionService legion, RandomGenerator random) {
        this.authority = authority;
        this.legion = legion;
        this.random = random;
        handlers = List.of(new MutationToolHandler(tools, this));
    }
    @Override public List<QueenToolHandler> handlers() { return handlers; }

    private record Saved(Map<String,Batch> batches, Set<String> migrated) {}
    public JsonObject snapshot() {
        return new com.google.gson.Gson().toJsonTree(new Saved(batches, migrated)).getAsJsonObject();
    }
    public void restore(JsonObject tree) {
        require(batches.isEmpty() && migrated.isEmpty());
        var state = new com.google.gson.Gson().fromJson(tree, Saved.class);
        state.batches.forEach((node,b) -> require(alias(node) && alias(b.id) && b.left >= 0
                && b.level >= 1 && b.level <= 5 && b.cap >= 0 && b.cap <= .5 && MutationDraw.DEFAULTS.contains(b.target)));
        batches.putAll(state.batches);
        migrated.addAll(state.migrated);
    }
    public boolean active(String node) {
        Batch b = batches.get(node);
        return b != null && b.left > 0 && authority.online(node);
    }

    Plan plan(ToolContext c, JsonObject a) {
        String node = id(a, "node_ref"), target = string(a, "target_species");
        String template = a.has("template_id") ? id(a, "template_id") : null;
        int level = integer(a, "level");
        boolean apply = string(a, "action").equals("bias");
        require(apply || string(a, "action").equals("quote"));
        require(string(a, "source_species").equals("spore:inf_human") && MutationDraw.DEFAULTS.contains(target)
                && level >= 1 && level <= 5);
        check(authority.online(node) && (template == null || authority.templateAvailable(target, template)),
                PublicError.NOT_AVAILABLE);
        var g = c.governance();
        Batch prior = batches.get(node);
        if (prior != null && prior.left == 0) prior = null;
        check(prior == null || prior.target.equals(target) && Objects.equals(prior.template, template)
                && prior.level <= level, PublicError.STALE_ORDER);
        int old = prior == null ? 0 : prior.level;
        int delta = level * (level + 1) - old * (old + 1);
        long b = (long)g.mutationCostFactorB() * delta, e = (long)g.mutationCostFactorE() * delta;
        Batch next = new Batch(prior == null ? c.request().requestId() : prior.id, target, template, level,
                prior == null ? g.mutationBatchSize() : prior.left, Math.min(.5, g.mutationTotalCap()));
        return new Plan(apply ? b : 0, apply ? e : 0, ticket -> {
            JsonObject out = new JsonObject();
            out.addProperty("batch_id", next.id);
            out.addProperty("level", level);
            out.addProperty("draws_remaining", next.left);
            out.addProperty("slot_share", (9 + 3 * level) + "/36");
            out.addProperty("template_total_cap", next.cap);
            out.addProperty("cost_b", encodeFixed(dev.matriarchwill.config.GovernanceSnapshot.toFixed(b)));
            out.addProperty("cost_e", encodeFixed(dev.matriarchwill.config.GovernanceSnapshot.toFixed(e)));
            if (apply) batches.put(node, next);
            return out;
        });
    }

    @Override public Optional<String> chooseMutation(String source, String node, List<String> choices, long tick) {
        Batch b = batches.get(node);
        if (b == null || b.left <= 0 || !authority.online(node) || !authority.authorized(source, node, tick)
                || migrated.contains(source) || choices.size() != 4
                || !MutationDraw.DEFAULTS.equals(new HashSet<>(choices))) return Optional.empty();
        String selected = MutationDraw.slots(choices, b.target, b.level).get(random.nextInt(36));
        candidates.remove(source);
        if (selected.equals(b.target) && b.template != null && authority.templateAvailable(selected, b.template)) {
            MutationDraw.inherit(Map.of(b.template, b.cap), b.cap, random)
                    .ifPresent(t -> candidates.put(source, new Candidate(t, selected, tick)));
        }
        batches.put(node, new Batch(b.id, b.target, b.template, b.level, b.left - 1, b.cap));
        return Optional.of(selected);
    }

    @Override public void recordSuccessor(String source, String successor, long tick) {
        if (id(source).equals(id(successor)) || !migrated.add(source)) return;
        legion.migrateMember(source, successor, tick);
        Candidate pending = candidates.remove(source);
        if (pending != null && pending.tick == tick && authority.templateAvailable(pending.target, pending.template))
            authority.inherit(successor, pending.template);
    }
}
