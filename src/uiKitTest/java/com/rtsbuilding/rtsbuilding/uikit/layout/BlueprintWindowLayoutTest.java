package com.rtsbuilding.rtsbuilding.uikit.layout;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BlueprintWindowLayoutTest {
    @Test
    void placementGeometryMatchesProductionWindowRows() {
        BlueprintWindowLayout.Geometry layout = BlueprintWindowLayout.geometry(false, 10, 20, 224, 292);
        assertEquals(22, layout.x);
        assertEquals(28, layout.y);
        assertEquals(200, layout.width);
        assertEquals(284, layout.footerY);
        assertEquals(260, layout.actionY);
        assertEquals(218, layout.statusY);
    }

    @Test
    void captureUsesSingleFooterRowAndSameStatusGap() {
        BlueprintWindowLayout.Geometry layout = BlueprintWindowLayout.geometry(true, 10, 20, 300, 140);
        assertEquals(132, layout.footerY);
        assertEquals(90, layout.statusY);
    }

    @Test
    void nameDialogDrawAndHitRectanglesShareOneGeometry() {
        BlueprintWindowLayout.NameDialogGeometry layout =
                BlueprintWindowLayout.nameDialog(101, 55, 398, 125);
        assertEquals(111, layout.inputX);
        assertEquals(378, layout.inputW);
        assertEquals(431, layout.cancelX);
        assertEquals(355, layout.confirmX);
        assertEquals(156, layout.buttonY);
        assertEquals(128, layout.inputY);
    }

    @Test
    void materialViewportAndColumnsStayBounded() {
        BlueprintWindowLayout.MaterialDialogGeometry narrow =
                BlueprintWindowLayout.materialDialog(1, 20, 280, 120);
        assertEquals(300, narrow.width);
        assertEquals(150, narrow.height);
        assertEquals(280, narrow.listW);
        assertEquals(104, narrow.listH);
        assertEquals(1, narrow.columns());

        BlueprintWindowLayout.MaterialDialogGeometry wide =
                BlueprintWindowLayout.materialDialog(1, 20, 540, 319);
        assertEquals(520, wide.listW);
        assertEquals(273, wide.listH);
        assertEquals(2, wide.columns());
    }

    @Test
    void missingSectionTakesNoSpaceWhenNothingIsMissing() {
        assertEquals(0, BlueprintWindowLayout.missingSection(0, 500).height);
    }

    @Test
    void missingSectionListsEverythingThatFitsAndSummarisesTheRest() {
        BlueprintWindowLayout.MissingSection all = BlueprintWindowLayout.missingSection(6, 500);
        assertEquals(6, all.rows);
        assertEquals(false, all.showMore);
        assertEquals(130, all.height);

        BlueprintWindowLayout.MissingSection overflow = BlueprintWindowLayout.missingSection(20, 500);
        assertEquals(5, overflow.rows);
        assertEquals(true, overflow.showMore);
        assertEquals(130, overflow.height);
    }

    @Test
    void missingSectionNeverExceedsTheSpareScreenHeight() {
        for (int spare = -50; spare < 200; spare++) {
            BlueprintWindowLayout.MissingSection section = BlueprintWindowLayout.missingSection(9, spare);
            assertEquals(true, section.height <= Math.max(0, spare), "spare=" + spare);
        }
        assertEquals(0, BlueprintWindowLayout.missingSection(9, 21).height);
        assertEquals(22, BlueprintWindowLayout.missingSection(9, 22).height);
    }

    @Test
    void missingSectionFitsBetweenPositionRowsAndStatusBar() {
        BlueprintWindowLayout.MissingSection section = BlueprintWindowLayout.missingSection(4, 500);
        // RtsWindowPanel 的标题栏和边框共占 21 像素。
        BlueprintWindowLayout.Geometry layout = BlueprintWindowLayout.geometry(false, 0, 0,
                BlueprintWindowLayout.PLACEMENT_W - 2,
                BlueprintWindowLayout.PLACEMENT_H + section.height - 21);
        int top = layout.y + BlueprintWindowLayout.SELECTOR_H + BlueprintWindowLayout.GAP
                + BlueprintWindowLayout.POSITION_H + BlueprintWindowLayout.GAP;
        assertEquals(true, top + section.height <= layout.statusY - 8);
    }
}
