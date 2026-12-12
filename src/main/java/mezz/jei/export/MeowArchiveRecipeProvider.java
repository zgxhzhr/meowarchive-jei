/*
 * Portions of this file added by MeowArchive are subject to the Mozilla
 * Public License, v. 2.0: https://mozilla.org/MPL/2.0/
 * The unmodified portions remain under the upstream MIT license (see LICENSE.txt).
 *
 * Added by MeowArchive on 2026-12-12 for recipe image export.
 *
 * 1.18.x 版：JEI 9.4 的 API 还是 {@code IRecipeCategory#getUid()} / {@code getRecipes(...)}，
 * 槽位是内部的 {@code RecipeSlot}。渲染走 {@link RecipeExportRenderer}（PoseStack 时代）。
 */

package mezz.jei.export;

import io.github.zgxhzhr.meowarchive.exporter.recipe.AssetTable;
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
import io.github.zgxhzhr.meowarchive.exporter.render.ImageUtil;
import mezz.jei.Internal;
import mezz.jei.api.gui.IRecipeLayoutDrawable;
import mezz.jei.api.ingredients.ITypedIngredient;
import mezz.jei.api.recipe.IFocus;
import mezz.jei.api.recipe.IRecipeManager;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.api.recipe.category.IRecipeCategory;
import mezz.jei.api.runtime.IJeiRuntime;
import mezz.jei.runtime.JeiRuntime;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.registries.ForgeRegistries;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * JEI 侧的配方枚举端。
 *
 * <p>画面与槽位都来自本 fork 的 {@link RecipeExportRenderer}：它在离屏目标上
 * 调 JEI 自己的 {@code drawRecipe}，抑制物品时只留底板，因此导出的图与游戏内一致，
 * 槽位矩形也与图像同源。
 */
public final class MeowArchiveRecipeProvider implements RecipeExportProvider {
	public static final String MOD_ID = "jei";

	private String namespace = "";
	private java.util.Set<String> allowedNamespaces = java.util.Set.of();
	private int skipped;
	private int failed;
	private java.util.Set<String> targetItems;

	@Override
	public String id() {
		return "jei";
	}

	@Override
	public String version() {
		return ModList.get().getModContainerById(MOD_ID)
			.map(c -> c.getModInfo().getVersion().toString())
			.orElse("");
	}

	@Override
	public boolean isAvailable() {
		if (!ModList.get().isLoaded(MOD_ID)) {
			return false;
		}
		try {
			Class.forName("mezz.jei.export.RecipeExportRenderer");
			return runtime() != null;
		} catch (Throwable t) {
			return false;
		}
	}

	@Override
	public void setNamespace(String namespace) {
		this.namespace = namespace == null ? "" : namespace;
	}

	@Override
	public void setAllowedNamespaces(java.util.Set<String> namespaces) {
		this.allowedNamespaces = namespaces == null ? java.util.Set.of() : namespaces;
	}

	@Override
	public int skipped() {
		return skipped;
	}

	private static IJeiRuntime runtime() {
		try {
			JeiRuntime runtime = Internal.getRuntime();
			return runtime;
		} catch (Throwable t) {
			return null;
		}
	}

	/** 一条待处理配方（无渲染，可提前枚举）。 */
	public record Entry(IRecipeCategory<?> category, Object recipe) {
	}

	@Override
	@SuppressWarnings({"unchecked", "rawtypes"})
	public List<?> enumerate(int limit) {
		List<Entry> out = new ArrayList<>();
		IJeiRuntime rt = runtime();
		if (rt == null) {
			return out;
		}
		IRecipeManager manager = rt.getRecipeManager();
		for (IRecipeCategory<?> category : manager.getRecipeCategories(
				java.util.Collections.<IFocus<?>>emptyList(), true)) {
			if (limit > 0 && out.size() >= limit) {
				break;
			}
			String uid = category.getUid().toString();
			String catNs = catNamespace(uid);
			// 前置过滤：类别命名空间既非原版也非目标模组 → 整类跳过，不渲染
			if (!catNs.equals("minecraft") && !catNs.equals(namespace)
					&& !allowedNamespaces.contains(catNs)) {
				continue;
			}
			List<?> recipes = manager.getRecipes((IRecipeCategory) category,
					java.util.Collections.<IFocus<?>>emptyList(), true);
			for (Object recipe : recipes) {
				if (limit > 0 && out.size() >= limit) {
					break;
				}
				out.add(new Entry(category, recipe));
			}
		}
		return out;
	}

