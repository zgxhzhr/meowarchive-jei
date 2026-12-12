/*
 * Added by MeowArchive for recipe image export.
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package mezz.jei.export;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.recipe.AssetTable;
import io.github.zgxhzhr.meowarchive.exporter.recipe.Hashes;
import io.github.zgxhzhr.meowarchive.exporter.recipe.MachineRef;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeAsset;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeCollector;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeInput;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeOutput;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeRecord;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeSlot;
import io.github.zgxhzhr.meowarchive.exporter.recipe.api.RecipeExportProvider;
import io.github.zgxhzhr.meowarchive.exporter.render.ImageUtil;
import io.github.zgxhzhr.meowarchive.exporter.render.ItemIconRenderer;
import mezz.jei.Internal;
import mezz.jei.api.gui.IRecipeLayoutDrawable;
import mezz.jei.api.gui.drawable.IDrawable;
import mezz.jei.api.recipe.IRecipeManager;
import mezz.jei.api.recipe.category.IRecipeCategory;
import mezz.jei.api.runtime.IJeiRuntime;
import mezz.jei.gui.ingredients.GuiIngredient;
import mezz.jei.gui.ingredients.GuiIngredientGroup;
import net.minecraft.client.renderer.Rectangle2d;
import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.IRecipe;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.registries.ForgeRegistries;

import javax.annotation.Nullable;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * JEI 侧的配方枚举端（1.13~1.16 这一代）。
 *
 * <p>这一代没有 {@code GuiGraphics} / {@code IRecipeSlotsView} 那套拦截层，所以画面与槽位
 * 换一条等价的路：
 * <ul>
 *     <li>底板：把 {@link IRecipeLayoutDrawable#drawRecipe} 画进离屏帧缓冲，物品层由
 *     {@link ExportSupport} 吞掉，只留底板与槽位框；</li>
 *     <li>槽位矩形：直接读 {@code GuiIngredient.getRect()}，坐标与底板同源；</li>
 *     <li>图标：走导出机自己的 {@link ItemIconRenderer}，它在 CPU 侧离屏出图。</li>
 * </ul>
 *
 * <p>降级：没有文字层（文字直接烘进底板），不做动图底图（不进入逐帧采集）。
 *
 * <p>1.15 与 1.16 的差别：{@code drawRecipe} 不收 MatrixStack 而是鼠标坐标；
 * 类别标题是 {@code getTitle()} 的纯字符串；类别接口没有 {@code getRegistryName}，
 * 配方 id 改从 {@link IRecipe#getId()} 取。
 */
public final class MeowArchiveRecipeProvider implements RecipeExportProvider {
	private static final String MOD_ID = "jei";
	/** 槽位图标的边长（像素）；JEI 这一代的槽位就是 16×16。 */
	private static final int ICON_SIZE = 16;

	private Set<String> allowedNamespaces = java.util.Collections.emptySet();
	private String namespace = "";
	private int limit = -1;
	private int skipped;

	@Override
	public void setAllowedNamespaces(Set<String> namespaces) {
		this.allowedNamespaces = namespaces == null ? java.util.Collections.<String>emptySet() : namespaces;
	}

	@Override
	public void setNamespace(String namespace) {
		this.namespace = namespace == null ? "" : namespace;
		this.skipped = 0;
	}

	public void setLimit(int limit) {
		this.limit = limit;
	}

	@Override
	public String id() {
		return "jei";
	}

	@Override
	public String version() {
		return ModList.get().getModContainerById(MOD_ID)
				.map(container -> container.getModInfo().getVersion().toString())
				.orElse("");
	}

	@Override
	public boolean isAvailable() {
		if (!ModList.get().isLoaded("meowarchive")) {
			return false;
		}
		return runtime() != null;
	}

	@Override
	public int skipped() {
		return skipped;
	}

	@Nullable
	private static IJeiRuntime runtime() {
		try {
			return Internal.getRuntime();
		} catch (Throwable t) {
			return null;
		}
	}

	/** 一条待处理配方：类别 + 配方对象。 */
	private static final class Entry {
		private final IRecipeCategory<?> category;
		private final Object recipe;

		private Entry(IRecipeCategory<?> category, Object recipe) {
			this.category = category;
			this.recipe = recipe;
		}
	}

