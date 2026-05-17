package me.threefour.veil.portal;

import me.threefour.veil.data.*;
import net.minecraft.block.BlockState;
import net.minecraft.block.DoorBlock;
import net.minecraft.entity.Entity;
import net.minecraft.item.ItemStack;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qouteall.imm_ptl.core.McHelper;
import qouteall.imm_ptl.core.portal.Portal;
import qouteall.imm_ptl.core.api.PortalAPI;
import qouteall.imm_ptl.core.chunk_loading.ChunkLoader;
import qouteall.imm_ptl.core.chunk_loading.DimensionalChunkPos;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.NbtComponent;
import net.minecraft.nbt.NbtCompound;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Manages the lifecycle of Veil portal entities.
 * <p>
 * v2 additions:
 * - Anti-tailgating repulsion (Section 12)
 * - Access log writes on successful crossing (Section 11)
 * - Key use-count decrement and revocation on zero uses (Section 6, 9)
 */
public class VeilPortalManager {

    private static final Logger LOGGER = LoggerFactory.getLogger("Veil/Portal");

    /** Maximum ticks a Veil portal may live before forced removal. */
    private static final int PORTAL_TIMEOUT_TICKS = 300; // 15 seconds at 20 TPS

    private static final double PORTAL_WIDTH = 1.0;
    private static final double PORTAL_HEIGHT = 2.0;

    /** v2: Anti-tailgating repulsion radius in blocks. */
    private static final double REPULSION_RADIUS = 2.0;
    /** v2: Repulsion velocity impulse magnitude in blocks/tick. */
    private static final double REPULSION_IMPULSE = 0.3;

    private static class PortalRecord {
        final UUID portalEntityId;
        final UUID playerUuid;
        final String sourceNodeId;
        final String destNodeId;
        final long spawnTick;
        final ServerWorld world;
        /** v2: auth method used to authorize this crossing. */
        final String authMethod;
        /** v2: key ID if authMethod is "key", null otherwise. */
        final String keyId;
        /** v2: center position of the portal for anti-tailgating checks. */
        final Vec3d portalCenter;
        boolean crossed = false;
        long crossedTick = -1;

        PortalRecord(UUID portal, UUID player, String source, String dest, long tick,
                     ServerWorld w, String authMethod, String keyId, Vec3d portalCenter) {
            this.portalEntityId = portal;
            this.playerUuid = player;
            this.sourceNodeId = source;
            this.destNodeId = dest;
            this.spawnTick = tick;
            this.world = w;
            this.authMethod = authMethod;
            this.keyId = keyId;
            this.portalCenter = portalCenter;
        }
    }

    private final Map<UUID, PortalRecord> trackedPortals = new ConcurrentHashMap<>();
    private final Map<UUID, Map<String, ChunkLoader>> activeChunkLoaders = new ConcurrentHashMap<>();

    private static VeilPortalManager instance;

    public static VeilPortalManager get() {
        if (instance == null) instance = new VeilPortalManager();
        return instance;
    }

    private VeilPortalManager() {}

    /**
     * MVP activation path for owner/trusted players using the default link.
     */
    private void sendDebug(ServerPlayerEntity player, String message) {
        if (player.hasPermissionLevel(2) || player.isCreative()) {
            player.sendMessage(Text.literal("§d[Veil Debug] §e" + message), true);
        }
    }

    private boolean isArrivalSpaceClear(ServerWorld world, BlockPos destPos, Direction doorFacing) {
        BlockPos arrivalBase = destPos.offset(doorFacing);
        BlockPos arrivalTop  = arrivalBase.up();
        
        BlockState baseState = world.getBlockState(arrivalBase);
        BlockState topState = world.getBlockState(arrivalTop);
        
        boolean baseBlocked = !baseState.isAir() && !baseState.getCollisionShape(world, arrivalBase).isEmpty();
        boolean topBlocked = !topState.isAir() && !topState.getCollisionShape(world, arrivalTop).isEmpty();
        
        return !baseBlocked && !topBlocked;
    }

