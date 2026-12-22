package com.rtsbuilding.rtsbuilding.server.history;

import com.rtsbuilding.rtsbuilding.common.placement.BlockStateItemCount;
import com.rtsbuilding.rtsbuilding.server.protection.RtsClaimProtectionService;
import com.rtsbuilding.rtsbuilding.server.data.PlacedBlockTrackerData;
import com.rtsbuilding.rtsbuilding.server.service.RtsPlacedRecoveryService;
import com.rtsbuilding.rtsbuilding.server.service.ServiceRegistry;
import com.rtsbuilding.rtsbuilding.server.service.placement.RtsPlacementExtractor;
import com.rtsbuilding.rtsbuilding.server.service.transfer.RtsTransferInserter;
import com.rtsbuilding.rtsbuilding.server.storage.model.LinkedHandler;
import com.rtsbuilding.rtsbuilding.server.storage.resolver.RtsLinkedStorageResolver;
import com.rtsbuilding.rtsbuilding.server.storage.session.RtsStorageSession;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.BlockItemStateProperties;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.Property;
import net.neoforged.neoforge.items.IItemHandler;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 服务端 Ctrl+Z 执行器。
 *
 * <p>创造模式恢复世界快照；生存模式执行资源守恒的反向操作。
 * 每个成功位置都会显式返回给历史管理器，跳过的位置仍留在原条目中。</p>
 */
public final class HistoryExecutor {
    private static final int SILENT_REMOVE_FLAGS =
            Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SUPPRESS_DROPS;

    private HistoryExecutor() {
    }

    public static HistoryExecutionResult executeUndo(ServerPlayer player, HistoryEntry entry) {
        Set<BlockPos> completed = switch (entry.getOperation()) {
            case CREATIVE_BREAK -> restoreBrokenBlocks(player, entry.getBlocks(), true, -1);
            case SURVIVAL_BREAK -> restoreBrokenBlocks(
                    player, entry.getBlocks(), false, entry.getSourceSlot());
            case CREATIVE_PLACEMENT -> restoreCreativePlacement(player, entry.getBlocks());
            case SURVIVAL_PLACEMENT -> breakSurvivalPlacement(player, entry.getBlocks());
        };
        return new HistoryExecutionResult(completed.size(), completed);
    }

    /** Ctrl+Y 第一阶段只重做创造模式条目；生存条目不会产生任何世界或物品副作用。 */
    public static HistoryExecutionResult executeRedo(ServerPlayer player, HistoryEntry entry) {
        if (!entry.getOperation().creative()) {
            return new HistoryExecutionResult(0, Set.of());
        }
        Set<BlockPos> completed = applyCreativeAfterSnapshot(player, entry);
        return new HistoryExecutionResult(completed.size(), completed);
    }

    /** 恢复破坏前状态；生存模式必须先成功提取对应方块物品。 */
    private static Set<BlockPos> restoreBrokenBlocks(
            ServerPlayer player, List<HistoryBlockRecord> records, boolean creative, int sourceSlot) {
        ServerLevel level = player.serverLevel();
        Set<BlockPos> completed = new LinkedHashSet<>();
        for (HistoryBlockRecord record : records) {
            BlockPos pos = record.pos();
            if (!level.isLoaded(pos)) continue;
            if (!RtsClaimProtectionService.canPlaceBlock(player, pos)) continue;
            if (!level.getBlockState(pos).equals(record.afterState())) continue;
            if (!matchesCredential(level, pos, record, record.credentialAfter())) continue;

            List<ItemStack> consumed = List.of();
            BlockState restored = record.state();
            if (!creative) {
                consumed = consumeBlockItems(player, record.state(), sourceSlot);
                if (consumed.isEmpty()) continue;
                restored = survivalRestoreState(record.state(), consumed.getFirst());
            }
            if (!level.setBlock(pos, restored, Block.UPDATE_ALL | Block.UPDATE_CLIENTS)) {
                for (ItemStack stack : consumed) refundItem(player, stack, pos);
                continue;
            }
            if (creative) {
                restoreBlockEntity(level, pos, record.blockEntityData());
            } else {
                applyItemData(player, level, pos, consumed.getFirst());
            }
            restoreCredential(level, pos, record.credentialBefore());
            completed.add(pos);
        }
        if (!creative) refreshStorage(player);
        return completed;
    }

