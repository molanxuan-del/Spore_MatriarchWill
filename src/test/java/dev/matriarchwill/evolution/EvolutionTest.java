package dev.matriarchwill.evolution;

import dev.matriarchwill.tactics.LaneDWorld;
import dev.matriarchwill.registry.ToolRegistry;
import java.util.*;
import static dev.matriarchwill.core.Protocol.*;

public final class EvolutionTest {
    private static String request(int level) {
        return "{'action':'bias','source_species':'spore:inf_human','node_ref':'node','target_species':'spore:knight','level':" + level + "}";
    }
    private static final List<String> TABLE = List.copyOf(MutationDraw.DEFAULTS);
    static String Evolve(List<String> choices) { return choices.get(0); }

    public static void main(String[] args) throws Exception {
        LaneDWorld w = new LaneDWorld();
        boolean[] hook={false}, pool={false}, applicable={true};
        int[] version={1}, refunded={0}, inherited={0};
        Set<String> known = new HashSet<>();
        List<String> discoveries = new ArrayList<>();
        var lab = new EvolutionLab(w.tools,new EvolutionLab.Authority() {
            public boolean discovered(String species) { return known.contains(species); }
            public String species(String ref) { return "spore:knight"; }
            public void recordDiscoveredFromSuccession(String species,String source,String successor,long tick) {
                discoveries.add(species+"/"+source+"/"+successor);
            }
            public boolean mutationReady() { return hook[0] && pool[0]; }
            public int templateVersion(String species,String name) { return version[0]; }
            public boolean templateAvailable(String species,String name,int rev) { return applicable[0] && rev>0; }
            public boolean inherit(String unit,String template,int rev) { inherited[0]=rev; return true; }
            public boolean refundUndrawn(String node,String batch,long b,long e) {
                assert b==12*FIXED_SCALE && e==4*FIXED_SCALE;
                refunded[0]++;
                return true;
            }
            public boolean online(String node) { return w.online; }
            public boolean authorized(String source,String node,long tick) { return w.connected; }
            public boolean templateAvailable(String species,String template) { return true; }
            public void inherit(String unit,String template) { throw new AssertionError(); }
        },w.legion,new Random(1));
        lab.handlers().forEach(w.tools::register);
        assert w.tools.listSpecs().stream().filter(s -> w.tools.find(s.op()).isPresent()).count() == 7;
        assert !w.call("tune_mutation",request(1)).accepted();
        hook[0]=true;
        assert !w.call("tune_mutation",request(1)).accepted();
        pool[0]=true;
        for (String action : List.of("quote","bias")) {
            known.clear();
            known.add("spore:inf_human");
            for (String target : TABLE) {
                var denied = w.call("tune_mutation",request(1).replace("bias",action).replace("spore:knight",target));
                assert denied.error()==PublicError.NOT_AVAILABLE && denied.chargedB()==0 && denied.chargedE()==0;
                assert !denied.privateResult().toString().contains(target);
            }
            known.clear();
            known.addAll(TABLE);
            assert w.call("tune_mutation",request(1).replace("bias",action)).error()==PublicError.NOT_AVAILABLE;
            assert w.call("tune_mutation",request(1).replace("bias",action).replace("inf_human","fake"))
                    .error()==PublicError.NOT_AVAILABLE;
        }
        known.add("spore:inf_human");
        System.out.println("PASS D01 quote/bias source gate and four undiscovered targets");
        long b = 0, e = 0;
        for (int level = 1; level <= 5; level++) {
            var weighted = MutationDraw.slots(TABLE,"spore:knight",level);
            assert weighted.size() == 36;
            for (String id : TABLE) assert Collections.frequency(weighted,id) == (id.equals("spore:knight") ? 9 + 3 * level : 9 - level);
            var quote = w.call("tune_mutation",request(level).replace("bias","quote"));
            assert quote.accepted() && quote.chargedB() == 0;
            var applied = w.call("tune_mutation",request(level));
            b += applied.chargedB();
            e += applied.chargedE();
            assert b == 6L * level * (level + 1) * FIXED_SCALE && e == b / 3;
            if (level == 1) assert lab.chooseMutation("u","node",TABLE,1).isPresent();
            else assert integer(applied.privateResult(),"draws_remaining") == 19;
        }
        var slot = new MutationDraw.Slot();
        slot.bind(lab,"u","node",() -> 2);
        var view = slot.candidates(w,TABLE);
        assert view.size() == 4 && view.get(0).equals(TABLE.get(0));
        Evolve(view);
        Evolve(view);
        assert integer(w.ok("tune_mutation",request(5).replace("bias","quote")),"draws_remaining") == 18;
        w.connected = false;
        assert lab.chooseMutation("u","node",TABLE,3).isEmpty();
        w.connected = true;
        assert lab.chooseMutation("u","node",List.of("spore:scamper"),3).isEmpty();
        for (int i = 0; i < 18; i++) assert lab.chooseMutation("u","node",TABLE,4 + i).isPresent();
        assert lab.chooseMutation("u","node",TABLE,23).isEmpty();
        int count = 0;
        for (int n = 0; n < 100; n++) {
            double point = n / 100.0;
            if (MutationDraw.inherit(Map.of("one",.49,"two",.45,"three",.5),.99,new Random() {
                private static final long serialVersionUID = 1L;
                @Override public double nextDouble() { return point; }
            }).isPresent()) count++;
        }
        assert count == 50;
        w.ok("manage_direct","{'action':'assign_direct','unit_ref':'u'}");
        w.add("other",2);
        lab.recordSuccessor("u","v",25);
        lab.recordSuccessor("u","other",25);
        assert discoveries.equals(List.of("spore:knight/u/v"));
        System.out.println("PASS D02 one succession callback per migrated source");
        assert w.legion.isDirect("v") && !w.legion.isDirect("other") && !w.legion.isDirect("u");
        String templated=request(1).replace("'level':","'template_id':'tpl','level':");
        applicable[0]=false;
        assert !w.call("tune_mutation",templated).accepted();
        applicable[0]=true;
        var batch=w.ok("tune_mutation",templated);
        version[0]=2;
        assert integer(w.ok("tune_mutation",templated),"template_ver")==1;
        assert !w.call("tune_mutation",templated.replace("'level':","'template_ver':2,'level':")).accepted();
        assert lab.chooseMutation("other","node",TABLE,1000).isEmpty();
        lab.expire(1000);
        lab.expire(1000);
        assert refunded[0]==1 && !lab.active("node");
        batch=w.ok("tune_mutation",templated);
        assert integer(batch,"template_ver")==2;
        String withdraw="{'action':'withdraw','node_ref':'node','batch_id':'"+string(batch,"batch_id")+"'}";
        assert flag(w.ok("tune_mutation",withdraw),"withdrawn") && !w.call("tune_mutation",withdraw).accepted();
        assert refunded[0]==2;
        w.ok("tune_mutation",templated);
        version[0]=3;
        for(int n=0;n<20;n++) {
            assert lab.chooseMutation("source"+n,"node",TABLE,30+n).isPresent();
            lab.recordSuccessor("source"+n,"heir"+n,30+n);
        }
        assert inherited[0]==2 && !lab.active("node");
        System.out.println("EvolutionTest PASS");
    }
}