    public boolean tryActivate(ServerPlayerEntity player, DoorNode sourceNode,
                               ServerWorld world, String authMethod, String keyId) {
        if (hasActivePortal(player.getUuid())) {
            sendDebug(player, "Portal already active for player");
            return false; // Check 1: Player already has an active portal
        }

        Optional<DoorLink> linkOpt = VeilDataManager.get().getActiveLink(sourceNode);
        if (linkOpt.isEmpty()) {
            sendDebug(player, "Source door has no active link");
            return false; // Check 2: Node has a link
        }
        DoorLink link = linkOpt.get();

        Optional<DoorNode> destNodeOpt = VeilDataManager.get().getNode(link.destinationNodeId);
        if (destNodeOpt.isEmpty() || !destNodeOpt.get().active) {
            if (destNodeOpt.isEmpty()) {
                VeilDataManager.get().markLinkBroken(link.linkId);
            }
            sendDebug(player, "Destination door is missing or inactive");
            return false; // Check 3: Destination node exists and is active
        }
        DoorNode destNode = destNodeOpt.get();

        if (!destNode.worldId.equals(sourceNode.worldId)) {
            sendDebug(player, "Destination is in a different world");
            return false; // Check 4: Same world
        }

        BlockPos destPos = destNode.getBlockPos();

        // Check 5: Target chunk loaded
        if (!McHelper.isServerChunkFullyLoaded(world, new net.minecraft.util.math.ChunkPos(destPos))) {
            sendDebug(player, "Destination chunk is not loaded");
            if (player.getUuid().toString().equals(sourceNode.ownerUuid)) {
                player.sendMessage(Text.literal("§7[Veil] Destination not ready"), true);
            }
            return false;
        }

        // Check 6: Destination door still exists
        BlockState destState = world.getBlockState(destPos);
        if (!(destState.getBlock() instanceof DoorBlock)) {
            VeilDataManager.get().markLinkBroken(link.linkId);
            sendDebug(player, "Destination block is not a door");
            return false;
        }

        // Check 7: Arrival space is clear (Voxel collision check)
        Direction doorFacing = destState.contains(net.minecraft.state.property.Properties.HORIZONTAL_FACING)
                ? destState.get(net.minecraft.state.property.Properties.HORIZONTAL_FACING)
                : Direction.NORTH;
        if (!isArrivalSpaceClear(world, destPos, doorFacing)) {
            sendDebug(player, "Arrival space is blocked by a solid block");
            return false;
        }

        // Check 8: Player approach direction (calculated for rotation, but activation permitted from both sides)
        BlockState srcState = world.getBlockState(sourceNode.getBlockPos());
        Direction srcFacing = srcState.contains(net.minecraft.state.property.Properties.HORIZONTAL_FACING)
                ? srcState.get(net.minecraft.state.property.Properties.HORIZONTAL_FACING)
                : Direction.NORTH;
        Vec3d srcCenter = Vec3d.ofCenter(sourceNode.getBlockPos()).add(0, 0.5, 0);
        boolean approachingFromFront = (srcFacing.getAxis() == Direction.Axis.Z)
            ? (player.getZ() > srcCenter.z) == (srcFacing == Direction.SOUTH)
            : (player.getX() > srcCenter.x) == (srcFacing == Direction.EAST);

        spawnPortal(player, world, sourceNode, destNode, sourceNode.settings.stealthMode, authMethod, keyId);
        return true;
    }

