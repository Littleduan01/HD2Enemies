package com.myhd2.hd2enemies.combat.bile;

import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Shared ballistic acid stream and impact-splash simulation executed identically on BOTH
 * the dedicated server (authoritative CCD damage) and the client (dynamic GLSL mesh,
 * droplets, splashes, selective bloom, and toggleable damage-volume debug wireframe).
 *
 * <p>No {@code Level}, {@code Entity}, or client class references are stored here.
 * World block collision is injected per step via {@link BlockClipper}, making the entire
 * physics and volume solver 100% deterministic and unit-testable offline.
 */
public final class BileAcidStream {
    /** Gravity acceleration in blocks/tick^2 (~14.4 m/s^2 for weighty liquid arc). */
    public static final double GRAVITY = 0.036D;
    /** Per-tick aerodynamic drag applied to airborne acid packets. */
    public static final double AIR_DRAG = 0.990D;
    /** Base pressurized jet launch speed in blocks/tick (~27 m/s). */
    public static final double BASE_LAUNCH_SPEED = 1.36D;

    /** Core liquid tube radius at the mouth nozzle (blocks). */
    public static final float NOZZLE_CORE_RADIUS = 0.24F;
    /** Radial expansion per tick of flight as liquid shears and atomizes. */
    public static final float CORE_GROWTH_PER_TICK = 0.022F;
    /** Maximum airborne core liquid radius (matches HD2 inner damage envelope). */
    public static final float MAX_CORE_RADIUS = 0.85F;
    /** Extra outer corrosive mist/blast envelope around the airborne core (blocks). */
    public static final float AIRBORNE_BLAST_MARGIN = 0.55F;
    /** Surface impact splash damage radius (blocks, aligned with HD2 outer blast). */
    public static final float IMPACT_SPLASH_CORE_RADIUS = 0.85F;
    public static final float IMPACT_SPLASH_OUTER_RADIUS = 2.05F;
    /** Active damaging lifetime of a freshly impacted surface splash (ticks). */
    public static final int IMPACT_DAMAGE_TICKS = 6;
    /** Total visual persistence of sizzling impact splash & corrosive fumes (ticks). */
    public static final int IMPACT_VISUAL_TICKS = 26;

    /** Maximum distance between consecutive nodes to connect as one continuous liquid ribbon. */
    public static final double MAX_RIBBON_LINK_DIST = 3.6D;
    /** Hard bounds against unbounded memory allocation (). */
    public static final int MAX_NODES = 128;
    public static final int MAX_SPLASHES = 64;

    public record ClipHit(Vec3 position, Vec3 normal) {
    }

    @FunctionalInterface
    public interface BlockClipper {
        /** Returns exact block collision hit along [from -> to], or null on clear air. */
        ClipHit clip(Vec3 from, Vec3 to);
    }

    /** One ballistic acid packet in flight (or freshly impacted). */
    public static final class AcidNode {
        public final int id;
        public final int streamId;
        public final boolean drip;
        public final float radiusScale;
        public final float intensity;
        public final int maxAge;

        public Vec3 prevPos;
        public Vec3 pos;
        public Vec3 vel;
        public float coreRadius;
        public float outerRadius;
        public int age;
        public boolean impacted;
        public int impactAge;
        public Vec3 impactNormal = new Vec3(0.0D, 1.0D, 0.0D);

        AcidNode(int id, int streamId, boolean drip, Vec3 origin, Vec3 velocity,
                 float intensity, float radiusScale, int maxAge) {
            this.id = id;
            this.streamId = streamId;
            this.drip = drip;
            this.prevPos = origin;
            this.pos = origin;
            this.vel = velocity;
            this.intensity = intensity;
            this.radiusScale = radiusScale;
            this.maxAge = maxAge;
            updateRadii();
        }

        void updateRadii() {
            if (drip) {
                this.coreRadius = 0.14F * radiusScale;
                this.outerRadius = 0.28F * radiusScale;
                return;
            }
            float rawCore = (NOZZLE_CORE_RADIUS + age * CORE_GROWTH_PER_TICK) * radiusScale;
            this.coreRadius = Math.min(MAX_CORE_RADIUS * Math.max(1.0F, radiusScale), rawCore);
            this.outerRadius = Math.min(2.10F, this.coreRadius + AIRBORNE_BLAST_MARGIN * Math.min(1.3F, 0.55F + age * 0.05F));
        }