	@Override
	public List<?> enumerate(int limit) {
		IJeiRuntime runtime = runtime();
		if (runtime == null) {
			return new ArrayList<>();
		}
		IRecipeManager recipeManager = runtime.getRecipeManager();
		List<Entry> entries = new ArrayList<>();
		for (IRecipeCategory<?> category : categoriesOf(recipeManager)) {
			List<?> recipes = recipesOf(recipeManager, category);
			for (Object recipe : recipes) {
				entries.add(new Entry(category, recipe));
			}
		}
		// 排序只为输出稳定，不同次导出得到同一份 JSON
		entries.sort(Comparator.comparing((Entry entry) -> uidOf(entry.category))
				.thenComparing(entry -> recipeKey(entry)));
		int cap = limit > 0 ? limit : this.limit;
		if (cap > 0 && entries.size() > cap) {
			return new ArrayList<>(entries.subList(0, cap));
		}
		return entries;
	}

	/** 1.15 的 {@code getRecipeCategories()} 返回裸类型列表，这里逐项收口成通配泛型。 */
	private static List<IRecipeCategory<?>> categoriesOf(IRecipeManager recipeManager) {
		List<IRecipeCategory<?>> categories = new ArrayList<>();
		try {
			for (Object candidate : recipeManager.getRecipeCategories()) {
				if (candidate instanceof IRecipeCategory) {
					categories.add((IRecipeCategory<?>) candidate);
				}
			}
		} catch (Throwable t) {
			ExporterLog.LOG.warn("JEI 枚举类别列表失败: {}", t.toString());
		}
		return categories;
	}

	@SuppressWarnings({"unchecked", "rawtypes"})
	private static List<?> recipesOf(IRecipeManager recipeManager, IRecipeCategory<?> category) {
		try {
			return recipeManager.getRecipes((IRecipeCategory) category);
		} catch (Throwable t) {
			ExporterLog.LOG.warn("JEI 枚举类别失败 {}: {}", uidOf(category), t.toString());
			return new ArrayList<>();
		}
	}

