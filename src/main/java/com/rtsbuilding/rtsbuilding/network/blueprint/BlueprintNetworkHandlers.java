package com.rtsbuilding.rtsbuilding.network.blueprint;

import com.rtsbuilding.rtsbuilding.common.blueprint.io.BlueprintReaders;
import com.rtsbuilding.rtsbuilding.common.blueprint.model.BlueprintParseException;
import com.rtsbuilding.rtsbuilding.common.blueprint.model.RtsBlueprint;
import com.rtsbuilding.rtsbuilding.server.pipeline.context.BlueprintContext;
import com.rtsbuilding.rtsbuilding.server.pipeline.core.PipelineRegistry;
import com.rtsbuilding.rtsbuilding.server.pipeline.core.TypedKey;
import com.rtsbuilding.rtsbuilding.server.network.RtsClientboundPackets;
import com.rtsbuilding.rtsbuilding.server.workflow.model.RtsWorkflowType;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.handling.IPayloadContext;

public final class BlueprintNetworkHandlers {
    public static final TypedKey<S2CBlueprintStatusPayload> ADMISSION_STATUS =
            new TypedKey<>("blueprintAdmissionStatus", S2CBlueprintStatusPayload.class);

    private BlueprintNetworkHandlers() {
    }

    public static void handlePlace(C2SBlueprintPlacePayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player)) {
                return;
            }
            if (payload.data() == null || payload.data().length <= 0) {
                reject(player, payload, "screen.rtsbuilding.blueprints.status.empty", "");
                return;
            }
            if (payload.data().length > C2SBlueprintPlacePayload.MAX_FILE_BYTES) {
                reject(player, payload, "screen.rtsbuilding.blueprints.status.too_large", "");
                return;
            }
            try {
                RtsBlueprint blueprint = BlueprintReaders.parse(payload.data(), payload.fileName(), player.registryAccess());
                BlueprintContext ctx = BlueprintContext.builder(player)
                        .submissionId(payload.submissionId())
                        .blueprint(blueprint)
                        .anchor(payload.anchor())
                        .yRotationSteps(payload.yRotationSteps())
                        .xRotationSteps(payload.xRotationSteps())
                        .zRotationSteps(payload.zRotationSteps())
                        .totalBlocks(blueprint.blocks().size())
                        .build();
                PipelineRegistry.execute(RtsWorkflowType.BLUEPRINT_BUILD, ctx);
                S2CBlueprintStatusPayload response = ctx.getData(ADMISSION_STATUS);
                if (response == null) {
                    // 功能门控、会话校验或管道异常可能在准入阶段前退出。
                    reject(player, payload, "screen.rtsbuilding.blueprints.status.submit_rejected", "");
                } else {
                    reply(player, payload, response);
                }
            } catch (BlueprintParseException ex) {
                reject(player, payload, "screen.rtsbuilding.blueprints.status.parse_failed", ex.getMessage());
            }
        });
    }

    private static void reject(ServerPlayer player, C2SBlueprintPlacePayload request, String key, String detail) {
        reply(player, request, new S2CBlueprintStatusPayload(S2CBlueprintStatusPayload.ERROR, key, detail));
    }

    private static void reply(ServerPlayer player, C2SBlueprintPlacePayload request, S2CBlueprintStatusPayload status) {
        if (player.connection != null && player.connection.hasChannel(S2CBlueprintSubmissionPayload.TYPE)) {
            RtsClientboundPackets.sendToPlayer(player, new S2CBlueprintSubmissionPayload(request.submissionId(), status));
        } else {
            RtsClientboundPackets.sendToPlayer(player, status);
        }
    }

    public static void send(ServerPlayer player, byte status, String messageKey, String detail) {
        RtsClientboundPackets.sendToPlayer(player, new S2CBlueprintStatusPayload(status, messageKey, detail));
    }
}
