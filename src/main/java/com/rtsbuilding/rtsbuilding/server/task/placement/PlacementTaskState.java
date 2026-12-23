package com.rtsbuilding.rtsbuilding.server.task.placement;

import com.rtsbuilding.rtsbuilding.common.mining.MiningLimits;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;

import java.util.AbstractList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.RandomAccess;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.stream.Stream;

/**
 * detached placement executor 的完整纯值状态。
 *
 * <p>{@code definition} 只描述不可变放置参数和目标列表；cursor、成功/失败计数与历史位置
 * 在这里单独成为权威值。每个 slice 可以临时重建 PlaceBatchJob，但不能把该临时对象放回
 * Session，也不能把其 mutable 字段当作跨 tick 状态源。</p>
 */
public final class PlacementTaskState {
    /** 普通建造/蓝图任务的完整目标表示上限，不是玩家当前操作的默认数量。 */
    public static final int MAX_TARGETS = MiningLimits.MAX_VOLUME;
    private final FrozenDefinition definition;
    private final int workflowEntryId;
    private final int totalUnits;
    private final int cursorUnits;
    private final int succeededUnits;
    private final int failedUnits;
    private final Progress progress;
    private final PlacementResumePolicy resumePolicy;
    private final boolean creativeOperation;

    public PlacementTaskState(
            CompoundTag definition, int workflowEntryId, int totalUnits, int cursorUnits,
            int succeededUnits, int failedUnits, List<BlockPos> placedPositions,
            PlacementResumePolicy resumePolicy, boolean creativeOperation,
            List<CompoundTag> historyRecords) {
        this(new FrozenDefinition(definition), workflowEntryId, totalUnits, cursorUnits, succeededUnits,
                failedUnits, Progress.initial(placedPositions, copyTags(historyRecords)), resumePolicy, creativeOperation);
    }

    /** 解码器已取得历史 Tag 的独占副本，避免载入时再复制一次整个历史树。 */
    static PlacementTaskState fromDecoded(
            CompoundTag definition, int workflowEntryId, int totalUnits, int cursorUnits,
            int succeededUnits, int failedUnits, List<BlockPos> placedPositions,
            PlacementResumePolicy resumePolicy, boolean creativeOperation,
            List<CompoundTag> historyRecords) {
        return new PlacementTaskState(new FrozenDefinition(definition), workflowEntryId, totalUnits,
                cursorUnits, succeededUnits, failedUnits, Progress.initial(placedPositions, List.copyOf(historyRecords)),
                resumePolicy, creativeOperation);
    }

    private PlacementTaskState(
            FrozenDefinition definition, int workflowEntryId, int totalUnits, int cursorUnits,
            int succeededUnits, int failedUnits, Progress progress,
            PlacementResumePolicy resumePolicy, boolean creativeOperation) {
        Objects.requireNonNull(resumePolicy, "resumePolicy");
        if (workflowEntryId < -1) throw new IllegalArgumentException("workflowEntryId 不能小于 -1");
        if (totalUnits < 0 || totalUnits > MAX_TARGETS
                || cursorUnits < 0 || succeededUnits < 0 || failedUnits < 0) {
            throw new IllegalArgumentException("placement 计数不能为负数");
        }
        if (cursorUnits > totalUnits) throw new IllegalArgumentException("cursorUnits 不能超过 totalUnits");
        if ((long) succeededUnits + failedUnits > cursorUnits) {
            throw new IllegalArgumentException("成功与失败数不能超过 cursorUnits");
        }
        if (progress.size() != succeededUnits) {
            throw new IllegalArgumentException("placedPositions 数量必须等于 succeededUnits");
        }
        this.definition = definition;
        this.workflowEntryId = workflowEntryId;
        this.totalUnits = totalUnits;
        this.cursorUnits = cursorUnits;
        this.succeededUnits = succeededUnits;
        this.failedUnits = failedUnits;
        this.progress = progress;
        this.resumePolicy = resumePolicy;
        this.creativeOperation = creativeOperation;
    }

    /** 兼容创建默认策略快照的调用点；持久 codec 会显式保存策略。 */
    public PlacementTaskState(
            CompoundTag definition,
            int workflowEntryId,
            int totalUnits,
            int cursorUnits,
            int succeededUnits,
            int failedUnits,
            List<BlockPos> placedPositions) {
        this(definition, workflowEntryId, totalUnits, cursorUnits, succeededUnits, failedUnits,
                placedPositions, PlacementResumePolicy.DEFAULT, false, List.of());
    }