    /**
     * v2: Key-based activation with a specific destination node (from the key).
     * Runs the same safety checks but uses the key's destination instead of the default link.
     */
    public boolean tryActivateWithKeyDestination(ServerPlayerEntity player, DoorNode sourceNode,
                                                  DoorNode destNode, ServerWorld world, VeilKey key) {
        if (hasActivePortal(player.getUuid())) {
            sendDebug(player, "Portal already active for player");
            return false;
        }

        // Safety checks on the destination
        if (!destNode.worldId.equals(sourceNode.worldId)) {
            sendDebug(player, "Destination is in a different world");
            return false;
        }

        BlockPos destPos = destNode.getBlockPos();

        if (!McHelper.isServerChunkFullyLoaded(world, new net.minecraft.util.math.ChunkPos(destPos))) {
            sendDebug(player, "Destination chunk is not loaded");
            return false;
        }

        BlockState destState = world.getBlockState(destPos);
        if (!(destState.getBlock() instanceof DoorBlock)) {
            sendDebug(player, "Destination block is not a door");
            return false;
        }

        Direction doorFacing = destState.contains(net.minecraft.state.property.Properties.HORIZONTAL_FACING)
                ? destState.get(net.minecraft.state.property.Properties.HORIZONTAL_FACING)
                : Direction.NORTH;
        if (!isArrivalSpaceClear(world, destPos, doorFacing)) {
            sendDebug(player, "Arrival space is blocked by a solid block");
            return false;
        }

        // Approach direction check (calculated for rotation, but activation permitted from both sides)
        BlockState srcState = world.getBlockState(sourceNode.getBlockPos());
        Direction srcFacing = srcState.contains(net.minecraft.state.property.Properties.HORIZONTAL_FACING)
                ? srcState.get(net.minecraft.state.property.Properties.HORIZONTAL_FACING)
                : Direction.NORTH;
        Vec3d srcCenter = Vec3d.ofCenter(sourceNode.getBlockPos()).add(0, 0.5, 0);
        boolean approachingFromFront = (srcFacing.getAxis() == Direction.Axis.Z)
            ? (player.getZ() > srcCenter.z) == (srcFacing == Direction.SOUTH)
            : (player.getX() > srcCenter.x) == (srcFacing == Direction.EAST);

        spawnPortal(player, world, sourceNode, destNode, sourceNode.settings.stealthMode, "key", key.keyId);
        return true;
    }

    public void onServerTick(net.minecraft.server.MinecraftServer server) {
        tickChunkPreloading(server);

        long now = server.getTicks();

        // Discard any ghost portals (from previous crashes/sessions)
        if (now % 20 == 0) {
            for (ServerWorld world : server.getWorlds()) {
                for (Entity entity : world.iterateEntities()) {
                    if (entity instanceof Portal && entity.getCommandTags().contains("veil_portal")) {
                        if (!trackedPortals.containsKey(entity.getUuid())) {
                            LOGGER.info("[Veil] Discarding ghost portal: {} at {}", entity.getUuid(), entity.getPos());
                            entity.discard();
                        }
                    }
                }
            }
        }

        if (trackedPortals.isEmpty()) {
            // Still need door respawn logic even with no portals
            tickDoorRespawn(server);
            return;
        }

        List<UUID> toRemove = new ArrayList<>();

        for (PortalRecord record : trackedPortals.values()) {
            ServerWorld world = record.world;
            net.minecraft.entity.Entity entity = world.getEntity(record.portalEntityId);

            // 1. Gone early
            if (entity == null || entity.isRemoved()) {
                LOGGER.warn("[Veil] Portal {} gone early.", record.portalEntityId);
                cleanupPortal(record, false);
                toRemove.add(record.portalEntityId);
                continue;
            }

            // 2. Player logged out
            ServerPlayerEntity player = server.getPlayerManager().getPlayer(record.playerUuid);
            if (player == null || player.isDisconnected()) {
                cleanupPortal(record, true);
                toRemove.add(record.portalEntityId);
                continue;
            }

            // 3. Player crossed - transition to delayed cleanup state
            if (!record.crossed) {
                Optional<DoorNode> destNodeOpt = VeilDataManager.get().getNode(record.destNodeId);
                if (destNodeOpt.isPresent()) {
                    DoorNode destNode = destNodeOpt.get();
                    if (player.getServerWorld().getRegistryKey().getValue().toString().equals(destNode.worldId)) {
                        BlockPos destPos = destNode.getBlockPos();
                        if (player.getPos().squaredDistanceTo(Vec3d.ofCenter(destPos)) < 25.0) {
                            // v2: Log the successful crossing
                            onSuccessfulCrossing(record, player);
                            record.crossed = true;
                            record.crossedTick = now;
                        }
                    }
                }
            }

            // If player crossed, wait for the delay before removing/closing
            if (record.crossed) {
                long delay = 30; // default 1.5 seconds (30 ticks)
                Optional<DoorNode> srcNodeOpt = VeilDataManager.get().getNode(record.sourceNodeId);
                if (srcNodeOpt.isPresent()) {
                    if (srcNodeOpt.get().settings.visiblePreview) {
                        delay = 80; // 4.0 seconds if visiblePreview is true
                    }
                }
                if (now - record.crossedTick >= delay) {
                    cleanupPortal(record, true);
                    toRemove.add(record.portalEntityId);
                    continue;
                }
            }

            // 4. Player walked too far away from the source door (16 blocks) - only before crossing
            if (!record.crossed) {
                Optional<DoorNode> srcNodeOpt = VeilDataManager.get().getNode(record.sourceNodeId);
                if (srcNodeOpt.isPresent() && player.getServerWorld().getRegistryKey().equals(world.getRegistryKey())) {
                    BlockPos srcPos = srcNodeOpt.get().getBlockPos();
                    if (player.getPos().squaredDistanceTo(Vec3d.ofCenter(srcPos)) > 256.0) {
                        cleanupPortal(record, true);
                        toRemove.add(record.portalEntityId);
                        continue;
                    }
                }
            }

            // 5. Portal timeout (15 seconds) - only before crossing
            if (!record.crossed && (now - record.spawnTick > PORTAL_TIMEOUT_TICKS)) {
                cleanupPortal(record, true);
                toRemove.add(record.portalEntityId);
                continue;
            }

            // v2: Anti-tailgating repulsion (Section 12) - only before crossing
            if (!record.crossed) {
                tickAntiTailgating(record, world);
            }
        }

        for (UUID id : toRemove) {
            trackedPortals.remove(id);
        }

        // Indestructible door respawn logic
        tickDoorRespawn(server);
    }

