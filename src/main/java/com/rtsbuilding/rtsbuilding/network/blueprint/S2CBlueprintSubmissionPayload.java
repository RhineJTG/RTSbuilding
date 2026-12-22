package com.rtsbuilding.rtsbuilding.network.blueprint;

import com.rtsbuilding.rtsbuilding.RtsbuildingMod;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.UUID;

/** 一次提交的准入回执。可选通道保留旧端的状态包格式，任务后续进度仍走原通道。 */
public record S2CBlueprintSubmissionPayload(UUID submissionId, S2CBlueprintStatusPayload status)
        implements CustomPacketPayload {
    public static final Type<S2CBlueprintSubmissionPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(RtsbuildingMod.MODID, "s2c_blueprint_submission"));

    public static final StreamCodec<RegistryFriendlyByteBuf, S2CBlueprintSubmissionPayload> STREAM_CODEC =
            StreamCodec.of((buf, payload) -> {
                buf.writeUUID(payload.submissionId());
                S2CBlueprintStatusPayload.STREAM_CODEC.encode(buf, payload.status());
            }, buf -> new S2CBlueprintSubmissionPayload(
                    buf.readUUID(), S2CBlueprintStatusPayload.STREAM_CODEC.decode(buf)));

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
