package com.myhd2.hd2enemies.climb;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * A section of loaded collision shapes, in a horizontal cardinal frame. +X is
 * the desired advance, +Y up, +Z across the lane. No block/world references
 * survive planning. All distances are in blocks, including the contact skin.
 */
final class ClimbPath {
    private ClimbPath() {}

    record V(double x, double y, double z) {
        V plus(V o) { return new V(x+o.x, y+o.y, z+o.z); }
        V minus(V o) { return new V(x-o.x, y-o.y, z-o.z); }
        V times(double k) { return new V(k*x,k*y,k*z); }
        double dot(V o) { return x*o.x+y*o.y+z*o.z; }
        double length() { return Math.sqrt(dot(this)); }
        V unit() { return times(1.0/length()); }
        V blend(V other, double t) { return plus(other.minus(this).times(t)); }
    }
    static final V UP = new V(0,1,0);
    static final V ALONG = new V(1,0,0);
    static final V SIDE = new V(0,0,1);
    static final double EPS = 1e-5;
    static final int MAX_BOXES = 640;
    static final int MAX_FRAMES = 320;
    static final double MAX_ANGLE = Math.PI/24;

    record Body(double h, double front, double rear, double width, double maxRise, double speed, boolean wraps) {
        Body reverse() { return new Body(h,rear,front,width,maxRise,speed,wraps); }
    }

    /** The two contacts are independent. During an inside corner one is on
     * the next face, one still on the previous face. Both must be supported. */
    record Anchor(V point,V face) {}
    record Frame(V center, V normal, Anchor lead, Anchor trail) {
        Frame(V center,V normal, Anchor contact) { this(center,normal,contact,contact); }
        Frame reversed() { return new Frame(center,normal,trail,lead); }
    }
    record Box(double x0,double y0,double z0,double x1,double y1,double z1) {
        boolean coversLane() { return z0 <= EPS && z1 >= -EPS; }

        boolean supports(Anchor a) {
            V n=a.face, p=a.point;
            if (Math.abs(n.x)>.5 && Math.abs((n.x>0 ? x1:x0)-p.x)>EPS) return false;
            if (Math.abs(n.y)>.5 && Math.abs((n.y>0 ? y1:y0)-p.y)>EPS) return false;
            if (Math.abs(n.z)>.5 && Math.abs((n.z>0 ? z1:z0)-p.z)>EPS) return false;
            return p.x>=x0-EPS && p.x<=x1+EPS && p.y>=y0-EPS && p.y<=y1+EPS && p.z>=z0-EPS && p.z<=z1+EPS;
        }
    }

    /** AABB against the actual tilted body. The three world axes and the
     * supporting plane reject separated boxes cheaply. A body-basis face
     * or edge cross-axis can only reject more, never admit penetration. */
    private record Hull(V center,V f,V n,V side,double length,double h,double width,V half) {
        static Hull of(Body b,V p,V n) {
            double k=1/(1+n.y);
            V f=new V(1-n.x*n.x*k,-n.x,-n.z*n.x*k);
            V side=new V(-n.z*n.x*k,-n.z,1-n.z*n.z*k);
            V middle=p.plus(f.times((b.front-b.rear)*.5));
            // 5 mm of geometric skin absorbs the chord error (< 0.004 at 7.5 degrees).
            double len=(b.front+b.rear)*.5-.005;
            V half=new V(Math.abs(f.x)*len+Math.abs(n.x)*(b.h-.005)+Math.abs(side.x)*b.width,
                    Math.abs(f.y)*len+Math.abs(n.y)*(b.h-.005)+Math.abs(side.y)*b.width,
                    Math.abs(f.z)*len+Math.abs(n.z)*(b.h-.005)+Math.abs(side.z)*b.width);
            return new Hull(middle,f,n,side,len,b.h-.005,b.width,half);
        }
        private static boolean gap(V dir,double dist,double x,double y,double z,Box box) {
            double radius=(Math.abs(dir.x)*(box.x1-box.x0)+Math.abs(dir.y)*(box.y1-box.y0)
                    +Math.abs(dir.z)*(box.z1-box.z0))*.5;
            return Math.abs(dir.x*x+dir.y*y+dir.z*z) >= dist+radius-EPS;
        }
        boolean intersects(Box box) {
            if (center.x-half.x>=box.x1-EPS || center.x+half.x<=box.x0+EPS
                    || center.y-half.y>=box.y1-EPS || center.y+half.y<=box.y0+EPS
                    || center.z-half.z>=box.z1-EPS || center.z+half.z<=box.z0+EPS) return false;
            double x=center.x-(box.x0+box.x1)*.5, y=center.y-(box.y0+box.y1)*.5, z=center.z-(box.z0+box.z1)*.5;
            return !gap(n,h,x,y,z,box) && !gap(f,length,x,y,z,box) && !gap(side,width,x,y,z,box);
        }
    }