    /**
     * v2: Anti-tailgating — repel unauthorized players near an active portal.
     */
    private void tickAntiTailgating(PortalRecord record, ServerWorld world) {
        Vec3d center = record.portalCenter;
        Box searchBox = new Box(
                center.x - REPULSION_RADIUS, center.y - REPULSION_RADIUS, center.z - REPULSION_RADIUS,
                center.x + REPULSION_RADIUS, center.y + REPULSION_RADIUS, center.z + REPULSION_RADIUS
        );

        List<ServerPlayerEntity> nearbyPlayers = world.getEntitiesByClass(
                ServerPlayerEntity.class, searchBox,
                p -> !p.getUuid().equals(record.playerUuid)
        );

        for (ServerPlayerEntity intruder : nearbyPlayers) {
            Vec3d playerPos = intruder.getPos();
            Vec3d direction = playerPos.subtract(center);
            double distance = direction.length();
            if (distance < 0.01) continue; // avoid division by zero

            // Normalize and apply impulse magnitude
            Vec3d impulse = direction.normalize().multiply(REPULSION_IMPULSE);
            intruder.addVelocity(impulse.x, impulse.y * 0.5, impulse.z);
            intruder.velocityModified = true;
        }
        // Non-player entities are ignored per Section 12
    }

    /**
     * v2: Called when a player successfully crosses through a portal.
     * Writes access log and handles key use-count decrement.
     */
    private void onSuccessfulCrossing(PortalRecord record, ServerPlayerEntity player) {
        // Write access log entry
        AccessLogEntry logEntry = new AccessLogEntry();
        logEntry.timestamp = System.currentTimeMillis();
        logEntry.sourceNodeId = record.sourceNodeId;
        logEntry.destinationNodeId = record.destNodeId;
        logEntry.playerUuid = player.getUuid().toString();
        logEntry.playerName = player.getName().getString();
        logEntry.authMethod = record.authMethod;
        logEntry.keyId = record.keyId;
        logEntry.worldId = record.world.getRegistryKey().getValue().toString();
        VeilAccessLog.get().append(logEntry);

        // If authorized by key, handle use-count decrement
        if ("key".equals(record.authMethod) && record.keyId != null) {
            VeilDataManager dm = VeilDataManager.get();
            dm.getKey(record.keyId).ifPresent(key -> {
                if (key.usesRemaining != null) {
                    key.usesRemaining--;
                    if (key.usesRemaining <= 0) {
                        // Revoke the key and remove the item from the player's hand
                        key.revoked = true;
                        // Remove the key item from the player's main hand
                        ItemStack mainHand = player.getMainHandStack();
                        if (!mainHand.isEmpty()) {
                            player.setStackInHand(net.minecraft.util.Hand.MAIN_HAND, ItemStack.EMPTY);
                        }
                    }
                    dm.save();
                }
            });
        }
    }

