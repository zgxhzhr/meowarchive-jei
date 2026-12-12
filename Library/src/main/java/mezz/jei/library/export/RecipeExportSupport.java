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
 * <p>JEI 的槽位绘制是单一入口（{@code RecipeSlot#draw}），底板、物品、悬停高亮都在
 * 同一个方法里按顺序画。因此只要在那一处加判断，就能既保留底板又去掉物品——不需要
 * 像外部 mixin 那样去拦 {@code renderFakeItem}（那条路会被批量渲染绕过，实践中不可行）。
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

	/**
	 * 槽位代表的标签 id（若这一格的原料正好是某个标签的全部内容）。
	 *
	 * <p>1.21.1 可以直接读 {@code IRecipeSlotView#getTagKey()}，但 1.21.5 的公开 API 里
	 * 没有这个方法，只能顺着原料助手重新算一次。
	 */
	public static @org.jetbrains.annotations.Nullable String tagKeyOf(
			mezz.jei.api.gui.ingredient.IRecipeSlotView view) {
		try {
			mezz.jei.api.runtime.IIngredientManager ingredientManager =
					mezz.jei.common.Internal.getJeiRuntime().getIngredientManager();
			for (mezz.jei.api.ingredients.ITypedIngredient<?> typed : view.getAllIngredientsList()) {
				if (typed == null) {
					continue;
				}
				String tag = tagKeyOf(ingredientManager, view, typed);
				if (tag != null && !tag.isBlank()) {
					return tag;
				}
			}
		} catch (Throwable ignored) {
			// 拿不到就当没有标签
		}
		return null;
	}

	private static <T> String tagKeyOf(mezz.jei.api.runtime.IIngredientManager ingredientManager,
			mezz.jei.api.gui.ingredient.IRecipeSlotView view,
			mezz.jei.api.ingredients.ITypedIngredient<T> typed) {
		mezz.jei.api.ingredients.IIngredientType<T> type = typed.getType();
		java.util.List<T> ingredients = view.getIngredients(type).toList();
		if (ingredients.isEmpty()) {
			return null;
		}
		mezz.jei.api.ingredients.IIngredientHelper<T> helper = ingredientManager.getIngredientHelper(type);
		return helper.getTagKeyEquivalent(ingredients)
			.map(tagKey -> tagKey.location().toString())
			.orElse(null);
	}
}
