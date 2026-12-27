package dev.matriarchwill.forge;

import dev.matriarchwill.config.GovernanceSnapshot;
import dev.matriarchwill.core.*;
import dev.matriarchwill.registry.GovernanceProvider;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.event.entity.EntityLeaveLevelEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.registries.ForgeRegistries;
import java.io.IOException;
import java.util.*;
import static dev.matriarchwill.core.Protocol.*;

/** Register one instance on the Forge event bus. Lifecycle and command callbacks run on the server thread. */
public final class ForgeRuntime {
    private final dev.matriarchwill.vision.VisionDesk.Renderer local;
    private ForgeWorld world;
    private QueenAssembly assembly;
    private final GovernanceProvider governance;
    private final Map<UUID, LivingEntity> candidates = new LinkedHashMap<>();
    private MinecraftServer server;
    private QueenData data;
    private QueenCore core;
    private FileBridge bridge;
    private String hash;
    private long now;
    private GovernanceSnapshot original, effective;
    private GriefMode selected;
    private boolean started;
    private long lastStart = -1;

    public ForgeRuntime(GovernanceProvider governance, dev.matriarchwill.vision.VisionDesk.Renderer local) {
        this.governance = governance;
        this.local = local;
    }

    private GovernanceSnapshot effective() {
        var revision = governance.current();
        var override = data.auth().mode();
        if (override == null || override == revision.structureGriefMode()) return revision;
        if (original != revision || selected != override) {
            var tree = revision.toJson();
            tree.addProperty("structure_grief_mode", override.wire());
            effective = GovernanceSnapshot.fromJson(tree);
            original = revision;
            selected = override;
        }
        return effective;
    }

    @SubscribeEvent public void commands(RegisterCommandsEvent event) {
        MatriarchCommands.register(event.getDispatcher(), this);
    }

    @SubscribeEvent public void start(ServerStartedEvent event) {
        server = event.getServer();
        data = QueenData.get(server);
        if (data.quarantined()) return;
        try { hash = Wire.digest(Wire.manifest()); }
        catch (IOException missing) { throw new IllegalStateException("Missing tools manifest", missing); }
        HookCheck.prepare(ForgeRuntime.class.getClassLoader());
        now = server.overworld().getGameTime();
        world = new ForgeWorld(server,data,this::effective,local);
        for (var level : server.getAllLevels()) for (var entity : level.getAllEntities()) {
            world.join(entity,true);
        }
        world.confirmJoins(this::consider);
        claim();
        try {
            assembly = new QueenAssembly(world,data.ledger(),data.bindDomains());
        } catch (RuntimeException invalidState) {
            world.shutdown();
            if (data.quarantine()) return;
            throw invalidState;
        }
        core = assembly.core;
        data.active(assembly);
        world.start();
        var settings = effective();
        bridge = new FileBridge(server.getWorldPath(LevelResource.ROOT),
                settings.inboundCapacity(), settings.outboundCapacity());
    }

    private void refreshScope() {
        if (assembly.scope.equals(data.auth().scopes())) return;
        assembly = assembly.current();
        core = assembly.core;
        data.active(assembly);
    }

    private void consider(Entity entity) {
        if (entity instanceof LivingEntity living && living.isAlive()
                && "spore:matriarch".equals(String.valueOf(ForgeRegistries.ENTITY_TYPES.getKey(entity.getType()))))
            candidates.put(living.getUUID(), living);
    }

