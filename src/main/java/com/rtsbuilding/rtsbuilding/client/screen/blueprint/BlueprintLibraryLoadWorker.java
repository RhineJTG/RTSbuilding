package com.rtsbuilding.rtsbuilding.client.screen.blueprint;

import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.rtsbuilding.rtsbuilding.common.blueprint.io.BlueprintReaders;
import com.rtsbuilding.rtsbuilding.common.blueprint.model.BlueprintFormat;
import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.visitors.CollectFields;
import net.minecraft.nbt.visitors.FieldSelector;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * 单线程按需读取。仓储收到上一份结果后才提交下一份请求，因此滚动不会排队解析整库。
 * 客户端捕获的注册表只用于完整解析，标题扫描跳过方块数据。
 */
final class BlueprintLibraryLoadWorker {
    private static final ThreadPoolExecutor EXECUTOR = new ThreadPoolExecutor(1, 1, 0L,
            TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(), new DaemonLowPriorityThreadFactory());

    private BlueprintLibraryLoadWorker() {
    }

    static BlueprintLibraryRepository.LoadHandle submit(
            long generation,
            Path folder,
            RegistryAccess registryAccess,
            ConcurrentMap<String, Long> fileRevisions,
            BlockingQueue<BlueprintLibraryLoadResult> results) {
        return new BlueprintLibraryRepository.LoadHandle() {
            private Future<?> task = EXECUTOR.submit(() -> offer(results, scan(generation, folder)));

            @Override
            public void load(Path path) {
                String fileName = path.getFileName().toString();
                long revision = fileRevisions.getOrDefault(fileName, 0L);
                task = EXECUTOR.submit(() -> {
                    BlueprintLibraryLoadResult result;
                    try {
                        result = BlueprintLibraryLoadResult.entry(generation, path, fileName, revision,
                                BlueprintReaders.parse(Files.readAllBytes(path), fileName, registryAccess));
                    } catch (Exception ex) {
                        result = BlueprintLibraryLoadResult.error(
                                generation, path, fileName, revision, failureDetail(ex));
                    }
                    offer(results, result);
                });
            }

            @Override
            public void loadTitles(List<Path> paths) {
                task = EXECUTOR.submit(() -> {
                    Map<String, String> titles = new HashMap<>();
                    for (Path path : paths) {
                        if (Thread.currentThread().isInterrupted()) return;
                        String fileName = path.getFileName().toString();
                        try {
                            String title = readTitle(path, BlueprintFormat.fromFileName(fileName));
                            if (!title.isBlank()) titles.put(fileName, title);
                        } catch (Exception ignored) {
                            // 标题可选。损坏的文件仍按文件名展示，由完整解析报告具体错误。
                        }
                    }
                    offer(results, BlueprintLibraryLoadResult.titles(generation, titles));
                });
            }

            @Override
            public void cancel() {
                task.cancel(true);
                EXECUTOR.purge();
            }
        };
    }

    private static BlueprintLibraryLoadResult scan(long generation, Path folder) {
        try {
            Files.createDirectories(folder);
            try (var stream = Files.list(folder)) {
                List<Path> paths = stream.filter(Files::isRegularFile)
                        .filter(BlueprintPanelFiles::isBlueprintFile)
                        .sorted(Comparator.comparing(
                                path -> path.getFileName().toString(),
                                String.CASE_INSENSITIVE_ORDER))
                        .toList();
                return BlueprintLibraryLoadResult.index(generation, paths, "");
            }
        } catch (IOException | RuntimeException ex) {
            return BlueprintLibraryLoadResult.index(generation, List.of(), failureDetail(ex));
        }
    }

    private static String readTitle(Path path, BlueprintFormat format) throws IOException {
        if (format == BlueprintFormat.LITEMATIC) {
            CollectFields fields = new CollectFields(new FieldSelector("Metadata", StringTag.TYPE, "Name"));
            NbtIo.parseCompressed(path, fields, NbtAccounter.create(128L * 1024 * 1024));
            return fields.getResult() instanceof CompoundTag root
                    ? root.getCompound("Metadata").getString("Name") : "";
        }
        try (JsonReader reader = new JsonReader(Files.newBufferedReader(path))) {
            return jsonTitle(reader, true);
        }
    }

    /** Building Gadgets 优先使用根 name，再回退到 header.name；不分配 body 或 SNBT 字符串。 */
    private static String jsonTitle(JsonReader reader, boolean root) throws IOException {
        String fallback = "";
        reader.beginObject();
        while (reader.hasNext()) {
            String key = reader.nextName();
            if ("name".equals(key) && (reader.peek() == JsonToken.STRING || reader.peek() == JsonToken.NUMBER)) {
                String name = reader.nextString();
                if (!name.isBlank()) {
                    if (root) return name;
                    fallback = name;
                }
            } else if (root && "header".equals(key) && reader.peek() == JsonToken.BEGIN_OBJECT) {
                fallback = jsonTitle(reader, false);
            } else {
                reader.skipValue();
            }
        }
        reader.endObject();
        return fallback;
    }

    private static boolean offer(
            BlockingQueue<BlueprintLibraryLoadResult> results,
            BlueprintLibraryLoadResult result) {
        while (!Thread.currentThread().isInterrupted()) {
            try {
                if (results.offer(result, 100L, TimeUnit.MILLISECONDS)) {
                    return true;
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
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

    private static final class DaemonLowPriorityThreadFactory implements ThreadFactory {
        private int sequence;

        @Override
        public Thread newThread(Runnable runnable) {
            Thread thread = new Thread(runnable,
                    "rtsbuilding-blueprint-loader-" + (++sequence));
            thread.setDaemon(true);
            try {
                thread.setPriority(Thread.MIN_PRIORITY);
            } catch (SecurityException ignored) {
                // 某些安全管理器禁止调优先级，daemon 属性仍保证不会阻塞退出。
            }
            return thread;
        }
    }
}