    record Plan(List<Frame> frames, boolean wrapped) {
        Plan { frames=List.copyOf(frames); }
    }

    private static boolean supported(List<Box> shapes,Anchor a) {
        for (Box b:shapes) if (b.supports(a)) return true;
        return false;
    }

    static boolean valid(Body body, Frame frame, List<Box> shapes) {
        if (!supported(shapes,frame.lead) || frame.lead!=frame.trail && !supported(shapes,frame.trail))
            return false;
        // Reject balance on a sliver. On vertical faces lateral supports are
        // sampled in the face plane. Do not bridge a missing central block.
        double toe=Math.min(.34,body.width*.60);
        int good = 0;
        for(int sign=-1;sign<=1;sign+=2) {
            Anchor a=frame.lead;
            V offset=a.face.z==0? SIDE : ALONG;
            if (!supported(shapes,new Anchor(a.point.plus(offset.times(sign*toe)),a.face))) {
                a=frame.trail;
                offset=a.face.z==0? SIDE : ALONG;
                if (!supported(shapes,new Anchor(a.point.plus(offset.times(sign*toe)),a.face))) continue;
            }
            good++;
        }
        if(good==0) return false;
        Hull h=Hull.of(body,frame.center,frame.normal);
        for (Box box:shapes) if(h.intersects(box)) return false;
        return true;
    }

    static boolean corridor(Body body, Frame from, Frame to, List<Box> shapes) {
        if (shapes==null || !valid(body,to,shapes)) return false;
        if (from==null) return true;
        if (to.center.minus(from.center).length()>body.speed+EPS || to.normal.dot(from.normal)<Math.cos(MAX_ANGLE)-EPS) return false;
        // Sample a strict swept middle plus both endpoints, with a small skin
        // for the chord joining two tangent points on a convex rounded corner.
        V mid=to.center.blend(from.center,.5);
        V n=to.normal.plus(from.normal).unit();
        Hull hull=Hull.of(body,mid,n);
        for (Box box:shapes) if(hull.intersects(box)) return false;
        return true;
    }

    /** Query bounds also cover the toe checks and both endpoints. */
    static Box queryBounds(Body b,Frame a,Frame v) {
        Hull h=Hull.of(b,v.center,v.normal);
        double margin=b.speed+.6;
        return new Box(h.center.x-h.half.x-margin,h.center.y-h.half.y-margin,h.center.z-h.half.z-margin,
                h.center.x+h.half.x+margin,h.center.y+h.half.y+margin,h.center.z+h.half.z+margin);
    }

