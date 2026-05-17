package me.threefour.veil.data;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.math.BlockPos;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Owns all server-side Veil state.
 * Data is persisted to {@code <world>/veil_data.json} and loaded on server start.
 *
 * Thread safety: all public methods should be called from the server thread.
 * The maps themselves are ConcurrentHashMap as a belt-and-suspenders measure.
 */
public class VeilDataManager {

    private static final Logger LOGGER = LoggerFactory.getLogger("Veil/Data");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String DATA_FILE = "veil_data.json";

    // ── singleton ─────────────────────────────────────────────────────────────
    private static VeilDataManager instance;

    public static VeilDataManager get() {
        if (instance == null) throw new IllegalStateException("VeilDataManager not loaded yet");
        return instance;
    }

    public static void init() {
        instance = new VeilDataManager();
    }

    // ── storage ───────────────────────────────────────────────────────────────
    private final Map<String, DoorNode> nodes = new ConcurrentHashMap<>();
    private final Map<String, DoorLink> links = new ConcurrentHashMap<>();

    // v2: key registry — primary index
    private final Map<String, VeilKey> keys = new ConcurrentHashMap<>();
    // v2: secondary indices for efficient lookups
    private final Map<String, List<String>> keysBySourceNode = new ConcurrentHashMap<>();
    private final Map<String, List<String>> keysByParent = new ConcurrentHashMap<>();
    private final Map<String, List<String>> keysByAllowedPlayer = new ConcurrentHashMap<>();

    private Path dataPath;

    // ── lifecycle ─────────────────────────────────────────────────────────────

    public void load(MinecraftServer server) {
        dataPath = server.getSavePath(net.minecraft.util.WorldSavePath.ROOT).resolve(DATA_FILE);
        if (!Files.exists(dataPath)) {
            LOGGER.info("[Veil] No existing data file — starting fresh.");
            return;
        }
        try (Reader r = Files.newBufferedReader(dataPath)) {
            SaveData sd = GSON.fromJson(r, SaveData.class);
            if (sd != null) {
                if (sd.nodes != null) nodes.putAll(sd.nodes);
                if (sd.links != null) links.putAll(sd.links);
                if (sd.keys != null) keys.putAll(sd.keys);
            }
            rebuildKeyIndices();
            LOGGER.info("[Veil] Loaded {} nodes, {} links, {} keys.", nodes.size(), links.size(), keys.size());
        } catch (IOException e) {
            LOGGER.error("[Veil] Failed to load data file: {}", e.getMessage());
        }
    }

    public void save() {
        if (dataPath == null) return;
        try (Writer w = Files.newBufferedWriter(dataPath)) {
            SaveData sd = new SaveData();
            sd.nodes = new HashMap<>(nodes);
            sd.links = new HashMap<>(links);
            sd.keys = new HashMap<>(keys);
            GSON.toJson(sd, w);
        } catch (IOException e) {
            LOGGER.error("[Veil] Failed to save data file: {}", e.getMessage());
        }
    }

    // ── node operations ───────────────────────────────────────────────────────

    /** Register a new door node. Returns the created node. */
    public DoorNode registerNode(String worldId, BlockPos pos, UUID owner) {
        // Prevent duplicate registration of the same physical block
        DoorNode existing = getNodeAt(worldId, pos);
        if (existing != null) return existing;

        DoorNode node = new DoorNode();
        node.nodeId = UUID.randomUUID().toString();
        node.worldId = worldId;
        node.x = pos.getX();
        node.y = pos.getY();
        node.z = pos.getZ();
        node.ownerUuid = owner.toString();
        nodes.put(node.nodeId, node);
        save();
        return node;
    }

    public Optional<DoorNode> getNode(String nodeId) {
        return Optional.ofNullable(nodes.get(nodeId));
    }

    /** Find a node by world + block position. */
    public DoorNode getNodeAt(String worldId, BlockPos pos) {
        for (DoorNode n : nodes.values()) {
            if (n.worldId.equals(worldId) && n.x == pos.getX() && n.y == pos.getY() && n.z == pos.getZ()) {
                return n;
            }
        }
        return null;
    }

    public Collection<DoorNode> getAllNodes() {
        return nodes.values();
    }

    public void removeNode(String nodeId) {
        DoorNode node = nodes.remove(nodeId);
        if (node == null) return;
        // Remove all links that reference this node
        links.values().removeIf(l ->
                l.sourceNodeId.equals(nodeId) || l.destinationNodeId.equals(nodeId));
        save();
    }

    public void setNodeActive(String nodeId, boolean active) {
        getNode(nodeId).ifPresent(n -> { n.active = active; save(); });
    }

    // ── link operations ───────────────────────────────────────────────────────

