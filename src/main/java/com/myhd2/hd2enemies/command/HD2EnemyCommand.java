package com.myhd2.hd2enemies.command;

import com.myhd2.hd2enemies.HD2Enemies;
import com.myhd2.hd2enemies.combat.CarapaceState;
import com.myhd2.hd2enemies.combat.TitanTorsoWound;
import com.myhd2.hd2enemies.combat.TerminidDamageContext;
import com.myhd2.hd2enemies.combat.TerminidDamagePipeline;
import com.myhd2.hd2enemies.combat.composition.CompositionPlan;
import com.myhd2.hd2enemies.combat.composition.CompositionPlanner;
import com.myhd2.hd2enemies.combat.composition.CompositionRegistry;
import com.myhd2.hd2enemies.combat.composition.CompositionSnapshotValidator;
import com.myhd2.hd2enemies.data.TerminidDefinition;
import com.myhd2.hd2enemies.data.TerminidDefinitionRegistry;
import com.myhd2.hd2enemies.data.TerminidPartDefinition;
import com.myhd2.hd2enemies.data.TerminidScaleOverrides;
import com.myhd2.hd2enemies.data.TerminidSpeciesRegistry;
import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.myhd2.hd2enemies.entity.terminid.BileTitanEntity;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.FloatArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import com.google.gson.JsonParser;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * {@code /hd2enemy ...} - admin/debug surface (task section 48).
 * <p>
 * Everything here is server-authoritative and only runs when the command is typed - no
 * per-tick debug output (task section 62).
 * <p>
 * <b>Generic over species since E.</b> Commands that used to hardcode Warrior -
 * {@code summon warrior}, {@code stats} finding a {@code WarriorEntity}, part arguments named
 * after an enum - now take a species id and a part id. Adding a creature adds no subcommand:
 * {@code /hd2enemy summon scavenger} works the day its JSON and entity type exist.
 */
public final class HD2EnemyCommand {

    private HD2EnemyCommand() {
    }

