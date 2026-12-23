package dev.liskov.extras.villagers;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permission;
import net.minecraft.server.permissions.PermissionLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;

/** {@code /liskov villagers ...}: switches, status and explanations. Operators only. */
public final class VillagerCommands {
    private static final String PREFIX = "[Liskov Villagers] ";
    private static final double LOOK_RANGE = 16;

    private VillagerCommands() {}

    public static void register(LiteralArgumentBuilder<CommandSourceStack> liskovRoot) {
        var root = Commands.literal("villagers").requires(VillagerCommands::isOperator);
        onOff(root, "Villager features", (s, on) -> s.enabled = on);
        root.then(onOff(Commands.literal("sleeping"), "Sleeping", (s, on) -> s.sleeping = on));
        for (String later : List.of("failed-searches", "shared-scans", "pushing"))
            root.then(Commands.literal(later).then(Commands.literal("on").executes(ctx -> notBuilt(ctx, later)))
                    .then(Commands.literal("off").executes(ctx -> notBuilt(ctx, later))));
        root.then(onOff(Commands.literal("farmers"), "Sleeping farmers", (s, on) -> s.sleepingFarmers = on));
        root.then(Commands.literal("keep-awake")
                .then(onOff(Commands.literal("beds"), "Keeping bed owners awake", (s, on) -> s.keepBedOwnersAwake = on))
                .then(onOff(Commands.literal("food"), "Keeping food carriers awake", (s, on) -> s.keepFoodCarriersAwake = on)));
        root.then(Commands.literal("exempt")
                .then(Commands.literal("add").then(Commands.argument("name", StringArgumentType.string())
                        .then(Commands.argument("pos1", BlockPosArgument.blockPos())
                                .then(Commands.argument("pos2", BlockPosArgument.blockPos())
                                        .executes(VillagerCommands::addArea)))))
                .then(Commands.literal("remove").then(Commands.argument("name", StringArgumentType.string())
                        .executes(VillagerCommands::removeArea)))
                .then(Commands.literal("list").executes(VillagerCommands::listAreas)));
        root.then(Commands.literal("status").executes(VillagerCommands::status));
        root.then(Commands.literal("why").executes(ctx -> why(ctx, lookedAt(ctx.getSource().getPlayerOrException())))
                .then(Commands.argument("villager", EntityArgument.entity())
                        .executes(ctx -> why(ctx, EntityArgument.getEntity(ctx, "villager")))));
        liskovRoot.then(root);
    }

