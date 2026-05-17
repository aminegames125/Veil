package me.threefour.veil.data;

import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.LoreComponent;
import net.minecraft.component.type.NbtComponent;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.text.Text;

import java.text.SimpleDateFormat;
import java.util.*;

/**
 * Factory for creating Veil key items (trip wire hooks with key NBT data).
 * The item is a token — all authority lives server-side in the {@link VeilKey} record.
 */
public final class VeilKeyItem {

    private VeilKeyItem() {}

    private static final SimpleDateFormat DATE_FORMAT = new SimpleDateFormat("yyyy-MM-dd HH:mm");

    /**
     * Creates a Veil key item stack from a key record.
     * Sets NBT, display name, and lore lines.
     *
     * @param key            the server-side key record
     * @param destNodeName   a short human label for the destination (e.g. position string)
     */
    public static ItemStack createKeyItem(VeilKey key, String destNodeName) {
        ItemStack stack = new ItemStack(Items.TRIPWIRE_HOOK, 1);

        // Set custom NBT data
        NbtCompound nbt = new NbtCompound();
        nbt.putString("veil_key_id", key.keyId);
        nbt.putString("veil_validation_token", key.validationToken);
        nbt.putString("veil_source_node_id", key.sourceNodeId);
        nbt.putString("veil_display_type", key.displayType);
        stack.set(DataComponentTypes.CUSTOM_DATA, NbtComponent.of(nbt));

        // Set custom display name — feels like an engraved label
        String displayName = "§6⚷ " + key.displayType + " §7— " + destNodeName;
        stack.set(DataComponentTypes.CUSTOM_NAME, Text.literal(displayName));

        // Build lore lines
        List<Text> lore = new ArrayList<>();
        lore.add(Text.literal("§8─────────────────────────"));
        lore.add(Text.literal("§7Passage to §f" + destNodeName));

        if (key.expiryTimestamp != null) {
            String expiryStr = DATE_FORMAT.format(new Date(key.expiryTimestamp));
            lore.add(Text.literal("§7Expires: §e" + expiryStr));
        } else {
            lore.add(Text.literal("§7Expires: §anever"));
        }

        if (key.usesRemaining != null) {
            lore.add(Text.literal("§7Uses: §e" + key.usesRemaining));
        } else {
            lore.add(Text.literal("§7Uses: §aunlimited"));
        }

        lore.add(Text.literal("§8─────────────────────────"));
        lore.add(Text.literal("§8" + key.keyId.substring(0, 8) + "…"));

        stack.set(DataComponentTypes.LORE, new LoreComponent(lore));

        // Max stack size 1 (non-stackable)
        stack.set(DataComponentTypes.MAX_STACK_SIZE, 1);

        return stack;
    }

    /**
     * Infers a display type label from the key's field combination.
     */
    public static String inferDisplayType(VeilKey key) {
        if (key.usesRemaining != null && key.usesRemaining == 1) {
            return "One-Use Key";
        }
        if (key.expiryTimestamp != null && key.usesRemaining == null) {
            // Could be "Guest Key" or "Timed Key" — check if it's short-lived (≤24h)
            long duration = key.expiryTimestamp - System.currentTimeMillis();
            if (duration <= 24 * 60 * 60 * 1000L) {
                return "Guest Key";
            }
            return "Timed Key";
        }
        if (key.expiryTimestamp == null && key.usesRemaining == null) {
            return "Personal Key";
        }
        return "Key";
    }

    // TODO: v3 — master key display type
    // TODO: v3 — custom model data for visual customization
}
