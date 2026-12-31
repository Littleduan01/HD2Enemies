package com.myhd2.hd2enemies.combat.swarm;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** A single visible player's local fight. Only values cross the worker boundary. */
final class SwarmPlanner {
    static final int RADIUS = 14;
    static final int SIDE = 2 * RADIUS + 1;
    static final int CELLS = SIDE * SIDE;
    static final int LIMIT = 128;
    static final byte BLOCKED = Byte.MIN_VALUE;
    static final int FREE = -1;
    static final int MAX_PATH = 48;
    private static final int[] STEPS = {1, -1, SIDE, -SIDE};

    private SwarmPlanner() {}

    enum Role { FRONT, LEFT, RIGHT, REAR, WAIT }
    record Point(int x, int y, int z) {}
    record Contact(UUID id, double distance, int pressure, long seenAge, boolean previous) {
        double cost() {
            return distance + Math.min(16, pressure) * 1.8 + Math.min(40, seenAge) * 0.20
                    - (previous ? 2.5 : 0);
        }
    }

    // The server must have observed candidates before calling this. No hidden positions in input.
    static UUID leastPressure(List<Contact> contacts) {
        Contact best = null;
        for (Contact candidate : contacts) {
            if (best == null || candidate.cost() < best.cost()) best = candidate;
        }
        return best == null ? null : best.id;
    }

    record Member(UUID id, double x, double z, double width, int size, int height, int slot,
                  long expiry, int avoidSlot) {
        Member {
            if (size < 1 || size > 4 || height < 1 || height > 4
                    || !Double.isFinite(x) || !Double.isFinite(z)
                    || !(width > 0 && width <= size)) throw new IllegalArgumentException("member bounds");
        }
    }

    static final class Terrain {
        final int x, y, z;
        final long version;
        private final byte[] surface;

        Terrain(int x, int y, int z, long version, byte[] cells) {
            if (cells.length != CELLS) throw new IllegalArgumentException("grid size");
            this.x = x;
            this.y = y;
            this.z = z;
            this.version = version;
            this.surface = cells.clone();
        }

        // Stand height relative to target feet (-1..+1) and headroom (1..4).
        static byte encode(int delta, int clearance) {
            if (delta < -1 || delta > 1 || clearance < 1 || clearance > 4) return BLOCKED;
            return (byte) ((delta + 1) * 8 + clearance);
        }

        int index(int wx, int wz) {
            int u = wx - x + RADIUS, v = wz - z + RADIUS;
            return u < 0 || u >= SIDE || v < 0 || v >= SIDE ? -1 : u + v * SIDE;
        }

        int x(int i) { return x - RADIUS + i % SIDE; }
        int z(int i) { return z - RADIUS + i / SIDE; }
        byte at(int i) { return surface[i]; }

        int feet(int cell, int size, int height) {
            if (cell < 0 || cell >= CELLS || cell % SIDE + size > SIDE
                    || cell / SIDE + size > SIDE) return BLOCKED;
            int high = -1, low = 1, ceiling = 5;
            for (int v = 0; v < size; v++) {
                for (int u = 0; u < size; u++) {
                    byte value = at(cell + v * SIDE + u);
                    if (value == BLOCKED) return BLOCKED;
                    int dy = (value >> 3) - 1;
                    high = Math.max(high, dy);
                    low = Math.min(low, dy);
                    ceiling = Math.min(ceiling, dy + (value & 7));
                }
            }
            return high - low <= 1 && ceiling - high >= height ? high : BLOCKED;
        }

        boolean matches(Point p, int size, Column sampler) {
            int start = index(p.x, p.z);
            if (start < 0 || start % SIDE + size > SIDE || start / SIDE + size > SIDE) return false;
            for (int dz = 0; dz < size; dz++) {
                for (int dx = 0; dx < size; dx++) {
                    if (sampler.read(p.x + dx, y, p.z + dz) != at(start + dz * SIDE + dx)) return false;
                }
            }
            return true;
        }
    }

    @FunctionalInterface
    interface Column { byte read(int x, int y, int z); }

    record Snapshot(long generation, long tick, UUID target, double heading, Terrain grid,
                    List<Member> members) {
        Snapshot {
            if (members.size() > LIMIT) throw new IllegalArgumentException("snapshot size");
            members = List.copyOf(members);
        }
    }
    record Assignment(Member member, Role role, int slot, long expiry, List<Point> path) {
        Assignment { path = List.copyOf(path); }
        boolean valid(long generation, long terrain, long now, UUID target, Snapshot s) {
            return target.equals(s.target) && s.generation == generation && s.grid.version == terrain
                    && now >= s.tick && now - s.tick <= 6 && now < expiry;
        }
    }
    record Plan(Snapshot input, List<Assignment> assignments, long neighborNanos, long routeNanos,
                int fields, int shared, int rejectedGates) {
        Plan { assignments = List.copyOf(assignments); }
    }