	@Override
	@SuppressWarnings({"unchecked", "rawtypes"})
	public boolean renderOne(Object entryObj, RecipeCollector collector) {
		try {
			Entry entry = (Entry) entryObj;
			IJeiRuntime rt = runtime();
			if (rt == null) {
				return false;
			}
			IRecipeLayoutDrawable layout = rt.getRecipeManager().createRecipeLayoutDrawable(
					(IRecipeCategory) entry.category(), entry.recipe(), null);
			if (layout == null) {
				return false;
			}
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

	@SuppressWarnings({"unchecked", "rawtypes"})
	private RecipeRecord build(IRecipeCategory<?> category, Object recipe,
							   IRecipeLayoutDrawable layout, RecipeCollector collector) {
		ResourceLocation uid = category.getUid();
		// 1) 布局离屏渲染，拿干净底图与槽位矩形
		RecipeExportRenderer.Rendered clean = RecipeExportRenderer.render(layout, true);
		String bgKey = storeImage(collector.assets(), clean.image());
		if (bgKey == null || bgKey.isBlank()) {
			return null;
		}
		RecipeRecord record = new RecipeRecord();
		record.provider = id();
		record.providerVersion = version();
		record.displayedBy = "jei";
		record.type = uid.toString();
		record.background = bgKey;

		// 2) 槽位几何 + 物品/流体内容
		java.util.List<mezz.jei.gui.ingredients.RecipeSlot> slots =
				recipeSlotsOf(layout);
		if (slots != null) {
			for (mezz.jei.gui.ingredients.RecipeSlot slot : slots) {
				boolean output = slot.getRole() == RecipeIngredientRole.OUTPUT;
				Optional<ITypedIngredient<?>> displayed = slot.getDisplayedIngredient().isPresent()
						? slot.getDisplayedIngredient()
						: firstIngredient(slot);
				String itemId = null;
				String name = null;
				int count = 1;
				String fluidId = null;
				int fluidAmount = 0;
				if (displayed.isPresent()) {
					Object ing = displayed.get().getIngredient();
					if (ing instanceof ItemStack stack && !stack.isEmpty()) {
						itemId = String.valueOf(ForgeRegistries.ITEMS.getKey(stack.getItem()));
						name = stack.getHoverName().getString();
						count = stack.getCount();
					} else if (ing instanceof FluidStack fluid && !fluid.isEmpty()) {
						fluidId = String.valueOf(ForgeRegistries.FLUIDS.getKey(fluid.getFluid()));
						fluidAmount = fluid.getAmount();
					}
				}
				// 槽位坐标换算成图像像素（与底图同源）
				int[] px = RecipeExportRenderer.imageRect(slot.getRect());
				record.slots.add(new RecipeSlot(
						output ? RecipeSlot.ROLE_OUTPUT : RecipeSlot.ROLE_INPUT,
						record.slots.size(),
						px[0], px[1], px[2], px[3],
						itemId, name, count));
				if (output && itemId != null) {
					RecipeOutput out = new RecipeOutput();
					out.registerName = itemId;
					out.name = name == null ? itemId : name;
					out.count = count;
					record.outputs.add(out);
				} else if (!output && itemId != null) {
					RecipeInput in = new RecipeInput();
					in.slot = record.slots.size() - 1;
					in.registerName = itemId;
					in.name = name == null ? itemId : name;
					in.count = count;
					addCandidates(in, slot);
					record.inputs.add(in);
				} else if (!output && fluidId != null) {
					RecipeInput in = new RecipeInput();
					in.slot = record.slots.size() - 1;
					in.kind = RecipeInput.KIND_FLUID;
					in.fluid = fluidId;
					in.amount = fluidAmount;
					record.inputs.add(in);
				} else if (output && fluidId != null) {
					RecipeOutput out = new RecipeOutput();
					out.fluid = fluidId;
					out.amount = fluidAmount;
					out.name = fluidId;
					record.outputs.add(out);
				}
			}
		}

		// 3) 稳定 id：基于内容签名而不是对象 hashCode（后者跨运行会变）
		StringBuilder sig = new StringBuilder();
		record.inputs.forEach(in -> sig.append("i:").append(in.kind).append('/')
				.append(in.registerName).append('/').append(in.fluid).append('x')
				.append(in.count).append(';'));
		record.outputs.forEach(out -> sig.append("o:").append(out.registerName).append('/')
				.append(out.fluid).append('x').append(out.count).append(';'));
		record.recipeId = record.type + "#"
				+ Hashes.sha256Hex(sig.toString()).substring(0, 8);

		// 4) 机器来源：类别 uid 的命名空间即所属模组
		MachineRef machine = new MachineRef();
		machine.categoryId = record.type;
		machine.namespace = uid.getNamespace();
		machine.source = MachineRef.sourceOf(machine.namespace);
		machine.linked = allowedNamespaces.contains(machine.namespace);
		machine.modName = ModList.get().getModContainerById(machine.namespace)
				.map(c -> c.getModInfo().getDisplayName())
				.orElse(machine.namespace);
		if (category.getTitle() != null) {
			machine.name = category.getTitle().getString();
		}
		record.machine = machine;

		record.raw = rawOf(recipe);
		if (!keep(record)) {
			return null;
		}
		return record;
	}

	/** 槽位内容为空时，取候选里的第一个，避免槽位信息全空。 */
	private static Optional<ITypedIngredient<?>> firstIngredient(
			mezz.jei.gui.ingredients.RecipeSlot slot) {
		return slot.getAllIngredients().filter(t -> t != null).findFirst();
	}

	private static void addCandidates(RecipeInput in, mezz.jei.gui.ingredients.RecipeSlot slot) {
		java.util.List<String> candidates = new ArrayList<>();
		slot.getAllIngredients().forEach(typed -> {
			Object ing = typed.getIngredient();
			if (ing instanceof ItemStack stack && !stack.isEmpty()) {
				String id = String.valueOf(ForgeRegistries.ITEMS.getKey(stack.getItem()));
				if (!candidates.contains(id)) {
					candidates.add(id);
				}
			}
		});
		// 本分支的 IRecipeSlotView 没有 tag 信息，只能用候选数量推断"任一物品"
		if (candidates.size() > 1) {
			in.kind = RecipeInput.KIND_ANY;
			in.candidates.addAll(candidates);
		}
	}

	@SuppressWarnings({"unchecked", "rawtypes"})
	private static List<mezz.jei.gui.ingredients.RecipeSlot> recipeSlotsOf(IRecipeLayoutDrawable layout) {
		try {
			mezz.jei.gui.recipes.RecipeLayout<?> recipeLayout =
					((mezz.jei.gui.recipes.RecipeLayoutLegacyAdapter<?>) layout).getRecipeLayout();
			return recipeLayout.getRecipeSlots().getSlots();
		} catch (Throwable t) {
			return null;
		}
	}

	private static int slotX(mezz.jei.gui.ingredients.RecipeSlot slot) {
		return slot.getRect().getX();
	}

	private static String catNamespace(String uid) {
		int at = uid.indexOf(':');
		return at <= 0 ? uid : uid.substring(0, at);
	}

	private boolean matches(String id) {
		return namespace.isBlank() || (id != null && id.startsWith(namespace + ":"));
	}

	/**
	 * 规则：产出物必须命中目标命名空间才导出；没有产出物的配方一律不导出
	 * （它们无法满足"产出物含有目标模组物品"这条判据）。
	 */
	private boolean keep(RecipeRecord record) {
		String catNs = record.type.contains(":")
				? record.type.substring(0, record.type.indexOf(':'))
				: record.type;
		if (!catNs.equals("minecraft") && !catNs.equals(namespace)
				&& !allowedNamespaces.contains(catNs)) {
			skipped++;
			return false;
		}
		if ("minecraft:anvil".equals(record.type)) {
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

	/** 把底图存进资产表并落盘，返回资产键；失败返回空串。 */
	private static String storeImage(AssetTable assets, BufferedImage image) {
		try {
			byte[] png = ImageUtil.png(image);
			String key = "bg:" + Hashes.sha256Hex(png).substring(0, 16);
			java.nio.file.Path root = RecipeExportApi.outputRoot();
			String rel = "";
			if (root != null) {
				String ns = RecipeExportApi.exportNamespace();
				java.nio.file.Path dir = root.resolve(ns == null ? "" : ns).resolve("guis");
				java.nio.file.Files.createDirectories(dir);
				String fileName = key.replaceAll("[^A-Za-z0-9_-]", "_") + ".png";
				java.nio.file.Files.write(dir.resolve(fileName), png);
				rel = "guis/" + fileName;
			}
			assets.add(new RecipeAsset(key, RecipeAsset.TYPE_BACKGROUND,
					image.getWidth(), image.getHeight(), "", rel));
			return key;
		} catch (Throwable t) {
			return "";
		}
	}

	/** 配方原文：按配方 id 在数据包里找 JSON。 */
	private static com.google.gson.JsonObject rawOf(Object recipe) {
		try {
			if (recipe instanceof Recipe<?> r) {
				ResourceLocation id = r.getId();
				for (String dir : new String[]{"recipe", "recipes"}) {
					String sub = id.getPath().startsWith("/") ? id.getPath().substring(1) : id.getPath();
					com.google.gson.JsonObject raw = rawFrom(id.getNamespace(), dir + "/" + sub + ".json");
					if (raw != null) {
						return raw;
					}
				}
			}
		} catch (Throwable ignored) {
		}
		return null;
	}

	private static com.google.gson.JsonObject rawFrom(String namespace, String path) {
		ResourceLocation loc = new ResourceLocation(namespace, path);
		Minecraft mc = Minecraft.getInstance();
		java.util.List<net.minecraft.server.packs.resources.ResourceManager> sources =
				new ArrayList<>();
		try {
			if (mc.getSingleplayerServer() != null) {
				sources.add(mc.getSingleplayerServer().getResourceManager());
			}
		} catch (Throwable ignored) {
		}
		sources.add(mc.getResourceManager());
		for (net.minecraft.server.packs.resources.ResourceManager rm : sources) {
			try {
				net.minecraft.server.packs.resources.Resource res = rm.getResource(loc);
				if (res == null) {
					continue;
				}
				try (java.io.InputStream in = res.getInputStream()) {
					return com.google.gson.JsonParser.parseReader(
							new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8))
							.getAsJsonObject();
				}
			} catch (Throwable ignored) {
			}
		}
		return null;
	}
}
