/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package mezz.jei.common.export;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/**
 * 导出期使用的 {@link GuiGraphics} 子类：记录文字并跳过绘制。
 *
 * <p>{@code drawString}/{@code drawCenteredString} 都是 public 非 final，可以继承拦截，
 * 不需要 mixin。类别把自己的 {@code guiGraphics} 一路传下来，因此**只要它用传入的
 * graphics 画字**（第三方模组也如此），就会被这里捕获。
 *
 * <p>记录后仍返回文字的像素宽度，保持调用方的排版计算不变。
 */
public class ExportGuiGraphics extends GuiGraphics {

    public ExportGuiGraphics(Minecraft minecraft, MultiBufferSource.BufferSource buffers) {
        super(minecraft, buffers);
    }

    private int record(Font font, String text, int x, int y) {
        ExportTextCapture.add(text, x, y);
        return font == null ? 0 : font.width(text);
    }

    @Override
    public int drawString(Font font, String text, int x, int y, int color) {
        return record(font, text, x, y);
    }

    @Override
    public int drawString(Font font, String text, int x, int y, int color, boolean dropShadow) {
        return record(font, text, x, y);
    }

    @Override
    public int drawString(Font font, Component text, int x, int y, int color) {
        return record(font, text.getString(), x, y);
    }

    @Override
    public int drawString(Font font, Component text, int x, int y, int color, boolean dropShadow) {
        return record(font, text.getString(), x, y);
    }

    @Override
    public int drawString(Font font, FormattedCharSequence text, int x, int y, int color) {
        return record(font, text.toString(), x, y);
    }

    @Override
    public int drawString(Font font, FormattedCharSequence text, int x, int y, int color, boolean dropShadow) {
        return record(font, text.toString(), x, y);
    }

    @Override
    public void drawCenteredString(Font font, String text, int x, int y, int color) {
        int width = font == null ? 0 : font.width(text);
        ExportTextCapture.add(text, x - width / 2, y);
    }

    @Override
    public void drawCenteredString(Font font, Component text, int x, int y, int color) {
        String s = text.getString();
        int width = font == null ? 0 : font.width(s);
        ExportTextCapture.add(s, x - width / 2, y);
    }

    @Override
    public void drawCenteredString(Font font, FormattedCharSequence text, int x, int y, int color) {
        String s = text.toString();
        int width = font == null ? 0 : font.width(s);
        ExportTextCapture.add(s, x - width / 2, y);
    }
}
