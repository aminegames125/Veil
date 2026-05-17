package me.threefour.veil.command;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import me.threefour.veil.data.AccessLogEntry;
import me.threefour.veil.data.DoorNode;
import me.threefour.veil.data.VeilAccessLog;
import me.threefour.veil.data.VeilDataManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import me.threefour.veil.Veil;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.block.DoorBlock;
import net.minecraft.block.BlockState;
import net.minecraft.state.property.Properties;
import net.minecraft.block.enums.DoubleBlockHalf;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;

import static net.minecraft.server.command.CommandManager.argument;
import static net.minecraft.server.command.CommandManager.literal;

/** Builds the {@code /veil log} subcommand tree. */
public final class VeilLogCommands {

    private VeilLogCommands() {}

    private static final SimpleDateFormat DATE_FMT = new SimpleDateFormat("MM-dd HH:mm");
    private static final int DEFAULT_COUNT = 10;
    private static final int MAX_COUNT = 50;

    /** Pending clear confirmation — stores the admin UUID that typed /veil log clear. */
    private static final java.util.Set<String> pendingClear = java.util.concurrent.ConcurrentHashMap.newKeySet();

    public static LiteralArgumentBuilder<ServerCommandSource> build() {
        return literal("log")
            // /veil log  (default 10 entries for targeted node)
            .executes(ctx -> cmdNodeLog(ctx, DEFAULT_COUNT))
            // /veil log <count>
            .then(argument("count", IntegerArgumentType.integer(1, MAX_COUNT))
                .executes(ctx -> cmdNodeLog(ctx, IntegerArgumentType.getInteger(ctx, "count"))))
            // /veil log player <playerName>
            .then(literal("player")
                .then(argument("playerName", StringArgumentType.word())
                    .executes(VeilLogCommands::cmdPlayerLog)))
            // /veil log clear  — op only, requires confirm
            .then(literal("clear")
                .requires(src -> src.hasPermissionLevel(2))
                .executes(VeilLogCommands::cmdClear)
                .then(literal("confirm")
                    .requires(src -> src.hasPermissionLevel(2))
                    .executes(VeilLogCommands::cmdClearConfirm)));
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private static DoorNode getTargetedNode(ServerPlayerEntity player) {
        HitResult hit = player.raycast(5.0, 0.0F, false);
        if (hit.getType() != HitResult.Type.BLOCK) return null;
        BlockPos pos = ((BlockHitResult) hit).getBlockPos();
        BlockState state = player.getServerWorld().getBlockState(pos);
        if (!(state.getBlock() instanceof DoorBlock)) return null;
        if (state.contains(Properties.DOUBLE_BLOCK_HALF)
                && state.get(Properties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER) {
            pos = pos.down();
        }
        String worldId = player.getServerWorld().getRegistryKey().getValue().toString();
        return VeilDataManager.get().getNodeAt(worldId, pos);
    }

    private static net.minecraft.text.MutableText formatEntry(AccessLogEntry e) {
        String time = DATE_FMT.format(new Date(e.timestamp));
        net.minecraft.text.MutableText auth = switch (e.authMethod) {
            case "owner" -> Text.literal("owner").styled(s -> s.withColor(0xFFD700)); // Gold
            case "trusted" -> Text.literal("trusted").styled(s -> s.withColor(0x00FF88)); // Green
            case "key" -> Text.literal("key").styled(s -> s.withColor(0x00FFE0)); // Teal/Cyan
            default -> Text.literal(e.authMethod).styled(s -> s.withColor(0x888888));
        };
        return Text.literal("  " + time + " ").styled(s -> s.withColor(0xBBBBBB))
            .append(Text.literal(e.playerName).styled(s -> s.withColor(0xFFFFFF)))
            .append(Text.literal(" [").styled(s -> s.withColor(0x888888)))
            .append(auth)
            .append(Text.literal("] ").styled(s -> s.withColor(0x888888)))
            .append(Text.literal("→ ").styled(s -> s.withColor(0xBBBBBB)))
            .append(Text.literal(e.destinationNodeId.substring(0, 8) + "…").styled(s -> s.withColor(0xFFFFFF)));
    }

    // ── commands ─────────────────────────────────────────────────────────────

    private static int cmdNodeLog(CommandContext<ServerCommandSource> ctx, int count)
            throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerCommandSource src = ctx.getSource();
        ServerPlayerEntity player = src.getPlayerOrThrow();

        DoorNode node = getTargetedNode(player);
        if (node == null) { src.sendError(Veil.error("Look at a registered Veil door.")); return 0; }
        if (!node.isOwner(player.getUuid())) { src.sendError(Veil.error("Only the door owner can view the log.")); return 0; }

        List<AccessLogEntry> entries = VeilAccessLog.get().getLastEntriesForNode(node.nodeId, count);
        if (entries.isEmpty()) {
            src.sendFeedback(() -> Veil.prefix().append(Veil.info("No crossings logged for this door.")), false);
            return 0;
        }

        net.minecraft.text.MutableText msg = Veil.brand("[Veil Log]").append(" ").append(Text.literal("Last " + entries.size() + " crossing(s):\n").styled(s -> s.withColor(0xFFFFFF)));
        for (AccessLogEntry e : entries) msg.append(formatEntry(e)).append("\n");
        
        src.sendFeedback(() -> msg, false);
        return 1;
    }

    private static int cmdPlayerLog(CommandContext<ServerCommandSource> ctx)
            throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerCommandSource src = ctx.getSource();
        ServerPlayerEntity owner = src.getPlayerOrThrow();
        String playerName = StringArgumentType.getString(ctx, "playerName");

        // Resolve player name to UUID via online players first, else search log
        String targetUuid = null;
        ServerPlayerEntity online = src.getServer().getPlayerManager().getPlayer(playerName);
        if (online != null) targetUuid = online.getUuid().toString();

        if (targetUuid == null) {
            src.sendError(Veil.error("Player not found: " + playerName)); return 0;
        }

        final String uuid = targetUuid;
        List<AccessLogEntry> entries = VeilAccessLog.get().getLastEntriesForPlayer(uuid, owner.getUuid().toString(), 10);

        if (entries.isEmpty()) {
            src.sendFeedback(() -> Veil.prefix().append(Veil.info("No crossings found for " + playerName)), false);
            return 0;
        }

        net.minecraft.text.MutableText msg = Veil.brand("[Veil Log]").append(" ").append(Text.literal("Crossings by " + playerName + ":\n").styled(s -> s.withColor(0xFFFFFF)));
        for (AccessLogEntry e : entries) msg.append(formatEntry(e)).append("\n");
        
        src.sendFeedback(() -> msg, false);
        return 1;
    }

    private static int cmdClear(CommandContext<ServerCommandSource> ctx) {
        ServerCommandSource src = ctx.getSource();
        String id = src.getName();
        pendingClear.add(id);
        src.sendFeedback(() -> Veil.error("This will permanently clear the entire access log. Type /veil log clear confirm to proceed."), false);
        return 1;
    }

    private static int cmdClearConfirm(CommandContext<ServerCommandSource> ctx) {
        ServerCommandSource src = ctx.getSource();
        String id = src.getName();
        if (!pendingClear.remove(id)) {
            src.sendError(Veil.error("Type /veil log clear first.")); return 0;
        }
        VeilAccessLog.get().clearLog();
        src.sendFeedback(() -> Veil.prefix().append(Text.literal("Access log cleared.")), false);
        return 1;
    }
}
