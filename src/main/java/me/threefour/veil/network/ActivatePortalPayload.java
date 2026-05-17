package me.threefour.veil.network;

import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;

public record ActivatePortalPayload(BlockPos pos) implements CustomPayload {
    public static final CustomPayload.Id<ActivatePortalPayload> ID = new CustomPayload.Id<>(Identifier.of("veil", "activate_portal"));

    public static final PacketCodec<RegistryByteBuf, ActivatePortalPayload> CODEC = PacketCodec.tuple(
        BlockPos.PACKET_CODEC, ActivatePortalPayload::pos,
        ActivatePortalPayload::new
    );

    @Override
    public Id<? extends CustomPayload> getId() {
        return ID;
    }
}
