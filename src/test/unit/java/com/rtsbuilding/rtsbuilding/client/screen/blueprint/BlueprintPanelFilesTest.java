package com.rtsbuilding.rtsbuilding.client.screen.blueprint;

import com.rtsbuilding.rtsbuilding.uicore.blueprint.BlueprintDialogState;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BlueprintPanelFilesTest {
    @Test
    void chinesePunctuationAndExtendedHanSurviveFileNameCleanup() {
        String name = "城门【西】·二期（Ａ１）㐀\uD840\uDC00";
        assertEquals(name, BlueprintPanelFiles.sanitizeFileBase(name + ".NBT"));
        assertEquals(name, BlueprintPanelFiles.stripBlueprintExtension(name + ".litematic"));
        String prefix = "院".repeat(BlueprintDialogState.MAX_NAME_LENGTH - 1);
        assertEquals(prefix, BlueprintPanelFiles.sanitizeFileBase(prefix + "\uD840\uDC00"));
    }

    @Test
    void pathDelimitersAndDevicePunctuationCannotEscapeTheBlueprintFolder() {
        String base = BlueprintPanelFiles.sanitizeFileBase("../家\\桥:*?\"<>|山庄.nbt");
        assertEquals(".._家_桥_山庄", base);
        Path folder = Path.of("blueprints");
        assertEquals(folder, folder.resolve(base + ".nbt").normalize().getParent());
        assertEquals("blueprint", BlueprintPanelFiles.sanitizeFileBase(".."));
    }
}
