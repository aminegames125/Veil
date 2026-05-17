package me.threefour.veil.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import me.threefour.veil.Veil;
import me.threefour.veil.command.VeilKeyCommands;
import me.threefour.veil.command.VeilLogCommands;
import me.threefour.veil.data.DoorLink;
import me.threefour.veil.data.DoorNode;
import me.threefour.veil.data.VeilDataManager;
import me.threefour.veil.permission.VeilPermissions;
import net.minecraft.command.argument.BlockPosArgumentType;
import net.minecraft.command.argument.EntityArgumentType;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.block.DoorBlock;
import net.minecraft.block.BlockState;
import net.minecraft.state.property.Properties;
import net.minecraft.block.enums.DoubleBlockHalf;

import java.util.Optional;

import static net.minecraft.server.command.CommandManager.argument;
import static net.minecraft.server.command.CommandManager.literal;

public final class VeilCommands {

    private VeilCommands() {}

    public static void register(CommandDispatcher<ServerCommandSource> dispatcher) {
        dispatcher.register(
            literal("veil")
                .requires(src -> src.isExecutedByPlayer())

                // /veil register
                .then(literal("register")
                    .executes(VeilCommands::cmdRegister))

                // /veil unregister
                .then(literal("unregister")
                    .executes(VeilCommands::cmdUnregister))

                // /veil link <destinationNodeId>
                .then(literal("link")
                    .then(argument("destinationNodeId", StringArgumentType.string())
                        .suggests((ctx, builder) -> {
                            for (DoorNode n : VeilDataManager.get().getAllNodes()) {
                                builder.suggest(n.nodeId);
                            }
                            return builder.buildFuture();
                        })
                        .executes(VeilCommands::cmdLink)))

                // /veil unlink
                .then(literal("unlink")
                    .executes(VeilCommands::cmdUnlink))

                // /veil trust <player>
                .then(literal("trust")
                    .then(argument("player", EntityArgumentType.player())
                        .executes(VeilCommands::cmdTrust)))

                // /veil revoke <player>
                .then(literal("revoke")
                    .then(argument("player", EntityArgumentType.player())
                        .executes(VeilCommands::cmdRevoke)))

                // /veil disable
                .then(literal("disable")
                    .executes(VeilCommands::cmdDisable))

                // /veil enable
                .then(literal("enable")
                    .executes(VeilCommands::cmdEnable))

                // /veil status
                .then(literal("status")
                    .executes(VeilCommands::cmdStatus))

                // /veil inspect <pos>  — admin only
                .then(literal("inspect")
                    .requires(src -> src.hasPermissionLevel(2))
                    .then(argument("pos", BlockPosArgumentType.blockPos())
                        .executes(VeilCommands::cmdInspect)))

                // /veil key — v2 key management
                .then(VeilKeyCommands.build())

                // /veil log — v2 access log
                .then(VeilLogCommands.build())
        );
    }

    private static String worldId(ServerCommandSource src) {
        return src.getWorld().getRegistryKey().getValue().toString();
    }

    private static BlockPos getTargetedDoorPos(ServerPlayerEntity player) {
        HitResult hit = player.raycast(5.0, 0.0F, false);
        if (hit.getType() == HitResult.Type.BLOCK) {
            BlockPos pos = ((BlockHitResult) hit).getBlockPos();
            BlockState state = player.getServerWorld().getBlockState(pos);
            if (state.getBlock() instanceof DoorBlock) {
                if (state.contains(Properties.DOUBLE_BLOCK_HALF) &&
                    state.get(Properties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER) {
                    return pos.down();
                }
                return pos;
            }
        }
        return null;
    }

    private static DoorNode getTargetedNode(ServerPlayerEntity player) {
        BlockPos pos = getTargetedDoorPos(player);
        if (pos == null) return null;
        return VeilDataManager.get().getNodeAt(player.getServerWorld().getRegistryKey().getValue().toString(), pos);
    }

    private static boolean requireOwnership(ServerCommandSource src, DoorNode node) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        if (!VeilPermissions.canManage(src.getPlayerOrThrow(), node)) {
            src.sendError(Veil.error("You don't have permission to manage that door."));
            return false;
        }
        return true;
    }

    private static int cmdRegister(CommandContext<ServerCommandSource> ctx) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerCommandSource src = ctx.getSource();
        ServerPlayerEntity player = src.getPlayerOrThrow();

