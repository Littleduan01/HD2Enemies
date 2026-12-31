package com.myhd2.hd2enemies.combat.bile;

import com.myhd2.hd2enemies.combat.TerminidHitResolver;
import com.myhd2.hd2enemies.data.TerminidHitTransform;
import net.minecraft.world.phys.Vec3;

/**
 * Baked exact oral-cavity bone trajectory of the refined Bile Titan ({@code art/swarm/bile_titan/refined})
 * across {@code bile_prepare} (30 ticks) and {@code bile_active} (83 ticks), computed along the
 * {@code boss -> spine_upper_1 -> head -> jaw_upper} hierarchy.
 */
public final class BileMouthKinematics {
    /** Local offset from {@code jaw_upper} pivot (0, 69.83, -16.41 px) to refined oral cavity (0, 64.5, -25.0 px) in blocks. */
    public static final float JAW_UPPER_LOCAL_X = 0.0F;
    public static final float JAW_UPPER_LOCAL_Y = (64.5F - 69.83F) / 16.0F;
    public static final float JAW_UPPER_LOCAL_Z = (-25.0F - (-16.41F)) / 16.0F;

    /** Bind-pose fallback oral cavity in model-local blocks. */
    public static final Vec3 BIND_LOCAL = new Vec3(0.0D, 64.5D / 16.0D, -25.0D / 16.0D);

    private static final double[] PREPARE_LOCAL = {
            -0.0000D, 4.0312D, -1.5625D, -0.0000D, 4.0413D, -1.5661D,
            -0.0000D, 4.0513D, -1.5697D, -0.0000D, 4.0638D, -1.5741D,
            -0.0000D, 4.0789D, -1.5794D, -0.0000D, 4.0940D, -1.5846D,
            -0.0000D, 4.1091D, -1.5897D, -0.0000D, 4.1351D, -1.5976D,
            -0.0000D, 4.1661D, -1.6070D, -0.0000D, 4.1988D, -1.6168D,
            -0.0000D, 4.2316D, -1.6261D, -0.0000D, 4.2646D, -1.6350D,
            -0.0000D, 4.2977D, -1.6436D, -0.0000D, 4.3311D, -1.6518D,
            -0.0000D, 4.3645D, -1.6596D, -0.0000D, 4.3982D, -1.6670D,
            -0.0000D, 4.4319D, -1.6740D, -0.0000D, 4.4658D, -1.6806D,
            -0.0000D, 4.4998D, -1.6867D, -0.0000D, 4.5340D, -1.6925D,
            -0.0000D, 4.5682D, -1.6979D, -0.0000D, 4.6026D, -1.7029D,
            -0.0000D, 4.6370D, -1.7074D, -0.0000D, 4.6657D, -1.7111D,
            -0.0000D, 4.6878D, -1.7138D, -0.0000D, 4.7073D, -1.7159D,
            -0.0000D, 4.7269D, -1.7178D, -0.0000D, 4.7406D, -1.7190D,
            -0.0000D, 4.7525D, -1.7199D, -0.0000D, 4.7643D, -1.7208D,
            -0.0000D, 4.7761D, -1.7217D
    };

