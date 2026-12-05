package minechatlm;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStartingEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;

public final class ServerEvents {
    private static volatile MinecraftServer SERVER;

    private ServerEvents() {}

    public static MinecraftServer server() {
        return SERVER;
    }

    /** Set by the physical client: stops its local brain before an integrated server takes over the statics. */
    public static volatile Runnable beforeServerStart;

    @SubscribeEvent
    public static void onStarting(ServerStartingEvent event) {
        Runnable hook = beforeServerStart;
        if (hook != null) {
            try { hook.run(); } catch (Exception e) { MineChatLm.LOGGER.warn("[mine-chat-lm] local brain stop failed: {}", e.toString()); }
        }
        SERVER = event.getServer();
        AiConfig.load(event.getServer().getServerDirectory());
        ConversationStore.resetCache();
        Whitelist.loadOrCreate();
        SessionStore.load();
        AskService.start();
        Thread t = new Thread(KnowledgeBase::ensureExtracted, "mine-chat-lm-kb");
        t.setDaemon(true);
        t.start();
        McpSupport.warmAsync();
        CliResolver.warmAsync(AiConfig.get()); // 2.6.3: lookup may spawn bash/wsl; keep it off the server thread
        MineChatLm.LOGGER.info("[mine-chat-lm] {} starting (whitelist={}, cli lookup in background)",
                MineChatLm.VERSION, Whitelist.isEnabled());
    }

    /** 2.6.1: structure tools run against this server's live worldgen (levels exist only after start). */
    @SubscribeEvent
    public static void onStarted(ServerStartedEvent event) {
        MinecraftTradeSnapshot.start(event.getServer().overworld());
        try {
            minechatlm.locate.StructureService.useServer(event.getServer());
        } catch (Exception e) {
            minechatlm.locate.StructureService.unavailable(minechatlm.locate.StructureService.State.ERROR,
                    "結構搜尋初始化失敗：" + e.getClass().getSimpleName());
            MineChatLm.LOGGER.warn("[mine-chat-lm] structure search init failed", e);
        }
    }

    @SubscribeEvent
    public static void onServerTick(net.neoforged.neoforge.event.tick.ServerTickEvent.Post event) {
        Watchdog.beat("Server thread");
    }

