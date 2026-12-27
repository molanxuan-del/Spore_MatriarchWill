package dev.matriarchwill.compat;

import dev.matriarchwill.registry.AdapterRegistry;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.EntityMountEvent;
import net.minecraftforge.event.entity.ProjectileImpactEvent;
import net.minecraftforge.event.entity.living.ShieldBlockEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.fml.ModList;

/** Passive, process-local diagnostics. Never forward to the queen or the public state. */
public final class PassiveCompat {
    private static volatile ContactEvidence evidence;

    private PassiveCompat() {}

    static boolean onServerThread() {
        var server = net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
        return server != null && server.isSameThread();
    }

    public static synchronized void register(AdapterRegistry adapters) {
        if (evidence != null) {
            return;
        }
        ContactEvidence detected = ContactEvidence.detect(id -> {
            try {
                return adapters.find(id).map(a -> a.isAvailable()).orElseGet(() -> ModList.get().isLoaded(id));
            } catch (RuntimeException | LinkageError absent) {
                return false;
            }
        });
        if (detected.listensForImpacts()) {
            MinecraftForge.EVENT_BUS.addListener(EventPriority.LOWEST, true,
                    ProjectileImpactEvent.class, PassiveCompat::onImpact);
        }
        if (detected.checksTags()) {
            MinecraftForge.EVENT_BUS.addListener(EventPriority.LOWEST, true,
                    ShieldBlockEvent.class, PassiveCompat::onShield);
        }
        if (detected.listensForMounts()) {
            MinecraftForge.EVENT_BUS.addListener(EventPriority.LOWEST, true,
                    EntityMountEvent.class, PassiveCompat::onMount);
        }
        if (detected.checksShips()) {
            ShipAssembly.register(detected);
        }
        evidence = detected;
    }

    // Even a cancelled impact is only a candidate. Never read a block at the hit position.
    private static void onImpact(ProjectileImpactEvent event) {
        ContactEvidence current = evidence;
        Projectile projectile = event.getProjectile();
        if (current == null || projectile == null || !(projectile.level() instanceof ServerLevel level)
                || !onServerThread()) {
            return;
        }
        HitResult hit = event.getRayTraceResult();
        if (hit == null || hit.getType() == HitResult.Type.MISS) {
            return;
        }
        current.impact(current.checksTags() ? projectile.getTags() : null,
                hit instanceof EntityHitResult entityHit ? entityHit.getEntity() : null);
    }

    private static void onShield(ShieldBlockEvent event) {
        ContactEvidence current = evidence;
        if (current == null || !(event.getEntity().level() instanceof ServerLevel level)
                || !onServerThread()) {
            return;
        }
        // The direct object is already on the source. Never follow an owner reference.
        var source = event.getDamageSource();
        if (source != null && source.getDirectEntity() instanceof Projectile projectile
                && projectile.level() == level) {
            current.shield(projectile.getTags());
        }
    }

    private static void onMount(EntityMountEvent event) {
        ContactEvidence current = evidence;
        if (current != null && event.isMounting() && event.getLevel() instanceof ServerLevel level
                && onServerThread()) {
            // A mount candidate is neither a confirmed passenger nor a ship reference.
            current.mount(event.getEntityBeingMounted());
        }
    }

    /** Only for an existing server-side block contact already holding these references. */
    public static void observeBlockContact(Object blockEntity, Object ship) {
        ContactEvidence current = evidence;
        if (current != null) {
            current.blockContact(blockEntity, ship);
        }
    }

    static ContactEvidence.CallbackCounts callbackCounts() {
        ContactEvidence current = evidence;
        return current == null ? new ContactEvidence.CallbackCounts(0, 0, 0, 0) : current.callbackCounts();
    }

    static ContactEvidence.Counts counts() {
        ContactEvidence current = evidence;
        return current == null ? new ContactEvidence.Counts(0, 0, 0, 0) : current.counts();
    }
}
