package me.threefour.veil;

import me.threefour.veil.command.VeilCommands;
import me.threefour.veil.data.VeilAccessLog;
import me.threefour.veil.data.VeilDataManager;
import me.threefour.veil.portal.VeilPortalManager;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qouteall.imm_ptl.core.api.PortalAPI;
import qouteall.imm_ptl.core.portal.Portal;

public class Veil implements ModInitializer {

    public static final String MOD_ID = "veil";
    public static final Logger LOGGER = LoggerFactory.getLogger("Veil");

    @Override
    public void onInitialize() {
        LOGGER.info("[Veil] Initialising...");

        // Hard dependency check — abort early with a clear message rather than a cryptic NPE later.
        if (!FabricLoader.getInstance().isModLoaded("imm_ptl_core")) {
            throw new RuntimeException(
                "[Veil] Immersive Portals Core (imm_ptl_core) is not installed. " +
                "Veil requires Immersive Portals for Fabric to function. " +
                "Please add it to your mods folder."
            );
        }

        // Initialise the data manager singleton
        VeilDataManager.init();

        // Register /veil commands
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
            VeilCommands.register(dispatcher)
        );

        // Protect Veil doors from being broken by anyone (prevents duping)
        net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents.BEFORE.register((world, player, pos, state, blockEntity) -> {
            if (!(state.getBlock() instanceof net.minecraft.block.DoorBlock)) return true;
            String worldId = world.getRegistryKey().getValue().toString();
            net.minecraft.util.math.BlockPos lowerPos = state.get(net.minecraft.state.property.Properties.DOUBLE_BLOCK_HALF) == net.minecraft.block.enums.DoubleBlockHalf.UPPER ? pos.down() : pos;
            
            me.threefour.veil.data.DoorNode node = VeilDataManager.get().getNodeAt(worldId, lowerPos);
            if (node != null && node.active) {
                if (node.isOwner(player.getUuid())) {
                    player.sendMessage(net.minecraft.text.Text.literal("§cThis Veil door is indestructible. Use /veil unregister to remove it."), true);
                }
                return false; // Cancel break like bedrock silently for others
            }
            return true;
        });

        // Load data when the server world is ready
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            VeilDataManager.get().load(server);
            VeilAccessLog.get().init(server);
        });

        // Save on clean shutdown
        ServerLifecycleEvents.SERVER_STOPPING.register(server ->
            VeilDataManager.get().save()
        );

        // Tick-based portal timeout cleanup
        ServerTickEvents.END_SERVER_TICK.register(server ->
            VeilPortalManager.get().onServerTick(server)
        );

        // Register client-to-server play packet
        net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry.playC2S().register(
            me.threefour.veil.network.ActivatePortalPayload.ID,
            me.threefour.veil.network.ActivatePortalPayload.CODEC
        );

        // Handle C2S portal activation packet
        net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.registerGlobalReceiver(
            me.threefour.veil.network.ActivatePortalPayload.ID,
            (payload, context) -> {
                net.minecraft.util.math.BlockPos pos = payload.pos();
                net.minecraft.server.network.ServerPlayerEntity player = context.player();
                net.minecraft.server.world.ServerWorld world = player.getServerWorld();

                // Normalise pos to bottom half of the door
                net.minecraft.block.BlockState state = world.getBlockState(pos);
                if (!(state.getBlock() instanceof net.minecraft.block.DoorBlock)) return;
                net.minecraft.util.math.BlockPos lowerPos = state.get(net.minecraft.state.property.Properties.DOUBLE_BLOCK_HALF) == net.minecraft.block.enums.DoubleBlockHalf.UPPER ? pos.down() : pos;

                String worldId = world.getRegistryKey().getValue().toString();
                me.threefour.veil.data.DoorNode node = VeilDataManager.get().getNodeAt(worldId, lowerPos);
                if (node == null || !node.active) return;

                // Validate if player is owner or trusted
                if (node.isOwner(player.getUuid()) || node.isTrusted(player.getUuid())) {
                    context.server().execute(() -> {
                        String authMethod = node.isOwner(player.getUuid()) ? "owner" : "trusted";
                        VeilPortalManager.get().tryActivate(player, node, world, authMethod, null);
                    });
                }
            }
        );

        LOGGER.info("[Veil] Ready.");
    }

    public static net.minecraft.text.MutableText getGradientText(String text, int startColor, int endColor) {
        net.minecraft.text.MutableText root = net.minecraft.text.Text.empty();
        int length = text.length();
        if (length == 0) return root;

        int r1 = (startColor >> 16) & 0xFF;
        int g1 = (startColor >> 8) & 0xFF;
        int b1 = startColor & 0xFF;

        int r2 = (endColor >> 16) & 0xFF;
        int g2 = (endColor >> 8) & 0xFF;
        int b2 = endColor & 0xFF;

        for (int i = 0; i < length; i++) {
            float ratio = length > 1 ? (float) i / (length - 1) : 0f;
            int r = (int) (r1 + ratio * (r2 - r1));
            int g = (int) (g1 + ratio * (g2 - g1));
            int b = (int) (b1 + ratio * (b2 - b1));
            int rgb = (r << 16) | (g << 8) | b;

            root.append(net.minecraft.text.Text.literal(String.valueOf(text.charAt(i)))
                .styled(style -> style.withColor(rgb)));
        }
        return root;
    }

    public static net.minecraft.text.MutableText prefix() {
        return getGradientText("[Veil] ", 0x00FFE0, 0xFFD700)
            .append(net.minecraft.text.Text.literal(" "));
    }

    public static net.minecraft.text.MutableText brand(String text) {
        return getGradientText(text, 0x00FFE0, 0xFFD700);
    }

    public static net.minecraft.text.MutableText error(String text) {
        return getGradientText(text, 0xFF416C, 0xFF4B2B);
    }

    public static net.minecraft.text.MutableText info(String text) {
        return getGradientText(text, 0xDA22FF, 0x9733EE);
    }
}