    private void spawnPortal(ServerPlayerEntity player, ServerWorld world,
                              DoorNode sourceNode, DoorNode destNode, boolean stealthMode,
                              String authMethod, String keyId) {
        BlockPos srcPos  = sourceNode.getBlockPos();
        BlockPos destPos = destNode.getBlockPos();

        Vec3d srcCenter  = Vec3d.ofCenter(srcPos).add(0, 0.5, 0);
        Vec3d destCenter = Vec3d.ofCenter(destPos).add(0, 0.5, 0);

        BlockState srcState = world.getBlockState(srcPos);
        Direction srcFacing = srcState.contains(net.minecraft.state.property.Properties.HORIZONTAL_FACING)
                ? srcState.get(net.minecraft.state.property.Properties.HORIZONTAL_FACING)
                : Direction.NORTH;

        BlockState destState = world.getBlockState(destPos);
        Direction destFacing = destState.contains(net.minecraft.state.property.Properties.HORIZONTAL_FACING)
                ? destState.get(net.minecraft.state.property.Properties.HORIZONTAL_FACING)
                : Direction.NORTH;

        // Programmatically open source door
        BlockPos srcLower = sourceNode.getBlockPos();
        BlockPos srcUpper = srcLower.up();
        BlockState srcLowerState = world.getBlockState(srcLower);
        BlockState srcUpperState = world.getBlockState(srcUpper);
        if (srcLowerState.getBlock() instanceof DoorBlock) {
            world.setBlockState(srcLower, srcLowerState.with(net.minecraft.state.property.Properties.OPEN, true), 3);
        }
        if (srcUpperState.getBlock() instanceof DoorBlock) {
            world.setBlockState(srcUpper, srcUpperState.with(net.minecraft.state.property.Properties.OPEN, true), 3);
        }

        // Programmatically open destination door
        BlockPos destLower = destNode.getBlockPos();
        BlockPos destUpper = destLower.up();
        BlockState destLowerState = world.getBlockState(destLower);
        BlockState destUpperState = world.getBlockState(destUpper);
        if (destLowerState.getBlock() instanceof DoorBlock) {
            world.setBlockState(destLower, destLowerState.with(net.minecraft.state.property.Properties.OPEN, true), 3);
        }
        if (destUpperState.getBlock() instanceof DoorBlock) {
            world.setBlockState(destUpper, destUpperState.with(net.minecraft.state.property.Properties.OPEN, true), 3);
        }

        // Make the portal face the player
        Vec3d axisW;
        if (srcFacing.getAxis() == Direction.Axis.Z) {
            axisW = (player.getZ() > srcCenter.z) ? new Vec3d(1, 0, 0) : new Vec3d(-1, 0, 0);
        } else {
            axisW = (player.getX() > srcCenter.x) ? new Vec3d(0, 0, -1) : new Vec3d(0, 0, 1);
        }
        Vec3d axisH = new Vec3d(0, 1, 0);

        Portal portal = Portal.ENTITY_TYPE.create(world);
        if (portal == null) {
            LOGGER.error("[Veil] Failed to create Portal entity.");
            return;
        }

        portal.setOriginPos(srcCenter);
        portal.setDestinationDimension(world.getRegistryKey());
        portal.setDestination(destCenter);
        portal.setOrientationAndSize(axisW, axisH, PORTAL_WIDTH, PORTAL_HEIGHT);

        // Ensure only the authorized player can see and enter the portal
        portal.specificPlayerId = player.getUuid();

        // Calculate rotation difference between source and destination doors
        float srcYaw = srcFacing.asRotation();
        float destYaw = destFacing.asRotation();

        boolean approachingFromFront = (srcFacing.getAxis() == Direction.Axis.Z)
            ? (player.getZ() > srcCenter.z) == (srcFacing == Direction.SOUTH)
            : (player.getX() > srcCenter.x) == (srcFacing == Direction.EAST);

        float rotDiff = destYaw - srcYaw;
        if (!approachingFromFront) {
            rotDiff += 180f;
        }

        if (rotDiff != 0.0f) {
            portal.setRotationTransformation(qouteall.q_misc_util.my_util.DQuaternion.rotationByDegrees(new Vec3d(0, 1, 0), -rotDiff));
        }

        if (stealthMode) {
            portal.setIsVisible(false);
        }

        portal.addCommandTag("veil_portal");
        portal.reloadAndSyncToClientNextTick();
        world.spawnEntity(portal);

        UUID playerUuid   = player.getUuid();
        UUID portalEntityId = portal.getUuid();

        PortalRecord record = new PortalRecord(portalEntityId, playerUuid,
                sourceNode.nodeId, destNode.nodeId,
                world.getServer().getTicks(), world,
                authMethod, keyId, srcCenter);
        trackedPortals.put(portalEntityId, record);
    }

