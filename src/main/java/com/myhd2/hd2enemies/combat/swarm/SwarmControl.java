package com.myhd2.hd2enemies.combat.swarm;

import com.myhd2.hd2enemies.climb.SurfaceClimb;
import com.myhd2.hd2enemies.combat.director.CombatConfig;
import com.myhd2.hd2enemies.combat.director.TerminidCombatDirectors;
import com.myhd2.hd2enemies.combat.group.GroupManager;
import com.myhd2.hd2enemies.combat.group.GroupState;
import com.myhd2.hd2enemies.combat.group.TerminidGroup;
import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.myhd2.hd2enemies.entity.terminid.HiveGuardEntity;
import com.myhd2.hd2enemies.entity.terminid.ScavengerEntity;
import com.myhd2.hd2enemies.entity.terminid.WarriorEntity;
import com.myhd2.hd2weapons.combat.DeploymentStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.myhd2.hd2enemies.combat.swarm.SwarmPlanner.*;

/**
 * One instance per combat director. The owner thread samples visible targets and loaded cells,
 * assigns bounded work, then hands validated routes to the existing group MOVE goal. No game
 * object is retained here. Autonomous Titan and Charger movement always remains species-owned.
 */
public final class SwarmControl implements AutoCloseable {
    private static final int MAX_TARGETS = 8;
    private static final int SAMPLE_PERIOD = 4;
    private static final int APPLY_BUDGET = 32;
    private static final int MIN_PACK = 3;
    private static final int LOCAL_RANGE = RADIUS - 2;
    private static final int STRIKE_WINDOW = 28;
    private static final int STALL_TICKS = 24;
    private final SwarmQueue queue = new SwarmQueue(SwarmQueue.Mode.setting());

    private static final class Ring {
        final double heading;
        long sampled, version;
        Terrain cachedGrid;
        int gridX, gridY, gridZ;
        long gridAt = Long.MIN_VALUE;
        Ring(double heading) { this.heading = heading; }
    }

    private static final class Order {
        final Assignment move;
        final Snapshot input;
        boolean started;
        double checkX, checkZ;
        long checkAt;
        Order(Assignment move, Snapshot input) {
            this.move = move;
            this.input = input;
            checkX = move.member().x();
            checkZ = move.member().z();
            checkAt = input.tick();
        }
    }

    private record Inhibit(UUID target, int slot, long until) {}
    private final Map<UUID,Ring> rings = new HashMap<>();
    private final Map<UUID,Order> orders = new HashMap<>();
    private final Map<UUID,Inhibit> cooldowns = new HashMap<>();
    private Plan applying;
    private int cursor;
    private int nextTarget;
    private long terrainVersion;
    private long applied, stale, blocked, slotsReused, reroutes, shared, fields, gates, far;
    private long navNanos, navCalls, neighborNanos, solverNanos, sampleNanos, samples, plans;
    private final long[] lanes = new long[Role.values().length];

    public boolean enabled() { return queue.enabled(); }

    private static boolean light(TerminidEntity enemy) {
        return enemy instanceof WarriorEntity || enemy instanceof HiveGuardEntity
                || enemy instanceof ScavengerEntity;
    }

    private static boolean available(TerminidEntity enemy) {
        return light(enemy) && enemy.isAlive() && !enemy.isNoAi() && !enemy.isDying()
                && !enemy.isCallingReinforcement() && !enemy.isStaggered() && !enemy.isEmerging()
                && !enemy.isAttacking() && !enemy.collapsed() && enemy.canPatrol()
                && !(enemy instanceof WarriorEntity warrior && warrior.isDashing())
                && !(enemy instanceof HiveGuardEntity guard && guard.isShielding());
    }

    private static boolean activePlayer(ServerLevel level, ServerPlayer p) {
        return p != null && p.level() == level && !p.isRemoved() && DeploymentStatus.available(p);
    }

    private static boolean combat(TerminidGroup g) { return g != null && g.state() == GroupState.COMBAT; }