	@Override
	public boolean renderOne(Object entry, RecipeCollector collector) {
		if (!(entry instanceof Entry)) {
			return false;
		}
		Entry recipeEntry = (Entry) entry;
		IJeiRuntime runtime = runtime();
		if (runtime == null) {
			return false;
		}
		IRecipeLayoutDrawable layout;
		try {
			layout = createLayout(runtime.getRecipeManager(), recipeEntry);
		} catch (Throwable t) {
			ExporterLog.LOG.warn("JEI 建布局失败 {}: {}", uidOf(recipeEntry.category), t.toString());
			return false;
		}
		if (layout == null) {
			return false;
		}
		layout.setPosition(0, 0);

		GuiIngredientGroup<ItemStack> itemGroup = itemGroup(layout);
		GuiIngredientGroup<FluidStack> fluidGroup = fluidGroup(layout);

		// 1) 命名空间过滤：产出命中目标命名空间才导出，避免白渲染
		if (!namespace.trim().isEmpty() && !outputHitsNamespace(itemGroup, fluidGroup)) {
			skipped++;
			return false;
		}

		RecipeRecord record = new RecipeRecord();
		record.provider = id();
		record.providerVersion = version();
		record.displayedBy = "jei";
		record.recipeId = recipeKey(recipeEntry);
		record.type = uidOf(recipeEntry.category);
		record.machine = machineOf(recipeEntry.category);

		// 2) 底板：离屏画一遍，物品层被吞掉
		BufferedImage background = captureBackground(recipeEntry, layout);
		if (background != null) {
			record.background = storePng(collector.assets(), background, RecipeAsset.TYPE_BACKGROUND, "bg");
		}

		// 3) 槽位：几何 + 物品 + 图标
		int index = 0;
		for (GuiIngredient<ItemStack> ingredient : itemGroup.getGuiIngredients().values()) {
			ItemStack stack = ingredient.getDisplayedIngredient();
			String itemId = itemId(stack);
			String icon = storeIcon(collector.assets(), stack);
			Rectangle2d rect = ingredient.getRect();
			String role = ingredient.isInput() ? RecipeSlot.ROLE_INPUT : RecipeSlot.ROLE_OUTPUT;
			record.slots.add(new RecipeSlot(role, index, rect.getX(), rect.getY(),
					rect.getWidth(), rect.getHeight(), itemId, itemName(stack),
					stack == null ? 1 : stack.getCount()));
			if (ingredient.isInput()) {
				RecipeInput input = new RecipeInput();
				input.slot = index;
				input.kind = RecipeInput.KIND_ITEM;
				input.registerName = itemId;
				input.name = itemName(stack);
				input.count = stack == null ? 1 : stack.getCount();
				input.icon32 = icon;
				record.inputs.add(input);
			} else if (stack != null && !stack.isEmpty()) {
				RecipeOutput output = new RecipeOutput();
				output.registerName = itemId;
				output.name = itemName(stack);
				output.count = stack.getCount();
				output.icon32 = icon;
				record.outputs.add(output);
				if (itemId.startsWith(namespace + ":") || namespace.trim().isEmpty()) {
					record.targets.add(itemId);
				}
			}
			index++;
		}

		// 4) 流体槽位：只有几何与流体信息，图标留空（这一代不做流体图标）
		for (GuiIngredient<FluidStack> ingredient : fluidGroup.getGuiIngredients().values()) {
			FluidStack fluid = ingredient.getDisplayedIngredient();
			Rectangle2d rect = ingredient.getRect();
			String role = ingredient.isInput() ? RecipeSlot.ROLE_INPUT : RecipeSlot.ROLE_OUTPUT;
			record.slots.add(new RecipeSlot(role, index, rect.getX(), rect.getY(),
					rect.getWidth(), rect.getHeight(), null, null, 1));
			RecipeInput input = new RecipeInput();
			input.slot = index;
			input.kind = RecipeInput.KIND_FLUID;
			input.fluid = fluidId(fluid);
			input.amount = fluid == null ? 0 : fluid.getAmount();
			if (ingredient.isInput()) {
				record.inputs.add(input);
			} else {
				RecipeOutput output = new RecipeOutput();
				output.fluid = input.fluid;
				output.amount = input.amount;
				record.outputs.add(output);
				if (!input.fluid.isEmpty() && input.fluid.startsWith(namespace + ":")) {
					record.targets.add(input.fluid);
				}
			}
			index++;
		}

		if (record.outputs.isEmpty() && record.inputs.isEmpty()) {
			return false;
		}
		collector.accept(record);
		return true;
	}

	@Nullable
	@SuppressWarnings({"unchecked", "rawtypes"})
	private static IRecipeLayoutDrawable createLayout(IRecipeManager recipeManager, Entry entry) {
		IRecipeCategory category = entry.category;
		return recipeManager.createRecipeLayoutDrawable(category, entry.recipe, null);
	}

	@SuppressWarnings("unchecked")
	private static GuiIngredientGroup<ItemStack> itemGroup(IRecipeLayoutDrawable layout) {
		return (GuiIngredientGroup<ItemStack>) layout.getItemStacks();
	}

	@SuppressWarnings("unchecked")
	private static GuiIngredientGroup<FluidStack> fluidGroup(IRecipeLayoutDrawable layout) {
		return (GuiIngredientGroup<FluidStack>) layout.getFluidStacks();
	}

	private boolean outputHitsNamespace(GuiIngredientGroup<ItemStack> itemGroup,
									   GuiIngredientGroup<FluidStack> fluidGroup) {
		String prefix = namespace + ":";
		for (GuiIngredient<ItemStack> ingredient : itemGroup.getGuiIngredients().values()) {
			if (ingredient.isInput()) {
				continue;
			}
			String id = itemId(ingredient.getDisplayedIngredient());
			if (id.startsWith(prefix)) {
				return true;
			}
		}
		for (GuiIngredient<FluidStack> ingredient : fluidGroup.getGuiIngredients().values()) {
			if (ingredient.isInput()) {
				continue;
			}
			FluidStack stack = ingredient.getDisplayedIngredient();
			if (stack != null && fluidId(stack).startsWith(prefix)) {
				return true;
			}
		}
		return false;
	}

