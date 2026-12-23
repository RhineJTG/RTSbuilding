package com.rtsbuilding.rtsbuilding.client.screen.blueprint;

import com.rtsbuilding.rtsbuilding.common.blueprint.model.BlueprintFormat;
import com.rtsbuilding.rtsbuilding.common.blueprint.model.RtsBlueprint;
import com.rtsbuilding.rtsbuilding.network.blueprint.S2CBlueprintStatusPayload;
import net.minecraft.client.Minecraft;
import net.minecraft.core.RegistryAccess;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Supplier;

/**
 * 管理本地蓝图库的异步扫描、解析、排序与文件名索引。
 *
 * <p>本类仍然是条目的唯一 owner，但磁盘枚举、读取和格式解析全部交给
 * {@link BlueprintLibraryLoadWorker}。客户端每次调用 {@link #pump(StatusSink)}
 * 只在主线程发布少量结果，并在这里创建带物品预览的 {@link BlueprintEntry}；
 * 因此 render 热路径不会同步解析整库。</p>
 */
final class BlueprintLibraryRepository {
    private static final int RESULT_QUEUE_CAPACITY = 2;
    private static final int TITLE_BATCH_SIZE = 16;
    // 选中项始终保留原始几何。其余条目共用估算内存预算，超出时可见行只保留材料分析。
    private static final long CACHE_BYTES = 16L * 1024 * 1024;
    private static final int MAX_OFFSCREEN_ENTRIES = 16;
    private static final Comparator<BlueprintEntry> ENTRY_ORDER =
            Comparator.comparing(BlueprintEntry::fileName, String.CASE_INSENSITIVE_ORDER);

    private final List<BlueprintEntry> entries = new ArrayList<>();
    private final Map<String, Integer> positions = new HashMap<>();
    private final LinkedHashSet<String> loaded = new LinkedHashSet<>();
    private final ArrayDeque<Path> titleQueue = new ArrayDeque<>();
    private List<BlueprintEntry> snapshot;
    private List<String> visible = List.of();
    private String selected = "";
    private boolean busy;
    private final LoadSubmitter loadSubmitter;
    private final Supplier<RegistryAccess> registryAccessSupplier;
    private final Supplier<Path> blueprintFolderSupplier;
    private final ConcurrentMap<String, Long> fileRevisions = new ConcurrentHashMap<>();
    private BlockingQueue<BlueprintLibraryLoadResult> results = newResultQueue();
    private LoadHandle activeLoad;
    private long generation;
    private boolean loadRequested;

    BlueprintLibraryRepository() {
        this(BlueprintLibraryLoadWorker::submit,
                BlueprintLibraryRepository::captureClientRegistryAccess);
    }

    /**
     * 可注入的构造器只供离线行为测试使用；生产路径仍使用唯一 daemon worker。
     */
    BlueprintLibraryRepository(
            LoadSubmitter loadSubmitter,
            Supplier<RegistryAccess> registryAccessSupplier) {
        this(loadSubmitter, registryAccessSupplier, BlueprintPanelFiles::blueprintFolder);
    }

    /**
     * 额外的目录 supplier 只为离线测试隔离临时目录，生产路径仍使用实例蓝图目录。
     */
    BlueprintLibraryRepository(
            LoadSubmitter loadSubmitter,
            Supplier<RegistryAccess> registryAccessSupplier,
            Supplier<Path> blueprintFolderSupplier) {
        this.loadSubmitter = loadSubmitter == null
                ? BlueprintLibraryLoadWorker::submit
                : loadSubmitter;
        this.registryAccessSupplier = registryAccessSupplier == null
                ? BlueprintLibraryRepository::captureClientRegistryAccess
                : registryAccessSupplier;
        this.blueprintFolderSupplier = blueprintFolderSupplier == null
                ? BlueprintPanelFiles::blueprintFolder
                : blueprintFolderSupplier;
    }

    void ensureLoaded(StatusSink status) {
        if (loadRequested) return;
        ensureLoaded(status, registryAccessSupplier.get());
    }

    /**
     * 由生产路径捕获注册表后启动任务；第二个重载让离线测试可以不初始化 Minecraft。
     */
    void ensureLoaded(StatusSink status, RegistryAccess registryAccess) {
        if (loadRequested || registryAccess == null) {
            return;
        }
        startLoad(status, registryAccess);
    }

    /**
     * 取消当前代任务并清空条目。真正的文件扫描在下一次 ensureLoaded 中异步启动。
     */
    void reload(StatusSink status) {
        close();
    }

    void close() {
        cancelActiveLoad();
        generation++;
        loadRequested = false;
        busy = false;
        fileRevisions.clear();
        results = newResultQueue();
        entries.clear();
        positions.clear();
        loaded.clear();
        titleQueue.clear();
        snapshot = null;
        visible = List.of();
        selected = "";
    }

