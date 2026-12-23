package com.rtsbuilding.rtsbuilding.network.blueprint;

import com.mojang.logging.LogUtils;
import com.rtsbuilding.rtsbuilding.common.blueprint.io.BlueprintReaders;
import com.rtsbuilding.rtsbuilding.common.blueprint.model.BlueprintParseException;
import com.rtsbuilding.rtsbuilding.common.blueprint.model.RtsBlueprint;
import com.rtsbuilding.rtsbuilding.server.task.persistence.TaskCodec;
import com.rtsbuilding.rtsbuilding.server.task.persistence.asset.blueprint.BlueprintStructureCodec;
import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.CompoundTag;

import java.util.ArrayDeque;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * 在服务器线程排队和交付，每次只允许一份文件展开。其余请求只持有有界上传数据。
 * 后台只读已发布的注册表，不能访问玩家、世界或执行放置管道。
 */
final class BlueprintUploadQueue implements AutoCloseable {
    static final int MAX_PENDING = 4;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon(true).name("RTSBuilding-BlueprintReader").factory());
    private final ArrayDeque<Request> pending = new ArrayDeque<>();
    private CompletableFuture<Result> active;
    private boolean closed;

    boolean submit(UUID owner, C2SBlueprintPlacePayload payload, RegistryAccess registries,
                   int maxBlocks, Consumer<Result> completion) {
        if (closed || pending.size() >= MAX_PENDING
                || pending.stream().anyMatch(request -> request.owner.equals(owner))) return false;
        pending.addLast(new Request(owner, payload, registries, maxBlocks, completion));
        if (active == null) startNext();
        return true;
    }

    private void startNext() {
        Request request = pending.getFirst();
        byte[] bytes = request.payload.data();
        String name = request.payload.fileName();
        RegistryAccess registries = request.registries;
        int maxBlocks = request.maxBlocks;
        active = CompletableFuture.supplyAsync(() -> read(bytes, name, registries, maxBlocks), worker);
    }

    void tick() {
        if (active == null || !active.isDone()) return;
        Request request = pending.removeFirst();
        var done = active;
        active = null;
        try {
            request.completion.accept(done.join());
        } catch (RuntimeException failure) {
            // 玩家断线等交付错误不能打断本刻的其他任务或阻塞下一名玩家。
            LogUtils.getLogger().error("交付蓝图提交结果失败 {}", request.payload.submissionId(), failure);
        } finally {
            if (!closed && active == null && !pending.isEmpty()) startNext();
        }
    }

    private static Result read(byte[] bytes, String name, RegistryAccess registries, int maxBlocks) {
        try {
            RtsBlueprint blueprint = BlueprintReaders.parse(bytes, name, registries);
            if (blueprint.blockCount() == 0) return Result.failure("empty", "");
            if (maxBlocks > 0 && blueprint.blockCount() > maxBlocks) {
                return Result.failure("too_many_blocks", blueprint.blockCount() + "/" + maxBlocks);
            }
            return new Result(blueprint, BlueprintStructureCodec.encode(blueprint), null);
        } catch (TaskCodec.TaskCodecException tooLarge) {
            return Result.failure("storage_too_large", "");
        } catch (BlueprintParseException | RuntimeException failure) {
            return Result.failure("parse_failed", failure.getMessage());
        }
    }

    @Override
    public void close() {
        closed = true;
        pending.clear();
        active = null;
        worker.shutdownNow();
    }

    private record Request(UUID owner, C2SBlueprintPlacePayload payload, RegistryAccess registries,
                           int maxBlocks, Consumer<Result> completion) {}

    record Result(RtsBlueprint blueprint, CompoundTag structure, S2CBlueprintStatusPayload error) {
        private static Result failure(String key, String detail) {
            return new Result(null, null, new S2CBlueprintStatusPayload(
                    S2CBlueprintStatusPayload.ERROR, "screen.rtsbuilding.blueprints.status." + key, detail));
        }
    }
}