    private void claim() {
        var auth = data.auth();
        if (auth.requiresSetup() || auth.active() || !HookCheck.verified("carrier")) return;
        for (var queen : candidates.values()) {
            if (queen.isAlive() && !queen.isRemoved() && queen.level() instanceof ServerLevel level
                    && level.getEntity(queen.getUUID()) == queen
                    && auth.claim(queen.getUUID(), level.dimension().location().toString(),
                            effective().inheritMemoryOnRebirth())) {
                data.setDirty();
                return;
            }
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void joined(EntityJoinLevelEvent event) {
        if (core != null && event.getLevel() instanceof ServerLevel level && level.getServer() == server
                && server.isSameThread()) {
            world.join(event.getEntity(),event.loadedFromDisk());
        }
    }

    @SubscribeEvent public void left(EntityLeaveLevelEvent event) {
        if (core == null || !(event.getLevel() instanceof ServerLevel level)
                || level.getServer() != server || !server.isSameThread()) return;
        var entity = event.getEntity();
        world.leave(entity);
        if (!candidates.remove(entity.getUUID(), entity)) return;
        if (entity.getRemovalReason() == Entity.RemovalReason.KILLED
                || entity instanceof LivingEntity living && living.isDeadOrDying()) defeat(entity.getUUID());
        else suspend(entity.getUUID());
    }

    private void suspend(UUID owner) {
        var prior=data.auth().scopes();
        data.auth().unload(owner);
        if (!prior.equals(data.auth().scopes())) core.revoke(prior,now);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void death(LivingDeathEvent event) {
        // LivingDeathEvent is cancellable. Recheck final health after all listeners before sealing.
        var entity = event.getEntity();
        if (core != null && entity.level() instanceof ServerLevel level && level.getServer() == server
                && server.isSameThread()) world.witnessDeath(entity);
    }

    private void defeat(UUID owner) {
        var prior = data.auth().scopes();
        if (data.auth().death(owner)) {
            core.revoke(prior, now);
            data.setDirty();
        }
    }

    @SubscribeEvent public void changed(net.minecraftforge.event.entity.living.LivingEquipmentChangeEvent event) {
        if (core!=null && event.getEntity().level() instanceof ServerLevel level
                && level.getServer()==server && server.isSameThread()) world.forgetEncounter(event.getEntity());
    }

    private void reconcile() {
        world.confirmJoins(this::consider);
        var owner = data.auth().owner();
        var queen = candidates.get(owner);
        if (queen != null && queen.isDeadOrDying()) {
            candidates.remove(owner);
            defeat(owner);
        } else if (queen != null && queen.isRemoved()) {
            candidates.remove(owner);
            suspend(owner);
        }
        claim();
    }

    @SubscribeEvent public void tick(TickEvent.ServerTickEvent event) {
        if (core == null || event.getServer() != server) return;
        if (event.phase == TickEvent.Phase.START) {
            if (started) return;
            long gameTime = server.overworld().getGameTime();
            if (gameTime <= lastStart) return;
            lastStart = gameTime;
            now = gameTime;
            reconcile();
            refreshScope();
            core.start(now);
            started = true;
            bridge.drainStart(core);
        } else if (started) {
            started = false;
            reconcile();
            boolean rotated = !assembly.scope.equals(data.auth().scopes());
            refreshScope();
            var brief = rotated ? new WakeBriefComposer().compose(data.auth().scopes(),false,now,null,core.overview())
                    : core.end();
            String renderer = assembly.active() ? assembly.vision.rendererStatus() : "unavailable";
            if (!assembly.active()) world.tactics.finishContacts();
            bridge.flushEnd(Wire.view(core, now, renderer, hash, brief));
            data.setDirty();
        }
    }

    String command(MinecraftServer sender, String action, String arg) {
        if (sender != server || data == null || !server.isSameThread()) throw new IllegalStateException();
        if (data.quarantined()) return "母皇存档需要人工复核，已冻结。";
        var auth = data.auth();
        var prior = auth.scopes();
        switch (action) {
            case "setup" -> {
                auth.setup(arg.isEmpty() ? null : GriefMode.valueOf(arg.toUpperCase(Locale.ROOT)));
                data.setupSnapshot(effective());
                claim();
            }
            case "pause" -> { auth.pause(); core.revoke(prior, now); }
            case "resume" -> { auth.resume(); claim(); }
            case "revoke" -> { auth.revoke(); core.revoke(prior, now); }
            case "debug" -> {
                if ("hooks".equals(arg) || arg.isEmpty()) return HookCheck.diagnostic();
                return "bridge".equals(arg) ? "inbox=" + bridge.waiting() + " io_fault=" + bridge.faulted()
                        + " publication_errors=" + assembly.publicationErrors()
                        : "receipts=" + data.ledger().size() + " unresolved=" + data.pendingOrders().size();
            }
            case "status" -> { return status(); }
            default -> throw invalid();
        }
        data.setDirty();
        return status();
    }

    private String status() {
        var auth = data.auth();
        return "reign_mode=" + auth.reignMode() + " requires_setup=" + auth.requiresSetup()
                + " protection=" + effective().structureGriefMode().wire()
                + " renderer=" + (assembly.active() ? assembly.vision.rendererStatus() : "unavailable");
    }

    @SubscribeEvent public void stop(ServerStoppingEvent event) {
        if (server != event.getServer()) return;
        if (bridge != null) {
            data.detach();
            assembly.close();
            world.shutdown();
            if (data.auth().owner() != null) data.auth().unload(data.auth().owner());
            var brief = new WakeBriefComposer().compose(data.auth().scopes(), false, now, null, core.overview());
            bridge.publish(Wire.view(core, now, "unavailable", hash, brief));
            bridge.close();
            data.setDirty();
        }
        candidates.clear();
        server = null;
        data = null;
        bridge = null;
        core = null;
        world = null;
        assembly = null;
        lastStart = -1;
        started = false;
    }
}