    /** 创造建造撤回：恢复建造前的空气/方块状态及完整方块实体 NBT。 */
    private static Set<BlockPos> restoreCreativePlacement(
            ServerPlayer player, List<HistoryBlockRecord> records) {
        ServerLevel level = player.serverLevel();
        Set<BlockPos> completed = new LinkedHashSet<>();
        for (HistoryBlockRecord record : records) {
            BlockPos pos = record.pos();
            if (!level.isLoaded(pos)) continue;
            if (!RtsClaimProtectionService.canBreakBlock(player, pos, net.minecraft.core.Direction.UP)) continue;
            if (!RtsClaimProtectionService.canPlaceBlock(player, pos)) continue;
            // 撤回建造沿用操作后 BlockState 校验；方块实体落地后可能自行规范化 NBT，
            // 不能因此让正常的箱子、机器等永久失去撤回能力。
            if (!level.getBlockState(pos).equals(record.afterState())) continue;
            if (!matchesCredential(level, pos, record, record.credentialAfter())) continue;
            BlockState current = level.getBlockState(pos);
            if (!current.equals(record.state())
                    && !level.setBlock(pos, record.state(), Block.UPDATE_ALL | Block.UPDATE_CLIENTS)) continue;
            restoreBlockEntity(level, pos, record.blockEntityData());
            restoreCredential(level, pos, record.credentialBefore());
            completed.add(pos);
        }
        return completed;
    }

    /**
     * 恢复创造操作的“操作后”快照。执行前必须仍匹配 Ctrl+Z 恢复出的“操作前”快照，
     * 避免玩家在撤回后手动改过方块实体内容时被 Ctrl+Y 静默覆盖。
     */
    private static Set<BlockPos> applyCreativeAfterSnapshot(
            ServerPlayer player, HistoryEntry entry) {
        ServerLevel level = player.serverLevel();
        Set<BlockPos> completed = new LinkedHashSet<>();
        for (HistoryBlockRecord record : entry.getBlocks()) {
            BlockPos pos = record.pos();
            if (!level.isLoaded(pos)) continue;
            if (!matchesSnapshot(level, pos, record.state(), record.blockEntityData())) continue;
            if (!matchesCredential(level, pos, record, record.credentialBefore())) continue;

            if (entry.getOperation() == HistoryOperation.CREATIVE_BREAK) {
                if (!RtsClaimProtectionService.canBreakBlock(
                        player, pos, net.minecraft.core.Direction.UP)) continue;
            } else {
                if (!record.state().isAir() && !RtsClaimProtectionService.canBreakBlock(
                        player, pos, net.minecraft.core.Direction.UP)) continue;
                if (!RtsClaimProtectionService.canPlaceBlock(player, pos)) continue;
            }

            BlockState current = level.getBlockState(pos);
            if (!current.equals(record.afterState())
                    && !level.setBlock(pos, record.afterState(), Block.UPDATE_ALL | Block.UPDATE_CLIENTS)) continue;
            restoreBlockEntity(level, pos, record.afterBlockEntityData());
            restoreCredential(level, pos, record.credentialAfter());
            completed.add(pos);
        }
        return completed;
    }

    /** NBT 为空表示该端没有方块实体快照；有快照时则要求完整一致。 */
    private static boolean matchesSnapshot(
            ServerLevel level, BlockPos pos, BlockState expectedState, CompoundTag expectedBlockEntityData) {
        if (!level.getBlockState(pos).equals(expectedState)) return false;
        if (expectedBlockEntityData == null) return true;
        BlockEntity blockEntity = level.getBlockEntity(pos);
        if (blockEntity == null) return false;
        CompoundTag current = blockEntity.saveWithFullMetadata(level.registryAccess());
        return expectedBlockEntityData.equals(current);
    }

    /**
     * 新历史只允许修改仍属于同一放置代次的方块，避免同 ID 方块被搬走/重新放入后
     * 被旧 Ctrl+Z 或 Ctrl+Y 误操作。旧载荷前后凭据都缺失时保留原有兼容语义。
     */
    private static boolean matchesCredential(
            ServerLevel level, BlockPos pos, HistoryBlockRecord record,
            PlacedBlockTrackerData.CredentialSnapshot expected) {
        if (record.credentialBefore() == null && record.credentialAfter() == null) {
            return true;
        }
        return Objects.equals(
                PlacedBlockTrackerData.get(level).captureSnapshot(pos), expected);
    }

