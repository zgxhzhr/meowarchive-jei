/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */
/*
 * Copyright mezz/JustEnoughItems contributors. Licensed under the MIT License.
 * See LICENSE.txt at the project root.
 *
 * Added by MeowArchive on 2026-12-09 for recipe image export.
 */

package mezz.jei.library.export;

import java.util.ArrayList;
import java.util.List;

/**
 * 配方导出期间的开关与槽位采集点。
 *
 * <p>JEI 的槽位绘制是单一入口（{@code RecipeSlot#draw}），底板、物品、候选标记、
 * 悬停高亮都在同一个方法里按顺序画。因此只要在那一处加判断，就能既保留底板
 * 又去掉物品——不需要像外部 mixin 那样去拦 {@code renderFakeItem}
 * （那条路会被批量渲染绕过，实践中不可行）。
 */
public final class RecipeExportSupport {
	private static boolean exporting;
	private static boolean skippingIngredients;
	private static boolean collectingSlots;
	private static final List<SlotBounds> slots = new ArrayList<>();

	private RecipeExportSupport() {
	}

	/** 槽位在图片坐标系里的矩形。 */
	public record SlotBounds(int index, int x, int y, int width, int height) {
	}

	public static boolean isExporting() {
		return exporting;
	}

	public static boolean isSkippingIngredients() {
		return skippingIngredients;
	}

	public static void begin(boolean skipIngredients, boolean collectSlots) {
		exporting = true;
		mezz.jei.common.export.ExportTextCapture.begin();
		skippingIngredients = skipIngredients;
		collectingSlots = collectSlots;
		slots.clear();
	}

	public static void end() {
		exporting = false;
		mezz.jei.common.export.ExportTextCapture.end();
		skippingIngredients = false;
		collectingSlots = false;
	}

	public static void recordSlot(int x, int y, int width, int height) {
		if (!collectingSlots) {
			return;
		}
		slots.add(new SlotBounds(slots.size(), x, y, width, height));
	}

	public static List<SlotBounds> collectedSlots() {
		return List.copyOf(slots);
	}
}



