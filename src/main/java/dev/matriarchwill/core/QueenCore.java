package dev.matriarchwill.core;

import com.google.gson.JsonObject;
import dev.matriarchwill.api.*;
import dev.matriarchwill.core.Envelope.*;
import dev.matriarchwill.forge.SessionAuthManager;
import dev.matriarchwill.registry.*;
import java.util.List;
import static dev.matriarchwill.core.Protocol.*;

/** Main-thread command and tick sequencing shared by ForgeRuntime and CoreDriver. */
public final class QueenCore {
    public record Services(EconomyService economy, MindNetworkService minds, ProductionService production,
                           PerceptionService perception, VisionService vision, LegionService legion,
                           BombardService bombard, BehaviorService behavior, EvolutionService evolution,
                           FeedbackService feedback, QueenToolHandler vent) {
        public Services {
            List.of(economy, minds, production, perception, vision, legion, bombard, behavior, evolution, feedback, vent);
        }
    }

    /** Domain-specific lease expiry, lifecycle, deferred actions and revocation are supplied by assembly. */
    public interface Lifecycle {
        void expire(long tick);
        void cancel(String order, long tick);
        void reconcile(long tick);
        void evaluate(long tick);
        void receipts(long tick);
        void revoke(ReignScopes old, long tick);
        boolean manages(BudgetReservation ticket);
        void committed(ToolRequest request, ToolResult result, long tick);
        JsonObject panels();
        default JsonObject spectator(long tick, String session, String renderer, JsonObject brief) { return null; }
    }

    private final ToolRegistry tools;
    private final BehaviorBlockRegistry blocks;
    private final AdapterRegistry adapters;
    private final GovernanceProvider config;
    private final SessionAuthManager auth;
    private final WorldBridgePort world;
    private final IdempotencyLedger ledger;
    private final Services services;
    private final Lifecycle lifecycle;
    private final OverviewToolHandlers.BalanceSource balances;
    private final OverviewToolHandlers overview;
    private final ToolPipeline pipeline;
    private final WakeBriefComposer wake = new WakeBriefComposer();
    private int admitted;
    private long started = -1;
    private boolean open;
    private final List<Runnable> endReads = new java.util.ArrayList<>();

    public QueenCore(ToolRegistry tools, BehaviorBlockRegistry blocks, AdapterRegistry adapters,
                     GovernanceProvider config, SessionAuthManager auth, WorldBridgePort world, EventBusSink events,
                     IdempotencyLedger ledger, Services services, Lifecycle lifecycle, ToolPipeline.Gates gates,
                     OverviewToolHandlers.BalanceSource balances) {
        this.tools = tools;
        this.blocks = blocks;
        this.adapters = adapters;
        this.config = config;
        this.auth = auth;
        this.world = world;
        this.ledger = ledger;
        this.services = services;
        this.lifecycle = lifecycle;
        this.balances = balances;
        overview = new OverviewToolHandlers(tools);
        overview.reign(auth.scopes().queenEpoch());
        pipeline = new ToolPipeline(tools, config, auth, world, events, ledger, services.economy(), gates);
    }

    /** Call once with a fresh manifest registry. The injected aggregate supplies the sole balance handler. */
    public void registerHandlers() {
        world.requireMainThread();
        overview.handlers().forEach(tools::register);
        register(services.economy.handlers());
        register(services.minds.handlers());
        register(services.production.handlers());
        register(services.perception.handlers());
        register(services.vision.handlers());
        register(services.legion.handlers());
        register(services.bombard.handlers());
        services.behavior.registerBlocks(blocks);
        register(services.behavior.handlers());
        register(services.evolution.handlers());
        tools.register(services.vent);
        verifyRegistry(tools, blocks);
    }

    static void verifyRegistry(ToolRegistry tools, BehaviorBlockRegistry blocks) {
        require(!tools.listSpecs().isEmpty() && !blocks.listConditions().isEmpty() && !blocks.listActions().isEmpty());
        for (var spec : tools.listSpecs()) {
            var installed = tools.find(spec.op());
            require(installed.isPresent() == ToolSpec.JAVA_BRIDGE.equals(spec.layer()));
            installed.ifPresent(handler -> require(handler.spec().equals(spec)));
        }
        for (var block : blocks.listConditions()) require(blocks.findCondition(block.id()).orElse(null) == block);
        for (var block : blocks.listActions()) require(blocks.findAction(block.id()).orElse(null) == block);
    }