    public PlacementTaskState(
            CompoundTag definition, int workflowEntryId, int totalUnits, int cursorUnits,
            int succeededUnits, int failedUnits, List<BlockPos> placedPositions,
            PlacementResumePolicy resumePolicy) {
        this(definition, workflowEntryId, totalUnits, cursorUnits, succeededUnits, failedUnits,
                placedPositions, resumePolicy, false, List.of());
    }

    /** 防止调用方绕过 snapshot revision 修改定义 NBT。 */
    public CompoundTag definition() {
        return definition.copy();
    }

    /** 执行期间只读取少量参数和当前坐标；完整 NBT 仅在持久化边界生成。 */
    public FrozenDefinition frozenDefinition() { return definition; }

    public int workflowEntryId() { return workflowEntryId; }
    public int totalUnits() { return totalUnits; }
    public int cursorUnits() { return cursorUnits; }
    public int succeededUnits() { return succeededUnits; }
    public int failedUnits() { return failedUnits; }
    public List<BlockPos> placedPositions() {
        return progress.flatten(Progress::positions, BlockPos[]::new);
    }
    public PlacementResumePolicy resumePolicy() { return resumePolicy; }
    public boolean creativeOperation() { return creativeOperation; }

    public List<CompoundTag> historyRecords() {
        return historyStream().toList();
    }

    /** 终态登记撤销时逐条复制并解码，避免同时持有第二棵完整历史树。 */
    public Stream<CompoundTag> historyStream() {
        return frozenHistoryRecords().stream().map(CompoundTag::copy);
    }

    /** 只供编码器在检查点读取；写入可变 NBT 时必须复制相应字段。 */
    List<CompoundTag> frozenHistoryRecords() {
        return progress.records().isEmpty() ? List.of() : progress.flatten(Progress::records, CompoundTag[]::new);
    }

    /** 兼容需要完整结果的旧调用点，避免通过目标集合泄露内部 Tag。 */
    public void appendFrozenProgressTo(
            List<BlockPos> positionDestination, List<CompoundTag> historyDestination) {
        Objects.requireNonNull(positionDestination, "positionDestination").addAll(placedPositions());
        Objects.requireNonNull(historyDestination, "historyDestination").addAll(historyRecords());
    }

    /** 当前状态是否已经消费全部目标。 */
    public boolean complete() {
        return cursorUnits >= totalUnits;
    }

    /** 仅冻结本片新增结果。旧任务第一次解析出放置状态时可同时升级定义。 */
    public PlacementTaskState appendSlice(
            FrozenDefinition nextDefinition, int nextCursor, int nextFailed,
            List<BlockPos> addedPositions, List<CompoundTag> addedRecords) {
        if (nextDefinition.targets != definition.targets) {
            throw new IllegalArgumentException("placement slice 不能替换任务目标");
        }
        if (nextCursor < cursorUnits || nextFailed < failedUnits
                || (long) addedPositions.size() + nextFailed - failedUnits > nextCursor - cursorUnits) {
            throw new IllegalArgumentException("placement slice 进度无效");
        }
        Progress next = progress.append(addedPositions, addedRecords);
        return new PlacementTaskState(nextDefinition, workflowEntryId, totalUnits,
                nextCursor, next.size(), nextFailed, next, resumePolicy, creativeOperation);
    }

    /** 兼容提供完整进度的旧调用点。 */
    public PlacementTaskState advance(
            int nextCursor, int nextSucceeded, int nextFailed, List<BlockPos> nextPlacedPositions,
            List<CompoundTag> nextHistoryRecords) {
        return new PlacementTaskState(definition, workflowEntryId, totalUnits,
                nextCursor, nextSucceeded, nextFailed, Progress.initial(nextPlacedPositions, copyTags(nextHistoryRecords)),
                resumePolicy, creativeOperation);
    }

    /** 使用兼容恢复后升级过的不可变 definition 推进任务，其他进度字段保持同一语义。 */
    public PlacementTaskState advance(
            CompoundTag nextDefinition, int nextCursor, int nextSucceeded, int nextFailed,
            List<BlockPos> nextPlacedPositions, List<CompoundTag> nextHistoryRecords) {
        return new PlacementTaskState(nextDefinition, workflowEntryId, totalUnits,
                nextCursor, nextSucceeded, nextFailed, nextPlacedPositions, resumePolicy,
                creativeOperation, nextHistoryRecords);
    }

    /** 兼容不产生新历史快照的纯状态测试与旧调用点。 */
    public PlacementTaskState advance(
            int nextCursor, int nextSucceeded, int nextFailed, List<BlockPos> nextPlacedPositions) {
        return new PlacementTaskState(definition, workflowEntryId, totalUnits,
                nextCursor, nextSucceeded, nextFailed, Progress.initial(nextPlacedPositions, frozenHistoryRecords()),
                resumePolicy, creativeOperation);
    }

