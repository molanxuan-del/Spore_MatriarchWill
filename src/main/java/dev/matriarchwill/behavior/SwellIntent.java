package dev.matriarchwill.behavior;

import dev.matriarchwill.api.WorldBridgePort.BlockPos;
import dev.matriarchwill.registry.TacticalDirective;
import java.util.*;
import static dev.matriarchwill.core.Protocol.*;

/** A live, revocable Griefer charge. No entity or callback survives a reload. */
public record SwellIntent(String unitRef,String orderId,int orderVersion,long actionVersion,BlockPos targetPos,
                          String face,String blockId,String targetPreference,List<String> targetBlocks,long expiresTick) {
    public SwellIntent {
        Objects.requireNonNull(targetPos);
        Objects.requireNonNull(face);
        Objects.requireNonNull(blockId);
        targetBlocks=List.copyOf(targetBlocks);
        require(actionVersion>0 && expiresTick>0 && orderVersion>=0);
    }
    public static SwellIntent bind(TacticalDirective d,String order,int revision,long version,BlockPos target,
                                   String face,StructureGriefGuard.ObservedBlock surface) {
        return bind(d,order,revision,version,target,face,surface,d.expiresTick());
    }
    /** A short evaluation slot may refresh within a fixed native charge deadline. */
    public static SwellIntent bind(TacticalDirective d,String order,int revision,long version,BlockPos target,
                                   String face,StructureGriefGuard.ObservedBlock surface,long deadline) {
        require("breach_path".equals(d.actionId()));
        var params=d.params();
        DefaultBehaviorBlocks.validateTarget(params);
        String pref=params.has("target_preference") ? string(params,"target_preference") : "blocking_only";
        var selectors=new ArrayList<String>();
        if (DefaultBehaviorBlocks.specific(params)) {
            require(surface.matches(params));
            params.getAsJsonArray("target_blocks").forEach(s -> selectors.add(s.getAsString()));
        }
        return new SwellIntent(d.unitRef(),order,revision,version,target,face,surface.id(),pref,selectors,deadline);
    }
    /** Supply the freshly re-raycast face and current permitsAction result, never cached visibility. */
    public Optional<SwellIntent> revalidate(long now,TacticalDirective current,String order,int revision,long version,
                                            BlockPos first,String side,StructureGriefGuard.ObservedBlock surface,
                                            boolean authorized,boolean swelling) {
        if (!swelling || !authorized || now>=expiresTick || current==null || now>=current.expiresTick()
                || !unitRef.equals(current.unitRef()) || !"breach_path".equals(current.actionId())
                || !Objects.equals(orderId,order) || orderVersion!=revision || actionVersion!=version
                || !targetPos.equals(first) || !face.equals(side) || surface==null || !blockId.equals(surface.id()))
            return Optional.empty();
        try {
            var next=bind(current,order,revision,version,first,side,surface,expiresTick);
            return targetPreference.equals(next.targetPreference) && targetBlocks.equals(next.targetBlocks)
                    ? Optional.of(next) : Optional.empty();
        } catch (RuntimeException | LinkageError invalid) { return Optional.empty(); }
    }
}
