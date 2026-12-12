/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */
/*
 * Copyright mezz/JustEnoughItems contributors. Licensed under the MIT License.
 * See LICENSE.txt at the project root.
 *
 * Added by MeowArchive on 2026-12-09 for recipe image export.
 * Ported to the 1.19.4 (PoseStack era) renderer.
 */

package mezz.jei.fabric.export;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.core.Target;
import io.github.zgxhzhr.meowarchive.exporter.recipe.AssetTable;
import io.github.zgxhzhr.meowarchive.exporter.recipe.GifEncoder;
import io.github.zgxhzhr.meowarchive.exporter.recipe.Hashes;
import io.github.zgxhzhr.meowarchive.exporter.recipe.MachineRef;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeAsset;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeCollector;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeInput;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeOutput;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeRecord;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeSlot;
import io.github.zgxhzhr.meowarchive.exporter.recipe.api.RecipeExportApi;
import io.github.zgxhzhr.meowarchive.exporter.recipe.api.RecipeExportProvider;
import io.github.zgxhzhr.meowarchive.exporter.render.AnimatedIconRenderer;
import io.github.zgxhzhr.meowarchive.exporter.render.FluidCubeAnimator;
import io.github.zgxhzhr.meowarchive.exporter.render.FluidIconRenderer;
import io.github.zgxhzhr.meowarchive.exporter.render.ImageUtil;
import io.github.zgxhzhr.meowarchive.exporter.render.ItemIconRenderer;

import com.mojang.blaze3d.platform.Lighting;
import mezz.jei.api.fabric.ingredients.fluids.IJeiFluidIngredient;
import mezz.jei.api.gui.IRecipeLayoutDrawable;
import mezz.jei.api.gui.ingredient.IRecipeSlotView;
import mezz.jei.api.ingredients.ITypedIngredient;
import mezz.jei.api.recipe.IRecipeManager;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.api.recipe.RecipeType;
import mezz.jei.api.recipe.category.IRecipeCategory;
import mezz.jei.api.runtime.IJeiRuntime;
import mezz.jei.library.export.RecipeExportRenderer;
import mezz.jei.library.export.RecipeExportSupport;
import net.fabricmc.fabric.api.client.render.fluid.v1.FluidRenderHandler;
import net.fabricmc.fabric.api.client.render.fluid.v1.FluidRenderHandlerRegistry;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.material.Fluid;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * JEI 侧的配方枚举端。
 *
 * <p>画面与槽位都来自 JEI fork 的 {@link RecipeExportRenderer}：它在离屏目标上
 * 调 JEI 自己的 {@code drawRecipe}，抑制物品时只留底板，因此导出的图与游戏内一致，
 * 槽位矩形也与图像同源。
 */
public final class MeowArchiveRecipeProvider implements RecipeExportProvider {
	public static final String MOD_ID = "jei";

	private java.util.Set<String> allowedNamespaces = java.util.Set.of();
	private String namespace = "";
	private int limit = -1;
	private static boolean catLogDone;

	public int skipped;
	public int failed;

	private static final java.util.Set<String> VARIANT_TAGS = java.util.Set.of(
			"minecraft:trimmable_armor",
			"minecraft:trim_materials");

	@Override
	public void setAllowedNamespaces(java.util.Set<String> namespaces) {
		this.allowedNamespaces = namespaces == null ? java.util.Set.of() : namespaces;
	}

	public void setNamespace(String namespace) {
		this.namespace = namespace == null ? "" : namespace;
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
		return FabricLoader.getInstance().getModContainer(MOD_ID)
				.map(c -> c.getMetadata().getVersion().getFriendlyString())
				.orElse("");
	}

	@Override
	public boolean isAvailable() {
		if (!FabricLoader.getInstance().isModLoaded(MOD_ID)) {
			return false;
		}
		try {
			Class.forName("mezz.jei.library.export.RecipeExportRenderer");
			return runtime() != null;
		} catch (Throwable t) {
			return false;
		}
	}

	@Override
	public int skipped() {
		return skipped;
	}

	private static IJeiRuntime runtime() {
		try {
			return mezz.jei.common.Internal.getOptionalJeiRuntime().orElse(null);
		} catch (Throwable t) {
			return null;
		}
	}

	private static java.util.Set<String> readForceAnimated(String namespace) {
		try {
			java.nio.file.Path root = RecipeExportApi.outputRoot();
			if (root == null) {
				return java.util.Set.of();
			}
			java.nio.file.Path file = root.resolve(namespace).resolve("force-animated.txt");
			if (!java.nio.file.Files.exists(file)) {
				return java.util.Set.of();
			}
			java.util.Set<String> ids = new java.util.HashSet<>();
			for (String line : java.nio.file.Files.readAllLines(file)) {
				String v = line.trim();
				if (!v.isEmpty() && !v.startsWith("#")) {
					ids.add(v);
				}
			}
			return ids;
		} catch (Throwable t) {
			return java.util.Set.of();
		}
	}

