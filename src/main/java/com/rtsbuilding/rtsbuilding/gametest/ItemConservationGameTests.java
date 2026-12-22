package com.rtsbuilding.rtsbuilding.gametest;

import com.rtsbuilding.rtsbuilding.RtsbuildingMod;
import com.rtsbuilding.rtsbuilding.common.blueprint.material.BlueprintMaterialResolver;
import com.rtsbuilding.rtsbuilding.common.blueprint.sanitize.BlueprintBlockEntitySanitizer;
import com.rtsbuilding.rtsbuilding.server.history.ServerHistoryManager;
import com.rtsbuilding.rtsbuilding.server.history.HistoryBlockRecord;
import com.rtsbuilding.rtsbuilding.server.service.ServiceRegistry;
import com.rtsbuilding.rtsbuilding.server.service.placement.BlockPlacer;
import com.rtsbuilding.rtsbuilding.server.service.placement.RtsPlacementBatch;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ShulkerBoxMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * 物品守恒回归测试：撤销、远程菜单、蓝图、快速建造和覆盖恢复都不得凭空产生或销毁物品，
 * 也不得让生存玩家绕过原版的破坏限制。
 */
@GameTestHolder(RtsbuildingMod.MODID)
@PrefixGameTestTemplate(false)
public final class ItemConservationGameTests {
    private static final String EMPTY_TEMPLATE = "gametest/empty";
    private ItemConservationGameTests() {}

    private static int count(ServerPlayer p, net.minecraft.world.item.Item item) {
        int n = 0;
        for (int i = 0; i < p.getInventory().getContainerSize(); i++) {
            ItemStack s = p.getInventory().getItem(i);
            if (s.is(item)) n += s.getCount();
        }
        return n;
    }

    private static void undoBreak(GameTestHelper h, BlockState state, ItemStack gained, String name) {
        ServerPlayer p = RtsServerGameTests.startRtsPlayer(h, GameType.SURVIVAL);
        BlockPos pos = h.absolutePos(new BlockPos(4, 2, 4));
        h.getLevel().setBlockAndUpdate(pos.below(), Blocks.FARMLAND.defaultBlockState());
        h.getLevel().setBlockAndUpdate(pos, state);
        HistoryBlockRecord rec = ServerHistoryManager.captureBlock(h.getLevel(), pos, false);
        h.getLevel().setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
        p.getInventory().clearContent();
        p.getInventory().setItem(0, gained.copy());
        ServerHistoryManager.recordBreakWithRecords(p, List.of(rec), Direction.UP, 0, false);
        ServerHistoryManager.executeUndo(p);
        boolean restored = h.getLevel().getBlockState(pos).equals(state);
        int left = count(p, gained.getItem());
        RtsServerGameTests.stopPlayers(p);
        h.assertTrue(!(restored && left > 0), name + ": 撤销后方块完整恢复，但仍剩余 " + left + " 个物品");
        h.succeed();
    }

    @GameTest(template = EMPTY_TEMPLATE)
    public static void undoDoubleSlab(GameTestHelper h) {
        undoBreak(h, Blocks.OAK_SLAB.defaultBlockState().setValue(BlockStateProperties.SLAB_TYPE, SlabType.DOUBLE),
                new ItemStack(Items.OAK_SLAB, 2), "undoDoubleSlab");
    }

    @GameTest(template = EMPTY_TEMPLATE)
    public static void undoCandles(GameTestHelper h) {
        undoBreak(h, Blocks.CANDLE.defaultBlockState().setValue(BlockStateProperties.CANDLES, 4),
                new ItemStack(Items.CANDLE, 4), "undoCandles");
    }

    @GameTest(template = EMPTY_TEMPLATE)
    public static void undoMatureWheat(GameTestHelper h) {
        ServerPlayer p = RtsServerGameTests.startRtsPlayer(h, GameType.SURVIVAL);
        BlockPos pos = h.absolutePos(new BlockPos(4, 2, 4));
        BlockState ripe = ((CropBlock) Blocks.WHEAT).getStateForAge(7);
        h.getLevel().setBlock(pos.below(), Blocks.FARMLAND.defaultBlockState(), 2);
        h.getLevel().setBlock(pos, ripe, 2);
        HistoryBlockRecord rec = ServerHistoryManager.captureBlock(h.getLevel(), pos, false);
        h.getLevel().setBlock(pos, Blocks.AIR.defaultBlockState(), 2);
        p.getInventory().clearContent();
        p.getInventory().setItem(0, new ItemStack(Items.WHEAT_SEEDS, 1));
        ServerHistoryManager.recordBreakWithRecords(p, List.of(rec), Direction.UP, 0, false);
        ServerHistoryManager.executeUndo(p);
        boolean ripeAgain = h.getLevel().getBlockState(pos).equals(ripe);
        RtsServerGameTests.stopPlayers(p);
        h.assertTrue(!ripeAgain, "1 粒种子撤销出了成熟小麦");
        h.succeed();
    }