    void showFiles(List<String> names) {
        if (visible.equals(names)) return;
        visible = List.copyOf(names);
        trim();
    }

    void prioritize(String fileName) {
        if (selected.equals(fileName)) return;
        selected = fileName;
        trim();
    }

    /** 只在 tick 发布一份结果。排队前重新看最新视口，快速滚动时最多浪费一次在途读取。 */
    void pump(StatusSink status) {
        BlueprintLibraryLoadResult result = results.poll();
        if (result != null && result.generation() == generation) {
            busy = false;
            if (result.index() != null) {
                publishIndex(result, status);
            } else if (result.titles() != null) {
                result.titles().forEach((fileName, title) -> {
                    BlueprintEntry entry = findByFileName(fileName);
                    if (entry != null && entry.materialAnalysis() == null && entry.error().isBlank()
                            && !fileRevisions.containsKey(fileName)) {
                        replace(BlueprintEntry.indexed(entry.path(), title));
                    }
                });
            } else if (isCurrentFileRevision(result)) {
                publishEntry(result);
            }
        }
        if (!busy && activeLoad != null) requestNext();
    }

    private void publishIndex(BlueprintLibraryLoadResult result, StatusSink status) {
        boolean hasCaptures = !entries.isEmpty();
        for (Path path : result.index()) {
            String fileName = path.getFileName().toString();
            if (positions.containsKey(fileName)) continue;
            BlueprintEntry entry = BlueprintEntry.indexed(path, "");
            entries.add(entry);
            if (entry.format() == BlueprintFormat.LITEMATIC
                    || entry.format() == BlueprintFormat.BUILDING_GADGETS_JSON) {
                titleQueue.addLast(path);
            }
        }
        if (hasCaptures) entries.sort(ENTRY_ORDER);
        rebuildPositions();
        if (!result.scanError().isBlank()) {
            setStatus(status, S2CBlueprintStatusPayload.ERROR,
                    "screen.rtsbuilding.blueprints.status.folder_failed", result.scanError());
        } else {
            setStatus(status, S2CBlueprintStatusPayload.INFO,
                    "screen.rtsbuilding.blueprints.status.reloaded", "");
        }
    }

    private void publishEntry(BlueprintLibraryLoadResult result) {
        BlueprintEntry previous = findByFileName(result.fileName());
        String title = previous == null ? "" : previous.embeddedName();
        BlueprintEntry entry;
        try {
            entry = result.error().isBlank()
                    ? BlueprintEntry.from(result.path(), result.fileName(), result.blueprint(), "",
                            result.materialAnalysis())
                    : BlueprintEntry.error(result.path(), result.fileName(), result.error(), title);
        } catch (Exception failure) {
            entry = BlueprintEntry.error(result.path(), result.fileName(), failureDetail(failure), title);
        }
        replace(entry);
        if (entry.materialAnalysis() != null) loaded.addLast(entry.fileName());
        else loaded.remove(entry.fileName());
        trim();
    }

    private void requestNext() {
        BlueprintEntry priority = findByFileName(selected);
        if (priority != null && priority.blueprint() == null && priority.error().isBlank()) {
            busy = true;
            activeLoad.load(priority.path());
            return;
        }
        for (String fileName : visible) {
            BlueprintEntry entry = findByFileName(fileName);
            if (entry != null && entry.materialAnalysis() == null && entry.error().isBlank()) {
                busy = true;
                activeLoad.load(entry.path());
                return;
            }
        }
        if (!titleQueue.isEmpty()) {
            List<Path> batch = new ArrayList<>(TITLE_BATCH_SIZE);
            while (batch.size() < TITLE_BATCH_SIZE && !titleQueue.isEmpty()) {
                Path path = titleQueue.removeFirst();
                BlueprintEntry entry = findByFileName(path.getFileName().toString());
                if (entry != null && entry.embeddedName().isBlank() && entry.error().isBlank()) {
                    batch.add(path);
                }
            }
            if (!batch.isEmpty()) {
                busy = true;
                activeLoad.loadTitles(batch);
            }
        }
    }

    /** 从最近加载的条目开始分配缓存预算。离屏后即使释放解析结果也保留标题和路径。 */
    private void trim() {
        long remaining = CACHE_BYTES;
        int offscreen = 0;
        Set<String> onScreen = Set.copyOf(visible);
        for (var iterator = loaded.reversed().iterator(); iterator.hasNext();) {
            String name = iterator.next();
            if (name.equals(selected)) continue;
            BlueprintEntry entry = findByFileName(name);
            long bytes = entry.materialAnalysis().estimatedBytes();
            boolean fits = bytes <= remaining;
            if (!onScreen.contains(name) && (!fits || ++offscreen > MAX_OFFSCREEN_ENTRIES)) {
                replace(BlueprintEntry.indexed(entry.path(), entry.embeddedName()));
                iterator.remove();
            } else if (!fits) {
                if (entry.blueprint() != null) replace(entry.withoutGeometry());
            } else {
                remaining -= bytes;
            }
        }
    }