	private RecipeRecord build(IRecipeCategory<?> category, Object recipe,
							   IRecipeLayoutDrawable<?> layout, RecipeCollector collector) {
		RecipeRecord record = new RecipeRecord();
		record.provider = id();
		record.providerVersion = version();
		record.displayedBy = "jei";

		// 1) 先按命名空间过一遍槽位，未命中的配方直接返回，避免白渲染
		// 仅排除锻造纹饰类配方（纹饰可套到任意护甲，会产生大量同物变体）
		for (IRecipeSlotView view : layout.getRecipeSlotsView().getSlotViews()) {
			if (isVariantOnly(view)) {
				skipped++;
				return null;
			}
		}

		if (!namespace.isBlank()) {
			boolean hit = false;
			String prefix = namespace + ":";
			for (IRecipeSlotView view : layout.getRecipeSlotsView().getSlotViews()) {
				if (view.getRole() != RecipeIngredientRole.OUTPUT) {
					continue;
				}
				// 产出可能是物品，也可能是流体（药水、熔岩等），两者都要认
				String outId = null;
				Optional<ItemStack> st = view.getDisplayedItemStack().filter(s -> !s.isEmpty());
				if (st.isPresent()) {
					outId = Registry.ITEM.getKey(st.get().getItem()).toString();
				} else {
					IJeiFluidIngredient fi = fluidOf(view);
					if (fi != null) {
						outId = Registry.FLUID.getKey(fi.getFluid()).toString();
					}
				}
				if (outId != null && outId.startsWith(prefix)) {
					hit = true;
					break;
				}
			}
			if (!hit) {
				skipped++;
				return null;
			}
		}

		// 2) 收集槽位角色、图标、物品信息
		java.util.List<Boolean> roleOut = new java.util.ArrayList<>();
		java.util.List<String> icons = new java.util.ArrayList<>();
		java.util.List<String> itemIds = new java.util.ArrayList<>();
		java.util.List<String> itemNames = new java.util.ArrayList<>();
		java.util.List<Integer> itemCounts = new java.util.ArrayList<>();
		// 图标按槽位像素尺寸渲染（16 × GUI 缩放），与槽位 1:1，避免缩放引入偏移
		int iconSize = Math.max(16, (int) Math.round(16 * Minecraft
				.getInstance().getWindow().getGuiScale()));
		for (IRecipeSlotView view : layout.getRecipeSlotsView().getSlotViews()) {
			roleOut.add(view.getRole() == RecipeIngredientRole.OUTPUT);
			Optional<ItemStack> st = view.getDisplayedItemStack().filter(s -> !s.isEmpty());
			if (st.isPresent()) {
				String animIcon = storeItemAnimIcon(collector.assets(), st.get(), iconSize);
				icons.add(animIcon != null && !animIcon.isBlank()
						? animIcon : storeIcon(collector.assets(), st.get(), iconSize));
			} else {
				// 流体槽：用流体自身颜色做色块图标，避免预览里空白
				String fluidIcon = "";
				IJeiFluidIngredient fi = fluidOf(view);
				if (fi != null) {
					String anim = storeFluidAnimIcon(collector.assets(), fi, iconSize);
					fluidIcon = anim != null && !anim.isBlank()
							? anim : storeFluidIcon(collector.assets(), fi, iconSize);
				}
				icons.add(fluidIcon);
			}
			itemIds.add(st.map(s -> Registry.ITEM.getKey(s.getItem()).toString()).orElse(null));
			itemNames.add(st.map(s -> s.getHoverName().getString()).orElse(null));
			itemCounts.add(st.map(ItemStack::getCount).orElse(1));
		}

		// 3) 布局离屏渲染，拿干净底图与槽位矩形
		int warmup = 20;
		boolean guiOnly = RecipeExportApi.guisOnly();
		String cacheKey = patternKey(category.getRecipeType().getUid().toString(), layout);
		CachedBg cached = guiOnly ? null : BG_CACHE.get(cacheKey);

		RecipeExportRenderer.Rendered clean = RecipeExportRenderer.render(layout, true, warmup);
		String bgKey = storeImage(collector.assets(), clean.image());
		if (bgKey != null && !bgKey.isBlank()) {
			record.background = bgKey;
		}
		// 动图由该布局的第一条配方采得，只挂给该布局的第一条配方
		if (cached != null && cached.anim != null && !cached.anim.isBlank()
				&& animAttached.add(cacheKey)) {
			record.backgroundAnim = cached.anim;
			record.backgroundFrames = cached.frames;
			bgCacheHits++;
		}
		if (!guiOnly && record.background != null) {
			BG_CACHE.put(cacheKey, new CachedBg(record.background,
					record.backgroundAnim, record.backgroundFrames,
					hashImage(clean.image())));
		}
		// 文字层不生成：本分支没有 GuiGraphics，无法拦截 drawString，
		// 文字会直接画进底图（已在报告里注明该降级）。
		int i = 0;
		for (RecipeExportSupport.SlotBounds slot : clean.slots()) {
			boolean out = i < roleOut.size() && roleOut.get(i);
			record.slots.add(new RecipeSlot(
					out ? RecipeSlot.ROLE_OUTPUT : RecipeSlot.ROLE_INPUT,
					i, slot.x(), slot.y(), slot.width(), slot.height(),
					i < itemIds.size() ? itemIds.get(i) : null,
					i < itemNames.size() ? itemNames.get(i) : null,
					i < itemCounts.size() ? itemCounts.get(i) : 1));
			i++;
		}

		// 4) 组装输入/输出，图标用第 3 步算好的键
		int[] vi = {0};
		for (IRecipeSlotView view : layout.getRecipeSlotsView().getSlotViews()) {
			int index = vi[0]++;
			Optional<ItemStack> stack = view.getDisplayedItemStack().filter(s -> !s.isEmpty());
			String fluidId = null;
			int fluidAmt = 0;
			if (stack.isEmpty()) {
				IJeiFluidIngredient fi = fluidOf(view);
				if (fi == null) {
					continue;
				}
				fluidId = Registry.FLUID.getKey(fi.getFluid()).toString();
				fluidAmt = (int) fi.getAmount();
			}
			if (index < roleOut.size() && roleOut.get(index)) {
				RecipeOutput out = new RecipeOutput();
				if (stack.isPresent()) {
					out.registerName = Registry.ITEM.getKey(stack.get().getItem()).toString();
					out.name = displayName(stack.get());
					out.englishName = englishName(stack.get());
					out.count = stack.get().getCount();
					out.icon32 = index < icons.size() ? icons.get(index) : "";
				} else {
					out.fluid = fluidId;
					out.amount = fluidAmt;
					out.name = fluidId;
					out.icon32 = index < icons.size() ? icons.get(index) : "";
					out.variant = fluidVariantOf(view);
				}
				record.outputs.add(out);
			} else {
				RecipeInput input = new RecipeInput();
				input.slot = index;
				if (stack.isPresent()) {
					input.registerName = Registry.ITEM.getKey(stack.get().getItem()).toString();
					input.name = displayName(stack.get());
					input.englishName = englishName(stack.get());
					input.count = stack.get().getCount();
					input.icon32 = index < icons.size() ? icons.get(index) : "";
				} else {
					input.kind = RecipeInput.KIND_FLUID;
					input.fluid = fluidId;
					input.amount = fluidAmt;
					input.icon32 = index < icons.size() ? icons.get(index) : "";
					input.variant = fluidVariantOf(view);
				}
				if (stack.isPresent()) {
					java.util.List<String> candidates = new java.util.ArrayList<>();
					for (ITypedIngredient<?> typed : view.getAllIngredients().toList()) {
						if (typed != null && typed.getIngredient() instanceof ItemStack is
								&& !is.isEmpty()) {
							String cid = Registry.ITEM.getKey(is.getItem()).toString();
							if (!candidates.contains(cid)) {
								candidates.add(cid);
							}
						}
					}
					// 本分支的 IRecipeSlotView 带 tag 信息：命中标签且候选多于一格才算"任一物品"
					view.getTagKey().ifPresent(tag -> {
						input.tag = tag.location().toString();
						if (candidates.size() > 1) {
							input.kind = RecipeInput.KIND_TAG;
						}
					});
					if (candidates.size() > 1 && input.tag.isEmpty()) {
						input.kind = RecipeInput.KIND_ANY;
					}
					if (candidates.size() > 1) {
						input.candidates.addAll(candidates);
					}
				}
				record.inputs.add(input);
			}
		}
		// 稳定 id：基于内容签名而不是对象 hashCode（后者跨运行会变）
		StringBuilder sig = new StringBuilder();
		record.inputs.forEach(in -> sig.append("i:").append(in.kind).append('/')
				.append(in.registerName).append('/').append(in.fluid).append('/')
				.append(in.tag).append('x').append(in.count).append('/')
				.append(in.variant).append(';'));
		record.outputs.forEach(out -> sig.append("o:").append(out.registerName).append('/')
				.append(out.fluid).append('x').append(out.count).append('/')
				.append(out.variant).append(';'));
		if (record.type == null || record.type.isBlank()) {
			record.type = category.getRecipeType().getUid().toString();
		}
		record.recipeId = category.getRecipeType().getUid() + "#"
				+ Hashes.sha256Hex(sig.toString()).substring(0, 8);
		record.raw = rawOf(recipe);
		// 合成机器来源：类别 uid 的命名空间即所属模组，写进 machine 字段
		try {
			ResourceLocation uid = category.getRecipeType().getUid();
			MachineRef machine = new MachineRef();
			machine.categoryId = uid.toString();
			machine.namespace = uid.getNamespace();
			machine.source = MachineRef.sourceOf(machine.namespace);
			machine.linked = allowedNamespaces.contains(machine.namespace);
			machine.modName = FabricLoader.getInstance()
					.getModContainer(machine.namespace)
					.map(c -> c.getMetadata().getName()).orElse(machine.namespace);
			if (category.getTitle() != null) {
				machine.name = category.getTitle().getString();
			}
			record.machine = machine;
			// 催化物：这个配方能在哪些机器/方块上做（JEI 的 catalyst 列表）
			try {
				IJeiRuntime rt = runtime();
				if (rt != null) {
					List<String> catalysts = rt.getRecipeManager()
							.createRecipeCatalystLookup(category.getRecipeType())
							.getItemStack()
							.map(s -> Registry.ITEM.getKey(s.getItem()).toString())
							.distinct()
							.toList();
					machine.catalysts.addAll(catalysts);
				}
			} catch (Throwable ignored) {
			}
		} catch (Throwable ignored) {
		}
		fillFromRaw(record);
		if (!keep(record)) {
			return null;
		}
		return record;
	}

	private boolean matches(String id) {
		return namespace.isBlank() || (id != null && id.startsWith(namespace + ":"));
	}

