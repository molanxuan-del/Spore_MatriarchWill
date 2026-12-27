package dev.matriarchwill.mind;

import dev.matriarchwill.api.WorldBridgePort.BlockPos;
import dev.matriarchwill.config.GovernanceSnapshot;
import java.util.*;
import static dev.matriarchwill.mind.SupplyNetwork.*;

public final class SupplyNetworkTest {
    private static final GovernanceSnapshot G=GovernanceSnapshot.defaults();
    private static BlockPos pos(int x) { return new BlockPos(x,70,0); }
    private SupplyNetworkTest() {}
    public static void main(String[] args) {
        int[] ds={0,180,256,257,512,513,768,769,1000,1024,1025,1280,1281,2000};
        int[] pc={0,0,0,8,8,16,16,24,24,24,32,32,40,40};
        for (int i=0;i<ds.length;i++) {
            var r=resolveRoute(pos(0),new BlockPos(ds[i],-300,0),Map.of(),G);
            assert r.mode().equals("direct") && r.relayNodeRefs().isEmpty() && r.loss(100)==pc[i]:r;
            assert r.delayTicks()==Math.max(40,Math.round(ds[i]/2.0));
        }
        var chain=Map.of("m1",pos(250),"m2",pos(500),"m3",pos(750),"start",pos(0),"target",pos(1000));
        var r=resolveRoute(pos(0),pos(1000),chain,G);
        assert r.mode().equals("relay") && r.loss(100)==9 && r.delayTicks()==250 && r.pathBlocks()==1000;
        assert r.relayNodeRefs().equals(List.of("m1","m2","m3"));
        assert r.loss(Long.MAX_VALUE)==830103483316929822L;
        assert resolveRoute(pos(1000),pos(0),chain,G).relayNodeRefs().equals(List.of("m3","m2","m1"));
        var many=new TreeMap<String,BlockPos>();
        for(int i=1;i<=9;i++) many.put("n"+i,pos(250*i));
        assert resolveRoute(pos(0),pos(2500),many,G).loss(100)==20;
        assert resolveRoute(pos(0),pos(180),many,G).delayTicks()==90;
        assert resolveRoute(pos(0),new BlockPos(200,70,200),Map.of(),G).loss(100)==8;
        var ties=new LinkedHashMap<String,BlockPos>();
        ties.put("a",new BlockPos(200,0,100));
        ties.put("c",new BlockPos(200,0,10));
        ties.put("b",new BlockPos(200,0,-10));
        ties.put("z",pos(140));
        ties.put("w",pos(280));
        assert resolveRoute(pos(0),pos(400),ties,G).relayNodeRefs().equals(List.of("b"));
        var reverse=new TreeMap<String,BlockPos>(Comparator.reverseOrder());
        reverse.putAll(ties);
        assert resolveRoute(pos(0),pos(400),reverse,G).relayNodeRefs().equals(List.of("b"));
        var config=G.toJson();
        config.addProperty("relay_hop_loss",0.08);
        assert resolveRoute(pos(0),pos(400),ties,GovernanceSnapshot.fromJson(config)).mode().equals("relay");
        config.addProperty("relay_speed_blocks_per_sec",40);
        assert resolveRoute(pos(0),pos(400),ties,GovernanceSnapshot.fromJson(config)).mode().equals("direct");
        config.addProperty("relay_hop_loss",0.1);
        config.addProperty("relay_speed_blocks_per_sec",120);
        assert resolveRoute(pos(0),pos(400),ties,GovernanceSnapshot.fromJson(config)).mode().equals("direct");
        assert distance(pos(Integer.MIN_VALUE),pos(Integer.MAX_VALUE))==4294967295d;
        System.out.println("SupplyNetworkTest PASS 14 direct boundaries, 1000 blocks 24%/500 vs 9%/250, 180 blocks 0%/90, hop/length/alias tie, caps");
    }
}
