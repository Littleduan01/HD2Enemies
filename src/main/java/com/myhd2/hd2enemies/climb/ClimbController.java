package com.myhd2.hd2enemies.climb;

import com.myhd2.hd2enemies.combat.director.TerminidCombatDirectors;
import com.myhd2.hd2enemies.combat.group.GroupState;
import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.myhd2.hd2enemies.entity.terminid.HiveGuardEntity;
import com.myhd2.hd2enemies.entity.terminid.ScavengerEntity;
import com.myhd2.hd2enemies.entity.terminid.WarriorEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static com.myhd2.hd2enemies.climb.ClimbPath.*;

/**
 * Bounded, server-side surface movement. Only the consecutive sampled frames of
 * the chosen route are kept on the entity. During execution each new swept
 * patch is re-read from loaded chunks, including its two supporting faces.
 * No navigation object, world, block entity or target is retained by this class.
 */
public final class ClimbController {
    public static final boolean ENABLED=Boolean.parseBoolean(System.getProperty("hd2enemies.climb","true"));
    private static final double[] YAW={-90,0,90,180};
    private static long budgetTime=Long.MIN_VALUE;
    private static int plans;
    private static boolean permit(ServerLevel level) {
        long now=level.getServer().getTickCount();
        if(now!=budgetTime){budgetTime=now;plans=0;}
        return ++plans<=3;
    }

    private record Basis(Vec3 origin,int dx,int dz,int direction) {
        Vec3 world(V v) {
            return origin.add(dx*v.x()-dz*v.z(),v.y(),dz*v.x()+dx*v.z());
        }
        V local(double x,double y,double z) {
            double vx=x-origin.x, vz=z-origin.z;
            return new V(vx*dx+vz*dz,y-origin.y,vz*dx-vx*dz);
        }
        private Box convert(AABB shape,int x,int y,int z) {
            V a=local(x+shape.minX,y+shape.minY,z+shape.minZ);
            V b=local(x+shape.maxX,y+shape.maxY,z+shape.maxZ);
            return new Box(Math.min(a.x(),b.x()),a.y(),Math.min(a.z(),b.z()),
                    Math.max(a.x(),b.x()),b.y(),Math.max(a.z(),b.z()));
        }

        /** Missing cells cancel this patch. getChunkNow never adds a ticket. */
        List<Box> read(TerminidEntity entity,ServerLevel level,Box region) {
            Vec3 a=world(new V(region.x0(),region.y0(),region.z0()));
            Vec3 b=world(new V(region.x1(),region.y1(),region.z1()));
            int x0=Mth.floor(Math.min(a.x,b.x)),x1=Mth.floor(Math.max(a.x,b.x));
            int z0=Mth.floor(Math.min(a.z,b.z)),z1=Mth.floor(Math.max(a.z,b.z));
            int y0=Math.max(level.getMinBuildHeight(),Mth.floor(a.y)-1),y1=Math.min(level.getMaxBuildHeight()-1,Mth.floor(b.y));
            if(y1<y0 || (x1-x0+1L)*(y1-y0+1)*(z1-z0+1)>3600)return null;
            var list=new ArrayList<Box>();
            BlockPos.MutableBlockPos p=new BlockPos.MutableBlockPos();
            CollisionContext context=CollisionContext.of(entity);
            for(int cx=x0>>4;cx<=(x1>>4);cx++)for(int cz=z0>>4;cz<=(z1>>4);cz++){
                LevelChunk chunk=level.getChunkSource().getChunkNow(cx,cz);
                if(chunk==null)return null;
                int ax=Math.max(x0,cx<<4),bx=Math.min(x1,(cx<<4)+15);
                int az=Math.max(z0,cz<<4),bz=Math.min(z1,(cz<<4)+15);
                for(int x=ax;x<=bx;x++)for(int z=az;z<=bz;z++)for(int y=y0;y<=y1;y++){
                    p.set(x,y,z);
                    var state=chunk.getBlockState(p);
                    if(state.isAir())continue;
                    var shape=state.getCollisionShape(level,p,context);
                    if(shape.isEmpty())continue;
                    for(AABB box:shape.toAabbs()) {
                        if(list.size()==MAX_BOXES)return null;
                        list.add(convert(box,x,y,z));
                    }
                }
            }
            return list;
        }
    }