        public Vec3 interpolatedPos(float partialTick) {
            if (impacted) return pos;
            return prevPos.lerp(pos, Math.clamp(partialTick, 0.0F, 1.0F));
        }
    }

    /** Surface-aligned corrosive splash and rising vapor plume created at exact block impact. */
    public static final class ImpactSplash {
        public final Vec3 pos;
        public final Vec3 normal;
        public final float coreRadius;
        public final float outerRadius;
        public final float intensity;
        public final boolean dripSplash;
        public final int maxAge;
        public int age;

        ImpactSplash(Vec3 pos, Vec3 normal, float coreRadius, float outerRadius,
                     float intensity, boolean dripSplash, int maxAge) {
            this.pos = pos;
            this.normal = normal.lengthSqr() > 1.0E-6D ? normal.normalize() : new Vec3(0.0D, 1.0D, 0.0D);
            this.coreRadius = coreRadius;
            this.outerRadius = outerRadius;
            this.intensity = intensity;
            this.dripSplash = dripSplash;
            this.maxAge = maxAge;
        }

        public boolean isDamaging() {
            return !dripSplash && age <= IMPACT_DAMAGE_TICKS;
        }
    }

    /**
     * Exact swept damage volume segment shared identically by server CCD damage and
     * client wireframe debug visualization.
     */
    public record SweptSegment(Vec3 start, Vec3 end, double coreRadius, double outerRadius,
                               boolean splash, Vec3 surfaceNormal) {
    }

    private final List<AcidNode> nodes = new ArrayList<>(64);
    private final List<ImpactSplash> splashes = new ArrayList<>(32);
    private int nextNodeId = 1;

    public List<AcidNode> nodes() {
        return nodes;
    }

    public List<ImpactSplash> splashes() {
        return splashes;
    }

    public boolean isEmpty() {
        return nodes.isEmpty() && splashes.isEmpty();
    }

    public boolean hasActiveDamage() {
        for (AcidNode n : nodes) {
            if (!n.drip && (!n.impacted || n.impactAge <= 1)) return true;
        }
        for (ImpactSplash s : splashes) {
            if (s.isDamaging()) return true;
        }
        return false;
    }

    public void clear() {
        nodes.clear();
        splashes.clear();
    }

    /** Emits one pressurized liquid packet from the Titan's mouth bone into the parabolic stream. */
    public AcidNode emitStreamNode(int streamId, Vec3 mouthPos, Vec3 launchVel,
                                   float intensity, float radiusScale) {
        if (nodes.size() >= MAX_NODES) {
            nodes.remove(0);
        }
        AcidNode node = new AcidNode(nextNodeId++, streamId, false, mouthPos, launchVel,
                Math.clamp(intensity, 0.1F, 1.5F), Math.clamp(radiusScale, 0.25F, 1.5F), 48);
        nodes.add(node);
        return node;
    }

    /** Emits a heavy glowing residual acid droplet oozing from the mouth (buildup / post-spit). */
    public AcidNode emitResidualDrip(Vec3 mouthPos, Vec3 initialVel, float intensity) {
        if (nodes.size() >= MAX_NODES) {
            nodes.remove(0);
        }
        AcidNode node = new AcidNode(nextNodeId++, -1, true, mouthPos, initialVel,
                Math.clamp(intensity, 0.15F, 1.0F), 0.9F, 38);
        nodes.add(node);
        return node;
    }

