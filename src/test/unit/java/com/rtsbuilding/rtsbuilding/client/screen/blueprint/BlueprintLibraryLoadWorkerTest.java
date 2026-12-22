package com.rtsbuilding.rtsbuilding.client.screen.blueprint;

import com.rtsbuilding.rtsbuilding.common.blueprint.io.BlueprintWriters;
import com.rtsbuilding.rtsbuilding.common.blueprint.model.BlueprintFormat;
import com.rtsbuilding.rtsbuilding.common.blueprint.model.RtsBlueprint;
import com.rtsbuilding.rtsbuilding.common.blueprint.model.RtsBlueprintBlock;
import com.rtsbuilding.rtsbuilding.network.blueprint.C2SBlueprintPlacePayload;
import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** 真正执行后台文件读取/解压/解析，不启动客户端、服务器、窗口或世界。 */
class BlueprintLibraryLoadWorkerTest {
    @TempDir Path folder;

    @BeforeAll
    static void bootstrap() {
        if (net.neoforged.fml.loading.LoadingModList.get() == null) {
            net.neoforged.fml.loading.LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
        }
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
    }

    @Test
    void chineseNameSurvivesSavingReloadingAndPlacementUpload() throws Exception {
        String name = "北门【仓库】·\uD840\uDC00";
        String fileName = BlueprintPanelFiles.sanitizeFileBase(name) + ".nbt";
        Path file = folder.resolve(fileName);
        RtsBlueprint blueprint = RtsBlueprint.create(name, fileName, BlueprintFormat.VANILLA_NBT,
                new Vec3i(1, 1, 1), List.of(new RtsBlueprintBlock(
                        BlockPos.ZERO, Blocks.STONE.defaultBlockState(), new CompoundTag())));
        BlueprintWriters.writeVanillaStructure(blueprint, file);
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
        var results = new ArrayBlockingQueue<BlueprintLibraryLoadResult>(2);
        var load = BlueprintLibraryLoadWorker.submit(8, folder, registries, new ConcurrentHashMap<>(), results);
        try {
            BlueprintLibraryLoadResult loaded = results.poll(5, TimeUnit.SECONDS);
            assertNotNull(loaded);
            assertEquals("", loaded.error());
            assertEquals(name, loaded.blueprint().name());
            BlueprintEntry entry = BlueprintEntry.from(file, loaded.fileName(), loaded.blueprint(), loaded.error());
            assertEquals(name, entry.name());
            var upload = BlueprintLibraryFileOperations.readForUpload(entry, C2SBlueprintPlacePayload.MAX_FILE_BYTES);
            assertTrue(upload.succeeded());
            var payload = new C2SBlueprintPlacePayload(UUID.randomUUID(), entry.fileName(), upload.data(),
                    BlockPos.ZERO, (byte) 0, (byte) 0, (byte) 0);
            var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), registries);
            try {
                C2SBlueprintPlacePayload.STREAM_CODEC.encode(buffer, payload);
                assertEquals(name + ".nbt", C2SBlueprintPlacePayload.STREAM_CODEC.decode(buffer).fileName());
            } finally {
                buffer.release();
            }
        } finally {
            load.cancel();
        }
    }

    @Test
    void workerParsesRealNbtPreservesMissingBlocksAndContinuesAfterBadFile() throws Exception {
        RtsBlueprint blueprint = RtsBlueprint.create("sample", "b-valid.nbt", BlueprintFormat.VANILLA_NBT,
                new Vec3i(3, 1, 1), List.of(
                        new RtsBlueprintBlock(BlockPos.ZERO, Blocks.STONE.defaultBlockState(), new CompoundTag()),
                        RtsBlueprintBlock.missing(new BlockPos(2, 0, 0), "example:missing", new CompoundTag())));
        Files.write(folder.resolve("a-broken.nbt"), new byte[]{1, 2, 3});
        BlueprintWriters.writeVanillaStructure(blueprint, folder.resolve("b-valid.nbt"));
        var results = new ArrayBlockingQueue<BlueprintLibraryLoadResult>(2);
        var load = BlueprintLibraryLoadWorker.submit(7, folder,
                RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY),
                new ConcurrentHashMap<>(), results);
        try {
            BlueprintLibraryLoadResult bad = results.poll(5, TimeUnit.SECONDS);
            assertNotNull(bad);
            assertFalse(bad.error().isBlank());
            assertEquals("a-broken.nbt", bad.fileName());
            BlueprintLibraryLoadResult good = results.poll(5, TimeUnit.SECONDS);
            assertNotNull(good);
            assertEquals("", good.error());
            assertEquals(2, good.blueprint().blockCount());
            assertEquals(Blocks.STONE.defaultBlockState(), good.blueprint().blocks().getFirst().state());
            assertTrue(good.blueprint().blocks().getLast().isMissingBlock());
            assertNotNull(good.materialAnalysis());
            BlueprintLibraryLoadResult complete = results.poll(5, TimeUnit.SECONDS);
            assertNotNull(complete);
            assertTrue(complete.complete());
            assertEquals(7, complete.generation());
        } finally {
            load.cancel();
        }
    }
}
