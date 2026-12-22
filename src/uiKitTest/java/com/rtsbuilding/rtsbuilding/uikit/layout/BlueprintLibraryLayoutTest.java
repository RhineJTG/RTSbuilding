package com.rtsbuilding.rtsbuilding.uikit.layout;

import com.rtsbuilding.rtsbuilding.uicore.blueprint.BlueprintLibraryUiEntry;
import com.rtsbuilding.rtsbuilding.uicore.blueprint.BlueprintLibraryUiState;
import com.rtsbuilding.rtsbuilding.uicore.geometry.UiRect;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.ArrayList;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BlueprintLibraryLayoutTest {
    @Test
    void geometryMatchesProductionListAndDetailsSplit() {
        BlueprintLibraryLayout.Geometry g = BlueprintLibraryLayout.geometry(10, 20, 800, 120);
        assertEquals(39, g.listY);
        assertEquals(127, g.statusY);
        assertEquals(84, g.listH);
        assertEquals(592, g.listW);
        assertEquals(610, g.detailsX);
        assertEquals(200, g.detailsW);
    }

    @Test
    void wideListFitsSixColumnsAndThreeRowsInTheShortBottomPanel() {
        BlueprintLibraryLayout.VisibleWindow window = BlueprintLibraryLayout.visibleWindow(
                100, 0, 1048, 52);
        assertEquals(6, window.columns);
        assertEquals(3, window.visibleRows);
        assertEquals(18, window.size());
        assertEquals(3, BlueprintLibraryLayout.listColumns(590));
        assertEquals(190, BlueprintLibraryLayout.listCellWidth(590, 3));
        assertEquals(7, BlueprintLibraryLayout.maxListScroll(20, 2, 3));
    }

    @Test
    void compactInvalidDetailsReplaceMetaInsteadOfOverlappingTheTitle() {
        assertFalse(BlueprintLibraryLayout.invalidDetailsShowMeta(39, 9));
        assertEquals(
                BlueprintLibraryLayout.DETAILS_META_Y,
                BlueprintLibraryLayout.invalidDetailsTextY(39, 9));

        assertTrue(BlueprintLibraryLayout.invalidDetailsShowMeta(48, 9));
        assertEquals(
                BlueprintLibraryLayout.DETAILS_SUMMARY_Y,
                BlueprintLibraryLayout.invalidDetailsTextY(48, 9));
    }

    @Test
    void topBarPreservesSearchWhenLabelsFit() {
        BlueprintLibraryLayout.TopBar top = BlueprintLibraryLayout.topBar(
                0, 800, false, 48, 36, 54, 72);
        assertTrue(top.searchW >= 80);
        assertEquals(top.captureX + top.captureW + 8, top.searchX);
    }

    @Test
    void largeLibraryOnlyRequestsTheVisibleMaterialWindow() {
        BlueprintLibraryLayout.VisibleWindow window = BlueprintLibraryLayout.visibleWindow(
                2_000, 437, 590, 84);

        assertEquals(3, window.columns);
        assertEquals(4, window.visibleRows);
        assertEquals(12, window.size());
        assertEquals(1311, window.fromIndex);
        assertEquals(1323, window.toIndex);
    }

    @Test
    void rowGeometryPreservesColumnGapAndPreviewBudget() {
        BlueprintLibraryLayout.ActionTextWidths widths =
                new BlueprintLibraryLayout.ActionTextWidths(
                        20,
                        24,
                        18);
        BlueprintLibraryLayout.RowGeometry first =
                BlueprintLibraryLayout.rowGeometry(
                        10,
                        39,
                        592,
                        0,
                        0,
                        widths);
        BlueprintLibraryLayout.RowGeometry second =
                BlueprintLibraryLayout.rowGeometry(
                        10,
                        39,
                        592,
                        0,
                        1,
                        widths);

        assertEquals(11.0D, first.hitBounds.getX());
        assertEquals(190.0D, first.hitBounds.getWidth());
        assertEquals(205.0D, second.hitBounds.getX());
        assertEquals(4.0D,
                second.hitBounds.getX() - first.hitBounds.right());
        assertTrue(first.hitBounds.contains(200.999D, 39.0D));
        assertFalse(first.hitBounds.contains(201.0D, 39.0D));
        assertEquals(
                BlueprintLibraryLayout.MAX_PREVIEW_ITEMS,
                BlueprintLibraryLayout.previewSlots(
                        0,
                        0,
                        60, 120).size());
    }

    @Test
    void hitAtUsesHalfOpenButtonsRowsAndColumnGaps() {
        BlueprintLibraryLayout.Geometry geometry =
                BlueprintLibraryLayout.geometry(
                        0,
                        0,
                        800,
                        120);
        BlueprintLibraryLayout.TopBar top =
                BlueprintLibraryLayout.topBar(
                        0,
                        800,
                        false,
                        40,
                        40,
                        40,
                        40);
        BlueprintLibraryLayout.ActionTextWidths widths =
                new BlueprintLibraryLayout.ActionTextWidths(
                        20,
                        20,
                        20);
        BlueprintLibraryUiState state = state();
        BlueprintLibraryLayout.RowGeometry first =
                BlueprintLibraryLayout.rowGeometry(
                        geometry.x,
                        geometry.listY,
                        geometry.listW,
                        0,
                        0,
                        widths);

        assertEquals(
                BlueprintLibraryLayout.Control.OPEN_FOLDER,
                BlueprintLibraryLayout.hitAt(
                        geometry,
                        top,
                        state,
                        widths,
                        top.folderX,
                        geometry.y).control);
        assertEquals(
                BlueprintLibraryLayout.Control.PANEL_GAP,
                BlueprintLibraryLayout.hitAt(
                        geometry,
                        top,
                        state,
                        widths,
                        top.folderX + top.folderW,
                        geometry.y).control);
        assertEquals(
                BlueprintLibraryLayout.Control.NONE,
                BlueprintLibraryLayout.hitAt(
                        geometry,
                        top,
                        state,
                        widths,
                        geometry.root.right(),
                        geometry.y).control);
        assertEquals(
                BlueprintLibraryLayout.Control.SAVE_AS,
                BlueprintLibraryLayout.hitAt(
                        geometry,
                        top,
                        state,
                        widths,
                        first.save.getX(),
                        first.save.getY()).control);
        assertEquals(
                BlueprintLibraryLayout.Control.LIST_GAP,
                BlueprintLibraryLayout.hitAt(
                        geometry,
                        top,
                        state,
                        widths,
                        first.hitBounds.right() + 1.0D,
                        geometry.listY + 2).control);
        assertEquals(
                BlueprintLibraryLayout.Control.LIST_GAP,
                BlueprintLibraryLayout.hitAt(
                        geometry,
                        top,
                        state,
                        widths,
                        first.hitBounds.right(),
                        geometry.listY + 2).control);
    }

    @Test
    void invalidEntryRejectsSaveAndRenameButKeepsDelete() {
        BlueprintLibraryLayout.Geometry geometry =
                BlueprintLibraryLayout.geometry(
                        0,
                        0,
                        800,
                        120);
        BlueprintLibraryLayout.TopBar top =
                BlueprintLibraryLayout.topBar(
                        0,
                        800,
                        false,
                        40,
                        40,
                        40,
                        40);
        BlueprintLibraryLayout.ActionTextWidths widths =
                new BlueprintLibraryLayout.ActionTextWidths(
                        20,
                        20,
                        20);
        BlueprintLibraryLayout.RowGeometry invalid =
                BlueprintLibraryLayout.rowGeometry(
                        geometry.x,
                        geometry.listY,
                        geometry.listW,
                        0,
                        1,
                        widths);

        assertEquals(
                BlueprintLibraryLayout.Control.SELECT,
                BlueprintLibraryLayout.hitAt(
                        geometry,
                        top,
                        state().withSelectedFileName("broken.schem"),
                        widths,
                        invalid.save.getX(),
                        invalid.save.getY()).control);
        assertEquals(
                BlueprintLibraryLayout.Control.DELETE,
                BlueprintLibraryLayout.hitAt(
                        geometry,
                        top,
                        state().withSelectedFileName("broken.schem"),
                        widths,
                        invalid.delete.getX(),
                        invalid.delete.getY()).control);
    }

    @Test
    void scrollingClampsAtBothEndsAndIgnoresZeroDelta() {
        assertEquals(
                0,
                BlueprintLibraryLayout.scrollRows(
                        0,
                        2_000,
                        590,
                        84,
                        1.0D));
        assertEquals(
                438,
                BlueprintLibraryLayout.scrollRows(
                        437,
                        2_000,
                        590,
                        84,
                        -1.0D));
        assertEquals(
                437,
                BlueprintLibraryLayout.scrollRows(
                        437,
                        2_000,
                        590,
                        84,
                        0.0D));
        assertEquals(
                663,
                BlueprintLibraryLayout.scrollRows(
                        2_000,
                        2_000,
                        590,
                        84,
                        -1.0D));
    }

    @Test
    void narrowPanelKeepsActionsSearchAndScrollbarInsideTheirOwnBounds() {
        BlueprintLibraryLayout.ActionTextWidths widths =
                new BlueprintLibraryLayout.ActionTextWidths(48, 52, 40);
        for (int width : new int[] {280, 312, 320, 400, 640, 1266}) {
            BlueprintLibraryLayout.Geometry g = BlueprintLibraryLayout.geometry(8, 5, width, 88);
            BlueprintLibraryLayout.TopBar top = BlueprintLibraryLayout.topBar(
                    g.x, width, false, 90, 60, 95, 100);
            assertTrue(g.root.contains(top.searchBounds(g.y)));
            assertTrue(g.root.contains(g.detailsBounds));
            BlueprintLibraryLayout.VisibleWindow window =
                    BlueprintLibraryLayout.visibleWindow(85, 0, g.listW, g.listH);
            BlueprintLibraryLayout.RowGeometry row = BlueprintLibraryLayout.rowGeometry(
                    g.x, g.listY, g.listW, 2, window.columns - 1, widths);
            assertTrue(g.listBounds.contains(row.hitBounds));
            assertTrue(row.card.contains(row.save));
            assertTrue(row.card.contains(row.rename));
            assertTrue(row.card.contains(row.delete));
            assertTrue(row.nameWidth(true, true, 60) >= 30);
            assertTrue(row.nameWidth(false, true, 60) >= 60);
            assertTrue(row.hitBounds.right() < window.scrollbar(g).track.getX());
        }
    }

    @Test
    void narrowMaterialPreviewWrapsBeforeTheRightEdge() {
        BlueprintLibraryLayout.Geometry g = BlueprintLibraryLayout.geometry(8, 5, 280, 160);
        BlueprintLibraryLayout.DetailsGeometry details = BlueprintLibraryLayout.detailsGeometry(g);
        assertTrue(details.previewSlots.size() >= 6);
        for (UiRect slot : details.previewSlots) assertTrue(g.detailsBounds.contains(slot));
    }

    @Test
    void draggingKeepsTheGrabbedRowAndTrackClicksReachBothEnds() {
        BlueprintLibraryLayout.Geometry g = BlueprintLibraryLayout.geometry(5, 8, 320, 88);
        BlueprintLibraryLayout.Scrollbar bar = BlueprintLibraryLayout.visibleWindow(
                2000, 437, g.listW, g.listH).scrollbar(g);
        double y = bar.thumb.getY() + 3.25D;
        double offset = bar.grabOffset(y);
        assertEquals(437, bar.scrollRowsAt(y, offset));
        assertEquals(0, bar.scrollRowsAt(g.listY - 40, offset));
        assertEquals(1997, bar.scrollRowsAt(g.listBounds.bottom() + 40, offset));
        assertEquals(0, bar.scrollRowsAt(bar.track.getY(), bar.grabOffset(bar.track.getY())));
        double bottom = bar.track.bottom() - 0.1D;
        assertEquals(1997, bar.scrollRowsAt(bottom, bar.grabOffset(bottom)));
        BlueprintLibraryLayout.Scrollbar fit = BlueprintLibraryLayout.visibleWindow(
                3, 437, g.listW, g.listH).scrollbar(g);
        assertEquals(0, fit.scrollRowsAt(bottom, fit.grabOffset(bottom)));
    }

    @Test
    void filteredLastPageUsesFilteredIndicesAndOnlySelectedRowsExposeActions() {
        BlueprintLibraryLayout.Geometry g = BlueprintLibraryLayout.geometry(10, 5, 800, 88);
        BlueprintLibraryLayout.TopBar top = BlueprintLibraryLayout.topBar(
                g.x, g.width, false, 40, 40, 40, 40);
        BlueprintLibraryLayout.ActionTextWidths widths =
                new BlueprintLibraryLayout.ActionTextWidths(24, 24, 16);
        ArrayList<BlueprintLibraryUiEntry> entries = new ArrayList<>();
        entries.addAll(state().entries);
        for (int i = 0; i < 13; i++) {
            entries.add(new BlueprintLibraryUiEntry("tower-" + i, "城楼" + i, "NBT", "1x2x3",
                    6, 100, "", "", Collections.<String>emptyList()));
        }
        BlueprintLibraryUiState filtered = new BlueprintLibraryUiState(
                entries, "城楼", false, 100, "", false, false, "", 0);
        BlueprintLibraryLayout.RowGeometry last = BlueprintLibraryLayout.rowGeometry(
                g.x, g.listY, g.listW, 2, 0, widths);
        BlueprintLibraryLayout.Hit hit = BlueprintLibraryLayout.hitAt(
                g, top, filtered, widths, last.delete.getX(), last.delete.getY());
        assertEquals(BlueprintLibraryLayout.Control.SELECT, hit.control);
        assertEquals("tower-12", filtered.filteredEntries().get(hit.filteredIndex).fileName);
        assertEquals(BlueprintLibraryLayout.Control.RENAME, BlueprintLibraryLayout.hitAt(
                g, top, filtered.withSelectedFileName("tower-12"), widths,
                last.rename.getX(), last.rename.getY()).control);
        assertEquals(BlueprintLibraryLayout.Control.LIST_GAP, BlueprintLibraryLayout.hitAt(
                g, top, filtered, widths, last.hitBounds.right() + 5, last.delete.getY()).control);
        double trackX = g.listBounds.right() - 4;
        assertEquals(BlueprintLibraryLayout.Control.SCROLLBAR, BlueprintLibraryLayout.hitAt(
                g, top, filtered, widths, trackX, last.delete.getY()).control);
        assertEquals(BlueprintLibraryLayout.Control.LIST_GAP, BlueprintLibraryLayout.hitAt(
                g, top, filtered.withQuery("tower-12"), widths, trackX, last.delete.getY()).control);
    }

    private static BlueprintLibraryUiState state() {
        BlueprintLibraryUiEntry valid =
                new BlueprintLibraryUiEntry(
                        "harbour.nbt",
                        "Harbour",
                        "NBT",
                        "32x18x24",
                        4386,
                        73,
                        "73%",
                        "",
                        Collections.singletonList(
                                "minecraft:oak_planks"));
        BlueprintLibraryUiEntry invalid =
                new BlueprintLibraryUiEntry(
                        "broken.schem",
                        "Broken",
                        "SCHEM",
                        "-",
                        0,
                        0,
                        "",
                        "Parse failed",
                        Collections.<String>emptyList());
        return new BlueprintLibraryUiState(
                Arrays.asList(valid, invalid),
                "",
                false,
                0,
                "harbour.nbt",
                false,
                false,
                "ready",
                0xFFFFFFFF);
    }
}