	/**
	 * 规则：产出物必须命中目标命名空间才导出；没有产出物的配方一律不导出
	 * （它们无法满足"产出物含有目标模组物品"这条判据）。
	 */
	private boolean keep(RecipeRecord record) {
		String catId = record.recipeId.split("#")[0];
		// 只保留原版合成逻辑与目标模组自己的合成逻辑，其它模组的机器不导出
		String catNs = catId.contains(":") ? catId.substring(0, catId.indexOf(':')) : catId;
		if (!catNs.equals("minecraft") && !catNs.equals(namespace) && !allowedNamespaces.contains(catNs)) {
			skipped++;
			return false;
		}
		if ("minecraft:anvil".equals(catId)) {
			skipped++;
			return false;
		}
		if (record.outputs.isEmpty()) {
			return false;
		}
		for (RecipeOutput target : record.outputs) {
			if (matches(target.registerName)) {
				record.targets.add(target.registerName);
			}
		}
		if (namespace.isBlank()) {
			return true;
		}
		for (RecipeOutput output : record.outputs) {
			if (matches(output.registerName)) {
				return true;
			}
			if (output.fluid != null && !output.fluid.isBlank() && matches(output.fluid)) {
				return true;
			}
		}
		return false;
	}

	/** 一条待处理配方（无渲染，可提前枚举）。 */
	public record Entry(IRecipeCategory<?> category, Object recipe) {
	}

	/** 仅枚举，不做任何渲染；用于分帧导出。 */
	@SuppressWarnings({"unchecked", "rawtypes"})
	public java.util.List<Entry> enumerate(int limit) {
		java.util.List<Entry> out = new java.util.ArrayList<>();
		IJeiRuntime rt = runtime();
		if (rt == null) {
			return out;
		}
		IRecipeManager manager = rt.getRecipeManager();
		if (!catLogDone) {
			catLogDone = true;
			ExporterLog.LOG.info("JEI 类别清单: {}",
					manager.createRecipeCategoryLookup().includeHidden().get()
							.map(c -> c.getRecipeType().getUid().toString())
							.sorted().toList());
		}
		int catTotal = 0;
		int scanned = 0;
		int catAllowed = 0;
		for (IRecipeCategory<?> category : manager.createRecipeCategoryLookup()
				.includeHidden().get().toList()) {
			catTotal++;
			if (limit > 0 && out.size() >= limit) {
				break;
			}
			// 前置过滤 1：类别命名空间既非原版也非目标模组 → 整类跳过，不渲染
			String uid = category.getRecipeType().getUid().toString();
			String catNs = uid.contains(":") ? uid.substring(0, uid.indexOf(':')) : uid;
			boolean vanillaCat = catNs.equals("minecraft");
			if (!vanillaCat && !catNs.equals(namespace) && !allowedNamespaces.contains(catNs)) {
				skipped++;
				continue;
			}
			catAllowed++;
			java.util.List<?> recipes = manager.createRecipeLookup((RecipeType) category.getRecipeType())
					.includeHidden().get().toList();
			ExporterLog.LOG.info("CAT|{}|{}", uid, recipes.size());
			boolean guiOnly = RecipeExportApi.guisOnly();
			if (guiOnly) {
				Object picked = null;
				for (Object candidate : recipes) {
					Boolean hit = producesTarget(candidate);
					if (hit == null ? catNs.equals(namespace) : hit) {
						picked = candidate;
						break;
					}
				}
				if (picked != null) {
					out.add(new Entry(category, picked));
				}
				continue;
			}
			for (Object recipe : recipes) {
				if (limit > 0 && out.size() >= limit) {
					break;
				}
				// 前置过滤 2：产出物必须属于目标模组的物品集（所有类别都适用）
				scanned++;
				Boolean hit = producesTarget(recipe);
				if (hit != null && !hit) {
					skipped++;
					continue;
				}
				if (hit == null && !catNs.equals(namespace)) {
					// 拿不到产出时只放行本模组自己的类别
					skipped++;
					continue;
				}
				out.add(new Entry(category, recipe));
			}
		}
		ExporterLog.LOG.info(
				"枚举：类别 {}，放行 {}，扫过配方 {}，进入渲染 {}（guiOnly={}，联动={}）",
				catTotal, catAllowed, scanned, out.size(),
				RecipeExportApi.guisOnly(), allowedNamespaces);
		return out;
	}

	/** 渲染并映射单条配方；失败返回 null。 */
	@SuppressWarnings({"unchecked", "rawtypes"})
	public boolean renderOne(Object entryObj, RecipeCollector collector) {
		try {
			Entry entry = (Entry) entryObj;
			IJeiRuntime rt = runtime();
			if (rt == null) {
				return false;
			}
			Optional<?> opt = rt.getRecipeManager().createRecipeLayoutDrawable(
					(IRecipeCategory) entry.category(), entry.recipe(),
					rt.getJeiHelpers().getFocusFactory().getEmptyFocusGroup());
			if (opt.isEmpty()) {
				ExporterLog.LOG.warn("布局不可用: {}", entry.category().getRecipeType().getUid());
				return false;
			}
			IRecipeLayoutDrawable<?> layout = (IRecipeLayoutDrawable<?>) opt.get();
			RecipeRecord record = build(entry.category(), entry.recipe(), layout, collector);
			if (record == null) {
				return false;
			}
			collector.accept(record);
			return true;
		} catch (Throwable t) {
			failed++;
			return false;
		}
	}

	/** 该槽位的物品是否属于"只是变体"的标签（锻造纹饰）。 */
	private static boolean isVariantOnly(IRecipeSlotView view) {
		Optional<ItemStack> st = view.getDisplayedItemStack();
		if (st.isEmpty() || st.get().isEmpty()) {
			return false;
		}
		return st.get().getTags()
				.anyMatch(tag -> VARIANT_TAGS.contains(tag.location().toString()));
	}

	/** 流体槽位里第一个非空的流体材料（1.19.4 的 Fabric 流体材料没有 FluidVariant）。 */
	private static IJeiFluidIngredient fluidOf(IRecipeSlotView view) {
		for (ITypedIngredient<?> typed : view.getAllIngredients().toList()) {
			if (typed != null && typed.getIngredient() instanceof IJeiFluidIngredient fi
					&& fi.getFluid() != null) {
				return fi;
			}
		}
		return null;
	}

	/** 流体变体标识：取该槽位流体材料的 NBT。 */
	private static String fluidVariantOf(IRecipeSlotView view) {
		IJeiFluidIngredient fi = fluidOf(view);
		if (fi == null) {
			return "";
		}
		return fi.getTag().map(net.minecraft.nbt.CompoundTag::toString).orElse("");
	}

	/** 图案键：类别 + 尺寸 + 被填充的槽位序号。与像素无关，动画类也稳定。 */
	private static String patternKey(String uid, IRecipeLayoutDrawable<?> layout) {
		StringBuilder sb = new StringBuilder(uid).append('|')
				.append(layout.getRect().getWidth()).append('x')
				.append(layout.getRect().getHeight()).append('|');
		int index = 0;
		try {
			for (IRecipeSlotView view : layout.getRecipeSlotsView().getSlotViews()) {
				// isEmpty() 基于配方材料本身，不依赖是否已渲染
				if (!view.isEmpty()) {
					sb.append(index).append(',');
				}
				index++;
			}
		} catch (Throwable ignored) {
			// 取不到就退回只看尺寸
		}
		return sb.toString();
	}

	/** 槽位布局指纹：同类别不同配方的格子排布可能不同，缓存必须按它区分。 */
	private static String slotSignature(IRecipeLayoutDrawable<?> layout) {
		try {
			StringBuilder sb = new StringBuilder();
			for (IRecipeSlotView view : layout.getRecipeSlotsView().getSlotViews()) {
				if (view instanceof mezz.jei.api.gui.ingredient.IRecipeSlotDrawable d) {
					net.minecraft.client.renderer.Rect2i r = d.getRect();
					sb.append(r.getX()).append(',').append(r.getY())
							.append(',').append(r.getWidth()).append('x').append(r.getHeight()).append(';');
				}
			}
			return Integer.toHexString(sb.toString().hashCode());
		} catch (Throwable t) {
			return "?";
		}
	}

	// ---- 跨帧采集：动图由类别按 tick/墙钟驱动，必须跨渲染帧采 ----

