/*
 * Added by MeowArchive for recipe image export.
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package mezz.jei.export;

/**
 * 导出期间的状态开关。
 *
 * <p>1.14 的 JEI 没有 {@code GuiGraphics} 拦截层，槽位与物品都由 {@code GuiIngredient}
 * 自己画。要拿到"只有底板、没有物品"的干净背景，只能在绘制入口处吞掉物品那一层，
 * 槽位边框仍然照常画（它属于底板的一部分）。
 */
public final class ExportSupport {

	/** 为 true 时跳过物品/流体图标的绘制，只保留槽位底板。 */
	private static volatile boolean suppressingIngredients;

	private ExportSupport() {
	}

	public static boolean isSuppressingIngredients() {
		return suppressingIngredients;
	}

	public static void setSuppressingIngredients(boolean value) {
		suppressingIngredients = value;
	}
}
