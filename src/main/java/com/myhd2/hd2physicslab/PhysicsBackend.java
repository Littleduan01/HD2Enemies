package com.myhd2.hd2physicslab;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import hd2lab.rig.PostureImpulse;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.common.ModConfigSpec;
import java.util.List;
import java.util.Locale;
public final class PhysicsBackend {
    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();
    public static final String ARTICULATED = "articulated";
    public static final String SPRING = "spring";
    private static final ModConfigSpec.Builder BUILDER = new ModConfigSpec.Builder();
    private static final java.util.List<String> ACCEPTED =
            new java.util.ArrayList<>(List.of(ARTICULATED, SPRING));
    private static final ModConfigSpec.ConfigValue<String> BACKEND = BUILDER
            .comment("Which response law turns an impulse into a fallen body (V4 item F).",
                    "  articulated = thresholds measured on the 13-body articulated rig",
                    "                (0.035 blocks/tick sideways, 0.065 end over end). Default.",
                    "  spring      = the actively corrected spring body: it lurches and never falls",
                    "                (absorbs 0.80 blocks/tick). This is the degraded backend.",
                    "Set at startup on the isolated server.",
                    "Restart after changing the physics profile.")
            .defineInList("backend", ARTICULATED, ACCEPTED);
    private static final ModConfigSpec.BooleanValue MESH_HIT_ENABLED = BUILDER
            .comment("Enable the experimental exact-mesh TaCZ resolver at server startup.",
                    "false uses the original TaCZ AABB hit path for every species.",
                    "Restart to apply changes.")
            .define("meshHitEnabled", true);
    private static final ModConfigSpec.BooleanValue ORDINARY_MESH = BUILDER
            .comment("Allow verified render frames from ordinary mobs.",
                    "Off by default. Requires matching clients. Restart the server to change.")
            .define("ordinaryMeshEnabled", false);
    private static final ModConfigSpec.BooleanValue AUTO_TAKEOVER = BUILDER
            .comment("Experimental Titan pose follower. First complete leg loss uses the tripod only while bound.")
            .define("autoTakeover", false);
    static boolean takeoverConfigured() {
        return SPEC.isLoaded() && AUTO_TAKEOVER.get();
    }
    static boolean ordinaryConfigured() {
        return SPEC.isLoaded() && ORDINARY_MESH.get();
    }
    public static final ModConfigSpec SPEC = BUILDER.build();
    private static volatile PostureImpulse.Law runtime;
    private PhysicsBackend() {
    }
    public static void init(ModContainer container) {
        container.registerConfig(ModConfig.Type.COMMON, SPEC, "hd2enemies-physics.toml");
    }
    static boolean meshHitsConfigured() {
        return !SPEC.isLoaded() || MESH_HIT_ENABLED.get();
    }
    public static PostureImpulse.Law law() {
        PostureImpulse.Law cached = runtime;
        if (cached != null) {
            return cached;
        }
        PostureImpulse.Law read;
        try {
            read = parse(BACKEND.get());
        } catch (IllegalStateException notLoaded) {
            read = PostureImpulse.Law.ARTICULATED;
        }
        runtime = read;
        return read;
    }
    public static String id() {
        return law() == PostureImpulse.Law.SPRING ? SPRING : ARTICULATED;
    }
    public static PostureImpulse.Law parse(String id) {
        if (id == null) {
            return null;
        }
        return switch (id.toLowerCase(Locale.ROOT)) {
            case ARTICULATED -> PostureImpulse.Law.ARTICULATED;
            case SPRING -> PostureImpulse.Law.SPRING;
            default -> null;
        };
    }
    public static String describe(PostureImpulse.Law law) {
        if (law == PostureImpulse.Law.SPRING) {
            return String.format(Locale.ROOT,
                    "degraded spring body: impulses lurch, never topple (absorbs %.2f blocks/tick)",
                    PostureImpulse.SPRING_ABSORB_DV);
        }
        return String.format(Locale.ROOT,
                "articulated rig thresholds: %.3f side / %.3f forward blocks/tick",
                PostureImpulse.ARTICULATED_TOPPLE_DV_SIDE,
                PostureImpulse.ARTICULATED_TOPPLE_DV_FRONT);
    }
}