    private void register(List<QueenToolHandler> handlers) { handlers.forEach(tools::register); }
    public ToolRegistry tools() { return tools; }
    public BehaviorBlockRegistry blocks() { return blocks; }
    public AdapterRegistry adapters() { return adapters; }
    public OverviewToolHandlers overview() { return overview; }
    public IdempotencyLedger ledger() { return ledger; }
    public SessionAuthManager auth() { return auth; }
    public ToolPipeline pipeline() { return pipeline; }
    public JsonObject panels() { return lifecycle.panels(); }
    public JsonObject spectator(long tick, String session, String renderer, JsonObject brief) {
        return lifecycle.spectator(tick, session, renderer, brief);
    }
    public JsonObject queryCaps() {
        var g=config.current();
        var out=new JsonObject();
        out.addProperty("get_units",encodeFixed(dev.matriarchwill.config.GovernanceSnapshot.toFixed(g.costGetUnitsE())));
        out.addProperty("query_units",encodeFixed(dev.matriarchwill.config.GovernanceSnapshot.toFixed(
                Math.max(g.costQueryDirectE(),g.costQueryNondirectBatchE()))));
        out.addProperty("read_intel",encodeFixed(dev.matriarchwill.config.GovernanceSnapshot.toFixed(
                Math.max(g.costReadIntelBatchE(),g.costSeeThroughE()))));
        out.addProperty("read_image",encodeFixed(dev.matriarchwill.config.GovernanceSnapshot.toFixed(g.costReadImageFirstE())));
        return out;
    }
    public OverviewToolHandlers.Totals balance() { return balances.read(config.current()); }

    /** Use before releasing old ports. Never infer a refund for an ambiguous native effect. */
    public void revoke(ReignScopes prior, long now) {
        world.requireMainThread();
        endReads.clear();
        expire(prior, now, true);
        lifecycle.revoke(prior, now);
        admitted = 0;
    }

    private void expire(ReignScopes scope, long tick, boolean all) {
        ledger.expire(scope, tick, all, lease -> {
            if (lease.order() != null) {
                if ("bombard_point".equals(lease.operation()))
                    services.bombard.cancel(lease.order(), tick);
                lifecycle.cancel(lease.order(), tick);
            }
            if (lease.hold() != null && !lifecycle.manages(lease.hold())) services.economy.release(lease.hold());
        });
    }

    public void start(long now) {
        world.requireMainThread();
        require(!open && now > started);
        started = now;
        open = true;
        overview.reign(auth.scopes().queenEpoch());
        expire(auth.scopes(), now, false);
        lifecycle.expire(now);
        overview.expire(now);
        admitted = config.current().maxCommandsPerTick();
        if (!auth.active()) return;
        services.economy.advance(now, services.minds.onlineCount(), services.production.onlineCradles());
        services.minds.tickStart(now);
        services.production.tickStart(now);
    }

    public boolean hasCapacity() { return open && admitted > 0; }
    public ToolResult accept(String fileId, byte[] input) {
        world.requireMainThread();
        require(hasCapacity());
        admitted--;
        ToolRequest request;
        try { request = ToolRequest.parse(input); }
        catch (IllegalArgumentException rejected) { request = null; }
        return submit(fileId, request);
    }

    /** The host cannot supply another epoch's renderer or bypass the installed service. */
    public boolean prepareRead(ToolRequest request) {
        world.requireMainThread();
        require(hasCapacity());
        return services.vision().prepareRead(request,started);
    }

    /** Wire already checked the byte limit, UTF-8, duplicate keys and immutable envelope. */
    public ToolResult acceptDecoded(String fileId, ToolRequest request) {
        world.requireMainThread();
        require(hasCapacity());
        admitted--;
        return submit(fileId, request);
    }

    /** Each deferred read still occupies one command and one outbound slot on this tick. */
    public void acceptBridge(String fileId,ToolRequest request,java.util.function.Consumer<ToolResult> reply) {
        world.requireMainThread();
        require(hasCapacity());
        boolean domain=dev.matriarchwill.perception.PerceptionEngine.requiresDomainRecheck(request);
        if (request==null || !fileId.equals(request.requestId()) || !auth.active()
                || !domain && !"read_image".equals(request.op())) {
            reply.accept(acceptDecoded(fileId,request));
            return;
        }
        admitted--;
        if (domain) {
            ToolResult denial=pipeline.pinDomainRead(request,started);
            if (denial!=null) {
                reply.accept(denial);
                return;
            }
        }
        var scope=auth.scopes();
        endReads.add(() -> {
            if (scope.equals(auth.scopes())) reply.accept(submit(fileId,request));
        });
    }
    public int pendingReads() { return endReads.size(); }

    private ToolResult submit(String fileId, ToolRequest request) {
        if (request == null || !request.requestId().equals(fileId))
            return ToolPipeline.rejection(auth.scopes(), fileId, started, PublicError.INVALID_REQUEST);
        var result = pipeline.submit(request, started);
        if (!result.replay()) lifecycle.committed(request, result, started);
        return result;
    }

    public JsonObject end() {
        world.requireMainThread();
        require(open);
        open = false;
        if (auth.active()) lifecycle.reconcile(started);
        // Reconcile refreshes live encounters and eyes. Perception.tickEnd then expires the pinned plans.
        if (auth.active()) endReads.forEach(Runnable::run);
        endReads.clear();
        overview.reign(auth.scopes().queenEpoch());
        if (auth.active()) {
            services.perception.tickEnd(started);
            lifecycle.evaluate(started);
            services.minds.tickEnd(started);
            services.legion.tickEnd(started, config.current().maxPathOpsPerTick());
            lifecycle.receipts(started);
            services.feedback.tickEnd(started);
        }
        return wake.compose(auth.scopes(), auth.active(), started, auth.active() ? balance() : null, overview);
    }
}
