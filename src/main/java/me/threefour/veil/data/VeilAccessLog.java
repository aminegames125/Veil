package me.threefour.veil.data;

import com.google.gson.Gson;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Append-only access log stored as newline-delimited JSON (NDJSON).
 * Each line is one {@link AccessLogEntry}.
 * <p>
 * The log file grows indefinitely in v2.
 * // TODO: v3 — log rotation
 */
public class VeilAccessLog {

    private static final Logger LOGGER = LoggerFactory.getLogger("Veil/Log");
    private static final Gson GSON = new Gson();
    private static final String LOG_FILE = "veil_access_log.jsonl";

    private static VeilAccessLog instance;

    private Path logPath;

    public static VeilAccessLog get() {
        if (instance == null) instance = new VeilAccessLog();
        return instance;
    }

    public void init(MinecraftServer server) {
        logPath = server.getSavePath(net.minecraft.util.WorldSavePath.ROOT).resolve(LOG_FILE);
    }

    /**
     * Append a single crossing event to the log file.
     */
    public void append(AccessLogEntry entry) {
        if (logPath == null) return;
        try {
            String json = GSON.toJson(entry) + "\n";
            Files.writeString(logPath, json,
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
        } catch (IOException e) {
            LOGGER.error("[Veil] Failed to write access log: {}", e.getMessage());
        }
    }

    /**
     * Read all log entries from the file. Returns empty list on any error.
     */
    public List<AccessLogEntry> readAll() {
        if (logPath == null || !Files.exists(logPath)) return Collections.emptyList();
        List<AccessLogEntry> entries = new ArrayList<>();
        try (BufferedReader reader = Files.newBufferedReader(logPath, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty()) continue;
                try {
                    AccessLogEntry entry = GSON.fromJson(line, AccessLogEntry.class);
                    if (entry != null) entries.add(entry);
                } catch (Exception e) {
                    LOGGER.warn("[Veil] Skipping malformed log line: {}", e.getMessage());
                }
            }
        } catch (IOException e) {
            LOGGER.error("[Veil] Failed to read access log: {}", e.getMessage());
        }
        return entries;
    }

    /**
     * Returns the last {@code count} entries for a specific source node,
     * most recent first.
     */
    public List<AccessLogEntry> getLastEntriesForNode(String sourceNodeId, int count) {
        List<AccessLogEntry> all = readAll();
        List<AccessLogEntry> filtered = new ArrayList<>();
        for (AccessLogEntry e : all) {
            if (sourceNodeId.equals(e.sourceNodeId)) {
                filtered.add(e);
            }
        }
        // Return last N, most recent first
        int start = Math.max(0, filtered.size() - count);
        List<AccessLogEntry> result = new ArrayList<>(filtered.subList(start, filtered.size()));
        Collections.reverse(result);
        return result;
    }

    /**
     * Returns the last {@code count} crossings by a given player UUID,
     * filtered to only nodes owned by the given owner UUID.
     */
    public List<AccessLogEntry> getLastEntriesForPlayer(String playerUuid, String ownerUuid, int count) {
        List<AccessLogEntry> all = readAll();
        VeilDataManager dm = VeilDataManager.get();
        List<AccessLogEntry> filtered = new ArrayList<>();
        for (AccessLogEntry e : all) {
            if (!playerUuid.equals(e.playerUuid)) continue;
            // Only include entries where the source node is owned by the querying player
            dm.getNode(e.sourceNodeId).ifPresent(node -> {
                if (ownerUuid.equals(node.ownerUuid)) {
                    filtered.add(e);
                }
            });
        }
        int start = Math.max(0, filtered.size() - count);
        List<AccessLogEntry> result = new ArrayList<>(filtered.subList(start, filtered.size()));
        Collections.reverse(result);
        return result;
    }

    /**
     * Clears the entire log file. Irreversible. Server-operator only.
     */
    public void clearLog() {
        if (logPath == null) return;
        try {
            Files.deleteIfExists(logPath);
            LOGGER.info("[Veil] Access log cleared.");
        } catch (IOException e) {
            LOGGER.error("[Veil] Failed to clear access log: {}", e.getMessage());
        }
    }
}
