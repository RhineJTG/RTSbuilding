package com.rtsbuilding.rtsbuilding.client.screen.blueprint;

import com.rtsbuilding.rtsbuilding.common.blueprint.model.BlueprintFormat;
import com.rtsbuilding.rtsbuilding.common.blueprint.model.RtsBlueprint;
import com.rtsbuilding.rtsbuilding.common.blueprint.model.RtsBlueprintBlock;
import com.rtsbuilding.rtsbuilding.uikit.layout.BlueprintLibraryLayout;
import com.rtsbuilding.rtsbuilding.uikit.layout.BottomPanelBlueprintLayout;
import com.rtsbuilding.rtsbuilding.uikit.layout.RtsMainlineLayout;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.TagKey;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.stream.IntStream;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 覆盖蓝图材料静态分析的身份缓存、流体/缺失方块处理和动态库存重算。
 */
class BlueprintMaterialAnalysisCacheTest {
    private static Map<TagKey<Fluid>, List<Holder<Fluid>>> originalFluidTags;
    @org.junit.jupiter.api.BeforeAll
    static void bootstrapRegistries() {
        if (net.neoforged.fml.loading.LoadingModList.get() == null) {
            net.neoforged.fml.loading.LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
        }
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        originalFluidTags = BuiltInRegistries.FLUID.getTags().collect(java.util.stream.Collectors.toMap(
                pair -> pair.getFirst(), pair -> pair.getSecond().stream().toList()));
        Map<TagKey<Fluid>, List<Holder<Fluid>>> testTags = new java.util.HashMap<>(originalFluidTags);
        testTags.put(FluidTags.WATER, List.of(BuiltInRegistries.FLUID.wrapAsHolder(Fluids.WATER),
                BuiltInRegistries.FLUID.wrapAsHolder(Fluids.FLOWING_WATER)));
        testTags.put(FluidTags.LAVA, List.of(BuiltInRegistries.FLUID.wrapAsHolder(Fluids.LAVA),
                BuiltInRegistries.FLUID.wrapAsHolder(Fluids.FLOWING_LAVA)));
        BuiltInRegistries.FLUID.bindTags(testTags);
    }

    @org.junit.jupiter.api.AfterAll
    static void restoreFluidTags() {
        if (originalFluidTags != null) {
            BuiltInRegistries.FLUID.resetTags();
            BuiltInRegistries.FLUID.bindTags(originalFluidTags);
        }
    }

    @Test
    void staticAnalysisCountsFluidsSkipsMissingBlocksAndPreservesCostOrder() {
        RtsBlueprint blueprint = blueprint(
                "fluid-and-missing",
                block(Blocks.WATER),
                block(Blocks.LAVA),
                RtsBlueprintBlock.missing(BlockPos.ZERO, "example:missing", new CompoundTag()),
                block(Blocks.STONE));
        BlueprintMaterialAnalysis analysis = BlueprintMaterialAnalysis.analyze(blueprint);

        assertEquals(new FluidRequirement(1, 1), analysis.fluidRequirement());
        assertEquals(
                List.of(
                        BlueprintMaterialAnalysis.CostKind.WATER,
                        BlueprintMaterialAnalysis.CostKind.LAVA,
                        BlueprintMaterialAnalysis.CostKind.SKIPPED,
                        BlueprintMaterialAnalysis.CostKind.ITEMS),
                analysis.blockCosts().stream().map(BlueprintMaterialAnalysis.BlockCost::kind).toList());

        ResourceLocation stone = analysis.blockCosts().get(3).itemIds().getFirst();
        assertEquals(3L, analysis.buildableBlockCount(Map.of(stone, 1L), true, 1L));
        assertEquals(2L, analysis.buildableBlockCount(Map.of(stone, 1L), false, 1L));
        assertEquals(1L, analysis.buildableBlockCount(Map.of(stone, 1L), false, 0L));
    }

    @Test
    void repeatedIdentityReusesAnalysisButEqualBlueprintObjectsRemainSeparate() {
        RtsBlueprintBlock sharedBlock = block(Blocks.STONE);
        RtsBlueprint first = blueprint("same", sharedBlock);
        RtsBlueprint equalButDistinct = blueprint("same", sharedBlock);
        BlueprintEntry firstEntry = BlueprintEntry.from(Path.of("first.nbt"), "first.nbt", first, "");
        BlueprintEntry otherEntry = BlueprintEntry.from(Path.of("other.nbt"), "other.nbt", equalButDistinct, "");

        assertSame(firstEntry.materialAnalysis(), firstEntry.withoutGeometry().materialAnalysis());
        assertEquals(first, equalButDistinct);
        assertNotSame(firstEntry.materialAnalysis(), otherEntry.materialAnalysis());
    }

