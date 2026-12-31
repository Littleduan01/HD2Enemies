package com.myhd2.hd2physicslab;
import hd2lab.creature.SnapshotLegOrder;
import hd2lab.math.Quat;
import net.minecraft.nbt.CompoundTag;
import java.util.ArrayDeque;
final class GaitWindow {
    static final int DELAY=2, AIR_HOLD=14, RELEASE=6, MAX_GAP=AIR_HOLD+RELEASE;
    private final ArrayDeque<CompoundTag> queue=new ArrayDeque<>(DELAY+1);
    private CompoundTag lastSupported, recoveryFrom;
    private long lastTick=Long.MIN_VALUE;
    private int gap, recovery;
    private String cut="";
    private double height, supportedHeight;
    long bridges, reacquired, expired;
    int gap(){return gap;}
    void clear(){
        queue.clear();
        lastSupported=recoveryFrom=null;
        lastTick=Long.MIN_VALUE;
        gap=recovery=0;
        height=0;
        cut="";
    }
    double lift(){
        return Math.min(1.0,height+1.0/RELEASE);
    }
    CompoundTag push(long tick,String missing,CompoundTag sample,boolean publish){
        if(lastTick!=Long.MIN_VALUE && tick!=lastTick+1)clear();
        if(!cut.equals(missing)){
            if(sample==null || gap>0 || !cut.isEmpty() && !missing.isEmpty())clear();
            recoveryFrom=null;
            recovery=0;
        }
        cut=missing;
        lastTick=tick;
        if(sample!=null){
            if(sample.getLong("sampleTick")!=tick || !cut.equals(sample.getString("cut")))
                throw new IllegalArgumentException("mismatched gait sample");
            height=lift();
            if(gap>0){
                reacquired++;
                recoveryFrom=queue.peekLast();
                recovery=recoveryFrom==null?0:3;
                gap=0;
            }
            if(recovery>0){
                blendJoints(recoveryFrom,sample,(4-recovery)/4.0);
                if(--recovery==0)recoveryFrom=null;
            }
            lastSupported=sample;
            supportedHeight=height;
        } else {
            if(lastSupported==null)return null;
            if(++gap>MAX_GAP+DELAY){
                expired++;
                clear();
                return null;
            }
            sample=lastSupported.copy();
            sample.putLong("sampleTick",tick);
            sample.putLong("supportTick",lastSupported.getLong("sampleTick"));
            double f=Math.min(1,gap/(double)AIR_HOLD);
            double release=Math.clamp((gap-AIR_HOLD)/(double)RELEASE,0,1);
            double fraction=(1-.10*f*f*(3-2*f))*(1-release);
            height=supportedHeight*fraction;
            for(String axis:new String[]{"ox","oy","oz"})
                sample.putFloat(axis,(float)(lastSupported.getFloat(axis)*fraction));
            bridges++;
        }
        queue.addLast(sample);
        if(queue.size()<=DELAY)return null;
        CompoundTag delayed=queue.removeFirst();
        if(tick-delayed.getLong("sampleTick")!=DELAY)throw new IllegalStateException("gait delay");
        if(!publish)return null;
        if(!missing.equals(delayed.getString("cut"))){
            delayed=delayed.copy();
            if(missing.isEmpty())delayed.remove("cut");
            else delayed.putString("cut",missing);
        }
        delayed.putLong("tick",tick);
        return delayed;
    }
    private static Quat rotation(CompoundTag t,String k){
        return Quat.fromZyxRadians(t.getFloat(k+"x"),t.getFloat(k+"y"),t.getFloat(k+"z"));
    }
    private static void blendJoints(CompoundTag a,CompoundTag b,double t){
        for(String key:SnapshotLegOrder.BONE_KEYS){
            if(key.equals(b.getString("cut")))continue;
            for(String channel:new String[]{"h","m","t"}){
                String k=key+channel;
                Quat from=rotation(a,k),to=rotation(b,k);
                double dot=from.x()*to.x()+from.y()*to.y()+from.z()*to.z()+from.w()*to.w();
                double f=1-t,g=dot<0?-t:t;
                double[] v=new Quat(f*from.x()+g*to.x(),f*from.y()+g*to.y(),
                        f*from.z()+g*to.z(),f*from.w()+g*to.w()).normalized().toEulerZyxRadians();
                b.putFloat(k+"x",(float)v[0]);b.putFloat(k+"y",(float)v[1]);b.putFloat(k+"z",(float)v[2]);
            }
        }
    }
}