    /** 生存建造撤回：只移除仍与本批结果完全一致的方块并返还材料。 */
    private static Set<BlockPos> breakSurvivalPlacement(
            ServerPlayer player, List<HistoryBlockRecord> records) {
        ServerLevel level = player.serverLevel();
        Set<BlockPos> completed = new LinkedHashSet<>();
        for (HistoryBlockRecord record : records) {
            BlockPos pos = record.pos();
            if (!level.isLoaded(pos)) continue;
            if (!RtsClaimProtectionService.canBreakBlock(player, pos, net.minecraft.core.Direction.UP)) continue;
            BlockState current = level.getBlockState(pos);
            if (!current.equals(record.afterState())) continue;
            if (!matchesCredential(level, pos, record, record.credentialAfter())) continue;
            // 必须在移除前结算：潜影盒内容、自定义名称等只存在于方块实体里。
            BlockPos otherHalf = otherHalf(level, pos, current);
            List<ItemStack> refunds = refundsFor(player, level, pos, current, otherHalf);
            BlockState otherState = otherHalf == null ? null : level.getBlockState(otherHalf);
            // 床、门等先静默移除另一半，否则它会因失去支撑再掉落一份物品。
            if (otherHalf != null) {
                level.setBlock(otherHalf, Blocks.AIR.defaultBlockState(), SILENT_REMOVE_FLAGS);
            }
            if (!level.setBlock(pos, Blocks.AIR.defaultBlockState(),
                    Block.UPDATE_ALL | Block.UPDATE_CLIENTS)) {
                if (otherHalf != null) level.setBlock(otherHalf, otherState, SILENT_REMOVE_FLAGS);
                continue;
            }
            if (otherHalf != null) {
                PlacedBlockTrackerData.get(level).clear(otherHalf);
                level.blockUpdated(otherHalf, otherState.getBlock());
            }
            restoreCredential(level, pos, record.credentialBefore());
            for (ItemStack refund : refunds) refundItem(player, refund, pos);
            completed.add(pos);
        }
        refreshStorage(player);
        return completed;
    }

    /**
     * 生存撤回放置时应返还的物品。优先采用精准采集掉落，使方块实体数据按原版规则带回；
     * 掉落表给不出方块自身时（蛋糕、藤蔓等）退回对应数量的普通物品，且不叠加其他掉落。
     */
    private static List<ItemStack> refundsFor(
            ServerPlayer player, ServerLevel level, BlockPos pos, BlockState state, BlockPos otherHalf) {
        Item item = state.getBlock().asItem();
        if (item == Items.AIR) return List.of();
        ItemStack tool = RtsPlacedRecoveryService.createInternalSilkTouchTool(level);
        List<ItemStack> drops = Block.getDrops(
                state, level, pos, level.getBlockEntity(pos), player, tool);
        if (containsItem(drops, item)) return drops;
        if (otherHalf != null) {
            // 床只有床头掉落、门只有下半掉落。
            drops = Block.getDrops(level.getBlockState(otherHalf), level, otherHalf,
                    level.getBlockEntity(otherHalf), player, tool);
            if (containsItem(drops, item)) return drops;
        }
        List<ItemStack> plain = new ArrayList<>();
        for (int i = 0; i < BlockStateItemCount.of(state); i++) plain.add(new ItemStack(item));
        return plain;
    }

    private static boolean containsItem(List<ItemStack> stacks, Item item) {
        for (ItemStack stack : stacks) if (stack.is(item)) return true;
        return false;
    }

