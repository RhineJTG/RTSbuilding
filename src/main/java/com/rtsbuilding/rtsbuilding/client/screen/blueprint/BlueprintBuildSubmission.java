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
    private long changedAt;
    private S2CBlueprintStatusPayload feedback;
    private Runnable onQueued;

    BlueprintBuildSubmission(BlueprintLibraryRepository.StatusSink status) {
        this.status = status;
    }

    boolean pending() {
        return requestId != null;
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

    void sent(boolean legacy, long now) {
        sent = true;
        this.legacy = legacy;
        show(new S2CBlueprintStatusPayload(INFO, PREFIX + "waiting_server", ""), now);
    }

    void fail(String key, String detail, long now) {
        reset();
        show(new S2CBlueprintStatusPayload(ERROR, key, detail), now);
    }

    void receive(UUID id, S2CBlueprintStatusPayload message, long now) {
        if (id != null) {
            if (!sent || !id.equals(requestId)) return;
        } else if (!sent || !legacy || !legacyReply(message.messageKey())) {
            // 后续任务的进度、完成或持久化失败不能解锁正在提交的请求。
            if (pending()) status.set(message.status(), message.messageKey(), message.detail());
            else show(message, now);
            return;
        }
        if (message.status() != ERROR && message.messageKey().equals(PREFIX + "queued")) {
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
            fail(PREFIX + (sent ? "submit_timeout" : "send_failed"), "", now);
        } else if (!pending() && now - changedAt >= FEEDBACK_MS) {
            feedback = null;
        }
    }

    void reset() {
        requestId = null;
        onQueued = null;
        sent = false;
        feedback = null;
    }

    private void show(S2CBlueprintStatusPayload message, long now) {
        changedAt = now;
        feedback = message;
        status.set(message.status(), message.messageKey(), message.detail());
    }
}