    private static boolean isOperator(CommandSourceStack src) {
        return src.permissions().hasPermission(new Permission.HasCommandLevel(PermissionLevel.GAMEMASTERS));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> onOff(LiteralArgumentBuilder<CommandSourceStack> node,
                                                                    String label, BiConsumer<Settings, Boolean> set) {
        for (boolean on : new boolean[]{true, false}) {
            String word = on ? "on" : "off";
            node.then(Commands.literal(word).executes(ctx ->
                    change(ctx, s -> set.accept(s, on), label + ": " + word)));
        }
        return node;
    }

    private static int change(CommandContext<CommandSourceStack> ctx, java.util.function.Consumer<Settings> edit, String done) {
        Settings changed = VillagerSleep.settings().copy();
        edit.accept(changed);
        try {
            VillagerSleep.change(changed);
        } catch (IOException e) {
            dev.liskov.extras.LiskovExtrasMod.LOG.error("[Liskov Extras] Could not save the villager settings", e);
            return fail(ctx, "Not changed, the settings could not be saved: " + e.getMessage());
        }
        String missing = changed.active() ? Hooks.unavailable() : null;
        reply(ctx, missing == null ? done : done + ". Sleeping is unavailable, " + missing, true);
        return Command.SINGLE_SUCCESS;
    }

    private static int notBuilt(CommandContext<CommandSourceStack> ctx, String feature) {
        return fail(ctx, feature + " is not part of this version yet.");
    }

    private static int addArea(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        String name = StringArgumentType.getString(ctx, "name");
        var a = BlockPosArgument.getBlockPos(ctx, "pos1");
        var b = BlockPosArgument.getBlockPos(ctx, "pos2");
        if (VillagerSleep.settings().exemptAreas.stream().anyMatch(area -> area.name().equals(name)))
            return fail(ctx, "An area named " + name + " already exists.");
        var area = new Settings.Area(name, ctx.getSource().getLevel().dimension().identifier().toString(),
                a.getX(), a.getY(), a.getZ(), b.getX(), b.getY(), b.getZ());
        return change(ctx, s -> s.exemptAreas.add(area), "Villagers in " + name + " never sleep");
    }

    private static int removeArea(CommandContext<CommandSourceStack> ctx) {
        String name = StringArgumentType.getString(ctx, "name");
        if (VillagerSleep.settings().exemptAreas.stream().noneMatch(area -> area.name().equals(name)))
            return fail(ctx, "There is no area named " + name + ".");
        return change(ctx, s -> s.exemptAreas.removeIf(area -> area.name().equals(name)), "Removed area " + name);
    }

    private static int listAreas(CommandContext<CommandSourceStack> ctx) {
        var areas = VillagerSleep.settings().exemptAreas;
        if (areas.isEmpty()) reply(ctx, "No exempt areas.", false);
        for (var a : areas)
            reply(ctx, "%s: %s, %d %d %d to %d %d %d".formatted(a.name(), a.dimension(),
                    a.x1(), a.y1(), a.z1(), a.x2(), a.y2(), a.z2()), false);
        return areas.size();
    }

    private static int status(CommandContext<CommandSourceStack> ctx) {
        Settings s = VillagerSleep.settings();
        reply(ctx, "Master %s, sleeping %s, farmers may sleep %s, kept awake: bed owners %s, food carriers %s".formatted(
                word(s.enabled), word(s.sleeping), word(s.sleepingFarmers),
                word(s.keepBedOwnersAwake), word(s.keepFoodCarriersAwake)), false);
        String missing = Hooks.unavailable();
        if (missing != null) reply(ctx, "Sleeping unavailable, " + missing, false);
        reply(ctx, "Not in this version: failed-searches, shared-scans, pushing", false);
        List<Villager> loaded = new ArrayList<>();
        for (ServerLevel level : ctx.getSource().getServer().getAllLevels())
            level.getEntities(EntityTypes.VILLAGER, v -> true, loaded);
        int asleep = VillagerSleep.asleep();
        reply(ctx, "Asleep %d, awake %d, exempt areas %d".formatted(asleep, loaded.size() - asleep, s.exemptAreas.size()), false);
        var counts = VillagerSleep.HISTORY.counts(ctx.getSource().getServer().overworld().getGameTime());
        reply(ctx, "Wake-ups in the last minute: " + (counts.isEmpty() ? "none" : counts.toString().toLowerCase()), false);
        return asleep;
    }

    private static int why(CommandContext<CommandSourceStack> ctx, Entity target) {
        if (!(target instanceof Villager v)) return fail(ctx, "Look at a villager within " + (int) LOOK_RANGE + " blocks.");
        Settings s = VillagerSleep.settings();
        Sleep sleep = VillagerSleep.of(v);
        String missing = Hooks.unavailable();
        String answer;
        if (sleep.asleep) answer = "Asleep.";
        else if (!s.active()) answer = "Awake: sleeping is switched off.";
        else if (missing != null) answer = "Awake: sleeping is unavailable, " + missing;
        else answer = "Awake: " + sleep.reason + "."
                + (sleep.wokenBy == null ? "" : " Last woken by: " + sleep.wokenBy.name().toLowerCase() + ".");
        reply(ctx, answer, false);
        return sleep.asleep ? 1 : 0;
    }

    /** Ignores blocks, because villagers are usually looked at across their workstation or through glass. */
    private static Entity lookedAt(ServerPlayer player) {
        Vec3 eye = player.getEyePosition(), reach = player.getViewVector(1.0F).scale(LOOK_RANGE);
        AABB search = player.getBoundingBox().expandTowards(reach).inflate(1.0);
        EntityHitResult hit = ProjectileUtil.getEntityHitResult(player, eye, eye.add(reach), search,
                e -> e instanceof Villager, LOOK_RANGE * LOOK_RANGE);
        return hit == null ? null : hit.getEntity();
    }

    private static String word(boolean on) { return on ? "on" : "off"; }

    private static void reply(CommandContext<CommandSourceStack> ctx, String text, boolean tellOperators) {
        ctx.getSource().sendSuccess(() -> Component.literal(PREFIX + text), tellOperators);
    }

    private static int fail(CommandContext<CommandSourceStack> ctx, String text) {
        ctx.getSource().sendFailure(Component.literal(PREFIX + text));
        return 0;
    }
}
