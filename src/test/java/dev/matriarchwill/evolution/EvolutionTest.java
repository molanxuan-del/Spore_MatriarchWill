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
        var lab = new EvolutionLab(w.tools,new EvolutionLab.Authority() {
            public boolean online(String node) { return w.online; }
            public boolean authorized(String source,String node,long tick) { return w.connected; }
            public boolean templateAvailable(String species,String template) { return true; }
            public void inherit(String unit,String template) { throw new AssertionError(); }
        },w.legion,new Random(1));
        lab.handlers().forEach(w.tools::register);
        assert w.tools.listSpecs().stream().filter(s -> w.tools.find(s.op()).isPresent()).count() == 7;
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
        assert w.legion.isDirect("v") && !w.legion.isDirect("other") && !w.legion.isDirect("u");
        System.out.println("EvolutionTest PASS");
    }
}
