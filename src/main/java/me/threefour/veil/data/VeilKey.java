package me.threefour.veil.data;

import java.util.UUID;

/**
 * Server-side key record. The item is a token; all authority lives here.
 * <p>
 * Key types are determined by field combinations, not by an enum.
 * The {@link #displayType} field is cosmetic only.
 */
public class VeilKey {

    /** Unique identifier — also stored on the physical item's NBT. */
    public String keyId;

    /** UUID of the player who issued this key (the door owner in v2). */
    public String ownerUuid;

    /** UUID of the player this key is issued to. Non-nullable in v2. */
    public String allowedPlayerUuid;

    /** The destination node this key routes to (overrides the door's default link). */
    public String destinationNodeId;

    /** The source door node this key is bound to. */
    public String sourceNodeId;

    /** Nullable. Unix millis — key invalid after this time. Null = never expires. */
    public Long expiryTimestamp;

    /** Nullable. Decremented on each successful crossing. Null = unlimited. */
    public Integer usesRemaining;

    /** Nullable. If forked from another key, references the parent key ID. */
    public String parentKeyId;

    /** When true the key is permanently invalid regardless of other fields. */
    public boolean revoked = false;

    /**
     * Server-generated opaque token stored both here and on the item NBT.
     * Prevents forged items with a guessed UUID from working.
     */
    public String validationToken;

    /** Cosmetic label stored on the item NBT for display ("Guest Key", etc.). */
    public String displayType = "Personal Key";

    // ── helpers ──────────────────────────────────────────────────────────────

    /**
     * Returns true if this key is currently valid (ignoring destination checks).
     * This checks revoked, expiry, and remaining uses only.
     */
    public boolean isValid() {
        if (revoked) return false;
        if (expiryTimestamp != null && System.currentTimeMillis() >= expiryTimestamp) return false;
        if (usesRemaining != null && usesRemaining <= 0) return false;
        return true;
    }

    /**
     * Returns true if the given player UUID matches the allowed player.
     */
    public boolean isAllowedPlayer(UUID playerUuid) {
        return allowedPlayerUuid != null && allowedPlayerUuid.equals(playerUuid.toString());
    }

    /**
     * Returns true if this key is bound to the given source node.
     */
    public boolean isForSourceNode(String nodeId) {
        return sourceNodeId != null && sourceNodeId.equals(nodeId);
    }

    /**
     * Returns true if this key matches the given validation token from an item.
     */
    public boolean matchesToken(String token) {
        return validationToken != null && validationToken.equals(token);
    }

    // TODO: v3 — master key (opens all doors in a network)
}
