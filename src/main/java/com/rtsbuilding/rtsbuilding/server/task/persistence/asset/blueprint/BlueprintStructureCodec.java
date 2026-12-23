package com.rtsbuilding.rtsbuilding.server.task.persistence.asset.blueprint;

import com.rtsbuilding.rtsbuilding.common.blueprint.io.BlueprintWriters;
import com.rtsbuilding.rtsbuilding.common.blueprint.io.VanillaStructureNbtReader;
import com.rtsbuilding.rtsbuilding.common.blueprint.model.BlueprintFormat;
import com.rtsbuilding.rtsbuilding.common.blueprint.model.RtsBlueprint;
import com.rtsbuilding.rtsbuilding.common.blueprint.model.RtsBlueprintBlock;
import com.rtsbuilding.rtsbuilding.server.task.persistence.TaskCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

/**
 * 独立蓝图任务资产的内部格式。保留原始顺序和三个完整 int 坐标，避免 BlockPos.asLong
 * 截断超高或跨区域蓝图的局部坐标。导入、导出的标准 .nbt 文件仍走原版结构格式。
 */
public final class BlueprintStructureCodec {
    private static final String VERSION = "rts_structure_version";
    private static final int CURRENT = 1;

    private BlueprintStructureCodec() {}

    public static CompoundTag encode(RtsBlueprint blueprint) {
        int count = blueprint.blockCount();
        if ((long) count * 4 * Integer.BYTES > BlueprintBlobCodec.MAX_LOGICAL_BYTES) {
            throw new TaskCodec.TaskCodecException("蓝图坐标和状态索引超过存储预算");
        }
        int[] xyz = new int[count * 3];
        int[] indices = new int[count];
        Map<PaletteEntry, Integer> paletteIds = new HashMap<>();
        ListTag palette = new ListTag();
        ListTag entities = new ListTag();
        PaletteEntry previous = null;
        int previousId = -1;
        for (int i = 0; i < count; i++) {
            RtsBlueprintBlock block = blueprint.blocks().get(i);
            BlockPos pos = block.relativePos();
            xyz[i] = pos.getX();
            xyz[count + i] = pos.getY();
            xyz[2 * count + i] = pos.getZ();
            // 同一状态的连续区段无需反复构造或查找调色板键。
            if (previous == null || !previous.matches(block)) {
                previous = new PaletteEntry(block.state(), block.missingBlockId(), block.materialItemId());
                previousId = paletteIds.computeIfAbsent(previous, entry -> {
                    palette.add(entry.encode());
                    return palette.size() - 1;
                });
            }
            indices[i] = previousId;
            if (block.hasBlockEntityTag()) {
                CompoundTag entity = new CompoundTag();
                entity.putInt("index", i);
                entity.put("nbt", block.blockEntityTag().copy());
                entities.add(entity);
            }
        }
        CompoundTag result = new CompoundTag();
        result.putInt(VERSION, CURRENT);
        Vec3i size = blueprint.size();
        result.putIntArray("size", new int[]{size.getX(), size.getY(), size.getZ()});
        result.putIntArray("xyz", xyz);
        result.putIntArray("states", indices);
        result.put("palette", palette);
        result.put("entities", entities);
        return result;
    }

    /** 旧任务的重发仍按当时的结构格式逐字段比较，不能只比较文件名或方块数量。 */
    public static boolean matches(BlueprintBlobRecord stored, RtsBlueprint blueprint, CompoundTag encoded) {
        CompoundTag original = stored.structureView();
        return original.equals(original.contains(VERSION)
                ? encoded : BlueprintWriters.toVanillaStructureTag(blueprint));
    }

