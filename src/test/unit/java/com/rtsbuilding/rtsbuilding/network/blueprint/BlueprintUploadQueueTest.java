package com.rtsbuilding.rtsbuilding.network.blueprint;

import com.rtsbuilding.rtsbuilding.common.blueprint.io.BlueprintReaders;
import com.rtsbuilding.rtsbuilding.common.blueprint.model.BlueprintParseException;
import com.rtsbuilding.rtsbuilding.server.task.identity.TaskId;
import com.rtsbuilding.rtsbuilding.server.task.persistence.asset.blueprint.BlueprintBlobCodec;
import com.rtsbuilding.rtsbuilding.server.task.persistence.asset.blueprint.BlueprintStructureCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(30)
class BlueprintUploadQueueTest {
    private final RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);

    @Test
    void compressedFourHundredThousandBlocksSurviveAdmissionAndDurableRoundTrip() throws Exception {
        var results = new ArrayList<BlueprintUploadQueue.Result>();
        var payload = upload(region(100, 40, 100, 12_500));
        assertTrue(payload.data().length < C2SBlueprintPlacePayload.MAX_FILE_BYTES);
        Thread submittingThread = Thread.currentThread();
        try (var queue = new BlueprintUploadQueue()) {
            assertTrue(queue.submit(UUID.randomUUID(), payload, registries, 0, result -> {
                assertSame(submittingThread, Thread.currentThread());
                results.add(result);
            }));
            assertTrue(results.isEmpty());
            awaitResults(queue, results, 1);
        }

        var result = results.getFirst();
        assertNull(result.error());
        var bp = result.blueprint();
        assertEquals(400_000, bp.blockCount());
        var codec = new BlueprintBlobCodec();
        var frozen = codec.freeze(TaskId.create(), bp.blockCount(), bp.name(), bp.sourceName(),
                bp.format().name(), result.structure());
        assertTrue(codec.logicalBytes(frozen) < 7_000_000);
        var loaded = codec.decodeCompressed(codec.encodeCompressed(frozen));
        var restored = BlueprintStructureCodec.decode(loaded, registries);
        assertEquals(bp, restored);
        assertEquals(400_000, restored.requiredItems().get(ResourceLocation.parse("minecraft:stone")));
        assertEquals(new BlockPos(99, 39, 99), restored.blocks().getLast().relativePos());
    }

    @Test
    void boundedFifoRejectsDuplicatesAndContinuesAfterInvalidFilesAndConfiguredLimit() throws Exception {
        var results = new ArrayList<BlueprintUploadQueue.Result>();
        UUID owner = UUID.randomUUID();
        var good = upload(region(2, 1, 1, 1));
        try (var queue = new BlueprintUploadQueue()) {
            assertTrue(queue.submit(owner, upload(region(33, 1, 1, 1)), registries, 0, results::add));
            assertFalse(queue.submit(owner, good, registries, 0, results::add));
            assertTrue(queue.submit(UUID.randomUUID(), good, registries, 1, results::add));
            for (int i = 2; i < BlueprintUploadQueue.MAX_PENDING; i++) {
                assertTrue(queue.submit(UUID.randomUUID(), good, registries, 2, results::add));
            }
            assertFalse(queue.submit(UUID.randomUUID(), good, registries, 2, results::add));
            awaitResults(queue, results, BlueprintUploadQueue.MAX_PENDING);
            assertTrue(results.getFirst().error().messageKey().endsWith(".parse_failed"));
            assertTrue(results.get(1).error().messageKey().endsWith(".too_many_blocks"));
            assertEquals("2/1", results.get(1).error().detail());
            assertEquals(2, results.getLast().blueprint().blockCount());
            assertTrue(queue.submit(owner, good, registries, 0, results::add));
        }
    }

    @Test
    void shutdownDiscardsUndeliveredResultsAndRejectsNewWork() throws Exception {
        var payload = upload(region(1, 1, 1, 1));
        var queue = new BlueprintUploadQueue();
        var results = new ArrayList<BlueprintUploadQueue.Result>();
        assertTrue(queue.submit(UUID.randomUUID(), payload, registries, 0, results::add));
        queue.close();
        queue.tick();
        assertTrue(results.isEmpty());
        assertFalse(queue.submit(UUID.randomUUID(), payload, registries, 0, results::add));
    }

    @Test
    void singleStateRegionChecksExpansionAndIntegerOverflowBeforeAllocating() throws Exception {
        var small = upload(region(-2, 3, 4, 0));
        assertEquals(24, BlueprintReaders.parse(small.data(), small.fileName(), registries).blockCount());
        for (int width : new int[]{Integer.MIN_VALUE, Integer.MAX_VALUE, 1_000_000}) {
            var large = upload(region(width, 3, 4, 0));
            assertThrows(BlueprintParseException.class,
                    () -> BlueprintReaders.parse(large.data(), large.fileName(), registries));
        }
    }

    @Test
    void streamingSpongeIndicesPreserveAirGapsAndRejectTruncatedOrOverflowingValues() throws Exception {
        var tag = new CompoundTag();
        tag.putInt("Width", 2);
        tag.putInt("Height", 1);
        tag.putInt("Length", 1);
        var blocks = new CompoundTag();
        var palette = new CompoundTag();
        palette.putInt("minecraft:air", 0);
        palette.putInt("minecraft:stone", 300);
        blocks.put("Palette", palette);
        tag.put("Blocks", blocks);
        blocks.putByteArray("Data", new byte[]{0, -84, 2});
        var parsed = BlueprintReaders.parse(compress(tag), "石头.schem", registries);
        assertEquals(1, parsed.blockCount());
        assertEquals(new BlockPos(1, 0, 0), parsed.blocks().getFirst().relativePos());
        for (byte[] bad : List.of(new byte[]{0}, new byte[]{0, -84}, new byte[]{0, -1, -1, -1, -1, 8})) {
            blocks.putByteArray("Data", bad);
            assertThrows(BlueprintParseException.class,
                    () -> BlueprintReaders.parse(compress(tag), "bad.schem", registries));
        }
    }

    private static void awaitResults(BlueprintUploadQueue queue, List<?> results, int count)
            throws InterruptedException {
        while (results.size() < count) {
            queue.tick();
            Thread.sleep(1);
        }
    }

    private static CompoundTag region(int width, int height, int length, int words) {
        var tag = new CompoundTag();
        tag.putIntArray("Size", new int[]{width, height, length});
        var palette = new ListTag();
        if (words > 0) {
            palette.add(NbtUtils.writeBlockState(Blocks.AIR.defaultBlockState()));
            long[] data = new long[words];
            Arrays.fill(data, 0x5555555555555555L);
            tag.putLongArray("BlockStates", data);
        }
        palette.add(NbtUtils.writeBlockState(Blocks.STONE.defaultBlockState()));
        tag.put("BlockStatePalette", palette);
        return tag;
    }

    private static C2SBlueprintPlacePayload upload(CompoundTag region) throws IOException {
        var regions = new CompoundTag();
        regions.put("test", region);
        var root = new CompoundTag();
        root.put("Regions", regions);
        return new C2SBlueprintPlacePayload(UUID.randomUUID(), "石头.litematic", compress(root),
                BlockPos.ZERO, (byte) 0, (byte) 0, (byte) 0);
    }

    private static byte[] compress(CompoundTag tag) throws IOException {
        var bytes = new ByteArrayOutputStream();
        NbtIo.writeCompressed(tag, bytes);
        return bytes.toByteArray();
    }
}
