/*
 * Portions of this file added by MeowArchive are subject to the Mozilla
 * Public License, v. 2.0: https://mozilla.org/MPL/2.0/
 * The unmodified portions remain under the upstream MIT license (see LICENSE.txt).
 *
 * Added by MeowArchive on 2026-12-12 for recipe image export.
 */

package mezz.jei.export;

/**
 * 配方导出期间的全局开关。
 *
 * <p>JEI 的槽位绘制是单一入口（{@code RecipeSlot#draw}），底板、物品、候选标记都在
 * 同一个方法里按顺序画。因此只要在那一处加判断，就能既保留底板又去掉物品——
 * 不需要从外部拦 {@code renderFakeItem}（那条路会被批量渲染绕过）。
 */
public final class RecipeExportSupport {
	private static boolean exporting;
	private static boolean skippingIngredients;

	private RecipeExportSupport() {
	}

	public static boolean isExporting() {
		return exporting;
	}

	public static boolean isSkippingIngredients() {
		return skippingIngredients;
	}

	public static void begin(boolean skipIngredients) {
		exporting = true;
		skippingIngredients = skipIngredients;
	}

	public static void end() {
		exporting = false;
		skippingIngredients = false;
	}
}
