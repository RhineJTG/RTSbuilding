package com.rtsbuilding.rtsbuilding.server.task;

import com.rtsbuilding.rtsbuilding.common.blueprint.model.BlueprintFormat;
import com.rtsbuilding.rtsbuilding.common.blueprint.model.RtsBlueprint;
import com.rtsbuilding.rtsbuilding.common.blueprint.model.RtsBlueprintBlock;
import com.rtsbuilding.rtsbuilding.server.pipeline.blueprint.BlockPlacementPlanner;
import com.rtsbuilding.rtsbuilding.server.pipeline.context.BlueprintContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.Test;

import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class BlueprintPreparationTest {
    @Test
    void largePlanCanReachFirstPlacementInThreeTicksWhenOnlyUnitLimitsBind() {
        int size = 98_020;
        List<RtsBlueprintBlock> blocks = IntStream.range(0, size)
                .mapToObj(i -> stone(new BlockPos(i % 100, i / 10_000, i / 100 % 100)))
                .toList();
        BlueprintPreparation preparation = prepare(blocks, null);
        TaskScheduler scheduler = new TaskScheduler(() -> 0L);
        TaskRecord record = new TaskRecord(UUID.randomUUID(), UUID.randomUUID(), TaskType.BLUEPRINT,
                new TaskPayload() {}, size, 0L);
        scheduler.submit(record);
        scheduler.registerExecutor(TaskType.BLUEPRINT, (task, budget) -> preparation.ready()
                ? TaskStepResult.nextTick(1, 1, 1, 0)
                : preparation.advance(budget));

        for (int tick = 0; tick < 2; tick++) {
            assertEquals(256, scheduler.tick(8_000_000L, 256, 32).processedUnits());
            assertEquals(0, record.cursorUnits());
            assertEquals(0, record.succeededUnits());
        }
        assertEquals(255, scheduler.tick(8_000_000L, 256, 32).processedUnits());
        assertEquals(1, record.cursorUnits());
        assertEquals(size, preparation.remaining().size());
        assertEquals(size, preparation.remaining().stream().distinct().count());
        assertEquals(0, preparation.remaining().getFirst());
    }

    @Test
    void deadlineAndSliceLimitInterruptEvenTheFirstBatchAndChargeForPartialWork() {
        BlueprintPreparation preparation = prepare(java.util.Collections.nCopies(100, stone(BlockPos.ZERO)), null);
        AtomicLong clock = new AtomicLong();
        TaskStepResult partial = preparation.advance(new TaskBudget(32, 450_000L,
                () -> clock.getAndAdd(100_000L)));
        assertEquals(1, partial.processedUnits());
        assertEquals(0, partial.cursorUnits());
        assertEquals(4, preparation.plans().size());
        assertEquals(0, preparation.advance(new TaskBudget(32, 450_000L, clock::get)).processedUnits());
        preparation.advance(new TaskBudget(32, 8_000_000L, () -> clock.getAndAdd(100_000L)));
        assertEquals(13, preparation.plans().size());
        assertFalse(preparation.ready());
        assertTrue(preparation.remaining().isEmpty());
    }

    @Test
    void keepsRotatedHeightThenDistanceThenSourceOrderAndPerBlockTags() {
        CompoundTag firstTag = new CompoundTag();
        firstTag.putString("id", "one");
        CompoundTag secondTag = new CompoundTag();
        secondTag.putString("id", "two");
        List<RtsBlueprintBlock> blocks = List.of(
                RtsBlueprintBlock.missing(new BlockPos(0, -2, 0), "missing:block", null),
                stone(new BlockPos(3, 0, 0)),
                new RtsBlueprintBlock(new BlockPos(1, 0, 0), Blocks.CHEST.defaultBlockState(), firstTag),
                new RtsBlueprintBlock(new BlockPos(0, 0, 1), Blocks.CHEST.defaultBlockState(), secondTag),
                stone(new BlockPos(5, -1, 0)),
                RtsBlueprintBlock.missing(BlockPos.ZERO, "missing:other", null));
        BlockPos anchor = new BlockPos(4, 18, 20);
        BlockPos offset = new BlockPos(2, 0, 3);
        BlueprintPreparation preparation = new BlueprintPreparation(blueprint(blocks), anchor, offset, 1, 0, 0, null);
        preparation.advance(new TaskBudget(1, 100L, () -> 0L));
        assertTrue(preparation.ready());
        assertEquals(List.of(4, 2, 3, 1, 0, 5), preparation.remaining());
        for (int i = 0; i < blocks.size(); i++) {
            assertEquals(BlockPlacementPlanner.computeOne(blocks.get(i), anchor, offset, 1, 0, 0),
                    preparation.plans().get(i));
        }
    }

    @Test
    void progressIsThrottledAndNoPartialQueueIsVisibleToTheWorldRefresher() {
        var context = BlueprintContext.builder(mock(ServerPlayer.class))
                .anchor(BlockPos.ZERO)
                .blueprint(blueprint(java.util.Collections.nCopies(400, stone(BlockPos.ZERO))))
                .build();
        context.setData(BlueprintContext.KEY_CENTER_OFFSET, BlockPos.ZERO);
        context.setPreparing(true);
        var payload = new BlueprintTaskPayload(context, null, Level.OVERWORLD);
        var budget = new TaskBudget(1, 100L, () -> 0L);
        payload.prepare(budget);
        assertNull(payload.preparationProgress(100));
        assertNull(payload.preparationProgress(119));
        payload.prepare(budget);
        assertEquals("256/400", payload.preparationProgress(120));
        assertNull(payload.preparationProgress(120));
        assertTrue(context.isPreparing());
        assertNull(context.getPlacementPlans());
        assertNull(context.getRemainingQueue());
        payload.prepare(budget);
        payload.prepare(budget);
        assertTrue(payload.ready());
        assertFalse(context.isPreparing());
        assertNull(payload.preparationProgress(140));
        assertEquals(400, context.getPlacementPlans().size());
        assertEquals(400, context.getRemainingQueue().size());
    }

    @Test
    void restoredQueueKeepsOnlyUnfinishedIndicesInRetryOrder() {
        var restored = new LinkedList<>(List.of(2, 0));
        var preparation = prepare(List.of(stone(BlockPos.ZERO), stone(BlockPos.ZERO.above()),
                stone(BlockPos.ZERO.above(2))), restored);
        restored.clear();
        preparation.advance(new TaskBudget(1, 100L, () -> 0L));
        assertTrue(preparation.ready());
        assertEquals(List.of(2, 0), preparation.remaining());
        assertEquals(3, preparation.plans().size());
    }

    private static BlueprintPreparation prepare(List<RtsBlueprintBlock> blocks, LinkedList<Integer> restored) {
        return new BlueprintPreparation(blueprint(blocks), BlockPos.ZERO, BlockPos.ZERO, 0, 0, 0, restored);
    }

    private static RtsBlueprint blueprint(List<RtsBlueprintBlock> blocks) {
        return new RtsBlueprint("test", "test.nbt", BlueprintFormat.VANILLA_NBT,
                new Vec3i(100, 10, 100), blocks, Map.of());
    }

    private static RtsBlueprintBlock stone(BlockPos pos) {
        return new RtsBlueprintBlock(pos, Blocks.STONE.defaultBlockState(), null);
    }
}