        BlockPos pos = getTargetedDoorPos(player);
        if (pos == null) {
            src.sendError(Veil.error("You must be looking at a door block (within 5 blocks)."));
            return 0;
        }

        DoorNode existing = VeilDataManager.get().getNodeAt(worldId(src), pos);
        if (existing != null) {
            src.sendError(Veil.error("A Veil node already exists at that position."));
            return 0;
        }

        BlockState state = player.getServerWorld().getBlockState(pos);
        DoorNode node = VeilDataManager.get().registerNode(worldId(src), pos, player.getUuid());
        node.blockId = net.minecraft.registry.Registries.BLOCK.getId(state.getBlock()).toString();
        node.facing = state.get(net.minecraft.state.property.Properties.HORIZONTAL_FACING).asString();
        node.hinge = state.get(net.minecraft.state.property.Properties.DOOR_HINGE).asString();
        VeilDataManager.get().save();
        
        net.minecraft.text.MutableText clickableNode = Veil.brand(node.nodeId).styled(s -> s
            .withClickEvent(new net.minecraft.text.ClickEvent(net.minecraft.text.ClickEvent.Action.SUGGEST_COMMAND, "/veil link " + node.nodeId))
            .withHoverEvent(new net.minecraft.text.HoverEvent(net.minecraft.text.HoverEvent.Action.SHOW_TEXT, Text.literal("§dClick to prepare link command!"))));