    private record Span(double start,double end,double y) {}
    private static List<Span> profile(List<Box> boxes,double end,double limit) {
        ArrayList<Double> cuts=new ArrayList<>();
        cuts.add(0.0);
        cuts.add(end);
        for (Box b:boxes) if (b.coversLane()) {
            if (b.x0>EPS && b.x0<end) cuts.add(b.x0);
            if (b.x1>EPS && b.x1<end) cuts.add(b.x1);
        }
        cuts.sort(Comparator.naturalOrder());
        ArrayList<Span> runs=new ArrayList<>();
        double y=0;
        for(int i=1;i<cuts.size();i++) {
            double start=cuts.get(i-1),stop=cuts.get(i);
            if(stop-start<=EPS) continue;
            double test=.5*(start+stop);
            // Follow only surface intervals connected to the previous face.
            // Ceilings above a disconnected air gap are clearance obstacles.
            double top=Double.NEGATIVE_INFINITY;
            for(Box b:boxes) if(b.coversLane() && b.x0<test && test<b.x1 && b.y0<=y+EPS)
                top=Math.max(top,b.y1);
            if(!Double.isFinite(top) || top < -limit-EPS) break;
            for(int pass=0;pass<12;pass++) {
                double p=top;
                for(Box b:boxes) if(b.coversLane() && b.x0<test && test<b.x1 && b.y0<=top+EPS)
                    top=Math.max(top,b.y1);
                if(top>limit+EPS || top==p) break;
            }
            if(top>limit+EPS) break;
            y=top;
            if (!runs.isEmpty() && Math.abs(runs.getLast().y-top)<EPS)
                start=runs.removeLast().start;
            runs.add(new Span(start,stop,top));
            if (runs.size()>20) break;
        }
        return runs;
    }

    private static final class Builder {
        final Body body;
        final List<Frame> out=new ArrayList<>();
        boolean overflow;
        Builder(Body body){ this.body=body; }

        void put(Frame f) {
            if (out.size()>=MAX_FRAMES) { overflow=true;return; }
            if(!out.isEmpty() && out.getLast().center.minus(f.center).length()<EPS &&
                    out.getLast().normal.dot(f.normal)>1-EPS) return;
            out.add(f);
        }

        void line(Frame start, Frame end) {
            // Lines only join axis-aligned faces. Snap away the sin(pi)
            // rounding residual of a preceding turned frame.
            V n=new V(Math.rint(start.normal.x),Math.rint(start.normal.y),Math.rint(start.normal.z));
            int steps=1+(int)(end.center.minus(start.center).length()/body.speed);
            for(int i=0;i<=steps && !overflow;i++) {
                V p=start.center.blend(end.center,(double)i/steps);
                put(new Frame(p,n,new Anchor(p.minus(n.times(body.h)),n)));
            }
        }

        Frame flat(double x,double y,double z) {
            return new Frame(new V(x,y+body.h,z),UP,new Anchor(new V(x,y,z),UP));
        }

        // The inner corner is a two-support rotation. The leading sole probes
        // the new wall, the trailing foot remains on the ground until lift-off.
        // On a low step the angle stops when the front reaches its upper lip.
        void inside(V edge,V heading,double front,double rear,double alpha) {
            int steps=1+(int)Math.max(alpha/MAX_ANGLE,alpha*(front+rear+body.h*2)/body.speed);
            for(int i=0;i<=steps;i++) {
                double t=alpha*i/steps;
                double c=Math.cos(t),s=Math.sin(t);
                V n=UP.times(c).minus(heading.times(s));
                V center=edge.minus(heading.times(front*c+body.h*s)).plus(UP.times(rear*s+body.h*c));
                V frontFoot=edge.plus(UP.times((front+rear)*s));
                V rearFoot=edge.minus(heading.times((front+rear)*c));
                put(new Frame(center,n,new Anchor(frontFoot,heading.times(-1)),new Anchor(rearFoot,UP)));
            }
        }

        void convex(V edge,V a,V b,double angle,Anchor first,Anchor last) {
            int steps=1+(int)Math.max(angle/MAX_ANGLE,angle*(body.h+.02)/body.speed);
            for(int i=0;i<=steps;i++) {
                double t=angle*i/steps;
                V n=a.times(Math.cos(t)).plus(b.times(Math.sin(t)));
                double skin=.009*Math.sin(Math.PI*i/steps);
                put(new Frame(edge.plus(n.times(body.h+skin)),n,first,last));
            }
        }

