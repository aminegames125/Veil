package me.threefour.veil.mixin;

import me.threefour.veil.data.DoorNode;
import me.threefour.veil.data.VeilDataManager;
import me.threefour.veil.data.VeilKey;
import me.threefour.veil.permission.VeilPermissions;
import me.threefour.veil.portal.VeilPortalManager;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.DoorBlock;
import net.minecraft.block.enums.DoubleBlockHalf;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.NbtComponent;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.state.property.Properties;
import net.minecraft.util.ActionResult;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Optional;

/**
 * Intercepts door block interaction ({@code onUse}) on the server side.
 *
 * <p>If the clicked block is a registered Veil node and the interacting player
 * has permission, we attempt to spawn a portal.  If the portal spawns
 * successfully we return {@link ActionResult#SUCCESS} to suppress the vanilla
 * door-open toggle.  In all other cases we return {@link ActionResult#PASS} so
 * vanilla handles it normally — guests never know anything is different.
 *
 * <p>v2 permission check order (Section 14):
 * 1. Owner → authorized
 * 2. Trusted → authorized
 * 3. allowKeyOverride check
 * 4. Key item in main hand check
 * 5. Key validation
 * 6. Key valid → authorized via key with key's destination
 */
@Mixin(DoorBlock.class)
public abstract class DoorInteractMixin {

    @Inject(
        method = "onUse",
        at = @At("HEAD"),
        cancellable = true
    )
    private void veil$onDoorUse(
            BlockState state,
            World world,
            BlockPos pos,
            PlayerEntity player,
            BlockHitResult hit,
            CallbackInfoReturnable<ActionResult> cir
    ) {
        // Only run server-side
        if (world.isClient()) return;
        if (!(player instanceof ServerPlayerEntity serverPlayer)) return;
        if (!(world instanceof ServerWorld serverWorld)) return;

        // Normalise to bottom half position (doors are two blocks tall)
        BlockPos bottomPos = state.contains(Properties.DOUBLE_BLOCK_HALF)
                && state.get(Properties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER
                ? pos.down()
                : pos;

        String worldId = serverWorld.getRegistryKey().getValue().toString();
        DoorNode node = VeilDataManager.get().getNodeAt(worldId, bottomPos);

        // Not a registered Veil door — let vanilla handle it
        if (node == null || !node.active) return;

        // Step 1: Is the player holding a Veil key item in main hand? (Takes precedence)
        ItemStack mainHand = serverPlayer.getMainHandStack();
        if (!mainHand.isEmpty()) {
            NbtCompound keyNbt = getVeilKeyNbt(mainHand);
            if (keyNbt != null) {
                String itemKeyId = keyNbt.contains("veil_key_id") ? keyNbt.getString("veil_key_id") : null;
                String itemToken = keyNbt.contains("veil_validation_token") ? keyNbt.getString("veil_validation_token") : null;

                if (itemKeyId != null && itemToken != null) {
                    Optional<VeilKey> keyOpt = VeilDataManager.get().getKey(itemKeyId);
                    if (keyOpt.isPresent()) {
                        VeilKey key = keyOpt.get();

                        // Step 2: Full key validation (Section 9)
                        if (!key.revoked
                                && key.isAllowedPlayer(serverPlayer.getUuid())
                                && key.matchesToken(itemToken)
                                && (key.expiryTimestamp == null || System.currentTimeMillis() < key.expiryTimestamp)
                                && (key.usesRemaining == null || key.usesRemaining > 0)) {

                            // Check destination node exists and is active
                            Optional<DoorNode> destNodeOpt = VeilDataManager.get().getNode(key.destinationNodeId);
                            if (destNodeOpt.isPresent() && destNodeOpt.get().active) {
                                DoorNode destNode = destNodeOpt.get();

                                // Same world check
                                if (destNode.worldId.equals(node.worldId)) {
                                    // Step 3: Key is valid — authorize via key with key's destination
                                    boolean activated = VeilPortalManager.get().tryActivateWithKeyDestination(
                                            serverPlayer, node, destNode, serverWorld, key);
                                    if (activated) {
                                        cir.setReturnValue(ActionResult.SUCCESS);
                                        return;
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // ── Normal Access Checks (Brings player to default link) ────────────────

        // Only allow default portal link activation if the player is pressing the keybind (sneaking / crouching)
        if (serverPlayer.isSneaking()) {
            // Step 4: Owner check
            if (node.isOwner(serverPlayer.getUuid())) {
                boolean activated = VeilPortalManager.get().tryActivate(serverPlayer, node, serverWorld, "owner", null);
                if (activated) {
                    cir.setReturnValue(ActionResult.SUCCESS);
                }
                return;
            }

            // Step 5: Trusted list check
            if (node.isTrusted(serverPlayer.getUuid())) {
                boolean activated = VeilPortalManager.get().tryActivate(serverPlayer, node, serverWorld, "trusted", null);
                if (activated) {
                    cir.setReturnValue(ActionResult.SUCCESS);
                }
                return;
            }
        }
    }

    /**
     * Extract Veil key NBT from an item stack.
     * Returns null if the item is not a Veil key.
     */
    private static NbtCompound getVeilKeyNbt(ItemStack stack) {
        NbtComponent nbtComponent = stack.get(DataComponentTypes.CUSTOM_DATA);
        if (nbtComponent == null) return null;
        NbtCompound nbt = nbtComponent.copyNbt();
        if (nbt.contains("veil_key_id")) return nbt;
        return null;
    }
}
