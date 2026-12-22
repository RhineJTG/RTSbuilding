package com.rtsbuilding.rtsbuilding.server.task;

import com.rtsbuilding.rtsbuilding.server.pipeline.context.BlueprintContext;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

import javax.annotation.Nullable;
import java.util.LinkedList;

/**
 * 蓝图任务的执行载荷，拥有准备阶段和放置阶段之间的唯一运行时游标。
 *
 * <p>它不执行世界、材料或 Capability 副作用；这里只把原先一次性完成的计划计算、
 * 排序和队列生成拆成预算内的小步。真正放置仍由服务端主线程上的蓝图执行器完成。</p>
 */
public final class BlueprintTaskPayload implements TaskPayload {
    private final BlueprintContext context;
    private final ResourceKey<Level> dimension;
    private BlueprintPreparation preparation;
    private long lastPreparationReportTick = Long.MIN_VALUE;
    private long lastCheckpointTick = Long.MIN_VALUE;
    private final NoProgressCycleTracker placementCycle = new NoProgressCycleTracker();

    public BlueprintTaskPayload(BlueprintContext context, @Nullable LinkedList<Integer> restoredRemaining) {
        this(context, restoredRemaining, context.player().serverLevel().dimension());
    }

    public BlueprintTaskPayload(BlueprintContext context, @Nullable LinkedList<Integer> restoredRemaining,
            ResourceKey<Level> dimension) {
        this.context = context;
        this.dimension = dimension;
        context.setData(BlueprintContext.KEY_SOURCE_DIMENSION, dimension);
        preparation = new BlueprintPreparation(context.getBlueprint(), context.getAnchor(),
                context.getData(BlueprintContext.KEY_CENTER_OFFSET), context.getYRotationSteps(),
                context.getXRotationSteps(), context.getZRotationSteps(), restoredRemaining);
    }

    public BlueprintContext context() {
        return context;
    }

    public ServerPlayer player() {
        return context.player();
    }

    public ResourceKey<Level> dimension() {
        return dimension;
    }

    public int workflowEntryId() {
        Integer entryId = context.getData(
                com.rtsbuilding.rtsbuilding.server.pipeline.core.PipelineContext.KEY_WORKFLOW_ENTRY_ID);
        return entryId == null ? -1 : entryId;
    }

    public boolean ready() {
        return preparation == null;
    }

    public void beginPlacementCycle(int candidates) {
        placementCycle.beginIfIdle(candidates);
    }

    public boolean recordDeferredPlacement() {
        return placementCycle.deferredOne();
    }

    public void recordPlacementProgress(int unresolvedCandidates) {
        placementCycle.progressed(unresolvedCandidates);
    }

    public void resetPlacementCycle() {
        placementCycle.reset();
    }

    /** 正常进度最多每秒写一次快照；等待和终态由调用方强制写。 */
    public boolean shouldCheckpoint(boolean force) {
        long tick = player().serverLevel().getGameTime();
        if (!force && lastCheckpointTick != Long.MIN_VALUE && tick - lastCheckpointTick < 20L) {
            return false;
        }
        lastCheckpointTick = tick;
        return true;
    }

    TaskStepResult prepare(TaskBudget budget) {
        TaskStepResult result = preparation.advance(budget);
        if (preparation.ready()) {
            context.setPlacementPlans(preparation.plans());
            context.setRemainingQueue(preparation.remaining());
            context.setPreparing(false);
            preparation = null;
        }
        return result;
    }

    /** 只为持续超过一秒的准备阶段采样，准备进度不计入实际落块数。 */
    @Nullable
    String preparationProgress(long tick) {
        if (preparation == null) return null;
        if (lastPreparationReportTick == Long.MIN_VALUE) lastPreparationReportTick = tick;
        if (tick - lastPreparationReportTick < 20L) return null;
        lastPreparationReportTick = tick;
        return preparation.preparedBlocks() + "/" + context.getBlueprint().blockCount();
    }
}
