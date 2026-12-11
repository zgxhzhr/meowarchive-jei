/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package mezz.jei.common.export;

/**
 * 导出期的"可拨动时钟"。
 *
 * <p>JEI 自己的动画（{@code IDrawableAnimated}）由 {@code TickTimer} 驱动，而 TickTimer 读的是
 * {@link System#currentTimeMillis()}。导出时把速度拨快，就能在不真的等待的情况下推进
 * 这类动画，从而把"采一个周期要 30~60 秒"降到几乎为零。
 *
 * <p>只影响 TickTimer，不影响模组自己读墙钟的动画。
 */
public final class ExportClock {

    /** 相对真实时间的偏移（毫秒）；0 表示与真实时间一致。 */
    private static volatile long offsetMs;

    private ExportClock() {
    }

    /** 每次渲染推进多少毫秒（由导出器按需设置）。 */
    public static void advance(long ms) {
        offsetMs += ms;
    }

    public static void reset() {
        offsetMs = 0L;
    }

    public static long now() {
        long offset = offsetMs;
        return offset == 0L ? System.currentTimeMillis() : System.currentTimeMillis() + offset;
    }
}