    /**
     * Advances every airborne acid packet by one tick using real gravity, air drag, and
     * continuous block collision detection (CCD). Impacted packets immediately stop moving
     * and spawn a surface-aligned splash at the exact contact point (never penetrating walls).
     */
    public void stepTick(BlockClipper clipper) {
        Iterator<AcidNode> it = nodes.iterator();
        while (it.hasNext()) {
            AcidNode n = it.next();
            n.age++;
            if (n.impacted) {
                n.prevPos = n.pos;
                n.impactAge++;
                if (n.impactAge > 3) {
                    it.remove();
                }
                continue;
            }
            if (n.age > n.maxAge) {
                it.remove();
                continue;
            }
            n.prevPos = n.pos;
            Vec3 nextVel = new Vec3(
                    n.vel.x * AIR_DRAG,
                    (n.vel.y - GRAVITY) * AIR_DRAG,
                    n.vel.z * AIR_DRAG);
            Vec3 candidate = n.pos.add(nextVel);

            ClipHit hit = clipper == null ? null : clipper.clip(n.prevPos, candidate);
            if (hit != null) {
                n.pos = hit.position();
                n.vel = Vec3.ZERO;
                n.impacted = true;
                n.impactAge = 0;
                n.impactNormal = hit.normal();
                n.updateRadii();
                addSplash(hit.position(), hit.normal(), n);
            } else {
                n.pos = candidate;
                n.vel = nextVel;
                n.updateRadii();
            }
        }

        Iterator<ImpactSplash> sit = splashes.iterator();
        while (sit.hasNext()) {
            ImpactSplash s = sit.next();
            s.age++;
            if (s.age > s.maxAge) {
                sit.remove();
            }
        }
    }

    private void addSplash(Vec3 hitPos, Vec3 normal, AcidNode source) {
        // Coalesce splashes that hit essentially the same spot on consecutive ticks to stay bounded.
        for (int i = splashes.size() - 1; i >= 0; i--) {
            ImpactSplash existing = splashes.get(i);
            if (existing.dripSplash == source.drip && existing.age <= 3
                    && existing.pos.distanceToSqr(hitPos) < 0.36D) {
                existing.age = 0;
                return;
            }
        }
        if (splashes.size() >= MAX_SPLASHES) {
            splashes.remove(0);
        }
        float coreR = source.drip ? 0.25F : IMPACT_SPLASH_CORE_RADIUS * Math.clamp(source.radiusScale, 0.5F, 1.25F);
        float outerR = source.drip ? 0.45F : IMPACT_SPLASH_OUTER_RADIUS * Math.clamp(0.75F + 0.25F * source.radiusScale, 0.55F, 1.15F);
        int life = source.drip ? 14 : IMPACT_VISUAL_TICKS;
        splashes.add(new ImpactSplash(hitPos, normal, coreR, outerR, source.intensity, source.drip, life));
    }

    /**
     * Collects every active swept damage volume for this tick:
     * <ol>
     *   <li>Per-node swept travel capsules {@code [prevPos -> pos]} (prevents high-speed tunneling).</li>
     *   <li>Continuous stream tube segments between consecutive same-stream packets.</li>
     *   <li>Fresh surface impact splashes at exact block collision points.</li>
     * </ol>
     */
    public List<SweptSegment> activeDamageSegments() {
        List<SweptSegment> out = new ArrayList<>(nodes.size() * 2 + splashes.size());
        AcidNode prevStreamNode = null;
        for (AcidNode n : nodes) {
            if (n.drip) continue;
            if (!n.impacted || n.impactAge == 0) {
                // Swept travel segment for this tick (exact CCD path from prevPos to pos or hit point).
                out.add(new SweptSegment(n.prevPos, n.pos, n.coreRadius, n.outerRadius, false, null));
            }
            if (prevStreamNode != null
                    && prevStreamNode.streamId == n.streamId
                    && !prevStreamNode.impacted
                    && !n.impacted) {
                double linkDistSq = prevStreamNode.pos.distanceToSqr(n.pos);
                if (linkDistSq > 1.0E-4D && linkDistSq <= MAX_RIBBON_LINK_DIST * MAX_RIBBON_LINK_DIST) {
                    double avgCore = 0.5D * (prevStreamNode.coreRadius + n.coreRadius);
                    double avgOuter = 0.5D * (prevStreamNode.outerRadius + n.outerRadius);
                    out.add(new SweptSegment(prevStreamNode.pos, n.pos, avgCore, avgOuter, false, null));
                }
            }
            prevStreamNode = n;
        }
        for (ImpactSplash s : splashes) {
            if (s.isDamaging()) {
                out.add(new SweptSegment(s.pos, s.pos, s.coreRadius, s.outerRadius, true, s.normal));
            }
        }
        return out;
    }
}
