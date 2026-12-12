/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package mezz.jei.common.export;

import java.util.ArrayList;
import java.util.List;

/**
 * 导出期间采集"类别自己画上去的文字"（如"总灵魂消耗: 2000"、"20%"）。
 *
 * <p>文字与物品一样会烧进底图；导出时把文字绘制拦下来，内容与坐标记录到这里，
 * 底图保持干净，文字成为可单独处理的数据。
 *
 * <p>注意：这里只覆盖经由 JEI 的 {@code DrawableText}/{@code DrawableWrappedText}
 * 绘制的文字；模组类别直接调 {@code GuiGraphics#drawString} 的情况抓不到。
 */
public final class ExportTextCapture {

    private static boolean active;
    private static final List<Record> TEXTS = new ArrayList<>();

    private ExportTextCapture() {
    }

    /** 一段被捕获的文字及其绘制坐标。 */
    public record Record(String text, int x, int y) {
    }

    public static void begin() {
        active = true;
        TEXTS.clear();
    }

    public static void end() {
        active = false;
    }

    public static boolean active() {
        return active;
    }

    public static void add(String text, int x, int y) {
        if (active && text != null && !text.isEmpty()) {
            TEXTS.add(new Record(text, x, y));
        }
    }

    public static List<Record> collected() {
        return List.copyOf(TEXTS);
    }
}
