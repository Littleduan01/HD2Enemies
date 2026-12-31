package com.myhd2.hd2enemies.client.renderer;

import com.mojang.blaze3d.vertex.PoseStack;
import com.myhd2.hd2enemies.entity.terminid.BileTitanEntity;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.util.RandomSource;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import software.bernie.geckolib.cache.object.GeoBone;
import software.bernie.geckolib.cache.object.GeoCube;
import software.bernie.geckolib.cache.object.GeoQuad;
import software.bernie.geckolib.util.RenderUtil;

/** One render pass. All sample positions come from visible, animated cubes. */
final class TitanFlames {
    private final Matrix4f inverseRoot;
    private final Vec3 origin;
    private final int phase;
    private int emitted;

    TitanFlames(BileTitanEntity titan, float partial, PoseStack stack) {
        inverseRoot = new Matrix4f(stack.last().pose()).invert();
        origin = titan.getPosition(partial);
        phase = (titan.tickCount + titan.getId()) & Integer.MAX_VALUE;
    }

    // Five opportunities per tick, the same ceiling as other Terminids. Missing
    // parts leave a gap. Alternate the flanks and cycle through the legs and tail.
    static int slot(String name, int tick) {
        return switch (name) {
            case "head__intact" -> 0;
            case "backplate1" -> (tick & 1) == 0 ? 1 : -1;
            case "backplate2" -> (tick & 1) == 1 ? 1 : -1;
            case "backplate1_l_shell" -> tick % 6 == 0 ? 2 : -1;
            case "backplate1_r_shell" -> tick % 6 == 1 ? 2 : -1;
            case "backplate2_l_shell", "backplate2__breach_l", "backplate2__shatter_l"
                    -> tick % 6 == 2 ? 2 : -1;
            case "backplate2_r_shell", "backplate2__breach_r", "backplate2__shatter_r"
                    -> tick % 6 == 3 ? 2 : -1;
            case "backplate3_l_shell" -> tick % 6 == 4 ? 2 : -1;
            case "backplate3_r_shell" -> tick % 6 == 5 ? 2 : -1;
            case "backplate4" -> tick % 3 == 0 ? 3 : -1;
            case "backplate5" -> tick % 3 == 1 ? 3 : -1;
            case "backplate6" -> tick % 3 == 2 ? 3 : -1;
            case "l_front_leg2__intact" -> tick % 5 == 0 ? 4 : -1;
            case "r_front_leg2__intact" -> tick % 5 == 1 ? 4 : -1;
            case "l_back_leg2__intact" -> tick % 5 == 2 ? 4 : -1;
            case "r_back_leg2__intact" -> tick % 5 == 3 ? 4 : -1;
            case "spine_lower_4" -> tick % 5 == 4 ? 4 : -1;
            default -> -1;
        };
    }

    void sample(BileTitanEntity titan, PoseStack stack, GeoBone bone) {
        int slot = slot(bone.getName(), phase);
        if (slot < 0 || (emitted & (1 << slot)) != 0) return;
        RandomSource rng = titan.getRandom();
        var cubes = bone.getCubes();
        // Bias toward broad plates instead of narrow trim or tiny spikes.
        GeoCube cube = cubes.get(rng.nextInt(cubes.size()));
        GeoCube other = cubes.get(rng.nextInt(cubes.size()));
        if (other.size().lengthSqr() > cube.size().lengthSqr()) cube = other;
        stack.pushPose();
        try {
            RenderUtil.translateToPivotPoint(stack, cube);
            RenderUtil.rotateMatrixAroundCube(stack, cube);
            RenderUtil.translateAwayFromPivotPoint(stack, cube);
            Matrix4f pose = inverseRoot.mul(stack.last().pose(), new Matrix4f());
            Vector3f pos = surface(cube, pose, rng, slot == 2);
            if (pos == null || !pos.isFinite()) return;
            emitted |= 1 << slot;
            boolean smoke = (phase + slot) % 4 == 0;
            // Replace dark vanilla FLAME with self-lit emissive HD2_FIRE_GLOW.
            titan.level().addParticle(
                    smoke ? ParticleTypes.LARGE_SMOKE
                            : com.myhd2.hd2weapons.registry.HD2WeaponParticles.HD2_FIRE_GLOW.get(),
                    origin.x + pos.x, origin.y + pos.y + .025, origin.z + pos.z,
                    .005 * pos.x, smoke ? .032 : .018, .005 * pos.z);
        } finally {
            stack.popPose();
        }
    }

    /** Pick the upper or outward face of this cube after animation and cube rotation. */
    private static Vector3f surface(GeoCube cube, Matrix4f pose, RandomSource rng, boolean flank) {
        GeoQuad best = null;
        float score = Float.NEGATIVE_INFINITY;
        Vector3f p = new Vector3f();
        for (GeoQuad quad : cube.quads()) {
            if (quad == null) continue;
            var vertices = quad.vertices();
            p.set(vertices[0].position()).lerp(vertices[2].position(), .5f);
            pose.transformPosition(p);
            float value = p.y + (flank ? .85f : .08f) * (p.x * p.x + p.z * p.z);
            if (value > score) {
                best = quad;
                score = value;
            }
        }
        if (best == null) return null;
        var v = best.vertices();
        float u = .1f + rng.nextFloat() * .8f;
        float w = .1f + rng.nextFloat() * .8f;
        p.set(v[0].position()).lerp(v[1].position(), u);
        p.lerp(new Vector3f(v[3].position()).lerp(v[2].position(), u), w);
        return pose.transformPosition(p);
    }
}