	private Object animEntry;
	private IRecipeLayoutDrawable<?> animLayout;
	private java.util.List<byte[]> animFramePng;
	private java.util.List<String> animSigs;
	private final java.util.Set<String> animSeenSigs = new java.util.HashSet<>();
	private BufferedImage animLastImage;
	private double animMaxDiffRatio;
	private BufferedImage animFirstImage;
	private double animMaxDiffFromFirst;
	private boolean animCoherentChange;
	private double animSavedDiff;
	private int[] animChangeCounts;
	private int animWidth;
	private int animHeight;
	private long animLastSample;
	private boolean animPeriodic = true;
	private String animCacheKey;
	private int animSamples;
	private long animStart;

	@Override
	public String scanPattern(Object entryObj, AssetTable assets) {
		try {
			Entry entry = (Entry) entryObj;
			IJeiRuntime rt = runtime();
			if (rt == null) {
				return null;
			}
			Optional<?> opt = rt.getRecipeManager().createRecipeLayoutDrawable(
					(IRecipeCategory) entry.category(), entry.recipe(),
					rt.getJeiHelpers().getFocusFactory().getEmptyFocusGroup());
			if (opt.isEmpty()) {
				return null;
			}
			return patternKey(entry.category().getRecipeType().getUid().toString(),
					(IRecipeLayoutDrawable<?>) opt.get());
		} catch (Throwable t) {
			return null;
		}
	}

	@Override
	public String categoryIdOf(Object entryObj) {
		try {
			return ((Entry) entryObj).category().getRecipeType().getUid().toString();
		} catch (Throwable t) {
			return null;
		}
	}

	@Override
	public double captureFraction() {
		if (animEntry == null || animStart == 0L) {
			return 0.0;
		}
		long ms = (System.nanoTime() - animStart) / 1_000_000L;
		return Math.min(1.0, ms / 60_000.0);
	}

	@Override
	public String categoryKeyOf(Object entryObj) {
		try {
			Entry entry = (Entry) entryObj;
			IJeiRuntime rt = runtime();
			if (rt == null) {
				return null;
			}
			Optional<?> opt = rt.getRecipeManager().createRecipeLayoutDrawable(
					(IRecipeCategory) entry.category(), entry.recipe(),
					rt.getJeiHelpers().getFocusFactory().getEmptyFocusGroup());
			if (opt.isEmpty()) {
				return null;
			}
			IRecipeLayoutDrawable<?> layout = (IRecipeLayoutDrawable<?>) opt.get();
			return entry.category().getRecipeType().getUid() + "|"
					+ layout.getRect().getWidth() + "x" + layout.getRect().getHeight()
					+ "|" + slotSignature(layout);
		} catch (Throwable t) {
			return null;
		}
	}

	@Override
	public boolean supportsFrames() {
		return true;
	}

	@Override
	public boolean beginFrames(Object entryObj, RecipeCollector collector) {
		animEntry = null;
		animLayout = null;
		animFramePng = null;
		try {
			Entry entry = (Entry) entryObj;
			IJeiRuntime rt = runtime();
			if (rt == null) {
				return true;
			}
			Optional<?> opt = rt.getRecipeManager().createRecipeLayoutDrawable(
					(IRecipeCategory) entry.category(), entry.recipe(),
					rt.getJeiHelpers().getFocusFactory().getEmptyFocusGroup());
			if (opt.isEmpty()) {
				return true;
			}
			IRecipeLayoutDrawable<?> layout = (IRecipeLayoutDrawable<?>) opt.get();
			String cacheKey = patternKey(entry.category().getRecipeType().getUid().toString(), layout);
			// 阶段 A 期间：先用静态渲染盘点图案（不采动画），采到新图案才开始采
			if (RecipeExportApi.backgroundPhase()) {
				boolean skip = animFor.contains(cacheKey) || !animAttempted.add(cacheKey);
				if (skip) {
					// 跳过采集也必须登记缓存，否则导出阶段会认为是新图案又采一遍
					if (!BG_CACHE.containsKey(cacheKey)) {
						RecipeExportRenderer.Rendered still =
								RecipeExportRenderer.render(layout, true, 20);
						String stillKey = storeImage(collector.assets(), still.image());
						BG_CACHE.put(cacheKey, new CachedBg(stillKey, "", 0, ""));
					}
					return true;
				}
			}
			CachedBg known = BG_CACHE.get(cacheKey);
			if (!guiOnlyMode() && known != null) {
				if (known.anim == null || known.anim.isBlank()) {
					renderOne(entryObj, collector);
					return true;
				}
				if (animFor.contains(cacheKey)) {
					renderOne(entryObj, collector);
					return true;
				}
			}
			ExporterLog.LOG.info("ANIMCAP|{}|{}", cacheKey, animFor.size());
			if (!RecipeExportApi.animatedEnabled()
					&& !RecipeExportApi.isForceAnimated("",
							entry.category().getRecipeType().getUid().toString())) {
				// 未启用动图导出：直接渲染一帧静态底图
				renderOne(entryObj, collector);
				return true;
			}
			animCacheKey = cacheKey;
			RecipeExportRenderer.Rendered first = RecipeExportRenderer.render(layout, true, 20);
			animEntry = entryObj;
			animLayout = layout;
			animFramePng = new java.util.ArrayList<>();
			animSigs = new java.util.ArrayList<>();
			animSeenSigs.clear();
			animLastImage = null;
			mezz.jei.common.export.ExportClock.reset();
			animMaxDiffRatio = 0.0;
			animFirstImage = null;
			animMaxDiffFromFirst = 0.0;
			animCoherentChange = false;
			animChangeCounts = null;
			animSavedDiff = 0.0;
			byte[] firstPng = toPng(first.image());
			animFramePng.add(firstPng);
			animFirstImage = first.image();
			animSeenSigs.add(coarseSig(first.image()));
			animSigs.add(coarseSig(first.image()));
			animWidth = first.image().getWidth();
			animHeight = first.image().getHeight();
			animPeriodic = true;
			animSamples = 0;
			animStart = System.nanoTime();
			return false;
		} catch (Throwable t) {
			return true;
		}
	}

	@Override
	public boolean nextFrame(RecipeCollector collector) {
		if (animEntry == null || animLayout == null || animFramePng == null) {
			return true;
		}
		try {
			long now = System.nanoTime();
			long elapsedMs = (now - animStart) / 1_000_000L;
			// 快进时钟下每帧代表 1 秒，真实等待不必超过 8 秒
			long capMs = fastJeiClock ? 8000L : 30_000L;
			if (now - animLastSample < 45_000_000L) {
				if (elapsedMs >= capMs) {
					finishFrames(collector);
					return true;
				}
				return false;
			}
			animLastSample = now;

			if (fastJeiClock) {
				// JEI 官方动画（IDrawableAnimated）走 TickTimer，可被拨快
				mezz.jei.common.export.ExportClock.advance(1000L);
				if (animFramePng != null && animFramePng.size() >= 120) {
					finishFrames(collector);
					return true;
				}
			}
			RecipeExportRenderer.Rendered next = RecipeExportRenderer.render(animLayout, true, 20);
			byte[] png = toPng(next.image());
			BufferedImage prevImage = animLastImage;
			animLastImage = next.image();
			int changed = diffPixels(prevImage, next.image());
			int totalPx = Math.max(1, next.image().getWidth() * next.image().getHeight());
			if (changed != Integer.MAX_VALUE) {
				animMaxDiffRatio = Math.max(animMaxDiffRatio, changed / (double) totalPx);
			}
			int vsFirst = diffPixels(animFirstImage, next.image());
			if (vsFirst != Integer.MAX_VALUE) {
				animMaxDiffFromFirst = Math.max(animMaxDiffFromFirst,
						vsFirst / (double) totalPx);
			}
			if (!animCoherentChange && hasCoherentChange(animFirstImage, next.image())) {
				animCoherentChange = true;
			}
			accumulateChanges(prevImage, next.image());
			boolean diffGrew = animMaxDiffFromFirst > animSavedDiff + 1e-5;
			if (diffGrew) {
				animSavedDiff = animMaxDiffFromFirst;
			}
			boolean frameWorthSaving = prevImage == null
					|| diffGrew
					|| hasCoherentChange(prevImage, next.image())
					|| hasRepeatedChange()
					|| hasCoherentChange(animFirstImage, next.image());
			String sig = frameWorthSaving ? coarseSig(next.image())
					: (animSigs.isEmpty() ? "" : animSigs.get(animSigs.size() - 1));
			animSeenSigs.add(sig);
			animSamples++;
			// 静态判定：至少观察 3 秒，且相对首帧的变化始终很小 → 静态
			if (elapsedMs >= 3000 && animSamples >= 12 && animMaxDiffFromFirst < 0.01) {
				finishFrames(collector);
				return true;
			}
			if (sig.equals(animSigs.get(animSigs.size() - 1))) {
				if (elapsedMs >= capMs) {
					finishFrames(collector);
					return true;
				}
				return false;
			}
			animFramePng.add(png);
			animSigs.add(sig);

			// 回到首帧 = 完整周期（至少 20 帧才认）
			if (animFramePng.size() >= 20 && animSigs.get(0).equals(sig)) {
				finishFrames(collector);
				return true;
			}
			// 30 秒仍未回归 → 非周期（连续推进类），走固定窗口
			if (elapsedMs >= capMs) {
				animPeriodic = false;
				finishFrames(collector);
				return true;
			}
			return false;
		} catch (Throwable t) {
			finishFrames(collector);
			return true;
		}
	}

