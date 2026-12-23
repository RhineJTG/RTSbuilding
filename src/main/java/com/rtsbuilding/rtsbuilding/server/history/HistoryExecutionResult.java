package com.rtsbuilding.rtsbuilding.server.history;

import net.minecraft.core.BlockPos;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/** 撤回执行结果；按具体位置推进，避免跳过中间格时误裁历史前缀。 */
public record HistoryExecutionResult(int executedCount, Set<BlockPos> completedPositions) {
    public HistoryExecutionResult {
        // 密集立方体的 BlockPos 哈希集中在狭窄的区间。Set.copyOf 的线性探测会使
        // 大范围撤销和重做长时间阻塞主线程。按桶查询，并保留结果的快照隔离。
        Set<BlockPos> frozen = HashSet.newHashSet(completedPositions.size());
        for (BlockPos pos : completedPositions) frozen.add(pos.immutable());
        completedPositions = Collections.unmodifiableSet(frozen);
    }
}