    @GameTest(template = EMPTY_TEMPLATE)
    public static void undoPlacedShulkerKeepsContents(GameTestHelper h) {
        ServerPlayer p = RtsServerGameTests.startRtsPlayer(h, GameType.SURVIVAL);
        BlockPos pos = h.absolutePos(new BlockPos(4, 2, 4));
        ItemStack box = new ItemStack(Items.SHULKER_BOX);
        box.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(List.of(new ItemStack(Items.DIAMOND, 7))));
        p.getInventory().clearContent();
        HistoryBlockRecord before = ServerHistoryManager.capturePlacementBefore(h.getLevel(), pos, false);
        BlockState st = Blocks.SHULKER_BOX.defaultBlockState();
        BlockPlacer.setBlock(h.getLevel(), pos, st);
        BlockPlacer.applyQuickBuildBlockEntity(h.getLevel(), pos, box, st, p);
        int inWorld = ((Container) h.getLevel().getBlockEntity(pos)).countItem(Items.DIAMOND);
        ServerHistoryManager.recordPlacement(p, List.of(pos), Direction.UP);
        ServerHistoryManager.executeUndo(p);
        boolean removed = h.getLevel().getBlockState(pos).isAir();
        int boxes = count(p, Items.SHULKER_BOX);
        int diamonds = 0;
        for (ItemStack s : p.getInventory().items) {
            ItemContainerContents c = s.get(DataComponents.CONTAINER);
            if (c != null) for (ItemStack i : c.nonEmptyItems()) if (i.is(Items.DIAMOND)) diamonds += i.getCount();
        }
        diamonds += count(p, Items.DIAMOND);
        for (ItemEntity e : h.getLevel().getEntitiesOfClass(ItemEntity.class, new AABB(pos).inflate(4))) {
            if (e.getItem().is(Items.DIAMOND)) diamonds += e.getItem().getCount();
            ItemContainerContents c = e.getItem().get(DataComponents.CONTAINER);
            if (c != null) for (ItemStack i : c.nonEmptyItems()) if (i.is(Items.DIAMOND)) diamonds += i.getCount();
        }
        RtsServerGameTests.stopPlayers(p);
        h.assertTrue(!removed || diamonds == 7, "撤销放置后潜影盒内容丢失，剩余钻石 " + diamonds + "/7");
        h.succeed();
    }

    @GameTest(template = EMPTY_TEMPLATE)
    public static void blueprintPotItemIsStripped(GameTestHelper h) {
        BlockPos pos = h.absolutePos(new BlockPos(4, 2, 4));
        CompoundTag item = new CompoundTag();
        item.putString("id", "minecraft:elytra");
        CompoundTag tag = new CompoundTag();
        tag.putString("id", "minecraft:decorated_pot");
        tag.put("item", item);
        BlockPlacer.setBlock(h.getLevel(), pos, Blocks.DECORATED_POT.defaultBlockState());
        BlockPlacer.applyBlueprintBlockEntity(h.getLevel(), pos,
                BlueprintBlockEntitySanitizer.sanitizeForSurvivalPlacement(tag));
        int got = ((Container) h.getLevel().getBlockEntity(pos)).countItem(Items.ELYTRA);

        BlockPos pos2 = h.absolutePos(new BlockPos(2, 2, 2));
        CompoundTag rec = new CompoundTag();
        rec.putString("id", "minecraft:music_disc_pigstep");
        CompoundTag tag2 = new CompoundTag();
        tag2.putString("id", "minecraft:jukebox");
        tag2.put("RecordItem", rec);
        BlockPlacer.setBlock(h.getLevel(), pos2, Blocks.JUKEBOX.defaultBlockState());
        BlockPlacer.applyBlueprintBlockEntity(h.getLevel(), pos2,
                BlueprintBlockEntitySanitizer.sanitizeForSurvivalPlacement(tag2));
        int got2 = ((Container) h.getLevel().getBlockEntity(pos2)).countItem(Items.MUSIC_DISC_PIGSTEP);
        h.assertTrue(got == 0 && got2 == 0, "生存净化后仍带出物品: elytra=" + got + ", disc=" + got2);
        h.succeed();
    }

    @GameTest(template = EMPTY_TEMPLATE)
    public static void blueprintStackedStateCost(GameTestHelper h) {
        BlockState dbl = Blocks.OAK_SLAB.defaultBlockState().setValue(BlockStateProperties.SLAB_TYPE, SlabType.DOUBLE);
        BlockState snow = Blocks.SNOW.defaultBlockState().setValue(BlockStateProperties.LAYERS, 8);
        BlockState candle = Blocks.CANDLE.defaultBlockState().setValue(BlockStateProperties.CANDLES, 4);
        int a = BlueprintMaterialResolver.materialItemIds(dbl).size();
        int b = BlueprintMaterialResolver.materialItemIds(snow).size();
        int c = BlueprintMaterialResolver.materialItemIds(candle).size();
        h.assertTrue(a == 2 && b == 8 && c == 4,
                "叠放状态扣料错误：双层台阶 " + a + "，8 层雪 " + b + "，4 根蜡烛 " + c);
        h.succeed();
    }

    @GameTest(template = EMPTY_TEMPLATE)
    public static void survivalOverwriteBedrock(GameTestHelper h) throws Exception {
        ServerPlayer p = RtsServerGameTests.startRtsPlayer(h, GameType.SURVIVAL);
        BlockPos pos = h.absolutePos(new BlockPos(4, 2, 4));
        h.getLevel().setBlockAndUpdate(pos, Blocks.BEDROCK.defaultBlockState());
        var m = RtsPlacementBatch.class.getDeclaredMethod("prepareOverwriteConflict",
                ServerPlayer.class, BlockPos.class, BlockState.class, List.class);
        m.setAccessible(true);
        Object r = m.invoke(null, p, pos, Blocks.BEDROCK.defaultBlockState(), new ArrayList<BlockPos>());
        boolean gone = h.getLevel().getBlockState(pos).isAir();
        RtsServerGameTests.stopPlayers(p);
        h.assertTrue(!gone, "生存玩家通过覆盖恢复策略破坏了基岩");
        h.succeed();
    }

    @GameTest(template = EMPTY_TEMPLATE, timeoutTicks = 80)
    public static void remoteShulkerMenuClosesWhenBroken(GameTestHelper h) {
        ServerPlayer p = RtsServerGameTests.startRtsPlayer(h, GameType.SURVIVAL);
        BlockPos pos = h.absolutePos(new BlockPos(6, 1, 3));
        h.getLevel().setBlockAndUpdate(pos, Blocks.SHULKER_BOX.defaultBlockState());
        ((Container) h.getLevel().getBlockEntity(pos)).setItem(0, new ItemStack(Items.DIAMOND, 7));
        p.getInventory().clearContent();
        Vec3 hit = Vec3.atCenterOf(pos);
        Vec3 o = p.getEyePosition();
        Vec3 d = hit.subtract(o).normalize();
        ServiceRegistry.getInstance().placement().placeSelected(p, pos, Direction.UP, hit.x, hit.y, hit.z,
                (byte) 0, "", false, false, "", ItemStack.EMPTY, o.x, o.y, o.z, d.x, d.y, d.z, false, true);
        h.assertTrue(p.containerMenu instanceof ShulkerBoxMenu, "前置：应远程打开潜影盒，实际 " + p.containerMenu.getClass());
        var menu = p.containerMenu;
        // 另一名玩家正常敲掉它：掉落物带内容
        ServerPlayer other = RtsServerGameTests.startRtsPlayer(h, GameType.SURVIVAL);
        other.gameMode.destroyBlock(pos);
        h.runAfterDelay(10, () -> {
            boolean stillOpen = p.containerMenu == menu;
            int dropped = 0;
            for (ItemEntity e : h.getLevel().getEntitiesOfClass(ItemEntity.class, new AABB(pos).inflate(12))) {
                ItemContainerContents c = e.getItem().get(DataComponents.CONTAINER);
                if (c != null) for (ItemStack i : c.nonEmptyItems()) if (i.is(Items.DIAMOND)) dropped += i.getCount();
            }
            for (ServerPlayer q : List.of(p, other)) for (ItemStack s : q.getInventory().items) {
                ItemContainerContents c = s.get(DataComponents.CONTAINER);
                if (c != null) for (ItemStack i : c.nonEmptyItems()) if (i.is(Items.DIAMOND)) dropped += i.getCount();
            }
            if (stillOpen) menu.quickMoveStack(p, 0);
            int taken = count(p, Items.DIAMOND);
            RtsServerGameTests.stopPlayers(p); RtsServerGameTests.stopPlayers(other);
            h.assertTrue(dropped + taken <= 7, "钻石从 7 变成 " + (dropped + taken));
            h.succeed();
        });
    }

    /** 数量不足时必须整格放弃并全部退回，不能先扣掉一部分。 */
    @GameTest(template = EMPTY_TEMPLATE)
    public static void undoDoubleSlabWithOneSlabDoesNothing(GameTestHelper h) {
        ServerPlayer p = RtsServerGameTests.startRtsPlayer(h, GameType.SURVIVAL);
        BlockPos pos = h.absolutePos(new BlockPos(4, 2, 4));
        BlockState state = Blocks.OAK_SLAB.defaultBlockState()
                .setValue(BlockStateProperties.SLAB_TYPE, SlabType.DOUBLE);
        h.getLevel().setBlockAndUpdate(pos, state);
        HistoryBlockRecord rec = ServerHistoryManager.captureBlock(h.getLevel(), pos, false);
        h.getLevel().setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
        p.getInventory().clearContent();
        p.getInventory().setItem(0, new ItemStack(Items.OAK_SLAB));
        ServerHistoryManager.recordBreakWithRecords(p, List.of(rec), Direction.UP, 0, false);
        ServerHistoryManager.executeUndo(p);
        boolean air = h.getLevel().getBlockState(pos).isAir();
        int left = count(p, Items.OAK_SLAB);
        RtsServerGameTests.stopPlayers(p);
        h.assertTrue(air && left == 1, "材料不足时应保持原样：air=" + air + ", left=" + left);
        h.succeed();
    }

    /** 撤销破坏会消耗装有物品的潜影盒，内容必须随盒子回到世界。 */
    @GameTest(template = EMPTY_TEMPLATE)
    public static void undoBrokenShulkerRestoresConsumedContents(GameTestHelper h) {
        ServerPlayer p = RtsServerGameTests.startRtsPlayer(h, GameType.SURVIVAL);
        BlockPos pos = h.absolutePos(new BlockPos(4, 2, 4));
        h.getLevel().setBlockAndUpdate(pos, Blocks.SHULKER_BOX.defaultBlockState());
        HistoryBlockRecord rec = ServerHistoryManager.captureBlock(h.getLevel(), pos, false);
        h.getLevel().setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
        ItemStack box = new ItemStack(Items.SHULKER_BOX);
        box.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(List.of(new ItemStack(Items.DIAMOND, 7))));
        p.getInventory().clearContent();
        p.getInventory().setItem(0, box);
        ServerHistoryManager.recordBreakWithRecords(p, List.of(rec), Direction.UP, 0, false);
        ServerHistoryManager.executeUndo(p);
        int inWorld = h.getLevel().getBlockEntity(pos) instanceof Container c ? c.countItem(Items.DIAMOND) : -1;
        int boxes = count(p, Items.SHULKER_BOX);
        RtsServerGameTests.stopPlayers(p);
        h.assertTrue(inWorld == 7 && boxes == 0, "潜影盒内容应随撤销恢复：inWorld=" + inWorld + ", boxes=" + boxes);
        h.succeed();
    }

    @GameTest(template = EMPTY_TEMPLATE)
    public static void undoPlacedBedRefundsExactlyOne(GameTestHelper h) {
        undoTwoBlockPlacement(h, Blocks.RED_BED.defaultBlockState(), Items.RED_BED, false);
    }

    @GameTest(template = EMPTY_TEMPLATE)
    public static void undoPlacedDoorRefundsExactlyOne(GameTestHelper h) {
        undoTwoBlockPlacement(h, Blocks.OAK_DOOR.defaultBlockState(), Items.OAK_DOOR, false);
    }

    /** 历史记录可能落在上半部分，此时同样只能返还一扇门。 */
    @GameTest(template = EMPTY_TEMPLATE)
    public static void undoPlacedDoorFromUpperHalfRefundsExactlyOne(GameTestHelper h) {
        undoTwoBlockPlacement(h, Blocks.OAK_DOOR.defaultBlockState(), Items.OAK_DOOR, true);
    }

    private static void undoTwoBlockPlacement(
            GameTestHelper h, BlockState state, net.minecraft.world.item.Item item, boolean recordOtherHalf) {
        ServerPlayer p = RtsServerGameTests.startRtsPlayer(h, GameType.SURVIVAL);
        BlockPos pos = h.absolutePos(new BlockPos(4, 2, 4));
        h.getLevel().setBlockAndUpdate(pos.below(), Blocks.STONE.defaultBlockState());
        h.getLevel().setBlockAndUpdate(pos, state);
        state.getBlock().setPlacedBy(h.getLevel(), pos, state, p, new ItemStack(item));
        p.getInventory().clearContent();
        BlockPos recorded = recordOtherHalf ? pos.above() : pos;
        ServerHistoryManager.recordPlacement(p, List.of(recorded), Direction.UP);
        ServerHistoryManager.executeUndo(p);
        int total = count(p, item);
        for (ItemEntity e : h.getLevel().getEntitiesOfClass(ItemEntity.class, new AABB(pos).inflate(4))) {
            if (e.getItem().is(item)) total += e.getItem().getCount();
        }
        boolean gone = h.getLevel().getBlockState(pos).isAir()
                && h.getLevel().getBlockStates(new AABB(pos).inflate(1.0D)).noneMatch(s -> s.is(state.getBlock()));
        RtsServerGameTests.stopPlayers(p);
        h.assertTrue(gone && total == 1, "双格方块撤销应恰好返还 1 个：gone=" + gone + ", total=" + total);
        h.succeed();
    }

    /** 大箱子的另一半被敲掉时，菜单同样指向失效的方块实体。 */
    @GameTest(template = EMPTY_TEMPLATE, timeoutTicks = 80)
    public static void remoteDoubleChestMenuClosesWhenOtherHalfBroken(GameTestHelper h) {
        ServerPlayer p = RtsServerGameTests.startRtsPlayer(h, GameType.SURVIVAL);
        BlockPos left = h.absolutePos(new BlockPos(6, 1, 3));
        BlockState chest = Blocks.CHEST.defaultBlockState();
        BlockState leftState = chest.setValue(BlockStateProperties.CHEST_TYPE, ChestType.LEFT);
        BlockPos right = left.relative(ChestBlock.getConnectedDirection(leftState));
        h.getLevel().setBlock(left, leftState, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
        h.getLevel().setBlock(right, chest.setValue(BlockStateProperties.CHEST_TYPE, ChestType.RIGHT),
                Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
        openRemotely(p, left);
        var menu = p.containerMenu;
        h.assertTrue(menu instanceof ChestMenu chestMenu && chestMenu.getRowCount() == 6, "前置：应远程打开大箱子");
        h.runAfterDelay(5, () -> {
            h.assertTrue(p.containerMenu == menu, "箱子完好时远程菜单应保持打开");
            h.getLevel().destroyBlock(right, true);
            h.assertTrue(!menu.stillValid(p), "另一半消失后点击校验必须立即失败");
        });
        h.runAfterDelay(10, () -> {
            boolean closed = p.containerMenu == p.inventoryMenu;
            RtsServerGameTests.stopPlayers(p);
            h.assertTrue(closed, "大箱子另一半被破坏后远程菜单应关闭");
            h.succeed();
        });
    }

    private static void openRemotely(ServerPlayer p, BlockPos pos) {
        Vec3 hit = Vec3.atCenterOf(pos);
        Vec3 o = p.getEyePosition();
        Vec3 d = hit.subtract(o).normalize();
        ServiceRegistry.getInstance().placement().placeSelected(p, pos, Direction.UP, hit.x, hit.y, hit.z,
                (byte) 0, "", false, false, "", ItemStack.EMPTY, o.x, o.y, o.z, d.x, d.y, d.z, false, true);
    }

    /** 组件里的战利品表、陶片等同样是物品来源，净化后不得残留。 */
    @GameTest(template = EMPTY_TEMPLATE)
    public static void blueprintIndirectItemSourcesAreStripped(GameTestHelper h) {
        CompoundTag loot = new CompoundTag();
        loot.putString("loot_table", "minecraft:chests/end_city_treasure");
        CompoundTag components = new CompoundTag();
        components.put("minecraft:container_loot", loot);
        CompoundTag tag = new CompoundTag();
        tag.putString("id", "minecraft:shulker_box");
        tag.putString("CustomName", "\"Cache\"");
        tag.put("components", components);
        tag.put("sherds", new net.minecraft.nbt.ListTag());
        tag.put("bees", new net.minecraft.nbt.ListTag());
        CompoundTag clean = BlueprintBlockEntitySanitizer.sanitizeForSurvivalPlacement(tag);
        h.assertTrue(!clean.contains("components") && !clean.contains("sherds") && !clean.contains("bees"),
                "生存净化后仍残留间接物品来源：" + clean);
        h.assertTrue("minecraft:shulker_box".equals(clean.getString("id")) && clean.contains("CustomName"),
                "净化不应误删方块实体自身的 id 和名称：" + clean);
        h.succeed();
    }

    /** 以已有半砖为模板格时，批量放置不得让每格 1 个物品变成双层台阶。 */
    @GameTest(template = EMPTY_TEMPLATE, timeoutTicks = 120)
    public static void quickBuildFromExistingSlabPlacesSingleSlabs(GameTestHelper h) {
        BlockPos template = new BlockPos(2, 2, 2);
        List<BlockPos> targets = List.of(template, template.east(), template.east(2));
        for (BlockPos rel : targets) h.setBlock(rel.below(), Blocks.STONE);
        h.setBlock(template, Blocks.OAK_SLAB);
        ServerPlayer p = RtsServerGameTests.startRtsPlayer(h, GameType.SURVIVAL);
        p.getInventory().clearContent();
        p.getInventory().setItem(0, new ItemStack(Items.OAK_SLAB, 5));
        Vec3 o = p.getEyePosition();
        Vec3 d = Vec3.atCenterOf(h.absolutePos(template)).subtract(o).normalize();
        ServiceRegistry.getInstance().placement().enqueuePlaceBatch(
                p, targets.stream().map(h::absolutePos).toList(), Direction.UP, 0.5D, 1.0D, 0.5D,
                (byte) 0, "", false, false, "minecraft:oak_slab", new ItemStack(Items.OAK_SLAB),
                o.x, o.y, o.z, d.x, d.y, d.z);
        h.succeedWhen(() -> {
            for (BlockPos rel : targets.subList(1, 3)) {
                h.assertBlockPresent(Blocks.OAK_SLAB, rel);
                h.assertBlockProperty(rel, BlockStateProperties.SLAB_TYPE, SlabType.BOTTOM);
            }
            h.assertTrue(count(p, Items.OAK_SLAB) == 3, "两格应恰好消耗 2 个台阶，剩余 " + count(p, Items.OAK_SLAB));
            RtsServerGameTests.stopPlayers(p);
        });
    }

    /** 覆盖恢复必须触发 BreakEvent 并尊重取消；未被取消时普通方块仍可覆盖。 */
    @GameTest(template = EMPTY_TEMPLATE)
    public static void survivalOverwriteRespectsBreakEvent(GameTestHelper h) throws Exception {
        ServerPlayer p = RtsServerGameTests.startRtsPlayer(h, GameType.SURVIVAL);
        BlockPos guarded = h.absolutePos(new BlockPos(4, 2, 4));
        BlockPos free = h.absolutePos(new BlockPos(5, 2, 4));
        BlockState dirt = Blocks.DIRT.defaultBlockState();
        h.getLevel().setBlockAndUpdate(guarded, dirt);
        h.getLevel().setBlockAndUpdate(free, dirt);
        Consumer<BlockEvent.BreakEvent> guard = event -> {
            if (event.getPos().equals(guarded)) event.setCanceled(true);
        };
        NeoForge.EVENT_BUS.addListener(EventPriority.NORMAL, false, BlockEvent.BreakEvent.class, guard);
        boolean guardedResult;
        boolean freeResult;
        try {
            var m = RtsPlacementBatch.class.getDeclaredMethod("prepareOverwriteConflict",
                    ServerPlayer.class, BlockPos.class, BlockState.class, List.class);
            m.setAccessible(true);
            guardedResult = (boolean) m.invoke(null, p, guarded, dirt, new ArrayList<BlockPos>());
            freeResult = (boolean) m.invoke(null, p, free, dirt, new ArrayList<BlockPos>());
        } finally {
            NeoForge.EVENT_BUS.unregister(guard);
            RtsServerGameTests.stopPlayers(p);
        }
        h.assertTrue(!guardedResult && h.getLevel().getBlockState(guarded).is(Blocks.DIRT),
                "BreakEvent 被取消时不得覆盖方块");
        h.assertTrue(freeResult && h.getLevel().getBlockState(free).isAir(), "普通方块仍应允许覆盖");
        h.succeed();
    }
}
