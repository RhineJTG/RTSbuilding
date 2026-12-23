package com.rtsbuilding.rtsbuilding.server.history;

import com.rtsbuilding.rtsbuilding.common.mining.MiningLimits;
import com.rtsbuilding.rtsbuilding.server.data.PlacedBlockTrackerData;
import com.rtsbuilding.rtsbuilding.server.task.persistence.TaskCodec;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 放置任务 schema 4 的历史。每个成功位置恰有一条记录，因此直接使用 placed 作为坐标列。
 * 前后状态各用一个调色板，凭据的 generation 独立存储，方块实体和扩展字段按行稀疏保存。
 */
public final class PlacementHistoryCodec {
    private static final List<String> CREDENTIALS = List.of("credentialBefore", "credentialAfter");
    private static final Set<String> COLUMNS = Set.of("before", "beforeIndices", "after", "afterIndices",
            "extras", HistoryCredentialCodec.KEY);

    private PlacementHistoryCodec() { }

    public static CompoundTag encode(List<CompoundTag> records, long[] placed) {
        if (records.size() != placed.length || placed.length > MiningLimits.MAX_VOLUME) {
            throw new IllegalArgumentException("placement history 数量与成功位置不一致或越界");
        }
        StatePalette before = new StatePalette(placed.length);
        StatePalette after = new StatePalette(placed.length);
        ListTag extras = new ListTag();
        for (int i = 0; i < placed.length; i++) {
            CompoundTag record = records.get(i);
            requireRecord(record, placed[i]);
            before.add(i, record.getCompound("before"));
            after.add(i, record.getCompound("after"));
            CompoundTag values = null;
            for (String key : record.getAllKeys()) {
                if (isColumn(key)) continue;
                if (values == null) values = new CompoundTag();
                values.put(key, record.get(key).copy());
            }
            if (values != null) {
                CompoundTag sparse = new CompoundTag();
                sparse.putInt("index", i);
                sparse.put("values", values);
                extras.add(sparse);
            }
        }
        CompoundTag history = new CompoundTag();
        before.write(history, "before");
        after.write(history, "after");
        history.put("extras", extras);
        HistoryCredentialCodec.encode(history, records, CREDENTIALS, PlacementHistoryCodec::checkCredentials);
        return history;
    }

    /** 返回独占的历史副本，允许状态层直接冻结，不能与输入标签共享可变 NBT。 */
    public static List<CompoundTag> decode(Tag raw, long[] placed, boolean inline) {
        if (placed.length > MiningLimits.MAX_VOLUME) throw new IllegalArgumentException("placement history 越界");
        if (inline) return decodeInline(raw, placed);
        if (!(raw instanceof CompoundTag history) || !COLUMNS.containsAll(history.getAllKeys())) {
            throw new IllegalArgumentException("placement history 类型或列无效");
        }
        ListTag extras = requireList(history.get("extras"), placed.length);
        ListTag before = readPalette(history, "before", placed.length);
        ListTag after = readPalette(history, "after", placed.length);
        int[] beforeIndices = history.getIntArray("beforeIndices");
        int[] afterIndices = history.getIntArray("afterIndices");
        List<CompoundTag> records = new ArrayList<>(placed.length);
        for (int i = 0; i < placed.length; i++) {
            CompoundTag record = new CompoundTag();
            record.putLong("pos", placed[i]);
            record.put("before", before.getCompound(beforeIndices[i]).copy());
            record.put("after", after.getCompound(afterIndices[i]).copy());
            records.add(record);
        }
        int previous = -1;
        for (int i = 0; i < extras.size(); i++) {
            CompoundTag sparse = extras.getCompound(i);
            int row = sparse.getInt("index");
            if (sparse.size() != 2 || !sparse.contains("index", Tag.TAG_INT)
                    || row <= previous || row >= placed.length
                    || !(sparse.get("values") instanceof CompoundTag values) || values.isEmpty()) {
                throw new IllegalArgumentException("placement history 稀疏记录无效或重复");
            }
            previous = row;
            requireBlockEntities(values);
            for (String key : values.getAllKeys()) {
                if (isColumn(key)) throw new IllegalArgumentException("placement history 稀疏记录覆盖核心列");
                records.get(row).put(key, values.get(key).copy());
            }
        }
        HistoryCredentialCodec.decodeInto(history, records, CREDENTIALS, PlacementHistoryCodec::checkCredentials);
        return records;
    }

