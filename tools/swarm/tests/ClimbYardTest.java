package com.myhd2.hd2enemies.climb;

import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static com.myhd2.hd2enemies.climb.ClimbPath.*;

/** Run from the repository root on the NeoForge main compile classpath. Reads the
 * actual  test structure. Its block set has one bottom slab and a single
 * bottom straight stair orientation. Unknown block profiles fail the fixture. */
public final class ClimbYardTest {
    private static final Body SMALL=new Body(.636,7.26*1.8/16,11.52*1.8/16,4.97*1.8/16,6.25,.155,true);
    private static final ArrayList<Box> world=new ArrayList<>();
    private static int checks;
    private static int samples;
    private static double maxGap, maxAngle, maxFloatError;

    private static void check(boolean pass, String why) {
        if(!pass) throw new AssertionError(why);
        checks++;
    }

    private static void load(Path file) throws java.io.IOException {
        var n=NbtIo.readCompressed(file,NbtAccounter.create(2<<20));
        var palette=n.getList("palette", Tag.TAG_COMPOUND);
        var blocks=n.getList("blocks",Tag.TAG_COMPOUND);
        check(blocks.size()==2031,"unexpected structure revision");
        for(int i=0;i<blocks.size();i++){
            var block=blocks.getCompound(i);
            var pos=block.getList("pos",Tag.TAG_INT);
            int x=pos.getInt(0),y=pos.getInt(1),z=pos.getInt(2);
            var state=palette.getCompound(block.getInt("state"));
            var name=state.getString("Name");
            var props=state.getCompound("Properties");
            switch(name){
                case "minecraft:smooth_stone_slab" -> {
                    check(props.getString("type").equals("bottom"),"slab");
                    world.add(new Box(x,y,z,x+1,y+.5,z+1));
                }
                case "minecraft:polished_deepslate_stairs" -> {
                    check(props.getString("half").equals("bottom")
                            && props.getString("facing").equals("south")
                            && props.getString("shape").equals("straight"),"stair");
                    world.add(new Box(x,y,z,x+1,y+.5,z+1));
                    world.add(new Box(x,y+.5,z+.5,x+1,y+1,z+1));
                }
                case "minecraft:polished_deepslate","minecraft:deepslate_tiles","minecraft:sea_lantern",
                        "minecraft:cyan_concrete","minecraft:orange_concrete","minecraft:yellow_concrete",
                        "minecraft:smooth_stone","minecraft:cut_copper","minecraft:polished_basalt" ->
                        world.add(new Box(x,y,z,x+1,y+1,z+1));
                default -> throw new AssertionError(name);
            }
        }
    }

    private static List<Box> scene(double x,double y,double z,int dx,int dz,boolean cut) {
        List<Box> result=new ArrayList<>();
        for(Box b:world) {
            if(cut && b.x0()==7 && b.y0()==3 && b.z0()==20)continue;
            double u0=(b.x0()-x)*dx+(b.z0()-z)*dz,u1=(b.x1()-x)*dx+(b.z1()-z)*dz;
            double w0=(b.z0()-z)*dx-(b.x0()-x)*dz,w1=(b.z1()-z)*dx-(b.x1()-x)*dz;
            double left=Math.min(u0,u1),right=Math.max(u0,u1),front=Math.min(w0,w1),back=Math.max(w0,w1);
            if(right< -3 || left>11 || front>4.2 || back< -4.2)continue;
            result.add(new Box(left,b.y0()-y,front,right,b.y1()-y,back));
        }
        return result;
    }

    private static void verifyPose(Frame f,int heading) {
        var v=f.normal();
        SurfacePose pose=SurfacePose.unpack(SurfacePose.pack(v.x(),v.y(),v.z(),heading),SMALL.h());
        check(pose.active(),"active flag");
        Vec3 origin=new Vec3(154,71,-128);
        Vec3 b=new Vec3(.514,.45,1.32);
        Vec3 worldPoint=pose.forward(origin.add(b),origin);
        check(pose.inverse(worldPoint,origin).distanceToSqr(origin.add(b))<1e-16,"point round trip");
        check(pose.inverseDirection(worldPoint.subtract(origin).add(0,-SMALL.h(),0))
                .distanceToSqr(b.add(0,-SMALL.h(),0))<1e-16,"ray round trip");
        Vector3f client=pose.rotation().transform(new Vector3f((float)b.x,(float)(b.y-SMALL.h()),(float)b.z));
        maxFloatError=Math.max(maxFloatError,worldPoint.distanceTo(origin.add(client.x,client.y+SMALL.h(),client.z)));
        check(maxFloatError<1e-6,"render/contact mismatch");
        AABB broad=pose.bounds(new AABB(origin.subtract(b),origin.add(b)),origin).inflate(1e-6);
        for(int i=0;i<8;i++) {
            Vec3 local=origin.add((i&1)==0?b.x:-b.x,(i&2)==0?b.y:-b.y,(i&4)==0?b.z:-b.z);
            check(broad.contains(pose.forward(local,origin)),"broad phase lost part");
        }
    }

