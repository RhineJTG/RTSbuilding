package com.rtsbuilding.rtsbuilding.client.screen.blueprint;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class BlueprintMaterialAvailabilityTest {
    @Test
    void inventoryAlreadyInsideTheStorageSnapshotIsNotCountedTwice() {
        // 仓库 100 + 背包 64，快照给出 164；需要 200 时应缺 36，而不是被重复计算成不缺。
        assertEquals(164L, BlueprintMaterialInspector.combineAvailable(164L, 64L));
    }

    @Test
    void localInventoryCoversForAMissingSnapshot() {
        assertEquals(64L, BlueprintMaterialInspector.combineAvailable(0L, 64L));
        assertEquals(0L, BlueprintMaterialInspector.combineAvailable(-1L, 0L));
    }
}
