package com.rtsbuilding.rtsbuilding.server.task.placement;

import com.rtsbuilding.rtsbuilding.server.data.PlacedBlockTrackerData;
import com.rtsbuilding.rtsbuilding.server.task.PlacementTaskPayload;
import com.rtsbuilding.rtsbuilding.server.task.TaskType;
import com.rtsbuilding.rtsbuilding.server.task.identity.SubmissionId;
import com.rtsbuilding.rtsbuilding.server.task.identity.TaskId;
import com.rtsbuilding.rtsbuilding.server.task.persistence.TaskCodec;
import com.rtsbuilding.rtsbuilding.server.task.persistence.TaskLifecycleState;
import com.rtsbuilding.rtsbuilding.server.task.persistence.TaskSnapshot;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlacementTaskCapacityTest {
    private static final int TOTAL = 64 * 64 * 64;
    private static final int CHECKPOINT = 91_136;
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final ResourceLocation STONE = ResourceLocation.parse("minecraft:stone");

    @Test
    void fullCubeWithDistinctV2GenerationsSurvivesCheckpointReloadAndCompletion() {
        TaskCodec codec = new TaskCodec();
        TaskSnapshot checkpoint = checkpoint();
        assertEquals(TaskLifecycleState.RUNNING, checkpoint.state());
        assertTrue(codec.estimateSnapshotBytes(checkpoint) < TaskCodec.MAX_TASK_PAYLOAD_BYTES);
        TaskSnapshot restored = codec.decodeSnapshot(codec.encodeSnapshot(checkpoint));
        TaskSnapshot completed = complete(restored);
        assertTrue(codec.estimateSnapshotBytes(completed) < TaskCodec.MAX_TASK_PAYLOAD_BYTES);
        TaskSnapshot saved = codec.decodeSnapshot(codec.encodeSnapshot(completed));
        assertEquals(TaskLifecycleState.COMPLETED, saved.state());
        assertEquals(TOTAL, saved.succeededUnits());
        PlacementTaskState state = PlacementTaskCodec.decode(saved.payload()).state();
        assertTrue(state.complete());
        // 不调用公开的深复制访问器，避免为只读校验再创建 26 万条历史。
        List<CompoundTag> records = state.frozenHistoryRecords();
        assertEquals(TOTAL, records.size());
        for (int i = 0; i < TOTAL; i++) {
            CompoundTag record = records.get(i);
            assertEquals(position(i).asLong(), record.getLong("pos"));
            assertEquals("minecraft:air", record.getCompound("before").getString("Name"));
            assertEquals("minecraft:stone", record.getCompound("after").getString("Name"));
            assertEquals(i + 1L, record.getCompound("credentialAfter").getLong("generation"));
        }
        for (int i : new int[]{0, CHECKPOINT - 1, CHECKPOINT, TOTAL - 1}) {
            assertEquals(credential(i),
                    PlacedBlockTrackerData.decodeSnapshot(records.get(i).getCompound("credentialAfter")));
        }
    }

    private static TaskSnapshot checkpoint() {
        long[] targets = new long[TOTAL];
        for (int i = 0; i < TOTAL; i++) targets[i] = position(i).asLong();
        CompoundTag definition = new CompoundTag();
        definition.putLongArray("positions", targets);
        definition.putBoolean("quickBuild", true);
        definition.putString("itemId", STONE.toString());
        PlacementTaskState state = new PlacementTaskState(definition, -1, TOTAL, 0, 0, 0, List.of());
        SubmissionId submission = SubmissionId.create();
        return new TaskSnapshot(TaskId.fromSubmission(OWNER, submission), submission, OWNER,
                "minecraft:overworld", TaskType.PLACEMENT, TaskLifecycleState.RUNNING, -1, null,
                2, 0, 5000, TOTAL, CHECKPOINT, CHECKPOINT, 0, encodeThrough(state, CHECKPOINT));
    }

    private static TaskSnapshot complete(TaskSnapshot restored) {
        PlacementTaskState state = PlacementTaskCodec.decode(restored.payload()).state();
        assertEquals(CHECKPOINT, state.cursorUnits());
        return restored.nextRevision(TaskLifecycleState.COMPLETED, null, 10_000,
                TOTAL, TOTAL, 0, encodeThrough(state, TOTAL));
    }

    private static CompoundTag encodeThrough(PlacementTaskState state, int end) {
        CompoundTag before = NbtUtils.writeBlockState(Blocks.AIR.defaultBlockState());
        CompoundTag after = NbtUtils.writeBlockState(Blocks.STONE.defaultBlockState());
        while (state.cursorUnits() < end) {
            List<BlockPos> placed = new ArrayList<>(256);
            List<CompoundTag> records = new ArrayList<>(256);
            int next = Math.min(end, state.cursorUnits() + 256);
            for (int i = state.cursorUnits(); i < next; i++) {
                BlockPos pos = position(i);
                placed.add(pos);
                CompoundTag record = new CompoundTag();
                record.putLong("pos", pos.asLong());
                record.put("before", before);
                record.put("after", after);
                record.put("credentialAfter", PlacedBlockTrackerData.encodeSnapshot(credential(i)));
                records.add(record);
            }
            state = state.appendSlice(state.frozenDefinition(), next, 0, placed, records);
        }
        return PlacementTaskCodec.encode(new PlacementTaskPayload(OWNER, Level.OVERWORLD, -1, state));
    }

    private static BlockPos position(int i) {
        return new BlockPos(i % 64, 64 + i / 4096, (i / 64) % 64);
    }

    private static PlacedBlockTrackerData.CredentialSnapshot credential(int i) {
        return new PlacedBlockTrackerData.CredentialSnapshot(
                OWNER, STONE, i + 1L, PlacedBlockTrackerData.CredentialKind.V2);
    }
}
