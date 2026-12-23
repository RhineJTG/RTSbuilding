package com.rtsbuilding.rtsbuilding.server.task.placement;

import com.rtsbuilding.rtsbuilding.server.service.placement.RtsPlacementBatch;
import com.rtsbuilding.rtsbuilding.server.task.PlacementTaskPayload;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlacementSliceProgressTest {
    @Test
    void largeSelectionResumesAtCursorWithSharedReadOnlyTargetsAndAccurateCounts() {
        int total = 64 * 64 * 64;
        long[] positions = new long[total];
        positions[0] = new BlockPos(-15, 44, 2).asLong();
        positions[total - 2] = new BlockPos(-6, -24, 8).asLong();
        positions[total - 1] = new BlockPos(-5, -24, 8).asLong();
        CompoundTag definition = new CompoundTag();
        definition.putLongArray("positions", positions);
        definition.putInt("workflowEntryId", 5);
        definition.putInt("index", 99);
        var state = new PlacementTaskState(definition, 5, total, total - 2, 1, total - 3,
                List.of(BlockPos.of(positions[0])));
        definition.getLongArray("positions")[total - 2] = 0;
        state.definition().getLongArray("positions")[total - 2] = 0;
        var registry = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
        var job = RtsPlacementBatch.restoreDetachedJob(state, registry);
        assertEquals(total, job.totalCount());
        assertEquals(1, job.successfulCount());
        assertEquals(total - 3, job.failedCount());
        assertEquals(new BlockPos(-15, 44, 2), job.clickedPositions().getFirst());
        assertEquals(List.of(new BlockPos(-6, -24, 8), new BlockPos(-5, -24, 8)), job.remainingPositions());
        assertThrows(UnsupportedOperationException.class, () -> job.remainingPositions().clear());
        job.skipOne();
        assertEquals(1, job.remainingCount());
        assertEquals(2, RtsPlacementBatch.restoreDetachedJob(state, registry).remainingCount());
        var upgraded = state.frozenDefinition().withOption("frozenPlacementState", stone());
        var next = state.appendSlice(upgraded, total - 1, total - 2, List.of(), List.of());
        assertSame(state.frozenDefinition().targets(), next.frozenDefinition().targets());
        assertFalse(state.definition().contains("frozenPlacementState"));
        next.frozenDefinition().getCompound("frozenPlacementState").remove("Name");
        assertEquals(stone(), next.definition().getCompound("frozenPlacementState"));
        assertEquals(new BlockPos(-5, -24, 8),
                RtsPlacementBatch.restoreDetachedJob(next, registry).remainingPositions().getFirst());
    }

    @Test
    void appendedHistorySurvivesCheckpointAndDoesNotAliasCallersOrBranches() {
        var state = empty(4);
        var pos = new BlockPos.MutableBlockPos(1, 2, 3);
        var record = history(pos);
        var first = state.appendSlice(state.frozenDefinition(), 2, 1, List.of(pos), List.of(record));
        pos.set(7, 8, 9);
        record.getCompound("after").remove("Name");
        var second = first.appendSlice(first.frozenDefinition(), 3, 1, List.of(pos), List.of(history(pos)));
        var branch = first.withResumePolicy(PlacementResumePolicy.SKIP_CONFLICTS)
                .appendSlice(first.frozenDefinition(), 3, 2, List.of(), List.of());
        second.historyRecords().getFirst().getCompound("after").remove("Name");
        assertSame(first.frozenHistoryRecords().getFirst(), second.frozenHistoryRecords().getFirst());
        assertEquals(List.of(new BlockPos(1, 2, 3)), first.placedPositions());
        assertEquals(stone(), branch.historyRecords().getFirst().getCompound("after"));
        assertEquals(1, branch.succeededUnits());
        assertEquals(PlacementResumePolicy.DEFAULT, second.resumePolicy());

        var restored = roundTrip(second);
        var last = new BlockPos(-4, 0, 6);
        var complete = restored.appendSlice(restored.frozenDefinition(), 4, 1, List.of(last), List.of(history(last)));
        assertTrue(complete.complete());
        assertEquals(List.of(new BlockPos(1, 2, 3), new BlockPos(7, 8, 9), last), complete.placedPositions());
        assertEquals(complete.placedPositions().stream().map(PlacementSliceProgressTest::history).toList(),
                complete.historyRecords());
    }

    @Test
    void legacyProgressStaysPositionOnlyAcrossResumeAndCheckpoint() {
        var state = empty(2).advance(1, 1, 0, List.of(BlockPos.ZERO));
        var second = BlockPos.ZERO.above();
        var next = state.appendSlice(state.frozenDefinition(), 2, 0, List.of(second), List.of(history(second)));
        var restored = roundTrip(next);
        assertEquals(List.of(BlockPos.ZERO, second), restored.placedPositions());
        assertTrue(restored.historyRecords().isEmpty());
    }

    @Test
    void rejectsRewindingOrReplacingTargetsAndDroppingExistingHistory() {
        var start = empty(2);
        var definition = start.frozenDefinition();
        var first = start.appendSlice(definition, 1, 0, List.of(BlockPos.ZERO), List.of(history(BlockPos.ZERO)));
        assertThrows(IllegalArgumentException.class,
                () -> first.appendSlice(definition, 0, 0, List.of(), List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> first.appendSlice(empty(2).frozenDefinition(), 2, 0, List.of(), List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> first.appendSlice(definition, 2, 0, List.of(BlockPos.ZERO.above()), List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> first.appendSlice(definition, 2, 1, List.of(BlockPos.ZERO), List.of(history(BlockPos.ZERO))));
    }

    @Test
    void thousandsOfTinySlicesFlattenInOrderWithoutRecursionOrCopyingPriorRecords() {
        int count = 16_384;
        var state = empty(count);
        var definition = state.frozenDefinition();
        for (int i = 0; i < count; i++) {
            var pos = new BlockPos(i, 0, 0);
            state = state.appendSlice(definition, i + 1, 0, List.of(pos), List.of(history(pos)));
        }
        assertSame(definition, state.frozenDefinition());
        List<BlockPos> placed = state.placedPositions();
        List<CompoundTag> records = state.frozenHistoryRecords();
        assertEquals(count, placed.size());
        for (int i = 0; i < count; i++) {
            assertEquals(i, placed.get(i).getX());
            assertEquals(placed.get(i).asLong(), records.get(i).getLong("pos"));
        }
    }

    private static PlacementTaskState empty(int count) {
        CompoundTag definition = new CompoundTag();
        definition.putLongArray("positions", new long[count]);
        return new PlacementTaskState(definition, 0, count, 0, 0, 0, List.of());
    }

    private static PlacementTaskState roundTrip(PlacementTaskState state) {
        var payload = new PlacementTaskPayload(UUID.randomUUID(), Level.OVERWORLD, 0, state);
        return PlacementTaskCodec.decode(PlacementTaskCodec.encode(payload)).state();
    }

    private static CompoundTag history(BlockPos pos) {
        CompoundTag record = new CompoundTag();
        record.putLong("pos", pos.asLong());
        CompoundTag before = new CompoundTag();
        before.putString("Name", "minecraft:air");
        record.put("before", before);
        record.put("after", stone());
        return record;
    }

    private static CompoundTag stone() {
        CompoundTag stone = new CompoundTag();
        stone.putString("Name", "minecraft:stone");
        return stone;
    }
}
