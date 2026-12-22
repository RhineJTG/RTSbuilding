package com.rtsbuilding.rtsbuilding.server.task;

import com.rtsbuilding.rtsbuilding.common.blueprint.model.RtsBlueprint;
import com.rtsbuilding.rtsbuilding.server.pipeline.blueprint.BlockPlacementPlanner;
import com.rtsbuilding.rtsbuilding.server.pipeline.blueprint.BlockPlacementPlanner.PlacementPlan;
import net.minecraft.core.BlockPos;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedList;
import java.util.List;
import java.util.PriorityQueue;

/** 只做无世界副作用的计算。所有索引排完后再向任务和进度刷新器发布完整队列。 */
final class BlueprintPreparation {
    // 纯计算按批计费，仍逐项检查截止时间。每片至多占用默认 8 ms 总预算的 1/8。
    private static final int OPERATIONS_PER_UNIT = 256;
    private static final long MAX_SLICE_NANOS = 1_000_000L;

    private record OrderedIndex(int index, int y, double distanceSquared) {
        private static final Comparator<OrderedIndex> ORDER = Comparator.comparingInt(OrderedIndex::y)
                .thenComparingDouble(OrderedIndex::distanceSquared)
                .thenComparingInt(OrderedIndex::index);
    }

    private final RtsBlueprint blueprint;
    private final BlockPlacementPlanner planner;
    private final BlockPos center;
    private final List<PlacementPlan> plans;
    private final PriorityQueue<OrderedIndex> order;
    private final LinkedList<Integer> remaining;

    BlueprintPreparation(RtsBlueprint blueprint, BlockPos anchor, BlockPos offset,
            int ySteps, int xSteps, int zSteps, @Nullable LinkedList<Integer> restored) {
        this.blueprint = blueprint;
        planner = new BlockPlacementPlanner(anchor, offset, ySteps, xSteps, zSteps);
        center = anchor.offset(offset);
        plans = new ArrayList<>(blueprint.blockCount());
        // 恢复任务保留原有缺料轮转顺序，禁止重新排序或重新加入已完成的目标。
        order = restored == null ? new PriorityQueue<>(Math.max(1, blueprint.blockCount()), OrderedIndex.ORDER) : null;
        remaining = restored == null ? new LinkedList<>() : new LinkedList<>(restored);
    }

    TaskStepResult advance(TaskBudget budget) {
        long reserve = Math.max(0L, budget.remainingNanos() - MAX_SLICE_NANOS);
        int operations = 0;
        long limit = (long) budget.maxUnits() * OPERATIONS_PER_UNIT;
        while (operations < limit && !ready() && budget.remainingNanos() > reserve) {
            int index = plans.size();
            if (index < blueprint.blockCount()) {
                PlacementPlan plan = planner.plan(blueprint.blocks().get(index));
                plans.add(plan);
                if (order != null) {
                    order.add(plan == null
                            ? new OrderedIndex(index, Integer.MAX_VALUE, Double.MAX_VALUE)
                            : new OrderedIndex(index, plan.target().getY(), plan.target().distSqr(center)));
                }
            } else {
                remaining.addLast(order.remove().index());
            }
            operations++;
        }
        // 重新排到调度器队尾。若本 tick 还有时间和单位，允许继续准备或开始首片放置。
        return TaskStepResult.continueWith(Math.ceilDiv(operations, OPERATIONS_PER_UNIT), 0, 0, 0);
    }

    boolean ready() {
        return plans.size() == blueprint.blockCount() && (order == null || order.isEmpty());
    }

    int preparedBlocks() {
        return order == null ? plans.size() : (plans.size() + remaining.size()) / 2;
    }

    List<PlacementPlan> plans() {
        return Collections.unmodifiableList(plans);
    }

    LinkedList<Integer> remaining() {
        return remaining;
    }
}
