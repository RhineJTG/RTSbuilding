package com.rtsbuilding.rtsbuilding.client.screen.blueprint;

import com.rtsbuilding.rtsbuilding.client.controller.ClientRtsController;
import com.rtsbuilding.rtsbuilding.uicore.blueprint.BlueprintLibraryUiAction;
import com.rtsbuilding.rtsbuilding.uicore.blueprint.BlueprintLibraryUiEntry;
import com.rtsbuilding.rtsbuilding.uicore.blueprint.BlueprintLibraryUiReducer;
import com.rtsbuilding.rtsbuilding.uicore.blueprint.BlueprintLibraryUiState;
import com.rtsbuilding.rtsbuilding.uicore.blueprint.BlueprintLibraryUiTransition;
import com.rtsbuilding.rtsbuilding.uikit.layout.BlueprintLibraryLayout;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 底部蓝图空间与 Java 8 Core 列表模型的唯一生产适配边界。
 * 文件选择器、磁盘写入和 Minecraft 物品注册表仍只存在于这一侧。
 */
final class BlueprintLibraryUiAdapter {
    private BlueprintLibraryUiAdapter() {
    }

    static BlueprintLibraryUiState snapshot(ClientRtsController controller) {
        return snapshot(BlueprintPanel.libraryEntries().stream().map(BlueprintEntry::row).toList());
    }

    static BlueprintLibraryUiState snapshotForViewport(ClientRtsController controller,
                                                        int listWidth, int listHeight) {
        List<BlueprintEntry> entries = BlueprintPanel.libraryEntries();
        BlueprintLibraryUiState state = snapshot(entries.stream().map(BlueprintEntry::row).toList());
        if (state.captureLocked || entries.isEmpty()) {
            BlueprintPanel.showLibraryFiles(List.of());
            return state;
        }
        List<BlueprintLibraryUiEntry> filtered = state.filteredEntries();
        BlueprintLibraryLayout.VisibleWindow window = BlueprintLibraryLayout.visibleWindow(
                filtered.size(), state.scrollRows, listWidth, listHeight);
        List<String> visible = filtered.subList(window.fromIndex, window.toIndex).stream()
                .map(entry -> entry.fileName).toList();
        BlueprintPanel.showLibraryFiles(visible);
        Set<String> detailed = new HashSet<>(visible);
        if (!state.selectedFileName.isBlank()) detailed.add(state.selectedFileName);

        // 复用文件索引行；点击和滚动只使用这些行，不创建物品预览或检查库存。
        List<BlueprintLibraryUiEntry> rows = new ArrayList<>(state.entries);
        for (int i = 0; i < entries.size(); i++) {
            BlueprintEntry entry = entries.get(i);
            if (detailed.contains(entry.fileName()) && entry.materialAnalysis() != null) {
                rows.set(i, detail(entry, controller));
            }
        }
        return new BlueprintLibraryUiState(rows, state.query, state.searchFocused, state.scrollRows,
                state.selectedFileName, false, state.captureSaving, state.status, state.statusColor);
    }

    private static BlueprintLibraryUiEntry detail(BlueprintEntry entry, ClientRtsController controller) {
        BuildStats stats = BlueprintMaterialInspector.buildStats(entry, controller);
        List<String> previewIds = new ArrayList<>();
        for (ItemStack stack : entry.previewItems()) {
            if (!stack.isEmpty()) {
                previewIds.add(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
            }
        }
        return new BlueprintLibraryUiEntry(
                entry.fileName(), entry.name(), entry.row().format, entry.sizeText(), entry.blockCount(),
                stats.percent(), BlueprintMaterialInspector.materialSummary(entry, controller, stats),
                entry.error(), previewIds, entry.embeddedName());
    }

    private static BlueprintLibraryUiState snapshot(List<BlueprintLibraryUiEntry> rows) {
        BlueprintEntry selected = BlueprintPanel.librarySelectedEntry();
        return new BlueprintLibraryUiState(rows, BlueprintPanel.libraryQuery(),
                BlueprintPanel.librarySearchFocused(), BlueprintPanel.libraryScrollRows(),
                selected == null ? "" : selected.fileName(), BlueprintPanel.isCaptureModeActive(),
                BlueprintPanel.isCaptureSaving(), BlueprintPanel.statusText().getString(),
                BlueprintPanel.statusColor());
    }

    static boolean dispatch(BlueprintLibraryUiAction action, ClientRtsController controller) {
        BlueprintLibraryUiTransition transition = BlueprintLibraryUiReducer.apply(snapshot(controller), action);
        switch (transition.command) {
            case OPEN_FOLDER:
                BlueprintPanel.openBlueprintFolderFromUi();
                return true;
            case IMPORT_FILE:
                BlueprintPanel.importBlueprintFileFromUi();
                return true;
            case SYNC_CREATE:
                BlueprintPanel.syncCreateBlueprintsFromUi();
                return true;
            case TOGGLE_CAPTURE:
                BlueprintPanel.toggleCaptureModeFromUi();
                return true;
            case SET_QUERY:
            case FOCUS_SEARCH:
            case BLUR_SEARCH:
            case SCROLL_ROWS:
                BlueprintPanel.applyLibraryViewState(transition.state.query,
                        transition.state.searchFocused, transition.state.scrollRows);
                return true;
            case SELECT_ENTRY:
                return BlueprintPanel.selectLibraryEntry(action.text);
            case SAVE_AS_ENTRY:
                return BlueprintPanel.saveLibraryEntryAs(action.text);
            case RENAME_ENTRY:
                return BlueprintPanel.renameLibraryEntry(action.text);
            case DELETE_ENTRY:
                return BlueprintPanel.deleteLibraryEntry(action.text);
            case NONE:
            default:
                return false;
        }
    }
}