    /** Radius the commands look for a subject in. */
    private static final double NEARBY_RADIUS = 32.0D;

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        var armor = Commands.literal("armor")
                .then(Commands.literal("status").executes(ctx -> armorState(ctx, -1)));
        for (int zone = 0; zone < CarapaceState.SLOTS; zone++) {
            int slot = zone;
            armor.then(Commands.literal(CarapaceState.id(slot))
                    .then(Commands.argument("tier", IntegerArgumentType.integer(0, 2))
                            .executes(ctx -> armorState(ctx, slot))));
        }
        dispatcher.register(Commands.literal("hd2enemy")
                .requires(source -> source.hasPermission(2))
                .then(armor)
                // Species catalogue: which species exist, and which have data loaded.
                .then(Commands.literal("types").executes(HD2EnemyCommand::types))
                .then(Commands.literal("summon")
                        .then(Commands.argument("species", StringArgumentType.word())
                                .suggests(HD2EnemyCommand::suggestSpecies)
                                .executes(context -> summon(context, 1))
                                .then(Commands.argument("count",
                                                com.mojang.brigadier.arguments.IntegerArgumentType
                                                        .integer(1, 50))
                                        .executes(context -> summon(context,
                                                com.mojang.brigadier.arguments.IntegerArgumentType
                                                        .getInteger(context, "count"))))))
                .then(Commands.literal("debug").executes(HD2EnemyCommand::debug))
                .then(Commands.literal("climb").requires(s -> s.hasPermission(2)).executes(context -> {
                    TerminidEntity e = nearestOrFail(context.getSource());
                    if (e == null) return 0;
                    context.getSource().sendSuccess(() -> Component.literal(e.climbStatus()), false);
                    return 1;
                }))
                // 远距离命中排查：每枪一条日志，写明解析到哪个部位、是否落进体积、偏差多少、
                // 距离多远、有没有被 MISS_TOLERANCE 取消。与 `surface debug` 同一个思路 ——
                // 每一个候选故障都在"转换"里，快照看不到。
                .then(Commands.literal("gundebug").executes(HD2EnemyCommand::gunDebug))
                .then(Commands.literal("anim")
                        .then(Commands.argument("name", StringArgumentType.word())
                                .executes(HD2EnemyCommand::anim)))
                // Step through the species' clips one at a time. `anim <name>` needs the exact
                // key, and 208 of the Warrior's 226 keys are 18-character hashes - typing them
                // to look at them is the reason the hash pile stayed unlabelled for so long.
                .then(Commands.literal("animnext").executes(c -> animStep(c, 1)))
                .then(Commands.literal("animprev").executes(c -> animStep(c, -1)))
                .then(Commands.literal("animlist").executes(HD2EnemyCommand::animList))
                // Pokes part HP directly. Deliberately does NOT run the damage pipeline -
                // see /hd2enemy hit for why that distinction matters.
                .then(Commands.literal("part")
                        // 0005H section 250: break/reset WITHOUT damage, so a destroyed
                        // variant can be checked on its own. Shooting a part off to test it
                        // puts the armour ladder, the ricochet check and the damage pipeline
                        // between the command and the visual, and then a failure does not say
                        // which of the four is wrong.
                        .then(Commands.literal("break")
                                .then(Commands.argument("part", StringArgumentType.word())
                                        .suggests(HD2EnemyCommand::suggestParts)
                                        .executes(context -> partState(context, true))))
                        .then(Commands.literal("reset")
                                .then(Commands.argument("part", StringArgumentType.word())
                                        .suggests(HD2EnemyCommand::suggestParts)
                                        .executes(context -> partState(context, false))))
                        .then(Commands.argument("part", StringArgumentType.word())
                                .suggests(HD2EnemyCommand::suggestParts)
                                .then(Commands.argument("damage",
                                                FloatArgumentType.floatArg(0.1f, 100000f))
                                        .executes(HD2EnemyCommand::damagePart))))
                .then(Commands.literal("stagger").executes(HD2EnemyCommand::stagger))
                .then(Commands.literal("enrage").executes(HD2EnemyCommand::enrage))
                .then(Commands.literal("crawl").executes(HD2EnemyCommand::crawl))
                .then(Commands.literal("gib").executes(HD2EnemyCommand::gib))
                .then(Commands.literal("hit")
                        .then(Commands.argument("part", StringArgumentType.word())
                                .suggests(HD2EnemyCommand::suggestParts)
                                .then(Commands.argument("damage",
                                                FloatArgumentType.floatArg(0.1f, 100000f))
                                        .executes(HD2EnemyCommand::syntheticHit))))
                .then(Commands.literal("gunhit")
                        .then(Commands.argument("gun", StringArgumentType.word())
                                .suggests((context, builder) -> {
                                    com.myhd2.hd2weapons.data.HD2WeaponRegistry.all().forEach(
                                            d -> builder.suggest(d.gunId().getPath()));
                                    return builder.buildFuture();
                                })
                                .then(Commands.argument("part", StringArgumentType.word())
                                        .suggests(HD2EnemyCommand::suggestParts)
                                        .executes(HD2EnemyCommand::gunHit))))
                .then(Commands.literal("surface")
                        .executes(HD2EnemyCommand::surfaceStatus)
                        // Section 198: force the three transitions, so a failure can be
                        // pinned to acquire, movement or detach instead of guessed at.
                        .then(Commands.literal("attach").executes(HD2EnemyCommand::surfaceAttach))
                        .then(Commands.literal("detach").executes(HD2EnemyCommand::surfaceDetach))
                        .then(Commands.literal("eject").executes(HD2EnemyCommand::surfaceEject))
                        // Live per-tick readout, because every failure so far has been in a
                        // TRANSITION (approach / reject / attach / drop) and a one-shot
                        // snapshot cannot see those.
                        .then(Commands.literal("debug").executes(HD2EnemyCommand::surfaceDebug))
                        // Section 106/197: fire the shake without waiting out the cooldown.
                        .then(Commands.literal("shake").executes(HD2EnemyCommand::surfaceShake)))
                .then(Commands.literal("parts").executes(HD2EnemyCommand::partsStatus))
                .then(Commands.literal("reload").executes(HD2EnemyCommand::reload))
                .then(Commands.literal("composition")
                        .then(Commands.argument("difficulty",
                                        com.mojang.brigadier.arguments.IntegerArgumentType
                                                .integer(1, 10))
                                .then(Commands.argument("encounter", StringArgumentType.word())
                                        .then(Commands.argument("budget",
                                                        com.mojang.brigadier.arguments.IntegerArgumentType
                                                                .integer(0, 100_000))
                                                .then(Commands.argument("seed",
                                                                LongArgumentType.longArg())
                                                        .executes(HD2EnemyCommand::compositionPreview))))))
                // 0005H section 197: the charge state machine is the one part of a heavy
                // unit that cannot be judged from a log line, so it gets a way to read its
                // state and a way to force it.
                .then(Commands.literal("charge")
                        .executes(HD2EnemyCommand::chargeInfo)
                        .then(Commands.literal("force").executes(HD2EnemyCommand::chargeForce)))
                .then(Commands.literal("bileforce").executes(HD2EnemyCommand::bileForce))
                .then(Commands.literal("biledebug").executes(HD2EnemyCommand::bileDebug))
                .then(Commands.literal("bile")
                        .executes(HD2EnemyCommand::bileDebug)
                        .then(Commands.literal("force").executes(HD2EnemyCommand::bileForce))
                        .then(Commands.literal("status").executes(HD2EnemyCommand::bileDebug)))
                .then(Commands.literal("stick").executes(HD2EnemyCommand::giveDebugStick))
                .then(Commands.literal("debugstick").executes(HD2EnemyCommand::giveDebugStick))
                .then(Commands.literal("scale")
                        .executes(HD2EnemyCommand::scaleGet)
                        .then(Commands.literal("get").executes(HD2EnemyCommand::scaleGet))
                        .then(Commands.literal("list").executes(HD2EnemyCommand::scaleList))
                        .then(Commands.literal("clear")
                                .executes(context -> scaleClear(context, null))
                                .then(Commands.argument("species", StringArgumentType.word())
                                        .executes(context -> scaleClear(context,
                                                StringArgumentType.getString(context, "species")))))
                        .then(Commands.argument("value", FloatArgumentType.floatArg(0.05f, 20.0f))
                                .executes(context -> scaleSet(context,
                                        FloatArgumentType.getFloat(context, "value"), null))
                                .then(Commands.argument("species", StringArgumentType.word())
                                        .executes(context -> scaleSet(context,
                                                FloatArgumentType.getFloat(context, "value"),
                                                StringArgumentType.getString(context, "species"))))))
                // 2026-09-29: 泰坦走路时脚滑约 7 倍 —— 身体实际只走 0.38 格/秒，
                // 而 walk 片段的脚锁推导要求 ~2.8 格/秒。改 `HD2Entities` 里的
                // MOVEMENT_SPEED 要重新构建 + 重启，一轮几分钟；这个命令让"找到那个值"
                // 变成 10 秒的事：改一档、走两步、看它实际挪了多少格。
                // （2026-10-01 -2 清掉了当时的 `[LOCO-a4f2]` 临时仪表。）
                //
                // **只改当前实体，不落盘** —— 定下来的值要手写回 HD2Entities 才算数。
                .then(Commands.literal("speed")
                        .then(Commands.argument("value", FloatArgumentType.floatArg(0.01f, 3.0f))
                                .executes(HD2EnemyCommand::speedSet)))
                .then(Commands.literal("stats").executes(HD2EnemyCommand::stats))                .then(Commands.literal("spawnmix")
                        .executes(HD2EnemyCommand::defaultGroupSpawnMix)
                        .then(Commands.argument("plan", StringArgumentType.greedyString())
                                .executes(context -> groupSpawnMix(context,
                                        StringArgumentType.getString(context, "plan")))))
                .then(Commands.literal("group")
                        .then(Commands.literal("spawn")
                                .then(Commands.argument("species", StringArgumentType.word())
                                        .suggests(HD2EnemyCommand::suggestSpecies)
                                        .executes(context -> groupSpawn(context, -1))
                                        .then(Commands.argument("count",
                                                        com.mojang.brigadier.arguments.IntegerArgumentType
                                                                .integer(1, 20))
                                                .executes(context -> groupSpawn(context,
                                                        com.mojang.brigadier.arguments.IntegerArgumentType
                                                                .getInteger(context, "count"))))))
                        .then(Commands.literal("spawnmix")
                                .executes(HD2EnemyCommand::defaultGroupSpawnMix)
                                .then(Commands.argument("plan",
                                                StringArgumentType.greedyString())
                                        .executes(context -> groupSpawnMix(context,
                                                StringArgumentType.getString(context, "plan")))))
                        .then(Commands.literal("list").executes(HD2EnemyCommand::groupList))
                        .then(Commands.literal("info")
                                .then(Commands.argument("id", StringArgumentType.word())
                                        .executes(HD2EnemyCommand::groupInfo)))
                        .then(Commands.literal("alert")
                                .then(Commands.argument("id", StringArgumentType.word())
                                        .executes(HD2EnemyCommand::groupAlert))))
                .then(Commands.literal("breach").executes(HD2EnemyCommand::breach))
                // the automatic encounter director's debug surface. "spawn" goes
                // through the SAME planner and the SAME accounting as a patrol or a breach, so a
                // debug run is evidence about the production path rather than about a parallel
                // one. Difficulty and seed are overridable here and nowhere else (section 17).
                .then(encounterCommand())
                // Task section 117 spells this as "/hd2enemy director status".
                // A bare "/hd2enemy director" is kept as an alias so muscle memory
                // from earlier sessions still works.
                .then(Commands.literal("director")
                        .executes(HD2EnemyCommand::directorStatus)
                        .then(Commands.literal("status")
                                .executes(HD2EnemyCommand::directorStatus))));
    }

    /**
     * The {@code encounter} subtree, built in one place.
     *
     * <p>Written as nested builders rather than a single literal chain because the four-deep
     * argument nest is where a missing parenthesis hides - and a Brigadier tree that fails to
     * compile says nothing about which command was malformed.
     */
    private static com.mojang.brigadier.builder.LiteralArgumentBuilder<CommandSourceStack>
            encounterCommand() {
        var withSeed = Commands.argument("seed", LongArgumentType.longArg())
                .executes(context -> encounterSpawn(context,
                        com.mojang.brigadier.arguments.IntegerArgumentType
                                .getInteger(context, "difficulty"),
                        com.mojang.brigadier.arguments.IntegerArgumentType
                                .getInteger(context, "budget"),
                        LongArgumentType.getLong(context, "seed")));
        var withBudget = Commands.argument("budget",
                        com.mojang.brigadier.arguments.IntegerArgumentType.integer(0, 100_000))
                .executes(context -> encounterSpawn(context,
                        com.mojang.brigadier.arguments.IntegerArgumentType
                                .getInteger(context, "difficulty"),
                        com.mojang.brigadier.arguments.IntegerArgumentType
                                .getInteger(context, "budget"),
                        Long.MIN_VALUE))
                .then(withSeed);
        var withDifficulty = Commands.argument("difficulty",
                        com.mojang.brigadier.arguments.IntegerArgumentType.integer(1, 10))
                .executes(context -> encounterSpawn(context,
                        com.mojang.brigadier.arguments.IntegerArgumentType
                                .getInteger(context, "difficulty"),
                        -1, Long.MIN_VALUE))
                .then(withBudget);
        var withType = Commands.argument("type", StringArgumentType.word())
                .suggests(HD2EnemyCommand::suggestEncounterTypes)
                .executes(context -> encounterSpawn(context, -1, -1, Long.MIN_VALUE))
                .then(withDifficulty);
        return Commands.literal("encounter")
                .executes(HD2EnemyCommand::encounterStatus)
                .then(Commands.literal("status").executes(HD2EnemyCommand::encounterStatus))
                .then(Commands.literal("spawn").then(withType));
    }

    // ------------------------------------------------------------------ suggestions

    private static java.util.concurrent.CompletableFuture<com.mojang.brigadier.suggestion
            .Suggestions> suggestSpecies(
            CommandContext<CommandSourceStack> context,
            com.mojang.brigadier.suggestion.SuggestionsBuilder builder) {
        for (ResourceLocation id : TerminidSpeciesRegistry.speciesIds()) {
            builder.suggest(id.getPath());
        }
        return builder.buildFuture();
    }

    /**
     * Suggests the part ids of whatever species the nearest Terminid belongs to.
     * <p>
     * Falls back to the union of every loaded definition, so the suggestion list is still
     * useful when nothing is spawned - and accepts a bare id as well as the pre-refactor
     * upper-case enum name, which the resolver lowercases.
     */
    private static java.util.concurrent.CompletableFuture<com.mojang.brigadier.suggestion
            .Suggestions> suggestParts(
            CommandContext<CommandSourceStack> context,
            com.mojang.brigadier.suggestion.SuggestionsBuilder builder) {
        List<TerminidEntity> list = nearby(context.getSource());
        if (!list.isEmpty()) {
            for (TerminidPartDefinition part : list.get(0).definition().parts()) {
                builder.suggest(part.id());
            }
        } else {
            for (TerminidDefinition def : TerminidDefinitionRegistry.all()) {
                for (TerminidPartDefinition part : def.parts()) {
                    builder.suggest(part.id());
                }
            }
        }
        return builder.buildFuture();
    }

    // ------------------------------------------------------------------ species catalogue

    private static int types(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        List<ResourceLocation> registered = TerminidSpeciesRegistry.speciesIds();
        source.sendSuccess(() -> Component.literal(
                "[HD2Enemies] " + registered.size() + " registered species, "
                        + TerminidDefinitionRegistry.size() + " definition(s) loaded"), false);
        for (ResourceLocation id : registered) {
            TerminidDefinition def = TerminidDefinitionRegistry.get(id);
            source.sendSuccess(() -> Component.literal(def == null
                    ? "  " + id + "  [NO DEFINITION - no JSON found]"
                    : String.format("  %-24s %-18s parts=%-3d maxHealth=%-6s source=%s",
                    id, def.displayName(), def.partCount(),
                    def.settings().overridesMaxHealth()
                            ? String.format("%.0f", def.settings().maxHealth()) : "attr",
                    def.source())), false);
        }
        for (TerminidDefinition def : TerminidDefinitionRegistry.all()) {
            if (!TerminidSpeciesRegistry.exists(def.speciesId())) {
                source.sendSuccess(() -> Component.literal(
                        "  " + def.speciesId() + "  [DEFINITION WITHOUT ENTITY TYPE]"), false);
            }
        }
        return 1;
    }

    // ------------------------------------------------------------------ summon

    private static int summon(CommandContext<CommandSourceStack> context, int count) {
        CommandSourceStack source = context.getSource();
        ResourceLocation speciesId = speciesIdOf(context);
        if (speciesId == null) {
            return 0;
        }
        ServerLevel level = source.getLevel();
        Vec3 pos = source.getPosition();
        int made = 0;
        for (int i = 0; i < count; i++) {
            TerminidEntity spawned = TerminidSpeciesRegistry.spawn(level, speciesId, pos,
                    source.getEntity() == null ? 0.0F : source.getEntity().getYRot(),
                    net.minecraft.world.entity.MobSpawnType.COMMAND);
            if (spawned == null) {
                break;
            }
            made++;
        }
        final int madeFinal = made;
        if (made == 0) {
            source.sendFailure(Component.literal(
                    "[HD2Enemies] could not spawn " + speciesId
                            + " (unknown species, or the spawn was refused)"));
            return 0;
        }
        source.sendSuccess(() -> Component.literal(
                "[HD2Enemies] summoned " + madeFinal + " " + speciesId.getPath()), true);
        return made;
    }

    /** Resolves the {@code species} argument, reporting a useful error when it is unknown. */
    private static ResourceLocation speciesIdOf(CommandContext<CommandSourceStack> context) {
        String raw = StringArgumentType.getString(context, "species");
        ResourceLocation id = raw.contains(":")
                ? ResourceLocation.tryParse(raw)
                : ResourceLocation.fromNamespaceAndPath(HD2Enemies.MOD_ID, raw);
        if (id == null || !TerminidSpeciesRegistry.exists(id)) {
            context.getSource().sendFailure(Component.literal(
                    "[HD2Enemies] unknown species '" + raw + "' (try /hd2enemy types)"));
            return null;
        }
        return id;
    }

    // ------------------------------------------------------------------ debug

    /**
     * 开关远距离命中诊断（{@code /hd2enemy gundebug}）。
     * <p>
     * 打开后每枪写一条 {@code [GUNDBG]} 日志到服务器后台，写明：解析到哪个部位、
     * 有没有落进命中体积、偏差多少、射击距离、以及是否被 {@code MISS_TOLERANCE} 取消。
     * 报告是「离远了」才出现的，所以距离一定要打出来 —— 不然没法判断是不是距离相关。
     */
    private static int gunDebug(CommandContext<CommandSourceStack> context) {
        boolean on = com.myhd2.hd2enemies.combat.TerminidGunDamageHandler.toggleHitDebug();
        context.getSource().sendSuccess(() -> Component.literal(
                "[HD2Enemies] 命中诊断 " + (on ? "开" : "关")
                        + (on ? " —— 每枪会往服务器后台写一条 [GUNDBG]" : "")), true);
        return 1;
    }

    private static int debug(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        List<TerminidEntity> list = nearby(source);
        source.sendSuccess(() -> Component.literal(
                "[HD2Enemies] v" + HD2Enemies.version()
                        + " species=" + TerminidSpeciesRegistry.speciesIds().size()
                        + " definitions=" + TerminidDefinitionRegistry.size()
                        + " | terminids in 32 blocks: " + list.size()), false);

        int shown = 0;
        for (TerminidEntity entity : list) {
            if (shown++ >= 3) {
                break;
            }
            String id = entity.debugName();
            source.sendSuccess(() -> Component.literal(String.format(
                    "  [%s] %s hp=%.1f/%.0f dying=%s gibbed=%s staggered=%s pos=(%.0f, %.0f, %.0f)",
                    id, entity.speciesId().getPath(), entity.getHealth(), entity.getMaxHealth(),
                    entity.isDying(), entity.isGibbed(), entity.isStaggered(),
                    entity.getX(), entity.getY(), entity.getZ())), false);

            StringBuilder parts = new StringBuilder();
            for (TerminidPartDefinition part : entity.definition().parts()) {
                parts.append(String.format("%s %.0f/%.0f%s  ", part.id(),
                        entity.partHp(part.id()), part.partHp(),
                        entity.isPartBroken(part) ? "!" : ""));
            }
            source.sendSuccess(() -> Component.literal("    " + parts), false);
            var speedAttr = entity.getAttribute(
                    net.minecraft.world.entity.ai.attributes.Attributes.MOVEMENT_SPEED);
            source.sendSuccess(() -> Component.literal(String.format(
                    "    brokenMovementLimbs=%d moveMul=%.2f speed=%.3f",
                    entity.brokenCountWithTag("movement_limb"),
                    entity.movementMultiplier("movement_limb"),
                    speedAttr == null ? -1.0D : speedAttr.getValue())), false);
            if (entity instanceof com.myhd2.hd2enemies.entity.terminid.BileTitanEntity titan) {
                source.sendSuccess(() -> Component.literal("    terrain=" + titan.terrainNavigationStatus()
                        + " navigationDone=" + titan.getNavigation().isDone()), false);
            }
        }
        return 1;
    }

    // ------------------------------------------------------------------ anim

    private static int anim(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        String name = StringArgumentType.getString(context, "name");
        List<TerminidEntity> list = nearby(source);
        if (list.isEmpty()) {
            source.sendFailure(Component.literal("[HD2Enemies] no Terminid within 32 blocks"));
            return 0;
        }
        TerminidEntity entity = list.get(0);
        // Forcing now goes through the base class, so every species can honour it. It used
        // to be a Warrior-only feature, which made the imported HD2 clips unbrowsable on
        // the two species whose hashes were actually worth browsing.
        if (name.equalsIgnoreCase("clear")) {
            entity.forceClip("");
            source.sendSuccess(() -> Component.literal(
                    "[HD2Enemies] cleared forced clip on " + entity.speciesId().getPath()), true);
            return 1;
        }
        // "0xabc..." is what the imported HD2 clips are called; a bare word still works for
        // the hand-authored ones. Both end up as the same animation key.
        String key = name.startsWith("0x") || name.contains("/")
                ? "animation." + entity.speciesId().getPath() + "." + name
                : name.startsWith("animation.") ? name
                : "animation." + entity.speciesId().getPath() + "." + name;
        entity.forceClip(key);
        source.sendSuccess(() -> Component.literal(
                "[HD2Enemies] forcing '" + key + "' on " + entity.speciesId().getPath()
                        + " - /hd2enemy anim clear to stop"), true);
        return 1;
    }

    /**
     * Step to the next / previous clip of whichever species is nearest.
     * <p>
     * The clip list is read off the server's resource manager instead of being kept in code.
     * The animation file IS the list, so a re-import cannot leave this command pointing at
     * clips that no longer exist - and the Warrior's 226 keys are mostly 18-character
     * hashes, which is exactly why they stayed unlabelled: nobody wants to type them.
     */
    private static int animStep(CommandContext<CommandSourceStack> context, int delta) {
        CommandSourceStack source = context.getSource();
        List<TerminidEntity> list = nearby(source);
        if (list.isEmpty()) {
            source.sendFailure(Component.literal("[HD2Enemies] no Terminid within 32 blocks"));
            return 0;
        }
        TerminidEntity entity = list.get(0);
        String species = entity.speciesId().getPath();
        List<String> keys = animationKeys(source, species);
        if (keys.isEmpty()) {
            source.sendFailure(Component.literal(
                    "[HD2Enemies] no animation file found for " + species));
            return 0;
        }
        int n = keys.size();
        int i = keys.indexOf(entity.debugClip());
        // Wraps both ways, and an unforced entity (i == -1) starts at the top.
        int next = i < 0 ? 0 : Math.floorMod(i + delta, n);
        String key = keys.get(next);
        entity.forceClip(key);
        source.sendSuccess(() -> Component.literal(
                "[HD2Enemies] " + (next + 1) + "/" + n + "  " + key), false);
        return 1;
    }

    /** Sorted animation keys declared by a species' file; empty when it cannot be read. */
    private static List<String> animationKeys(CommandSourceStack source, String species) {
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath(
                HD2Enemies.MOD_ID, "animations/" + species + ".animation.json");
        String jarPath = "/assets/" + id.getNamespace() + "/" + id.getPath();
        // ⚠️ **不能只走服务端的 ResourceManager。**
        //
        // 原来这里用 `source.getServer().getResourceManager().getResource(id)`，实测
        // （2026-09-29）在 **destroyer（Youer = NeoForge + Paper 混合）** 上返回
        // `Optional.empty()`，报 `NoSuchElementException: No value present`。
        // 而那个 jar 里**明明有**这个文件（三个部署端逐一开包确认过，
        // `assets/hd2enemies/animations/bile_titan.animation.json` 10.29 MB，三端一致）。
        // ⇒ **服务端的资源管理器没有把 mod 的 `assets/` 暴露出来**（混合端的典型症状）。
        //
        // 所以改成**先走自己的类加载器**（读 jar 内路径，不经过任何资源包），
        // 读不到再退回 ResourceManager。这样即使服务端不暴露 assets，命令也能用 ——
        // 而这条命令是我们唯一的动画诊断入口，它哑了就没法查。
        try (var in = openAnimation(source, id, jarPath)) {
            var root = JsonParser.parseString(
                    new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
            List<String> keys = new ArrayList<>(root.getAsJsonObject("animations").keySet());
            Collections.sort(keys);
            return keys;
        } catch (Exception e) {
            HD2Enemies.logger().warn(
                    "[HD2Enemies] animlist: cannot read {} (jar:{}) - {}: {}",
                    id, jarPath, e.getClass().getSimpleName(), e.getMessage());
            return List.of();
        }
    }

    /** Jar-internal first, ResourceManager second. Never returns null. */
    private static java.io.InputStream openAnimation(
            CommandSourceStack source, ResourceLocation id, String jarPath) throws Exception {
        var own = HD2Enemies.class.getResourceAsStream(jarPath);
        if (own != null) {
            return own;
        }
        return source.getServer().getResourceManager()
                .getResource(id).orElseThrow().open();
    }

    private static int animList(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        List<TerminidEntity> list = nearby(source);
        String species = list.isEmpty() ? null : list.get(0).speciesId().getPath();
        if (species == null) {
            source.sendFailure(Component.literal("[HD2Enemies] no Terminid within 32 blocks"));
            return 0;
        }
        // This used to print a hand-kept list of five names, which stopped being true the
        // moment the HD2 clips were imported - 226 of them, mostly unnamed. Print the count
        // and the way to walk them instead of a list that can go stale.
        List<String> keys = animationKeys(source, species);
        source.sendSuccess(() -> Component.literal(
                "[HD2Enemies] " + species + ": " + keys.size() + " clips. "
                        + "Walk them with /hd2enemy animnext (animprev to go back), "
                        + "anim clear to stop."), false);
        return 1;
    }

    // ------------------------------------------------------------------ part poking

    private static int armorState(CommandContext<CommandSourceStack> context, int zone) {
        CommandSourceStack source = context.getSource();
        TerminidEntity entity = nearestOrFail(source);
        if (entity == null) return 0;
        if (zone >= 0 && !entity.debugPlate(zone, IntegerArgumentType.getInteger(context, "tier"))) {
            source.sendFailure(Component.literal("[HD2Enemies] no such plate on " + entity.speciesId()));
            return 0;
        }
        long mask = entity.visualMask();
        StringBuilder result = new StringBuilder("[HD2Enemies] armor species=").append(entity.speciesId())
                .append(" id=").append(entity.getId()).append(" uuid=").append(shortUuid(entity.getUUID()))
                .append(" brokenMask=0x").append(Long.toHexString(entity.brokenMask()))
                .append(" visualMask=0x").append(Long.toHexString(mask));
        if (entity instanceof BileTitanEntity titan) {
            result.append(" torsoDamage=").append(titan.torsoDamage()).append('/').append(TitanTorsoWound.THRESHOLD);
        }
        for (int i = 0; i < CarapaceState.SLOTS; i++) {
            if (!entity.definition().visuals().supports(i)) continue;
            result.append(' ').append(CarapaceState.id(i)).append('=')
                    .append(CarapaceState.tier((byte) (mask >>> 56), i));
        }
        source.sendSuccess(() -> Component.literal(result.toString()), false);
        return 1;
    }

    /**
     * Subtracts HP from one part, bypassing the damage pipeline.
     * <p>
     * Kept because it is the only way to arrange a specific part state on demand, but it is
     * <b>not</b> a damage test: it skips penetration, the durable blend, the rounding,
     * "% to Main" and the overkill burst. Use {@code /hd2enemy hit} for that.
     */
    /** {@code /hd2enemy part break|reset <part>} - 0005H section 250. */
    private static int partState(CommandContext<CommandSourceStack> context, boolean breakIt) {
        CommandSourceStack source = context.getSource();
        TerminidEntity entity = nearestOrFail(source);
        if (entity == null) {
            return 0;
        }
        TerminidPartDefinition part = resolvePart(source, entity, context, "part");
        if (part == null) {
            return 0;
        }
        if (breakIt) {
            boolean did = entity.debugBreakPart(part);
            source.sendSuccess(() -> Component.literal(String.format(
                    "[HD2Enemies] %s %s (visual should now be the destroyed variant)",
                    part.id(), did ? "BROKEN" : "was already broken")), true);
        } else {
            entity.debugResetPart(part);
            source.sendSuccess(() -> Component.literal(String.format(
                    "[HD2Enemies] %s RESET to %.0f HP (visual should be intact again)",
                    part.id(), part.partHp())), true);
        }
        return 1;
    }

    private static int damagePart(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        List<TerminidEntity> list = nearby(source);
        if (list.isEmpty()) {
            source.sendFailure(Component.literal("[HD2Enemies] no Terminid within 32 blocks"));
            return 0;
        }
        TerminidEntity entity = list.get(0);
        TerminidPartDefinition part = resolvePart(source, entity, context, "part");
        if (part == null) {
            return 0;
        }
        float amount = FloatArgumentType.getFloat(context, "damage");
        java.util.List<TerminidPartDefinition> broke = entity.partState().damage(part, amount);
        for (TerminidPartDefinition brokenPart : broke) {
            // Route through the base so the synced mask, the onDestroyed effect and any
            // species reaction all happen exactly as they would from a real hit.
            entity.onPartBroken(brokenPart);
        }
        source.sendSuccess(() -> Component.literal(String.format(
                "[HD2Enemies] %s took %.1f -> partHp %.0f%s",
                part.id(), amount, entity.partHp(part.id()),
                broke.isEmpty() ? "" : "  BROKEN x" + broke.size())), true);
        return 1;
    }

    // ------------------------------------------------------------------ reactions

    private static int stagger(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        TerminidEntity entity = nearestOrFail(source);
        if (entity == null) {
            return 0;
        }
        boolean started = entity.tryStagger();
        source.sendSuccess(() -> Component.literal(started
                ? "[HD2Enemies] staggered " + entity.debugName()
                : "[HD2Enemies] stagger refused (already staggered, dying, or immune)"), true);
        return started ? 1 : 0;
    }

    private static int enrage(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        TerminidEntity entity = nearestOrFail(source);
        if (entity == null) {
            return 0;
        }
        if (!(entity instanceof com.myhd2.hd2enemies.entity.terminid.WarriorEntity warrior)) {
            source.sendFailure(Component.literal(
                    "[HD2Enemies] enrage is a Warrior trait; "
                            + entity.speciesId().getPath() + " has no frenzy"));
            return 0;
        }
        boolean started = warrior.forceEnrage();
        source.sendSuccess(() -> Component.literal(started
                ? "[HD2Enemies] enraged " + warrior.debugName()
                : "[HD2Enemies] enrage refused (already enraged or dying)"), true);
        return started ? 1 : 0;
    }

    /**
     * Breaks every part tagged {@code movement_limb}, so the crawl locomotion can be
     * inspected immediately.
     * <p>
     * Tag-driven rather than "the four legs": a creature with six legs, or with wings
     * instead of legs, gets the right answer without editing this command.
     */
    private static int crawl(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        TerminidEntity entity = nearestOrFail(source);
        if (entity == null) {
            return 0;
        }
        int broke = 0;
        for (TerminidPartDefinition part : entity.definition().parts()) {
            if (!part.hasTag("movement_limb")) {
                continue;
            }
            // markBroken 是血池级的：分组的腿一次带走整条腿的几个部位，所以这里要遍历结果。
            for (TerminidPartDefinition brokenPart : entity.partState().markBroken(part)) {
                entity.onPartBroken(brokenPart);
                broke++;
            }
        }
        final int n = broke;
        source.sendSuccess(() -> Component.literal(String.format(
                "[HD2Enemies] broke %d movement limb(s) on %s - it should crawl now",
                n, entity.debugName())), true);
        return 1;
    }

    /** Force the overkill burst, regardless of the creature's health. */
    private static int gib(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        TerminidEntity entity = nearestOrFail(source);
        if (entity == null) {
            return 0;
        }
        entity.markGibbed();
        entity.spawnGibEffects(null, entity.getMaxHealth() * 2.0F);
        entity.applyMainHealthDamage(entity.getMaxHealth() * 2.0F);
        source.sendSuccess(() -> Component.literal(String.format(
                "[HD2Enemies] burst forced on %s - it should leave gore and NO corpse",
                entity.debugName())), true);
        return 1;
    }

    // ------------------------------------------------------------------ damage tests

    /**
     * Runs one hit through the real damage pipeline.
     * <p>
     * {@code /hd2enemy part} only subtracts from a part's HP, so it never touched the
     * penetration band, the durable blend, the rounding or the overkill burst - which is
     * exactly why the burst went unverified for several versions. This goes through
     * {@link TerminidDamagePipeline} instead. Penetration is 10 so the hit always penetrates;
     * use {@code gunhit} to test ricochets.
     */
    private static int syntheticHit(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        TerminidEntity entity = nearestOrFail(source);
        if (entity == null) {
            return 0;
        }
        TerminidPartDefinition part = resolvePart(source, entity, context, "part");
        if (part == null) {
            return 0;
        }
        float amount = FloatArgumentType.getFloat(context, "damage");
        float toMain = amount * part.toMain();

        source.sendSuccess(() -> Component.literal(String.format(
                "[HD2Enemies] hit %s for %.1f (std=dur, pen=10) - toMain %.1f, "
                        + "threshold %.1f, will burst=%s",
                part.id(), amount, toMain, entity.gibThreshold(), entity.shouldGib(toMain))),
                false);

        TerminidDamagePipeline.HitResult result = TerminidDamagePipeline.apply(entity, part,
                TerminidDamageContext.debug(amount, amount, 10, "cmd hit"));
        source.sendSuccess(() -> Component.literal(String.format(
                "[HD2Enemies] -> dealt %.1f | mainHp %.0f/%.0f | partHp %.0f | gibbed=%s",
                result.dealt(), entity.getHealth(), entity.getMaxHealth(),
                entity.partHp(part.id()), entity.isGibbed())), true);
        return 1;
    }

    /**
     * Answers "what would gun X do to part Y" without firing a shot.
     * <p>
     * Resolves exactly what the real hit path resolves - the weapon's HD2 numbers, the
     * shooter's ammo mode (APHE / FLAK) and the part's armour - then reports the outcome and
     * applies it. Built because "I hit it for 600 and it did not die" is almost always a limb
     * hit: claws and legs only carry 40% of their damage into the pool that decides life and
     * death.
     */
    private static int gunHit(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        TerminidEntity entity = nearestOrFail(source);
        if (entity == null) {
            return 0;
        }
        TerminidPartDefinition part = resolvePart(source, entity, context, "part");
        if (part == null) {
            return 0;
        }

        String gunRaw = StringArgumentType.getString(context, "gun");
        ResourceLocation gunId = gunRaw.contains(":")
                ? ResourceLocation.tryParse(gunRaw)
                : ResourceLocation.fromNamespaceAndPath("zeta", gunRaw);
        com.myhd2.hd2weapons.data.HD2WeaponDefinition def = gunId == null ? null
                : com.myhd2.hd2weapons.data.HD2WeaponRegistry.get(gunId).orElse(null);
        if (def == null) {
            source.sendFailure(Component.literal(
                    "[HD2Enemies] unknown gun: " + gunRaw + " (try /hd2weapon list)"));
            return 0;
        }
        if (!def.overridesStandardDamage()) {
            source.sendFailure(Component.literal(
                    "[HD2Enemies] " + def.label() + " has no HD2 standard damage - it keeps "
                            + "TaCZ's own value, which cannot be simulated here"));
            return 0;
        }

        java.util.UUID shooterId = source.getEntity() instanceof net.minecraft.server.level
                .ServerPlayer sp ? sp.getUUID() : null;
        int pen = com.myhd2.hd2weapons.data.HD2WeaponRegistry
                .effectivePenetration(gunId, shooterId);
        float durable = com.myhd2.hd2weapons.data.HD2WeaponRegistry
                .effectiveDurableDamage(gunId, shooterId);
        float standard = def.standardDamage();

        int armor = TerminidDamagePipeline.effectiveArmor(entity, part);
        float penMul = TerminidDamagePipeline.penetrationMultiplier(pen, armor);
        float blend = standard * (1.0F - part.durability()) + durable * part.durability();
        if (blend >= 1.0F) {
            blend = (float) Math.floor(blend);
        }
        float projected = blend * penMul * part.damageMultiplier();
        float projectedToMain = projected * part.toMain();

        String ammoMode = source.getEntity() instanceof net.minecraft.server.level.ServerPlayer sp2
                ? " (" + com.myhd2.hd2weapons.ammo.AmmoModeState.get(sp2.getUUID()) + ")" : "";
        source.sendSuccess(() -> Component.literal(String.format(
                "[HD2Enemies] %s -> %s%s | PEN %d vs AV %d = %.0f%% | std %.0f dur %.0f "
                        + "-> %.1f | toMain %.0f%% = %.1f | partHp %.0f, main %.0f/%.0f | burst=%s",
                def.label(), part.id(), ammoMode, pen, armor, penMul * 100.0F, standard, durable,
                projected, part.toMain() * 100.0F, projectedToMain,
                entity.partHp(part.id()), entity.getHealth(), entity.getMaxHealth(),
                entity.shouldGib(projectedToMain))), false);

        TerminidDamagePipeline.HitResult result = TerminidDamagePipeline.apply(entity, part,
                new TerminidDamageContext(null, gunId, standard, durable, pen,
                        TerminidDamageContext.Kind.DEBUG, null, null,
                        TerminidDamageContext.Precision.NONE, "gunhit " + gunId.getPath()));
        source.sendSuccess(() -> Component.literal(String.format(
                "[HD2Enemies] -> dealt %.1f | partHp %.0f | main %.0f/%.0f | gibbed=%s",
                result.dealt(), entity.partHp(part.id()), entity.getHealth(),
                entity.getMaxHealth(), entity.isGibbed())), true);
        return 1;
    }

    // ------------------------------------------------------------------ balance

    /**
     * Re-reads {@code config/hd2enemies/enemies/*.json} - every species, not just one.
     * <p>
     * Part armour, durability, toMain and hit volumes take effect on the next hit. Max health
     * is applied when an entity first builds its part state, so an already-spawned creature
     * keeps the pool it spawned with; that is a known limitation, not an oversight.
     */
    /**
     * {@code /hd2enemy parts} - 0005H section 29.
     * <p>
     * The only way to see whether multipart actually took effect: if the parts exist, the
     * engine is raycasting against them and the empty corners of the big box no longer take
     * damage. If the count is 0 the species has {@code global.multipart} off.
     */
    private static int partsStatus(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        TerminidEntity entity = nearestOrFail(source);
        if (entity == null) {
            return 0;
        }
        var settings = entity.definition().settings();
        var parts = entity.getParts();
        source.sendSuccess(() -> Component.literal(String.format(
                "[HD2Enemies] %s: multipart=%s, %d part entity(ies), %d definition part(s)",
                entity.speciesId(), entity.isMultipartEntity(), parts.length,
                entity.definition().parts().size())), false);
        // Bleed state, because it is invisible in game until the creature drops - there is no
        // health bar for a second pool, so without this the only evidence it works is that the
        // creature dies 10 seconds after a leg comes off.
        source.sendSuccess(() -> Component.literal(String.format(
                "  bleed: %s   (%.0f / %.0f HP, %.0f /s, pool configured=%s)",
                entity.isBleeding() ? "§cBLEEDING" : "not bleeding",
                entity.bleedRemaining(), settings.bleedPool(), settings.bleedPerSecond(),
                settings.canBleed())), false);
        if (parts.length == 0) {
            source.sendSuccess(() -> Component.literal(
                    "  §7 nothing to test - this species has global.multipart off or no parts"),
                    false);
            return 1;
        }
        int shown = 0;
        for (var p : parts) {
            if (!(p instanceof com.myhd2.hd2enemies.entity.TerminidPartEntity tp)) {
                continue;
            }
            if (shown++ >= 8) {
                source.sendSuccess(() -> Component.literal(
                        "  ... (output truncated)"), false);
                break;
            }
            var box = tp.getBoundingBox();
            source.sendSuccess(() -> Component.literal(String.format(
                    "  %-14s box %.2f x %.2f x %.2f at (%.1f, %.1f, %.1f)",
                    tp.part().id(), box.getXsize(), box.getYsize(), box.getZsize(),
                    box.getCenter().x, box.getCenter().y, box.getCenter().z)), false);
        }
        return 1;
    }

    private static int reload(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        int n = TerminidDefinitionRegistry.reloadOverlay();
        if (n < 0) {
            source.sendFailure(Component.literal(
                    "[HD2Enemies] reload rejected; previous definitions and composition "
                            + "snapshot retained. Check spawn fields and composition profiles."));
            return 0;
        }
        source.sendSuccess(() -> Component.literal(String.format(
                "[HD2Enemies] reloaded %d overlay definition(s) from %s (%d species loaded); "
                        + "composition snapshot refreshed",
                n, TerminidDefinitionRegistry.CONFIG_DIR, TerminidDefinitionRegistry.size())), true);
        return n;
    }

    // ------------------------------------------------------------------ surface (0005H §127)

    private static com.myhd2.hd2enemies.entity.terminid.BehemothChargerEntity carrierOrFail(
            CommandSourceStack source) {
        TerminidEntity entity = nearestOrFail(source);
        if (entity == null) {
            return null;
        }
        if (!(entity instanceof com.myhd2.hd2enemies.entity.terminid.BehemothChargerEntity c)) {
            source.sendFailure(Component.literal(
                    "[HD2Enemies] the nearest Terminid is a " + entity.speciesId()
                            + " - only behemoth_charger carries a ride surface"));
            return null;
        }
        return c;
    }

    private static int surfaceStatus(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        var c = carrierOrFail(source);
        if (c == null) {
            return 0;
        }
        var s = c.rideableSurface();
        long now = source.getLevel().getGameTime();
        com.myhd2.hd2enemies.surface.RideableSurfaceComponent.pruneInactive(now);
        source.sendSuccess(() -> Component.literal(String.format(
                "[HD2Enemies] surface on carrier #%d: %d patch(es), %d supported, %d candidate "
                        + "query hit(s), %d narrow check(s), activeCarriers=%d",
                c.getId(), s.patches().size(), s.supportedCount(),
                s.candidateQueries(), s.narrowChecks(),
                com.myhd2.hd2enemies.surface.RideableSurfaceComponent.activeCarriers(now))),
                false);
        source.sendSuccess(() -> Component.literal(String.format(
                "  scan: last %.0f us, avg %.0f us   transform pos=%s yaw=%.1f",
                s.lastScanNanos() / 1000.0D, s.avgScanNanos() / 1000.0D,
                s.currentTransform().position(), s.currentTransform().yaw())), false);
        for (var p : s.patches()) {
            source.sendSuccess(() -> Component.literal(String.format(
                    "  patch %d %-11s X %.2f..%.2f  Z %.2f..%.2f  y=%.2f  occupants=%d",
                    p.id(), p.name(), p.minX(), p.maxX(), p.minZ(), p.maxZ(),
                    p.surfaceY(), s.occupancy().getOrDefault(p.id(), 0))), false);
        }
        // ---- WHY AM I NOT STANDING ON IT ----
        //
        // Added after five rounds of fixing this by reading code. Every previous fix was a real
        // bug and none of them was the last one, so the next attempt measures instead of
        // reasoning: stand where you expect to be supported and run this.
        if (source.getEntity() instanceof ServerPlayer self) {
            source.sendSuccess(() -> Component.literal(
                    "  --- your position ---"), false);
            for (String line : s.diagnose(self)) {
                source.sendSuccess(() -> Component.literal(line), false);
            }
        }
        return 1;
    }

    private static ServerPlayer selfPlayer(CommandSourceStack source) {
        if (source.getEntity() instanceof ServerPlayer p) {
            return p;
        }
        source.sendFailure(Component.literal("[HD2Enemies] player only"));
        return null;
    }

    private static int surfaceShake(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        var c = carrierOrFail(source);
        if (c == null) {
            return 0;
        }
        c.forceShake();
        source.sendSuccess(() -> Component.literal(
                "[HD2Enemies] shake triggered - riders should be thrown outward in 12 ticks"),
                true);
        return 1;
    }

    private static int surfaceDebug(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        ServerPlayer player = selfPlayer(source);
        if (player == null) {
            return 0;
        }
        boolean on = com.myhd2.hd2enemies.surface.RideableSurfaceComponent
                .toggleLiveDebug(player);
        source.sendSuccess(() -> Component.literal(on
                ? "[HD2Enemies] surface readout ON - fly onto the back and watch the action bar. "
                        + "Run it again to stop."
                : "[HD2Enemies] surface readout OFF"), false);
        return 1;
    }

    private static int surfaceAttach(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        var c = carrierOrFail(source);
        ServerPlayer player = selfPlayer(source);
        if (c == null || player == null) {
            return 0;
        }
        // Section 198/199: this exists to tell "natural acquire is broken" apart from
        // "the movement is broken". Natural gameplay must still work without it.
        var s = c.rideableSurface();
        var patch = s.patches().get(0);
        var local = new net.minecraft.world.phys.Vec3(
                (patch.minX() + patch.maxX()) * 0.5D, patch.surfaceY(),
                (patch.minZ() + patch.maxZ()) * 0.5D);
        com.myhd2.hd2enemies.surface.SurfaceAttachments.stateOf(player)
                .attach(c.getId(), patch.id(), local);
        s.supportedPlayerIds().add(player.getId());
        source.sendSuccess(() -> Component.literal(String.format(
                "[HD2Enemies] force-attached you to carrier #%d patch %s at %s",
                c.getId(), patch.name(), local)), true);
        return 1;
    }

    private static int surfaceDetach(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        ServerPlayer player = selfPlayer(source);
        if (player == null) {
            return 0;
        }
        var state = com.myhd2.hd2enemies.surface.SurfaceAttachments.stateOf(player);
        if (!state.isAttached()) {
            source.sendSuccess(() -> Component.literal(
                    "[HD2Enemies] you are not attached to anything"), false);
            return 1;
        }
        state.clear(0);
        source.sendSuccess(() -> Component.literal(
                "[HD2Enemies] detached (state cleared; the carrier's rider set will drop you "
                        + "on its next tick)"), true);
        return 1;
    }

    private static int surfaceEject(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        var c = carrierOrFail(source);
        ServerPlayer player = selfPlayer(source);
        if (c == null || player == null) {
            return 0;
        }
        c.rideableSurface().eject(player,
                new net.minecraft.world.phys.Vec3(0.0D, 0.9D, 0.0D));
        source.sendSuccess(() -> Component.literal(
                "[HD2Enemies] ejected you off carrier #" + c.getId()), true);
        return 1;
    }

    // ------------------------------------------------------------------ charge (0005H §197)

    private static com.myhd2.hd2enemies.entity.terminid.BehemothChargerEntity chargerOrFail(
            CommandSourceStack source) {
        TerminidEntity entity = nearestOrFail(source);
        if (entity == null) {
            return null;
        }
        if (!(entity instanceof com.myhd2.hd2enemies.entity.terminid.BehemothChargerEntity c)) {
            source.sendFailure(Component.literal(
                    "[HD2Enemies] the nearest Terminid is a " + entity.speciesId()
                            + " - only behemoth_charger has a charge state machine"));
            return null;
        }
        return c;
    }

    private static int chargeInfo(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        var c = chargerOrFail(source);
        if (c == null) {
            return 0;
        }
        var tune = c.definition().settings().charge();
        var target = c.getTarget();
        source.sendSuccess(() -> Component.literal(String.format(
                "[HD2Enemies] charge: state=%s ticks=%d cooldown=%d hits=%d target=%s",
                c.chargeState(), c.chargeStateTicks(), c.chargeCooldownTicks(),
                c.chargeHitsThisCharge(),
                target == null ? "none" : target.getName().getString())), false);
        source.sendSuccess(() -> Component.literal(String.format(
                "  tuning: %s  (range %.1f-%.1f, prepare %d, max %d, recovery %d, cooldown %d, "
                        + "speed x%.2f, yaw %.2f deg/tick)",
                tune.enabled() ? "enabled" : "DISABLED",
                tune.minDistance(), tune.maxDistance(), tune.prepareTicks(),
                tune.maxChargeTicks(), tune.recoveryTicks(), tune.cooldownTicks(),
                tune.speedMultiplier(), tune.maxYawChangePerTick())), false);
        return 1;
    }

    private static int chargeForce(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        var c = chargerOrFail(source);
        if (c == null) {
            return 0;
        }
        if (!c.definition().settings().canCharge()) {
            source.sendFailure(Component.literal(
                    "[HD2Enemies] this species has no usable global.charge block"));
            return 0;
        }
        c.forceCharge();
        source.sendSuccess(() -> Component.literal(
                "[HD2Enemies] charge forced (target = " + (c.getTarget() == null
                        ? "NONE - it will charge straight ahead" : "current target") + ")"), true);
        return 1;
    }

    // ------------------------------------------------------------------ scale
    //
    // Render scale is the one number that has to be tuned by eye in game: it is the size the
    // creature reads as, and no offline render tells you whether it feels right next to a
    // Helldiver. So it gets a command that both changes it live and persists it.
    //
    // It is deliberately NOT written into config/hd2enemies/enemies/<species>.json. That
    // directory holds WHOLE definitions which replace the packaged one outright, so a file
    // containing only a scale would produce a creature with no parts at all - it would render
    // and could not be shot. Size lives in its own flat map instead; see
    // TerminidScaleOverrides for the full reasoning.

    /** Model-space extent of a definition's hit volumes, in blocks, at scale 1.0. */
    private static double[] modelExtent(TerminidDefinition def) {
        double[] lo = {Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE};
        double[] hi = {-Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE};
        boolean any = false;
        for (TerminidPartDefinition part : def.parts()) {
            if (!part.hasVolume(false)) {
                continue;
            }
            any = true;
            AABB box = part.volume(false);
            lo[0] = Math.min(lo[0], box.minX);
            lo[1] = Math.min(lo[1], box.minY);
            lo[2] = Math.min(lo[2], box.minZ);
            hi[0] = Math.max(hi[0], box.maxX);
            hi[1] = Math.max(hi[1], box.maxY);
            hi[2] = Math.max(hi[2], box.maxZ);
        }
        if (!any) {
            return null;
        }
        return new double[]{hi[0] - lo[0], hi[1] - lo[1], hi[2] - lo[2]};
    }

    /** "2.70 x 2.40 x 3.65 blocks" at scale 1, or "?" when the definition has no volumes. */
    private static String sizeText(TerminidDefinition def, double scale) {
        double[] ext = modelExtent(def);
        if (ext == null) {
            return "?";
        }
        return String.format("%.2f x %.2f x %.2f blocks",
                ext[0] * scale, ext[1] * scale, ext[2] * scale);
    }

    private static String scaleLine(ResourceLocation speciesId, TerminidDefinition def) {
        double scale = def.hitTransform().scale();
        double base = TerminidDefinitionRegistry.baseScaleOf(speciesId);
        boolean overridden = TerminidScaleOverrides.has(speciesId);
        return String.format("%s  scale=%.3f%s  size=%s",
                speciesId, scale,
                overridden ? String.format(" (JSON says %.3f, overridden)", base) : "",
                sizeText(def, scale));
    }

    /** Shows the nearest creature's scale, and what that means in blocks. */
    private static int scaleGet(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        TerminidEntity entity = nearestOrFail(source);
        if (entity == null) {
            return 0;
        }
        TerminidDefinition def = entity.definition();
        source.sendSuccess(() -> Component.literal("[HD2Enemies] " + scaleLine(entity.speciesId(), def)),
                false);
        source.sendSuccess(() -> Component.literal(
                "  /hd2enemy scale <value>  to resize and save;  /hd2enemy scale clear  to reset"),
                false);
        return 1;
    }

    private static int scaleSet(CommandContext<CommandSourceStack> context, float value,
                                String speciesArg) {
        CommandSourceStack source = context.getSource();
        ResourceLocation speciesId;
        if (speciesArg != null) {
            speciesId = ResourceLocation.tryParse(
                    speciesArg.contains(":") ? speciesArg : "hd2enemies:" + speciesArg);
            if (speciesId == null || TerminidDefinitionRegistry.get(speciesId) == null) {
                source.sendFailure(Component.literal(
                        "[HD2Enemies] unknown species '" + speciesArg + "'"));
                return 0;
            }
        } else {
            TerminidEntity entity = nearestOrFail(source);
            if (entity == null) {
                return 0;
            }
            speciesId = entity.speciesId();
        }

        double applied = TerminidScaleOverrides.set(speciesId, value);
        if (applied < 0.0) {
            source.sendFailure(Component.literal("[HD2Enemies] failed to write the override"));
            return 0;
        }
        // Push it into the live definitions, then drop the entity's cached copy. Both steps
        // are needed: reloadScales() only touches the registry's map, and an entity that has
        // already spawned holds a reference to the old object.
        TerminidDefinitionRegistry.reloadScales();
        int refreshed = 0;
        // The scale the FIRST refreshed entity is actually using, read back AFTER the
        // refresh. Reporting only what was written is not the same as reporting what took:
        // a definition swap that silently did not reach the live creature looks identical
        // from the command's side, and the user's next observation is "the boxes didn't
        // change" with nothing to distinguish "the override failed" from "the boxes are
        // meant to move with the model".
        double liveScale = -1.0D;
        for (TerminidEntity e : nearby(source, 64.0D)) {
            if (e.speciesId().equals(speciesId)) {
                e.refreshDefinition();
                if (liveScale < 0.0D) {
                    liveScale = e.hitTransform().scale();
                }
                refreshed++;
            }
        }
        TerminidDefinition def = TerminidDefinitionRegistry.get(speciesId);
        int n = refreshed;
        double live = liveScale;
        source.sendSuccess(() -> Component.literal(String.format(
                "[HD2Enemies] %s -> %s   (%d live creature(s) updated, live scale now %s; "
                        + "saved to %s)",
                speciesId, def == null ? "?" : sizeText(def, applied), n,
                live < 0.0D ? "n/a - none nearby, respawn or move within 64 blocks"
                            : String.format("%.3f", live),
                TerminidScaleOverrides.FILE)), true);
        return 1;
    }

    private static int scaleClear(CommandContext<CommandSourceStack> context, String speciesArg) {
        CommandSourceStack source = context.getSource();
        ResourceLocation speciesId;
        if (speciesArg != null) {
            speciesId = ResourceLocation.tryParse(
                    speciesArg.contains(":") ? speciesArg : "hd2enemies:" + speciesArg);
            if (speciesId == null) {
                source.sendFailure(Component.literal("[HD2Enemies] bad species '" + speciesArg + "'"));
                return 0;
            }
        } else {
            TerminidEntity entity = nearestOrFail(source);
            if (entity == null) {
                return 0;
            }
            speciesId = entity.speciesId();
        }
        if (!TerminidScaleOverrides.has(speciesId)) {
            source.sendSuccess(() -> Component.literal(
                    "[HD2Enemies] " + speciesId + " has no scale override - nothing to clear"),
                    false);
            return 1;
        }
        TerminidScaleOverrides.set(speciesId, -1.0);
        TerminidDefinitionRegistry.reloadScales();
        int refreshed = 0;
        for (TerminidEntity e : nearby(source, 64.0D)) {
            if (e.speciesId().equals(speciesId)) {
                e.refreshDefinition();
                refreshed++;
            }
        }
        TerminidDefinition def = TerminidDefinitionRegistry.get(speciesId);
        int n = refreshed;
        source.sendSuccess(() -> Component.literal(String.format(
                "[HD2Enemies] %s: override cleared, back to the JSON value (%s); %d live creature(s) updated",
                speciesId, def == null ? "?" : sizeText(def, def.hitTransform().scale()), n)), true);
        return 1;
    }

    private static int scaleList(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        var all = TerminidScaleOverrides.all();
        if (all.isEmpty()) {
            source.sendSuccess(() -> Component.literal(
                    "[HD2Enemies] no scale overrides (" + TerminidScaleOverrides.FILE + ")"), false);
            return 0;
        }
        source.sendSuccess(() -> Component.literal(
                "[HD2Enemies] " + all.size() + " scale override(s) in " + TerminidScaleOverrides.FILE),
                false);
        for (var e : all.entrySet()) {
            TerminidDefinition def = TerminidDefinitionRegistry.get(e.getKey());
            source.sendSuccess(() -> Component.literal("  " + e.getKey() + " = " + e.getValue()
                    + (def == null ? "" : "   (" + sizeText(def, e.getValue()) + ")")), false);
        }
        return all.size();
    }

    /** Prints the live definition of the nearest Terminid - what the pipeline actually uses. */
    private static int stats(CommandContext<CommandSourceStack> context) {        CommandSourceStack source = context.getSource();
        TerminidEntity entity = nearestOrFail(source);
        if (entity == null) {
            return 0;
        }
        TerminidDefinition def = entity.definition();
        var s = entity.settings();

        source.sendSuccess(() -> Component.literal(String.format(
                "[HD2Enemies] %s  species=%s  source=%s",
                entity.debugName(), def.speciesId(), def.source())), false);
        source.sendSuccess(() -> Component.literal(String.format(
                "  mainHp=%.0f/%.0f  stagger>=%d  gib>%.0f  callerWeight=%.2f  enrage=%s  movementPenalty=%s",
                entity.getHealth(), entity.getMaxHealth(), s.staggerThreshold(),
                entity.gibThreshold(), s.reinforcementCallerWeight(),
                s.enrageEnabled()
                        ? String.format("%.0f%% @%.0fhp/%dt", s.enrageChance() * 100.0D,
                        s.enrageHealth(), s.enrageTicks()) : "none",
                s.movementPenalty().isEmpty() ? "none" : s.movementPenalty())), false);
        for (TerminidPartDefinition part : def.parts()) {
            source.sendSuccess(() -> Component.literal(String.format(
                    "  %-12s AV=%-2d hp=%7.1f/%-7.1f dur=%.2f toMain=%.2f %-20s %s%s",
                    part.id(), TerminidDamagePipeline.effectiveArmor(entity, part),
                    entity.partHp(part.id()), part.partHp(), part.durability(), part.toMain(),
                    part.onDestroyed(), part.tags(),
                    entity.isPartBroken(part) ? "  [BROKEN]" : "")), false);
        }
        for (String warning : def.warnings()) {
            source.sendSuccess(() -> Component.literal("  §eWARN " + warning), false);
        }
        return 1;
    }

    // ------------------------------------------------------------------ group AI

    private static final int DEFAULT_COMPOSITION_DIFFICULTY = 4;
    private static final int DEFAULT_COMPOSITION_BUDGET = 48;
    private static final String DEFAULT_COMPOSITION_ENCOUNTER = "hd2enemies:debug";

    /** No-argument compatibility entry now uses the data-driven planner. */
    private static int defaultGroupSpawnMix(CommandContext<CommandSourceStack> context) {
        long seed = context.getSource().getLevel().getRandom().nextLong();
        return plannedGroupSpawn(context, DEFAULT_COMPOSITION_DIFFICULTY,
                DEFAULT_COMPOSITION_ENCOUNTER, DEFAULT_COMPOSITION_BUDGET, seed);
    }

    /**
     * {@code /hd2enemy group spawnmix <difficulty> [encounter] [budget] [seed]} plans and
     * spawns a group. The existing {@code species:count} form remains a bounded debug
     * override for old workflows.
     */
    private static int groupSpawnMix(CommandContext<CommandSourceStack> context, String input) {
        String trimmed = input.trim();
        if (trimmed.isEmpty()) {
            return defaultGroupSpawnMix(context);
        }
        String[] fields = trimmed.split("\\s+");
        if (fields[0].matches("[0-9]+")) {
            if (fields.length > 4) {
                context.getSource().sendFailure(Component.literal(
                        "[HD2Enemies] usage: group spawnmix <difficulty> "
                                + "[encounter] [budget] [seed]"));
                return 0;
            }
            try {
                int difficulty = Integer.parseInt(fields[0]);
                String encounter = fields.length > 1
                        ? normalizeEncounter(fields[1]) : DEFAULT_COMPOSITION_ENCOUNTER;
                int budget = fields.length > 2
                        ? Integer.parseInt(fields[2]) : DEFAULT_COMPOSITION_BUDGET;
                long seed = fields.length > 3
                        ? Long.parseLong(fields[3])
                        : context.getSource().getLevel().getRandom().nextLong();
                return plannedGroupSpawn(context, difficulty, encounter, budget, seed);
            } catch (IllegalArgumentException e) {
                context.getSource().sendFailure(Component.literal(
                        "[HD2Enemies] invalid composition request: " + e.getMessage()));
                return 0;
            }
        }
        return manualDebugGroupSpawn(context, trimmed);
    }

    private static int compositionPreview(CommandContext<CommandSourceStack> context) {
        int difficulty = com.mojang.brigadier.arguments.IntegerArgumentType
                .getInteger(context, "difficulty");
        String encounter;
        try {
            encounter = normalizeEncounter(StringArgumentType.getString(context, "encounter"));
        } catch (IllegalArgumentException e) {
            context.getSource().sendFailure(Component.literal(
                    "[HD2Enemies] invalid encounter profile: " + e.getMessage()));
            return 0;
        }
        int budget = com.mojang.brigadier.arguments.IntegerArgumentType
                .getInteger(context, "budget");
        long seed = LongArgumentType.getLong(context, "seed");
        CompositionPlan plan = createCompositionPlan(context, difficulty, encounter, budget, seed);
        return plan == null ? 0 : sendCompositionPlan(context, plan, false);
    }

    private static int plannedGroupSpawn(CommandContext<CommandSourceStack> context,
                                        int difficulty, String encounter, int budget, long seed) {
        CompositionPlan plan = createCompositionPlan(context, difficulty, encounter, budget, seed);
        if (plan == null) {
            return 0;
        }
        sendCompositionPlan(context, plan, true);
        if (plan.entries().isEmpty()) {
            return 1;
        }
        List<com.myhd2.hd2enemies.combat.director.TerminidCombatDirector.SpawnEntry> entries =
                new ArrayList<>();
        for (CompositionPlan.Entry entry : plan.entries()) {
            ResourceLocation id = ResourceLocation.tryParse(entry.speciesId());
            if (id == null || !TerminidSpeciesRegistry.exists(id)
                    || TerminidDefinitionRegistry.get(id) == null) {
                context.getSource().sendFailure(Component.literal(
                        "[HD2Enemies] planned species is not spawnable: " + entry.speciesId()));
                return 0;
            }
            entries.add(new com.myhd2.hd2enemies.combat.director.TerminidCombatDirector
                    .SpawnEntry(id, entry.count()));
        }
        var source = context.getSource();
        var director = com.myhd2.hd2enemies.combat.director.TerminidCombatDirectors
                .of(source.getLevel());
        var group = director.spawnMixedGroup(source.getPosition(), entries,
                com.myhd2.hd2enemies.combat.director.SpawnSource.DEBUG, false);
        if (group == null) {
            HD2Enemies.logger().warn(
                    "[HD2Enemies] composition spawn failed dimension={} difficulty={} encounter={} "
                            + "seed={} plannedHeavy={} plannedEntities={} species={} reason=director_refused",
                    source.getLevel().dimension().location(), plan.difficulty(),
                    plan.encounterProfile(), plan.seed(), plan.heavyCount(), plan.entityCount(),
                    describePlannedComposition(plan));
            source.sendFailure(Component.literal(
                    "[HD2Enemies] mixed spawn refused (budget or placement)"));
            return 0;
        }
        String placedSpecies = describeLiveComposition(director, group);
        HD2Enemies.logger().info(
                "[HD2Enemies] composition spawn result group={} dimension={} difficulty={} "
                        + "encounter={} seed={} plannedHeavy={} plannedEntities={} placedEntities={} "
                        + "placedSpecies={} state={}",
                group.shortId(), source.getLevel().dimension().location(), plan.difficulty(),
                plan.encounterProfile(), plan.seed(), plan.heavyCount(), plan.entityCount(),
                group.size(), placedSpecies, group.state());
        source.sendSuccess(() -> Component.literal(String.format(
                "[HD2Enemies] group %s spawned: planned=%d placed=%d state=%s leader=%s",
                group.shortId(), plan.entityCount(), group.size(), group.state(),
                shortUuid(group.leaderUuid()))), true);
        return 1;
    }

    private static CompositionPlan createCompositionPlan(CommandContext<CommandSourceStack> context,
                                                         int difficulty, String encounter,
                                                         int budget, long seed) {
        try {
            return CompositionPlanner.plan(CompositionRegistry.current(), difficulty,
                    encounter, budget, seed);
        } catch (IllegalArgumentException e) {
            context.getSource().sendFailure(Component.literal(
                    "[HD2Enemies] composition refused: " + e.getMessage()));
            return null;
        }
    }

    private static String normalizeEncounter(String raw) {
        String idText = raw.contains(":") ? raw : HD2Enemies.MOD_ID + ":" + raw;
        ResourceLocation id = ResourceLocation.tryParse(idText);
        if (id == null) {
            throw new IllegalArgumentException("invalid resource id '" + raw + "'");
        }
        return id.toString();
    }

    private static int sendCompositionPlan(CommandContext<CommandSourceStack> context,
                                          CompositionPlan plan, boolean spawnRequested) {
        var source = context.getSource();
        String counts = describePlannedComposition(plan);
        HD2Enemies.logger().info(
                "[HD2Enemies] composition {} dimension={} difficulty={} encounter={} seed={} "
                        + "budgetRequested={} budgetEffective={} budgetSpent={} budgetRemaining={} "
                        + "plannedHeavy={} plannedEntities={} plannedSpecies={}",
                spawnRequested ? "spawn-plan" : "preview",
                source.getLevel().dimension().location(), plan.difficulty(),
                plan.encounterProfile(), plan.seed(), plan.requestedBudget(),
                plan.effectiveBudget(), plan.spentBudget(), plan.remainingBudget(),
                plan.heavyCount(), plan.entityCount(), counts);
        source.sendSuccess(() -> Component.literal(String.format(
                "[HD2Enemies] composition difficulty=%d encounter=%s seed=%d",
                plan.difficulty(), plan.encounterProfile(), plan.seed())), false);
        source.sendSuccess(() -> Component.literal(String.format(
                "  budget requested/effective/spent/remain=%d/%d/%d/%d  heavy=%d  entities=%d",
                plan.requestedBudget(), plan.effectiveBudget(), plan.spentBudget(),
                plan.remainingBudget(), plan.heavyCount(), plan.entityCount())), false);
        source.sendSuccess(() -> Component.literal("  species " + counts), false);
        for (String warning : plan.warnings()) {
            HD2Enemies.logger().warn(
                    "[HD2Enemies] composition warning dimension={} difficulty={} encounter={} "
                            + "seed={} warning={}",
                    source.getLevel().dimension().location(), plan.difficulty(),
                    plan.encounterProfile(), plan.seed(), warning);
            source.sendSuccess(() -> Component.literal("  WARN " + warning), false);
        }
        return 1;
    }

    private static String describePlannedComposition(CompositionPlan plan) {
        return plan.entries().isEmpty() ? "(empty)" : plan.entries().stream()
                .map(entry -> entry.speciesId() + "=" + entry.count())
                .collect(java.util.stream.Collectors.joining(", "));
    }

    private static String describeLiveComposition(
            com.myhd2.hd2enemies.combat.director.TerminidCombatDirector director,
            com.myhd2.hd2enemies.combat.group.TerminidGroup group) {
        java.util.Map<String, Integer> counts = new java.util.TreeMap<>();
        for (TerminidEntity member : director.liveMembers(group)) {
            counts.merge(member.speciesId().toString(), 1, Integer::sum);
        }
        if (counts.isEmpty()) {
            return "(none)";
        }
        return counts.entrySet().stream()
                .map(entry -> entry.getKey() + "=" + entry.getValue())
                .collect(java.util.stream.Collectors.joining(", "));
    }

    /** Legacy explicit species counts remain available as a clearly labelled debug override. */
    private static int manualDebugGroupSpawn(CommandContext<CommandSourceStack> context,
                                             String plan) {
        CommandSourceStack source = context.getSource();
        ServerLevel level = source.getLevel();
        List<com.myhd2.hd2enemies.combat.director.TerminidCombatDirector.SpawnEntry> entries =
                new ArrayList<>();
        long requestedCount = 0L;
        int heavyCount = 0;
        for (String token : plan.split(",")) {
            String trimmed = token.trim();
            if (trimmed.isEmpty()) {
                source.sendFailure(Component.literal("[HD2Enemies] empty species entry"));
                return 0;
            }
            int colon = trimmed.lastIndexOf(':');
            String namePart = colon < 0 ? trimmed : trimmed.substring(0, colon);
            int count;
            try {
                count = colon < 0 ? 1 : Integer.parseInt(trimmed.substring(colon + 1).trim());
            } catch (NumberFormatException e) {
                source.sendFailure(Component.literal(
                        "[HD2Enemies] bad count in '" + trimmed + "' - expected species:count"));
                return 0;
            }
            if (count <= 0 || count > CompositionSnapshotValidator.MAX_ENTITIES_PER_GROUP) {
                source.sendFailure(Component.literal("[HD2Enemies] count must be 1.."
                        + CompositionSnapshotValidator.MAX_ENTITIES_PER_GROUP));
                return 0;
            }
            requestedCount += count;
            if (requestedCount > CompositionSnapshotValidator.MAX_ENTITIES_PER_GROUP) {
                source.sendFailure(Component.literal("[HD2Enemies] debug group hard limit is "
                        + CompositionSnapshotValidator.MAX_ENTITIES_PER_GROUP + " entities"));
                return 0;
            }
            ResourceLocation id = namePart.contains(":")
                    ? ResourceLocation.tryParse(namePart)
                    : ResourceLocation.fromNamespaceAndPath(HD2Enemies.MOD_ID, namePart);
            if (id == null || !TerminidSpeciesRegistry.exists(id)) {
                source.sendFailure(Component.literal(
                        "[HD2Enemies] unknown species '" + namePart + "'; known: "
                                + TerminidSpeciesRegistry.speciesIds()));
                return 0;
            }
            // A species with no JSON loads as an empty definition, which means no parts and
            // therefore a creature that cannot be damaged meaningfully. Refuse rather than
            // spawn something that will behave inexplicably.
            if (com.myhd2.hd2enemies.data.TerminidDefinitionRegistry.get(id) == null) {
                source.sendFailure(Component.literal(
                        "[HD2Enemies] species '" + namePart
                                + "' has no loaded definition - check its JSON"));
                return 0;
            }
            if (com.myhd2.hd2enemies.data.TerminidDefinitionRegistry.get(id)
                    .spawnProfile().role().countsAsHeavy()) {
                heavyCount += count;
            }
            entries.add(new com.myhd2.hd2enemies.combat.director.TerminidCombatDirector
                    .SpawnEntry(id, count));
        }
        if (entries.isEmpty()) {
            source.sendFailure(Component.literal("[HD2Enemies] empty plan"));
            return 0;
        }

        String composition = entries.stream()
                .map(entry -> entry.count() + " " + entry.speciesId().getPath())
                .collect(java.util.stream.Collectors.joining(" + "));
        int debugHeavyCount = heavyCount;
        long debugRequestedCount = requestedCount;
        source.sendSuccess(() -> Component.literal(String.format(
                "[HD2Enemies] DEBUG OVERRIDE difficulty=OVERRIDE encounter=DEBUG seed=N/A "
                        + "budget requested/effective/spent/remain=N/A heavy=%d counts=%s",
                debugHeavyCount, composition)), false);

        var director = com.myhd2.hd2enemies.combat.director.TerminidCombatDirectors.of(level);
        var group = director.spawnMixedGroup(source.getPosition(), entries,
                com.myhd2.hd2enemies.combat.director.SpawnSource.DEBUG, false);
        if (group == null) {
            HD2Enemies.logger().warn(
                    "[HD2Enemies] debug composition spawn failed dimension={} "
                            + "plannedHeavy={} plannedEntities={} plannedSpecies={} "
                            + "reason=director_refused",
                    source.getLevel().dimension().location(), debugHeavyCount,
                    debugRequestedCount, composition);
            source.sendFailure(Component.literal(
                    "[HD2Enemies] mixed spawn refused (budget or placement)"));
            return 0;
        }
        String placedSpecies = describeLiveComposition(director, group);
        HD2Enemies.logger().info(
                "[HD2Enemies] debug composition spawn result group={} dimension={} "
                        + "plannedHeavy={} plannedEntities={} placedEntities={} placedSpecies={} state={}",
                group.shortId(), source.getLevel().dimension().location(), debugHeavyCount,
                debugRequestedCount, group.size(), placedSpecies, group.state());
        source.sendSuccess(() -> Component.literal(String.format(
                "[HD2Enemies] DEBUG OVERRIDE group %s placed: requested=%d actual=%d "
                        + "state=%s leader=%s",
                group.shortId(), debugRequestedCount, group.size(), group.state(),
                shortUuid(group.leaderUuid()))), true);
        return 1;
    }

    private static int groupSpawn(CommandContext<CommandSourceStack> context, int count) {
        CommandSourceStack source = context.getSource();
        ServerLevel level = source.getLevel();
        ResourceLocation speciesId = speciesIdOf(context);
        if (speciesId == null) {
            return 0;
        }
        int n = count > 0 ? count
                : com.myhd2.hd2enemies.combat.director.CombatConfigLoader.current()
                        .defaultGroupSize();

        var director = com.myhd2.hd2enemies.combat.director.TerminidCombatDirectors.of(level);
        var group = director.spawnGroup(source.getPosition(), n, speciesId,
                com.myhd2.hd2enemies.combat.director.SpawnSource.DEBUG, false);
        if (group == null) {
            source.sendFailure(Component.literal(
                    "[HD2Enemies] group spawn refused (budget or placement)"));
            return 0;
        }
        source.sendSuccess(() -> Component.literal(String.format(
                "[HD2Enemies] group %s created: %d %s, state=%s, leader=%s",
                group.shortId(), group.size(), speciesId.getPath(), group.state(),
                group.leaderUuid() == null ? "-"
                        : group.leaderUuid().toString().substring(0, 8))), true);
        return 1;
    }

    private static int groupList(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        var director = com.myhd2.hd2enemies.combat.director.TerminidCombatDirectors
                .peek(source.getLevel());
        if (director == null || director.groups().isEmpty()) {
            source.sendSuccess(() -> Component.literal("[HD2Enemies] no active groups"), false);
            return 1;
        }
        source.sendSuccess(() -> Component.literal(String.format(
                "[HD2Enemies] %d group(s):", director.groups().size())), false);
        for (var group : director.groups().snapshot()) {
            source.sendSuccess(() -> Component.literal(String.format(
                    "  %s  %-10s members=%d leader=%s target=%s called=%s",
                    group.shortId(), group.state(), group.size(),
                    shortUuid(group.leaderUuid()), shortUuid(group.targetPlayerUuid()),
                    group.reinforcementCalled())), false);
        }
        return 1;
    }

    private static int groupInfo(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        var group = findGroup(source, StringArgumentType.getString(context, "id"));
        if (group == null) {
            source.sendFailure(Component.literal("[HD2Enemies] group not found"));
            return 0;
        }
        source.sendSuccess(() -> Component.literal(String.format(
                "[HD2Enemies] group %s", group.shortId())), false);
        source.sendSuccess(() -> Component.literal(String.format(
                "  state=%s  members=%d  leader=%s  target=%s",
                group.state(), group.size(), shortUuid(group.leaderUuid()),
                shortUuid(group.targetPlayerUuid()))), false);
        source.sendSuccess(() -> Component.literal(String.format(
                "  call=%s  caller=%s  attempts=%d  called=%s",
                group.callState(), shortUuid(group.reinforcementCaller()),
                group.callAttempts(), group.reinforcementCalled())), false);
        source.sendSuccess(() -> Component.literal(String.format(
                "  patrolCenter=%s  lastKnown=%s  threat=%s",
                fmt(group.patrolCenter()), fmt(group.lastKnownTargetPos()),
                group.threatMap().isEmpty() ? "{}" : group.threatMap())), false);
        var director = com.myhd2.hd2enemies.combat.director.TerminidCombatDirectors
                .peek(source.getLevel());
        if (director != null) {
            source.sendSuccess(() -> Component.literal(
                    "  budget: " + director.budget().describe()), false);
        }
        return 1;
    }

    private static int groupAlert(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        var group = findGroup(source, StringArgumentType.getString(context, "id"));
        if (group == null) {
            source.sendFailure(Component.literal("[HD2Enemies] group not found"));
            return 0;
        }
        var director = com.myhd2.hd2enemies.combat.director.TerminidCombatDirectors
                .peek(source.getLevel());
        var player = source.getPlayer();
        boolean ok = director != null && director.forceAlert(group, player);
        source.sendSuccess(() -> Component.literal(ok
                ? "[HD2Enemies] group " + group.shortId() + " forced to " + group.state()
                : "[HD2Enemies] alert refused"), true);
        return ok ? 1 : 0;
    }

    private static int breach(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        ServerLevel level = source.getLevel();
        var director = com.myhd2.hd2enemies.combat.director.TerminidCombatDirectors.of(level);
        var config = com.myhd2.hd2enemies.combat.director.CombatConfigLoader.current();
        // Still goes through the budget - a debug breach that ignores caps would make the
        // budget tests meaningless.
        director.reinforcement().requestBreach(null, source.getPosition(),
                source.getPlayer(), config);
        source.sendSuccess(() -> Component.literal(
                "[HD2Enemies] breach requested: " + director.budget().describe()), true);
        return 1;
    }

    private static int directorStatus(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        var director = directorOf(source);
        if (director == null) {
            source.sendSuccess(() -> Component.literal(
                    "[HD2Enemies] no combat director for this level yet"), false);
            return 1;
        }
        source.sendSuccess(() -> Component.literal("[HD2Enemies] director: " + director.describe()),
                false);
        // names these two quantities explicitly, and the first live-test
        // round had to go looking for them: describe() says "terminids 33/40, groups 3/8".
        source.sendSuccess(() -> Component.literal(
                "  " + director.budget().describeActive()), false);
        return 1;
    }

    // ------------------------------------------------------------------ encounter

    private static java.util.concurrent.CompletableFuture<com.mojang.brigadier.suggestion
            .Suggestions> suggestEncounterTypes(
            CommandContext<CommandSourceStack> context,
            com.mojang.brigadier.suggestion.SuggestionsBuilder builder) {
        for (com.myhd2.hd2enemies.combat.encounter.EncounterType type
                : com.myhd2.hd2enemies.combat.encounter.EncounterType.values()) {
            builder.suggest(type.shortName());
        }
        return builder.buildFuture();
    }

    /** {@code /hd2enemy encounter status} - what the automatic director is configured to do. */
    private static int encounterStatus(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        var director = directorOf(source);
        if (director == null) {
            source.sendSuccess(() -> Component.literal(
                    "[HD2Enemies] no combat director for this level yet"), false);
            return 1;
        }
        var config = com.myhd2.hd2enemies.combat.director.CombatConfigLoader.current()
                .encounters();
        var scheduler = director.encounters();
        var anchor = director.combatContext();

        source.sendSuccess(() -> Component.literal("[HD2Enemies] encounter director"), false);
        source.sendSuccess(() -> Component.literal("  context: "
                + (anchor == null ? "(none - not a mission world)" : anchor.describe())), false);
        source.sendSuccess(() -> Component.literal(String.format(
                "  autoPatrols=%d/%d spawned=%d recycled=%d interval=%dt spawnsPerPass=%d "
                        + "expectedSize=%d",
                scheduler.automaticPatrolCount(), config.maxPatrolGroups(),
                director.metrics().patrolsSpawned(), director.metrics().groupsRecycled(),
                config.patrolSpawnInterval(), config.patrolSpawnsPerPass(),
                config.patrolExpectedSize())), false);
        source.sendSuccess(() -> Component.literal(String.format(
                "  respawn gate: %s (cooldown=%dt = %.0fs after a patrol is destroyed)",
                scheduler.describeRespawnGate(), config.patrolRespawnCooldownTicks(),
                config.patrolRespawnCooldownTicks() / 20.0D)), false);
        source.sendSuccess(() -> Component.literal(String.format(
                "  geometry: spawn %.0f..%.0f blocks, despawn %.0f, attempts=%d, grace=%dt, "
                        + "viewCone=%.0f deg",
                config.patrolSpawnMinDistance(), config.patrolSpawnMaxDistance(),
                config.patrolDespawnDistance(), config.patrolSpawnAttempts(),
                config.patrolDespawnGraceTicks(), config.patrolViewConeDegrees())), false);
        source.sendSuccess(() -> Component.literal(
                "  arena: "
                        + (scheduler.usedFallbackRing()
                        ? "configured band had no standable ground - fell back to a closer ring"
                        : "configured band is fine")
                        + " | anchorFailures=" + scheduler.patrolPlacementFailures()
                        + (scheduler.patrolPlacementFailures() > 0
                        ? " (see the throttled [Encounter] line in the log)" : "")), false);
        source.sendSuccess(() -> Component.literal(String.format(
                "  planner budgets: patrol=%d breach=%d objective_guard=%d ambient=%d | "
                        + "waves=%d x <=%d entities",
                config.patrolBaseBudget(), config.breachBaseBudget(),
                config.objectiveGuardBaseBudget(), config.ambientBaseBudget(),
                config.maxBreachWaves(), config.breachEntitiesPerWave())), false);
        source.sendSuccess(() -> Component.literal(String.format(
                "  toggles: automaticPatrol=%s automaticAmbient=%s | serial=%d "
                        + "anchorFailures=%d",
                config.automaticPatrolEnabled(), config.automaticAmbientEnabled(),
                scheduler.encounterSerial(), scheduler.patrolPlacementFailures())), false);
        source.sendSuccess(() -> Component.literal(
                "  runtime " + director.budget().describeActive()), false);
        source.sendSuccess(() -> Component.literal(
                "  metrics: " + director.metrics().describeCosts()), false);
        return 1;
    }

    /**
     * {@code /hd2enemy encounter spawn <type> [difficulty] [budget] [seed]}.
     *
     * <p>Spawns one encounter through the production planner and reports both accounting layers:
     * the composition terms from {@code PlacementAccounting}, and the runtime terms straight
     * from {@code SpawnBudget}. Nothing here prints "planned" without also printing "placed" and
     * "refunded" - a line that leaves the reader to guess where the difference went is the exact
     * reporting failure rules out.
     */
    private static int encounterSpawn(CommandContext<CommandSourceStack> context,
                                      int difficulty, int budget, long seed) {
        CommandSourceStack source = context.getSource();
        com.myhd2.hd2enemies.combat.encounter.EncounterType type;
        try {
            type = com.myhd2.hd2enemies.combat.encounter.EncounterType.byId(
                    StringArgumentType.getString(context, "type"));
        } catch (IllegalArgumentException e) {
            source.sendFailure(Component.literal("[HD2Enemies] " + e.getMessage()
                    + "; known: patrol, breach, objective_guard, ambient, debug"));
            return 0;
        }
        ServerLevel level = source.getLevel();
        var director = com.myhd2.hd2enemies.combat.director.TerminidCombatDirectors.of(level);
        var config = com.myhd2.hd2enemies.combat.director.CombatConfigLoader.current()
                .encounters();
        var anchor = director.combatContext();

        int useDifficulty = difficulty > 0 ? difficulty
                : (anchor == null ? config.missionDifficultyFallback() : anchor.difficulty());
        int useBudget = budget >= 0 ? budget : config.baseBudgetFor(type);

        Vec3 position = source.getPosition();
        boolean explicitSeed = seed != Long.MIN_VALUE;
        long useSeed = explicitSeed ? seed : director.nextEncounterSeed(type, position);

        var placement = director.encounters().spawnEncounterDebug(type, position, useDifficulty,
                useBudget, useSeed);
        if (!placement.placed()) {
            // The reason used to be "budget, placement or empty plan" - three different causes
            // behind one sentence, and the first live-test round could not tell them apart. The
            // refusal reason now names the cap and its numbers.
            String reason = placement.refusalReason() == null
                    ? "unknown (nothing was placed and no reason was recorded)"
                    : placement.refusalReason();
            HD2Enemies.logger().warn(
                    "[HD2Enemies] encounter debug-spawn produced nothing dimension={} type={} "
                            + "difficulty={} budget={} encounterSeed={} | {} | refused: {}",
                    level.dimension().location(), type.encounterId(), useDifficulty, useBudget,
                    useSeed, placement.accounting().describe(), reason);
            source.sendFailure(Component.literal("[HD2Enemies] encounter produced nothing - "
                    + reason));
            source.sendFailure(Component.literal("  " + placement.accounting().describe()
                    + "  |  runtime " + director.budget().describeActive()));
            return 0;
        }
        String species = describeLiveComposition(director, placement.group());
        HD2Enemies.logger().info(
                "[HD2Enemies] encounter debug-spawn dimension={} type={} difficulty={} "
                        + "budget={} encounterSeed={} seedExplicit={} group={} | {} | "
                        + "placedSpecies={} | activeEntities={} activeGroups={}",
                level.dimension().location(), type.encounterId(), useDifficulty, useBudget,
                useSeed, explicitSeed, placement.group().shortId(),
                placement.accounting().describe(), species,
                director.budget().activeTerminids(), director.budget().activeGroups());
        source.sendSuccess(() -> Component.literal(String.format(
                "[HD2Enemies] %s encounter spawned: difficulty=%d encounterSeed=%d group=%s "
                        + "state=%s", type.shortName(), useDifficulty, useSeed,
                placement.group().shortId(), placement.group().state())), true);
        source.sendSuccess(() -> Component.literal("  " + placement.accounting().describe()),
                false);
        source.sendSuccess(() -> Component.literal("  species " + species), false);
        source.sendSuccess(() -> Component.literal("  runtime " + director.budget().describe()),
                false);
        return 1;
    }

    private static com.myhd2.hd2enemies.combat.director.TerminidCombatDirector directorOf(
            CommandSourceStack source) {
        return com.myhd2.hd2enemies.combat.director.TerminidCombatDirectors
                .peek(source.getLevel());
    }

    private static com.myhd2.hd2enemies.combat.group.TerminidGroup findGroup(
            CommandSourceStack source, String shortId) {
        var director = directorOf(source);
        if (director == null) {
            return null;
        }
        for (var group : director.groups().snapshot()) {
            if (group.shortId().equalsIgnoreCase(shortId)) {
                return group;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ util

    /**
     * Resolves a part argument against the entity's own definition.
     * <p>
     * Accepts the lower-case id the JSON declares and the pre-refactor upper-case enum name,
     * so existing test muscle memory ({@code /hd2enemy hit HEAD 100}) keeps working after the
     * migration to dynamic part ids.
     */
    private static TerminidPartDefinition resolvePart(CommandSourceStack source,
                                                      TerminidEntity entity,
                                                      CommandContext<CommandSourceStack> context,
                                                      String argument) {
        String raw = StringArgumentType.getString(context, argument);
        TerminidPartDefinition part = entity.definition().part(raw);
        if (part == null) {
            part = entity.definition().part(raw.toLowerCase(java.util.Locale.ROOT));
        }
        if (part == null) {
            source.sendFailure(Component.literal("[HD2Enemies] species "
                    + entity.speciesId().getPath() + " has no part '" + raw + "'"));
        }
        return part;
    }

    /** Nearest Terminid in range, or a failure message. */
    private static TerminidEntity nearestOrFail(CommandSourceStack source) {
        List<TerminidEntity> list = nearby(source);
        if (list.isEmpty()) {
            source.sendFailure(Component.literal(
                    "[HD2Enemies] no Terminid within 32 blocks"));
            return null;
        }
        return list.get(0);
    }

    private static String shortUuid(java.util.UUID uuid) {
        return uuid == null ? "-" : uuid.toString().substring(0, 8);
    }

    private static String fmt(Vec3 vec) {
        return vec == null ? "-"
                : String.format("(%.0f, %.0f, %.0f)", vec.x, vec.y, vec.z);
    }

    /**
     * Every Terminid within range, nearest first.
     * <p>
     * Sorted by distance so "the nearest one" is deterministic - with a group of four the
     * unsorted order was whatever the entity list happened to be, which made a debug sequence
     * land on a different creature each time.
     */
    /**
     * `/hd2enemy speed &lt;值&gt;` —— 给最近的 Terminid 设 {@code MOVEMENT_SPEED} 基础值。
     *
     * <p><b>只为调参存在，不落盘。</b>2026-09-29 发现泰坦走路时脚滑约 7 倍
     * （身体 0.38 格/秒 vs 片段要求的 ~2.8 格/秒）。改 {@code HD2Entities} 里的常量
     * 要重新构建 + 重启，一轮几分钟；有了这个命令，"找到那个值"是 10 秒的事：
     * 改一档 → 走两步 → 量它实际挪了多少格（2026-10-01 -2 之前是靠
     * 当时的 {@code [LOCO-a4f2]} 临时仪表打印 {@code movedSqr}，该临时仪表已移除）。
     *
     * <p>定下来的值**必须手写回** {@code HD2Entities}，否则重启就没了 ——
     * 这是故意的：一个只在内存里改速度的命令不该悄悄变成配置。
     */
    private static int speedSet(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        float value = FloatArgumentType.getFloat(context, "value");
        List<TerminidEntity> list = nearby(source);
        if (list.isEmpty()) {
            source.sendFailure(Component.literal("[HD2Enemies] no Terminid within 32 blocks"));
            return 0;
        }
        TerminidEntity entity = list.get(0);
        var attr = entity.getAttribute(
                net.minecraft.world.entity.ai.attributes.Attributes.MOVEMENT_SPEED);
        if (attr == null) {
            source.sendFailure(Component.literal(
                    "[HD2Enemies] " + entity.speciesId().getPath() + " has no MOVEMENT_SPEED"));
            return 0;
        }
        attr.setBaseValue(value);
        source.sendSuccess(() -> Component.literal(String.format(
                "[HD2Enemies] %s MOVEMENT_SPEED -> %.3f  (live only, NOT persisted - "
                        + "write it into HD2Entities once you are happy)",
                entity.speciesId().getPath(), attr.getValue())), true);
        return 1;
    }

    private static int bileForce(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        com.myhd2.hd2enemies.entity.terminid.BileTitanEntity titan = nearestBileTitan(source);
        if (titan == null) {
            source.sendFailure(Component.literal("[HD2Enemies] no Bile Titan within 48 blocks"));
            return 0;
        }
        net.minecraft.world.entity.LivingEntity target =
                source.getEntity() instanceof net.minecraft.world.entity.LivingEntity le
                        ? le : titan.getTarget();
        if (target == null) {
            source.sendFailure(Component.literal(
                    "[HD2Enemies] no living target for Bile Titan spit (run as a player or give it a target)"));
            return 0;
        }
        boolean started = titan.forceStartBile(target);
        if (!started) {
            source.sendFailure(Component.literal(
                    "[HD2Enemies] Bile Titan refused forced spit (dying or invalid target)"));
            return 0;
        }
        source.sendSuccess(() -> Component.literal(
                "[HD2Enemies] triggered Bile Titan 5-phase acid spit on " + titan.debugName()
                        + " toward " + target.getName().getString()
                        + " (use /hd2biledebug on client for damage wireframe)"), true);
        return 1;
    }

    private static int bileDebug(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        com.myhd2.hd2enemies.entity.terminid.BileTitanEntity titan = nearestBileTitan(source);
        if (titan == null) {
            source.sendFailure(Component.literal("[HD2Enemies] no Bile Titan within 48 blocks"));
            return 0;
        }
        source.sendSuccess(() -> Component.literal(
                "[HD2Enemies] " + titan.debugName() + " bile: " + titan.bileDebugStatus()
                        + " | client wireframe: /hd2biledebug [on|off]"), false);
        return 1;
    }

    private static int giveDebugStick(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        if (!(source.getEntity() instanceof net.minecraft.server.level.ServerPlayer player)) {
            source.sendFailure(Component.literal("[HD2Enemies] /hd2enemy stick must be run by a player"));
            return 0;
        }
        net.minecraft.world.item.ItemStack stack = new net.minecraft.world.item.ItemStack(
                com.myhd2.hd2enemies.registry.HD2EnemyItems.DEBUG_STICK.get());
        if (!player.getInventory().add(stack)) {
            player.drop(stack, false);
        }
        source.sendSuccess(() -> Component.literal(
                "[HD2Enemies] 已给予虫族 AI 调试棒（左键生物 1，右键生物 2 开战；潜行+右键查看状态/强制吐酸）"), false);
        return 1;
    }

    private static com.myhd2.hd2enemies.entity.terminid.BileTitanEntity nearestBileTitan(
            CommandSourceStack source) {
        for (TerminidEntity e : nearby(source, 48.0D)) {
            if (e instanceof com.myhd2.hd2enemies.entity.terminid.BileTitanEntity titan) {
                return titan;
            }
        }
        return null;
    }

    private static List<TerminidEntity> nearby(CommandSourceStack source) {
        return nearby(source, NEARBY_RADIUS);
    }

    /**
     * Every Terminid within {@code radius}, nearest first.
     * <p>
     * The wider variant exists for {@code /hd2enemy scale}: resizing a species should reach
     * the ones the operator is not looking at too, or the creature they resize and the one
     * 40 blocks away end up different sizes until the next restart.
     */
    private static List<TerminidEntity> nearby(CommandSourceStack source, double radius) {
        Vec3 p = source.getPosition();
        AABB box = new AABB(p.x - radius, p.y - radius, p.z - radius,
                p.x + radius, p.y + radius, p.z + radius);
        List<TerminidEntity> list = new java.util.ArrayList<>(
                source.getLevel().getEntitiesOfClass(TerminidEntity.class, box));
        list.sort(java.util.Comparator.comparingDouble(e -> e.distanceToSqr(p)));
        return list;
    }
}
