package com.rtsbuilding.rtsbuilding.client.screen.blueprint;

import com.rtsbuilding.rtsbuilding.client.controller.ClientRtsController;
import com.rtsbuilding.rtsbuilding.client.screen.canvas.MinecraftUiCanvas;
import com.rtsbuilding.rtsbuilding.client.screen.standalone.BuilderScreen;
import com.rtsbuilding.rtsbuilding.client.util.RtsClientUiUtil;
import com.rtsbuilding.rtsbuilding.uicore.blueprint.BlueprintMissingSummary;
import com.rtsbuilding.rtsbuilding.uicore.geometry.UiRect;
import com.rtsbuilding.rtsbuilding.uikit.canvas.BlueprintWindowChromeRenderer;
import com.rtsbuilding.rtsbuilding.uikit.layout.BlueprintWindowLayout;
import com.rtsbuilding.rtsbuilding.uikit.theme.BlueprintDialogStyle;
import com.rtsbuilding.rtsbuilding.uikit.theme.BlueprintWindowStyle;
import net.minecraft.Util;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import static com.rtsbuilding.rtsbuilding.client.screen.standalone.BuilderScreenConstants.TOP_H;

/** 蓝图放置窗的“缺少方块”区：持有缺口快照，并负责它的高度与绘制。 */
final class BlueprintMissingSection {
    /** 缺口统计要遍历背包，库存变化不需要逐帧响应。 */
    private static final long REFRESH_MS = 250L;

    private BlueprintMissingSummary summary = BlueprintMissingSummary.EMPTY;
    private BlueprintEntry entry;
    private long refreshedAt;

    void refresh(ClientRtsController controller) {
        BlueprintEntry selected = BlueprintPanel.isCaptureModeActive()
                ? null : BlueprintPanel.materialDialogEntry();
        long now = Util.getMillis();
        if (selected == this.entry && now - this.refreshedAt < REFRESH_MS) {
            return;
        }
        this.entry = selected;
        this.refreshedAt = now;
        this.summary = BlueprintMaterialInspector.missingSummary(selected, controller);
    }

    boolean isEmpty() {
        return this.summary.isEmpty();
    }

    int height(BuilderScreen screen) {
        return layout(screen).height;
    }

    Component title() {
        return Component.translatable("screen.rtsbuilding.blueprints.missing_title",
                this.summary.types(), this.summary.total);
    }

    /** @return 是否画出了清单；没有缺口或屏幕放不下时返回 false */
    boolean render(GuiGraphics g, BuilderScreen screen, MinecraftUiCanvas canvas, int x, int y, int w) {
        BlueprintWindowLayout.MissingSection section = layout(screen);
        if (section.height == 0) {
            return false;
        }
        Font font = screen.font();
        BlueprintWindowChromeRenderer.renderSection(canvas, new UiRect(x, y, w, section.height));
        int left = x + BlueprintWindowLayout.SECTION_PAD;
        int innerW = w - BlueprintWindowLayout.SECTION_PAD * 2;
        drawText(g, font, title().getString(), left, y + BlueprintWindowLayout.MISSING_TITLE_TOP,
                BlueprintWindowStyle.WARNING_TEXT.toArgb(), innerW);
        int rowY = y + BlueprintWindowLayout.MISSING_ROWS_TOP;
        for (int i = 0; i < section.rows; i++) {
            renderRow(g, font, this.summary.entries.get(i), left, rowY, innerW);
            rowY += BlueprintWindowLayout.MISSING_ROW_H;
        }
        if (section.showMore) {
            drawText(g, font, Component.translatable("screen.rtsbuilding.blueprints.missing_more",
                            this.summary.types() - section.rows).getString(),
                    left, rowY + BlueprintWindowLayout.MISSING_ROW_TEXT_TOP,
                    BlueprintWindowStyle.MUTED_TEXT.toArgb(), innerW);
        }
        return true;
    }

    private BlueprintWindowLayout.MissingSection layout(BuilderScreen screen) {
        int spare = screen == null ? 0 : screen.height - TOP_H
                - BlueprintWindowLayout.MISSING_SCREEN_MARGIN - BlueprintWindowLayout.PLACEMENT_H;
        return BlueprintWindowLayout.missingSection(this.summary.types(), spare);
    }

    private static void renderRow(GuiGraphics g, Font font, BlueprintMissingSummary.Entry row,
            int x, int y, int w) {
        ResourceLocation id = ResourceLocation.tryParse(row.iconId);
        if (!row.iconId.isEmpty() && id != null && BuiltInRegistries.ITEM.containsKey(id)) {
            g.renderItem(new ItemStack(BuiltInRegistries.ITEM.get(id)), x, y);
        } else {
            g.fill(x + BlueprintWindowLayout.MISSING_ICON_INSET, y + BlueprintWindowLayout.MISSING_ICON_INSET,
                    x + BlueprintWindowLayout.MISSING_ICON_END, y + BlueprintWindowLayout.MISSING_ICON_END,
                    BlueprintDialogStyle.MISSING_ICON_BACKGROUND.toArgb());
            RtsClientUiUtil.drawCenteredStringNoShadow(g, font, "?",
                    x + BlueprintWindowLayout.MISSING_ICON_CENTER, y + BlueprintWindowLayout.MISSING_ROW_TEXT_TOP,
                    BlueprintDialogStyle.MISSING_ICON_TEXT.toArgb());
        }
        int textY = y + BlueprintWindowLayout.MISSING_ROW_TEXT_TOP;
        String count = Component.translatable(
                "screen.rtsbuilding.blueprints.missing_count", row.missing).getString();
        int countW = font.width(count);
        g.drawString(font, count, x + w - countW, textY, BlueprintWindowStyle.WARNING_TEXT.toArgb(), false);
        int nameX = x + BlueprintWindowLayout.MISSING_NAME_LEFT;
        drawText(g, font, row.label, nameX, textY, BlueprintWindowStyle.PRIMARY_TEXT.toArgb(),
                Math.max(BlueprintWindowLayout.MISSING_NAME_MIN_W,
                        x + w - countW - BlueprintWindowLayout.MISSING_COUNT_GAP - nameX));
    }

    private static void drawText(GuiGraphics g, Font font, String text, int x, int y, int color, int maxWidth) {
        g.drawString(font, RtsClientUiUtil.trimToWidth(font, text, maxWidth), x, y, color, false);
    }
}