	private int framesLogged;

	private void finishFrames(RecipeCollector collector) {
		try {
			if (framesLogged < 8 && animFramePng != null) {
				framesLogged++;
				ExporterLog.LOG.info("跨帧采集：{} 帧（{}）", animFramePng.size(),
						((Entry) animEntry).category().getRecipeType().getUid());
			}
			Entry entry = (Entry) animEntry;
			if (RecipeExportApi.backgroundPhase()) {
				storeBackgroundOnly(collector, entry);
				return;
			}
			RecipeRecord record = build(entry.category(), entry.recipe(), animLayout, collector);
			if (record == null) {
				return;
			}
			if (animFramePng != null && animFramePng.size() >= 2) {
				int total;
				if (animPeriodic) {
					// 末尾那帧等于首帧，去掉后循环才无缝
					total = animFramePng.size() > 1 ? animFramePng.size() - 1 : animFramePng.size();
				} else {
					total = Math.min(1200, animFramePng.size());
				}
				java.util.List<BufferedImage> outFrames = new java.util.ArrayList<>(total);
				for (int idx = 0; idx < total && idx < animFramePng.size(); idx++) {
					try {
						outFrames.add(javax.imageio.ImageIO.read(
								new java.io.ByteArrayInputStream(animFramePng.get(idx))));
					} catch (Exception ignored) {
						// 单帧解不开就跳过
					}
				}
				// 合并相邻相同帧：丢弃重复画面，把时长累加到前一帧
				java.util.List<byte[]> merged = new java.util.ArrayList<>();
				java.util.List<Integer> delays = new java.util.ArrayList<>();
				byte[] prevPng = null;
				for (byte[] png : animFramePng) {
					if (prevPng != null && java.util.Arrays.equals(prevPng, png)) {
						int last = delays.size() - 1;
						delays.set(last, delays.get(last) + FRAME_DELAY_MS);
					} else {
						merged.add(png);
						delays.add(FRAME_DELAY_MS);
					}
					prevPng = png;
				}
				byte[] gif = merged.size() >= 2 ? GifEncoder.encodeFromPngs(merged, delays) : null;
				if (gif != null) {
					String animKey = storeBigBytes(collector.assets(), gif, "gif",
							RecipeAsset.TYPE_BACKGROUND, animWidth, animHeight);
					if (animKey != null && !animKey.isBlank()) {
						record.backgroundAnim = animKey;
						record.backgroundFrames = outFrames.size();
					}
				}
			}
			collector.accept(record);
		} catch (Throwable ignored) {
			// 单段失败不影响整体
		} finally {
			// 立刻释放本段帧缓存：图案累积起来会吃光堆内存
			animFramePng = null;
			animSigs = null;
			animEntry = null;
			animLayout = null;
		}
	}

	/** 阶段 A：只把底图（首帧 PNG + 动图 GIF）写进资产与缓存，不产出记录。 */
	private void storeBackgroundOnly(RecipeCollector collector, Entry entry) {
		try {
			if (animFramePng == null || animFramePng.isEmpty()) {
				return;
			}
			String cacheKey = patternKey(entry.category().getRecipeType().getUid().toString(),
					animLayout);
			BufferedImage first = javax.imageio.ImageIO.read(
					new java.io.ByteArrayInputStream(animFramePng.get(0)));
			String bgKey = "";
			if (first != null) {
				byte[] png = ImageUtil.png(first);
				bgKey = storeBigBytesWithKey(collector.assets(), "bg:" + pixelHash(first),
						png, "png", RecipeAsset.TYPE_BACKGROUND,
						first.getWidth(), first.getHeight());
			}
			String animKey = "";
			int frames = 0;
			if (animFramePng.size() >= 2) {
				java.util.List<byte[]> merged = new java.util.ArrayList<>();
				java.util.List<Integer> delays = new java.util.ArrayList<>();
				byte[] prevPng = null;
				for (byte[] png : animFramePng) {
					if (prevPng != null && java.util.Arrays.equals(prevPng, png)) {
						int last = delays.size() - 1;
						delays.set(last, delays.get(last) + FRAME_DELAY_MS);
					} else {
						merged.add(png);
						delays.add(FRAME_DELAY_MS);
					}
					prevPng = png;
				}
				byte[] gif = merged.size() >= 2 ? GifEncoder.encodeFromPngs(merged, delays) : null;
				if (gif != null && gif.length > 0) {
					animKey = storeBigBytes(collector.assets(), gif, "gif",
							RecipeAsset.TYPE_BACKGROUND, animWidth, animHeight);
					frames = animFramePng.size();
				}
			}
			dumpDebugPair(bgKey);
			ExporterLog.LOG.info("BGDEC|{}|anim={}|frames={}|maxDiffFirst={}",
					bgKey, animKey == null || animKey.isBlank() ? "none" : animKey, frames,
					String.format("%.5f", animMaxDiffFromFirst));
			BG_CACHE.put(cacheKey, new CachedBg(bgKey, animKey, frames, ""));
			if (animKey != null && !animKey.isBlank()) {
				animFor.add(cacheKey);
				categoryAnimated.put(entry.category().getRecipeType().getUid().toString(), true);
			}
		} catch (Throwable ignored) {
			// 单类别失败不影响整体
		}
	}

	/** 大图（底图 PNG/GIF）直接落盘，资产表只留路径，避免长时间导出把堆吃满。 */
	private static String storeBigBytes(AssetTable assets, byte[] bytes, String ext,
										String type, int width, int height) {
		return storeBigBytesWithKey(assets, null, bytes, ext, type, width, height);
	}

	/** 指定键写入大图：键由调用方决定（例如像素哈希），便于跨编码去重。 */
	private static String storeBigBytesWithKey(AssetTable assets, String forcedKey,
											   byte[] bytes, String ext, String type, int width, int height) {
		try {
			String key = forcedKey != null && !forcedKey.isBlank() ? forcedKey
					: "bg:" + Hashes.sha256Hex(bytes).substring(0, 16);
			java.nio.file.Path root = RecipeExportApi.outputRoot();
			String rel = "";
			if (root != null) {
				String ns = RecipeExportApi.exportNamespace();
				java.nio.file.Path dir = root.resolve(ns == null ? "" : ns).resolve("guis");
				java.nio.file.Files.createDirectories(dir);
				String fileName = key.replaceAll("[^A-Za-z0-9_-]", "_") + "." + ext;
				java.nio.file.Files.write(dir.resolve(fileName), bytes);
				rel = "guis/" + fileName;
			}
			if (wroteOnce == 0) {
				wroteOnce = 1;
				ExporterLog.LOG.info("WRITE|root={}|ns={}|rel={}",
						root == null ? "null" : root.toString(),
						RecipeExportApi.exportNamespace(), rel);
			}
			assets.add(new RecipeAsset(key, type, width, height, "", rel));
			return key;
		} catch (Throwable t) {
			return "";
		}
	}

