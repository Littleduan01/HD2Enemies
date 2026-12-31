package com.myhd2.hd2enemies.registry;

import com.myhd2.hd2enemies.HD2Enemies;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.core.registries.Registries;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * Terminid particle registry placeholder.
 * Legacy {@code BILE_GLOW} (0 emitters) and {@code BLOOD_SPLASH} (replaced by -J
 * {@code PenetrationVfxClient}) were retired; the empty register stays wired for future types.
 */
public final class HD2EnemyParticles {

    public static final DeferredRegister<ParticleType<?>> PARTICLE_TYPES =
            DeferredRegister.create(Registries.PARTICLE_TYPE, HD2Enemies.MOD_ID);

    private HD2EnemyParticles() {
    }

    public static void register(IEventBus modBus) {
        PARTICLE_TYPES.register(modBus);
    }
}