    private static List<CompoundTag> decodeInline(Tag raw, long[] placed) {
        ListTag inline = requireList(raw, placed.length);
        if (inline.size() != placed.length) throw new IllegalArgumentException("placement history 数量无效");
        List<CompoundTag> records = new ArrayList<>(placed.length);
        for (int i = 0; i < placed.length; i++) {
            CompoundTag record = inline.getCompound(i);
            requireRecord(record, placed[i]);
            for (String key : CREDENTIALS) {
                if (record.contains(key)) PlacedBlockTrackerData.decodeSnapshot(record.getCompound(key));
            }
            records.add(record.copy());
        }
        return records;
    }

    private static boolean isColumn(String key) {
        return key.equals("pos") || key.equals("before") || key.equals("after") || CREDENTIALS.contains(key);
    }

    private static void requireRecord(CompoundTag record, long position) {
        if (record == null || !record.contains("pos", Tag.TAG_LONG) || record.getLong("pos") != position
                || !record.contains("before", Tag.TAG_COMPOUND) || !record.contains("after", Tag.TAG_COMPOUND)) {
            throw new IllegalArgumentException("placement history 记录不完整或位置不一致");
        }
        requireBlockEntities(record);
    }

    private static void requireBlockEntities(CompoundTag record) {
        if ((record.contains("blockEntity") && !record.contains("blockEntity", Tag.TAG_COMPOUND))
                || (record.contains("afterBlockEntity") && !record.contains("afterBlockEntity", Tag.TAG_COMPOUND))) {
            throw new IllegalArgumentException("placement history 方块实体类型无效");
        }
    }

    private static ListTag requireList(Tag raw, int maxSize) {
        if (!(raw instanceof ListTag list) || list.size() > maxSize
                || (!list.isEmpty() && list.getElementType() != Tag.TAG_COMPOUND)) {
            throw new IllegalArgumentException("placement history 列表类型或长度无效");
        }
        return list;
    }

    private static ListTag readPalette(CompoundTag history, String field, int count) {
        ListTag palette = requireList(history.get(field), count);
        String indices = field + "Indices";
        if (!history.contains(indices, Tag.TAG_INT_ARRAY) || history.getIntArray(indices).length != count) {
            throw new IllegalArgumentException("placement history 状态索引列长度无效");
        }
        checkPalette(palette, history.getIntArray(indices));
        return palette;
    }

    private static void checkCredentials(ListTag templates, int[] indices) {
        checkPalette(templates, indices);
        for (int i = 0; i < templates.size(); i++) {
            // 每个模板只校验一次，实际 generation 另由列式 codec 逐行验证。
            CompoundTag credential = templates.getCompound(i).copy();
            if (credential.contains("generation")) throw new IllegalArgumentException("凭据模板覆盖 generation");
            credential.putLong("generation", 1L);
            PlacedBlockTrackerData.decodeSnapshot(credential);
        }
    }

    private static void checkPalette(ListTag palette, int[] indices) {
        int[] uses = new int[palette.size()];
        for (int index : indices) {
            if (index < 0 || index >= uses.length) throw new IllegalArgumentException("placement history 索引越界");
            uses[index]++;
        }
        // 紧凑存档的字节/节点仍由 TaskCodec 计量。另在复制前限制单列展开体积，
        // 防止损坏存档把一个巨大的模板复制数十万次。写入和读取使用同一检查。
        TaskCodec codec = new TaskCodec();
        long bytes = 0;
        for (int i = 0; i < uses.length; i++) {
            if (uses[i] == 0) throw new IllegalArgumentException("placement history 含未使用模板");
            bytes += codec.estimatePayloadBytes(palette.getCompound(i)) * uses[i];
            if (bytes > TaskCodec.MAX_IMAGE_ESTIMATED_BYTES) {
                throw new IllegalArgumentException("placement history 调色板展开后过大");
            }
        }
    }

    private static final class StatePalette {
        private final Map<CompoundTag, Integer> lookup = new HashMap<>();
        private final ListTag states = new ListTag();
        private final int[] indices;

        StatePalette(int size) {
            indices = new int[size];
        }

        void add(int row, CompoundTag state) {
            indices[row] = lookup.computeIfAbsent(state, key -> {
                states.add(key.copy());
                return states.size() - 1;
            });
        }

        void write(CompoundTag history, String field) {
            checkPalette(states, indices);
            history.put(field, states);
            history.putIntArray(field + "Indices", indices);
        }
    }
}
