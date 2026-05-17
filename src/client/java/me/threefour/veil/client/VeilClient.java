package me.threefour.veil.client;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import org.lwjgl.glfw.GLFW;

public class VeilClient implements ClientModInitializer {

    public static KeyBinding activatePortalKey;

    @Override
    public void onInitializeClient() {
        // Register custom client keybinding for activating a Veil portal (defaults to key V)
        activatePortalKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
            "key.veil.activate_portal",
            InputUtil.Type.KEYSYM,
            GLFW.GLFW_KEY_V,
            "category.veil.general"
        ));

        // Listen for key presses at the end of every client tick
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (client.player == null || client.world == null) return;

            while (activatePortalKey.wasPressed()) {
                if (client.crosshairTarget instanceof net.minecraft.util.hit.BlockHitResult blockHit) {
                    net.minecraft.util.math.BlockPos pos = blockHit.getBlockPos();
                    net.minecraft.block.BlockState state = client.world.getBlockState(pos);
                    if (state.getBlock() instanceof net.minecraft.block.DoorBlock) {
                        // Send custom activation packet to server for the targeted door
                        net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking.send(
                            new me.threefour.veil.network.ActivatePortalPayload(pos)
                        );
                    }
                }
            }
        });
    }
}
