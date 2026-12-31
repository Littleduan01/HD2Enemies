package com.myhd2.hd2enemies.climb;

import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;

/**
 * Outer world-space transform of one surface contact. Keep the ordinary body yaw
 * inside this rotation. The centre lies on the vertical through Entity.position().
 * All values are entity-local immutable snapshots, usable on either physical side.
 */
public record SurfacePose(double normalX, double normalY, double normalZ, double centerY, boolean active,
                          int grip) {
    public SurfacePose(double x,double y,double z,double h,boolean active) {
        this(x,y,z,h,active,0);
    }
    public static final SurfacePose GROUND = new SurfacePose(0, 1, 0, 0, false);
    public static final int ATTACHED = 1 << 30;

    /** Quantise a unit upper-hemisphere normal and the horizontal heading together. */
    static int pack(double x, double y, double z, int direction) {
        double length = Math.sqrt(x*x + y*y + z*z);
        if (!(length > .99) || !Double.isFinite(length) || y < -.0001) return 0;
        int theta = (int)Math.round(Math.acos(Math.clamp(y/length, 0.0, 1.0)) * (16384.0/Math.PI));
        int phi = (int)Math.round(Math.atan2(x,z) * (8192.0/Math.PI));
        return ATTACHED | ((direction & 3) << 28) | (theta << 14) | (phi & 16383);
    }

    // Medium edge poses only use cardinal normals: the two low azimuth bits
    // are exactly zero. Leave non-cardinal wraps and ordinary packets untouched.
    static int packEdge(double x,double y,double z,int direction,int grip) {
        int bits=pack(x,y,z,direction);
        if(bits==0 || grip==0)return bits;
        return Integer.MIN_VALUE | (bits & ~3) | (grip & 3);
    }

    public static SurfacePose unpack(int bits, double centerY) {
        if ((bits & ATTACHED) == 0) return GROUND;
        double theta = ((bits >>> 14) & 16383) * (Math.PI/16384.0);
        int grip = bits<0 ? bits&3 : 0;
        double phi = (bits & (bits<0 ? 16380 : 16383)) * (Math.PI/8192.0);
        double s = Math.sin(theta);
        return new SurfacePose(s*Math.sin(phi), Math.cos(theta), s*Math.cos(phi), centerY, true,grip);
    }

    /** Avoid a zero quaternion when the visual path first reaches the next face. */
    static SurfacePose between(int previous, int current, double centerY, float partialTick) {
        SurfacePose a = unpack(previous,centerY);
        SurfacePose b = unpack(current,centerY);
        return previous==current ? b : interpolate(a,b,partialTick);
    }

    public static SurfacePose interpolate(SurfacePose a,SurfacePose b,double t) {
        if (t>=1) return b;
        if (t<=0) return a;
        if (!a.active && !b.active) return GROUND;
        double centerY = b.active ? b.centerY : a.centerY;
        double x = a.normalX*(1-t)+b.normalX*t;
        double y = a.normalY*(1-t)+b.normalY*t;
        double z = a.normalZ*(1-t)+b.normalZ*t;
        double length = Math.sqrt(x*x+y*y+z*z);
        if (!(length > 1e-8)) return b;
        return new SurfacePose(x/length,y/length,z/length,centerY,true,b.grip!=0 ? b.grip : a.grip);
    }

    // q = shortest arc from world up. Y is never negative (no ceiling locomotion).
    public Quaternionf rotation() {
        return new Quaternionf((float)normalZ, 0, (float)-normalX, (float)(1+normalY)).normalize();
    }

    private Vec3 rotate(double x, double y, double z, double sign) {
        double k = normalX*x + normalZ*z;
        double d = sign*y - k/(1+normalY);
        return new Vec3(x+normalX*d,normalY*y-sign*k,z+normalZ*d);
    }

    private Vec3 around(Vec3 point, Vec3 origin, double sign) {
        if (!active) return point;
        return rotate(point.x-origin.x,point.y-origin.y-centerY,point.z-origin.z,sign)
                .add(origin.x,origin.y+centerY,origin.z);
    }

    public Vec3 inverse(Vec3 point, Vec3 origin) { return around(point, origin, -1); }
    public Vec3 forward(Vec3 point, Vec3 origin) { return around(point, origin, 1); }
    public Vec3 inverseDirection(Vec3 v) { return !active ? v : rotate(v.x,v.y,v.z,-1); }

    /** Transform the centre and expand by |R| times the half extents. */
    public AABB bounds(AABB box, Vec3 origin) {
        if (!active) return box;
        Vec3 c = forward(box.getCenter(),origin);
        Vec3 x = rotate(.5*box.getXsize(),0,0,1);
        Vec3 y = rotate(0,.5*box.getYsize(),0,1);
        Vec3 z = rotate(0,0,.5*box.getZsize(),1);
        return new AABB(c,c).inflate(Math.abs(x.x)+Math.abs(y.x)+Math.abs(z.x),
                Math.abs(x.y)+Math.abs(y.y)+Math.abs(z.y),Math.abs(x.z)+Math.abs(y.z)+Math.abs(z.z));
    }
}
