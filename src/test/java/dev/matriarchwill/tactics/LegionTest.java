package dev.matriarchwill.tactics;

import java.util.*;
import dev.matriarchwill.tactics.FormationPlanner.*;
import dev.matriarchwill.tactics.LegionManager.*;
import static dev.matriarchwill.core.Protocol.*;
import static dev.matriarchwill.core.UnitTier.*;

public final class LegionTest {
    private static final String DEST = ",'destination':{'pos':{'x':50,'y':0,'z':0},'area_radius':10}";
    public static void main(String[] args) throws Exception {
        formations();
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
        var publicSnapshot=l.teamPanel().get(0).getAsJsonObject();
        assert string(publicSnapshot,"snapshot_id").equals("s1") && !publicSnapshot.has("member_refs")
                && !publicSnapshot.toString().contains(string(shot,"snapshot_id"));
        w.add("late",2);
        String cmd = "{'order_type':'march','scope':{'snapshot_id':'" + string(shot,"snapshot_id") + "'}" + DEST + "}";
        assert w.call("order_force",cmd,"go",200).chargedE() == 12 * FIXED_SCALE;
        l.tickEnd(1,12);
        assert l.frozenMembers("go").equals(List.of("u","v")) && !w.commands.containsKey("late");
        var panel=l.orderPanel().get(0).getAsJsonObject();
        assert integer(panel,"arrived_count")==0 && integer(panel,"blocked_count")==0
                && string(panel,"snapshot_id").equals("s1") && string(panel,"state").equals("applied");
        l.observed("go","u",1);
        assert !w.ok("order_status","{'action':'battle_log','order_id':'go'}").toString().contains("\"observed\":true");
        assert !l.observed("go",2,"u","arrived",null,1);
        assert !l.observed("go",1,"u","damage",null,1);
        assert !l.observed("go",1,"u","arrived",null,1);
        w.add("u",50);
        assert !l.observed("go",1,"u","arrived",null,0);
        assert !l.observed("go",1,"u","arrived",null,2);
        assert l.observed("go",1,"u","arrived",null,1);
        assert integer(l.orderPanel().get(0).getAsJsonObject(),"arrived_count")==1;
        w.add("u",0);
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
        assert bridge.update(Formation.LINE,false,true) == Formation.COLUMN;
        assert bridge.update(Formation.LINE,false,true) == Formation.COLUMN;
        assert bridge.update(Formation.LINE,false,true) == Formation.LINE;
        var destination = new Point(30,0,0);
        var narrow = new Soldier("head",NORMAL,false,new Point(5,0,0),true,true,false,List.of());
        var crossed = new Soldier("head",NORMAL,false,new Point(15,0,0),true,false,true,List.of());
        var tail = new Soldier("rear",NORMAL,false,new Point(2,0,0),true,false,true,List.of());
        assert bridge.update(Formation.LINE,List.of(narrow,tail),destination,true)==Formation.COLUMN;
        for(int n=0;n<5;n++) assert bridge.update(Formation.LINE,List.of(crossed,tail),destination,true)==Formation.COLUMN;
        for(int n=0;n<3;n++) assert bridge.update(Formation.LINE,List.of(crossed),destination,false)==Formation.COLUMN;
        for(int n=0;n<3;n++) assert bridge.update(Formation.LINE,List.of(crossed),destination,true)==
                (n==2 ? Formation.LINE : Formation.COLUMN);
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
        takeoverAndRoster();
        caps();
        continuity();
        pipeline();
        System.out.println("LegionTest PASS");
    }

