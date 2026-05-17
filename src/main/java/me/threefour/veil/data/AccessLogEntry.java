package me.threefour.veil.data;

/**
 * Immutable record of a single successful door crossing.
 * Serialised as one JSON line per entry in the access log file.
 */
public class AccessLogEntry {

    /** Unix milliseconds when the crossing occurred. */
    public long timestamp;

    /** UUID of the source door node. */
    public String sourceNodeId;

    /** UUID of the destination door node. */
    public String destinationNodeId;

    /** UUID of the player who crossed. */
    public String playerUuid;

    /** Player's display name at time of crossing (snapshot, not looked up later). */
    public String playerName;

    /** Authorization method: "owner", "trusted", or "key". */
    public String authMethod;

    /** Nullable. Only present if authMethod is "key". */
    public String keyId;

    /** The world the crossing took place in. */
    public String worldId;
}
