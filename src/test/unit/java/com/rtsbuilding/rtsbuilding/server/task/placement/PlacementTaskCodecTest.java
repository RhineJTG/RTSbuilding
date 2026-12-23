package com.rtsbuilding.rtsbuilding.server.task.placement;

import com.rtsbuilding.rtsbuilding.server.data.PlacedBlockTrackerData;
import com.rtsbuilding.rtsbuilding.server.task.PlacementTaskPayload;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlacementTaskCodecTest {

    @Test
    void roundTripPreservesPurePlacementSnapshot() {
        UUID owner = UUID.randomUUID();
        ResourceKey<Level> dimension = ResourceKey.create(
                Registries.DIMENSION, ResourceLocation.parse("minecraft:overworld"));
        CompoundTag definition = new CompoundTag();
        definition.putLongArray("positions", new long[]{new BlockPos(1, 2, 3).asLong(), 9L});
        CompoundTag history = placementHistory(new BlockPos(1, 2, 3));
        PlacementTaskState state = new PlacementTaskState(
                definition, 12, 2, 1, 1, 0, List.of(new BlockPos(1, 2, 3)),
                PlacementResumePolicy.OVERWRITE_CONFLICTS, true, List.of(history));
        PlacementTaskPayload payload = new PlacementTaskPayload(owner, dimension, 12, state);

        PlacementTaskPayload decoded = PlacementTaskCodec.decode(PlacementTaskCodec.encode(payload));

        assertEquals(owner, decoded.ownerId());
        assertEquals(dimension, decoded.dimension());
        assertEquals(12, decoded.workflowEntryId());
        assertEquals(1, decoded.state().cursorUnits());
        assertEquals(List.of(new BlockPos(1, 2, 3)), decoded.state().placedPositions());
        assertEquals(PlacementResumePolicy.OVERWRITE_CONFLICTS, decoded.state().resumePolicy());
        assertEquals(true, decoded.state().creativeOperation());
        assertEquals(history, decoded.state().historyRecords().getFirst());
        assertEquals(PlacedBlockTrackerData.CredentialKind.V2,
                PlacedBlockTrackerData.decodeSnapshot(
                        history.getCompound("credentialAfter")).kind());
    }

    @Test
    void schemaOneDefaultsToSafeDefaultResumePolicy() {
        CompoundTag legacy = validTag();
        legacy.putInt("schema", 1);
        legacy.remove("resumePolicy");

        assertEquals(PlacementResumePolicy.DEFAULT,
                PlacementTaskCodec.decode(legacy).state().resumePolicy());
    }

    @Test
    void positionsOnlyTasksCanBeSavedAgainWithoutInventingHistory() {
        for (int schema : new int[]{1, 2}) {
            CompoundTag legacy = validTag();
            legacy.putInt("schema", schema);
            legacy.putInt("cursor", 1);
            legacy.putInt("succeeded", 1);
            legacy.putLongArray("placed", new long[]{1L});
            legacy.remove("history");
            legacy.remove("creativeOperation");
            if (schema == 1) legacy.remove("resumePolicy");
            else legacy.putString("resumePolicy", PlacementResumePolicy.SKIP_CONFLICTS.name());

            PlacementTaskPayload decoded = PlacementTaskCodec.decode(legacy);
            PlacementTaskState restored = PlacementTaskCodec.decode(PlacementTaskCodec.encode(decoded)).state();
            assertEquals(List.of(BlockPos.of(1L)), restored.placedPositions());
            assertTrue(restored.historyRecords().isEmpty());
            assertFalse(restored.creativeOperation());
            assertEquals(decoded.state().resumePolicy(), restored.resumePolicy());
        }
    }

    @Test
    void inlineSchemaThreeUpgradesBothStatesCredentialsAndSparseExtensionsWithoutAliasing() {
        CompoundTag legacy = inlineHistory();
        CompoundTag original = legacy.getList("history", Tag.TAG_COMPOUND).getCompound(0);
        CompoundTag expected = original.copy();
        PlacementTaskPayload payload = PlacementTaskCodec.decode(legacy);
        original.getCompound("after").putString("Name", "minecraft:dirt");
        CompoundTag encoded = PlacementTaskCodec.encode(payload);
        assertEquals(4, encoded.getInt("schema"));
        PlacementTaskState restored = PlacementTaskCodec.decode(encoded).state();
        CompoundTag history = encoded.getCompound("history");
        history.getList("before", Tag.TAG_COMPOUND).getCompound(0).remove("Name");
        history.getList("extras", Tag.TAG_COMPOUND).getCompound(0).getCompound("values")
                .getCompound("afterBlockEntity").remove("id");
        history.getCompound("history_credentials").getCompound("credentialAfter")
                .getList("templates", Tag.TAG_COMPOUND).getCompound(0).remove("owner");
        restored.historyRecords().getFirst().getCompound("after").remove("Name");
        assertEquals(expected, payload.state().historyRecords().getFirst());
        assertEquals(expected, restored.historyRecords().getFirst());
    }

    @Test
    void compactHistoryPreservesOrderAcrossDifferentPalettesAndSparseCredentialRows() {
        List<BlockPos> positions = List.of(BlockPos.ZERO, BlockPos.of(1), BlockPos.of(2));
        CompoundTag definition = new CompoundTag();
        definition.putLongArray("positions", new long[]{0, 1, 2});
        List<CompoundTag> records = positions.stream().map(PlacementTaskCodecTest::placementHistory).toList();
        CompoundTag second = records.get(1);
        second.getCompound("before").putString("Name", "minecraft:air");
        second.remove("credentialBefore");
        second.remove("credentialAfter");
        second.remove("blockEntity");
        records.getLast().getCompound("after").putString("Name", "minecraft:dirt");
        records.getLast().getCompound("credentialAfter").putString("block", "minecraft:dirt");
        records.getLast().getCompound("credentialAfter").putLong("generation", 10L);
        PlacementTaskState state = new PlacementTaskState(definition, -1, 3, 3, 3, 0, positions,
                PlacementResumePolicy.DEFAULT, true, records);
        CompoundTag encoded = PlacementTaskCodec.encode(
                new PlacementTaskPayload(UUID.randomUUID(), Level.OVERWORLD, -1, state));
        CompoundTag history = encoded.getCompound("history");
        assertEquals(2, history.getList("before", Tag.TAG_COMPOUND).size());
        assertEquals(2, history.getList("after", Tag.TAG_COMPOUND).size());
        assertEquals(2, history.getList("extras", Tag.TAG_COMPOUND).size());
        assertEquals(records, PlacementTaskCodec.decode(encoded).state().historyRecords());

        ListTag extras = history.getList("extras", Tag.TAG_COMPOUND);
        extras.getCompound(1).putInt("index", 0);
        assertThrows(IllegalArgumentException.class, () -> PlacementTaskCodec.decode(encoded));
        extras.getCompound(1).putInt("index", 2);
        history.putIntArray("beforeIndices", new int[]{0, 0, 0});
        assertThrows(IllegalArgumentException.class, () -> PlacementTaskCodec.decode(encoded));
    }

    @Test
    void rejectSmallEncodedPaletteThatWouldExpandIntoHugeRecords() {
        CompoundTag tag = PlacementTaskCodec.encode(PlacementTaskCodec.decode(inlineHistory()));
        int count = 2_048;
        tag.putInt("total", count);
        tag.putInt("cursor", count);
        tag.putInt("succeeded", count);
        tag.getCompound("definition").putLongArray("positions", new long[count]);
        tag.putLongArray("placed", new long[count]);
        CompoundTag history = tag.getCompound("history");
        history.putIntArray("beforeIndices", new int[count]);
        history.putIntArray("afterIndices", new int[count]);
        history.getList("before", Tag.TAG_COMPOUND).getCompound(0)
                .putByteArray("oversized", new byte[64 * 1024]);
        assertThrows(IllegalArgumentException.class, () -> PlacementTaskCodec.decode(tag));
    }

    @Test
    void corruptInlineAndCompactRowsFailClosed() {
        CompoundTag inline = inlineHistory();
        inline.getList("history", Tag.TAG_COMPOUND).getCompound(0).putLong("pos", 2L);
        assertThrows(IllegalArgumentException.class, () -> PlacementTaskCodec.decode(inline));
        ListTag wrongType = new ListTag();
        wrongType.add(StringTag.valueOf("bad"));
        inline.put("history", wrongType);
        assertThrows(IllegalArgumentException.class, () -> PlacementTaskCodec.decode(inline));

        CompoundTag encoded = PlacementTaskCodec.encode(PlacementTaskCodec.decode(inlineHistory()));
        CompoundTag history = encoded.getCompound("history");
        history.putIntArray("afterIndices", new int[]{1});
        assertThrows(IllegalArgumentException.class, () -> PlacementTaskCodec.decode(encoded));
        history.putIntArray("afterIndices", new int[0]);
        assertThrows(IllegalArgumentException.class, () -> PlacementTaskCodec.decode(encoded));
        history.putIntArray("afterIndices", new int[]{0});
        CompoundTag values = history.getList("extras", Tag.TAG_COMPOUND).getCompound(0).getCompound("values");
        values.put("credentialBefore", new CompoundTag());
        assertThrows(IllegalArgumentException.class, () -> PlacementTaskCodec.decode(encoded));
        values.remove("credentialBefore");
        values.putString("afterBlockEntity", "invalid");
        assertThrows(IllegalArgumentException.class, () -> PlacementTaskCodec.decode(encoded));
        values.remove("afterBlockEntity");
        CompoundTag after = history.getCompound("history_credentials").getCompound("credentialAfter");
        after.putLongArray("generations", new long[]{0L});
        assertThrows(IllegalArgumentException.class, () -> PlacementTaskCodec.decode(encoded));
        after.putLongArray("generations", new long[]{4L});
        after.getList("templates", Tag.TAG_COMPOUND).getCompound(0).remove("owner");
        assertThrows(IllegalArgumentException.class, () -> PlacementTaskCodec.decode(encoded));
    }

    @Test
    void decodeFailsClosedForUnknownSchemaAndOversizedTargetCount() {
        CompoundTag unknown = validTag();
        unknown.putInt("schema", 99);
        assertThrows(IllegalArgumentException.class, () -> PlacementTaskCodec.decode(unknown));

        CompoundTag oversized = validTag();
        oversized.putInt("total", PlacementTaskCodec.MAX_TARGETS + 1);
        assertThrows(IllegalArgumentException.class, () -> PlacementTaskCodec.decode(oversized));
    }

    @Test
    void payloadRejectsWorkflowIdentityDrift() {
        ResourceKey<Level> dimension = ResourceKey.create(
                Registries.DIMENSION, ResourceLocation.parse("minecraft:overworld"));
        PlacementTaskState state = new PlacementTaskState(
                definition(), 3, 1, 0, 0, 0, List.of());
        assertThrows(IllegalArgumentException.class,
                () -> new PlacementTaskPayload(UUID.randomUUID(), dimension, 4, state));
    }

    @Test
    void legacyHistoryWithoutCredentialFieldsStillDecodes() {
        ResourceKey<Level> dimension = ResourceKey.create(
                Registries.DIMENSION, ResourceLocation.parse("minecraft:overworld"));
        CompoundTag history = placementHistory(new BlockPos(1, 2, 3));
        history.remove("credentialBefore");
        history.remove("credentialAfter");
        PlacementTaskState state = new PlacementTaskState(
                definition(), 12, 1, 1, 1, 0, List.of(new BlockPos(1, 2, 3)),
                PlacementResumePolicy.OVERWRITE_CONFLICTS, true, List.of(history));

        PlacementTaskPayload decoded = PlacementTaskCodec.decode(PlacementTaskCodec.encode(
                new PlacementTaskPayload(UUID.randomUUID(), dimension, 12, state)));

        assertFalse(decoded.state().historyRecords().getFirst().contains("credentialBefore"));
        assertFalse(decoded.state().historyRecords().getFirst().contains("credentialAfter"));
    }

    private static CompoundTag validTag() {
        return PlacementTaskCodec.encode(new PlacementTaskPayload(UUID.randomUUID(), Level.OVERWORLD, -1,
                new PlacementTaskState(definition(), -1, 1, 0, 0, 0, List.of())));
    }

    private static CompoundTag inlineHistory() {
        CompoundTag tag = new CompoundTag();
        tag.putInt("schema", 3);
        tag.putUUID("owner", UUID.randomUUID());
        tag.putString("dimension", "minecraft:overworld");
        tag.putInt("workflow", -1);
        tag.put("definition", definition());
        tag.putInt("total", 1);
        tag.putInt("cursor", 1);
        tag.putInt("succeeded", 1);
        tag.putInt("failed", 0);
        tag.putString("resumePolicy", PlacementResumePolicy.DEFAULT.name());
        tag.putBoolean("creativeOperation", true);
        tag.putLongArray("placed", new long[]{1L});
        CompoundTag record = placementHistory(BlockPos.of(1L));
        record.put("afterBlockEntity", record.getCompound("blockEntity").copy());
        record.putInt("index", 27);
        record.getCompound("credentialAfter").putString("extension", "retained");
        ListTag history = new ListTag();
        history.add(record);
        tag.put("history", history);
        return tag;
    }

    private static CompoundTag definition() {
        CompoundTag definition = new CompoundTag();
        definition.putLongArray("positions", new long[]{1L});
        return definition;
    }

    private static CompoundTag placementHistory(BlockPos pos) {
        CompoundTag history = new CompoundTag();
        history.putLong("pos", pos.asLong());
        CompoundTag before = new CompoundTag();
        before.putString("Name", "minecraft:chest");
        history.put("before", before);
        CompoundTag after = new CompoundTag();
        after.putString("Name", "minecraft:stone");
        history.put("after", after);
        CompoundTag blockEntity = new CompoundTag();
        blockEntity.putString("id", "minecraft:chest");
        history.put("blockEntity", blockEntity);
        history.put("credentialBefore", PlacedBlockTrackerData.encodeSnapshot(
                PlacedBlockTrackerData.CredentialSnapshot.legacy(null, 3L)));
        history.put("credentialAfter", PlacedBlockTrackerData.encodeSnapshot(
                new PlacedBlockTrackerData.CredentialSnapshot(
                        UUID.fromString("00000000-0000-0000-0000-000000000002"),
                        ResourceLocation.parse("minecraft:stone"), 4L,
                        PlacedBlockTrackerData.CredentialKind.V2)));
        return history;
    }
}
