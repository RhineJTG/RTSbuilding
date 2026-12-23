package com.rtsbuilding.rtsbuilding.client.screen.blueprint;

import com.rtsbuilding.rtsbuilding.common.blueprint.io.BlueprintWriters;
import com.rtsbuilding.rtsbuilding.common.blueprint.model.BlueprintFormat;
import com.rtsbuilding.rtsbuilding.common.blueprint.model.RtsBlueprint;
import com.rtsbuilding.rtsbuilding.common.blueprint.model.RtsBlueprintBlock;
import com.rtsbuilding.rtsbuilding.network.blueprint.C2SBlueprintPlacePayload;
import com.rtsbuilding.rtsbuilding.uicore.blueprint.BlueprintLibraryUiState;
import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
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
import java.util.function.BooleanSupplier;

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
            assertEquals(List.of(file), results.poll(5, TimeUnit.SECONDS).index());
            load.load(file);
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
            var index = results.poll(5, TimeUnit.SECONDS);
            assertEquals(7, index.generation());
            assertEquals(List.of(folder.resolve("a-broken.nbt"), folder.resolve("b-valid.nbt")), index.index());
            load.load(index.index().getFirst());
            BlueprintLibraryLoadResult bad = results.poll(5, TimeUnit.SECONDS);
            assertNotNull(bad);
            assertFalse(bad.error().isBlank());
            assertEquals("a-broken.nbt", bad.fileName());
            load.load(index.index().getLast());
            BlueprintLibraryLoadResult good = results.poll(5, TimeUnit.SECONDS);
            assertNotNull(good);
            assertEquals("", good.error());
            assertEquals(2, good.blueprint().blockCount());
            assertEquals(Blocks.STONE.defaultBlockState(), good.blueprint().blocks().getFirst().state());
            assertTrue(good.blueprint().blocks().getLast().isMissingBlock());
            assertNotNull(good.materialAnalysis());
        } finally {
            load.cancel();
        }
    }

    @Test
    void syncAndIndexAll513FilesThenLoadOnlyTheSelectedChineseFile() throws Exception {
        Path source = Files.createDirectory(folder.resolve("source"));
        Path library = folder.resolve("library");
        Path gate = source.resolve("城门.nbt");
        RtsBlueprint sample = RtsBlueprint.create("城门", "城门.nbt", BlueprintFormat.VANILLA_NBT,
                new Vec3i(1, 1, 1), List.of(new RtsBlueprintBlock(
                        BlockPos.ZERO, Blocks.STONE.defaultBlockState(), null)));
        BlueprintWriters.writeVanillaStructure(sample, gate);
        for (int i = 0; i < 512; i++) Files.copy(gate, source.resolve("a" + i + ".nbt"));
        var synced = BlueprintLibraryFileOperations.syncOtherMods(List.of(source), library);
        assertEquals("513/0", synced.detail());
        assertEquals("城门.nbt", synced.selectedFileName());

        BlueprintLibraryRepository repository = repository(library);
        try (var ignored = org.mockito.Mockito.mockStatic(BlueprintRotationDefaults.class)) {
            BlueprintLibrarySession session = new BlueprintLibrarySession(repository, (s, k, d) -> {}, null);
            session.applyFileOperation(synced);
            session.ensureLoaded();
            await(session::tick, () -> repository.size() == 513);
            assertEquals("城门.nbt", repository.get(512).fileName());
            assertEquals("城门.nbt", search(repository, "城门"));
            assertTrue(repository.copyEntries().stream().allMatch(entry -> entry.blueprint() == null));
            await(session::tick, () -> session.selectedEntry() != null);
            assertEquals("城门.nbt", session.selectedEntry().fileName());
            assertEquals(1, session.selectedEntry().blueprint().blockCount());
            assertEquals(1, repository.copyEntries().stream().filter(e -> e.materialAnalysis() != null).count());
        } finally {
            repository.close();
        }
    }

    @Test
    void offscreenEmbeddedTitlesAreSearchableWithoutParsingGeometry() throws Exception {
        CompoundTag root = new CompoundTag();
        CompoundTag metadata = new CompoundTag();
        metadata.putString("Name", "城堡北门");
        root.put("Metadata", metadata);
        root.put("Regions", new CompoundTag());
        NbtIo.writeCompressed(root, folder.resolve("a.litematic"));
        Files.writeString(folder.resolve("b.json"), """
                {"header":{"name":"南门楼"},"body":"not decoded by the index"}
                """);
        Files.writeString(folder.resolve("c.json"), """
                {"header":{"name":"ignored"},"name":"二号库房"}
                """);
        BlueprintLibraryRepository repository = repository(folder);
        try {
            repository.ensureLoaded(null);
            await(() -> repository.pump(null), () -> repository.size() == 3
                    && repository.copyEntries().stream().noneMatch(e -> e.embeddedName().isEmpty()));
            assertEquals("a.litematic", search(repository, "城堡北门"));
            assertEquals("b.json", search(repository, "南门楼"));
            assertEquals("c.json", search(repository, "二号库房"));
            assertTrue(repository.copyEntries().stream().allMatch(e -> e.materialAnalysis() == null));
            repository.showFiles(List.of("b.json"));
            await(() -> repository.pump(null), () -> !repository.get(1).error().isEmpty());
            assertFalse(repository.get(1).row().valid());
            assertEquals("b.json", search(repository, "南门楼"));
        } finally {
            repository.close();
        }
    }

    private static String search(BlueprintLibraryRepository repository, String query) {
        var rows = repository.copyEntries().stream().map(BlueprintEntry::row).toList();
        var state = new BlueprintLibraryUiState(rows, query, false, 0, "", false, false, "", 0);
        return state.filteredEntries().getFirst().fileName;
    }

    private static BlueprintLibraryRepository repository(Path directory) {
        return new BlueprintLibraryRepository(BlueprintLibraryLoadWorker::submit,
                () -> RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY), () -> directory);
    }

    private static void await(Runnable tick, BooleanSupplier ready) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!ready.getAsBoolean() && System.nanoTime() < deadline) {
            tick.run();
            Thread.sleep(2L);
        }
        assertTrue(ready.getAsBoolean());
    }
}
