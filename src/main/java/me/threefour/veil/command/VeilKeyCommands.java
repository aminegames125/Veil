package me.threefour.veil.command;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import me.threefour.veil.data.*;
import net.minecraft.command.argument.EntityArgumentType;
import net.minecraft.item.ItemStack;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import me.threefour.veil.Veil;

import java.text.SimpleDateFormat;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static net.minecraft.server.command.CommandManager.argument;
import static net.minecraft.server.command.CommandManager.literal;

/** Builds the {@code /veil key} subcommand tree. */
public final class VeilKeyCommands {

    private VeilKeyCommands() {}

    private static final SimpleDateFormat DATE_FMT = new SimpleDateFormat("yyyy-MM-dd HH:mm");
    private static final Pattern DURATION = Pattern.compile("^(\\d+)([hHdDmM])$");

    public static LiteralArgumentBuilder<ServerCommandSource> build() {
        return literal("key")
            .then(literal("issue")
                .then(argument("player", EntityArgumentType.player())
                    .executes(ctx -> cmdIssue(ctx, null, null, null))
                    .then(argument("flags", StringArgumentType.greedyString())
                        .executes(ctx -> cmdIssue(ctx,
                            StringArgumentType.getString(ctx, "flags"), null, null)))))
            .then(literal("revoke")
                .then(argument("keyId", StringArgumentType.word())
                    .executes(VeilKeyCommands::cmdRevoke)))
            .then(literal("fork")
                .then(argument("keyId", StringArgumentType.word())
                    .then(argument("player", EntityArgumentType.player())
                        .executes(ctx -> cmdFork(ctx, null))
                        .then(argument("flags", StringArgumentType.greedyString())
                            .executes(ctx -> cmdFork(ctx,
                                StringArgumentType.getString(ctx, "flags")))))))
            .then(literal("list")
                .executes(VeilKeyCommands::cmdList))
            .then(literal("info")
                .then(argument("keyId", StringArgumentType.word())
                    .executes(VeilKeyCommands::cmdInfo)));
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    /** Parse a greedy flags string for --expires and --uses and --type. */
    private static class Flags {
        String type = null;
        Long expiryTimestamp = null;
        Integer uses = null;
        String error = null;
    }

    private static Flags parseFlags(String raw) {
        Flags f = new Flags();
        if (raw == null) return f;
        String[] parts = raw.split("\\s+");
        for (int i = 0; i < parts.length; i++) {
            switch (parts[i]) {
                case "--type" -> { if (++i < parts.length) f.type = parts[i]; }
                case "--expires" -> {
                    if (++i < parts.length) {
                        Long ms = parseDuration(parts[i]);
                        if (ms == null) { f.error = "Invalid duration: " + parts[i] + " (use e.g. 24h, 7d, 30m)"; return f; }
                        f.expiryTimestamp = System.currentTimeMillis() + ms;
                    }
                }
                case "--uses" -> {
                    if (++i < parts.length) {
                        try { f.uses = Integer.parseInt(parts[i]); }
                        catch (NumberFormatException e) { f.error = "Invalid uses count: " + parts[i]; return f; }
                        if (f.uses <= 0) { f.error = "--uses must be a positive integer"; return f; }
                    }
                }
            }
        }
        return f;
    }

    private static Long parseDuration(String s) {
        Matcher m = DURATION.matcher(s);
        if (!m.matches()) return null;
        long n = Long.parseLong(m.group(1));
        return switch (m.group(2).toLowerCase()) {
            case "h" -> n * 3600_000L;
            case "d" -> n * 86400_000L;
            case "m" -> n * 60_000L;
            default -> null;
        };
    }

    private static DoorNode getTargetedNode(ServerPlayerEntity player) {
        net.minecraft.util.hit.HitResult hit = player.raycast(5.0, 0.0F, false);
        if (hit.getType() != net.minecraft.util.hit.HitResult.Type.BLOCK) return null;
        net.minecraft.util.math.BlockPos pos = ((net.minecraft.util.hit.BlockHitResult) hit).getBlockPos();
        net.minecraft.block.BlockState state = player.getServerWorld().getBlockState(pos);
        if (!(state.getBlock() instanceof net.minecraft.block.DoorBlock)) return null;
        if (state.contains(net.minecraft.state.property.Properties.DOUBLE_BLOCK_HALF)
                && state.get(net.minecraft.state.property.Properties.DOUBLE_BLOCK_HALF)
                == net.minecraft.block.enums.DoubleBlockHalf.UPPER) {
            pos = pos.down();
        }
        String worldId = player.getServerWorld().getRegistryKey().getValue().toString();
        return VeilDataManager.get().getNodeAt(worldId, pos);
    }

    private static String destLabel(String nodeId) {
        return VeilDataManager.get().getNode(nodeId)
            .map(n -> n.x + "," + n.y + "," + n.z)
            .orElse(nodeId.substring(0, 8) + "…");
    }

    // ── command handlers ──────────────────────────────────────────────────────

    private static int cmdIssue(CommandContext<ServerCommandSource> ctx, String rawFlags,
                                 String ignoredA, String ignoredB) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerCommandSource src = ctx.getSource();
        ServerPlayerEntity issuer = src.getPlayerOrThrow();
        ServerPlayerEntity target = EntityArgumentType.getPlayer(ctx, "player");

        DoorNode node = getTargetedNode(issuer);
        if (node == null) { src.sendError(Veil.error("Look at a registered Veil door.")); return 0; }
        if (!node.isOwner(issuer.getUuid())) { src.sendError(Veil.error("Only the door owner can issue keys.")); return 0; }

        Flags f = parseFlags(rawFlags);
        if (f.error != null) { src.sendError(Veil.error(f.error)); return 0; }

        VeilKey key = new VeilKey();
        key.keyId = UUID.randomUUID().toString();
        key.validationToken = UUID.randomUUID().toString();
        key.ownerUuid = issuer.getUuid().toString();
        key.allowedPlayerUuid = target.getUuid().toString();
        key.sourceNodeId = node.nodeId;

        // Key must route somewhere — use default link dest, or fail
        DoorLink link = VeilDataManager.get().getActiveLink(node).orElse(null);
        if (link == null) { src.sendError(Veil.error("This door has no active link. Link it first.")); return 0; }
        key.destinationNodeId = link.destinationNodeId;

        key.expiryTimestamp = f.expiryTimestamp;
        key.usesRemaining = f.uses;

        // Infer or use explicit display type
        if (f.type != null) {
            key.displayType = switch (f.type.toLowerCase()) {
                case "guest" -> "Guest Key";
                case "return" -> "Return Key";
                case "oneuse" -> "One-Use Key";
                case "timed" -> "Timed Key";
                default -> "Personal Key";
            };
        } else {
            key.displayType = VeilKeyItem.inferDisplayType(key);
        }

        VeilDataManager.get().registerKey(key);

        String destLabel = destLabel(key.destinationNodeId);
        ItemStack item = VeilKeyItem.createKeyItem(key, destLabel);
        if (!issuer.getInventory().insertStack(item)) {
            issuer.dropItem(item, false);
        }

        src.sendFeedback(() -> Veil.prefix()
            .append(Text.literal("Key issued for "))
            .append(Veil.brand(target.getName().getString()))
            .append(Text.literal(". Key ID: "))
            .append(Veil.brand(key.keyId))
            .append(Text.literal(". Hand it to them directly.")), false);
        return 1;
    }