    /** 双格方块（床、门、高草丛等）的另一半；不是双格方块或另一半不匹配时返回 null。 */
    private static BlockPos otherHalf(ServerLevel level, BlockPos pos, BlockState state) {
        BlockPos other;
        if (state.getBlock() instanceof BedBlock) {
            other = pos.relative(BedBlock.getConnectedDirection(state));
            BlockState otherState = level.isLoaded(other) ? level.getBlockState(other) : null;
            return otherState != null && otherState.is(state.getBlock())
                    && otherState.getValue(BedBlock.PART) != state.getValue(BedBlock.PART) ? other : null;
        }
        if (!state.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)) return null;
        DoubleBlockHalf half = state.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF);
        other = half == DoubleBlockHalf.LOWER ? pos.above() : pos.below();
        BlockState otherState = level.getBlockState(other);
        return otherState.is(state.getBlock())
                && otherState.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) != half ? other : null;
    }

    /**
     * 生存撤回破坏时实际放回的状态。作物成熟度、浆果、蜂蜜和堆肥产物已在破坏时掉落过，
     * 只能从初始阶段恢复；物品自身携带的方块状态（例如精准采集的蜂箱）再按原版规则叠加。
     */
    private static BlockState survivalRestoreState(BlockState recorded, ItemStack consumed) {
        BlockState state = recorded;
        BlockState initial = recorded.getBlock().defaultBlockState();
        for (Property<?> property : recorded.getProperties()) {
            if (property.getName().equals("age")
                    || property == BlockStateProperties.BERRIES
                    || property == BlockStateProperties.LEVEL_HONEY
                    || property == BlockStateProperties.LEVEL_COMPOSTER) {
                state = copyProperty(initial, state, property);
            }
        }
        return consumed.getOrDefault(DataComponents.BLOCK_STATE, BlockItemStateProperties.EMPTY).apply(state);
    }

    private static <T extends Comparable<T>> BlockState copyProperty(
            BlockState from, BlockState to, Property<T> property) {
        return to.setValue(property, from.getValue(property));
    }

    /** 把被消耗物品自身的数据写回方块实体；内容来自真实物品，不会凭空产生。 */
    private static void applyItemData(
            ServerPlayer player, ServerLevel level, BlockPos pos, ItemStack stack) {
        BlockItem.updateCustomBlockEntityTag(level, player, pos, stack);
        BlockEntity blockEntity = level.getBlockEntity(pos);
        if (blockEntity == null) return;
        blockEntity.applyComponentsFromItemStack(stack);
        blockEntity.setChanged();
    }

    /** 按方块状态实际价值扣足物品；数量不够时全部退回并返回空列表。 */
    private static List<ItemStack> consumeBlockItems(
            ServerPlayer player, BlockState state, int sourceSlot) {
        int required = BlockStateItemCount.of(state);
        List<ItemStack> consumed = new ArrayList<>(required);
        while (consumed.size() < required) {
            ItemStack stack = consumeBlockItem(player, state, sourceSlot);
            if (stack.isEmpty()) {
                for (ItemStack taken : consumed) refundItem(player, taken, player.blockPosition());
                return List.of();
            }
            consumed.add(stack);
        }
        return consumed;
    }

    /** 资源来源严格限定为 linked storage 和原操作记录的快捷栏槽位。 */
    private static ItemStack consumeBlockItem(
            ServerPlayer player, BlockState state, int sourceSlot) {
        ItemStack required = new ItemStack(state.getBlock().asItem());
        if (required.isEmpty()) return ItemStack.EMPTY;

        RtsStorageSession session = ServiceRegistry.getInstance().session().getIfPresent(player);
        if (session != null) {
            List<IItemHandler> handlers = linkedItemHandlers(player, session);
            ItemStack extracted = RtsPlacementExtractor.extractSelectedFromLinkedCached(
                    player, handlers, required.getItem(), ItemStack.EMPTY);
            if (!extracted.isEmpty()) return extracted;
        }

        if (sourceSlot < 0 || sourceSlot > 8) return ItemStack.EMPTY;
        Inventory inventory = player.getInventory();
        ItemStack source = inventory.getItem(sourceSlot);
        if (source.isEmpty() || !source.is(required.getItem())) return ItemStack.EMPTY;
        ItemStack extracted = source.copy();
        extracted.setCount(1);
        source.shrink(1);
        inventory.setItem(sourceSlot, source.isEmpty() ? ItemStack.EMPTY : source);
        inventory.setChanged();
        return extracted;
    }

    /** 真实提取栈的明确回退：linked storage → 玩家背包 → 原地掉落。 */
    private static void refundItem(ServerPlayer player, ItemStack stack, BlockPos pos) {
        if (stack == null || stack.isEmpty()) return;
        RtsStorageSession session = ServiceRegistry.getInstance().session().getIfPresent(player);
        if (session != null) {
            List<IItemHandler> handlers = linkedItemHandlers(player, session);
            if (!handlers.isEmpty()) {
                RtsTransferInserter.refundToLinked(handlers, player, stack);
                return;
            }
        }
        if (!player.addItem(stack)) Block.popResource(player.serverLevel(), pos, stack);
    }

    private static List<IItemHandler> linkedItemHandlers(
            ServerPlayer player, RtsStorageSession session) {
        List<LinkedHandler> linked = RtsLinkedStorageResolver.resolveLinkedHandlers(player, session);
        return RtsLinkedStorageResolver.itemHandlersForInsert(linked);
    }

    private static void restoreBlockEntity(
            ServerLevel level, BlockPos pos, CompoundTag blockEntityData) {
        if (blockEntityData == null) return;
        BlockEntity blockEntity = level.getBlockEntity(pos);
        if (blockEntity == null) return;
        blockEntity.loadWithComponents(blockEntityData, level.registryAccess());
        blockEntity.setChanged();
    }

    /** 历史事务只在世界写入成功后恢复原快照；不会用当前操作者 UUID 重新认领。 */
    private static void restoreCredential(
            ServerLevel level, BlockPos pos,
            PlacedBlockTrackerData.CredentialSnapshot snapshot) {
        PlacedBlockTrackerData.get(level).restoreSnapshot(pos, snapshot);
    }

    private static void refreshStorage(ServerPlayer player) {
        RtsStorageSession session = ServiceRegistry.getInstance().session().getIfPresent(player);
        if (session != null) ServiceRegistry.getInstance().serviceOp().afterModification(player, session);
    }
}
