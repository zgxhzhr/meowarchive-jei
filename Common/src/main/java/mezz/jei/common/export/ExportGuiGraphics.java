/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package mezz.jei.common.export;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.render.state.GuiRenderState;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/**
 * 导出期使用的 {@link GuiGraphics} 子类：记录文字并跳过绘制。
 *
 * <p>1.21.9 起 GUI 改成延迟渲染（{@link GuiGraphics} 只往 {@link GuiRenderState} 提交），
 * 但 {@code drawString}/{@code drawCenteredString} 仍是 public 非 final 的普通方法，
 * 依旧可以继承拦截，不需要 mixin。类别把自己的 {@code guiGraphics} 一路传下来，因此
 * **只要它用传入的 graphics 画字**（第三方模组也如此），就会被这里捕获。
 *
 * <p>注意：新管线里这些方法返回 {@code void}（不再回传文字宽度），所以记录后直接返回，
 * 不往 state 里提交任何东西——底图保持干净。
 */
public class ExportGuiGraphics extends GuiGraphics {

    public ExportGuiGraphics(Minecraft minecraft, GuiRenderState renderState, int mouseX, int mouseY) {
        super(minecraft, renderState, mouseX, mouseY);
    }

    private static void record(Font font, String text, int x, int y) {
        ExportTextCapture.add(text, x, y);
    }

    @Override
    public void drawString(Font font, String text, int x, int y, int color) {
        record(font, text, x, y);
    }

    @Override
    public void drawString(Font font, String text, int x, int y, int color, boolean dropShadow) {
        record(font, text, x, y);
    }

    @Override
    public void drawString(Font font, Component text, int x, int y, int color) {
        record(font, text.getString(), x, y);
    }

    @Override
    public void drawString(Font font, Component text, int x, int y, int color, boolean dropShadow) {
        record(font, text.getString(), x, y);
    }

    @Override
    public void drawString(Font font, FormattedCharSequence text, int x, int y, int color) {
        record(font, text.toString(), x, y);
    }

    @Override
    public void drawString(Font font, FormattedCharSequence text, int x, int y, int color, boolean dropShadow) {
        record(font, text.toString(), x, y);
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