    private Plan route;
    private Body body;
    private Basis basis;
    private int step;
    private int lastTravel;
    private int grip;
    private boolean hill;
    private int facing;
    private int held;
    private long broken;
    private int retryTick;
    private int braceUntil;
    private int alignment;
    private UUID seen;
    private Vec3 lastGoal;
    private int expires;
    private int lastContactTick=Integer.MIN_VALUE;
    private String status="ground";
    private int finished;
    private int aborted;
    private int lastStep;
    private int total;

    public static String inspect(TerminidEntity entity, ClimbController c) {
        var pose=SurfaceClimb.pose(entity,1);
        String state=!ENABLED?"disabled":!supports(entity)?"ground-navigation":c==null?"ground":c.status;
        return String.format(java.util.Locale.ROOT,
                "[HD2Enemies] climb id=%d species=%s active=%s normal=(%.4f,%.4f,%.4f) yaw=%.1f " +
                "pos=(%.3f,%.3f,%.3f) progress=%d/%d state=%s finished=%d aborted=%d grip=%d held=%d",
                entity.getId(),entity.speciesId().getPath(),pose.active(),pose.normalX(),pose.normalY(),pose.normalZ(),
                entity.yBodyRot,entity.getX(),entity.getY(),entity.getZ(),c==null?0:c.lastStep,
                c==null?0:c.total,state,c==null?0:c.finished,c==null?0:c.aborted,pose.grip(),c==null?0:c.held);
    }

    /** Explicit local capability table: the tank and the Titan never enter this path. */
    public static boolean supports(TerminidEntity e) {
        return ENABLED && (e instanceof ScavengerEntity || e instanceof WarriorEntity || e instanceof HiveGuardEntity);
    }

    private static Body bodyFor(TerminidEntity mob){
        double h=SurfaceClimb.height(mob),s=mob.hitTransform().scale()/16;
        if(!(s>0) || !Double.isFinite(s) || h>2.3)return null;
        if(mob instanceof ScavengerEntity)
            return new Body(h,7.26*s,11.52*s,4.97*s,6.25,.155,true);
        if(mob instanceof WarriorEntity)
            return new Body(h,17.73*s,18.45*s,14.10*s,2.05,.16,false);
        if(mob instanceof HiveGuardEntity)
            return new Body(h,17.43*s,20.85*s,14.55*s,1.05,.13,false);
        return null;
    }

    private static boolean canAttach(TerminidEntity mob) {
        return mobile(mob) && !(mob instanceof HiveGuardEntity guard && guard.isShielding());
    }

    private static boolean mobile(TerminidEntity mob) {
        if (!(mob instanceof ScavengerEntity) && mob.brokenMask()!=0
                && (mob.anyBrokenTag("movement_limb") || mob.anyBrokenTag("attack_limb")
                    || mob.isPartBroken("head"))) return false;
        return mob.isAlive() && !mob.isDying() && !mob.isNoAi() && !mob.isPassenger()
                && !mob.isStaggered() && !mob.isCallingReinforcement() && !mob.isEmerging()
                && !mob.isInWaterOrBubble() && !mob.isInLava() && !mob.collapsed()
                && !(mob instanceof WarriorEntity w && (w.isDashing() || w.isEnraged()));
    }

    /** A single observation at impact. Knockback can keep the creature off
     * the ground longer than the next planning slot. Never follow an unseen
     * attacker by reading its live coordinates on later ticks. */
    private void observeImpact(TerminidEntity mob,ServerLevel level) {
        int when=mob.getLastHurtByMobTimestamp();
        if (when==lastContactTick || when>mob.tickCount || mob.tickCount-when>1)return;
        var attacker=mob.getLastHurtByMob();
        if(attacker==null || attacker.isSpectator() || attacker.level()!=level || !attacker.isAlive())return;
        lastContactTick=when;
        seen=attacker.getUUID();
        lastGoal=attacker.position();
        expires=when+70;
    }