    static void takeoverAndRoster() throws Exception {
        var w = new LaneDWorld();
        String march="{'order_type':'march','scope':{'unit_refs':['u']}"+DEST+"}";
        String timed=march.replace("'scope':","'takeover_ticks':40,'scope':");
        var receipt=w.call("order_force",timed,"control",100);
        assert receipt.accepted() && receipt.chargedE()==0 && receipt.heatDelta()==0;
        w.legion.tickEnd(1,0);
        w.blocked=true;
        w.legion.tickEnd(2,12);
        w.blocked=false;
        w.canPost=false;
        w.legion.tickEnd(3,12);
        w.canPost=true;
        for(int i=4;i<=41;i++) w.legion.tickEnd(i,12);
        assert w.takeoverEnergy==185*FIXED_SCALE/100 && Math.abs(w.takeoverHeat-11.1)<.00001 : w.takeoverEnergy;
        assert !w.commands.containsKey("u");
        assert !w.call("order_force",timed.replace(":40,",":1201,"),"tooLong",2000).accepted();
        assert !w.call("order_force",timed.replace("['u']","['u','v']"),"multi",50).accepted();
        w.now=42;
        var window=w.call("order_force",march,"window",100,42L,44L,0);
        assert window.accepted() && window.chargedE()==0 && window.heatDelta()==0;
        w.legion.tickEnd(42,1);
        w.legion.tickEnd(43,1);
        w.legion.tickEnd(44,1);
        assert w.takeoverEnergy==195*FIXED_SCALE/100;
        w.ok("manage_force","{'action':'retire_units','unit_refs':['u']}");
        w.prep=900;
        assert w.call("order_force",march,"low",100,null,null,0).error()==PublicError.BUDGET_LIMIT;
        assert w.funded==0;
        var again=w.call("order_force",march,"ok",100,null,null,900);
        assert again.chargedB()==900 && amount(again.privateResult(),"preparation_b")==900 && w.funded==900;
        assert w.call("manage_direct","{'action':'assign_direct','unit_ref':'u'}").chargedB()==0;
        w.ok("manage_force","{'action':'retire_units','unit_refs':['u']}");
        w.prep=900;
        assert w.call("manage_direct","{'action':'assign_direct','unit_ref':'u'}").chargedB()==900;
        w.ok("manage_force","{'action':'retire_units','unit_refs':['u']}");
        w.prep=900;
        String team="{'action':'create_team','team_ref':'test','unit_refs':['u','v']}";
        assert w.call("manage_force",team).chargedB()==900;
        assert w.call("manage_force",team.replace("create_team","update_team")).chargedB()==0;
        assert w.call("order_force",march.replace("'unit_refs':['u']","'team_ref':'test'"),"team",100).accepted();
        w.legion.tickEnd(54,12);
        assert "team".equals(w.commands.get("u").orderId());
        w.ok("manage_force",team.replace("create_team","update_team").replace("['u','v']","['v']"));
        assert !w.commands.containsKey("u") && w.commands.containsKey("v");
        w.ok("manage_force","{'action':'disband_team','team_ref':'test'}");
        assert w.commands.isEmpty();
        w.units.put("u",new Soldier("u",NORMAL,false,new Point(0,0,0),false,false,true,List.of()));
        assert !w.call("order_force",march,"offline",100).accepted();
        assert !w.call("manage_direct","{'action':'assign_direct','unit_ref':'u'}").accepted();
        w.add("u",50);
        assert w.call("order_force",march.replace("'march'","'expedition','expedition_mode':'expand'"),"expand",100).accepted();
        w.legion.tickEnd(55,12);
        w.legion.tickEnd(56,12);
        assert w.expansions==1 && w.ok("order_status","{'action':'battle_log','order_id':'expand'}")
                .toString().contains("expanded_refs");
    }

    private static final String CONTROL="{'order_type':'guard','takeover_ticks':37,'scope':{'unit_refs':['u']}}";
    static void caps() throws Exception {
        for (long cap:new long[]{0,5999,6000,221999,222000}) {
            var w=new LaneDWorld();
            var receipt=w.call("order_force",CONTROL,"c",100,null,null,0,cap);
            assert receipt.accepted()==(cap>=6000);
            for (int tick=1;tick<=39;tick++) w.legion.tickEnd(tick,12);
            long count=cap/6000;
            assert w.takeoverEnergy==count*6000 && Math.abs(w.takeoverHeat-.3*count)<.00001;
            assert w.issues==count && w.commands.isEmpty();
            if (receipt.accepted()) {
                var report=w.legion.reports().get(0).getAsJsonObject();
                assert amount(report,"remaining_cap_e")==cap%6000 && amount(report,"cap_e")==cap;
                var restored=new LaneDWorld();
                restored.legion.restoreReports(w.legion.reports());
                restored.legion.tickEnd(40,12);
                assert restored.issues==0 && restored.takeoverEnergy==0;
            }
        }
        var w=new LaneDWorld();
        w.call("order_force",CONTROL,"first",100,null,null,0,18000);
        w.call("order_force",CONTROL.replace("'u'","'v'"),"other",100,null,null,0,222000);
        w.legion.tickEnd(1,12);
        w.legion.tickEnd(1,12);
        assert w.takeoverEnergy==12000 && w.commands.size()==2;
        w.legion.cancel("other",1);
        var rates=w.config.toJson();
        rates.addProperty("takeover_e_per_sec",2);
        w.config=dev.matriarchwill.config.GovernanceSnapshot.fromJson(rates);
        w.legion.tickEnd(2,12);
        w.legion.tickEnd(3,12);
        assert w.takeoverEnergy==24000 && w.issues==3 && w.commands.isEmpty();
        w=new LaneDWorld();
        w.call("order_force",CONTROL,"old",100,null,null,0,6000);
        w.call("order_force",CONTROL,"latest",100,null,null,0,6000);
        w.legion.tickEnd(1,12);
        assert w.takeoverEnergy==6000 && w.issues==1 && "latest".equals(w.legion.orderOf("u"));
        System.out.println("PASS caps 0/5999/6000/221999/222000, reload, cancel, parallel and superseding orders");
    }