    /** Existing combat groups only. No fresh spawns, threat, call windows or encounter budgets. */
    public boolean distribute(ServerLevel level, GroupManager groups, TerminidGroup group,
                              CombatConfig config, long now) {
        if (!enabled() || !combat(group)) return false;
        List<TerminidEntity> members = new ArrayList<>();
        for (UUID id : group.memberIds()) {
            if (level.getEntity(id) instanceof TerminidEntity enemy && enemy.isAlive() && !enemy.isDying())
                members.add(enemy);
        }
        if (members.stream().noneMatch(SwarmControl::light)) return false;
        Map<UUID,ServerPlayer> seen = new LinkedHashMap<>();
        Map<UUID,Integer> pressure = new HashMap<>();
        // Keep the old engagement leash for the acquired player. A new player has to enter the
        // original detection radius. An invisible player's current position is never a route goal.
        for (ServerPlayer p : level.players()) {
            if (!activePlayer(level,p)) continue;
            boolean previous = p.getUUID().equals(group.targetPlayerUuid());
            if (group.patrolCenter() != null && p.position().distanceTo(group.patrolCenter()) > config.combatLeash())
                continue;
            double radius = previous ? config.combatLeash() : config.detectionRange();
            if (members.stream().noneMatch(e -> e.distanceToSqr(p) <= radius*radius && observes(level,e,p)))
                continue;
            seen.put(p.getUUID(),p);
            if (seen.size() == MAX_TARGETS) break;
        }
        if (seen.isEmpty()) {
            for (TerminidEntity enemy : members) {
                forget(enemy.getUUID());
                if (enemy.getTarget() instanceof ServerPlayer sp) {
                    // Bile Titan keeps its own relentless 104-block pursuit AI; do not wipe it when small bugs lose LOS.
                    if (enemy instanceof com.myhd2.hd2enemies.entity.terminid.BileTitanEntity titan
                            && sp.isAlive() && !sp.isSpectator() && !sp.isCreative()
                            && titan.distanceTo(sp) <= com.myhd2.hd2enemies.entity.terminid.BileTitanEntity.AI_LEASH) {
                        continue;
                    }
                    enemy.setTarget(null);
                    enemy.getNavigation().stop();
                }
            }
            group.setTargetPlayerUuid(null);
            group.transitionTo(GroupState.SEARCHING,now);
            return true;
        }
        if (seen.size() > 1) {
            for (TerminidGroup other : groups.all()) {
                if (other != group && combat(other) && other.targetPlayerUuid() != null)
                    pressure.merge(other.targetPlayerUuid(),other.size(), Integer::sum);
            }
        }
        // Keep the leader's focus as the group's reinforcement / search anchor.
        members.sort(Comparator.comparing(e -> !e.getUUID().equals(group.leaderUuid())));
        UUID leaderFocus = null;
        for (TerminidEntity enemy : members) {
            List<Contact> contacts = new ArrayList<>(seen.size());
            for (ServerPlayer p : seen.values()) {
                boolean old = enemy.getTarget() == p;
                long recent = p.getUUID().equals(group.targetPlayerUuid())
                        ? Math.max(0,now-group.lastTargetSeenTick()) : 0;
                contacts.add(new Contact(p.getUUID(),enemy.distanceTo(p),
                        pressure.getOrDefault(p.getUUID(),0),recent,old));
            }
            UUID choice = SwarmPlanner.leastPressure(contacts);
            if (leaderFocus == null) leaderFocus = choice;
            if (!light(enemy)) choice = leaderFocus;
            else if (enemy.getTarget() instanceof ServerPlayer old && seen.containsKey(old.getUUID())
                    && (!available(enemy) || SurfaceClimb.active(enemy))) choice = old.getUUID();
            pressure.merge(choice,1,Integer::sum);
            if (enemy instanceof com.myhd2.hd2enemies.entity.terminid.BileTitanEntity titan) {
                ServerPlayer chosen = seen.get(choice);
                if (!titan.isCallingReinforcement() && titan.getTarget() == null && chosen != null) {
                    if (titan.canSpotTarget(chosen)) {
                        titan.setTarget(chosen);
                    } else {
                        titan.alertFromHitDirection(chosen.position());
                    }
                }
                continue;
            }
            if (!enemy.isCallingReinforcement() && enemy.getTarget() != seen.get(choice)) {
                forget(enemy.getUUID());
                if (!SurfaceClimb.active(enemy)) enemy.getNavigation().stop();
                enemy.setTarget(seen.get(choice));
            }
        }
        group.setTargetPlayerUuid(leaderFocus);
        group.rememberTargetPos(seen.get(leaderFocus).position(),now);
        return true;
    }

    private static boolean observes(ServerLevel level, TerminidEntity enemy, ServerPlayer player) {
        int x0 = enemy.chunkPosition().x, x1 = player.chunkPosition().x;
        int z0 = enemy.chunkPosition().z, z1 = player.chunkPosition().z;
        if (Math.abs(x1-x0)>6 || Math.abs(z1-z0)>6) return false;
        for(int x=Math.min(x0,x1); x<=Math.max(x0,x1); x++)
            for(int z=Math.min(z0,z1); z<=Math.max(z0,z1); z++)
                if(level.getChunkSource().getChunkNow(x,z)==null) return false;
        return enemy.hasLineOfSight(player);
    }

