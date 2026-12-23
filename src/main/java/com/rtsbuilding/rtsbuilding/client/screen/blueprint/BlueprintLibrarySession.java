package com.rtsbuilding.rtsbuilding.client.screen.blueprint;

import com.rtsbuilding.rtsbuilding.network.blueprint.S2CBlueprintStatusPayload;
import com.rtsbuilding.rtsbuilding.uicore.blueprint.BlueprintLibraryUiState;
import com.rtsbuilding.rtsbuilding.uicore.blueprint.BlueprintTextInput;
import com.rtsbuilding.rtsbuilding.uikit.layout.BlueprintLibraryLayout;

import java.util.List;
import java.util.function.Consumer;

/**
 * 蓝图库工作区的唯一可变 owner：负责仓储、选择、搜索、滚动和文件任务结果落地。
 *
 * <p>仓储结果会分帧发布，所以选择不能再只保存一个会随排序变化的数组下标。
 * 这里以文件名作为稳定身份；重载/导入的延后选择也只记住文件名，等对应行真正发布后
 * 再静默选中，避免旧条目、错误行或排序变化把预览指向别的文件。</p>
 *
 * <p>它不拥有捕获、旋转、虚影、弹窗或 Minecraft 绘制。选择变化通过回调交给这些工作区，
 * 从而避免 {@link BlueprintPanel} 再保存一套仓储索引和文件操作顺序。</p>
 */
final class BlueprintLibrarySession {
    private final BlueprintLibraryRepository repository;
    private final BlueprintLibraryRepository.StatusSink status;
    private final Consumer<BlueprintEntry> selectionChanged;
    private String selectedFileName = "";
    private String pendingSelectionFileName = "";
    private boolean announcePendingSelection;
    private int scrollRows;
    private BlueprintLibraryLayout.Scrollbar draggedScrollbar;
    private double scrollbarOffset;
    private String query = "";
    private boolean searchFocused;

    BlueprintLibrarySession(BlueprintLibraryRepository.StatusSink status,
            Consumer<BlueprintEntry> selectionChanged) {
        this(new BlueprintLibraryRepository(), status, selectionChanged);
    }

    /**
     * 可注入仓储构造器供离线行为测试使用；生产面板使用上面的默认构造器。
     */
    BlueprintLibrarySession(BlueprintLibraryRepository repository,
            BlueprintLibraryRepository.StatusSink status,
            Consumer<BlueprintEntry> selectionChanged) {
        this.repository = repository == null ? new BlueprintLibraryRepository() : repository;
        this.status = status;
        this.selectionChanged = selectionChanged == null ? ignored -> { } : selectionChanged;
    }

    void ensureLoaded() {
        repository.ensureLoaded(status);
        applyPendingSelection();
        BlueprintRotationDefaults.ensureLoaded();
    }

    void reload() {
        BlueprintRotationDefaults.ensureLoaded();
        selectedFileName = "";
        pendingSelectionFileName = "";
        scrollRows = 0;
        releaseScrollbar();
        selectionChanged.accept(null);
        repository.reload(status);
    }

    /**
     * 客户端离开世界时可由生命周期 owner 调用；不会自行改变 owner 的事件接线。
     */
    void close() {
        searchFocused = false;
        releaseScrollbar();
        selectedFileName = "";
        pendingSelectionFileName = "";
        selectionChanged.accept(null);
        repository.close();
    }

    int size() {
        ensureLoaded();
        return repository.size();
    }

    List<BlueprintEntry> entries() {
        ensureLoaded();
        return repository.copyEntries();
    }

    void showFiles(List<String> names) {
        repository.showFiles(names);
    }

    BlueprintEntry selectedEntry() {
        if (selectedFileName.isBlank()) {
            return null;
        }
        return repository.findByFileName(selectedFileName);
    }

    int selectedIndex() {
        return repository.indexOfFileName(selectedFileName);
    }

    String query() {
        return query;
    }

    boolean searchFocused() {
        return searchFocused;
    }

    int scrollRows() {
        return scrollRows;
    }

    void pressScrollbar(BlueprintLibraryLayout.Scrollbar scrollbar, double mouseY) {
        searchFocused = false;
        draggedScrollbar = scrollbar;
        scrollbarOffset = scrollbar.grabOffset(mouseY);
        dragScrollbar(mouseY);
    }

    boolean dragScrollbar(double mouseY) {
        if (draggedScrollbar == null) return false;
        scrollRows = draggedScrollbar.scrollRowsAt(mouseY, scrollbarOffset);
        return true;
    }

    boolean releaseScrollbar() {
        boolean dragged = draggedScrollbar != null;
        draggedScrollbar = null;
        return dragged;
    }

    void setSearchFocused(boolean focused) {
        searchFocused = focused;
    }

    void applyViewState(String query, boolean focused, int scrollRows) {
        this.query = BlueprintTextInput.singleLine(query, BlueprintLibraryUiState.MAX_QUERY_LENGTH);
        this.searchFocused = focused;
        this.scrollRows = Math.max(0, scrollRows);
    }

