package com.rtsbuilding.rtsbuilding.network.blueprint;

import com.rtsbuilding.rtsbuilding.Config;
import com.rtsbuilding.rtsbuilding.RtsbuildingMod;
import com.rtsbuilding.rtsbuilding.server.pipeline.context.BlueprintContext;
import com.rtsbuilding.rtsbuilding.server.pipeline.core.PipelineRegistry;
import com.rtsbuilding.rtsbuilding.server.pipeline.core.TypedKey;
import com.rtsbuilding.rtsbuilding.server.network.RtsClientboundPackets;
import com.rtsbuilding.rtsbuilding.server.workflow.model.RtsWorkflowType;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.handling.IPayloadContext;

public final class BlueprintNetworkHandlers {
    private static BlueprintUploadQueue uploads;
    public static final TypedKey<S2CBlueprintStatusPayload> ADMISSION_STATUS =
            new TypedKey<>("blueprintAdmissionStatus", S2CBlueprintStatusPayload.class);

    private BlueprintNetworkHandlers() {
    }

    public static void start() {
        stop();
        uploads = new BlueprintUploadQueue();
    }

    public static void tick() {
        if (uploads != null) uploads.tick();
    }

    public static void stop() {
        if (uploads != null) uploads.close();
        uploads = null;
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
            if (!Config.areBlueprintsEnabled()) {
                reject(player, payload, "screen.rtsbuilding.blueprints.status.disabled", "");
                return;
            }
            var level = player.serverLevel();
            var connection = player.connection;
            var server = level.getServer();
            boolean accepted = uploads != null && uploads.submit(player.getUUID(), payload, player.registryAccess(),
                    Config.maxBlueprintBlocks(), result -> {
                        if (server.getPlayerList().getPlayer(player.getUUID()) != player
                                || player.connection != connection) return;
                        if (player.serverLevel() != level) {
                            reject(player, payload, "screen.rtsbuilding.blueprints.status.submit_rejected", "");
                            return;
                        }
                        if (result.error() != null) reply(player, payload, result.error());
                        else admit(player, payload, result);
                    });
            if (!accepted) {
                reject(player, payload, "screen.rtsbuilding.blueprints.status.admission_busy", "");
            }
        });
    }

    /** 解压完成后重新通过权限、会话和当前配置校验，仍由主线程签发准入回执。 */
    private static void admit(ServerPlayer player, C2SBlueprintPlacePayload payload, BlueprintUploadQueue.Result result) {
        S2CBlueprintStatusPayload response = null;
        try {
            BlueprintContext ctx = BlueprintContext.builder(player)
                    .submissionId(payload.submissionId())
                    .blueprint(result.blueprint())
                    .anchor(payload.anchor())
                    .yRotationSteps(payload.yRotationSteps())
                    .xRotationSteps(payload.xRotationSteps())
                    .zRotationSteps(payload.zRotationSteps())
                    .totalBlocks(result.blueprint().blockCount())
                    .build();
            ctx.setData(BlueprintContext.KEY_TASK_STRUCTURE, result.structure());
            PipelineRegistry.execute(RtsWorkflowType.BLUEPRINT_BUILD, ctx);
            response = ctx.getData(ADMISSION_STATUS);
        } catch (RuntimeException failure) {
            RtsbuildingMod.LOGGER.error("蓝图任务准入失败 {}", payload.submissionId(), failure);
        }
        if (response == null) reject(player, payload, "screen.rtsbuilding.blueprints.status.submit_rejected", "");
        else reply(player, payload, response);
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
