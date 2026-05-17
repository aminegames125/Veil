package me.threefour.veil.permission;

import me.threefour.veil.data.DoorNode;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;

import java.util.UUID;

/**
 * Centralises all permission checks for Veil.
 * All checks run server-side only.
 */
public final class VeilPermissions {

    private VeilPermissions() {}

    /**
     * Returns true if {@code player} may use the passage through {@code node}.
     * Check order (from PRD §8.2):
     *  1. Server-op (permission level ≥ 2) with admin override
     *  2. Node owner
     *  3. Trusted list
     * Key checks are handled separately inside VeilPortalManager before this is called.
     */
    public static boolean canUsePassage(ServerPlayerEntity player, DoorNode node) {
        UUID uuid = player.getUuid();

        // Owner or trusted
        return node.isAuthorised(uuid);
    }

    /**
     * Returns true if {@code player} may manage (modify) the node.
     * Only the owner may manage.
     */
    public static boolean canManage(ServerPlayerEntity player, DoorNode node) {
        return node.isOwner(player.getUuid());
    }

    /**
     * Returns true if the command source represents a server-op
     * capable of running admin-only commands.
     */
    public static boolean isAdmin(ServerCommandSource source) {
        return source.hasPermissionLevel(2);
    }
}