    // Clockwise positions from the direction of first contact. Leave the sector between
    // +90 and +180 open to dodge. Near melee and one direct lane stay on ordinary combat goals.
    private static final Role[] ROLES = {
            Role.FRONT, Role.LEFT, Role.RIGHT, Role.REAR, Role.FRONT, Role.FRONT, Role.LEFT,
            Role.RIGHT, Role.REAR
    };
    private static final int[] SECTORS = {0, -3, 3, 6, -1, 1, -2, 2, -4};
    private static final int WAIT_COUNT = 12;

    /** Same target and footprint share a reverse flood per slot, including unreachable cells. */
    private static final class Field {
        final int[] next = new int[CELLS];
        final int[] distance = new int[CELLS];
        final int end;

        Field(Terrain terrain, byte[] feet, int goal, int size, boolean flank) {
            end = goal;
            Arrays.fill(next, -1);
            if (goal < 0 || feet[goal] == BLOCKED) return;
            int[] queue = new int[CELLS];
            int head = 0, tail = 0;
            next[goal] = goal;
            queue[tail++] = goal;
            while (head < tail) {
                int p = queue[head++];
                if (distance[p] >= MAX_PATH) continue;
                for (int step : STEPS) {
                    int q = p + step;
                    if (q < 0 || q >= CELLS || next[q] != -1 || feet[q] == BLOCKED
                            || Math.abs(p % SIDE - q % SIDE) > 1
                            || Math.abs(feet[p] - feet[q]) > 1) continue;
                    // Flankers should go around the player, not cut through melee to the far side.
                    double dx = terrain.x(q) + size * 0.5 - terrain.x - .5;
                    double dz = terrain.z(q) + size * 0.5 - terrain.z - .5;
                    if (flank && dx * dx + dz * dz < 10.0) continue;
                    next[q] = p;
                    distance[q] = distance[p] + 1;
                    queue[tail++] = q;
                }
            }
        }
    }

    private static final class Footprint {
        final byte[] feet = new byte[CELLS];
        final boolean[] choke = new boolean[CELLS];
        final Field[] fields = new Field[ROLES.length + WAIT_COUNT];
        Footprint(Terrain terrain, int size, int height) {
            for (int i = 0; i < CELLS; i++) feet[i] = (byte) terrain.feet(i, size, height);
            for (int i = 0; i < CELLS; i++) {
                if (feet[i] == BLOCKED) continue;
                choke[i] = (i % SIDE > 0 && i % SIDE < SIDE - 1
                        && feet[i-1] == BLOCKED && feet[i+1] == BLOCKED)
                        || (i >= SIDE && i < CELLS - SIDE
                        && feet[i-SIDE] == BLOCKED && feet[i+SIDE] == BLOCKED);
            }
        }
    }

    private record Taken(double x, double z, double width) {}

    /** Snapshot-local four-block spatial bins. Used only to estimate crowd pressure, not aggro. */
    private static final class Neighborhood {
        private final Map<Long,List<Member>> bins = new HashMap<>();
        private static long key(int x, int z) { return ((long)x << 32) | (z & 0xffffffffL); }
        private static int bin(double x) { return Math.floorDiv((int)Math.floor(x), 4); }
        Neighborhood(List<Member> members) {
            for (Member a : members) {
                bins.computeIfAbsent(key(bin(a.x),bin(a.z)), k -> new ArrayList<>()).add(a);
            }
        }
        int crowd(double x, double z) {
            int count = 0;
            for (int ix = bin(x)-1; ix <= bin(x)+1; ix++) {
                for (int iz = bin(z)-1; iz <= bin(z)+1; iz++) {
                    List<Member> bucket = bins.get(key(ix,iz));
                    if (bucket == null) continue;
                    for (Member member : bucket) {
                        double dx = member.x-x, dz = member.z-z;
                        if (dx*dx+dz*dz < 10) count++;
                    }
                }
            }
            return count;
        }
    }

    private static int anchor(double centre, int width) {
        return (int)Math.floor(centre - width*.5 + .5);
    }

    private static boolean intersects(double x, double z, double width, List<Taken> assigned) {
        for (Taken spot : assigned) {
            double dx = x - spot.x, dz = z - spot.z, gap = (width + spot.width) * .5 + .25;
            if (dx*dx + dz*dz < gap*gap) return true;
        }
        return false;
    }

    private static boolean gateBusy(Field field, Footprint footprint, int start,
                                    int size, boolean[] gates, boolean reserve) {
        // Only reserve bottlenecks ahead, never block an entity from exiting one.
        for (int i = field.next[start]; ; i = field.next[i]) {
            if (footprint.choke[i]) {
                for (int x = 0; x < size; x++) for (int z = 0; z < size; z++) {
                    int cell = i + x + z*SIDE;
                    if (reserve) gates[cell] = true;
                    else if (gates[cell]) return true;
                }
            }
            if (i == field.end) return false;
        }
    }

