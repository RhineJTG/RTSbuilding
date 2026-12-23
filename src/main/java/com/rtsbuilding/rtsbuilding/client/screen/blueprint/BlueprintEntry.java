package com.rtsbuilding.rtsbuilding.client.screen.blueprint;

import com.rtsbuilding.rtsbuilding.common.blueprint.model.BlueprintFormat;
import com.rtsbuilding.rtsbuilding.common.blueprint.model.RtsBlueprint;
import com.rtsbuilding.rtsbuilding.uicore.blueprint.BlueprintLibraryUiEntry;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 文件索引只保留轻量行。可见行额外持有本次解析的材料分析；放置、导出和详情
 * 只使用带完整几何的已选条目。离屏时可释放分析和几何，仍可按内嵌标题搜索。
 */
record BlueprintEntry(
        Path path,
        BlueprintFormat format,
        String embeddedName,
        BlueprintLibraryUiEntry row,
        RtsBlueprint blueprint,
        BlueprintMaterialAnalysis materialAnalysis,
        Map<ResourceLocation, Integer> requiredItems,
        Map<String, Integer> unsupportedBlocks,
        Map<String, Integer> missingBlueprintBlocks,
        List<ItemStack> previewItems) {

    String fileName() { return row.fileName; }
    String name() { return row.name; }
    String sizeText() { return row.size; }
    int blockCount() { return row.blockCount; }
    String error() { return row.error; }

    static BlueprintEntry indexed(Path path, String embeddedName) {
        String fileName = path.getFileName().toString();
        BlueprintFormat format = BlueprintFormat.fromFileName(fileName);
        return new BlueprintEntry(path, format, embeddedName,
                row(fileName, format, embeddedName, "", 0, ""),
                null, null, Map.of(), Map.of(), Map.of(), List.of());
    }

    BlueprintEntry withoutGeometry() {
        return new BlueprintEntry(path, format, embeddedName, row, null, materialAnalysis,
                requiredItems, unsupportedBlocks, missingBlueprintBlocks, previewItems);
    }

    static BlueprintEntry from(Path path, String fileName, RtsBlueprint blueprint, String error) {
        return from(path, fileName, blueprint, error, BlueprintMaterialAnalysis.analyze(blueprint));
    }

    static BlueprintEntry from(Path path, String fileName, RtsBlueprint blueprint, String error,
            BlueprintMaterialAnalysis analysis) {
        Vec3i size = blueprint.size();
        List<ItemStack> preview = new ArrayList<>();
        for (ResourceLocation id : blueprint.requiredItems().keySet()) {
            if (!BuiltInRegistries.ITEM.containsKey(id)) continue;
            Item item = BuiltInRegistries.ITEM.get(id);
            ItemStack stack = new ItemStack(item);
            if (!stack.isEmpty()) preview.add(stack);
            if (preview.size() >= 18) break;
        }
        // 后台已逐块计数，翻译和 ItemStack 构造留在客户端。
        Map<String, Integer> unsupported = new LinkedHashMap<>();
        analysis.unsupported().forEach((state, count) ->
                unsupported.merge(state.getBlock().getName().getString(), count, Integer::sum));
        String sizeText = size.getX() + "x" + size.getY() + "x" + size.getZ();
        return new BlueprintEntry(path, blueprint.format(), blueprint.name(),
                row(fileName, blueprint.format(), blueprint.name(), sizeText, blueprint.blockCount(), error),
                blueprint, analysis, blueprint.requiredItems(), Map.copyOf(unsupported),
                analysis.missing(), List.copyOf(preview));
    }

    static BlueprintEntry error(Path path, String fileName, String error) {
        return error(path, fileName, error, "");
    }

    static BlueprintEntry error(Path path, String fileName, String error, String embeddedName) {
        BlueprintFormat format = BlueprintFormat.fromFileName(fileName);
        return new BlueprintEntry(path, format, embeddedName,
                row(fileName, format, embeddedName, "-", 0, error == null || error.isBlank() ? "Parse failed" : error),
                null, null, Map.of(), Map.of(), Map.of(), List.of());
    }

    private static BlueprintLibraryUiEntry row(String fileName, BlueprintFormat format,
            String embeddedName, String size, int count, String error) {
        String name = BlueprintPanelFiles.stripBlueprintExtension(fileName);
        if (name == null || name.isBlank()) {
            name = embeddedName == null || embeddedName.isBlank() ? "blueprint" : embeddedName;
        }
        return new BlueprintLibraryUiEntry(fileName, name, format.extension().toUpperCase(Locale.ROOT),
                size, count, 0, "", error, List.of(), embeddedName);
    }
}