    private Vec3 goal(TerminidEntity mob,ServerLevel level) {
        Vec3 committed=com.myhd2.hd2enemies.combat.swarm.SwarmControl.waypoint(mob);
        if(committed!=null)return committed;
        var target=mob.getTarget();
        if(target!=null && target.isAlive() && target.level()==level && !target.isSpectator()) {
            if(mob.getSensing().hasLineOfSight(target)) {
                seen=target.getUUID();
                lastGoal=target.position();
                expires=mob.tickCount+70;
                return lastGoal;
            }
            if(target.getUUID().equals(seen) && mob.tickCount<=expires)return lastGoal;
        }
        if(mob.isGrouped()) {
            var director=TerminidCombatDirectors.peek(level);
            var group=director==null?null:director.groups().byMember(mob.getUUID());
            if(group!=null && (group.state()==GroupState.COMBAT || group.state()==GroupState.SEARCHING))
                return group.lastKnownTargetPos();
        }
        // Damage can precede the next target-selector pass. For a medium
        // climber retain only that observed impact point during the handoff.
        if(target==null && !(mob instanceof ScavengerEntity) && seen!=null && lastGoal!=null
                && mob.tickCount<=expires && level.getEntity(seen) instanceof net.minecraft.world.entity.LivingEntity attacker
                && attacker.isAlive() && !attacker.isSpectator())return lastGoal;
        seen=null;
        lastGoal=null;
        return null;
    }

    /** A short block must get a chance to engage before Warrior starts a dash.
     * Only inspect the local facing lane, never an unloaded chunk. */
    public static boolean reserveStep(TerminidEntity mob) {
        if (!ENABLED || !(mob instanceof WarriorEntity))return false;
        if (SurfaceClimb.active(mob))return true;
        if (!(mob.level() instanceof ServerLevel level) || !mob.onGround() || !canAttach(mob))return false;
        var t=mob.getTarget();
        if(t==null || !t.isAlive() || t.level()!=level || !mob.getSensing().hasLineOfSight(t))return false;
        Vec3 d=t.position().subtract(mob.position());
        if (d.y<-.18) return false;
        return nearStep(mob,level,d.x,d.z) || (d.y>.45 && nearStep(mob,level,d.x,d.z,true));
    }

    private static boolean nearStep(TerminidEntity mob,ServerLevel level,double x,double z) {
        return nearStep(mob,level,x,z,false);
    }

    private static boolean nearStep(TerminidEntity mob,ServerLevel level,double x,double z,boolean swap) {
        boolean axis=(Math.abs(x)>Math.abs(z))!=swap;
        int dx=axis?(int)Math.signum(x):0,dz=axis?0:(int)Math.signum(z);
        if(dx==0 && dz==0)return false;
        for(double r=1.25;r<=5.26;r+=.75) {
            BlockPos p=BlockPos.containing(mob.getX()+dx*r,mob.getY()+.4,mob.getZ()+dz*r);
            LevelChunk chunk=level.getChunkSource().getChunkNow(p.getX()>>4,p.getZ()>>4);
            if(chunk==null)return false;
            if(!chunk.getBlockState(p).isAir())return chunk.getBlockState(p.above()).isAir();
        }
        return false;
    }

    private boolean plan(TerminidEntity mob,ServerLevel level,boolean shield) {
        if(!mob.onGround() || mob.tickCount<retryTick)return false;
        if((mob.tickCount+mob.getId())%4!=0 && !(shield && lastContactTick!=Integer.MIN_VALUE && mob.tickCount-lastContactTick<=3))return false;
        Vec3 destination=goal(mob,level);
        if(destination==null)return false;
        Vec3 delta=destination.subtract(mob.position());
        boolean alongX=Math.abs(delta.x)>Math.abs(delta.z);
        boolean wide=!(mob instanceof ScavengerEntity);
        boolean flank=wide && com.myhd2.hd2enemies.combat.swarm.SwarmControl.flanking(mob);
        // Also probe across the direction of travel if our target runs along the edge.
        // Prefer a cross-slope grip at oblique approaches, then try the ordinary lane.
        if(wide && (flank || delta.y>.45) && Math.max(Math.abs(delta.x),Math.abs(delta.z))>=2.75
                && Math.min(Math.abs(delta.x),Math.abs(delta.z))>=.3
                && attempt(mob,level,delta,!alongX,true,flank))return true;
        return attempt(mob,level,delta,alongX,false,flank);
    }