    /** 只改变后续逐目标策略，游标与历史计数保持不变。 */
    public PlacementTaskState withResumePolicy(PlacementResumePolicy nextPolicy) {
        return new PlacementTaskState(definition, workflowEntryId, totalUnits,
                cursorUnits, succeededUnits, failedUnits, progress, nextPolicy, creativeOperation);
    }

    private static List<CompoundTag> copyTags(List<CompoundTag> tags) {
        return tags.stream().map(CompoundTag::copy).toList();
    }

    /** 不持有注册表、玩家或世界。参数与坐标分开保存，升级旧定义时仍共享坐标。 */
    public static final class FrozenDefinition {
        private static final String POSITIONS = "positions";
        private final CompoundTag options;
        private final PackedTargets targets;

        public FrozenDefinition(CompoundTag definition) {
            if (definition.isEmpty()) throw new IllegalArgumentException("definition 不能为空");
            options = definition.copy();
            if (options.contains(POSITIONS, Tag.TAG_LONG_ARRAY)) {
                targets = new PackedTargets(options.getLongArray(POSITIONS));
                options.remove(POSITIONS);
            } else {
                targets = null;
            }
        }

        private FrozenDefinition(CompoundTag options, PackedTargets targets) {
            this.options = options;
            this.targets = targets;
        }

        public List<BlockPos> targets() { return targets == null ? List.of() : targets; }
        public byte getByte(String key) { return options.getByte(key); }
        public boolean getBoolean(String key) { return options.getBoolean(key); }
        public int getInt(String key) { return options.getInt(key); }
        public double getDouble(String key) { return options.getDouble(key); }
        public String getString(String key) { return options.getString(key); }
        public boolean contains(String key, int type) { return options.contains(key, type); }
        public CompoundTag getCompound(String key) { return options.getCompound(key).copy(); }

        public FrozenDefinition withOption(String key, CompoundTag value) {
            if (POSITIONS.equals(key)) throw new IllegalArgumentException("不能替换任务目标");
            CompoundTag upgraded = options.copy();
            upgraded.put(key, value.copy());
            return new FrozenDefinition(upgraded, targets);
        }

        private CompoundTag copy() {
            CompoundTag copy = options.copy();
            if (targets != null) copy.putLongArray(POSITIONS, targets.packed.clone());
            return copy;
        }
    }

    private static final class PackedTargets extends AbstractList<BlockPos> implements RandomAccess {
        private final long[] packed;

        private PackedTargets(long[] packed) { this.packed = packed; }

        @Override public BlockPos get(int index) { return BlockPos.of(packed[index]); }
        @Override public int size() { return packed.length; }
    }

    /** 非空增量链接到上一段。检查点按累计偏移迭代展开，单格分片也不会递归耗尽栈。 */
    private record Progress(Progress previous, int size, List<BlockPos> positions, List<CompoundTag> records) {
        static Progress initial(List<BlockPos> positions, List<CompoundTag> records) {
            if (!records.isEmpty() && records.size() != positions.size()) {
                throw new IllegalArgumentException("historyRecords 数量必须等于 succeededUnits");
            }
            return new Progress(null, positions.size(), positions.stream().map(BlockPos::immutable).toList(), records);
        }

        Progress append(List<BlockPos> added, List<CompoundTag> history) {
            // 旧 markPlaced 调用点只能提供位置；已有完整历史的任务不能降级。
            if (history.size() != added.size() && !(history.isEmpty() && records.isEmpty())) {
                throw new IllegalArgumentException("placement slice 历史与位置不匹配");
            }
            if (added.isEmpty()) return this;
            // schema 1/2 已成功的位置没有前后快照，继续沿用整批按位置撤回的语义。
            boolean legacy = size > 0 && records.isEmpty();
            return new Progress(this, size + added.size(), added.stream().map(BlockPos::immutable).toList(),
                    legacy ? List.of() : copyTags(history));
        }

        <T> List<T> flatten(Function<Progress, List<T>> select, IntFunction<T[]> allocate) {
            if (previous == null) return select.apply(this);
            T[] all = allocate.apply(size);
            for (Progress segment = this; segment != null; segment = segment.previous) {
                List<T> values = select.apply(segment);
                int offset = segment.size - values.size();
                for (int i = 0; i < values.size(); i++) all[offset + i] = values.get(i);
            }
            return Collections.unmodifiableList(Arrays.asList(all));
        }
    }
}
