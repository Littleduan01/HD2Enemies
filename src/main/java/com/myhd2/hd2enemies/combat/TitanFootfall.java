package com.myhd2.hd2enemies.combat;

import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.ModList;

/** One local thump per support change or attack beat. No damage or camera input changes. */
public final class TitanFootfall {
    private TitanFootfall() {}

    public static void play(ServerLevel level, Vec3 foot, Vec3 other, boolean attack, boolean silent) {
        Vec3 at = other == null ? foot : foot.lerp(other, .5);
        if (!silent) {
            level.playSound(null, at.x, at.y, at.z,
                    attack ? SoundEvents.MACE_SMASH_GROUND_HEAVY : SoundEvents.WARDEN_STEP,
                    SoundSource.HOSTILE, attack ? 1.9F : 1.3F, attack ? .70F : .64F + level.random.nextFloat() * .08F);
        }
        if (ModList.get().isLoaded("hd2weapons")) {
            com.myhd2.hd2weapons.stratagem.network.StratagemNetworking.sendImpactNear(
                    level, at, attack ? 30 : 20, attack ? .78F : .32F);
        }
        dust(level, foot, attack);
        if (other != null) dust(level, other, attack);
    }

    private static void dust(ServerLevel level, Vec3 foot, boolean attack) {
        var pos = BlockPos.containing(foot.x, foot.y - .05, foot.z);
        if (!level.hasChunkAt(pos)) return;
        var state = level.getBlockState(pos);
        if (state.isAir() || !state.getFluidState().isEmpty()) return;
        double spread = attack ? .52 : .25;
        level.sendParticles(new BlockParticleOption(ParticleTypes.BLOCK, state),
                foot.x, foot.y + .08, foot.z, attack ? 20 : 7, spread, .07, spread, attack ? .14 : .07);
    }
}
