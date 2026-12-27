package dev.matriarchwill.mind;

import dev.matriarchwill.api.WorldBridgePort.BlockPos;
import dev.matriarchwill.config.GovernanceSnapshot;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;
import static dev.matriarchwill.core.Protocol.*;

/** Pure horizontal routing. Callers supply live, authorized minds in the endpoints' dimension. */
public final class SupplyNetwork {
    private SupplyNetwork() {}
    public record Route(String mode, double distanceBlocks, double pathBlocks, List<String> relayNodeRefs,
                        BigDecimal lossRatio, long delayTicks) {
        public Route { relayNodeRefs=List.copyOf(relayNodeRefs); }
        public long loss(long gross) { return portion(gross,lossRatio,RoundingMode.FLOOR); }
    }
    public static long portion(long gross, BigDecimal ratio, RoundingMode rounding) {
        require(gross>=0 && ratio.signum()>=0 && ratio.compareTo(BigDecimal.ONE)<=0);
        return BigDecimal.valueOf(gross).multiply(ratio).setScale(0,rounding).longValueExact();
    }
    public static double distance(BlockPos a,BlockPos b) {
        return Math.hypot((double)a.x()-b.x(),(double)a.z()-b.z());
    }
    private static BigDecimal loss(long n,double per,double cap) {
        return BigDecimal.valueOf(per).multiply(BigDecimal.valueOf(n)).min(BigDecimal.valueOf(cap));
    }
    private record Path(BlockPos pos,double length,String trail) {}
    private static Path best(Path a,Path b) {
        if (a==null || b.length<a.length || b.length==a.length && b.trail.compareTo(a.trail)<0) return b;
        return a;
    }
    public static Route resolveRoute(BlockPos origin,BlockPos target,Map<String,BlockPos> online,GovernanceSnapshot g) {
        double d=distance(origin,target), radius=g.supplyFreeRadiusBlocks();
        int minimum=g.transferMinDelayTicks();
        long steps=(long)Math.ceil(Math.max(0,d-radius)/g.supplyLossStepBlocks());
        var direct=loss(steps,g.supplyLossPerStep(),g.supplyLossMax());
        long delay=Math.max(minimum,Math.round(d/g.transferSpeedBlocksPerSec()*20));
        var fallback=new Route("direct",d,d,List.of(),direct,delay);
        if (steps==0 || online.isEmpty()) return fallback;

        // A layer fixes the number of relays. Retain the shortest, then lexicographically first prefix per vertex.
        Map<String,BlockPos> remaining=new HashMap<>(online);
        remaining.entrySet().removeIf(e -> e.getKey().equals("vault") || distance(e.getValue(),origin)==0
                || distance(e.getValue(),target)==0);
        Collection<Path> layer=List.of(new Path(origin,0,""));
        for(int hops=1;!remaining.isEmpty();hops++) {
            Map<String,Path> next=new HashMap<>();
            for(var p:layer) for(var node:remaining.entrySet()) {
                double edge=distance(p.pos,node.getValue());
                if (edge<=radius) next.merge(node.getKey(),new Path(node.getValue(),p.length+edge,
                        p.trail+id(node.getKey())+'\0'),SupplyNetwork::best);
            }
            if (next.isEmpty()) return fallback;
            Path winner=null;
            for(var p:next.values()) {
                double last=distance(p.pos,target);
                if(last<=radius) winner=best(winner,new Path(target,p.length+last,p.trail));
            }
            if (winner!=null) {
                var via=loss(hops,g.relayHopLoss(),g.relayLossMax());
                long fast=Math.max(minimum,Math.round(winner.length/g.relaySpeedBlocksPerSec()*20));
                if (via.compareTo(direct)<0 || via.compareTo(direct)==0 && fast<delay)
                    return new Route("relay",d,winner.length,List.of(winner.trail.split("\0")),via,fast);
                return fallback;
            }
            remaining.keySet().removeAll(next.keySet());
            layer=next.values();
        }
        return fallback;
    }
}