        /** This routine is also used in reverse for a real descent, with the
         * physical head and tail overhangs exchanged. */
        void rise(double edgeX,double from,double to, boolean reverse) {
            int index=out.size();
            V e=new V(edgeX,from,0), heading=reverse?ALONG.times(-1):ALONG;
            double front=reverse?body.rear:body.front,rear=reverse?body.front:body.rear;
            double high=to-from;
            double alpha=high>=front+rear?Math.PI/2:Math.asin(high/(front+rear));
            inside(e,heading,front,rear,alpha);
            if(overflow) return;
            Frame start=out.getLast();
            V top=e.plus(UP.times(high));
            V n=start.normal;
            int steps=1+(int)(start.center.minus(top.plus(n.times(body.h))).length()/body.speed);
            for(int i=1;i<=steps;i++){
                V p=start.center.blend(top.plus(n.times(body.h)),(double)i/steps);
                if (alpha>=Math.PI/2-EPS)
                    put(new Frame(p,n,new Anchor(p.plus(heading.times(body.h)),heading.times(-1))));
                else put(new Frame(p,n,new Anchor(top,UP),new Anchor(top,heading.times(-1))));
            }
            convex(top,n,UP.times(Math.sin(alpha)).plus(heading.times(Math.cos(alpha))),alpha,
                    new Anchor(top,heading.times(-1)),new Anchor(top,UP));
            if(reverse) {
                java.util.Collections.reverse(out.subList(index,out.size()));
                for(int i=index;i<out.size();i++)out.set(i,out.get(i).reversed());
            }
        }
    }

    /** One normal block is appreciably shorter than either medium creature's
     * footprint. A straight shared tangent peaks at just 13--17 degrees. Keep
     * the leading grip on the lip while drawing in the rear pair and continue
     * rotating the trunk until the free end clears the lower floor. */
    private static void stepUp(Builder q, double x, double rise, int pause) {
        Body b=q.body;
        V top=new V(x,rise,0);
        double start=Math.asin(rise/(b.front+b.rear));
        double pitch=Math.toRadians(40);
        q.inside(new V(x,0,0),ALONG,b.front,b.rear,start);
        Anchor crown=new Anchor(top,UP);
        Anchor edge=new Anchor(top,ALONG.times(-1));
        double lift=b.rear-rise/Math.sin(pitch);
        double finish=Math.max(.12,lift+.02);
        // Offset along the common tangent controls the pitch, not wall-clock time.
        // Until the gripping phase the trailing end still touches the lower floor.
        int n=1+(int)((finish+b.front)*1.65/b.speed);
        for(int i=1;i<=n;i++) {
            double t=-b.front+(finish+b.front)*i/n;
            // The transverse overhang can be shorter than the trailing
            // reach required for a raw 40 degree tangent. Finish clocking the
            // rotation at the *fixed* grip point rather than dragging set toes.
            double max=t>=lift ? pitch : Math.asin(rise/(b.rear-t));
            double a=Math.min(max,start+(pitch-start)*i/n);
            V normal=new V(-Math.sin(a),Math.cos(a),0);
            V centre=top.plus(normal.times(b.h)).plus(new V(Math.cos(a),Math.sin(a),0).times(t));
            q.put(new Frame(centre,normal,crown,edge));
        }
        // Require actual material below the lip and above it, not just a point
        // touched by two corners. Re-checked during the entire dwell.
        Frame end=q.out.getLast();
        Frame planted=new Frame(end.center,end.normal,
                new Anchor(top.plus(ALONG.times(.31)),UP),
                new Anchor(top.minus(UP.times(.59)),ALONG.times(-1)));
        q.out.set(q.out.size()-1,planted);
        for(int i=0;i<pause && q.out.size()<MAX_FRAMES;i++)q.out.add(planted);
        int turn=1+(int)(pitch*(b.h+finish+.18)/b.speed);
        for(int i=1;i<=turn;i++) {
            double a=pitch*(1-(double)i/turn);
            V normal=new V(-Math.sin(a),Math.cos(a),0);
            V p=top.plus(normal.times(b.h)).plus(new V(Math.cos(a),Math.sin(a),0).times(finish));
            q.put(new Frame(p,normal,crown,edge));
        }
    }

    /** The transit section is across the edge. A lateral grip faces along
     * it, so exchange the longitudinal and transverse clearances. */
    static Body sideways(Body b) {
        return new Body(b.h,b.width,b.width,Math.max(b.front,b.rear),b.maxRise,b.speed,false);
    }