	/** 流体静态平面图标：复用导出机的流体渲染。 */
	private static String storeFluidIcon(AssetTable assets, IJeiFluidIngredient fi, int size) {
		try {
			Fluid fluid = fi.getFluid();
			ResourceLocation id = Registry.FLUID.getKey(fluid);
			Target target = Target.fluid(id, fluid);
			fillFluidTarget(target, fluid);
			BufferedImage image = FluidIconRenderer.renderFlat(target, size);
			if (image == null) {
				ExporterLog.LOG.warn("FICON|{}|renderFlat=null|still={}|flow={}",
						id, target.stillTexture, target.flowingTexture);
				return "";
			}
			return storePng(assets, image, size);
		} catch (Throwable t) {
			ExporterLog.LOG.warn("FICON|exception|{}", t.toString());
			return "";
		}
	}

	/** 流体动图：贴图本身有动画时才有（平面）。 */
	private static String storeFluidAnimIcon(AssetTable assets, IJeiFluidIngredient fi, int size) {
		try {
			Fluid fluid = fi.getFluid();
			ResourceLocation id = Registry.FLUID.getKey(fluid);
			Target target = Target.fluid(id, fluid);
			fillFluidTarget(target, fluid);
			AnimatedIconRenderer.AnimatedIcon anim = FluidCubeAnimator.renderFlat(target, size);
			return anim == null ? "" : storeGif(assets, anim.frames, anim.delaysMillis);
		} catch (Throwable t) {
			return "";
		}
	}

	/**
	 * 1.19.4 的 Fabric 还没有 FluidVariantRendering：只能问 FluidRenderHandler 要精灵名与 tint。
	 */
	private static void fillFluidTarget(Target target, Fluid fluid) {
		try {
			FluidRenderHandler handler = FluidRenderHandlerRegistry.INSTANCE.get(fluid);
			if (handler == null) {
				return;
			}
			TextureAtlasSprite[] sprites = handler.getFluidSprites(null, null,
					fluid.defaultFluidState());
			if (sprites != null && sprites.length > 0 && sprites[0] != null) {
				target.stillTexture = sprites[0].getName();
			}
			if (sprites != null && sprites.length > 1 && sprites[1] != null) {
				target.flowingTexture = sprites[1].getName();
			}
			int color = handler.getFluidColor(null, null, fluid.defaultFluidState());
			if (color >= 0) {
				// 部分处理器（如原版水）只返回 RGB，补齐不透明 alpha
				target.fluidColor = (color & 0xFF000000) == 0 ? color | 0xFF000000 : color;
			}
		} catch (Throwable ignored) {
			// 取不到就留空，renderFlat 会退回纯色块
		}
	}

	/** 物品动图图标：复用导出机的 AnimatedIconRenderer。 */
	private static String storeItemAnimIcon(AssetTable assets, ItemStack stack, int size) {
		try {
			StringBuilder reason = new StringBuilder();
			AnimatedIconRenderer.AnimatedIcon anim =
					AnimatedIconRenderer.render(stack, size, reason);
			return anim == null ? "" : storeGif(assets, anim.frames, anim.delaysMillis);
		} catch (Throwable t) {
			return "";
		}
	}

	private static String storePng(AssetTable assets, BufferedImage image, int size)
			throws java.io.IOException {
		byte[] png = ImageUtil.png(image);
		String key = "icon:" + Hashes.sha256Hex(png).substring(0, 16);
		assets.add(new RecipeAsset(key, RecipeAsset.TYPE_ICON, size, size,
				java.util.Base64.getEncoder().encodeToString(png)));
		return key;
	}

	private static String storeGif(AssetTable assets, List<BufferedImage> frames,
								   List<Integer> delays) throws java.io.IOException {
		if (frames == null || frames.size() < 2) {
			return "";
		}
		byte[] gif = ImageUtil.gif(frames, delays);
		if (gif == null || gif.length == 0) {
			return "";
		}
		String key = "icon:" + Hashes.sha256Hex(gif).substring(0, 16);
		assets.add(new RecipeAsset(key, RecipeAsset.TYPE_ICON,
				frames.get(0).getWidth(), frames.get(0).getHeight(),
				java.util.Base64.getEncoder().encodeToString(gif)));
		return key;
	}

	/** 渲染物品图标并登记成资产，返回键；失败返回空串。 */
	private static String storeIcon(AssetTable assets, ItemStack stack, int size) {
		try {
			// JEI 的离屏渲染会把光照切成 GUI 平面光；不恢复 3D 物品光照，
			// ItemIconRenderer 画出来是全透明
			Lighting.setupFor3DItems();
			BufferedImage image = ItemIconRenderer.render(stack, size);
			if (image == null) {
				ExporterLog.LOG.warn("JEI 图标渲染返回 null: {}", stack.getItem().toString());
				return "";
			}
			return storePng(assets, image, image.getWidth());
		} catch (Throwable t) {
			ExporterLog.LOG.warn("JEI 图标渲染失败: {}", t.toString());
			return "";
		}
	}

	/** 统计每个像素在本次观察中"变化"的次数：反复变化的才是动画，噪声是随机的。 */
	private void accumulateChanges(BufferedImage a, BufferedImage b) {
		if (a == null || b == null || a.getWidth() != b.getWidth()
				|| a.getHeight() != b.getHeight()) {
			return;
		}
		int w = a.getWidth();
		int h = a.getHeight();
		if (animChangeCounts == null || animChangeCounts.length != w * h) {
			animChangeCounts = new int[w * h];
		}
		int[] pa = a.getRGB(0, 0, w, h, null, 0, w);
		int[] pb = b.getRGB(0, 0, w, h, null, 0, w);
		for (int i = 0; i < pa.length; i++) {
			int x = pa[i];
			int y = pb[i];
			if (x == y) {
				continue;
			}
			int da = Math.abs(((x >> 24) & 0xFF) - ((y >> 24) & 0xFF));
			int dr = Math.abs(((x >> 16) & 0xFF) - ((y >> 16) & 0xFF));
			int dg = Math.abs(((x >> 8) & 0xFF) - ((y >> 8) & 0xFF));
			int db = Math.abs((x & 0xFF) - (y & 0xFF));
			if (da > 2 || dr > 2 || dg > 2 || db > 2) {
				animChangeCounts[i]++;
			}
		}
	}

	/** 是否有像素反复变化（同一位置变化 >=3 次），这是动画而非噪声。 */
	private boolean hasRepeatedChange() {
		if (animChangeCounts == null) {
			return false;
		}
		for (int c : animChangeCounts) {
			if (c >= 3) {
				return true;
			}
		}
		return false;
	}

	/** 把首帧/末帧写到 debug 目录，便于离线判断"变化是噪声还是动画"。 */
	private void dumpDebugPair(String bgKey) {
		try {
			if (animLastImage == null || animFirstImage == null || bgKey == null) {
				return;
			}
			java.nio.file.Path root = RecipeExportApi.outputRoot();
			if (root == null) {
				return;
			}
			java.nio.file.Path dir = root.resolve("debug");
			java.nio.file.Files.createDirectories(dir);
			String name = bgKey.replaceAll("[^A-Za-z0-9_-]", "_");
			javax.imageio.ImageIO.write(animFirstImage, "png",
					dir.resolve(name + "_first.png").toFile());
			javax.imageio.ImageIO.write(animLastImage, "png",
					dir.resolve(name + "_last.png").toFile());
		} catch (Throwable ignored) {
			// 诊断失败不影响导出
		}
	}

