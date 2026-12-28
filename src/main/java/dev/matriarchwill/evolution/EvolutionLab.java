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
        /** RuntimeWorld forwards this to the same per-reign discovery gate used by production. */
        default boolean discovered(String species) { return false; }
        default String species(String ref) { return null; }
        default void recordDiscoveredFromSuccession(String species, String source, String successor, long tick) {}
        default boolean mutationReady() { return false; }
        default int templateVersion(String species,String template) { return 0; }
        default boolean templateAvailable(String species,String template,int version) { return false; }
        default boolean inherit(String successor,String template,int version) { return false; }
        /** Must settle at most once by batch ID. False keeps the unspent claim pending. */
        default boolean refundUndrawn(String node,String batch,long fixedB,long fixedE) { return false; }
    }
    private record Batch(String id,String target,String template,int version,int level,int left,double cap,
                         long expires,int initial,long paidB,long paidE) {}
    private record Candidate(String template,int version,String target,long tick) {}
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
    private boolean valid(Batch b) {
        return b != null && b.left>0 && authority.mutationReady()
                && authority.discovered("spore:inf_human") && authority.discovered(b.target)
                && (b.template==null || b.version>0 && authority.templateAvailable(b.target,b.template,b.version));
    }
    public boolean active(String node) {
        return authority.online(node) && valid(batches.get(node));
    }
    public boolean active(String node,long now) {
        return active(node) && now < batches.get(node).expires;
    }
    public boolean withdraw(String node,String batchId) {
        Batch b = batches.get(node);
        if (b == null || !b.id.equals(batchId)) return false;
        if (b.left==b.initial && b.left>0 && !authority.refundUndrawn(node,b.id,b.paidB,b.paidE)) return false;
        return batches.remove(node,b);
    }
    public void expire(long now) {
        for (var entry : Map.copyOf(batches).entrySet()) {
            var b = entry.getValue();
            if (now >= b.expires || b.left==0 || !authority.online(entry.getKey()) || !valid(b))
                withdraw(entry.getKey(),b.id);
        }
    }
    Plan withdrawal(JsonObject a) {
        String node = id(a,"node_ref"), batch = id(a,"batch_id");
        check(batches.containsKey(node) && batches.get(node).id.equals(batch),PublicError.STALE_ORDER);
        return new Plan(0,0,t -> {
            check(withdraw(node,batch),PublicError.NOT_AVAILABLE);
            var out = new JsonObject();
            out.addProperty("batch_id",batch);
            out.addProperty("withdrawn",true);
            return out;
        });
    }

    Plan plan(ToolContext c, JsonObject a) {
        String node = id(a, "node_ref"), target = string(a, "target_species");
        String source = string(a,"source_species");
        check(authority.discovered(source) && authority.discovered(target),PublicError.NOT_AVAILABLE);
        String template = a.has("template_id") ? id(a, "template_id") : null;
        int level = integer(a, "level");
        boolean apply = string(a, "action").equals("bias");
        require(apply || string(a, "action").equals("quote"));
        require(source.equals("spore:inf_human") && MutationDraw.DEFAULTS.contains(target)
                && level >= 1 && level <= 5);
        check(authority.online(node),PublicError.NOT_AVAILABLE);
        check(authority.mutationReady(),PublicError.CAPABILITY_UNAVAILABLE);
        var g = c.governance();
        Batch prior = batches.get(node);
        if (prior != null && prior.left == 0) prior = null;
        check(prior == null || prior.target.equals(target) && Objects.equals(prior.template, template)
                && prior.level <= level, PublicError.STALE_ORDER);
        check(prior == null || prior.expires > c.nowTick(),PublicError.STALE_ORDER);
        int version = template==null ? 0 : prior==null ? authority.templateVersion(target,template) : prior.version;
        require(!a.has("template_ver") || template!=null && integer(a,"template_ver")==version);
        check(template==null || version>0 && authority.templateAvailable(target,template,version),PublicError.NOT_AVAILABLE);
        int old = prior == null ? 0 : prior.level;
        int delta = level * (level + 1) - old * (old + 1);
        long b = (long)g.mutationCostFactorB() * delta, e = (long)g.mutationCostFactorE() * delta;
        Batch next = new Batch(prior == null ? c.request().requestId() : prior.id, target, template, version,level,
                prior == null ? g.mutationBatchSize() : prior.left, Math.min(.5, g.mutationTotalCap()),
                prior==null ? c.request().expiresTick() : prior.expires,prior==null ? g.mutationBatchSize() : prior.initial,
                Math.addExact(prior==null ? 0 : prior.paidB,dev.matriarchwill.config.GovernanceSnapshot.toFixed(b)),
                Math.addExact(prior==null ? 0 : prior.paidE,dev.matriarchwill.config.GovernanceSnapshot.toFixed(e)));
        return new Plan(apply ? b : 0, apply ? e : 0, ticket -> {
            JsonObject out = new JsonObject();
            out.addProperty("batch_id", next.id);
            out.addProperty("level", level);
            out.addProperty("expires_tick",encodeTick(next.expires));
            if (template!=null) {
                out.addProperty("template_id",template);
                out.addProperty("template_ver",version);
            }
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
        if (!active(node,tick) || !authority.authorized(source, node, tick)
                || migrated.contains(source) || choices.size() != 4
                || !MutationDraw.DEFAULTS.equals(new HashSet<>(choices))) return Optional.empty();
        String selected = MutationDraw.slots(choices, b.target, b.level).get(random.nextInt(36));
        candidates.remove(source);
        if (selected.equals(b.target) && b.template != null && authority.templateAvailable(selected,b.template,b.version)) {
            MutationDraw.inherit(Map.of(b.template, b.cap), b.cap, random)
                    .ifPresent(t -> candidates.put(source, new Candidate(t,b.version,selected,tick)));
        }
        batches.put(node, new Batch(b.id,b.target,b.template,b.version,b.level,b.left-1,b.cap,b.expires,b.initial,b.paidB,b.paidE));
        return Optional.of(selected);
    }

    @Override public void recordSuccessor(String source, String successor, long tick) {
        if (id(source).equals(id(successor)) || !migrated.add(source)) return;
        legion.migrateMember(source, successor, tick);
        String species = authority.species(successor);
        if (species != null) authority.recordDiscoveredFromSuccession(species, source, successor, tick);
        Candidate pending = candidates.remove(source);
        if (pending != null && pending.tick == tick && authority.templateAvailable(pending.target,pending.template,pending.version))
            authority.inherit(successor,pending.template,pending.version);
    }

    /** Local read-only spectator projection of active natural mutation weight batches. */
    public com.google.gson.JsonArray spectatorMutations() {
        var out = new com.google.gson.JsonArray();
        batches.forEach((node, b) -> {
            JsonObject row = new JsonObject();
            row.addProperty("node_ref", node);
            row.addProperty("batch_id", b.id);
            row.addProperty("target_species", b.target);
            if (b.template != null) {
                row.addProperty("template_id", b.template);
                row.addProperty("template_ver", b.version);
            }
            row.addProperty("level", b.level);
            row.addProperty("draws_remaining", b.left);
            row.addProperty("initial_draws", b.initial);
            row.addProperty("slot_share", (9 + 3 * b.level) + "/36");
            row.addProperty("template_total_cap", b.cap);
            row.addProperty("expires_tick", encodeTick(b.expires));
            out.add(row);
        });
        return out;
    }
}