    static void formations() throws Exception {
        for (String shape:List.of("line","reserve")) {
            var w=new LaneDWorld();
            w.ok("manage_force","{'action':'create_team','team_ref':'pair','unit_refs':['u','v'],'leader_ref':'u','formation':'"+shape+"'}");
            String march="{'order_type':'march','scope':{'team_ref':'pair'},'destination':{'pos':{'x':0,'y':160,'z':0},'area_radius':10}}";
            assert w.call("order_force",march,"up",6200).accepted();
            w.legion.tickEnd(1,12);
            var lead=w.commands.get("u").point();
            var wing=w.commands.get("v").point();
            assert lead.equals(new Point(0,160,0)) && wing.distance(lead)>1.5;
            assert wing.equals(FormationPlanner.slot(new Point(0,0,0),lead,Formation.valueOf(shape.toUpperCase(Locale.ROOT)),1,10));
            w.continuing=true;
            boolean inRange=shape.equals("reserve");
            w.units.put("u",new Soldier("u",NORMAL,false,lead,inRange,false,true,List.of()));
            w.units.put("v",new Soldier("v",NORMAL,false,wing,inRange,false,true,List.of()));
            w.legion.tickEnd(2,12);
            if (inRange) for (int tick=2;tick<=10;tick++) {
                w.legion.tickEnd(tick,12);
                for (String ref:List.of("u","v")) assert w.legion.observed("up",1,ref,"arrived",null,tick);
            }
            assert integer(w.legion.orderPanel().get(0).getAsJsonObject(),"arrived_count")==2;
            var log=w.legion.reports().get(0).getAsJsonObject().getAsJsonArray("battle_log");
            assert log.asList().stream().filter(e -> e.toString().contains("\"stage\":\"arrived\"")).count()==2 : log;
            assert !w.legion.mayContinueFlight("v","up",1);
        }
        var w=new LaneDWorld();
        w.add("v",50);
        assert w.call("order_force","{'order_type':'march','scope':{'unit_refs':['u','v']}"+DEST+"}","lag",6200).accepted();
        w.legion.tickEnd(1,12);
        assert w.commands.get("v").regroup() && !w.legion.observed("lag",1,"v","arrived",null,1);
        w.legion.disconnected("v");
        w.legion.tickEnd(2,12);
        assert w.legion.orderOf("v")==null && !w.legion.observed("lag",1,"v","arrived",null,2);
        System.out.println("PASS N02 line +160 and reserve slots, one arrival per member, regroup and disconnect");
    }

    static void continuity() throws Exception {
        String flight="{'order_type':'march','scope':{'unit_refs':['u']},'destination':{'pos':{'x':0,'y':160,'z':0}}}";
        var w=new LaneDWorld();
        w.ok("order_force",CONTROL);
        w.legion.tickEnd(1,12);
        assert !w.legion.mayContinueFlight("u",w.legion.orderOf("u"),1);
        w.continuing=true;
        var high=new Soldier("u",NORMAL,false,new Point(0,159,0),false,false,true,List.of());
        w.units.put("u",high);
        w.legion.tickEnd(2,12);
        w.add("u",0);
        w.legion.tickEnd(3,12);
        assert w.takeoverEnergy==6000 && w.commands.isEmpty() && w.legion.orderOf("u")==null;
        assert w.call("order_force",flight,"flight",6200).accepted();
        w.legion.tickEnd(4,12);
        assert w.legion.mayContinueFlight("u","flight",1) && !w.legion.mayContinueFlight("u","flight",2);
        w.units.put("u",new Soldier("u",NORMAL,false,new Point(0,90,0),false,false,true,List.of()));
        w.legion.tickEnd(5,12);
        assert !w.legion.observed("flight",1,"u","arrived",null,5);
        w.units.put("u",high);
        w.legion.tickEnd(6,12);
        var flightRow=w.legion.orderPanel().get(1).getAsJsonObject();
        assert integer(flightRow,"arrived_count")==1 && !w.legion.observed("flight",1,"u","entered_area",null,6);
        w.continuing=false;
        w.legion.tickEnd(7,12);
        w.add("u",0);
        w.legion.tickEnd(8,12);
        assert w.legion.orderOf("u")==null && w.commands.isEmpty();
        w.call("order_force",flight,"newflight",6200);
        w.legion.tickEnd(9,12);
        assert w.commands.containsKey("u");
        w.units.remove("u");
        w.legion.tickEnd(10,12);
        w.add("u",0);
        w.legion.tickEnd(11,12);
        assert w.commands.isEmpty();
        var rejected=w.ok("manage_force","{'action':'select_snapshot','unit_refs':['u','absent']}")
                .getAsJsonArray("rejected").get(0).getAsJsonObject();
        assert string(rejected,"unit_ref").equals("absent") && !rejected.has("ref");
        w.ok("manage_direct","{'action':'assign_direct','unit_ref':'u'}");
        w.ok("manage_direct","{'action':'mark_elite','unit_ref':'u'}");
        w.ok("manage_force","{'action':'create_team','team_ref':'line','unit_refs':['u','v']}");
        w.call("order_force",flight,"silent",6200);
        w.legion.tickEnd(12,12);
        int calls=w.rosterCalls;
        var before=w.legion.reports();
        w.legion.lost("u",false);
        w.legion.lost("u",false);
        assert w.rosterCalls==calls+1 && !w.legion.holdsIdentity("u") && w.legion.teamOf("u").isEmpty();
        assert w.legion.reports().equals(before) && !w.legion.isDirect("u") && !w.legion.isElite("u");
        var fresh=new LaneDWorld();
        fresh.legion.restore(w.legion.snapshot());
        assert !fresh.legion.holdsIdentity("u");
        System.out.println("PASS flight arrival, reconnect, takeover cut-off, silent death, unit_ref");
    }