    static Plan step(Body b,List<Box> boxes,double distance,double goalY,int pause) {
        if (b.wraps || boxes.size()>MAX_BOXES || distance<.25 || !Double.isFinite(distance+goalY))return null;
        var runs=profile(boxes,Math.min(distance+2*b.rear+1,10),b.maxRise);
        if(runs.size()<2 || Math.abs(runs.getFirst().y)>.05)return null;
        Span wall=runs.get(1);
        if(Math.abs(wall.y-1)>.02 || wall.start<b.front-.01 || wall.start>4.5 || wall.start>distance+.05)return null;
        boolean crossing=goalY<.65 && runs.size()>2 && Math.abs(runs.get(2).y)<.05
                && distance>wall.end+b.rear;
        double room=wall.end-wall.start;
        if(!crossing && room<b.h+.08)return null;
        Builder q=new Builder(b);
        q.line(q.flat(0,0,0),q.flat(wall.start-b.front,0,0));
        stepUp(q,wall.start,wall.y,Math.clamp(pause,0,18));
        if (q.overflow) return null;
        if(crossing){
            q.line(q.out.getLast(),q.flat(wall.end,wall.y,0));
            q.rise(wall.end,0,wall.y,true);
        } else {
            double land=Math.min(room-.025,Math.max(b.h+.06,Math.min(distance-wall.start,b.rear)));
            q.line(q.out.getLast(),q.flat(wall.start+land,wall.y,0));
        }
        return accept(q,boxes,false);
    }


    /** Two to four equal full-block risers. Height is per step. A single
     * vertical wall remains subject to the species capability limit. */
    static Plan hill(Body b,List<Box> boxes,double distance,double goalY) {
        if(b.wraps || boxes.size()>MAX_BOXES || distance<1 || goalY<1.7
                || !Double.isFinite(distance+goalY))return null;
        var runs=profile(boxes,Math.min(distance+2*b.rear+1,13),4.02);
        if(runs.size()<3 || runs.size()>5 || Math.abs(runs.getFirst().y)>.05)return null;
        Span first=runs.get(1);
        double spacing=first.end-first.start;
        if(Math.abs(first.y-1)>.02 || first.start>4.5 || spacing<.99 || spacing>2.01
                || runs.getLast().start>distance+.05 || runs.getLast().y>goalY+.35
                || runs.getLast().end-runs.getLast().start<b.h+.05)return null;
        return staircase(runs,b,boxes);
    }



