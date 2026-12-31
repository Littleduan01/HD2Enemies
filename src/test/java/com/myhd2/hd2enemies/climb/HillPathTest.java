package com.myhd2.hd2enemies.climb;

import static com.myhd2.hd2enemies.climb.ClimbPath.*;
import java.util.ArrayList;
import java.util.List;

/** Pure Java 21. Use a discrete block for every cell, as in a live sampled wall. */
public final class HillPathTest {
    private static int checks;
    private static void check(boolean ok,String label) {
        if(!ok)throw new AssertionError(label);
        checks++;
    }

    private static List<Box> hill(int levels,int spacing,double edge) {
        List<Box> cells=new ArrayList<>();
        for(int x=-7;x<10;x++)for(int z=-2;z<=2;z++) {
            int high=x<0?0:Math.min(levels,1+x/spacing);
            for(int y=-1;y<high;y++)
                cells.add(new Box(x+edge,y,z-.5,x+edge+1,y+1,z+.5));
        }
        return cells;
    }

    public static void main(String[] args) {
        var guard=new Body(1.617,17.43*1.8/16,20.85*1.8/16,14.55*1.8/16,1.05,.13,false);
        var warrior=new Body(1.215,17.73*1.5/16,18.45*1.5/16,14.1*1.5/16,2.05,.16,false);
        var small=new Body(.636,.82,1.29,.56,6.25,.155,true);
        int total=0,plans=0;
        for(Body b:List.of(warrior,guard)) {
            for(int count=2;count<=4;count++)for(int depth=1;depth<=2;depth++){
                for(double start:new double[]{2.15,2.75,3.5,4.2}) {
                    var cells=hill(count,depth,start);
                    var p=ClimbPath.hill(b,cells,11.75,count);
                    check(p!=null,"route "+count+"/"+depth+" at "+start+" for "+b);
                    plans++;
                    Frame last=null;
                    boolean tilted=false;
                    for(Frame f:p.frames()) {
                        check(corridor(b,last,f,cells),"swept volume");
                        tilted|=f.normal().y()<.93;
                        last=f;
                        total++;
                    }
                    check(tilted,"no pitch");
                    check(last.normal().y()>.999 && Math.abs(last.center().y()-count-b.h())<.0001,"release");
                    check(last.center().x()>=start+(count-1)*depth+.5,"not on top");
                    var ledge=new ArrayList<>(cells);
                    ledge.add(new Box(start,2,-1,start+1,3,1));
                    check(ClimbPath.hill(b,ledge,11.75,count)==null,"blocked clearance");
                }
            }
            var wall=List.of(new Box(-5,-1,-5,15,0,5),new Box(3,0,-5,15,4,5));
            check(ClimbPath.hill(b,wall,9,4)==null,"cannot scale a vertical wall");
            check(ClimbPath.hill(b,hill(4,1,2.75),9.25,4)!=null,"four-high live fixture");
        }
        check(ClimbPath.hill(small,hill(4,1,2.75),9,4)==null,"scavenger branch changed");
        System.out.println("PASS HillPathTest routes="+plans+" frames="+total+" assertions="+checks);
    }
}