    @Test
    void dynamicInventoryChangesReuseStaticSequenceAndKeepSequentialConsumption() {
        BlueprintMaterialAnalysis analysis = BlueprintMaterialAnalysis.analyze(blueprint(
                "ordered",
                block(Blocks.STONE),
                block(Blocks.DIRT),
                block(Blocks.STONE)));
        ResourceLocation stone = analysis.blockCosts().get(0).itemIds().getFirst();
        ResourceLocation dirt = analysis.blockCosts().get(1).itemIds().getFirst();

        assertEquals(2L, analysis.buildableBlockCount(Map.of(stone, 1L, dirt, 1L), false, 0L));
        assertEquals(3L, analysis.buildableBlockCount(Map.of(stone, 2L, dirt, 1L), false, 0L));
        Map<ResourceLocation, Long> mutableInventory = new java.util.HashMap<>(Map.of(stone, 2L, dirt, 1L));
        assertEquals(3L, analysis.buildableBlockCount(mutableInventory, false, 0L));
        mutableInventory.put(stone, 0L);
        assertEquals(1L, analysis.buildableBlockCount(mutableInventory, false, 0L));
        assertEquals(
                List.of(stone, dirt, stone),
                analysis.blockCosts().stream().flatMap(cost -> cost.itemIds().stream()).toList());
    }

    @Test
    void geometryBudgetIncludesNonemptyBlockEntityTags() {
        CompoundTag tag = new CompoundTag();
        tag.putByteArray("payload", new byte[32 * 1024]);
        RtsBlueprintBlock block = new RtsBlueprintBlock(BlockPos.ZERO, Blocks.CHEST.defaultBlockState(), tag);
        BlueprintLibraryRepository repository = new BlueprintLibraryRepository();
        repository.showFiles(List.of("large.nbt", "selected.nbt"));
        repository.addOrReplace(Path.of("large.nbt"), new RtsBlueprint("large", "large.nbt",
                BlueprintFormat.VANILLA_NBT, new Vec3i(512, 1, 1), Collections.nCopies(512, block), Map.of()));
        repository.addOrReplace(Path.of("selected.nbt"), blueprint("selected", block(Blocks.STONE)));
        BlueprintEntry large = repository.findByFileName("large.nbt");
        assertTrue(large.materialAnalysis().estimatedBytes() > 16L * 1024 * 1024);
        org.junit.jupiter.api.Assertions.assertNull(large.blueprint());
        repository.showFiles(List.of());
        org.junit.jupiter.api.Assertions.assertNull(repository.findByFileName("large.nbt").materialAnalysis());
    }

    @Test
    void thirtySixVisibleRowsKeepTheirAnalysesAcrossFramesAndReleaseOffscreenGeometry() {
        var panel = RtsMainlineLayout.bottomPanel(1280, 720, 180);
        var area = BottomPanelBlueprintLayout.resolve(panel.panelX, panel.panelY, panel.panelW, panel.panelH).content;
        var geometry = BlueprintLibraryLayout.geometry(area.x, area.y, area.width, area.height);
        var window = BlueprintLibraryLayout.visibleWindow(513, 0, geometry.listW, geometry.listH);
        assertEquals(36, window.toIndex - window.fromIndex);
        List<String> names = IntStream.range(0, 36).mapToObj(i -> "row" + i + ".nbt").toList();
        BlueprintLibraryRepository repository = new BlueprintLibraryRepository();
        repository.showFiles(names);
        List<RtsBlueprintBlock> blocks = Collections.nCopies(98_020, block(Blocks.STONE));
        for (String name : names) {
            repository.addOrReplace(Path.of(name), new RtsBlueprint("城堡" + name, name, BlueprintFormat.VANILLA_NBT,
                    new Vec3i(100, 10, 100), blocks, Map.of()));
        }
        BlueprintEntry selected = repository.findByFileName(names.getLast());
        assertTrue(repository.copyEntries().stream().anyMatch(e -> e.blueprint() == null));
        var analyses = names.stream().map(name -> repository.findByFileName(name).materialAnalysis()).toList();
        for (int frame = 0; frame < 15; frame++) {
            repository.showFiles(names);
            for (int i = 0; i < names.size(); i++) {
                BlueprintEntry entry = repository.findByFileName(names.get(i));
                assertSame(analyses.get(i), entry.materialAnalysis());
                assertSame(analyses.get(i).fluidRequirement(), BlueprintMaterialInspector.fluidRequirement(entry));
            }
        }
        repository.showFiles(List.of());
        assertSame(selected, repository.findByFileName(names.getLast()));
        assertTrue(repository.copyEntries().stream().filter(e -> e.materialAnalysis() != null).count() <= 2);
        assertEquals("城堡" + names.getFirst(), repository.findByFileName(names.getFirst()).embeddedName());
        repository.close();
        assertTrue(repository.copyEntries().isEmpty());
    }

    private static RtsBlueprint blueprint(String name, RtsBlueprintBlock... blocks) {
        return RtsBlueprint.create(
                name,
                name + ".nbt",
                BlueprintFormat.VANILLA_NBT,
                new Vec3i(Math.max(1, blocks.length), 1, 1),
                List.of(blocks));
    }

    private static RtsBlueprintBlock block(net.minecraft.world.level.block.Block block) {
        return new RtsBlueprintBlock(BlockPos.ZERO, block.defaultBlockState(), new CompoundTag());
    }
}