    private static int cmdRevoke(CommandContext<ServerCommandSource> ctx) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerCommandSource src = ctx.getSource();
        ServerPlayerEntity player = src.getPlayerOrThrow();
        String keyId = StringArgumentType.getString(ctx, "keyId");

        Optional<VeilKey> keyOpt = VeilDataManager.get().getKey(keyId);
        if (keyOpt.isEmpty()) { src.sendError(Veil.error("Key not found: " + keyId)); return 0; }
        VeilKey key = keyOpt.get();

        // Verify ownership
        Optional<DoorNode> nodeOpt = VeilDataManager.get().getNode(key.sourceNodeId);
        boolean isOwner = nodeOpt.map(n -> n.isOwner(player.getUuid())).orElse(false);
        boolean isAdmin = src.hasPermissionLevel(2);
        if (!isOwner && !isAdmin) { src.sendError(Veil.error("You don't own the door this key was issued for.")); return 0; }

        if (key.revoked) { src.sendFeedback(() -> Veil.prefix().append(Veil.info("That key is already revoked.")), false); return 0; }

        VeilDataManager.get().revokeKeyCascade(keyId);
        VeilDataManager.get().save();
        src.sendFeedback(() -> Veil.prefix().append(Text.literal("Key revoked (cascade applied to all forks).")), false);
        return 1;
    }

    private static int cmdFork(CommandContext<ServerCommandSource> ctx, String rawFlags) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerCommandSource src = ctx.getSource();
        ServerPlayerEntity issuer = src.getPlayerOrThrow();
        String parentId = StringArgumentType.getString(ctx, "keyId");
        ServerPlayerEntity target = EntityArgumentType.getPlayer(ctx, "player");

        Optional<VeilKey> parentOpt = VeilDataManager.get().getKey(parentId);
        if (parentOpt.isEmpty()) { src.sendError(Veil.error("Parent key not found.")); return 0; }
        VeilKey parent = parentOpt.get();

        // Parent must not be revoked or expired
        if (!parent.isValid()) { src.sendError(Veil.error("Parent key is no longer valid.")); return 0; }

        // Issuer must own the source door
        Optional<DoorNode> nodeOpt = VeilDataManager.get().getNode(parent.sourceNodeId);
        if (nodeOpt.isEmpty() || !nodeOpt.get().isOwner(issuer.getUuid())) {
            src.sendError(Veil.error("You don't own the door this key was issued for.")); return 0;
        }

        Flags f = parseFlags(rawFlags);
        if (f.error != null) { src.sendError(Veil.error(f.error)); return 0; }

        // Constraint enforcement — fork cannot be more permissive than parent
        if (f.expiryTimestamp != null && parent.expiryTimestamp != null
                && f.expiryTimestamp > parent.expiryTimestamp) {
            src.sendError(Veil.error("Forked key expiry cannot be later than parent's.")); return 0;
        }
        if (f.uses != null && parent.usesRemaining != null && f.uses > parent.usesRemaining) {
            src.sendError(Veil.error("Forked key uses cannot exceed parent's remaining uses.")); return 0;
        }

        VeilKey fork = new VeilKey();
        fork.keyId = UUID.randomUUID().toString();
        fork.validationToken = UUID.randomUUID().toString();
        fork.ownerUuid = issuer.getUuid().toString();
        fork.allowedPlayerUuid = target.getUuid().toString();
        fork.sourceNodeId = parent.sourceNodeId;
        fork.destinationNodeId = parent.destinationNodeId;
        fork.parentKeyId = parentId;
        fork.expiryTimestamp = f.expiryTimestamp != null ? f.expiryTimestamp : parent.expiryTimestamp;
        fork.usesRemaining = f.uses != null ? f.uses : parent.usesRemaining;
        fork.displayType = VeilKeyItem.inferDisplayType(fork);

        VeilDataManager.get().registerKey(fork);
        String destLabel = destLabel(fork.destinationNodeId);
        ItemStack item = VeilKeyItem.createKeyItem(fork, destLabel);
        if (!issuer.getInventory().insertStack(item)) issuer.dropItem(item, false);

        src.sendFeedback(() -> Veil.prefix()
            .append(Text.literal("Forked key issued for "))
            .append(Veil.brand(target.getName().getString()))
            .append(Text.literal(". Key ID: "))
            .append(Veil.brand(fork.keyId)), false);
        return 1;
    }

    private static int cmdList(CommandContext<ServerCommandSource> ctx) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerCommandSource src = ctx.getSource();
        ServerPlayerEntity player = src.getPlayerOrThrow();

        DoorNode node = getTargetedNode(player);
        if (node == null) { src.sendError(Veil.error("Look at a registered Veil door.")); return 0; }
        if (!node.isOwner(player.getUuid())) { src.sendError(Veil.error("Only the door owner can list keys.")); return 0; }

        List<VeilKey> keys = VeilDataManager.get().getKeysForSourceNode(node.nodeId);
        long now = System.currentTimeMillis();
        List<VeilKey> active = keys.stream()
            .filter(k -> !k.revoked && (k.expiryTimestamp == null || now < k.expiryTimestamp)
                && (k.usesRemaining == null || k.usesRemaining > 0))
            .toList();

        if (active.isEmpty()) {
            src.sendFeedback(() -> Veil.prefix().append(Veil.info("No active keys for this door.")), false);
            return 0;
        }

        net.minecraft.text.MutableText msg = Veil.brand("[Veil Keys]").append(" ").append(Text.literal(active.size() + " active key(s):\n").styled(s -> s.withColor(0xFFFFFF)));
        for (VeilKey k : active) {
            msg.append(Text.literal("  • ").styled(s -> s.withColor(0xBBBBBB)))
               .append(Text.literal(k.keyId.substring(0, 8) + "… ").styled(s -> s.withColor(0xFFFFFF)))
               .append(Text.literal("→ ").styled(s -> s.withColor(0xBBBBBB)))
               .append(Text.literal(k.allowedPlayerUuid.substring(0, 8) + "…").styled(s -> s.withColor(0xFFFFFF)))
               .append(Text.literal(" [" + k.displayType + "]").styled(s -> s.withColor(0x888888)));
            if (k.expiryTimestamp != null) msg.append(Text.literal(" exp: " + DATE_FMT.format(new Date(k.expiryTimestamp))).styled(s -> s.withColor(0xFFD700)));
            if (k.usesRemaining != null) msg.append(Text.literal(" uses: " + k.usesRemaining).styled(s -> s.withColor(0x00FFE0)));
            msg.append("\n");
        }
        
        src.sendFeedback(() -> msg, false);
        return 1;
    }

    private static int cmdInfo(CommandContext<ServerCommandSource> ctx) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerCommandSource src = ctx.getSource();
        ServerPlayerEntity player = src.getPlayerOrThrow();
        String keyId = StringArgumentType.getString(ctx, "keyId");

        Optional<VeilKey> keyOpt = VeilDataManager.get().getKey(keyId);
        if (keyOpt.isEmpty()) { src.sendError(Veil.error("Key not found.")); return 0; }
        VeilKey k = keyOpt.get();

        // Owner or admin can inspect
        Optional<DoorNode> nodeOpt = VeilDataManager.get().getNode(k.sourceNodeId);
        boolean isOwner = nodeOpt.map(n -> n.isOwner(player.getUuid())).orElse(false);
        if (!isOwner && !src.hasPermissionLevel(2)) {
            src.sendError(Veil.error("You can only inspect keys you issued.")); return 0;
        }

        net.minecraft.text.MutableText msg = Veil.brand("[Veil Key Info]").append("\n");
        msg.append(Text.literal("  ID: ").styled(s -> s.withColor(0xBBBBBB))).append(Text.literal(k.keyId + "\n").styled(s -> s.withColor(0xFFFFFF)));
        msg.append(Text.literal("  Type: ").styled(s -> s.withColor(0xBBBBBB))).append(Text.literal(k.displayType + "\n").styled(s -> s.withColor(0xFFFFFF)));
        msg.append(Text.literal("  Issued to: ").styled(s -> s.withColor(0xBBBBBB))).append(Text.literal(k.allowedPlayerUuid + "\n").styled(s -> s.withColor(0xFFFFFF)));
        msg.append(Text.literal("  Source: ").styled(s -> s.withColor(0xBBBBBB))).append(Text.literal(k.sourceNodeId.substring(0, 8) + "…\n").styled(s -> s.withColor(0xFFFFFF)));
        msg.append(Text.literal("  Dest: ").styled(s -> s.withColor(0xBBBBBB))).append(Text.literal(k.destinationNodeId.substring(0, 8) + "…\n").styled(s -> s.withColor(0xFFFFFF)));
        msg.append(Text.literal("  Revoked: ").styled(s -> s.withColor(0xBBBBBB))).append(k.revoked ? Text.literal("Yes\n").styled(s -> s.withColor(0xFF4444)) : Text.literal("No\n").styled(s -> s.withColor(0x00FF88)));
        if (k.expiryTimestamp != null) msg.append(Text.literal("  Expires: ").styled(s -> s.withColor(0xBBBBBB))).append(Text.literal(DATE_FMT.format(new Date(k.expiryTimestamp)) + "\n").styled(s -> s.withColor(0xFFD700)));
        if (k.usesRemaining != null) msg.append(Text.literal("  Uses left: ").styled(s -> s.withColor(0xBBBBBB))).append(Text.literal(String.valueOf(k.usesRemaining) + "\n").styled(s -> s.withColor(0x00FFE0)));
        if (k.parentKeyId != null) msg.append(Text.literal("  Parent: ").styled(s -> s.withColor(0xBBBBBB))).append(Text.literal(k.parentKeyId.substring(0, 8) + "…\n").styled(s -> s.withColor(0xFFFFFF)));
        
        src.sendFeedback(() -> msg, false);
        return 1;
    }
}