    public static RtsBlueprint decode(BlueprintBlobRecord blob, RegistryAccess registries) {
        CompoundTag tag = blob.structureView();
        if (!tag.contains(VERSION)) {
            RtsBlueprint legacy = VanillaStructureNbtReader.parse(tag, blob.name(), blob.sourceName(), registries);
            if (legacy.blockCount() != blob.blockCount()) throw invalid();
            return legacy;
        }
        int n = blob.blockCount();
        int[] size = tag.getIntArray("size");
        int[] xyz = tag.getIntArray("xyz");
        int[] states = tag.getIntArray("states");
        if (!tag.contains(VERSION, Tag.TAG_INT) || tag.getInt(VERSION) != CURRENT
                || size.length != 3 || states.length != n || xyz.length != 3L * n
                || !(tag.get("palette") instanceof ListTag palette) || palette.isEmpty() || palette.size() > n
                || palette.getElementType() != Tag.TAG_COMPOUND
                || !(tag.get("entities") instanceof ListTag entities) || entities.size() > n
                || (!entities.isEmpty() && entities.getElementType() != Tag.TAG_COMPOUND)) {
            throw invalid();
        }
        var lookup = registries.lookupOrThrow(Registries.BLOCK);
        PaletteEntry[] entries = new PaletteEntry[palette.size()];
        for (int i = 0; i < entries.length; i++) {
            CompoundTag raw = palette.getCompound(i);
            String name = raw.getString("Name");
            if (name.isBlank() || (raw.contains("material") && !raw.contains("material", Tag.TAG_STRING))) {
                throw invalid();
            }
            ResourceLocation id = ResourceLocation.tryParse(name);
            boolean missing = id == null || !BuiltInRegistries.BLOCK.containsKey(id);
            BlockState state = missing ? Blocks.AIR.defaultBlockState() : NbtUtils.readBlockState(lookup, raw);
            entries[i] = new PaletteEntry(state, missing ? name : "", raw.getString("material"));
        }
        var blocks = new ArrayList<RtsBlueprintBlock>(n);
        int entityIndex = 0;
        int nextEntity = entityPosition(entities, 0, n);
        for (int i = 0; i < n; i++) {
            if (states[i] < 0 || states[i] >= entries.length) throw invalid();
            PaletteEntry entry = entries[states[i]];
            CompoundTag nbt = null;
            if (nextEntity == i) {
                nbt = entities.getCompound(entityIndex).getCompound("nbt").copy();
                nextEntity = entityPosition(entities, ++entityIndex, n);
                if (nextEntity <= i) throw invalid();
            }
            BlockPos pos = new BlockPos(xyz[i], xyz[n + i], xyz[2 * n + i]);
            blocks.add(new RtsBlueprintBlock(pos, entry.state(), nbt, entry.missingId(), entry.material()));
        }
        return RtsBlueprint.create(blob.name(), blob.sourceName(), BlueprintFormat.valueOf(blob.format()),
                new Vec3i(size[0], size[1], size[2]), blocks);
    }

    private static int entityPosition(ListTag entities, int index, int count) {
        if (index == entities.size()) return count;
        CompoundTag next = entities.getCompound(index);
        int pos = next.getInt("index");
        if (pos < 0 || pos >= count || !next.contains("index", Tag.TAG_INT)
                || !next.contains("nbt", Tag.TAG_COMPOUND)) throw invalid();
        return pos;
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("蓝图任务的结构版本、调色板、坐标或方块实体索引损坏");
    }

    private record PaletteEntry(BlockState state, String missingId, String material) {
        PaletteEntry {
            missingId = missingId == null ? "" : missingId;
            material = material == null ? "" : material;
        }

        boolean matches(RtsBlueprintBlock block) {
            return state == block.state() && missingId.equals(block.missingBlockId())
                    && material.equals(block.materialItemId());
        }

        CompoundTag encode() {
            CompoundTag tag;
            if (missingId.isBlank()) {
                tag = NbtUtils.writeBlockState(state);
            } else {
                tag = new CompoundTag();
                tag.putString("Name", missingId);
            }
            if (!material.isBlank()) tag.putString("material", material);
            return tag;
        }
    }
}