	/** 是否存在"成块"的真实变化：2x2 内 4 个像素都超过容差才算。噪声凑不出来。 */
	private static boolean hasCoherentChange(BufferedImage a, BufferedImage b) {
		if (a == null || b == null || a.getWidth() != b.getWidth()
				|| a.getHeight() != b.getHeight()) {
			return true;
		}
		int w = a.getWidth();
		int h = a.getHeight();
		boolean[] mask = new boolean[w * h];
		int[] pa = a.getRGB(0, 0, w, h, null, 0, w);
		int[] pb = b.getRGB(0, 0, w, h, null, 0, w);
		for (int i = 0; i < pa.length; i++) {
			int x = pa[i];
			int y = pb[i];
			if (x == y) {
				continue;
			}
			int da = Math.abs(((x >> 24) & 0xFF) - ((y >> 24) & 0xFF));
			int dr = Math.abs(((x >> 16) & 0xFF) - ((y >> 16) & 0xFF));
			int dg = Math.abs(((x >> 8) & 0xFF) - ((y >> 8) & 0xFF));
			int db = Math.abs((x & 0xFF) - (y & 0xFF));
			mask[i] = (da > 8 || dr > 8 || dg > 8 || db > 8);
		}
		for (int y = 0; y < h - 1; y++) {
			for (int x = 0; x < w - 1; x++) {
				int i = y * w + x;
				if (mask[i] && mask[i + 1] && mask[i + w] && mask[i + w + 1]) {
					return true;
				}
			}
		}
		return false;
	}

	/** 像素哈希：同样的画面永远得到同一个键，不受 PNG 压缩差异影响。 */
	private static String pixelHash(BufferedImage image) {
		try {
			int w = image.getWidth();
			int h = image.getHeight();
			int[] px = image.getRGB(0, 0, w, h, null, 0, w);
			java.nio.ByteBuffer buf = java.nio.ByteBuffer.allocate(px.length * 4 + 8);
			buf.putInt(w).putInt(h);
			for (int p : px) {
				buf.putInt(p);
			}
			return Hashes.sha256Hex(buf.array()).substring(0, 16);
		} catch (Throwable t) {
			return null;
		}
	}

	/** 两帧之间不同的像素数量；用于"变化占比"与"相同帧合并"。 */
	private static int diffPixels(BufferedImage a, BufferedImage b) {
		if (a == null || b == null || a.getWidth() != b.getWidth() || a.getHeight() != b.getHeight()) {
			return Integer.MAX_VALUE;
		}
		int w = a.getWidth();
		int h = a.getHeight();
		int[] pa = a.getRGB(0, 0, w, h, null, 0, w);
		int[] pb = b.getRGB(0, 0, w, h, null, 0, w);
		int diff = 0;
		for (int i = 0; i < pa.length; i++) {
			int x = pa[i];
			int y = pb[i];
			if (x == y) {
				continue;
			}
			// 容差比较：抗锯齿/透明边缘常差 1~2 个色阶，不算真变化
			int da = Math.abs(((x >> 24) & 0xFF) - ((y >> 24) & 0xFF));
			int dr = Math.abs(((x >> 16) & 0xFF) - ((y >> 16) & 0xFF));
			int dg = Math.abs(((x >> 8) & 0xFF) - ((y >> 8) & 0xFF));
			int db = Math.abs((x & 0xFF) - (y & 0xFF));
			if (da > 8 || dr > 8 || dg > 8 || db > 8) {
				diff++;
			}
		}
		return diff;
	}

	/** 粗粒度签名：缩到 16x16 后比较，忽略渲染抖动等细微差异。 */
	private static String coarseSig(BufferedImage image) {
		try {
			int size = 16;
			int w = image.getWidth();
			int h = image.getHeight();
			byte[] buf = new byte[size * size * 3];
			int p = 0;
			for (int gy = 0; gy < size; gy++) {
				for (int gx = 0; gx < size; gx++) {
					int x = Math.min(w - 1, gx * w / size);
					int y = Math.min(h - 1, gy * h / size);
					int rgb = image.getRGB(x, y);
					buf[p++] = (byte) ((rgb >> 16) & 0xFF);
					buf[p++] = (byte) ((rgb >> 8) & 0xFF);
					buf[p++] = (byte) (rgb & 0xFF);
				}
			}
			StringBuilder sb = new StringBuilder(buf.length * 2);
			for (byte b : buf) {
				sb.append(Character.forDigit((b >> 4) & 0xF, 16));
				sb.append(Character.forDigit(b & 0xF, 16));
			}
			return sb.toString();
		} catch (Throwable t) {
			return "";
		}
	}

	/** 图像内容哈希，用于判断相邻帧是否相同。 */
	private static String hashImage(BufferedImage image) {
		try {
			java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
			javax.imageio.ImageIO.write(image, "png", out);
			return Hashes.sha256Hex(out.toByteArray()).substring(0, 16);
		} catch (Throwable t) {
			return String.valueOf(System.nanoTime());
		}
	}

	/** 转 PNG 字节：帧以压缩形式保存，长序列也不吃内存。 */
	private static byte[] toPng(BufferedImage image) {
		try {
			java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
			javax.imageio.ImageIO.write(image, "png", out);
			return out.toByteArray();
		} catch (Throwable t) {
			return new byte[0];
		}
	}

	/** 把图片存进资产表并返回键。 */
	private static String storeImage(AssetTable assets, BufferedImage image) {
		try {
			byte[] png = ImageUtil.png(image);
			String key = "bg:" + pixelHash(image);
			return storeBigBytesWithKey(assets, key, png, "png",
					RecipeAsset.TYPE_BACKGROUND, image.getWidth(), image.getHeight());
		} catch (Throwable t) {
			return "";
		}
	}

	/** 目标模组的物品 id 集合（导出开始算一次）。 */
	private java.util.Set<String> targetItems;

	private java.util.Set<String> targetItems() {
		if (targetItems != null) {
			return targetItems;
		}
		java.util.Set<String> set = new java.util.HashSet<>();
		for (net.minecraft.world.item.Item item : Registry.ITEM) {
			ResourceLocation key = Registry.ITEM.getKey(item);
			if (key != null && key.getNamespace().equals(namespace)) {
				set.add(key.toString());
			}
		}
		targetItems = set;
		return set;
	}

	private Boolean producesTarget(Object recipe) {
		try {
			Object raw = recipe;
			if (!(raw instanceof Recipe<?> r)) {
				return null;
			}
			Minecraft mc = Minecraft.getInstance();
			net.minecraft.client.server.IntegratedServer server = mc.getSingleplayerServer();
			if (server == null) {
				return null;
			}
			ItemStack result = r.getResultItem();
			if (result == null || result.isEmpty()) {
				return null;
			}
			String id = Registry.ITEM.getKey(result.getItem()).toString();
			return targetItems().contains(id);
		} catch (Throwable t) {
			return null;
		}
	}

	/** 诊断用：把配方输入物品拼成一行，便于定位被过滤的配方。 */
	private static String ingredientSummary(Object recipe) {
		try {
			Recipe<?> r = (Recipe<?>) recipe;
			java.util.List<String> ids = new java.util.ArrayList<>();
			for (Ingredient ing : r.getIngredients()) {
				for (ItemStack st : ing.getItems()) {
					ids.add(Registry.ITEM.getKey(st.getItem()).toString());
				}
			}
			return recipe.getClass().getSimpleName() + "|" + ids;
		} catch (Throwable t) {
			return String.valueOf(recipe);
		}
	}

	private static boolean guiOnlyMode() {
		return RecipeExportApi.guisOnly();
	}

	/** 缓存的底图（按类别 + 尺寸）。 */
	private static final class CachedBg {
		final String key;
		final String anim;
		final int frames;
		final String hash;

		CachedBg(String key, String anim, int frames, String hash) {
			this.key = key;
			this.anim = anim;
			this.frames = frames;
			this.hash = hash;
		}
	}

	private static final java.util.Map<String, CachedBg> BG_CACHE = new java.util.HashMap<>();
	/** 已挂过动图的布局键，保证每个布局只有一个配方带 GIF。 */
	private static final java.util.Set<String> animAttached = new java.util.HashSet<>();
	/** 类别是否已判定为静态。 */
	private static final java.util.Map<String, Boolean> categoryAnimated = new java.util.HashMap<>();
	/** 已经采过的图案键：同一图案键最多采一次。 */
	private static final java.util.Set<String> animAttempted = new java.util.HashSet<>();
	private static final java.util.Set<String> animFor = new java.util.HashSet<>();
	private static int wroteOnce;
	private static int bgCacheHits;

	/** -Dmeowarchive.fastJeiClock=true 时，按帧推进 JEI 动画时钟而不是等真实时间。 */
	private static final boolean fastJeiClock =
			Boolean.parseBoolean(System.getProperty("meowarchive.fastJeiClock", "false"));