    /** A run of equal stairs is a piecewise support envelope. Climb from the
     * floor to the first available nosing, transfer to successive nosings at
     * their common tangent, then roll over the final lip. For a descending
     * staircase trace the opposite side with front and rear exchanged. */
    private static Plan staircase(List<Span> runs,Body b,List<Box> boxes) {
        boolean reverse=runs.get(1).y<0;
        int n=runs.size()-1;
        double sign=reverse?-1:1;
        double step=Math.abs(runs.get(1).y);
        double spacing=runs.get(1).end-runs.get(1).start;
        boolean full=!b.wraps && !reverse && step>.98 && step<1.02;
        if(n<2 || (!full && step>.61) || spacing<.35 || spacing>(full?2.01:1.25))return null;
        for(int i=1;i<=n;i++){
            Span r=runs.get(i);
            if(Math.abs(r.y-sign*i*step)>EPS ||
                    i<n && Math.abs((r.end-r.start)-spacing)>EPS)return null;
        }
        double front=reverse?b.rear:b.front,rear=reverse?b.front:b.rear;
        double angle=Math.atan(step/spacing);
        double length=front+rear;
        if(rear*Math.sin(angle)>step*n || spacing>length*Math.cos(angle))return null;
        double base=reverse?runs.getLast().y:0;
        double first=reverse?runs.getLast().start:runs.getFirst().end;
        V direction=ALONG.times(sign);
        double room=reverse?runs.getLast().end-first:first;
        if(room<front+.01)return null;
        double landing=reverse?runs.getFirst().end:runs.getLast().end-runs.getLast().start;
        if(landing<.45)return null;
        Builder ascend=new Builder(b);
        if(!reverse)ascend.line(ascend.flat(0,0,0),ascend.flat(first-front,0,0));
        // Maximum advance with the rear foot still on the lower floor is the
        // nearest constraint from all the approached risers at this pitch.
        double x=0;
        var turns=new java.util.TreeSet<Double>();
        // Near the switch to the upper lip, dx/dAngle grows as
        // 1/sin²(angle). Use fine math samples but emit only the frames
        // permitted by both the linear and angular sweep limits.
        int samples=full?160:64;
        for(int j=0;j<=samples;j++)turns.add(angle*j/samples);
        for(int i=1;i<=n && i*step<length*Math.sin(angle);i++)
            turns.add(Math.asin(i*step/length));  // lower edge switches from lip to tread
        Frame pending=null;
        for(double t:turns){
            double c=Math.cos(t), s=Math.sin(t);
            double u=Double.POSITIVE_INFINITY,faceX=0,faceY=0;
            for(int i=1;i<=n;i++){
                double e=(i-1)*spacing;
                double bound=e+c*Math.max(-front,rear-i*step/Math.max(1.e-9,s));
                if(bound<u){u=bound;faceX=e;faceY=Math.min(i*step,length*s);}
            }
            x=first+sign*(u-b.h*s);
            V norm=UP.times(c).minus(direction.times(s));
            Anchor lead=new Anchor(new V(first+sign*faceX,base+faceY,0),direction.times(-1));
            Anchor trail=new Anchor(new V(first+sign*(u-rear*c),base,0),UP);
            Frame frame=new Frame(new V(x,base+b.h*c+rear*s,0),norm,lead,trail);
            if(!full)ascend.put(frame);
            else {
                Frame last=ascend.out.getLast();
                if(pending!=null && !corridor(b,last,frame,boxes))ascend.put(pending);
                pending=frame;
            }
        }
        if(pending!=null)ascend.put(pending);
        double c=Math.cos(angle),s=Math.sin(angle),last=first+sign*(n-1)*spacing;
        double end=last-sign*b.h*s;
        int count=1+(int)(Math.abs(end-x)/(b.speed*c));
        V norm=UP.times(c).minus(direction.times(s));
        for(int j=1;j<=count;j++){
            double u=x+(end-x)*j/count;
            double y=base+n*step+b.h*c+sign*(u-end)*step/spacing;
            int index=Math.clamp((int)Math.floor((sign*(u-first)+b.h*s+front*c+EPS)/spacing),0,n-1);
            Anchor a=new Anchor(new V(first+sign*spacing*index,base+(index+1)*step,0),UP);
            ascend.put(new Frame(new V(u,y,0),norm,a));
        }
        V top=new V(last,base+n*step,0);
        ascend.convex(top,norm,UP.times(s).plus(direction.times(c)),angle,
                new Anchor(top,direction.times(-1)),new Anchor(top,UP));
        double endX=reverse?0:last+Math.min(b.rear,landing*.65);
        ascend.line(ascend.out.getLast(),ascend.flat(endX,base+n*step,0));
        if(!reverse)return accept(ascend,boxes,false);
        if(ascend.overflow)return null;
        Builder descending=new Builder(b);
        for(Frame frame:ascend.out.reversed())descending.put(frame.reversed());
        descending.line(descending.out.getLast(),descending.flat(first+front+.18,base,0));
        return accept(descending,boxes,false);
    }

    private static Plan accept(Builder path,List<Box> boxes,boolean wrap) {
        if(path.overflow || path.out.size()<2)return null;
        Frame previous=null;
        for(Frame f:path.out) {
            if(!corridor(path.body,previous,f,boxes)) return null;
            previous=f;
        }
        return new Plan(path.out,wrap);
    }