    /**
     * Create a link from source → destination.
     * If {@code bidirectional} is true, also creates a return link.
     */
    public DoorLink createLink(String sourceNodeId, String destNodeId, boolean bidirectional) {
        DoorLink fwd = new DoorLink();
        fwd.linkId = UUID.randomUUID().toString();
        fwd.sourceNodeId = sourceNodeId;
        fwd.destinationNodeId = destNodeId;

        if (bidirectional) {
            DoorLink rev = new DoorLink();
            rev.linkId = UUID.randomUUID().toString();
            rev.sourceNodeId = destNodeId;
            rev.destinationNodeId = sourceNodeId;
            rev.isReturnLink = true;
            rev.siblingLinkId = fwd.linkId;
            fwd.isReturnLink = false;
            fwd.siblingLinkId = rev.linkId;
            links.put(rev.linkId, rev);

            // Set both nodes' default link
            getNode(destNodeId).ifPresent(n -> { n.defaultLinkId = rev.linkId; });
        }

        links.put(fwd.linkId, fwd);
        getNode(sourceNodeId).ifPresent(n -> { n.defaultLinkId = fwd.linkId; });
        save();
        return fwd;
    }

    public Optional<DoorLink> getLink(String linkId) {
        return Optional.ofNullable(links.get(linkId));
    }

    /** Returns the active link for a source node, if one exists. */
    public Optional<DoorLink> getActiveLink(DoorNode source) {
        if (source.defaultLinkId == null) return Optional.empty();
        return getLink(source.defaultLinkId).filter(l -> l.enabled && !l.broken);
    }

    public void removeLink(String linkId) {
        DoorLink link = links.remove(linkId);
        if (link == null) return;
        // Clear default_link_id on the source node
        getNode(link.sourceNodeId).ifPresent(n -> {
            if (linkId.equals(n.defaultLinkId)) n.defaultLinkId = null;
        });
        // If paired, remove the sibling and clear its node too
        if (link.siblingLinkId != null) {
            DoorLink sib = links.remove(link.siblingLinkId);
            if (sib != null) {
                getNode(sib.sourceNodeId).ifPresent(n -> {
                    if (link.siblingLinkId.equals(n.defaultLinkId)) n.defaultLinkId = null;
                });
            }
        }
        save();
    }

    public void markLinkBroken(String linkId) {
        getLink(linkId).ifPresent(l -> { l.broken = true; save(); });
    }

    // ── key operations (v2) ───────────────────────────────────────────────────

    /** Register a new key in the registry. Rebuilds indices and saves. */
    public void registerKey(VeilKey key) {
        keys.put(key.keyId, key);
        rebuildKeyIndices();
        save();
    }

    /** Look up a key by its UUID. */
    public Optional<VeilKey> getKey(String keyId) {
        return Optional.ofNullable(keys.get(keyId));
    }

    /** All keys for a given source node (for /veil key list). */
    public List<VeilKey> getKeysForSourceNode(String sourceNodeId) {
        List<String> ids = keysBySourceNode.get(sourceNodeId);
        if (ids == null) return Collections.emptyList();
        List<VeilKey> result = new ArrayList<>();
        for (String id : ids) {
            VeilKey k = keys.get(id);
            if (k != null) result.add(k);
        }
        return result;
    }

    /** All children of a given parent key (for cascade revocation). */
    public List<VeilKey> getChildKeys(String parentKeyId) {
        List<String> ids = keysByParent.get(parentKeyId);
        if (ids == null) return Collections.emptyList();
        List<VeilKey> result = new ArrayList<>();
        for (String id : ids) {
            VeilKey k = keys.get(id);
            if (k != null) result.add(k);
        }
        return result;
    }

    /** All keys issued to a given player UUID. */
    public List<VeilKey> getKeysForPlayer(String playerUuid) {
        List<String> ids = keysByAllowedPlayer.get(playerUuid);
        if (ids == null) return Collections.emptyList();
        List<VeilKey> result = new ArrayList<>();
        for (String id : ids) {
            VeilKey k = keys.get(id);
            if (k != null) result.add(k);
        }
        return result;
    }

    /**
     * Revoke a key and cascade to all descendant forks.
     * Does NOT save — caller must call {@link #save()} once after the full cascade.
     */
    public void revokeKeyCascade(String keyId) {
        VeilKey key = keys.get(keyId);
        if (key == null) return;
        key.revoked = true;
        // Recursively revoke all children
        List<VeilKey> children = getChildKeys(keyId);
        for (VeilKey child : children) {
            if (!child.revoked) {
                revokeKeyCascade(child.keyId);
            }
        }
    }

    /**
     * Rebuild all secondary key indices from the primary keys map.
     * Called on load and after key mutations.
     */
    private void rebuildKeyIndices() {
        keysBySourceNode.clear();
        keysByParent.clear();
        keysByAllowedPlayer.clear();

        for (VeilKey key : keys.values()) {
            if (key.sourceNodeId != null) {
                keysBySourceNode.computeIfAbsent(key.sourceNodeId, k -> new ArrayList<>()).add(key.keyId);
            }
            if (key.parentKeyId != null) {
                keysByParent.computeIfAbsent(key.parentKeyId, k -> new ArrayList<>()).add(key.keyId);
            }
            if (key.allowedPlayerUuid != null) {
                keysByAllowedPlayer.computeIfAbsent(key.allowedPlayerUuid, k -> new ArrayList<>()).add(key.keyId);
            }
        }
    }

    /** Save the registry without rebuilding indices (for use-count decrements). */
    public void saveOnly() {
        save();
    }

    // ── internal save structure ───────────────────────────────────────────────

    private static class SaveData {
        Map<String, DoorNode> nodes;
        Map<String, DoorLink> links;
        Map<String, VeilKey> keys;
    }
}