        src.sendFeedback(() -> Veil.prefix().append(Text.literal("Door registered. Click Node ID to link: ")).append(clickableNode), false);
        return 1;
    }

    private static int cmdUnregister(CommandContext<ServerCommandSource> ctx) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerCommandSource src = ctx.getSource();
        ServerPlayerEntity player = src.getPlayerOrThrow();

        DoorNode node = getTargetedNode(player);
        if (node == null) { src.sendError(Veil.error("You must be looking at a registered Veil node.")); return 0; }
        if (!requireOwnership(src, node)) return 0;

        VeilDataManager.get().removeNode(node.nodeId);
        src.sendFeedback(() -> Veil.prefix().append(Text.literal("Node unregistered.")), false);
        return 1;
    }

    private static int cmdLink(CommandContext<ServerCommandSource> ctx) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerCommandSource src = ctx.getSource();
        ServerPlayerEntity player = src.getPlayerOrThrow();
        String destNodeId = StringArgumentType.getString(ctx, "destinationNodeId");

        DoorNode srcNode = getTargetedNode(player);
        if (srcNode == null) {
            BlockPos targetedPos = getTargetedDoorPos(player);
            if (targetedPos == null) {
                src.sendError(Veil.error("You must be looking at a door block (within 5 blocks)."));
                return 0;
            }
            // Auto-register!
            BlockState state = player.getServerWorld().getBlockState(targetedPos);
            srcNode = VeilDataManager.get().registerNode(worldId(src), targetedPos, player.getUuid());
            srcNode.blockId = net.minecraft.registry.Registries.BLOCK.getId(state.getBlock()).toString();
            srcNode.facing = state.get(net.minecraft.state.property.Properties.HORIZONTAL_FACING).asString();
            srcNode.hinge = state.get(net.minecraft.state.property.Properties.DOOR_HINGE).asString();
            VeilDataManager.get().save();
            
            final String autoId = srcNode.nodeId;
            src.sendFeedback(() -> Veil.prefix().append(Text.literal("Auto-registered targeted door (Node: ")).append(Veil.brand(autoId)).append(Text.literal(")")), false);
        } else {
            if (!requireOwnership(src, srcNode)) return 0;
        }

        if (srcNode.nodeId.equals(destNodeId)) { src.sendError(Veil.error("Cannot link a door to itself.")); return 0; }

        Optional<DoorNode> destNodeOpt = VeilDataManager.get().getNode(destNodeId);
        if (destNodeOpt.isEmpty()) { src.sendError(Veil.error("Destination node does not exist.")); return 0; }
        DoorNode destNode = destNodeOpt.get();

        if (!srcNode.worldId.equals(destNode.worldId)) { src.sendError(Veil.error("Destination node is in a different world.")); return 0; }
        if (srcNode.defaultLinkId != null) { src.sendError(Veil.error("This node already has a link. Unlink it first.")); return 0; }

        boolean ownsDest = destNode.ownerUuid.equals(player.getUuid().toString());
        boolean bidirectional = ownsDest;

        DoorLink link = VeilDataManager.get().createLink(srcNode.nodeId, destNode.nodeId, bidirectional);
        String type = bidirectional ? "bidirectional" : "one-way";
        
        src.sendFeedback(() -> Veil.prefix()
            .append(Text.literal(type + " link created (ID: "))
            .append(Veil.brand(link.linkId))
            .append(Text.literal(").")), false);
        return 1;
    }

    private static int cmdUnlink(CommandContext<ServerCommandSource> ctx) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerCommandSource src = ctx.getSource();
        ServerPlayerEntity player = src.getPlayerOrThrow();
        
        DoorNode node = getTargetedNode(player);
        if (node == null) { src.sendError(Veil.error("You must be looking at a registered Veil node.")); return 0; }
        if (!requireOwnership(src, node)) return 0;
        if (node.defaultLinkId == null) { src.sendFeedback(() -> Veil.prefix().append(Veil.info("That door has no link.")), false); return 0; }

        VeilDataManager.get().removeLink(node.defaultLinkId);
        src.sendFeedback(() -> Veil.prefix().append(Text.literal("Link removed.")), false);
        return 1;
    }

    private static int cmdTrust(CommandContext<ServerCommandSource> ctx) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerCommandSource src = ctx.getSource();
        ServerPlayerEntity player = src.getPlayerOrThrow();
        ServerPlayerEntity target = EntityArgumentType.getPlayer(ctx, "player");
        
        DoorNode node = getTargetedNode(player);
        if (node == null) { src.sendError(Veil.error("You must be looking at a registered Veil node.")); return 0; }
        if (!requireOwnership(src, node)) return 0;

        node.addTrusted(target.getUuid());
        VeilDataManager.get().save();
        src.sendFeedback(() -> Veil.prefix().append(Veil.brand(target.getName().getString())).append(Text.literal(" added to trusted list.")), false);
        return 1;
    }

    private static int cmdRevoke(CommandContext<ServerCommandSource> ctx) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerCommandSource src = ctx.getSource();
        ServerPlayerEntity player = src.getPlayerOrThrow();
        ServerPlayerEntity target = EntityArgumentType.getPlayer(ctx, "player");
        
        DoorNode node = getTargetedNode(player);
        if (node == null) { src.sendError(Veil.error("You must be looking at a registered Veil node.")); return 0; }
        if (!requireOwnership(src, node)) return 0;

        node.removeTrusted(target.getUuid());
        VeilDataManager.get().save();
        src.sendFeedback(() -> Veil.prefix().append(Veil.brand(target.getName().getString())).append(Text.literal(" removed from trusted list.")), false);
        return 1;
    }

    private static int cmdDisable(CommandContext<ServerCommandSource> ctx) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerCommandSource src = ctx.getSource();
        ServerPlayerEntity player = src.getPlayerOrThrow();
        
        DoorNode node = getTargetedNode(player);
        if (node == null) { src.sendError(Veil.error("You must be looking at a registered Veil node.")); return 0; }
        if (!requireOwnership(src, node)) return 0;
        
        VeilDataManager.get().setNodeActive(node.nodeId, false);
        src.sendFeedback(() -> Veil.prefix().append(Veil.info("Door disabled — behaves as vanilla for everyone.")), false);
        return 1;
    }

    private static int cmdEnable(CommandContext<ServerCommandSource> ctx) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerCommandSource src = ctx.getSource();
        ServerPlayerEntity player = src.getPlayerOrThrow();
        
        DoorNode node = getTargetedNode(player);
        if (node == null) { src.sendError(Veil.error("You must be looking at a registered Veil node.")); return 0; }
        if (!requireOwnership(src, node)) return 0;
        
        VeilDataManager.get().setNodeActive(node.nodeId, true);
        src.sendFeedback(() -> Veil.prefix().append(Text.literal("Door re-enabled.")), false);
        return 1;
    }

    private static int cmdStatus(CommandContext<ServerCommandSource> ctx) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerCommandSource src = ctx.getSource();
        ServerPlayerEntity player = src.getPlayerOrThrow();
        
        DoorNode node = getTargetedNode(player);
        if (node == null) { src.sendError(Veil.error("You must be looking at a registered Veil node.")); return 0; }
        if (!requireOwnership(src, node)) return 0;

        Optional<DoorLink> link = VeilDataManager.get().getActiveLink(node);
        net.minecraft.text.MutableText msg = Veil.brand("[Veil Status]").append("\n");
        msg.append(Text.literal("  Node: ").styled(s -> s.withColor(0xBBBBBB))).append(Text.literal(node.nodeId.substring(0, 8) + "…\n").styled(s -> s.withColor(0xFFFFFF)));
        msg.append(Text.literal("  Active: ").styled(s -> s.withColor(0xBBBBBB))).append(node.active ? Text.literal("Yes\n").styled(s -> s.withColor(0x00FF88)) : Text.literal("No\n").styled(s -> s.withColor(0xFF4444)));
        msg.append(Text.literal("  Trusted: ").styled(s -> s.withColor(0xBBBBBB))).append(Text.literal(node.trustedUuids.size() + " player(s)\n").styled(s -> s.withColor(0xFFFFFF)));
        
        if (link.isPresent()) {
            DoorLink l = link.get();
            msg.append(Text.literal("  Link: ").styled(s -> s.withColor(0xBBBBBB)))
               .append(Text.literal(l.linkId.substring(0, 8) + "… → dest " + l.destinationNodeId.substring(0, 8) + "…").styled(s -> s.withColor(0xFFFFFF)));
            if (l.broken) msg.append(Veil.error(" [BROKEN]"));
        } else {
            msg.append(Text.literal("  Link: ").styled(s -> s.withColor(0xBBBBBB)))
               .append(Veil.info("None"));
        }
        
        src.sendFeedback(() -> msg, false);
        return 1;
    }

    private static int cmdInspect(CommandContext<ServerCommandSource> ctx) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerCommandSource src = ctx.getSource();
        BlockPos pos = BlockPosArgumentType.getBlockPos(ctx, "pos");
        DoorNode node = VeilDataManager.get().getNodeAt(worldId(src), pos);
        
        if (node == null) { src.sendError(Veil.error("No Veil node at that position.")); return 0; }

        Optional<DoorLink> link = VeilDataManager.get().getLink(
                node.defaultLinkId != null ? node.defaultLinkId : "");

        net.minecraft.text.MutableText msg = Veil.brand("[Veil Inspect]").append("\n");
        msg.append(Text.literal("  Node: ").styled(s -> s.withColor(0xBBBBBB))).append(Text.literal(node.nodeId + "\n").styled(s -> s.withColor(0xFFFFFF)));
        msg.append(Text.literal("  World: ").styled(s -> s.withColor(0xBBBBBB))).append(Text.literal(node.worldId + "\n").styled(s -> s.withColor(0xFFFFFF)));
        msg.append(Text.literal("  Pos: ").styled(s -> s.withColor(0xBBBBBB))).append(Text.literal(node.x + ", " + node.y + ", " + node.z + "\n").styled(s -> s.withColor(0xFFFFFF)));
        msg.append(Text.literal("  Owner: ").styled(s -> s.withColor(0xBBBBBB))).append(Text.literal(node.ownerUuid + "\n").styled(s -> s.withColor(0xFFFFFF)));
        msg.append(Text.literal("  Trusted: ").styled(s -> s.withColor(0xBBBBBB))).append(Text.literal(String.join(", ", node.trustedUuids) + "\n").styled(s -> s.withColor(0xFFFFFF)));
        msg.append(Text.literal("  Active: ").styled(s -> s.withColor(0xBBBBBB))).append(Text.literal(String.valueOf(node.active) + "\n").styled(s -> s.withColor(0xFFFFFF)));
        msg.append(Text.literal("  DefaultLink: ").styled(s -> s.withColor(0xBBBBBB))).append(Text.literal(node.defaultLinkId != null ? node.defaultLinkId : "none").styled(s -> s.withColor(0xFFFFFF)));
        
        link.ifPresent(l -> msg.append(Text.literal("\n  Link broken: ").styled(s -> s.withColor(0xBBBBBB))).append(Text.literal(String.valueOf(l.broken)).styled(s -> s.withColor(0xFFFFFF)))
                               .append(Text.literal(", enabled: ").styled(s -> s.withColor(0xBBBBBB))).append(Text.literal(String.valueOf(l.enabled)).styled(s -> s.withColor(0xFFFFFF))));
        
        src.sendFeedback(() -> msg, false);
        return 1;
    }
}