    private static Plan trial(List<Box> data, double dx, double dy, int side,boolean wrapped,String label) {
        var path=find(SMALL,data,dx,dy,side);
        check(path!=null,label+" rejected");
        check(path.wrapped()==wrapped,label+" wrong route");
        Frame last=null;
        int contacts=0;
        for(Frame f:path.frames()) {
            check(corridor(SMALL,last,f,data),label+" support failure");
            if(!f.lead().face().equals(f.trail().face()))contacts++;
            if(last!=null) {
                maxGap=Math.max(maxGap,f.center().minus(last.center()).length());
                maxAngle=Math.max(maxAngle,Math.toDegrees(Math.acos(Math.clamp(f.normal().dot(last.normal()),-1,1))));
            }
            verifyPose(f, side==1?1:3);
            last=f;
            samples++;
        }
        check(contacts>0,label+" no handoff");
        check(last!=null && last.normal().y()>.99999 && Math.abs(last.center().y()-SMALL.h()-dy)<EPS,label+" not landed");
        check(maxGap<=SMALL.speed()+EPS && maxAngle<=7.51,label+" jump");
        return path;
    }

    public static void main(String[] args)throws Exception {
        load(Path.of("maps/swarm-0018/surface.nbt"));
        for(int j=0;j<20;j++){
            double lane=7.035+j*.151;
            trial(scene(lane,1,11.4,0,-1,false),5,4,-1,false,"north wall "+j);
            trial(scene(lane,1,1.9,0,1,false),4.6,4,1,false,"south wall "+j);
            trial(scene(lane,5,6.2,0,1,false),4,-4,1,false,"south descent "+j);
            trial(scene(lane,5,6.6,0,-1,false),4,-4,-1,false,"north descent "+j);
            trial(scene(lane,1,11.4,0,-1,false),9,0,-1,false,"north continuous "+j);
            trial(scene(lane,1,1.9,0,1,false),9,0,1,false,"south continuous "+j);
            double near=6.22+j*.03;
            trial(scene(near,1,16.5,0,1,false),8,0,1,true,"post + "+j);
            trial(scene(near,1,24.5,0,-1,false),8,0,-1,true,"post - "+j);
        }
        var post=trial(scene(10.5,1,20.5,-1,0,false),8,0,1,true,"copper");
        var cut=scene(10.5,1,20.5,-1,0,true);
        check(post.frames().stream().anyMatch(f->!valid(SMALL,f,cut)),"support removal ignored");
        var blocked=new ArrayList<>(scene(9.5,1,11.4,0,-1,false));
        blocked.add(new Box(3.2,4.1,-.7,4.3,5.55,.7));
        check(find(SMALL,blocked,5,4,1)==null,"blocked lip");
        trial(scene(13.5,1,15,0,1,false),9,4,1,false,"half steps");
        var shelf=scene(17.5,1,20.5,0,1,false);
        check(find(SMALL,shelf,4,3.5,1)==null,"unsupported shelf");
        check(!corridor(SMALL,null,post.frames().getFirst(),null),"unloaded entry");
        check(!corridor(SMALL,post.frames().get(72),post.frames().get(73),null),"unloaded continuation");
        check(SurfacePose.unpack(0,SMALL.h())==SurfacePose.GROUND,"identity");
        System.out.println("PASS -D actual yard solids="+world.size()+" 20x2 ascent, 20x2 descent, 20x2 over wall, 20x2 post, "
                +"half steps, removed support, unsupported shelf, blocked lip, unloaded entry and continuation; "
                +"frames="+samples+" maxStep="+maxGap+" maxDeg="+maxAngle+" renderDelta="+maxFloatError+" checks="+checks);
    }
}
