package com.rtsbuilding.rtsbuilding.client.screen.handler;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 范围建造曾经只剩六个把手可见：外框线条面积为零，又没有任何填充。 */
final class BuildRangeHighlightContractTest {
    private static final String RENDERING =
            "src/main/java/com/rtsbuilding/rtsbuilding/client/rendering/";

    @Test
    void selectionLinesUseTheLineShaderAndItsVertexFormat() throws IOException {
        String overlay = read("RtsVisualOverlayRenderer.java");
        int start = overlay.indexOf("RenderType CULLING_HANDLE_NO_DEPTH_LINES");
        String type = overlay.substring(start, overlay.indexOf(".createCompositeState(", start));

        assertTrue(type.contains("DefaultVertexFormat.POSITION_COLOR_NORMAL, VertexFormat.Mode.LINES"));
        assertTrue(type.contains("RenderStateShard.RENDERTYPE_LINES_SHADER"));
        assertTrue(type.contains("RenderStateShard.DEFAULT_LINE"));
        assertFalse(type.contains("POSITION_COLOR_SHADER"));
    }

    @Test
    void everyHandWrittenLineVertexCarriesANormal() throws IOException {
        String handles = read("selection/PlacedBlockRotationHandleRenderer.java");
        String addLine = handles.substring(handles.indexOf("private static void addLine("),
                handles.indexOf("private static Color axisColor("));

        assertTrue(addLine.split("addVertex\\(", -1).length == 3);
        assertTrue(addLine.split("setNormal\\(", -1).length == 3);
    }

    @Test
    void buildRangeDrawsFillAndOutline() throws IOException {
        String selection = read("builder/AdvancedShapeSelectionBoxRenderer.java");
        String build = selection.substring(selection.indexOf("if (!screen.isQuickBuildRangeDestroyMode())"),
                selection.indexOf("if (!screen.isAdvancedShapeMode())"));

        assertTrue(build.contains("LevelRenderer.addChainedFilledBoxVertices("));
        assertTrue(build.contains("rangeFillBuffer"));
        assertTrue(build.contains("LevelRenderer.renderLineBox("));
    }

    private static String read(String path) throws IOException {
        return Files.readString(Path.of(RENDERING + path));
    }
}
