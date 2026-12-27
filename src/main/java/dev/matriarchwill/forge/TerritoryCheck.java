package dev.matriarchwill.forge;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.level.BlockEvent;
import net.minecraftforge.eventbus.EventBus;
import net.minecraftforge.eventbus.api.*;

/** An actual creature is the actor. A player-only break listener cannot be queried with a fictitious player. */
@Cancelable
@Event.HasResult
public final class TerritoryCheck extends BlockEvent {
    private static final int BUS=busId();
    private final LivingEntity actor;

    public TerritoryCheck(ServerLevel level,BlockPos pos,LivingEntity actor) {
        super(level,pos.immutable(),level.getBlockState(pos));
        this.actor=actor;
    }
    public LivingEntity actor() { return actor; }

    private static int busId() {
        try {
            var field=EventBus.class.getDeclaredField("busID");
            return field.trySetAccessible() ? field.getInt(MinecraftForge.EVENT_BUS) : -1;
        } catch (RuntimeException | ReflectiveOperationException | LinkageError unavailable) { return -1; }
    }

    /** An unknown event bus, or an unadapted player-protection listener, requires an affirmative territory answer. */
    private static boolean requiresAnswer() {
        if (BUS<0) return true;
        var listeners=EventListenerHelper.getListenerList(BlockEvent.BreakEvent.class).getListeners(BUS);
        var common=EventListenerHelper.getListenerList(BlockEvent.class).getListeners(BUS);
        for (var listener:listeners) {
            if (listener instanceof EventPriority) continue;
            boolean shared=false;
            for (var other:common) if (other==listener) { shared=true; break; }
            if (!shared) return true;
        }
        return false;
    }

    static boolean denied(ServerLevel level,BlockPos pos,LivingEntity actor) {
        var event=new TerritoryCheck(level,pos,actor);
        return MinecraftForge.EVENT_BUS.post(event) || event.getResult()==Result.DENY
                || event.getResult()!=Result.ALLOW && requiresAnswer();
    }
}