    void selectRelative(int delta) {
        ensureLoaded();
        if (repository.isEmpty() || delta == 0) {
            return;
        }
        int currentIndex = repository.indexOfFileName(
                pendingSelectionFileName.isBlank() ? selectedFileName : pendingSelectionFileName);
        int start = currentIndex >= 0 ? currentIndex : 0;
        for (int step = 1; step <= repository.size(); step++) {
            int index = Math.floorMod(start + delta * step, repository.size());
            BlueprintEntry entry = repository.get(index);
            if (entry.error().isBlank()) {
                pendingSelectionFileName = "";
                select(entry);
                return;
            }
        }
    }

    boolean selectByFileName(String fileName) {
        ensureLoaded();
        BlueprintEntry entry = entryByFileNameWithoutPump(fileName);
        if (entry == null) {
            return false;
        }
        select(entry);
        return true;
    }

    boolean saveAs(String fileName) {
        BlueprintEntry entry = entryByFileName(fileName);
        if (entry == null || entry.blueprint() == null || !entry.error().isBlank()) {
            return false;
        }
        applyFileOperation(BlueprintLibraryFileOperations.saveAs(entry));
        return true;
    }

    boolean delete(String fileName) {
        BlueprintEntry entry = entryByFileName(fileName);
        if (entry == null) {
            status.set(S2CBlueprintStatusPayload.ERROR,
                    "screen.rtsbuilding.blueprints.status.delete_target_changed", "");
            return false;
        }
        applyFileOperation(BlueprintLibraryFileOperations.delete(entry));
        return true;
    }

    BlueprintEntry entryByFileName(String fileName) {
        ensureLoaded();
        return entryByFileNameWithoutPump(fileName);
    }

    boolean contains(BlueprintEntry entry) {
        return repository.contains(entry);
    }

    void rename(BlueprintEntry entry, String requestedName) {
        if (entry == null || !repository.contains(entry)) {
            status.set(S2CBlueprintStatusPayload.ERROR,
                    "screen.rtsbuilding.blueprints.status.no_selection", "");
            return;
        }
        applyFileOperation(BlueprintLibraryFileOperations.rename(entry, requestedName));
    }

    void applyFileOperation(BlueprintLibraryFileOperations.Result result) {
        if (result == null) {
            return;
        }
        if (result.reload()) {
            reload();
        }
        if (!result.selectedFileName().isBlank()
                && result.selectionMode() != BlueprintLibraryFileOperations.SelectionMode.NONE) {
            pendingSelectionFileName = result.selectedFileName();
            announcePendingSelection = result.selectionMode() == BlueprintLibraryFileOperations.SelectionMode.FULL;
            repository.prioritize(pendingSelectionFileName);
            applyPendingSelection();
        }
        if (result.status() != null && !result.messageKey().isBlank()) {
            status.set(result.status(), result.messageKey(), result.detail());
        }
    }

    BlueprintCaptureSaveCoordinator.Completion pollCaptureSave(
            BlueprintCaptureController capture) {
        BlueprintCaptureSaveCoordinator.Completion completion =
                BlueprintCaptureSaveCoordinator.poll(capture, repository);
        if (completion != null && !completion.selectedFileName().isBlank()) {
            selectIndexByFileName(completion.selectedFileName());
        }
        return completion;
    }

    void clearSelection() {
        selectSilently(null);
    }

    /** 发布只由客户端 tick 驱动，普通 GUI/预览查询不能隐式解析或一次消费多批结果。 */
    void tick() {
        repository.pump(status);
        applyPendingSelection();
    }

    private void applyPendingSelection() {
        if (pendingSelectionFileName.isBlank()) {
            return;
        }
        BlueprintEntry entry = entryByFileNameWithoutPump(pendingSelectionFileName);
        if (entry == null || (entry.blueprint() == null && entry.error().isBlank())) return;
        if (announcePendingSelection) select(entry);
        else selectSilently(entry);
    }

    private BlueprintEntry entryByFileNameWithoutPump(String fileName) {
        return repository.findByFileName(fileName);
    }

    private void selectIndexByFileName(String fileName) {
        BlueprintEntry entry = entryByFileNameWithoutPump(fileName);
        if (entry != null) {
            pendingSelectionFileName = "";
            selectSilently(entry);
        }
    }

    private void select(BlueprintEntry entry) {
        if (entry.blueprint() == null && entry.error().isBlank()) {
            // 索引行不能用于放置。立即失效旧预览，选中项优先于视口读取并在 tick 落地。
            pendingSelectionFileName = entry.fileName();
            announcePendingSelection = true;
            selectedFileName = "";
            repository.prioritize(pendingSelectionFileName);
            selectionChanged.accept(null);
            status.set(S2CBlueprintStatusPayload.INFO,
                    "screen.rtsbuilding.blueprints.status.loading", "");
            return;
        }
        selectSilently(entry);
        status.set(
                entry.error().isBlank()
                        ? S2CBlueprintStatusPayload.INFO
                        : S2CBlueprintStatusPayload.ERROR,
                entry.error().isBlank()
                        ? "screen.rtsbuilding.blueprints.status.selected"
                        : "screen.rtsbuilding.blueprints.status.parse_failed",
                entry.error().isBlank() ? entry.name() : entry.error());
    }

    private void selectSilently(BlueprintEntry entry) {
        pendingSelectionFileName = "";
        selectedFileName = entry == null ? "" : entry.fileName();
        repository.prioritize(selectedFileName);
        selectionChanged.accept(entry);
    }
}