    /** Only the admission pass samples world columns. Submission is capped at one per tick. */
    public void tick(ServerLevel level, GroupManager groups, long now) {
        if (!enabled()) return;
        if (applying == null) {
            applying = queue.poll(now);
            cursor = 0;
            if (applying != null) {
                plans++;
                shared += applying.shared();
                fields += applying.fields();
                gates += applying.rejectedGates();
                neighborNanos += applying.neighborNanos();
                solverNanos += applying.routeNanos();
            }
        }
        if (applying != null) {
            int end = Math.min(cursor+APPLY_BUDGET,applying.assignments().size());
            while (cursor < end) accept(applying.input(),applying.assignments().get(cursor++),level,groups,now);
            if (cursor == applying.assignments().size()) applying = null;
        }
        int period = queue.backedOff(now) ? SAMPLE_PERIOD*3 : SAMPLE_PERIOD;
        if (now%period != 0) return;
        cooldowns.values().removeIf(c -> now>=c.until());
        orders.entrySet().removeIf(entry -> {
            Order order = entry.getValue();
            return now >= order.move.expiry() || !combat(groups.byMember(entry.getKey()))
                    || !(level.getEntity(entry.getKey()) instanceof TerminidEntity e)
                    || !(e.getTarget() instanceof ServerPlayer p) || !activePlayer(level,p)
                    || !order.input.target().equals(p.getUUID());
        });
        rings.entrySet().removeIf(e -> now-e.getValue().sampled > 80
                || !(level.getEntity(e.getKey()) instanceof ServerPlayer p) || !activePlayer(level,p));
        if (groups.isEmpty()) {
            rings.clear();
            return;
        }
        Map<UUID,List<TerminidEntity>> active = new LinkedHashMap<>();
        for (TerminidGroup g : groups.all()) {
            if (!combat(g)) continue;
            for (UUID id : g.memberIds()) {
                if (!(level.getEntity(id) instanceof TerminidEntity e) || !available(e)
                        || SurfaceClimb.active(e) || !(e.getTarget() instanceof ServerPlayer p)
                        || !activePlayer(level,p)) continue;
                double d2 = e.distanceToSqr(p);
                if (d2 < 10 || d2 > LOCAL_RANGE*LOCAL_RANGE || Math.abs(e.getY()-p.getY())>1.2) {
                    far++;
                    continue;
                }
                if (active.size() >= MAX_TARGETS && !active.containsKey(p.getUUID())) continue;
                List<TerminidEntity> pack = active.computeIfAbsent(p.getUUID(), key -> new ArrayList<>());
                if (pack.size()<LIMIT) pack.add(e);
            }
        }
        active.values().removeIf(pack -> pack.size() < MIN_PACK);
        if (active.isEmpty()) return;
        List<TerminidEntity> pack = new ArrayList<>(active.values()).get(Math.floorMod(nextTarget++,active.size()));
        if (!(pack.getFirst().getTarget() instanceof ServerPlayer p)
                || pack.stream().noneMatch(e -> observes(level,e,p))) return;
        pack.sort(Comparator.comparingDouble(e -> e.distanceToSqr(p)));
        capture(level,p,pack,now);
    }

