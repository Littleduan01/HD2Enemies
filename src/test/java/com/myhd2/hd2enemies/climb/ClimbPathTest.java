package com.myhd2.hd2enemies.climb;

import java.util.ArrayList;
import java.util.List;
import static com.myhd2.hd2enemies.climb.ClimbPath.*;

public final class ClimbPathTest {
    private static int checks;
    private static final Body SMALL=new Body(.636,.82,1.29,.56,6.25,.155,true);
    private static final Body WARRIOR=new Body(1.215,1.67,1.77,1.34,2.1,.16,false);
    private static final Body GUARD=new Body(1.617,1.97,2.35,1.63,1.2,.13,false);

    private static void check(boolean pass,String condition){
        if(!pass)throw new AssertionError(condition);
        checks++;
    }

    static List<Box> up(double h,double depth,double width){
        return List.of(new Box(-5,-1,-6,14,0,6),new Box(2,0,-width,2+depth,h,width));
    }

    static List<Box> down(double h){
        return List.of(new Box(-8,-1-h,-6,2,0,6),new Box(2,-1-h,-6,14,-h,6));
    }

    private static Plan checkRoute(Body b,List<Box> shape,double dx,double dy,int side,String label){
        Plan plan=find(b,shape,dx,dy,side);
        check(plan!=null,label+" missing");
        Frame last=null;
        boolean edge=false;
        for(Frame f:plan.frames()){
            check(corridor(b,last,f,shape),label+" no support/blocked");
            if(f.lead()!=f.trail()) edge=true;
            last=f;
        }
        check(edge,label+" no handoff");
        check(last.center().x()>=1.95 && Math.abs(last.center().y()-dy-b.h())<.002,label+" endpoint "+last.center());
        check(last.normal().y()>.999,label+" surface release");
        return plan;
    }

    public static void main(String[] args){
        Plan ascent=checkRoute(SMALL,up(4,3,5),3.5,4,1,"up");
        Plan descent=checkRoute(SMALL,down(4),4,-4,1,"down");
        Plan post=checkRoute(SMALL,up(6,3,1.5),7,0,-1,"post");
        check(post.wrapped(),"side route");
        checkRoute(SMALL,up(4,3,8),7,0,1,"over");
        checkRoute(SMALL,up(.5,3,8),3,.5,1,"slab");
        checkRoute(WARRIOR,up(2,4,5),4,2,1,"heavy");
        checkRoute(GUARD,up(1,5,4),4,1,1,"brace");
        var stairs=List.of(new Box(-5,-1,-5,2,0,5),
                new Box(2,-1,-5,2.5,.5,5),new Box(2.5,-1,-5,9,1,5));
        checkRoute(SMALL,stairs,4,1,1,"half to full stair");
        checkRoute(SMALL,List.of(new Box(-5,-2,-5,2,0,5),
                new Box(2,-2,-5,2.5,-.5,5),new Box(2.5,-2,-5,9,-1,5)),4,-1,-1,"stair descent");
        check(find(GUARD,up(2,5,6),4,2,1)==null,"guard exceeded its step");
        check(find(WARRIOR,up(4,5,6),4,4,1)==null,"warrior exceeded its step");
        check(find(SMALL,up(4,3,.04),3,4,1)==null,"thin strip");
        check(find(SMALL,List.of(new Box(-5,-1,-6,2,0,6),
                new Box(2,-5,-6,9,-4,6)),4,-4,-1)==null,"unsupported overhang");
        check(find(SMALL,List.of(),1,1,1)==null,"air");
        check(find(SMALL,java.util.Collections.nCopies(MAX_BOXES+1,stairs.getFirst()),4,1,1)==null,
                "box budget");
        check(find(SMALL,stairs,Double.NaN,1,1)==null,"bad coordinate");
        System.out.println("PASS "+checks+" checks: "+ascent.frames().size()+" / "+descent.frames().size()+" / "+post.frames().size());
    }
}
