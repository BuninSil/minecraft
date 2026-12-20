package dev.buninsil.nexusbuddy.command;

import java.util.Comparator;

import dev.buninsil.nexusbuddy.entity.BuddyEntity;
import dev.buninsil.nexusbuddy.entity.ModEntities;
import dev.buninsil.nexusbuddy.ai.BuddyAI;
import net.minecraft.commands.Commands;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerLevel;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

public final class BuddyCommands {
    private BuddyCommands() {}

    public static void registerCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("buddy")
                .then(Commands.literal("summon").executes(ctx -> summon(ctx.getSource())))
                .then(Commands.literal("follow").executes(ctx -> setFollowing(ctx.getSource(), true)))
                .then(Commands.literal("stay").executes(ctx -> setFollowing(ctx.getSource(), false)))
                .then(Commands.literal("ask")
                        .then(Commands.argument("message", net.minecraft.commands.arguments.MessageArgument.message())
                                .executes(ctx -> ask(ctx.getSource(),
                                        net.minecraft.commands.arguments.MessageArgument.getMessage(ctx, "message").getString()))))
                .then(Commands.literal("status").executes(ctx -> status(ctx.getSource())))
                .then(Commands.literal("inventory").executes(ctx -> inventory(ctx.getSource())))
                .then(Commands.literal("help").executes(ctx -> help(ctx.getSource()))));
    }

    private static int summon(CommandSourceStack source) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        dev.buninsil.nexusbuddy.config.NexusConfig cfg = dev.buninsil.nexusbuddy.config.NexusConfig.load();
        if (!cfg.legacyMobEnabled()) {
            source.sendFailure(net.minecraft.network.chat.Component.literal("Legacy-моб отключён (legacy_mob_enabled=false). Используй второй клиент Nexus Buddy и панель /ui."));
            return 0;
        }
        ServerPlayer player = source.getPlayerOrException();
        ServerLevel level = player.serverLevel();
        BuddyEntity buddy = ModEntities.BUDDY.get().create(level);
        if (buddy == null) {
            source.sendFailure(Component.literal("Не удалось создать напарника."));
            return 0;
        }
        buddy.moveTo(player.getX() + 1.0D, player.getY(), player.getZ() + 1.0D, player.getYRot(), 0.0F);
        buddy.setOwner(player);
        level.addFreshEntity(buddy);
        source.sendSuccess(() -> Component.literal("Нексус подключился к миру. Привет, босс!"), false);
        return 1;
    }

    private static BuddyEntity findBuddy(CommandSourceStack source) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerPlayer player = source.getPlayerOrException();
        return player.serverLevel().getEntitiesOfClass(BuddyEntity.class,
                player.getBoundingBox().inflate(64.0D),
                b -> player.getUUID().equals(b.getOwnerId()))
                .stream().min(Comparator.comparingDouble(player::distanceToSqr)).orElse(null);
    }

    private static int setFollowing(CommandSourceStack source, boolean follow) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        BuddyEntity buddy = findBuddy(source);
        if (buddy == null) {
            source.sendFailure(Component.literal("Я не вижу напарника рядом. Используй /buddy summon."));
            return 0;
        }
        buddy.setFollowing(follow);
        if (!follow) buddy.getNavigation().stop();
        source.sendSuccess(() -> Component.literal(follow ? "Иду за тобой." : "Остаюсь здесь."), false);
        return 1;
    }

    private static int status(CommandSourceStack source) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        BuddyEntity buddy = findBuddy(source);
        if (buddy == null) {
            source.sendFailure(Component.literal("Напарник не найден поблизости."));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("Нексус: " + (buddy.isFollowing() ? "следую за тобой" : "жду здесь")
                + " · здоровье " + Math.round(buddy.getHealth()) + "/" + Math.round(buddy.getMaxHealth())), false);
        return 1;
    }

    private static int ask(CommandSourceStack source, String message) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerPlayer player = source.getPlayerOrException();
        if (message.length() > 500) {
            source.sendFailure(Component.literal("Сообщение слишком длинное. Максимум 500 символов."));
            return 0;
        }
        BuddyAI.ask(player, message);
        return 1;
    }

    private static int inventory(CommandSourceStack source) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerPlayer player = source.getPlayerOrException();
        BuddyEntity buddy = findBuddy(source);
        if (buddy == null) {
            source.sendFailure(Component.literal("Напарник не найден поблизости."));
            return 0;
        }
        int delivered = buddy.deliverItems(player);
        source.sendSuccess(() -> Component.literal("Нексус передал в инвентарь " + delivered
                + " предметов. Если часть не поместилась, она осталась у него."), false);
        return 1;
    }

    private static int help(CommandSourceStack source) {
        source.sendSuccess(() -> Component.literal(
                "Команды: /buddy summon · /buddy follow · /buddy stay · /buddy ask <сообщение> · /buddy status · /buddy inventory"), false);
        return 1;
    }
}