    private void capture(ServerLevel level, ServerPlayer p, List<TerminidEntity> pack, long now) {
        UUID target = p.getUUID();
        Ring ring = rings.get(target);
        if (ring == null) {
            if (rings.size() >= MAX_TARGETS) return;
            TerminidEntity closest = pack.getFirst();
            ring = new Ring(Math.atan2(closest.getZ()-p.getZ(),closest.getX()-p.getX()));
            rings.put(target,ring);
        }
        List<Member> members = new ArrayList<>(pack.size());
        for (TerminidEntity e : pack) {
            UUID id=e.getUUID();
            Inhibit inhibit = cooldowns.get(id);
            if (inhibit != null && !inhibit.target().equals(target)) inhibit = null;
            if (inhibit != null && inhibit.slot() == FREE) continue;
            Order old = orders.get(id);
            double width=e.getBbWidth();
            int size=(int)(e.getBbWidth()+1.0F), height=(int)Math.ceil(e.getBbHeight());
            if (size>4 || height>4 || height<1 || width<=0) continue;
            members.add(new Member(id,e.getX(),e.getZ(),width,size,height,
                    old==null?FREE:old.move.slot(), old==null?0:old.move.expiry(),
                    inhibit==null?FREE:inhibit.slot()));
        }
        if (members.size()<MIN_PACK) return;
        int px = p.getBlockX(), py = p.getBlockY(), pz = p.getBlockZ();
        Terrain grid;
        if (ring.cachedGrid != null && now - ring.gridAt < 20L
                && Math.abs(px - ring.gridX) <= 1 && py == ring.gridY && Math.abs(pz - ring.gridZ) <= 1) {
            grid = ring.cachedGrid;
        } else {
            long start = System.nanoTime();
            grid = new SwarmTerrain(level).capture(px, py, pz, ++terrainVersion);
            sampleNanos += System.nanoTime() - start;
            samples++;
            ring.cachedGrid = grid;
            ring.gridX = px;
            ring.gridY = py;
            ring.gridZ = pz;
            ring.gridAt = now;
        }
        if (queue.submit(new Snapshot(queue.generation,now,target,ring.heading,grid,members))) {
            ring.version = grid.version;
            ring.sampled = now;
        }
    }
    private void accept(Snapshot input, Assignment move, ServerLevel level, GroupManager groups, long now) {
        UUID id=move.member().id();
        Ring ring=rings.get(input.target());
        if (ring==null || !combat(groups.byMember(id))
                || !(level.getEntity(id) instanceof TerminidEntity e) || !available(e) || SurfaceClimb.active(e)
                || !(e.getTarget() instanceof ServerPlayer p) || !activePlayer(level,p)
                || !move.valid(queue.generation,ring.version,now,p.getUUID(),input) || moved(input,p)
                || Math.hypot(e.getX()-move.member().x(),e.getZ()-move.member().z()) > 2.25
                || Math.abs(e.getY()-input.grid().y)>1.4 || e.distanceToSqr(p)<10
                || move.member().width()!=e.getBbWidth() || Math.ceil(e.getBbHeight())!=move.member().height()) {
            stale++;
            return;
        }
        Inhibit oldBlock = cooldowns.get(id);
        if (oldBlock != null && oldBlock.target.equals(input.target()) && oldBlock.until > now
                && (oldBlock.slot == FREE || oldBlock.slot == move.slot())) return;
        Order old = orders.get(id);
        if (old != null && old.move.slot() == move.slot() && old.input.target().equals(input.target())
                && !moved(old.input,p) && old.move.expiry()>now && old.move.role()==move.role()) {
            slotsReused++;
            return;
        }
        if (!clear(level,input.grid(),move)) {
            reject(id,input,move,now);
            return;
        }
        if (old != null) reroutes++;
        orders.put(id,new Order(move,input));
        lanes[move.role().ordinal()]++;
        applied++;
    }

    private static boolean moved(Snapshot input, ServerPlayer p) {
        Terrain g = input.grid();
        double dx=p.getX()-g.x-.5, dz=p.getZ()-g.z-.5;
        return dx*dx+dz*dz>3.24 || Math.abs(p.getY()-g.y)>1.5;
    }

    private static boolean clear(ServerLevel level, Terrain grid, Assignment move) {
        SwarmTerrain sampler = new SwarmTerrain(level);
        for (Point cell : move.path()) if (!grid.matches(cell,move.member().size(),sampler)) return false;
        return true;
    }

    private void reject(UUID id, Snapshot s, Assignment move, long now) {
        orders.remove(id);
        cooldowns.put(id,new Inhibit(s.target(),move.slot(),now+16));
        blocked++;
    }

    private Order current(TerminidEntity mob, long now) {
        Order order=orders.get(mob.getUUID());
        if (order==null || now>=order.move.expiry() || !available(mob)
                || !(mob.getTarget() instanceof ServerPlayer p) || !(mob.level() instanceof ServerLevel level)
                || !activePlayer(level,p) || !order.input.target().equals(p.getUUID()) || moved(order.input,p)
                || mob.distanceToSqr(p)<10) return null;
        return order;
    }

    private static SwarmControl owner(TerminidEntity mob) {
        if (!(mob.level() instanceof ServerLevel level) || !mob.isGrouped()) return null;
        var director = TerminidCombatDirectors.peek(level);
        return director == null || director.level()!=level || director.isClosed()
                || !combat(director.groups().byMember(mob.getUUID())) ? null : director.swarm();
    }

    /** D may consult the committed endpoint but owns its own surface movement. */
    public static Vec3 waypoint(TerminidEntity mob) {
        var owner=owner(mob);
        if (owner==null) return null;
        Order order=owner.current(mob,mob.level().getGameTime());
        if (order==null || order.move.path().isEmpty() || order.move.role()==Role.WAIT) return null;
        Point end=order.move.path().getLast();
        double half=order.move.member().size()*.5;
        return new Vec3(end.x()+half,end.y(),end.z()+half);
    }