    private static final double[] ACTIVE_LOCAL = {
            -0.0000D, 4.7761D, -1.7217D, 0.0079D, 4.7649D, -1.7215D,
            0.0159D, 4.7331D, -1.7200D, 0.0237D, 4.6827D, -1.7164D,
            0.0312D, 4.6153D, -1.7091D, 0.0381D, 4.5110D, -1.6948D,
            0.0448D, 4.4049D, -1.6764D, 0.0508D, 4.2924D, -1.6526D,
            0.0556D, 4.1641D, -1.6198D, 0.0601D, 4.0383D, -1.5816D,
            0.0643D, 3.9154D, -1.5383D, 0.0683D, 3.7956D, -1.4901D,
            0.0719D, 3.6793D, -1.4372D, 0.0744D, 3.5863D, -1.3930D,
            0.0766D, 3.4978D, -1.3478D, 0.0786D, 3.4190D, -1.3049D,
            0.0802D, 3.3687D, -1.2783D, 0.0820D, 3.3204D, -1.2525D,
            0.0832D, 3.2901D, -1.2377D, 0.0840D, 3.2786D, -1.2340D,
            0.0848D, 3.2816D, -1.2365D, 0.0856D, 3.2846D, -1.2389D,
            0.0850D, 3.2856D, -1.2385D, 0.0828D, 3.2846D, -1.2354D,
            0.0807D, 3.2836D, -1.2322D, 0.0785D, 3.2826D, -1.2290D,
            0.0764D, 3.2816D, -1.2258D, 0.0743D, 3.2805D, -1.2224D,
            0.0720D, 3.2782D, -1.2172D, 0.0685D, 3.2792D, -1.2172D,
            0.0647D, 3.2815D, -1.2189D, 0.0607D, 3.2843D, -1.2213D,
            0.0556D, 3.2896D, -1.2276D, 0.0504D, 3.2950D, -1.2338D,
            0.0452D, 3.3004D, -1.2400D, 0.0400D, 3.3058D, -1.2461D,
            0.0347D, 3.3113D, -1.2521D, 0.0294D, 3.3179D, -1.2595D,
            0.0236D, 3.3226D, -1.2641D, 0.0172D, 3.3231D, -1.2628D,
            0.0107D, 3.3237D, -1.2614D, 0.0043D, 3.3243D, -1.2600D,
            -0.0021D, 3.3249D, -1.2586D, -0.0085D, 3.3255D, -1.2571D,
            -0.0149D, 3.3261D, -1.2555D, -0.0212D, 3.3268D, -1.2539D,
            -0.0272D, 3.3293D, -1.2549D, -0.0326D, 3.3361D, -1.2621D,
            -0.0380D, 3.3415D, -1.2674D, -0.0434D, 3.3470D, -1.2725D,
            -0.0488D, 3.3525D, -1.2776D, -0.0543D, 3.3580D, -1.2826D,
            -0.0598D, 3.3636D, -1.2875D, -0.0654D, 3.3691D, -1.2924D,
            -0.0703D, 3.3733D, -1.2954D, -0.0732D, 3.3727D, -1.2925D,
            -0.0760D, 3.3721D, -1.2896D, -0.0786D, 3.3718D, -1.2867D,
            -0.0811D, 3.3715D, -1.2837D, -0.0834D, 3.3713D, -1.2807D,
            -0.0844D, 3.3713D, -1.2783D, -0.0852D, 3.3713D, -1.2760D,
            -0.0858D, 3.3721D, -1.2747D, -0.0857D, 3.3764D, -1.2784D,
            -0.0856D, 3.3807D, -1.2820D, -0.0847D, 3.3882D, -1.2901D,
            -0.0830D, 3.4017D, -1.3037D, -0.0811D, 3.4299D, -1.3226D,
            -0.0792D, 3.4572D, -1.3399D, -0.0771D, 3.4846D, -1.3566D,
            -0.0750D, 3.5133D, -1.3733D, -0.0728D, 3.5510D, -1.3928D,
            -0.0684D, 3.5854D, -1.4081D, -0.0631D, 3.6188D, -1.4220D,
            -0.0579D, 3.6524D, -1.4355D, -0.0526D, 3.6862D, -1.4488D,
            -0.0473D, 3.7202D, -1.4618D, -0.0419D, 3.7545D, -1.4744D,
            -0.0365D, 3.7891D, -1.4869D, -0.0298D, 3.8282D, -1.5024D,
            -0.0231D, 3.8547D, -1.5141D, -0.0163D, 3.8757D, -1.5240D,
            -0.0094D, 3.8968D, -1.5337D, -0.0024D, 3.9181D, -1.5431D
    };

    // snap_prepare has eight ticks after the controller transition. Its sixth tick
    // lands exactly on the 1.125 s key, between entries in PREPARE_LOCAL.
    private static final double[] SNAP_LOCAL = {
            0, 4.03125000, -1.56250000, 0, 4.07512465, -1.57806457,
            0, 4.14989024, -1.60203992, 0, 4.27286353, -1.63721721,
            0, 4.39816874, -1.66696368, 0, 4.52543558, -1.69112104,
            0, 4.65428294, -1.70955808, 0, 4.73175364, -1.71829638,
            0, 4.77613920, -1.72165769
    };

    private BileMouthKinematics() {
    }

    /** Model-local oral cavity coordinates (in blocks) for the given spit phase and clip tick. */
    public static Vec3 mouthLocal(BileSpitPhase phase, int clipTick) {
        if (phase == null || phase == BileSpitPhase.NONE) {
            return BIND_LOCAL;
        }
        if (phase == BileSpitPhase.BUILDUP) {
            return sample(PREPARE_LOCAL, clipTick);
        }
        if (phase == BileSpitPhase.RESIDUAL_DRIP) {
            Vec3 tail = sample(ACTIVE_LOCAL, ACTIVE_LOCAL.length / 3 - 1);
            double blend = Math.clamp(clipTick / 20.0D, 0.0D, 1.0D);
            return tail.lerp(BIND_LOCAL, blend);
        }
        return sample(ACTIVE_LOCAL, clipTick);
    }

    /** World-space animated mouth position matching {@link TerminidHitResolver#localToWorld}. */
    public static Vec3 mouthWorld(TerminidHitTransform transform, Vec3 entityPos, float yBodyRot,
                                  BileSpitPhase phase, int clipTick) {
        return mouthWorld(transform, entityPos, yBodyRot, phase, clipTick, false);
    }

    public static Vec3 mouthWorld(TerminidHitTransform transform, Vec3 entityPos, float yBodyRot,
                                  BileSpitPhase phase, int clipTick, boolean snap) {
        Vec3 local = snap && phase == BileSpitPhase.BUILDUP ? sample(SNAP_LOCAL, clipTick) : mouthLocal(phase, clipTick);
        // GeoEntityRenderer translates the animated model up .01 before drawing its bones.
        return TerminidHitResolver.localToWorld(transform, entityPos, yBodyRot, local.add(0, .01, 0));
    }

    private static Vec3 sample(double[] flat, int tick) {
        int count = flat.length / 3;
        int idx = Math.clamp(tick, 0, count - 1) * 3;
        return new Vec3(flat[idx], flat[idx + 1], flat[idx + 2]);
    }
}
