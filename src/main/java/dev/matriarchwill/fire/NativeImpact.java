package dev.matriarchwill.fire;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;

/** Server-thread bridge to the launch/charge proof owned by ForgeTactics. */
public final class NativeImpact {
    private NativeImpact() {}
    @FunctionalInterface public interface Gate {
        boolean permits(Entity source,BlockPos center,int radius);
    }
    private static final ThreadLocal<Gate> ACTIVE=new ThreadLocal<>();
    public static void install(Gate gate) { ACTIVE.set(java.util.Objects.requireNonNull(gate)); }
    public static void uninstall(Gate gate) { if (ACTIVE.get()==gate) ACTIVE.remove(); }
    public static boolean installed() { return ACTIVE.get()!=null; }

    public static boolean allows(Entity source,BlockPos center,int radius) {
        if (source.level().isClientSide) return true;
        try {
            var gate=ACTIVE.get();
            if (gate==null) return !source.getPersistentData().contains("matriarchwill:ordnance");
            return gate.permits(source,center.immutable(),radius);
        } catch (RuntimeException | LinkageError unavailable) { return false; }
    }
}
