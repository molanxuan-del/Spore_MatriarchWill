package dev.matriarchwill.fire;

import dev.matriarchwill.tactics.LaneDWorld;
import dev.matriarchwill.registry.BombardReceipt;
import static dev.matriarchwill.core.Protocol.*;

public final class BombardmentTest {
    static final String LINE = "{'kind':'XZ','x':0,'z':0,'range_min':0,'range_max':10}";
    static final String EXACT = "{'kind':'XYZ','x':0,'y':0,'z':0}";
    static String request(String aim) { return "{'aim':" + aim + ",'shooters':['u','v'],'max_rounds':2}"; }
    public static void main(String[] args) throws Exception {
        LaneDWorld w = new LaneDWorld();
        for (String line : new String[]{LINE,LINE.replace("XZ","XY").replace("'z'","'y'"),
                LINE.replace("XZ","YZ").replace("'x'","'y'")}) {
            var aim = FireSupport.aim(parse(line.replace((char)39,(char)34)));
            assert !FireSupport.point(aim,1,2).equals(FireSupport.point(aim,2,2));
        }
        for (String bad : new String[]{LINE.replace("10","0"),LINE.replace("10","1e999"),
                LINE.replace("'x':0,",""),EXACT.replace("XYZ","XZ"),LINE.replace("XZ","X"),
                LINE.replace("XZ","XX"),EXACT.replace("'x':0,","'x':1,'x':0,")}) {
            boolean failed = false;
            try { FireSupport.aim(parse(bad.replace((char)39,(char)34))); }
            catch (IllegalArgumentException denied) { failed = true; }
            assert failed : bad;
        }
        for (String line : new String[]{LINE,LINE.replace("XZ","XY").replace("'z'","'y'"),
                LINE.replace("XZ","YZ").replace("'x'","'y'")}) {
            var negative = FireSupport.aim(parse(line.replace("'range_min':0","'range_min':-64")
                    .replace("10","-4").replace((char)39,(char)34)));
            assert FireSupport.point(negative,1,1).toString().contains("-34.0");
        }
        var shooter=java.util.UUID.randomUUID();
        var clocks=new LaneDWorld();
        for (int i=0;i<3000;i++) clocks.fire.roundClock().fired(java.util.UUID.randomUUID(),1,20);
        clocks.fire.roundClock().fired(shooter,1,40);
        assert clocks.fire.snapshot(21).get(0).getAsJsonObject().getAsJsonObject("earliestNextFireTick").size()==1;
        clocks.fire.tickEnd(41);
        assert clocks.fire.snapshot().isEmpty();
        System.out.println("PASS A06 3000 expired cooldowns trimmed, active retained until deadline");
        var clock = w.fire.roundClock();
        var point = new FireSupport.Point(2,4,6);
        var cfg = new dev.matriarchwill.registry.BombardConfig("fire",1,false,w.config);
        for (int i=1;i<=5;i++) {
            clock.advance(shooter,cfg,point,i);
            clock.advance(shooter,cfg,point,i);
            assert clock.ready(shooter,point,i,5,false,cfg)==(i==5);
        }
        assert BombardmentManager.RoundClock.interval(40,12.75,20)==65;
        clock.fired(shooter,5,65);
        assert !clock.ready(shooter,point,69,0,false,cfg) && clock.ready(shooter,point,70,0,false,cfg);
        var reload=new LaneDWorld();
        reload.fire.restore(com.google.gson.JsonParser.parseString(w.fire.snapshot().toString()).getAsJsonArray());
        var identity=java.util.UUID.fromString(shooter.toString());
        var wall=new FireSupport.Point(100,2,3);
        var after=reload.fire.roundClock();
        assert reload.fire.ids().isEmpty() && !after.ready(identity,wall,69,0,false,null);
        assert after.ready(identity,wall,70,0,false,null);
        assert after.ready(java.util.UUID.randomUUID(),wall,6,0,false,null);
        after.fired(identity,70,40);
        var again=new LaneDWorld();
        again.fire.restore(reload.fire.snapshot());
        assert !again.fire.roundClock().ready(identity,point,109,0,false,cfg);
        assert again.fire.roundClock().ready(identity,point,110,0,false,cfg);
        var nukeClock=new BombardmentManager.RoundClock();
        for(int i=1;i<=39;i++) nukeClock.advance(shooter,cfg,point,i);
        assert !nukeClock.ready(shooter,point,39,40,true,cfg);
        nukeClock.advance(shooter,cfg,point,41);
        assert !nukeClock.ready(shooter,point,41,40,true,cfg);
        for(int i=42;i<=80;i++) nukeClock.advance(shooter,cfg,point,i);
        assert nukeClock.ready(shooter,point,80,40,true,cfg);
        assert !nukeClock.ready(shooter,point,80,40,true,new dev.matriarchwill.registry.BombardConfig("changed",1,false,w.config));
        int[] shots={0};
        assert FireSupport.volley(i -> i<6,() -> ++shots[0]==2) && shots[0]==6;
        assert !FireSupport.volley(i -> i<3,() -> false);
        assert FireSupport.volley(i -> i<3,() -> null)==null;
        assert QueenHeat.canAfford(w,w,40,50);
        var heat = new QueenHeat();
        float total = 0;
        long paid = 0;
        for (int i = 0; i < 40; i++) {
            var h = heat.takeover(i,i % 2 == 0,w.config);
            total += h.heat();
            paid += h.energy();
            if (i % 2 == 0) assert heat.takeover(i,true,w.config).energy() == 0;
        }
        assert Math.abs(total - 6) < .00001 && paid == FIXED_SCALE;
        assert QueenHeat.ordinary(w.config,8 * FIXED_SCALE) == 4;
        w.ready = false;
        var pending = w.call("bombard_point",request(LINE),"a",3);
        assert pending.accepted() && pending.chargedE() == 0 && amount(pending.privateResult(),"reserved_e") == 48 * FIXED_SCALE;
        w.fire.tickEnd(1);
        w.fire.tickEnd(3);
        assert w.e == 0 && w.b == 0 && w.calls == 0 && w.releases == 1 && w.advances == 2;
        w.ready = true;
        assert w.call("bombard_point",request(LINE),"b",10).accepted();
        w.fire.tickEnd(4);
        w.fire.tickEnd(4);
        w.fire.recordShot(new BombardReceipt("b","v",1,true,false,null),4);
        assert w.b == 16 * FIXED_SCALE && w.e == 24 * FIXED_SCALE && w.fire.roundsFired("b") == 1 && w.heat == 12;
        var panel=new com.google.gson.JsonArray();
        w.fire.appendPanel(panel);
        var row=panel.get(1).getAsJsonObject();
        assert integer(row,"rounds_fired")==1 && integer(row,"applied_count")==2 && string(row,"state").equals("applied");
        var paused=new LaneDWorld();
        paused.fire.restore(w.fire.snapshot());
        paused.fire.tickEnd(5);
        assert paused.fire.stopped("b") && paused.calls==0;
        assert !paused.fire.roundClock().ready(identity,wall,69,0,false,null);
        var stopped = w.ok("order_status","{'action':'cancel','order_id':'b','expected_rev':1}");
        assert amount(stopped,"released_b") == w.b && amount(stopped,"released_e") == w.e;
        w.fire.tickEnd(5);
        assert w.calls == 2 && w.releases == 2;
        assert !w.fire.roundClock().ready(identity,wall,69,0,false,null);
        w.b = w.e = 0;
        assert w.call("bombard_point",request(EXACT),"c",12).accepted();
        w.fire.tickEnd(6);
        w.fire.tickEnd(7);
        assert w.fire.roundsFired("c") == 2 && w.b == 48 * FIXED_SCALE && w.e == 72 * FIXED_SCALE;
        w.launched = false;
        assert w.call("bombard_point",request(EXACT),"d",9).accepted();
        w.fire.tickEnd(8);
        w.fire.tickEnd(9);
        assert w.fire.roundsFired("d") == 0 && w.releases == 4;
        w.launched = null;
        assert w.call("bombard_point",request(EXACT),"unknown",14).accepted();
        w.fire.tickEnd(10);
        w.fire.cancel("unknown",11);
        assert integer(w.fire.status("unknown"),"unknown_count") == 2 && w.releases == 4;
        assert amount(w.fire.status("unknown"),"released_b") == 24 * FIXED_SCALE;
        assert amount(w.fire.status("unknown"),"released_e") == 36 * FIXED_SCALE;
        for (String ref : new String[]{"u","v"}) w.fire.recordShot(new BombardReceipt("unknown",ref,1,false,false,null),12);
        assert w.releases == 5;
        w.armed = true;
        assert w.call("bombard_point",request(EXACT),"armed",20).error() == PublicError.PROTECTED_TARGET;
        var enabled = w.config.toJson();
        enabled.addProperty("allow_armed_nuke_bombard",true);
        w.config = dev.matriarchwill.config.GovernanceSnapshot.fromJson(enabled);
        w.kind = "spore:hindenburg";
        String permit = request(EXACT).replace("'aim':","'allow_armed_nuke':true,'aim':");
        assert !w.call("bombard_point",request(EXACT),"armed2",20).accepted();
        assert w.call("bombard_point",permit,"armed3",20).accepted();
        w.launched = true;
        w.legion.tickEnd(15,12);
        assert flag(w.fire.status("armed3"),"armed_irreversible");
        w.mode("safe_base");
        assert !w.call("bombard_point",permit,"armed4",20).accepted();
        w.armed = false;
        w.mode("safe_base");
        w.inventory = true;
        assert w.call("bombard_point",request(EXACT),"safe",20).error() == PublicError.PROTECTED_TARGET;
        w.mode("standard");
        w.intact = false;
        assert !w.call("bombard_point",request(EXACT),"broken",20).accepted();
        w.intact = true;
        w.loaded = false;
        assert !w.call("bombard_point",request(EXACT),"unloaded",20).accepted();
        System.out.println("BombardmentTest PASS");
    }
}
