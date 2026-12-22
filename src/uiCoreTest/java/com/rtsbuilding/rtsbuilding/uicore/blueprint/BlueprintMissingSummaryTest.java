package com.rtsbuilding.rtsbuilding.uicore.blueprint;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class BlueprintMissingSummaryTest {
    @Test
    void keepsOnlyShortagesAndListsTheLargestFirst() {
        BlueprintMissingSummary summary = BlueprintMissingSummary.of(Arrays.asList(
                new BlueprintMissingSummary.Entry("minecraft:glass", "Glass", 12),
                new BlueprintMissingSummary.Entry("minecraft:stone", "Stone", 0),
                new BlueprintMissingSummary.Entry("minecraft:oak_planks", "Oak Planks", 128),
                new BlueprintMissingSummary.Entry("", "create:framed_glass", 12)));

        assertEquals(3, summary.types());
        assertEquals(152L, summary.total);
        assertEquals("Oak Planks", summary.entries.get(0).label);
        assertEquals("Glass", summary.entries.get(1).label);
        assertEquals("create:framed_glass", summary.entries.get(2).label);
    }

    @Test
    void nothingMissingIsTheEmptySummary() {
        BlueprintMissingSummary summary = BlueprintMissingSummary.of(Collections.singletonList(
                new BlueprintMissingSummary.Entry("minecraft:stone", "Stone", 0)));

        assertSame(BlueprintMissingSummary.EMPTY, summary);
        assertTrue(summary.isEmpty());
    }
}