    private boolean attempt(TerminidEntity mob,ServerLevel level,Vec3 delta,
                            boolean alongX,boolean sideways,boolean flank) {
        int dx=alongX?(delta.x>0?1:-1):0, dz=alongX?0:(delta.z>0?1:-1);
        Basis axes=new Basis(mob.position(),dx,dz,dx==1?0:dz==1?1:dx==-1?2:3);
        V end=new V(delta.x*dx+delta.z*dz,delta.y,delta.z*dx-delta.x*dz);
        if(end.x()<.25 || end.x()>28 || !Double.isFinite(end.x()+end.y()+end.z()))return false;
        Body size=bodyFor(mob);
        if(size==null || (size.wraps() || delta.y<0) && Math.abs(delta.y)>size.maxRise()+.3)return false;
        if(sideways)size=ClimbPath.sideways(size);
        boolean uphill=!size.wraps() && !sideways && end.y()>=1.7;
        double reach=Math.min(uphill?13:10,end.x()+2*size.rear()+1);
        // Most pursuers on flat ground cost two block lookups. Sampling a route is
        // only useful if the forward column actually contains a climbable face.
        if(Math.abs(delta.y)<.45 && !mob.horizontalCollision) {
            boolean blocked=false;
            for(double probe=1.35;probe<Math.min(end.x(),4.45);probe+=1){
                BlockPos p=BlockPos.containing(axes.world(new V(probe,.42,0)));
                LevelChunk chunk=level.getChunkSource().getChunkNow(p.getX()>>4,p.getZ()>>4);
                if(chunk==null)return false;
                if(!chunk.getBlockState(p).isAir()){blocked=true;break;}
            }
            if(!blocked)return false;
        }
        if(!permit(level)) return false;
        double lateral=size.wraps() && Math.abs(end.y())<.65 ? 4.2 : size.width()+.32;
        double below=Math.min(-.1,delta.y-.25);
        List<Box> cells=axes.read(mob,level,new Box(-size.rear()-size.front()-.25,below,-lateral,
                reach+size.front(),(uphill?4.02:size.maxRise())+size.h()*2+.6,lateral));
        if(cells==null){if(!sideways)retryTick=mob.tickCount+8;return false;}
        int pause=sideways ? (flank?16:10) : flank ? 8 : 0;
        Plan path=uphill?ClimbPath.hill(size,cells,end.x(),end.y()):null;
        hill=path!=null;
        if(!hill && !size.wraps())path=ClimbPath.step(size,cells,end.x(),end.y(),pause);
        if(sideways && path==null)return false;
        grip=path==null||hill?0:!sideways?1:end.z()>0?2:3;
        facing=(axes.direction+(sideways?(end.z()>0?1:3):0))&3;
        if(path==null && !guardRaised(mob) && Math.abs(end.y())<=size.maxRise()+.3)
            path=find(size,cells,end.x(),end.y(),Math.abs(end.z())<.1 ? (mob.getId()&1)*2-1 : end.z()<0?-1:1);
        if(path==null){ retryTick=mob.tickCount+4;return false; }
        held=0;
        route=path;
        step=0;
        total=path.frames().size();
        lastStep=0;
        status="align";
        alignment=0;
        basis=axes;
        body=size;
        broken=mob.brokenMask();
        mob.getNavigation().stop();
        return true;
    }

    private static boolean guardRaised(TerminidEntity mob) {
        return mob instanceof HiveGuardEntity guard && guard.isShielding();
    }

    /** The shield is an independent combat action. Keep its original duration
     * and do not publish a surface pose until the shield drops. A valid route
     * reserves its takeoff point, not a target or a chunk. */
    private boolean brace(TerminidEntity mob, ServerLevel level) {
        if(route==null) {
            if(!plan(mob,level,true))return false;
            braceUntil=mob.tickCount+42;
        }
        Vec3 aim=goal(mob,level);
        boolean aligned=false;
        if(aim!=null) {
            V now=basis.local(aim.x,aim.y,aim.z);
            aligned=now.x()>.25 && now.x()<28 && (grip!=2 || now.z()>0) && (grip!=3 || now.z()<0);
        }
        // Never hold a knocked-away mob in the air, or keep a reservation
        // through the disappearance of the step. Repeated fire has a bounded wait.
        if (!aligned || !mob.onGround() || mob.tickCount>=braceUntil
                || mob.position().distanceToSqr(basis.origin)>.0001 || mob.brokenMask()!=broken
                || mob.getDeltaMovement().horizontalDistanceSqr()>.25) {
            release(mob,false);
            status="brace-cancel";
            return false;
        }
        if((mob.tickCount+mob.getId())%4==0) {
            Frame check=route.frames().get(route.frames().size()/2);
            List<Box> cells=basis.read(mob,level,queryBounds(body,null,check));
            if(cells==null || !valid(body,check,cells)) {
                release(mob,false);
                status="brace-support-lost";
                return false;
            }
        }
        status="brace-ready";
        mob.getNavigation().stop();
        mob.setDeltaMovement(Vec3.ZERO);
        return true;
    }