    static Plan solve(Snapshot s) {
        Terrain grid = s.grid;
        long before = System.nanoTime();
        Neighborhood neighbors = new Neighborhood(s.members);
        double cx = grid.x+.5, cz = grid.z+.5;
        int count = ROLES.length + WAIT_COUNT;
        int[] crowd = new int[count];
        double[] xs = new double[count], zs = new double[count];
        for (int i = 0; i < count; i++) {
            boolean wait = i >= ROLES.length;
            double angle = s.heading + (wait ? i-ROLES.length : SECTORS[i]) * Math.PI/6;
            double radius = wait ? 10.5 : 5.6;
            xs[i] = cx + Math.cos(angle) * radius;
            zs[i] = cz + Math.sin(angle) * radius;
            crowd[i] = neighbors.crowd(xs[i],zs[i]);
        }
        long routesStart = System.nanoTime();
        List<Member> sorted = new ArrayList<>(s.members);
        // A live reservation is considered before unleased newcomers. A WAIT allocation
        // never holds an approach when a strike slot opens.
        sorted.sort(Comparator.comparingInt((Member a) -> a.slot >= 0 && a.slot < ROLES.length
                        && s.tick < a.expiry && a.slot != a.avoidSlot ? 0 : 1)
                .thenComparingDouble(a -> Math.hypot(a.x-cx,a.z-cz)).thenComparing(Member::id));
        Footprint[] footprints = new Footprint[25];
        int[] pressure = new int[Role.values().length];
        boolean[] used = new boolean[count], gates = new boolean[CELLS];
        int builds = 0, reuse = 0, busy = 0;
        List<Taken> spots = new ArrayList<>();
        List<Assignment> result = new ArrayList<>();
        for (Member a : sorted) {
            if (Thread.currentThread().isInterrupted()) throw new java.util.concurrent.CancellationException();
            int key = a.size * 5 + a.height;
            if (footprints[key] == null) footprints[key] = new Footprint(grid,a.size,a.height);
            Footprint f = footprints[key];
            int start = grid.index(anchor(a.x,a.size),anchor(a.z,a.size));
            if (start < 0 || f.feet[start] == BLOCKED) continue;
            double best = Double.POSITIVE_INFINITY;
            int choice = -1;
            boolean gated = false;
            for (int i = 0; i < count; i++) {
                if (i == ROLES.length && choice >= 0) break;
                if (used[i] || i == a.avoidSlot) continue;
                Role role = i < ROLES.length ? ROLES[i] : Role.WAIT;
                if (role == Role.WAIT && !gated && choice < 0 && spots.isEmpty()) break;
                int goal = grid.index(anchor(xs[i],a.size),anchor(zs[i],a.size));
                if (goal < 0 || f.feet[goal] == BLOCKED
                        || intersects(grid.x(goal)+a.size*.5,grid.z(goal)+a.size*.5,a.width,spots)) continue;
                Field field = f.fields[i];
                if (field == null) {
                    field = new Field(grid,f.feet,goal,a.size,role != Role.FRONT);
                    f.fields[i] = field;
                    builds++;
                } else reuse++;
                if (field.next[start] == -1) continue;
                if (gateBusy(field,f,start,a.size,gates,false)) {
                    gated = true;
                    busy++;
                    continue;
                }
                // A valid lease dominates crowd jitter. Keep a compact melee lane,
                // then give each flank its own avenue before doubling up.
                double score = field.distance[start] + 19*pressure[role.ordinal()] + 1.7*crowd[i]
                        + (i < 4 ? 0 : 4) - (i == 0 ? 3 : 0);
                if (a.slot == i && s.tick < a.expiry) score -= 1000;
                if (score < best) {
                    choice = i;
                    best = score;
                }
            }
            if (choice < 0) {
                if (gated || spots.size() >= ROLES.length) {
                    result.add(new Assignment(a,Role.WAIT,FREE,s.tick+10,List.of()));
                }
                continue;
            }
            Role role = choice < ROLES.length ? ROLES[choice] : Role.WAIT;
            Field field = f.fields[choice];
            gateBusy(field,f,start,a.size,gates,true);
            used[choice] = true;
            pressure[role.ordinal()]++;
            spots.add(new Taken(grid.x(field.end)+a.size*.5,grid.z(field.end)+a.size*.5,a.width));
            List<Point> points = new ArrayList<>();
            for (int i = start; ; i=field.next[i]) {
                points.add(new Point(grid.x(i),grid.y+f.feet[i],grid.z(i)));
                if (i == field.end) break;
            }
            long lease = role == Role.WAIT ? 14 : 52 + Math.floorMod(a.id.hashCode(),14);
            long expiry = a.slot == choice && a.expiry > s.tick ? a.expiry : s.tick + lease;
            result.add(new Assignment(a,role,choice,expiry,points));
        }
        return new Plan(s,result,routesStart-before,System.nanoTime()-routesStart,builds,reuse,busy);
    }
}