    private void cleanupPortal(PortalRecord record, boolean discardEntity) {
        if (discardEntity) {
            net.minecraft.entity.Entity entity = record.world.getEntity(record.portalEntityId);
            if (entity != null) entity.discard();
        }

        // Close source door
        Optional<DoorNode> sourceNodeOpt = VeilDataManager.get().getNode(record.sourceNodeId);
        if (sourceNodeOpt.isPresent()) {
            DoorNode sourceNode = sourceNodeOpt.get();
            if (sourceNode.settings.autoClose) {
                BlockPos lowerPos = sourceNode.getBlockPos();
                BlockPos upperPos = lowerPos.up();
                BlockState lowerState = record.world.getBlockState(lowerPos);
                BlockState upperState = record.world.getBlockState(upperPos);

                if (lowerState.getBlock() instanceof DoorBlock && lowerState.contains(net.minecraft.state.property.Properties.OPEN)) {
                    record.world.setBlockState(lowerPos, lowerState.with(net.minecraft.state.property.Properties.OPEN, false), 3);
                }
                if (upperState.getBlock() instanceof DoorBlock && upperState.contains(net.minecraft.state.property.Properties.OPEN)) {
                    record.world.setBlockState(upperPos, upperState.with(net.minecraft.state.property.Properties.OPEN, false), 3);
                }
            }
        }

        // Close destination door
        Optional<DoorNode> destNodeOpt = VeilDataManager.get().getNode(record.destNodeId);
        if (destNodeOpt.isPresent()) {
            DoorNode destNode = destNodeOpt.get();
            BlockPos lowerPos = destNode.getBlockPos();
            BlockPos upperPos = lowerPos.up();
            BlockState lowerState = record.world.getBlockState(lowerPos);
            BlockState upperState = record.world.getBlockState(upperPos);

            if (lowerState.getBlock() instanceof DoorBlock && lowerState.contains(net.minecraft.state.property.Properties.OPEN)) {
                record.world.setBlockState(lowerPos, lowerState.with(net.minecraft.state.property.Properties.OPEN, false), 3);
            }
            if (upperState.getBlock() instanceof DoorBlock && upperState.contains(net.minecraft.state.property.Properties.OPEN)) {
                record.world.setBlockState(upperPos, upperState.with(net.minecraft.state.property.Properties.OPEN, false), 3);
            }
        }
    }

    public boolean hasActivePortal(UUID playerUuid) {
        for (PortalRecord record : trackedPortals.values()) {
            if (record.playerUuid.equals(playerUuid)) return true;
        }
        return false;
    }