    /** Permit a brief hold on either flank or a rear route, never the waiting queue. */
    public static boolean flanking(TerminidEntity mob) {
        var owner=owner(mob);
        if(owner==null)return false;
        var order=owner.current(mob,mob.level().getGameTime());
        if(order==null)return false;
        Role role=order.move.role();
        return role==Role.LEFT || role==Role.RIGHT || role==Role.REAR;
    }

    public static boolean canSteer(TerminidEntity mob) {
        SwarmControl owner=owner(mob);
        return owner!=null && !SurfaceClimb.active(mob) && owner.current(mob,mob.level().getGameTime())!=null;
    }

    /** Called only by GroupPatrolGoal while it holds the MOVE flag. */
    public static void step(TerminidEntity mob) {
        SwarmControl owner=owner(mob);
        if (owner==null || SurfaceClimb.active(mob)) return;
        long start=System.nanoTime();
        owner.follow(mob,(ServerLevel)mob.level());
        owner.navNanos+=System.nanoTime()-start;
        owner.navCalls++;
    }

    private void follow(TerminidEntity mob, ServerLevel level) {
        long now=level.getGameTime();
        Order order=current(mob,now);
        if (order==null) return;
        Assignment a=order.move;
        UUID id=mob.getUUID();
        var nav=mob.getNavigation();
        if (a.path().isEmpty()) {
            nav.stop();
            return;
        }
        Point last=a.path().getLast();
        double half=a.member().size()*.5;
        double remaining=mob.distanceToSqr(last.x()+half,last.y(),last.z()+half);
        if (remaining<1.7) {
            if (a.role()==Role.WAIT) nav.stop();
            else {
                orders.remove(id);
                cooldowns.put(id,new Inhibit(order.input.target(),FREE,now+STRIKE_WINDOW));
                nav.stop();
            }
            return;
        }
        if (!order.started) {
            // No live-world A* here. Vanilla follows a fresh per-entity Path; only immutable
            // coordinate lists and reverse search fields are shared.
            if (!clear(level,order.input.grid(),a)) {
                reject(id,order.input,a,now);
                nav.stop();
                return;
            }
            List<Node> nodes=new ArrayList<>(a.path().size());
            for (Point point:a.path()) nodes.add(new Node(point.x(),point.y(),point.z()));
            nav.stop();
            if (!nav.moveTo(new Path(nodes,nodes.getLast().asBlockPos(),true),
                    mob instanceof HiveGuardEntity?1.0D:1.2D)) {
                reject(id,order.input,a,now);
                return;
            }
            order.started=true;
        }
        if (now >= order.checkAt+STALL_TICKS) {
            if (Math.hypot(order.checkX-mob.getX(),order.checkZ-mob.getZ())<.5) {
                reject(id,order.input,a,now);
                nav.stop();
                return;
            }
            order.checkX=mob.getX();
            order.checkZ=mob.getZ();
            order.checkAt=now;
        }
        Path path=nav.getPath();
        if (path==null || path.isDone()) {
            reject(id,order.input,a,now);
            return;
        }
        int index=path.getNextNodeIndex();
        if (index>=a.path().size() || !order.input.grid().matches(a.path().get(index),
                a.member().size(),new SwarmTerrain(level))) {
            reject(id,order.input,a,now);
            nav.stop();
        }
    }

    public void forget(UUID id) {
        orders.remove(id);
        cooldowns.remove(id);
    }

    public void playerGone(UUID target) {
        queue.forget(target);
        if (applying != null && applying.input().target().equals(target)) applying=null;
        rings.remove(target);
        orders.values().removeIf(o -> o.input.target().equals(target));
        cooldowns.values().removeIf(i -> i.target().equals(target));
    }

    public String describe() {
        return queue.describe()+" accepting="+(applying==null?0:applying.assignments().size()-cursor)
                +" leased="+orders.size()+" applied="+applied+" stale="+stale+" invalid="+blocked
                +" retained="+slotsReused+" rerouted="+reroutes+" far="+far
                +" lanes[F,L,R,B,W]="+java.util.Arrays.toString(lanes)
                +" fields="+fields+" shared="+shared+" gateDenied="+gates
                +" captureNs="+sampleNanos/Math.max(1,samples)+" neighborNs="+neighborNanos/Math.max(1,plans)
                +" solverNs="+solverNanos/Math.max(1,plans)+" routeNs="+navNanos/Math.max(1,navCalls)
                +SwarmMetrics.describe();
    }

    @Override public void close() {
        queue.close();
        applying=null;
        orders.clear();
        cooldowns.clear();
        rings.clear();
    }
}
