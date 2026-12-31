package com.myhd2.hd2enemies.combat.swarm;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static com.myhd2.hd2enemies.combat.swarm.SwarmPlanner.*;

/** Plain Java 21 checks; no Minecraft, server or database required. */
public final class SwarmSelfTest {
    private static final UUID PLAYER = id(500);
    private static int checks;
    private static UUID id(int id) { return new UUID(0L,id); }
    private static void check(boolean ok, String name) {
        if (!ok) throw new AssertionError(name);
        checks++;
    }
    private static Terrain flat(int y) {
        byte[] field = new byte[CELLS];
        Arrays.fill(field,Terrain.encode(0,4));
        return new Terrain(0,y,0,1,field);
    }
    private static Member agent(int id, double x, double z, int size) {
        return new Member(id(id),x,z,size-.7,size,size == 4 ? 3 : 2,FREE,0,FREE);
    }
    private static List<Member> pack(int count) {
        List<Member> members = new ArrayList<>();
        for (int i=0;i<count;i++) {
            members.add(agent(i,7+i%5,-4+(i*7)%9,2+i%3));
        }
        return members;
    }
    private static Snapshot sample(long generation,long tick, Terrain field, List<Member> agents) {
        return new Snapshot(generation,tick,PLAYER,0,field,agents);
    }
    public static void main(String[] args) throws Exception {
        check(leastPressure(List.of()) == null,"no omniscient target");
        check(leastPressure(List.of(new Contact(PLAYER,10,7,0,true),new Contact(id(501),12,0,0,false)))
                .equals(id(501)),"pressure splits targets");
        check(leastPressure(List.of(new Contact(PLAYER,10,2,0,true),new Contact(id(501),9,2,1,false)))
                .equals(PLAYER),"target hysteresis");
        Terrain field=flat(64);
        Snapshot snap=sample(1,20,field,pack(20));
        Plan plan=SwarmPlanner.solve(snap);
        check(plan.shared()>0,"route sharing");
        var roles=new HashSet<Role>();
        var slots=new HashSet<Integer>();
        for(Assignment a:plan.assignments()) {
            roles.add(a.role());
            check(a.slot()<0||slots.add(a.slot()),"double booking");
            check(a.valid(1,1,21,PLAYER,snap),"valid key");
            check(!a.valid(2,1,21,PLAYER,snap),"world ABA");
            check(!a.valid(1,2,21,PLAYER,snap),"terrain change");
            check(!a.valid(1,1,21,id(501),snap),"target change");
            check(!a.valid(1,1,27,PLAYER,snap),"too late");
            check(a.path().size()<=MAX_PATH+1,"bounded route");
            for (Point p:a.path()) {
                check(field.matches(p,a.member().size(),(x,y,z)->Terrain.encode(0,4)),"fresh terrain");
                check(!field.matches(p,a.member().size(),(x,y,z)->x==p.x()&&z==p.z()?BLOCKED:Terrain.encode(0,4)),
                        "invalidated support");
            }
            if (a.path().isEmpty()) continue;
            Point q=a.path().getLast();
            for (Assignment b:plan.assignments()) {
                if (a==b||b.path().isEmpty())continue;
                Point p=b.path().getLast();
                double halfA=a.member().size()*.5,halfB=b.member().size()*.5;
                check(Math.hypot(q.x()+halfA-p.x()-halfB,q.z()+halfA-p.z()-halfB)
                        >=(a.member().width()+b.member().width())*.5+.25,"width spacing");
            }
        }
        System.out.println("open "+roles+" assigned="+plan.assignments().size()
                +" reverseFields="+plan.fields()+" shared="+plan.shared());
        check(roles.size()==5,"front/flanks/rear/wait");
        List<Member> prior=new ArrayList<>();
        for (Assignment p:plan.assignments()) {
            Member m=p.member();
            prior.add(new Member(m.id(),m.x(),m.z(),m.width(),m.size(),m.height(),p.slot(),p.expiry(),FREE));
        }
        var second=SwarmPlanner.solve(sample(1,24,field,prior));
        for(Assignment p:second.assignments()) if(p.slot()<9 && p.slot()>=0)
            check(p.slot()==p.member().slot(),"lease churn");
        check(slots.size()>=6,"minimum sectors");
        byte[] passage=new byte[CELLS];Arrays.fill(passage,Terrain.encode(0,4));
        for (int z=-RADIUS;z<=RADIUS;z++) if (z!=0&&z!=1) passage[field.index(8,z)] = BLOCKED;
        Terrain bottleneck=new Terrain(0,64,0,2,passage);
        Arrays.fill(passage,BLOCKED);
        check(bottleneck.feet(field.index(8,0),2,2)==0,"immutable grid");
        check(bottleneck.feet(field.index(8,0),3,2)==BLOCKED,"blocked heavy");
        Plan narrow=SwarmPlanner.solve(sample(1,5,bottleneck,List.of(
                agent(2,12,3,2),agent(1,10,1,2),agent(3,11,-3,2))));
        long crossed=narrow.assignments().stream().filter(a->a.path().stream().anyMatch(p->p.x()<=7)).count();
        check(crossed==1,"gate collision");
        check(narrow.rejectedGates()>0,"gate not metered");
        check(narrow.assignments().getFirst().member().id().equals(id(1)),"nearest first");
        System.out.println("door crossed="+crossed+" gate denials="+narrow.rejectedGates());
        Terrain voidGrid=new Terrain(0,64,0,3,passage);
        check(SwarmPlanner.solve(sample(1,4,voidGrid,pack(5))).assignments().isEmpty(),"no support");
        byte[] step=new byte[CELLS];Arrays.fill(step,Terrain.encode(0,4));
        step[field.index(1,0)]=Terrain.encode(1,4);
        step[field.index(1,1)]=Terrain.encode(0,2);
        check(new Terrain(0,64,0,1,step).feet(field.index(0,0),2,2)==BLOCKED,"ceiling sweep");
        for (SwarmQueue.Mode mode:SwarmQueue.Mode.values()) {
            try (SwarmQueue queue=new SwarmQueue(mode)) {
                Snapshot job=sample(queue.generation,1,field,pack(20));
                if (mode==SwarmQueue.Mode.OFF) {
                    check(!queue.submit(job),"OFF still queued");
                    continue;
                }
                check(queue.submit(job),"reject");
                check(!queue.submit(job),"tick budget");
                long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(2);
                Plan p=null;
                while (System.nanoTime()<until && (p=queue.poll(2))==null) Thread.sleep(1);
                check(p!=null&&p.assignments().equals(plan.assignments().stream()
                        .map(a->new Assignment(a.member(),a.role(),a.slot(),a.expiry()-19,a.path())).toList()),"mode parity");
                check(queue.submit(sample(queue.generation,3,field,pack(5))),"late offer");
                check(queue.poll(11)==null&&queue.backedOff(11),"stale result");
                for(int i=0;i<5;i++){
                    var s=new Snapshot(queue.generation,20+i,id(700+i),0,field,pack(20));
                    check(queue.submit(s)==(i<4),"bounded backlog");
                }
                System.out.println(queue.describe());
                queue.close();
                check(!queue.submit(job)&&queue.pending()==0&&queue.poll(25)==null,"closed");
            }
        }
        int terminated=0;
        for (int world=0;world<16;world++) {
            SwarmQueue old=new SwarmQueue(SwarmQueue.Mode.ASYNC);
            long generation=old.generation;
            Snapshot cold=sample(generation,100,field,pack(LIMIT));
            check(old.submit(cold),"cold admission");
            old.forget(PLAYER);
            check(old.pending()==0 && old.poll(101)==null,"cancel disconnected");
            check(old.submit(sample(generation,101,field,pack(LIMIT))),"active job on unload");
            old.close();
            try (SwarmQueue newer=new SwarmQueue(SwarmQueue.Mode.SYNC)) {
                check(!newer.submit(cold),"old world job rejected");
                check(newer.poll(100)==null && old.poll(101)==null,"no results crossed generation");
            }
            long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(2);
            while (!old.stopped() && System.nanoTime()<until) Thread.sleep(1);
            check(old.stopped(),"worker survived close");
            terminated++;
        }
        System.out.println("unload: "+terminated+" generations, pending=0 jobs, workers=0");
        // Single-worker kernel costs only. Does not include the live snapshot or gameplay.
        for (int count:new int[]{8,32,112}){
            Snapshot sized=sample(1,1,field,pack(count));
            long[] time=new long[100];
            for(int i=-30;i<100;i++) {
                long begin=System.nanoTime();
                SwarmPlanner.solve(sized);
                if(i>=0) time[i]=System.nanoTime()-begin;
            }
            Arrays.sort(time);
            System.out.println("members="+count+" kernel p50_us="+time[49]/1000+" p95_us="+time[94]/1000);
        }
        System.out.println("PASS SwarmSelfTest assertions="+checks);
    }
}