    static void pipeline() throws Exception {
        var w=new LaneDWorld();
        var auth=new dev.matriarchwill.forge.SessionAuthManager();
        auth.setup(null);
        assert auth.claim(UUID.randomUUID(),"minecraft:overworld",false);
        var ledger=new dev.matriarchwill.economy.QueenLedger(w.tools,() -> w.config);
        var pipe=new dev.matriarchwill.core.ToolPipeline(w.tools,() -> w.config,auth,w,e -> true,
                new dev.matriarchwill.core.IdempotencyLedger(),ledger,new dev.matriarchwill.core.ToolPipeline.Gates() {
            public boolean heatFits(dev.matriarchwill.registry.ToolContext c,float amount) { return true; }
            public boolean applyHeat(dev.matriarchwill.registry.ToolContext c,float amount) { return true; }
            public boolean canReplay(dev.matriarchwill.registry.ToolContext c,dev.matriarchwill.core.Envelope.ToolResult r) {
                return true;
            }
        });
        var args=parse("{\"order_type\":\"guard\",\"scope\":{\"unit_refs\":[\"u\"]}}");
        var session=auth.scopes().sessionEpoch();
        w.prep=900;
        long before=ledger.biomass();
        var low=new dev.matriarchwill.core.Envelope.ToolRequest(session,"low","order_force","low",0,null,null,100,0,10*FIXED_SCALE,args);
        assert pipe.submit(low,1).error()==PublicError.BUDGET_LIMIT && ledger.biomass()==before && w.funded==0;
        var ok=new dev.matriarchwill.core.Envelope.ToolRequest(session,"ok","order_force","ok",0,null,null,100,900,10*FIXED_SCALE,args);
        var receipt=pipe.submit(ok,1);
        assert receipt.accepted() && receipt.chargedB()==900 && amount(receipt.privateResult(),"preparation_b")==900 : receipt;
        assert pipe.submit(ok,2).replay() && ledger.biomass()==before-900 && ledger.availableB()==ledger.biomass() && w.funded==900;
        if (w.tools.spec("order_force").orElseThrow().parameters().getAsJsonObject("properties").has("takeover_ticks")) {
            args.addProperty("takeover_ticks",37);
            var zero=new dev.matriarchwill.core.Envelope.ToolRequest(session,"zero","order_force","zero",0,null,null,100,0,0,args);
            assert pipe.submit(zero,2).error()==PublicError.BUDGET_LIMIT && w.takeoverEnergy==0 && w.takeoverHeat==0;
            var req=new dev.matriarchwill.core.Envelope.ToolRequest(session,"live","order_force","live",0,null,null,100,0,222000,args);
            var accepted=pipe.submit(req,2);
            assert accepted.accepted() && accepted.chargedE()==0 && accepted.heatDelta()==0 : accepted;
            for(int i=2;i<=39;i++) w.legion.tickEnd(i,12);
            assert w.takeoverEnergy==222000 && Math.abs(w.takeoverHeat-11.1)<.00001;
            System.out.println("ToolPipeline takeover 37 ticks / 222000 fixed / 11.1 heat, preparation 900 once PASS");
        }
    }
}
