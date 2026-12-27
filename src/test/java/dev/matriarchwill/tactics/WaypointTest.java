package dev.matriarchwill.tactics;

import dev.matriarchwill.tactics.FormationPlanner.Point;
import static dev.matriarchwill.tactics.WaypointPlanner.*;

/** Offline geometry checks. Native path ownership stays at the Forge boundary. */
public final class WaypointTest {
    private WaypointTest() {}
    private static int legs(Point from,Point target,double range,boolean flight) {
        int count=0;
        while (!from.equals(target)) {
            assert ++count<=50;
            var next=step(from,target,range);
            assert next.distance(from)<=Math.max(8,Math.min(24,range*.75))+1e-8;
            if (!flight) {
                int height=ground((int)Math.floor(next.y()),y->y==64).orElseThrow();
                next=new Point(next.x(),height,next.z());
            } else if (target.y()>from.y()) assert next.y()>from.y();
            assert advances(from,next,target);
            from=next;
        }
        return count;
    }
    public static void main(String[] args) {
        if (!WaypointTest.class.desiredAssertionStatus()) throw new IllegalStateException("Enable assertions");
        var start=new Point(0,64,0);
        var far=new Point(200,64,0);
        assert legs(start,far,16,false)==17;
        assert legs(start,far,32,false)==9;
        assert legs(start,new Point(-300,64,0),128,false)==13;
        assert legs(start,new Point(0,224,0),32,true)==7;
        assert legs(start,new Point(0,220,0),16,true)==13;
        assert flightLeg(new Point(0,224,0),start,256);
        assert !flightLeg(new Point(257,224,0),start,256);
        assert flightLeg(new Point(300,224,0),new Point(250,64,0),128);
        assert legs(start,new Point(-120,224,0),32,true)==9;
        assert step(start,new Point(7,64,0),1).x()==7;
        assert step(start,far,1).x()==8 && step(start,far,48).x()==24;
        assert step(start,start,16).equals(start);
        var steps=new FlightSteps();
        var up=new Point(0,224,0);
        for (int expected:new int[]{24,12,6,4}) {
            var attempt=steps.candidate(start,up,32);
            assert attempt.y()==64+expected && advances(start,attempt,up);
            assert steps.retry()==(expected>4);
        }
        assert steps.candidate(start,up,32).y()==88 && steps.retry();
        assert steps.candidate(start,up,32).y()==76;
        steps.reset();
        var near=new Point(0,74,0);
        assert steps.candidate(start,near,32).equals(near) && steps.retry();
        assert steps.candidate(start,near,32).y()==69 && steps.retry();
        assert steps.candidate(start,far,32).x()==24;
        assert ground(76,y->y==64).orElseThrow()==64;
        assert ground(77,y->y==64).isEmpty();
        assert ground(64,y->false).isEmpty();
        assert !advances(start,start,far) && !advances(start,new Point(-1,64,0),far);
        assert advances(start,new Point(4,64,0),far);
        System.out.println("WaypointTest PASS 200 blocks at range 16/32 in 17/9 legs, vertical +160 in 7, diagonal +160 in 9, walls and ground +/-12");
    }
}