    private void replace(BlueprintEntry entry) {
        int index = indexOfFileName(entry.fileName());
        if (index < 0) {
            entries.add(entry);
            entries.sort(ENTRY_ORDER);
            rebuildPositions();
        } else {
            entries.set(index, entry);
            snapshot = null;
        }
    }

    private void rebuildPositions() {
        positions.clear();
        for (int i = 0; i < entries.size(); i++) positions.put(entries.get(i).fileName(), i);
        snapshot = null;
    }

    int size() {
        return entries.size();
    }

    boolean isEmpty() {
        return entries.isEmpty();
    }

    BlueprintEntry get(int index) {
        return entries.get(index);
    }

    List<BlueprintEntry> copyEntries() {
        if (snapshot == null) snapshot = List.copyOf(entries);
        return snapshot;
    }

    boolean contains(BlueprintEntry entry) {
        return entries.contains(entry);
    }

    int indexOf(BlueprintEntry entry) {
        return entries.indexOf(entry);
    }

    BlueprintEntry findByFileName(String fileName) {
        int index = indexOfFileName(fileName);
        return index < 0 ? null : entries.get(index);
    }

    int indexOfFileName(String fileName) {
        return positions.getOrDefault(fileName, -1);
    }

    /**
     * 捕获保存完成后在客户端线程立即写回条目。文件修订号会使已经在后台读取的旧结果
     * 失效，避免同名文件被旧解析结果覆盖。
     */
    void addOrReplace(Path path, RtsBlueprint blueprint) {
        if (path == null || path.getFileName() == null || blueprint == null) {
            return;
        }
        String fileName = path.getFileName().toString();
        fileRevisions.merge(fileName, 1L, Long::sum);
        replace(BlueprintEntry.from(path, fileName, blueprint, ""));
        loaded.addLast(fileName);
        prioritize(fileName);
    }

    private void startLoad(StatusSink status, RegistryAccess registryAccess) {
        loadRequested = true;
        results = newResultQueue();
        try {
            busy = true;
            activeLoad = loadSubmitter.submit(
                    generation,
                    blueprintFolderSupplier.get(),
                    registryAccess,
                    fileRevisions,
                    results);
            setStatus(status,
                    S2CBlueprintStatusPayload.INFO,
                    "screen.rtsbuilding.blueprints.status.loading",
                    "");
        } catch (RuntimeException ex) {
            activeLoad = null;
            busy = false;
            loadRequested = false;
            setStatus(status,
                    S2CBlueprintStatusPayload.ERROR,
                    "screen.rtsbuilding.blueprints.status.folder_failed",
                    failureDetail(ex));
        }
    }

    private boolean isCurrentFileRevision(BlueprintLibraryLoadResult result) {
        return fileRevisions.getOrDefault(result.fileName(), 0L) == result.fileRevision();
    }

    private void cancelActiveLoad() {
        if (activeLoad != null) {
            activeLoad.cancel();
            activeLoad = null;
        }
    }

    private static BlockingQueue<BlueprintLibraryLoadResult> newResultQueue() {
        return new ArrayBlockingQueue<>(RESULT_QUEUE_CAPACITY);
    }

    private static RegistryAccess captureClientRegistryAccess() {
        Minecraft minecraft = Minecraft.getInstance();
        return minecraft == null || minecraft.level == null
                ? null
                : minecraft.level.registryAccess();
    }

    private static void setStatus(
            StatusSink status,
            byte code,
            String messageKey,
            String detail) {
        if (status != null) {
            status.set(code, messageKey, detail);
        }
    }

    private static String failureDetail(Throwable throwable) {
        Throwable cause = throwable == null ? null
                : throwable.getCause() == null ? throwable : throwable.getCause();
        if (cause == null) {
            return "Unknown error";
        }
        String message = cause.getMessage();
        return message == null || message.isBlank()
                ? cause.getClass().getSimpleName()
                : message;
    }

    @FunctionalInterface
    interface LoadSubmitter {
        LoadHandle submit(
                long generation,
                Path folder,
                RegistryAccess registryAccess,
                ConcurrentMap<String, Long> fileRevisions,
                BlockingQueue<BlueprintLibraryLoadResult> results);
    }

    interface LoadHandle {
        void load(Path path);
        void loadTitles(List<Path> paths);
        void cancel();
    }

    @FunctionalInterface
    interface StatusSink {
        void set(byte status, String messageKey, String detail);
    }
}
