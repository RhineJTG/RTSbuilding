package com.rtsbuilding.rtsbuilding.client.screen.blueprint;

import com.rtsbuilding.rtsbuilding.network.blueprint.S2CBlueprintStatusPayload;

import java.util.UUID;

import static com.rtsbuilding.rtsbuilding.network.blueprint.S2CBlueprintStatusPayload.ERROR;
import static com.rtsbuilding.rtsbuilding.network.blueprint.S2CBlueprintStatusPayload.INFO;

/** 客户端主线程上的一次建造请求。准入回执与已经排队的任务进度分开处理。 */
final class BlueprintBuildSubmission {
    private static final String PREFIX = "screen.rtsbuilding.blueprints.status.";
    private static final long TIMEOUT_MS = 30_000;
    private static final long FEEDBACK_MS = 6_000;

    private final BlueprintLibraryRepository.StatusSink status;
    private UUID requestId;
    private boolean sent;
    private boolean legacy;
    private int overdueLegacyReplies;
    private boolean ambiguousLegacyReply;
    private long changedAt;
    private S2CBlueprintStatusPayload feedback;
    private Runnable onQueued;

    BlueprintBuildSubmission(BlueprintLibraryRepository.StatusSink status) {
        this.status = status;
    }

    boolean pending() {
        return requestId != null;
    }

    boolean waitingForServer() {
        return sent;
    }

    S2CBlueprintStatusPayload feedback() {
        return feedback;
    }

    boolean begin(UUID id, String name, Runnable onQueued, long now) {
        if (pending()) return false;
        requestId = id;
        sent = false;
        this.onQueued = onQueued;
        show(new S2CBlueprintStatusPayload(INFO, PREFIX + "uploading", name), now);
        return true;
    }

    boolean reading(UUID id) {
        return id.equals(requestId) && !sent;
    }

    /** 文件回调仍需匹配 requestId。已发出的包无法撤回，只解除对预览的引用。 */
    boolean discardPreview(long now) {
        if (!pending()) return false;
        if (sent) {
            onQueued = null;
            return false;
        }
        reset();
        show(new S2CBlueprintStatusPayload(INFO, PREFIX + "submit_cancelled", ""), now);
        return true;
    }

    void sent(boolean legacy, long now) {
        sent = true;
        this.legacy = legacy;
        ambiguousLegacyReply = legacy && overdueLegacyReplies > 0;
        show(new S2CBlueprintStatusPayload(INFO, PREFIX + "waiting_server", ""), now);
    }

    void fail(String key, String detail, long now) {
        reset();
        show(new S2CBlueprintStatusPayload(ERROR, key, detail), now);
    }

    void receive(UUID id, S2CBlueprintStatusPayload message, long now) {
        if (id != null) {
            if (!sent || !id.equals(requestId)) return;
        } else if (overdueLegacyReplies > 0 && legacyReply(message.messageKey())) {
            // 同一连接上的匿名回执没有请求 ID。收齐所有准入结果前，不能解锁当前请求。
            overdueLegacyReplies--;
            return;
        } else if (!sent || !legacy || !legacyReply(message.messageKey())) {
            // 后续任务的进度、完成或持久化失败不能解锁正在提交的请求。
            if (pending()) status.set(message.status(), message.messageKey(), message.detail());
            else show(message, now);
            return;
        }
        if (id == null && ambiguousLegacyReply) {
            // 即使已收齐，结果也可能乱序，不能用最后一条回执判定本次成功。
            fail(PREFIX + "submit_uncertain", "", now);
            return;
        }
        if (onQueued != null && message.status() != ERROR && message.messageKey().equals(PREFIX + "queued")) {
            onQueued.run();
        }
        reset();
        show(message, now);
    }

    private static boolean legacyReply(String key) {
        return switch (key) {
            case PREFIX + "queued", PREFIX + "disabled", PREFIX + "empty", PREFIX + "too_large",
                    PREFIX + "too_many_blocks", PREFIX + "parse_failed", PREFIX + "admission_busy",
                    PREFIX + "storage_too_large", PREFIX + "submit_rejected" -> true;
            default -> false;
        };
    }

    void tick(long now) {
        if (pending() && now - changedAt >= TIMEOUT_MS) {
            if (sent && legacy) overdueLegacyReplies++;
            fail(PREFIX + (sent ? "submit_timeout" : "send_failed"), "", now);
        } else if (!pending() && now - changedAt >= FEEDBACK_MS) {
            feedback = null;
        }
    }

    void leaveWorld(boolean disconnected) {
        if (disconnected) overdueLegacyReplies = 0;
        else if (sent && legacy) overdueLegacyReplies++;
        reset();
    }

    void reset() {
        requestId = null;
        onQueued = null;
        sent = false;
        legacy = false;
        ambiguousLegacyReply = false;
        feedback = null;
    }

    private void show(S2CBlueprintStatusPayload message, long now) {
        changedAt = now;
        feedback = message;
        status.set(message.status(), message.messageKey(), message.detail());
    }
}
