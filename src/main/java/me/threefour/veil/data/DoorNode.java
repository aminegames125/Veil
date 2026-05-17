package me.threefour.veil.data;

import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Represents a registered door endpoint.
 * Serialised to / from JSON by VeilDataManager.
 */
public class DoorNode {

    /** Unique identifier for this node. */
    public String nodeId;

    /** Dimension key string, e.g. "minecraft:overworld". */
    public String worldId;

    /** X, Y, Z of the bottom half of the door block. */
    public int x, y, z;

    /** UUID of the player who registered (owns) this door. */
    public String ownerUuid;

    /** UUIDs of players who may use this door passage (but cannot manage it). */
    public List<String> trustedUuids = new ArrayList<>();

    /**
     * The link ID that is used when no key specifies an alternate destination.
     * Null means the door is registered but has no active link.
     */
    public String defaultLinkId = null;

    /** When false the door behaves as fully vanilla for everyone, including the owner. */
    public boolean active = true;

    /** Per-door behaviour settings. */
    public NodeSettings settings = new NodeSettings();
    
    /** Block properties for restoring the door if destroyed. */
    public String blockId = "minecraft:oak_door";
    public String facing = "north";
    public String hinge = "left";

    // ── helpers ──────────────────────────────────────────────────────────────

    public BlockPos getBlockPos() {
        return new BlockPos(x, y, z);
    }

    public UUID getOwnerUuid() {
        return UUID.fromString(ownerUuid);
    }

    public boolean isTrusted(UUID player) {
        return trustedUuids.contains(player.toString());
    }

    public boolean isOwner(UUID player) {
        return ownerUuid.equals(player.toString());
    }

    /** Returns true if the given player is allowed to use the passage. */
    public boolean isAuthorised(UUID player) {
        return isOwner(player) || isTrusted(player);
    }

    public void addTrusted(UUID player) {
        String s = player.toString();
        if (!trustedUuids.contains(s)) trustedUuids.add(s);
    }

    public void removeTrusted(UUID player) {
        trustedUuids.remove(player.toString());
    }
}
