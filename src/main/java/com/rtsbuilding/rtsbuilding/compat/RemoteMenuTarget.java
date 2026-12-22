package com.rtsbuilding.rtsbuilding.compat;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/**
 * 远程菜单打开时背后的真实目标。
 *
 * <p>RTS 只豁免距离校验，不豁免“目标还在不在”。方块被破坏或区块卸载后，菜单槽位仍指向
 * 已移除的方块实体；继续放行会让同一份内容既出现在掉落物里，又能从菜单里取出。</p>
 */
public final class RemoteMenuTarget {
    private final ServerLevel level;
    private final BlockPos pos;
    private final boolean blockPresent;
    private final Set<BlockEntity> backing;

    private RemoteMenuTarget(
            ServerLevel level, BlockPos pos, boolean blockPresent, Set<BlockEntity> backing) {
        this.level = level;
        this.pos = pos;
        this.blockPresent = blockPresent;
        this.backing = backing;
    }

    @Nullable
    public static RemoteMenuTarget capture(
            @Nullable ServerLevel level, @Nullable BlockPos pos, @Nullable AbstractContainerMenu menu) {
        if (level == null || pos == null || menu == null) return null;
        Set<BlockEntity> backing = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Slot slot : menu.slots) {
            if (slot.container instanceof BlockEntity blockEntity) backing.add(blockEntity);
        }
        boolean blockPresent = false;
        if (level.isLoaded(pos)) {
            BlockState state = level.getBlockState(pos);
            blockPresent = !state.isAir();
            addBlockEntity(backing, level, pos);
            // 大箱子的槽位是 CompoundContainer，另一半必须单独登记。
            if (state.getBlock() instanceof ChestBlock
                    && state.getValue(ChestBlock.TYPE) != ChestType.SINGLE) {
                addBlockEntity(backing, level, pos.relative(ChestBlock.getConnectedDirection(state)));
            }
        }
        return new RemoteMenuTarget(level, pos.immutable(), blockPresent, backing);
    }

    private static void addBlockEntity(Set<BlockEntity> backing, ServerLevel level, BlockPos pos) {
        if (!level.isLoaded(pos)) return;
        BlockEntity blockEntity = level.getBlockEntity(pos);
        if (blockEntity != null) backing.add(blockEntity);
    }

    /**
     * 目标是否仍然存在。没有方块实体的工作方块允许换成别的方块（例如铁砧使用后变为开裂铁砧），
     * 只在变成空气时失效；未加载时不为校验强行加载区块。
     */
    public boolean isAlive() {
        for (BlockEntity blockEntity : this.backing) {
            if (blockEntity.isRemoved()) return false;
        }
        return !this.blockPresent
                || !this.level.isLoaded(this.pos)
                || !this.level.getBlockState(this.pos).isAir();
    }
}
