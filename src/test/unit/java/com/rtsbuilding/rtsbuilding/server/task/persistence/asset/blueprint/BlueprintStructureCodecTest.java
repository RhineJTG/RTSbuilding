package com.rtsbuilding.rtsbuilding.server.task.persistence.asset.blueprint;

import com.rtsbuilding.rtsbuilding.common.blueprint.io.BlueprintWriters;
import com.rtsbuilding.rtsbuilding.common.blueprint.model.BlueprintFormat;
import com.rtsbuilding.rtsbuilding.common.blueprint.model.RtsBlueprint;
import com.rtsbuilding.rtsbuilding.common.blueprint.model.RtsBlueprintBlock;
import com.rtsbuilding.rtsbuilding.server.task.identity.TaskId;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class BlueprintStructureCodecTest {
    private final RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);

    @Test
    void batchedIntegerColumnsRetainLegacyCanonicalBytesAcrossTwoFullChunksAndOneTail() {
        // 旧版逐个 putInt 生成的固定向量，包含负数和不满一批的结尾。
        int[] values = new int[4097];
        for (int i = 0; i < values.length; i++) values[i] = i * 123456789;
        assertEquals("afc5af67a09aed086f0d898c176ad09ed51f6828a184ff676bdba463e91dff14",
                CanonicalNbtHasher.sha256("test", 1, new IntArrayTag(values)));
    }

    @Test
    void preservesOrderFullSignedCoordinatesMissingBlocksAndIsolatedEntityTags() {
        var bp = sample(5000);
        var encoded = BlueprintStructureCodec.encode(bp);
        var stored = freeze(bp, encoded);
        assertTrue(BlueprintStructureCodec.matches(stored, bp, encoded));
        var restored = BlueprintStructureCodec.decode(stored, registries);
        assertEquals(bp, restored);
        assertFalse(restored.requiredItems().containsKey(ResourceLocation.parse("minecraft:dirt")));
        assertEquals(2, restored.requiredItems().get(ResourceLocation.parse("minecraft:stone")));
        restored.blocks().getLast().blockEntityTag().putString("test", "modified");
        assertEquals(bp, BlueprintStructureCodec.decode(stored, registries));
    }

    @Test
    void legacyAndCompactRetriesRejectDifferentGeometryWithTheSameCount() {
        var bp = sample(5);
        var other = sample(6);
        var legacy = BlueprintWriters.toVanillaStructureTag(bp);
        var encoded = BlueprintStructureCodec.encode(bp);
        for (var structure : List.of(legacy, encoded)) {
            var stored = freeze(bp, structure);
            assertTrue(BlueprintStructureCodec.matches(stored, bp, encoded));
            assertFalse(BlueprintStructureCodec.matches(stored, other, BlueprintStructureCodec.encode(other)));
            assertEquals(legacy, BlueprintWriters.toVanillaStructureTag(BlueprintStructureCodec.decode(stored, registries)));
        }
    }

    @Test
    void malformedColumnsAndDuplicateOrOutOfRangeEntitiesAreRejected() {
        var bp = sample(2);
        var good = BlueprintStructureCodec.encode(bp);
        var version = good.copy();
        version.putInt("rts_structure_version", 100);
        var badPalette = good.copy();
        badPalette.getIntArray("states")[1] = -1;
        var truncated = good.copy();
        truncated.putIntArray("xyz", new int[1]);
        var outOfRange = good.copy();
        outOfRange.getList("entities", Tag.TAG_COMPOUND).getCompound(0).putInt("index", bp.blockCount());
        var duplicate = good.copy();
        var entities = duplicate.getList("entities", Tag.TAG_COMPOUND);
        entities.add(entities.getFirst().copy());
        for (var malformed : List.of(version, badPalette, truncated, outOfRange, duplicate)) {
            var stored = freeze(bp, malformed);
            assertThrows(IllegalArgumentException.class, () -> BlueprintStructureCodec.decode(stored, registries));
        }
    }

    private static BlueprintBlobRecord freeze(RtsBlueprint bp, CompoundTag structure) {
        return new BlueprintBlobCodec().freeze(TaskId.create(), bp.blockCount(), bp.name(), bp.sourceName(),
                bp.format().name(), structure);
    }

    private static RtsBlueprint sample(int height) {
        var data = new CompoundTag();
        data.putString("CustomName", "物资箱");
        return RtsBlueprint.create("测试", "测试.litematic", BlueprintFormat.LITEMATIC,
                new Vec3i(3, height + 1, 2), List.of(
                        new RtsBlueprintBlock(new BlockPos(0, height, 0),
                                Blocks.STONE.defaultBlockState(), null, "", "minecraft:dirt"),
                        new RtsBlueprintBlock(new BlockPos(0, 0, -1), Blocks.STONE.defaultBlockState(), null),
                        new RtsBlueprintBlock(new BlockPos(1, 0, 1), Blocks.AIR.defaultBlockState(), null,
                                "absent_mod:custom_block"),
                        new RtsBlueprintBlock(new BlockPos(2, 0, 0), Blocks.CHEST.defaultBlockState(), data)));
    }
}
