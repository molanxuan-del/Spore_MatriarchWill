package dev.matriarchwill.tactics;

import java.util.*;
import dev.matriarchwill.tactics.FormationPlanner.*;
import dev.matriarchwill.tactics.LegionManager.*;
import static dev.matriarchwill.core.Protocol.*;
import static dev.matriarchwill.core.UnitTier.*;

public final class LegionTest {
    private static final String DEST = ",'destination':{'pos':{'x':50,'y':0,'z':0},'area_radius':10}";
    public static void main(String[] args) throws Exception {
        LaneDWorld w = new LaneDWorld();
        var l = w.legion;
        w.units.put("arm",w.units.get("u"));
        w.units.put("eye",new Soldier("eye",ORGANOID,true,new Point(99,0,0),true,false,true,List.of()));
        w.ok("manage_direct","{'action':'mark_elite','unit_ref':'u'}");
        assert l.isElite("u") && !l.isDirect("u");
        assert w.call("manage_direct","{'action':'assign_direct','unit_ref':'arm'}").chargedE() == 15 * FIXED_SCALE;
        assert w.call("manage_direct","{'action':'assign_direct','unit_ref':'u'}").chargedE() == 0;
        assert integer(w.ok("manage_direct","{'action':'assign_direct','unit_ref':'eye'}"),"direct_used") == 1;
        w.ok("manage_direct","{'action':'unmark_elite','unit_ref':'u'}");
        assert !l.isElite("u") && l.isDirect("u");
        var shot = w.ok("manage_force","{'action':'select_snapshot','area':{'center':{'x':0,'y':0,'z':0},'radius':4}}");
        w.add("late",2);
        String cmd = "{'order_type':'march','scope':{'snapshot_id':'" + string(shot,"snapshot_id") + "'}" + DEST + "}";
        assert w.call("order_force",cmd,"go",200).chargedE() == 12 * FIXED_SCALE;
        l.tickEnd(1,12);
        assert l.frozenMembers("go").equals(List.of("u","v")) && !w.commands.containsKey("late");
        l.observed("go","u",1);
        assert flag(w.ok("order_status","{'action':'battle_log','order_id':'go'}").getAsJsonArray("orders")
                .get(0).getAsJsonObject(),"observed");
        w.ok("manage_force","{'action':'create_team','team_ref':'one','unit_refs':['u','v'],'leader_ref':'v','formation':'line'}");
        w.ok("manage_force","{'action':'create_team','team_ref':'two','unit_refs':['v','late'],'formation':'reserve'}");
        assert l.expand("one").equals(List.of("u"));
        var recovered = new LegionManager(w.tools,w,() -> w.config,w.fire);
        recovered.restore(parse(l.snapshot().toString()));
        assert recovered.snapshot().equals(l.snapshot()) && recovered.expand("two").equals(List.of("v","late"));
        w.ok("manage_force","{'action':'update_team','team_ref':'one','unit_refs':['u','v','late']}");
        assert !l.snapshot().toString().contains("two");
        w.ok("manage_force","{'action':'retire_units','unit_refs':['u']}");
        assert !l.isDirect("u") && !l.expand("one").contains("u");
        w.ok("manage_force","{'action':'create_team','team_ref':'new','unit_refs':['u']}");
        assert tick(object(l.snapshot(),"ready"),"u") == 11;
        var bridge = new BridgeNarrowingController();
        assert bridge.update(Formation.LINE,true,false) == Formation.COLUMN;
        assert bridge.update(Formation.LINE,false,false) == Formation.COLUMN;
        assert bridge.update(Formation.LINE,false,true) == Formation.LINE;
        var p = new Point(1,0,0);
        var q = new Point(2,0,0);
        var tracker = new FocusTracker();
        var seen = new FocusTracker.Sighting("creeper",q,false,false);
        assert seen.targetable(true) && !seen.targetable(false);
        assert !new FocusTracker.Sighting("ally",q,true,true).targetable(true);
        var focus = List.of("creeper");
        assert tracker.update(focus,List.of(seen),p,4,true).orElseThrow().visibleRef().equals("creeper");
        var lost = tracker.update(focus,List.of(),p,4,true).orElseThrow();
        assert lost.visibleRef() == null && lost.point().equals(q);
        assert tracker.update(focus,List.of(new FocusTracker.Sighting("creeper",new Point(9,0,0),false,true)),p,4,true)
                .orElseThrow().equals(lost);
        assert tracker.update(focus,List.of(seen),p,4,true).orElseThrow().visibleRef() != null;
        int i = 20;
        for (String order : List.of("march","attack_move","attack_area","guard","retreat","scout","assault","expand")) {
            var type = Set.of("scout","assault","expand").contains(order)
                    ? "'order_type':'expedition','expedition_mode':'" + order + "'" : "'order_type':'" + order + "'";
            assert w.call("order_force","{" + type + ",'scope':{'unit_refs':['v']}" + DEST + "}","o"+i,200).accepted();
            l.tickEnd(i++,12);
            var directive = w.commands.get("v");
            assert (directive.expedition() == null ? directive.type().wire() : directive.expedition().wire()).equals(order);
        }
        for (int n = 0; n < 20; n++) w.add("s" + n,n);
        w.paths = 0;
        w.blocked = true;
        assert w.call("order_force","{'order_type':'guard','scope':{'unit_refs':"
                + MilitaryToolHandlers.strings(w.units.keySet().stream().filter(k -> k.startsWith("s")).toList())
                + "}" + DEST + "}","many",100).accepted();
        l.tickEnd(40,100);
        l.tickEnd(40,100);
        assert w.paths == 12;
        assert w.ok("order_status","{'action':'status','order_id':'many'}").toString().contains("blocked");
        assert w.call("order_status","{'action':'cancel','order_id':'many','expected_rev':0}").error() == PublicError.STALE_ORDER;
        w.ok("order_status","{'action':'cancel','order_id':'many','expected_rev':1}");
        assert !w.commands.containsKey("s0");
        w.blocked = false;
        w.add("u",1);
        w.units.put("v",new Soldier("v",EVOLVED,false,p,true,false,true,List.of(seen)));
        String tracking = "{'order_type':'focus_targets','scope':{'unit_refs':['u','v']},"
                + "'indiscriminate':true,'focus_target_refs':['creeper']}";
        assert w.call("order_force",tracking,"track",80).accepted();
        l.tickEnd(50,12);
        assert "creeper".equals(w.commands.get("u").visibleTarget());
        w.add("v",1);
        l.tickEnd(51,12);
        assert w.commands.get("u").visibleTarget() == null && w.commands.get("u").point().equals(q);
        assert w.call("order_force",tracking.replace("'indiscriminate':true","'delivery_mode':'deliver_only'"),
                "delivery",90).chargedE() == 0;
        l.tickEnd(52,12);
        var result = w.ok("order_status","{'action':'status','order_id':'delivery'}")
                .getAsJsonArray("orders").get(0).getAsJsonObject();
        assert flag(result,"delivered") && !result.has("applied");
        System.out.println("LegionTest PASS");
    }
}