    /** Three connected walls around a post. The route is in a second plane,
     * so the two 90 degree turns use the very same swept-edge checks as a lip. */
    private static Plan around(Body b,List<Box> boxes,Span wall,int side) {
        double climb=b.front+b.rear+.15;
        if(wall.y<climb || wall.end-wall.start<.7 || wall.end-wall.start>4.25) return null;
        double z=0;
        for(int pass=0;pass<6;pass++){
            double old=z;
            for(Box box:boxes) if(box.y0<=climb && box.y1>=climb
                    && Math.abs(box.x0-wall.start)<EPS && box.z0<=z+EPS && box.z1>=z-EPS) {
                z=side>0?Math.max(z,box.z1):Math.min(z,box.z0);
            }
            if(z==old) break;
        }
        if(Math.abs(z)<.45 || Math.abs(z)>2.45)return null;
        V left=ALONG.times(-1), lateral=SIDE.times(side);
        V cornerA=new V(wall.start,climb,z),cornerB=new V(wall.end,climb,z);
        Builder q=new Builder(b);
        q.line(q.flat(0,0,0),q.flat(wall.start-b.front,0,0));
        q.inside(new V(wall.start,0,0),ALONG,b.front,b.rear,Math.PI/2);
        if(q.overflow)return null;
        Frame a=new Frame(new V(wall.start-b.h,climb,0),left,new Anchor(new V(wall.start,climb,0),left));
        q.line(q.out.getLast(),a);
        q.line(a,new Frame(cornerA.plus(left.times(b.h)),left,new Anchor(cornerA,left)));
        q.convex(cornerA,left,lateral,Math.PI/2,new Anchor(cornerA,left),new Anchor(cornerA,lateral));
        q.line(q.out.getLast(),new Frame(cornerB.plus(lateral.times(b.h)),lateral,new Anchor(cornerB,lateral)));
        q.convex(cornerB,lateral,ALONG,Math.PI/2,new Anchor(cornerB,lateral),new Anchor(cornerB,ALONG));
        q.line(q.out.getLast(),new Frame(new V(wall.end+b.h,climb,0),ALONG,new Anchor(new V(wall.end,climb,0),ALONG)));
        Builder descent=new Builder(b);
        descent.inside(new V(wall.end,0,0),left,b.rear,b.front,Math.PI/2);
        if(q.overflow || descent.overflow)return null;
        q.line(q.out.getLast(),descent.out.getLast());
        for(Frame x:descent.out.reversed())q.put(x.reversed());
        return accept(q,boxes,true);
    }

    /**
     * Find the first connected elevation change. Stop on the nearest flat
     * surface when the rest of the chase can be resumed by normal navigation.
     */
    static Plan find(Body body,List<Box> boxes,double distance,double goalY,int preferredSide) {
        if(boxes.size()>MAX_BOXES || distance<.12 || !Double.isFinite(distance+goalY))return null;
        List<Span> runs=profile(boxes,Math.min(10,distance+2*body.rear+1),body.maxRise);
        if (runs.size()<2 || Math.abs(runs.getFirst().y)>.05) return null;
        Span wall=runs.get(1);
        if (wall.start>distance+.03 || wall.start>4.5) return null;
        if(runs.size()>=3 && Math.abs(wall.y)<=.61 && (runs.get(2).y-wall.y)*wall.y>0)
            return staircase(runs,body,boxes);
        boolean up=wall.y>0;
        double apron=up?wall.start-body.front:wall.start;
        if (apron<-.01) return null;
        boolean through=up && Math.abs(goalY)<.65 && runs.size()>=3 &&
                Math.abs(runs.get(2).y)<.05 && distance>wall.end+body.rear;
        if(body.wraps && through) {
            Plan p=around(body,boxes,wall,preferredSide<0?-1:1);
            if(p==null)p=around(body,boxes,wall,preferredSide<0?1:-1);
            if(p!=null)return p;
        }
        Builder q=new Builder(body);
        q.line(q.flat(0,0,0),q.flat(apron,0,0));
        if(up)q.rise(wall.start,0,wall.y,false);
        else q.rise(wall.start,wall.y,0,true);
        if(q.overflow)return null;
        if(through) {
            q.line(q.out.getLast(),q.flat(wall.end,wall.y,0));
            q.rise(wall.end,0,wall.y,true);
        } else {
            double from=up?wall.start:wall.start+body.rear;
            double room=wall.end-from;
            if(room<Math.max(.35,body.width*.7))return null;
            double land=Math.min(room*.64,Math.max(body.h+.05,Math.min(distance-from,body.rear)));
            q.line(q.out.getLast(),q.flat(from+land,wall.y,0));
        }
        return accept(q,boxes,false);
    }
}