	@Nullable
	private static BufferedImage captureBackground(Entry entry, IRecipeLayoutDrawable layout) {
		IDrawable background = entry.category.getBackground();
		int width = background.getWidth();
		int height = background.getHeight();
		try {
			BufferedImage image = GuiCapture.capture(width, height, () -> {
				ExportSupport.setSuppressingIngredients(true);
				try {
					// 1.15 的 drawRecipe 只收鼠标坐标（用于 tooltip），位置由 setPosition 决定
					layout.drawRecipe(-10000, -10000);
				} finally {
					ExportSupport.setSuppressingIngredients(false);
				}
			});
			if (image == null) {
				ExporterLog.LOG.warn("JEI 底板渲染为空: {}", uidOf(entry.category));
			}
			return image;
		} catch (Throwable t) {
			ExporterLog.LOG.warn("JEI 底板渲染失败: {}", t.toString());
			return null;
		}
	}

	private static String storeIcon(AssetTable assets, @Nullable ItemStack stack) {
		if (stack == null || stack.isEmpty()) {
			return "";
		}
		try {
			BufferedImage image = ItemIconRenderer.render(stack, ICON_SIZE);
			if (image == null) {
				return "";
			}
			return storePng(assets, image, RecipeAsset.TYPE_ICON, "icon");
		} catch (Throwable t) {
			ExporterLog.LOG.warn("JEI 图标渲染失败: {}", t.toString());
			return "";
		}
	}

	private static String storePng(AssetTable assets, BufferedImage image, String type, String prefix) {
		try {
			byte[] png = ImageUtil.png(image);
			if (png == null || png.length == 0) {
				return "";
			}
			String key = prefix + ":" + Hashes.sha256Hex(png).substring(0, 16);
			assets.add(new RecipeAsset(key, type, image.getWidth(), image.getHeight(),
					Base64.getEncoder().encodeToString(png)));
			return key;
		} catch (Throwable t) {
			ExporterLog.LOG.warn("JEI 资产写入失败: {}", t.toString());
			return "";
		}
	}

	private static MachineRef machineOf(IRecipeCategory<?> category) {
		ResourceLocation uid = category.getUid();
		MachineRef machine = new MachineRef();
		machine.categoryId = uid == null ? "" : uid.toString();
		// 1.15 的类别标题就是纯字符串
		String title = category.getTitle();
		machine.name = title == null ? machine.categoryId : title;
		machine.namespace = uid == null ? "" : uid.getNamespace();
		machine.source = MachineRef.sourceOf(machine.namespace);
		return machine;
	}

	private static String uidOf(IRecipeCategory<?> category) {
		ResourceLocation uid = category.getUid();
		return uid == null ? "" : uid.toString();
	}

	private static String recipeKey(Entry entry) {
		ResourceLocation key = registryNameOf(entry);
		if (key != null) {
			return key.toString();
		}
		return Hashes.sha256Hex(uidOf(entry.category) + "#" + System.identityHashCode(entry.recipe))
				.substring(0, 12);
	}

	/**
	 * 1.15 的类别接口没有 {@code getRegistryName}，但原版配方自己带 id
	 * （{@code IRecipe#getId()} 在 1.16 才被移除），因此直接从配方对象上取。
	 */
	@Nullable
	private static ResourceLocation registryNameOf(Entry entry) {
		if (!(entry.recipe instanceof IRecipe)) {
			return null;
		}
		try {
			return ((IRecipe<?>) entry.recipe).getId();
		} catch (Throwable t) {
			return null;
		}
	}

	private static String itemId(@Nullable ItemStack stack) {
		if (stack == null || stack.isEmpty()) {
			return "";
		}
		ResourceLocation key = ForgeRegistries.ITEMS.getKey(stack.getItem());
		return key == null ? "" : key.toString();
	}

	private static String itemName(@Nullable ItemStack stack) {
		if (stack == null || stack.isEmpty()) {
			return "";
		}
		try {
			// 1.16 的 getHoverName() 在这一代叫 getDisplayName()
			return stack.getDisplayName().getString();
		} catch (Throwable t) {
			return "";
		}
	}

	private static String fluidId(@Nullable FluidStack stack) {
		if (stack == null || stack.isEmpty()) {
			return "";
		}
		ResourceLocation key = ForgeRegistries.FLUIDS.getKey(stack.getFluid());
		return key == null ? "" : key.toString();
	}
}
