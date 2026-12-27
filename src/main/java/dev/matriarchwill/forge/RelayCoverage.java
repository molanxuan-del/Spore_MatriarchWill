package dev.matriarchwill.forge;

import dev.matriarchwill.api.WorldBridgePort.BlockPos;
import dev.matriarchwill.mind.SupplyNetwork;
import java.util.*;
import java.util.function.Predicate;

/** Owned remote deployments can operate in isolation. Only live, awake relays extend admission to wild nodes. */
final class RelayCoverage {
    private RelayCoverage() {}
    static <T> void connect(BlockPos queen,double radius,Map<T,BlockPos> eligible,Predicate<T> owned,Predicate<T> online) {
        var waiting=new LinkedHashMap<>(eligible);
        var frontier=new ArrayDeque<BlockPos>();
        frontier.add(queen);
        while (!frontier.isEmpty()) {
            var center=frontier.removeFirst();
            var it=waiting.entrySet().iterator();
            while (it.hasNext()) {
                var node=it.next();
                if (!owned.test(node.getKey()) && SupplyNetwork.distance(center,node.getValue())>radius) continue;
                if (online.test(node.getKey())) frontier.addLast(node.getValue());
                it.remove();
            }
        }
    }
}