    /**
     * Indestructible door respawn logic (extracted from MVP tick loop).
     */
    private void tickDoorRespawn(net.minecraft.server.MinecraftServer server) {
        long now = server.getTicks();
        if (now % 10 != 0) return; // Twice a second
        for (DoorNode node : VeilDataManager.get().getAllNodes()) {
            if (!node.active) continue;
            net.minecraft.registry.RegistryKey<net.minecraft.world.World> key =
                    net.minecraft.registry.RegistryKey.of(net.minecraft.registry.RegistryKeys.WORLD,
                            net.minecraft.util.Identifier.of(node.worldId));
            ServerWorld w = server.getWorld(key);
            if (w == null) continue;
            BlockPos lowerPos = node.getBlockPos();
            if (McHelper.isServerChunkFullyLoaded(w, new net.minecraft.util.math.ChunkPos(lowerPos))) {
                BlockState lowerState = w.getBlockState(lowerPos);
                BlockState upperState = w.getBlockState(lowerPos.up());
                net.minecraft.block.Block doorBlock = net.minecraft.registry.Registries.BLOCK.get(
                        net.minecraft.util.Identifier.of(node.blockId));
                if (doorBlock instanceof DoorBlock) {
                    boolean lowerValid = lowerState.isOf(doorBlock)
                            && lowerState.get(net.minecraft.state.property.Properties.DOUBLE_BLOCK_HALF)
                            == net.minecraft.block.enums.DoubleBlockHalf.LOWER;
                    boolean upperValid = upperState.isOf(doorBlock)
                            && upperState.get(net.minecraft.state.property.Properties.DOUBLE_BLOCK_HALF)
                            == net.minecraft.block.enums.DoubleBlockHalf.UPPER;
                    if (!lowerValid || !upperValid) {
                        Direction facing = Direction.byName(node.facing);
                        if (facing == null) facing = Direction.NORTH;
                        net.minecraft.block.enums.DoorHinge hinge = "right".equals(node.hinge)
                                ? net.minecraft.block.enums.DoorHinge.RIGHT
                                : net.minecraft.block.enums.DoorHinge.LEFT;

                        BlockState newLower = doorBlock.getDefaultState()
                                .with(net.minecraft.state.property.Properties.HORIZONTAL_FACING, facing)
                                .with(net.minecraft.state.property.Properties.DOOR_HINGE, hinge)
                                .with(net.minecraft.state.property.Properties.DOUBLE_BLOCK_HALF,
                                        net.minecraft.block.enums.DoubleBlockHalf.LOWER);
                        BlockState newUpper = newLower.with(net.minecraft.state.property.Properties.DOUBLE_BLOCK_HALF,
                                net.minecraft.block.enums.DoubleBlockHalf.UPPER);

                        w.setBlockState(lowerPos, newLower, 3);
                        w.setBlockState(lowerPos.up(), newUpper, 3);
                    }
                }
            }
        }
    }

    private void tickChunkPreloading(net.minecraft.server.MinecraftServer server) {
        long tick = server.getTicks();
        if (tick % 5 != 0) return;

        for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
            UUID playerUuid = player.getUuid();
            ServerWorld playerWorld = player.getServerWorld();
            String playerWorldId = playerWorld.getRegistryKey().getValue().toString();

            Set<String> neededDests = new HashSet<>();

            for (DoorNode node : VeilDataManager.get().getAllNodes()) {
                if (!node.active) continue;
                if (!node.worldId.equals(playerWorldId)) continue;

                double distSq = player.getPos().squaredDistanceTo(Vec3d.ofCenter(node.getBlockPos()));
                if (distSq <= 64.0) {
                    boolean authorized = isPlayerAuthorizedToPreload(player, node);
                    if (authorized) {
                        String destNodeId = getDestinationNodeId(player, node);
                        if (destNodeId != null) {
                            neededDests.add(destNodeId);
                        }
                    }
                }
            }

            Map<String, ChunkLoader> playerLoaders = activeChunkLoaders.computeIfAbsent(playerUuid, u -> new ConcurrentHashMap<>());

            for (String destId : neededDests) {
                if (!playerLoaders.containsKey(destId)) {
                    Optional<DoorNode> destNodeOpt = VeilDataManager.get().getNode(destId);
                    if (destNodeOpt.isPresent() && destNodeOpt.get().active) {
                        DoorNode destNode = destNodeOpt.get();
                        net.minecraft.registry.RegistryKey<net.minecraft.world.World> destWorldKey =
                                net.minecraft.registry.RegistryKey.of(net.minecraft.registry.RegistryKeys.WORLD,
                                        net.minecraft.util.Identifier.of(destNode.worldId));
                        DimensionalChunkPos chunkPos = new DimensionalChunkPos(destWorldKey, destNode.x >> 4, destNode.z >> 4);
                        ChunkLoader loader = new ChunkLoader(chunkPos, 2);
                        
                        PortalAPI.addChunkLoaderForPlayer(player, loader);
                        playerLoaders.put(destId, loader);
                        LOGGER.info("[Veil] Preloading destination chunk for player {} at door node {} (pos: {}, {})", 
                                player.getName().getString(), destNode.nodeId, destNode.x, destNode.z);
                    }
                }
            }

            Iterator<Map.Entry<String, ChunkLoader>> it = playerLoaders.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, ChunkLoader> entry = it.next();
                if (!neededDests.contains(entry.getKey())) {
                    PortalAPI.removeChunkLoaderForPlayer(player, entry.getValue());
                    it.remove();
                    LOGGER.info("[Veil] Stopped preloading destination chunk for player {}", player.getName().getString());
                }
            }

