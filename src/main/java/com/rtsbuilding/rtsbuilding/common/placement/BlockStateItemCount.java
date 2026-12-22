package com.rtsbuilding.rtsbuilding.common.placement;

import net.minecraft.core.Direction;
import net.minecraft.world.level.block.MultifaceBlock;
import net.minecraft.world.level.block.PipeBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.block.state.properties.SlabType;

import java.util.List;

/**
 * 一个 BlockState 相当于放下了多少个方块物品。
 *
 * <p>台阶、蜡烛、雪层等方块会把多个物品叠进同一格。扣料、退料和批量放置必须共用本规则，
 * 否则“扣 1 个、恢复整格”就会凭空产生物品。</p>
 */
public final class BlockStateItemCount {
    private static final List<IntegerProperty> STACKED_PROPERTIES = List.of(
            BlockStateProperties.CANDLES,
            BlockStateProperties.PICKLES,
            BlockStateProperties.EGGS,
            BlockStateProperties.LAYERS,
            BlockStateProperties.FLOWER_AMOUNT);

    private BlockStateItemCount() {
    }

    /** 放出该状态所需的物品数量，至少为 1。 */
    public static int of(BlockState state) {
        if (state == null) return 1;
        if (isDoubleSlab(state)) return 2;
        for (IntegerProperty property : STACKED_PROPERTIES) {
            if (state.hasProperty(property)) return Math.max(1, state.getValue(property));
        }
        if (isMultiface(state)) {
            int faces = 0;
            for (Direction direction : Direction.values()) {
                if (hasFace(state, direction)) faces++;
            }
            return Math.max(1, faces);
        }
        return 1;
    }

    /** 收窄为只值一个物品的状态，供“每格固定扣 1 个”的批量放置使用。 */
    public static BlockState toSingleItem(BlockState state) {
        if (of(state) <= 1) return state;
        if (isDoubleSlab(state)) {
            return state.setValue(BlockStateProperties.SLAB_TYPE, SlabType.BOTTOM);
        }
        for (IntegerProperty property : STACKED_PROPERTIES) {
            if (state.hasProperty(property)) return state.setValue(property, 1);
        }
        BlockState single = state;
        boolean kept = false;
        for (Direction direction : Direction.values()) {
            if (!hasFace(state, direction)) continue;
            if (kept) single = single.setValue(faceProperty(direction), false);
            kept = true;
        }
        return single;
    }

    private static boolean isDoubleSlab(BlockState state) {
        return state.hasProperty(BlockStateProperties.SLAB_TYPE)
                && state.getValue(BlockStateProperties.SLAB_TYPE) == SlabType.DOUBLE;
    }

    private static boolean isMultiface(BlockState state) {
        return state.getBlock() instanceof MultifaceBlock || state.getBlock() instanceof VineBlock;
    }

    private static boolean hasFace(BlockState state, Direction direction) {
        BooleanProperty property = faceProperty(direction);
        return state.hasProperty(property) && state.getValue(property);
    }

    private static BooleanProperty faceProperty(Direction direction) {
        return PipeBlock.PROPERTY_BY_DIRECTION.get(direction);
    }
}