	/** 每帧代表的时长：快进时钟下每帧推进 1 秒，GIF 也按 1 秒播。 */
	private static final int FRAME_DELAY_MS = fastJeiClock ? 1000 : 50;

	/** 导出开始时清缓存统计。 */
	static void resetBgCache() {
		BG_CACHE.clear();
		animAttached.clear();
		animFor.clear();
		animAttempted.clear();
		categoryAnimated.clear();
		bgCacheHits = 0;
	}

	private static final java.util.Map<String, String> LANG_CACHE = new java.util.HashMap<>();
	private static final java.util.Set<String> LANG_LOADED = new java.util.HashSet<>();

	/** 从物品所属命名空间的 en_us.json 取英文名；读不到就留空。 */
	private static String englishName(ItemStack stack) {
		String n = langName(stack, "en_us");
		return n == null ? "" : n;
	}

	/** 中文名缺失时退回英文名；两者都没有则留空。 */
	private static String displayName(ItemStack stack) {
		String zh = langName(stack, "zh_cn");
		if (zh != null && !zh.isBlank()) {
			return zh;
		}
		String en = langName(stack, "en_us");
		return en == null ? "" : en;
	}

	/** 从指定语言的 lang 文件取名字；没有返回 null。 */
	private static String langName(ItemStack stack, String lang) {
		try {
			ResourceLocation id = Registry.ITEM.getKey(stack.getItem());
			String ns = id.getNamespace();
			String cacheKey = ns + "/" + lang;
			if (LANG_LOADED.add(cacheKey)) {
				var rm = Minecraft.getInstance().getResourceManager();
				var res = rm.getResource(new ResourceLocation(ns, "lang/" + lang + ".json"));
				if (res.isPresent()) {
					try (var in = res.get().open()) {
						var json = com.google.gson.JsonParser.parseReader(
								new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8));
						for (var e : json.getAsJsonObject().entrySet()) {
							LANG_CACHE.put(cacheKey + "|" + e.getKey(), e.getValue().getAsString());
						}
					}
				}
			}
			return LANG_CACHE.get(cacheKey + "|" + stack.getItem().getDescriptionId());
		} catch (Throwable t) {
			return null;
		}
	}

	/** 配方原文：按配方 id 在数据包里找 JSON（本分支没有 Recipe.CODEC，只能读原文）。 */
	private static com.google.gson.JsonObject rawOf(Object recipe) {
		try {
			if (recipe instanceof Recipe<?> r) {
				return rawFromPack(r.getId());
			}
		} catch (Throwable t) {
			ExporterLog.LOG.debug("配方原文获取失败: {}", t.toString());
		}
		return null;
	}

	/** 不同模组把配方放在 recipe/ 或 recipes/ 下，两种都要试。 */
	private static com.google.gson.JsonObject rawFromPack(ResourceLocation id) {
		for (String dir : new String[]{"recipe", "recipes"}) {
			com.google.gson.JsonObject raw = rawFromPackDir(id, dir);
			if (raw != null) {
				return raw;
			}
		}
		return null;
	}

	private static com.google.gson.JsonObject rawFromPackDir(ResourceLocation id, String dir) {
		// 配方 id 的 path 可能以 "/" 开头，必须规范掉
		String sub = id.getPath().startsWith("/") ? id.getPath().substring(1) : id.getPath();
		ResourceLocation loc = new ResourceLocation(id.getNamespace(), dir + "/" + sub + ".json");
		// 数据包在服务端资源里；客户端资源管理器看不到模组数据，必须先问单机服务端
		Minecraft mc = Minecraft.getInstance();
		java.util.List<net.minecraft.server.packs.resources.ResourceManager> sources =
				new java.util.ArrayList<>();
		try {
			var server = mc.getSingleplayerServer();
			if (server != null) {
				sources.add(server.getResourceManager());
			}
		} catch (Throwable ignored) {
		}
		sources.add(mc.getResourceManager());
		for (var rm : sources) {
			try {
				var res = rm.getResource(loc);
				if (res.isEmpty()) {
					continue;
				}
				try (var in = res.get().open()) {
					return com.google.gson.JsonParser.parseReader(
							new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8))
							.getAsJsonObject();
				}
			} catch (Throwable ignored) {
			}
		}
		return null;
	}

	/** 从原文 JSON 填充类型化字段；raw 为空时不做任何事。 */
	private static void fillFromRaw(RecipeRecord record) {
		var raw = record.raw;
		if (raw == null) {
			return;
		}
		try {
			// 有序/无序：从原文 type 推导（crafting_shaped / crafting_shapeless）
			if (raw.has("type")) {
				record.type = raw.get("type").getAsString();
				String t = raw.get("type").getAsString();
				if (t.contains("shapeless")) {
					record.shapeless = true;
				} else if (t.contains("shaped")) {
					record.shapeless = false;
				}
			}
			if (raw.has("processing_time")) {
				record.processingTime = raw.get("processing_time").getAsInt();
			}
			if (raw.has("cookingtime")) {
				record.cookingTime = raw.get("cookingtime").getAsInt();
			}
			if (raw.has("experience")) {
				record.experience = raw.get("experience").getAsFloat();
			}
			if (raw.has("group")) {
				record.group = raw.get("group").getAsString();
			}
			if (raw.has("category")) {
				record.category = raw.get("category").getAsString();
			}
			if (raw.has("keep_held_item")) {
				record.keepHeldItem = raw.get("keep_held_item").getAsBoolean();
			}
			if (raw.has("pattern")) {
				record.pattern = new java.util.ArrayList<>();
				raw.getAsJsonArray("pattern").forEach(e -> record.pattern.add(e.getAsString()));
			}
			if (raw.has("key")) {
				record.keyMap = new java.util.LinkedHashMap<>();
				for (var e : raw.getAsJsonObject("key").entrySet()) {
					var list = new java.util.ArrayList<String>();
					var v = e.getValue();
					if (v.isJsonArray()) {
						v.getAsJsonArray().forEach(x -> list.add(x.toString()));
					} else {
						list.add(v.toString());
					}
					record.keyMap.put(e.getKey(), list);
				}
			}
			if (raw.has("conditions")) {
				raw.getAsJsonArray("conditions")
						.forEach(e -> record.conditions.add(e.toString()));
			}
			if (raw.has("ammo")) {
				var a = raw.get("ammo");
				if (a.isJsonArray()) {
					a.getAsJsonArray().forEach(e -> record.ammo.add(e.toString()));
				} else {
					record.ammo.add(a.toString());
				}
			}
			// 产出概率/权重：raw 的 results[] 与 outputs 按顺序对齐
			if (raw.has("weight") && !record.outputs.isEmpty()) {
				record.outputs.get(0).weight = raw.get("weight").getAsDouble();
			}
			if (raw.has("results") && raw.get("results").isJsonArray()) {
				var arr = raw.getAsJsonArray("results");
				for (int i = 0; i < arr.size() && i < record.outputs.size(); i++) {
					var e = arr.get(i);
					if (!e.isJsonObject()) {
						continue;
					}
					var o = e.getAsJsonObject();
					if (o.has("chance")) {
						record.outputs.get(i).chance = o.get("chance").getAsDouble();
					}
					if (o.has("weight")) {
						record.outputs.get(i).weight = o.get("weight").getAsDouble();
					}
				}
			} else if (raw.has("result") && !record.outputs.isEmpty()) {
				var r0 = raw.get("result");
				if (r0.isJsonObject()) {
					var o = r0.getAsJsonObject();
					if (o.has("chance")) {
						record.outputs.get(0).chance = o.get("chance").getAsDouble();
					}
				}
			}

			record.hasExtras = record.processingTime > 0 || record.cookingTime > 0
					|| record.experience > 0 || !record.group.isBlank() || !record.category.isBlank()
					|| !record.conditions.isEmpty() || (record.pattern != null && !record.pattern.isEmpty())
					|| (record.keyMap != null && !record.keyMap.isEmpty())
					|| record.keepHeldItem || !record.ammo.isEmpty();
		} catch (Throwable ignored) {
		}
	}
}