            if (playerLoaders.isEmpty()) {
                activeChunkLoaders.remove(playerUuid);
            }
        }

        activeChunkLoaders.keySet().removeIf(playerUuid -> {
            ServerPlayerEntity p = server.getPlayerManager().getPlayer(playerUuid);
            return p == null || p.isDisconnected();
        });
    }

    private boolean isPlayerAuthorizedToPreload(ServerPlayerEntity player, DoorNode node) {
        if (node.isAuthorised(player.getUuid())) return true;
        ItemStack mainHand = player.getMainHandStack();
        if (!mainHand.isEmpty()) {
            NbtCompound keyNbt = getVeilKeyNbt(mainHand);
            if (keyNbt != null) {
                String itemKeyId = keyNbt.contains("veil_key_id") ? keyNbt.getString("veil_key_id") : null;
                String itemToken = keyNbt.contains("veil_validation_token") ? keyNbt.getString("veil_validation_token") : null;
                if (itemKeyId != null && itemToken != null) {
                    Optional<VeilKey> keyOpt = VeilDataManager.get().getKey(itemKeyId);
                    if (keyOpt.isPresent()) {
                        VeilKey key = keyOpt.get();
                        if (!key.revoked 
                            && key.isAllowedPlayer(player.getUuid()) 
                            && key.matchesToken(itemToken)
                            && (key.expiryTimestamp == null || System.currentTimeMillis() < key.expiryTimestamp)
                            && (key.usesRemaining == null || key.usesRemaining > 0)) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    private String getDestinationNodeId(ServerPlayerEntity player, DoorNode node) {
        ItemStack mainHand = player.getMainHandStack();
        if (!mainHand.isEmpty()) {
            NbtCompound keyNbt = getVeilKeyNbt(mainHand);
            if (keyNbt != null) {
                String itemKeyId = keyNbt.contains("veil_key_id") ? keyNbt.getString("veil_key_id") : null;
                String itemToken = keyNbt.contains("veil_validation_token") ? keyNbt.getString("veil_validation_token") : null;
                if (itemKeyId != null && itemToken != null) {
                    Optional<VeilKey> keyOpt = VeilDataManager.get().getKey(itemKeyId);
                    if (keyOpt.isPresent()) {
                        VeilKey key = keyOpt.get();
                        if (!key.revoked 
                            && key.isAllowedPlayer(player.getUuid()) 
                            && key.matchesToken(itemToken)
                            && (key.expiryTimestamp == null || System.currentTimeMillis() < key.expiryTimestamp)
                            && (key.usesRemaining == null || key.usesRemaining > 0)) {
                            return key.destinationNodeId;
                        }
                    }
                }
            }
        }
        Optional<DoorLink> linkOpt = VeilDataManager.get().getActiveLink(node);
        return linkOpt.map(link -> link.destinationNodeId).orElse(null);
    }

    private static NbtCompound getVeilKeyNbt(ItemStack stack) {
        NbtComponent nbtComponent = stack.get(DataComponentTypes.CUSTOM_DATA);
        if (nbtComponent == null) return null;
        NbtCompound nbt = nbtComponent.copyNbt();
        if (nbt.contains("veil_key_id")) return nbt;
        return null;
    }
}