    private void release(TerminidEntity mob,boolean complete){
        if(complete){ finished++; status="landed"; }
        else { aborted++; status="released"; }
        boolean waiting=braceUntil!=0;
        braceUntil=0;
        route=null;
        basis=null;
        body=null;
        step=0;
        mob.setSurfaceFrame(0);
        retryTick=mob.tickCount+(complete?9:15);
        if(waiting)return;  // An unmounted shield hold did not own movement or fall state.
        mob.setDeltaMovement(Vec3.ZERO);
        mob.horizontalCollision=false;
        mob.resetFallDistance();
    }

    /** Called in place of normal travel only for a validated route. */
    public boolean travel(TerminidEntity mob,ServerLevel level) {
        if(route!=null && mob.tickCount-lastTravel>1)release(mob,false);
        lastTravel=mob.tickCount;
        observeImpact(mob,level);
        if(guardRaised(mob) && mobile(mob) && (route==null || braceUntil!=0))
            return brace(mob,level);
        if(!canAttach(mob)) {
            if(route!=null)release(mob,false);
            return false;
        }
        braceUntil=0;
        if(route==null && !plan(mob,level,false)) return false;
        if(step>=route.frames().size()){
            // Vanilla melee can repath while travel is following the ledge.
            // Its next MOVE_TO may still point at the foot of the old wall.
            // Discard that path and its already sampled travel input together.
            boolean settle=grip!=0 || hill;
            release(mob,true);
            if(!settle)return false;
            mob.getNavigation().stop();
            mob.getMoveControl().setWantedPosition(mob.getX(),mob.getY(),mob.getZ(),0.0);
            mob.setJumping(false);
            mob.setXxa(0);
            mob.setZza(0);
            mob.setYya(0);
            face(mob,(float)YAW[facing]);
            return true;
        }
        Frame previous=step==0?null:route.frames().get(step-1);
        Frame next=route.frames().get(step);
        Vec3 previousPos=previous==null?basis.origin:basis.world(previous.center()).subtract(0,body.h(),0);
        if (mob.position().distanceToSqr(previousPos)>.0001 || mob.brokenMask()!=broken ||
                Math.abs(body.h()-SurfaceClimb.height(mob))>.002) {
            release(mob,false);
            return false;
        }
        List<Box> cells=basis.read(mob,level,queryBounds(body,previous,next));
        if(cells==null || !corridor(body,previous,next,cells)) {
            // No suspended fallback. The normal controller can fall, find another
            // support or enter water; no gravity/AI/noPhysics flags to restore.
            release(mob,false);
            status=cells==null?"unloaded":"contact-changed";
            return false;
        }
        float yaw=(float)YAW[facing];
        float angle=Mth.wrapDegrees(yaw-mob.yBodyRot);
        if(step==0 && Math.abs(angle)>14 && ++alignment<14) {
            face(mob,mob.yBodyRot+Math.clamp(angle,-14f,14f));
            mob.setDeltaMovement(Vec3.ZERO);
            return true;
        }
        face(mob,yaw);
        double nx=next.normal().x(),nz=next.normal().z();
        int kind=nx < -EPS ? grip : 0;
        mob.setSurfaceFrame(SurfacePose.packEdge(nx*basis.dx-nz*basis.dz,next.normal().y(),
                nx*basis.dz+nz*basis.dx,facing,kind));
        mob.setPos(basis.world(next.center()).subtract(0,body.h(),0));
        mob.setOnGround(next.normal().y()>.99999);
        mob.horizontalCollision=false;
        mob.setDeltaMovement(Vec3.ZERO);
        mob.resetFallDistance();
        mob.calculateEntityAnimation(true);
        mob.hasImpulse=true;
        step++;
        lastStep=step;
        status=route.wrapped()?"wrap":next.normal().y()<.001?"wall":
                next.normal().y()>.9999?"approach":"edge";
        if(hill)status="hill";
        if(kind>0) {
            boolean fixed=next==previous;
            if(fixed)held++;
            status=fixed?"perched":kind==1?"step-up":"side-grip";
        }
        return true;
    }

    private static void face(TerminidEntity entity,float yaw){
        entity.setYRot(yaw);
        entity.setYHeadRot(yaw);
        entity.yBodyRot=yaw;
    }

    public static void afterTick(TerminidEntity mob) {
        if(!SurfaceClimb.active(mob))return;
        if(!mob.level().isClientSide() && !canAttach(mob)) {
            mob.setSurfaceFrame(0);
            return;
        }
        face(mob,(float)YAW[(mob.surfaceFrame()>>>28)&3]);
    }
}