    @SubscribeEvent
    public static void onLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        ConversationStore.warmAsync(player.getUUID());
        MinecraftServer server = player.server;
        if (server == null || server.isDedicatedServer()) return;
        if (!player.hasPermissions(Commands.LEVEL_GAMEMASTERS)) return;
        if (Whitelist.contains(player.getUUID())) return;
        Whitelist.add(player.getUUID(), player.getGameProfile().getName());
        MineChatLm.LOGGER.info("[mine-chat-lm] auto-whitelisted integrated host {}",
                player.getGameProfile().getName());
        player.sendSystemMessage(Component.literal(
                "[Mine Chat LM] 單人世界已自動把你加入 AI 白名單，無需重開。可用 F7 開啟聊天與設定。"));
    }

    @SubscribeEvent
    public static void onLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        AskService.closeSession(player.getUUID());
    }

    @SubscribeEvent
    public static void onStopping(ServerStoppingEvent event) {
        TradeSnapshot.stop();
        SessionStore.save();
        AskService.shutdown();
        ConversationStore.flushDisk();
        try { CliResident.shutdown(); } catch (Exception ignored) {}
        KbGateway.stop();
        minechatlm.locate.StructureService.clear();
        SERVER = null;
    }

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        LiteralArgumentBuilder<CommandSourceStack> ai = Commands.literal("ai")
                .executes(ctx -> {
                    ctx.getSource().sendSuccess(() -> Component.literal(
                            "[AI諮詢] 用法：/ai <問題>　／　/ai status　／　/ai reset　／　/ai close　／　/ai clear（或 /ai 清空、/清空）　／　/ai undo"), false);
                    return 1;
                })
                .then(Commands.literal("status").executes(ctx -> {
                    ServerPlayer p = ctx.getSource().getPlayer();
                    if (p == null) {
                        ctx.getSource().sendFailure(Component.literal("請在遊戲裡執行 /ai status。"));
                        return 0;
                    }
                    if (!Whitelist.allows(p)) {
                        ctx.getSource().sendFailure(Component.literal(Whitelist.denyMessage()));
                        return 0;
                    }
                    Chat.answer(ctx.getSource().getServer(), p.getUUID(), AskService.statusOf(p));
                    return 1;
                }))
                .then(Commands.literal("reset").executes(ctx -> playerCommand(ctx, "reset",
                        p -> Chat.info(ctx.getSource().getServer(), p.getUUID(), AskService.reset(p)))))
                .then(Commands.literal("close").executes(ctx -> playerCommand(ctx, "close", p -> {
                    AskService.closeSession(p.getUUID());
                    Chat.info(ctx.getSource().getServer(), p.getUUID(), "已關閉 AI session 並保留對話紀錄。");
                })))
                .then(Commands.literal("clear").executes(ctx -> playerCommand(ctx, "clear",
                        p -> Chat.info(ctx.getSource().getServer(), p.getUUID(), AskService.clearConversation(p)))))
                .then(Commands.literal("清空").executes(ctx -> playerCommand(ctx, "清空",
                        p -> Chat.info(ctx.getSource().getServer(), p.getUUID(), AskService.clearConversation(p)))))
                .then(Commands.literal("undo").executes(ctx -> playerCommand(ctx, "undo",
                        p -> Chat.info(ctx.getSource().getServer(), p.getUUID(), AskService.undoClear(p)))))
                .then(Commands.literal("復原").executes(ctx -> playerCommand(ctx, "復原",
                        p -> Chat.info(ctx.getSource().getServer(), p.getUUID(), AskService.undoClear(p)))))
                .then(Commands.argument("question", StringArgumentType.greedyString()).executes(ctx -> {
                    ServerPlayer p = ctx.getSource().getPlayer();
                    if (p == null) {
                        ctx.getSource().sendFailure(Component.literal("請由玩家執行 /ai <問題>（或 /execute as 玩家 run ai …）。"));
                        return 0;
                    }
                    AskService.ask(ctx.getSource().getServer(), p, StringArgumentType.getString(ctx, "question"));
                    return 1;
                }));
        event.getDispatcher().register(ai);
        event.getDispatcher().register(Commands.literal("清空").executes(ctx -> playerCommand(ctx, "清空",
                p -> Chat.info(ctx.getSource().getServer(), p.getUUID(), AskService.clearConversation(p)))));

        LiteralArgumentBuilder<CommandSourceStack> aiwl = Commands.literal("aiwl")
                .requires(src -> src.hasPermission(Commands.LEVEL_GAMEMASTERS))
                .executes(ctx -> {
                    ctx.getSource().sendSuccess(() -> Component.literal(
                            "/aiwl add <玩家> | remove <玩家或uuid> | list | on | off | reload"), false);
                    return 1;
                })
                .then(Commands.literal("list").executes(ctx -> {
                    Whitelist.list().forEach(line ->
                            ctx.getSource().sendSuccess(() -> Component.literal(line), false));
                    return 1;
                }))
                .then(Commands.literal("on").executes(ctx -> {
                    Whitelist.setEnabled(true);
                    ctx.getSource().sendSuccess(() -> Component.literal("已啟用 AI 白名單。不在名單中的一般玩家會被拒絕；單人開檔玩家與 OP 不受影響。"), true);
                    return 1;
                }))
                .then(Commands.literal("off").executes(ctx -> {
                    Whitelist.setEnabled(false);
                    ctx.getSource().sendSuccess(() -> Component.literal("已關閉 AI 白名單，所有玩家都可使用 /ai。"), true);
                    return 1;
                }))
                .then(Commands.literal("reload").executes(ctx -> {
                    Whitelist.loadOrCreate();
                    ctx.getSource().sendSuccess(() -> Component.literal("已重新讀取 whitelist.json。目前：" +
                            (Whitelist.isEnabled() ? "啟用" : "關閉")), false);
                    return 1;
                }))
                .then(Commands.literal("add").then(Commands.argument("player", StringArgumentType.word()).executes(ctx -> {
                    String name = StringArgumentType.getString(ctx, "player");
                    ServerPlayer online = ctx.getSource().getServer().getPlayerList().getPlayerByName(name);
                    UUID uuid;
                    String storedName;
                    if (online != null) {
                        uuid = online.getUUID();
                        storedName = online.getGameProfile().getName();
                    } else {
                        storedName = name;
                        uuid = offlineUuid(name);
                    }
                    String msg = Whitelist.add(uuid, storedName);
                    ctx.getSource().sendSuccess(() -> Component.literal(msg), true);
                    return 1;
                })))
                .then(Commands.literal("remove").then(Commands.argument("player", StringArgumentType.word()).executes(ctx -> {
                    String q = StringArgumentType.getString(ctx, "player");
                    String msg = Whitelist.remove(q);
                    ctx.getSource().sendSuccess(() -> Component.literal(msg), true);
                    return 1;
                })));
        event.getDispatcher().register(aiwl);
    }

    /** Same algorithm as Java UUID.nameUUIDFromBytes / Minecraft offline-mode profiles. */
    public static UUID offlineUuid(String name) {
        return UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
    }

    private static int playerCommand(com.mojang.brigadier.context.CommandContext<CommandSourceStack> ctx,
                                     String name, java.util.function.Consumer<ServerPlayer> action) {
        ServerPlayer p = ctx.getSource().getPlayer();
        if (p == null) {
            ctx.getSource().sendFailure(Component.literal("請在遊戲裡執行 /ai " + name + "。"));
            return 0;
        }
        if (!Whitelist.allows(p)) {
            ctx.getSource().sendFailure(Component.literal(Whitelist.denyMessage()));
            return 0;
        }
        action.accept(p);
        return 1;
    }
}
