package com.rtsbuilding.rtsbuilding.uicore.blueprint;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BlueprintLibraryUiReducerTest {
    @Test
    void searchFiltersNameFileAndFormatAndResetsScroll() {
        BlueprintLibraryUiState state = state(false).withScrollRows(4);
        BlueprintLibraryUiState filtered = BlueprintLibraryUiReducer.apply(state,
                BlueprintLibraryUiAction.text(BlueprintLibraryUiAction.Type.SET_QUERY, "schem")).state;
        assertEquals(0, filtered.scrollRows);
        assertEquals(1, filtered.filteredEntries().size());
        assertEquals("broken.schematic", filtered.filteredEntries().get(0).fileName);
    }

    @Test
    void chineseSearchMatchesBothRenamedFilesAndImportedTitlesWithoutChangingIdentity() {
        BlueprintLibraryUiEntry entry = new BlueprintLibraryUiEntry(
                "北门Ａ.litematic", "北门Ａ", "LITEMATIC", "1x2x3", 6, 0,
                "", "", Collections.<String>emptyList(), "故宫角楼");
        BlueprintLibraryUiState library = new BlueprintLibraryUiState(
                Collections.singletonList(entry), "", true, 3, entry.fileName, false, false, "", 0);
        BlueprintLibraryUiState filtered = BlueprintLibraryUiReducer.apply(library,
                BlueprintLibraryUiAction.text(BlueprintLibraryUiAction.Type.SET_QUERY, "　角楼　\r\n")).state;
        assertEquals(Collections.singletonList(entry), filtered.filteredEntries());
        assertEquals("北门Ａ.litematic", filtered.selectedFileName);
        assertEquals(0, filtered.scrollRows);
        assertEquals(Collections.singletonList(entry), library.withQuery("北门").filteredEntries());
        assertTrue(library.withQuery("西门").filteredEntries().isEmpty());
        String prefix = String.join("", Collections.nCopies(BlueprintLibraryUiState.MAX_QUERY_LENGTH - 1, "楼"));
        assertEquals(prefix, library.withQuery(prefix + "\uD840\uDC00").query);
    }

    @Test
    void captureLockBlocksListMutationButAllowsCancelToggle() {
        BlueprintLibraryUiState locked = state(true);
        assertEquals(BlueprintLibraryUiTransition.Command.NONE,
                BlueprintLibraryUiReducer.apply(locked, BlueprintLibraryUiAction.text(
                        BlueprintLibraryUiAction.Type.SELECT_ENTRY, "harbour.nbt")).command);
        BlueprintLibraryUiTransition cancel = BlueprintLibraryUiReducer.apply(locked,
                BlueprintLibraryUiAction.simple(BlueprintLibraryUiAction.Type.TOGGLE_CAPTURE));
        assertFalse(cancel.state.captureLocked);
        assertEquals(BlueprintLibraryUiTransition.Command.TOGGLE_CAPTURE, cancel.command);
    }

    @Test
    void invalidEntryCanBeSelectedAndDeletedButNotRenamedOrSaved() {
        BlueprintLibraryUiState state = state(false);
        assertEquals(BlueprintLibraryUiTransition.Command.SELECT_ENTRY,
                BlueprintLibraryUiReducer.apply(state, BlueprintLibraryUiAction.text(
                        BlueprintLibraryUiAction.Type.SELECT_ENTRY, "broken.schematic")).command);
        assertEquals(BlueprintLibraryUiTransition.Command.NONE,
                BlueprintLibraryUiReducer.apply(state, BlueprintLibraryUiAction.text(
                        BlueprintLibraryUiAction.Type.RENAME_ENTRY, "broken.schematic")).command);
        assertEquals(BlueprintLibraryUiTransition.Command.DELETE_ENTRY,
                BlueprintLibraryUiReducer.apply(state, BlueprintLibraryUiAction.text(
                        BlueprintLibraryUiAction.Type.DELETE_ENTRY, "broken.schematic")).command);
    }

    private static BlueprintLibraryUiState state(boolean locked) {
        BlueprintLibraryUiEntry harbour = new BlueprintLibraryUiEntry(
                "harbour.nbt", "Harbour", "NBT", "32x18x24", 4386, 73,
                "73%", "", Collections.singletonList("minecraft:oak_planks"));
        BlueprintLibraryUiEntry broken = new BlueprintLibraryUiEntry(
                "broken.schematic", "Broken", "SCHEMATIC", "-", 0, 0,
                "", "Parse failed", Collections.<String>emptyList());
        return new BlueprintLibraryUiState(Arrays.asList(harbour, broken), "", false,
                0, "harbour.nbt", locked, false, "ready", 0xFFFFFFFF);
    }
}
