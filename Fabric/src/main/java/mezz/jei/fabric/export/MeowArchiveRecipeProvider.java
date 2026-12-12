/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */
package mezz.jei.fabric.export;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeCollector;

import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeInput;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeOutput;

import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeRecord;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeSlot;

import mezz.jei.api.fabric.ingredients.fluids.IJeiFluidIngredient;
import mezz.jei.api.gui.IRecipeLayoutDrawable;
import mezz.jei.api.recipe.IRecipeManager;
import mezz.jei.api.recipe.types.IRecipeType;
import mezz.jei.api.recipe.category.IRecipeCategory;
import mezz.jei.api.runtime.IJeiRuntime;
import mezz.jei.common.Internal;
import mezz.jei.library.export.RecipeExportRenderer;
import mezz.jei.library.export.RecipeExportSupport;
import net.fabricmc.fabric.api.transfer.v1.fluid.FluidConstants;
import net.fabricmc.fabric.api.transfer.v1.fluid.FluidVariant;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.ItemStack;

import java.awt.image.BufferedImage;
import java.util.List;
import java.util.Optional;

/**
 * JEI 侧的配方枚举端。
 *
 * <p>画面与槽位都来自 JEI fork 的 {@link RecipeExportRenderer}：它在离屏目标上
 * 调 JEI 自己的 {@code drawRecipe}，抑制物品时只留底板，因此导出的图与游戏内一致，
 * 槽位矩形也与图像同源（渲染期采集）。
 */
public final class MeowArchiveRecipeProvider implements io.github.zgxhzhr.meowarchive.exporter.recipe.api.RecipeExportProvider {
    private java.util.Set<String> allowedNamespaces = java.util.Set.of();

    public static final String MOD_ID = "jei";

    /** 图片回调：由编排层注入，负责把图存进资产表并返回键。 */
    private String namespace = "";
    private int limit = -1;
    /** 因不匹配目标命名空间而跳过的条数（不是失败）。 */
    private static boolean CAT_LOG_DONE;

    public int skipped;
    /** 真正渲染失败的条数。 */
    public int failed;

    /**
     * 变体配方用的标签：纹饰套用到任意护甲、附魔作用到任意工具。
     * 它们产出的是同一件物品的变体，导出会变成大量重复卡片，直接跳过。
     */
    private static final java.util.Set<String> VARIANT_TAGS = java.util.Set.of(
            "minecraft:trimmable_armor",
            "minecraft:trim_materials",
            "minecraft:enchantable/armor",
            "minecraft:enchantable/weapon",
            "minecraft:enchantable/tool");

    @Override
    public void setAllowedNamespaces(java.util.Set<String> namespaces) {
        this.allowedNamespaces = namespaces == null ? java.util.Set.of() : namespaces;
    }

    /** 读取 <输出>/<ns>/force-animated.txt：每行一个底图 id 或类别 id，强制按动图采集。 */
    private static java.util.Set<String> readForceAnimated(String namespace) {
        try {
            java.nio.file.Path root = io.github.zgxhzhr.meowarchive.exporter.recipe.api
                    .RecipeExportApi.outputRoot();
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
            Internal.getJeiRuntime();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }



    private RecipeRecord build(IRecipeCategory<?> category, Object recipe,
                               IRecipeLayoutDrawable<?> layout, RecipeCollector collector) {
        RecipeRecord record = new RecipeRecord();
        record.provider = id();
        record.providerVersion = version();
        record.displayedBy = "jei";


        // 1) 先在干净状态下收集槽位与物品、渲染图标：
        // 先按命名空间过一遍槽位，未命中的配方直接返回，避免白渲染（全量时能省掉 2/3 以上）
        // 仅排除锻造纹饰类配方（纹饰可套到任意护甲，会产生大量同物变体）。
        // 只认这两个标签，普通 tag 配方不受影响。
        for (var view : layout.getRecipeSlotsView().getSlotViews()) {
            String t = view.getTagKey().map(k -> k.location().toString()).orElse(null);
            if ("minecraft:trimmable_armor".equals(t) || "minecraft:trim_materials".equals(t)) {
                skipped++;
                return null;
            }
        }

        if (!namespace.isBlank()) {
            boolean hit = false;
            String prefix = namespace + ":";
            for (var view : layout.getRecipeSlotsView().getSlotViews()) {
                if (view.getRole() != mezz.jei.api.recipe.RecipeIngredientRole.OUTPUT) {
                    continue;
                }
                // 产出可能是物品，也可能是流体（药水、熔岩等），两者都要认
                String outId = null;
                var st = view.getDisplayedItemStack();
                if (st.isPresent() && !st.get().isEmpty()) {
                    outId = BuiltInRegistries.ITEM.getKey(st.get().getItem()).toString();
                } else {
                    for (var ti : view.getAllIngredientsList()) {
                        if (ti == null) {
                            continue;
                        }
                        if (ti.getIngredient() instanceof IJeiFluidIngredient fi
                                && isFluidPresent(fi)) {
                            outId = BuiltInRegistries.FLUID
                                    .getKey(fi.getFluidVariant().getFluid()).toString();
                            break;
                        }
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
        //    JEI 的离屏渲染会改写投影/光照/framebuffer，之后再画物品会得到全透明图
        java.util.List<Boolean> roleOut = new java.util.ArrayList<>();
        java.util.List<String> icons = new java.util.ArrayList<>();
        java.util.List<String> itemIds = new java.util.ArrayList<>();
        java.util.List<String> itemNames = new java.util.ArrayList<>();
        java.util.List<Integer> itemCounts = new java.util.ArrayList<>();
        // 图标按槽位像素尺寸渲染（16 × GUI 缩放），与槽位 1:1，避免缩放引入偏移
        int iconSize = Math.max(16, (int) Math.round(16 * net.minecraft.client.Minecraft
                .getInstance().getWindow().getGuiScale()));
        layout.getRecipeSlotsView().getSlotViews().forEach(view -> {
            roleOut.add(view.getRole() == mezz.jei.api.recipe.RecipeIngredientRole.OUTPUT);
            Optional<ItemStack> st = view.getDisplayedItemStack().filter(s -> !s.isEmpty());
            // 物品图层已经包含物品，逐槽位图标不再渲染（省掉每条配方 N 次 framebuffer 开关）
            if (st.isPresent()) {
                String animIcon = storeItemAnimIcon(collector.assets(), st.get(), iconSize);
                icons.add(animIcon != null && !animIcon.isBlank()
                        ? animIcon : storeIcon(collector.assets(), st.get(), iconSize));
            } else {
                // 流体槽：用流体自身颜色做色块图标，避免预览里空白
                String fluidIcon = "";
                String fluidAnim = "";
                for (var ti : view.getAllIngredientsList()) {
                    if (ti != null && ti.getIngredient() instanceof IJeiFluidIngredient fi
                            && isFluidPresent(fi)) {
                        String anim = storeFluidAnimIcon(collector.assets(), fi, iconSize);
                        fluidIcon = anim != null && !anim.isBlank()
                                ? anim : storeFluidIcon(collector.assets(), fi, iconSize);
                        break;
                    }
                }
                icons.add(fluidIcon);
            }
            itemIds.add(st.map(s -> BuiltInRegistries.ITEM.getKey(s.getItem()).toString()).orElse(null));
            itemNames.add(st.map(s -> s.getHoverName().getString()).orElse(null));
            itemCounts.add(st.map(ItemStack::getCount).orElse(1));
        });

        // 2) 再做布局离屏渲染，拿干净底图与槽位矩形
        // 动画型类别（装配序列、灌注等）需要预热到稳定相位；普通类别直接 0 帧，省时间
        // 统一预热：让动画元素（箭头脉动、序列推进）推进到固定相位，
        // 同类底图因此逐像素一致，天然去重
        int warmup = 20;
        boolean guiOnly = io.github.zgxhzhr.meowarchive.exporter.recipe.api.RecipeExportApi
                .guisOnly();
        String cacheKey = patternKey(category.getRecipeType().getUid().toString(), layout);
        // 查类别/布局级缓存：阶段 A 已采过底图（含动图）就直接复用
        CachedBg cachedEntry = guiOnlyMode() ? null : BG_CACHE.get(cacheKey);
        CachedBg cached = cachedEntry;

        // 底图按「类别 + 尺寸」缓存：静态类别只渲染一次，后续复用
        // 固定用同一预热帧数：探测与最终产物必须是同一相位，否则哈希对不上、
        // 「该图案是否已采过动图」的判断会失效
        RecipeExportRenderer.Rendered clean = RecipeExportRenderer.render(layout, true, true, warmup);
        // 底图始终用本条配方自己渲染的结果：同布局不同填充模式画面不同
        String bgKey = storeImage(collector.assets(), clean.image());
        if (bgKey != null && !bgKey.isBlank()) {
            record.background = bgKey;
        }
        // 动图由该布局的第一条配方采得，它的格子高亮与那条配方绑定：
        // 只挂给该布局的第一条配方，其余配方用各自的静态底图，避免错位
        if (cached != null && cached.anim != null && !cached.anim.isBlank()
                && animAttached.add(cacheKey)) {
            record.backgroundAnim = cached.anim;
            record.backgroundFrames = cached.frames;
            bgCacheHits++;
        }

        // 文字层：只对有文字的配方生成（用本次渲染的底图做差，相位一致）
        RecipeExportRenderer.Rendered textShown = clean.texts().isEmpty()
                ? null
                : RecipeExportRenderer.render(layout, true, false, cached == null ? warmup : 0);
        if (textShown != null) {
            String textKey = storeImage(collector.assets(),
                    diffLayer(textShown.image(), clean.image()));
            if (textKey != null && !textKey.isBlank()) {
                record.textsLayer = textKey;
            }
        }
        if (!guiOnly && record.background != null) {
            // 每个类别只采一次：采到的底图/动图直接缓存复用，
            // 动画类别不再逐条重采（否则每条都要等一个周期）
            BG_CACHE.put(cacheKey, new CachedBg(record.background,
                    record.backgroundAnim, record.backgroundFrames,
                    hashImage(clean.image())));
        }
        // 物品层不再生成：预览页用 slots + icon32 叠加，省掉一次完整渲染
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

        // 3) 组装输入/输出，图标用第 1 步算好的键
        // 3) 组装输入/输出：物品与流体都要认（流体产出如药水、熔岩）
        int[] vi = {0};
        layout.getRecipeSlotsView().getSlotViews().forEach(view -> {
            int index = vi[0]++;
            Optional<ItemStack> stack = view.getDisplayedItemStack().filter(s -> !s.isEmpty());
            String fluidId = null;
            int fluidAmt = 0;
            if (stack.isEmpty()) {
                for (var ti : view.getAllIngredientsList()) {
                    if (ti == null) {
                        continue;
                    }
                    if (ti.getIngredient() instanceof IJeiFluidIngredient fi
                            && isFluidPresent(fi)) {
                        fluidId = BuiltInRegistries.FLUID
                                .getKey(fi.getFluidVariant().getFluid()).toString();
                        // 导出 JSON 的数量单位是 mB，Fabric 的量是 droplet（1 桶 = 81000）
                        fluidAmt = (int) Math.round(fi.getAmount() * 1000.0
                                / FluidConstants.BUCKET);
                        break;
                    }
                }
                if (fluidId == null) {
                    return;
                }
            }
            String tag = view.getTagKey().map(k -> k.location().toString()).orElse(null);
            if (roleOut.get(index)) {
                RecipeOutput out = new RecipeOutput();
                if (stack.isPresent()) {
                    out.registerName = BuiltInRegistries.ITEM.getKey(stack.get().getItem()).toString();
                    out.name = displayName(stack.get());
                    out.englishName = englishName(stack.get());
                    out.count = stack.get().getCount();
                    out.icon32 = index < icons.size() ? icons.get(index) : "";
                } else {
                    out.fluid = fluidId;
                    out.amount = fluidAmt;
                    out.name = fluidId;
                    // 产出是流体时同样给图标与变体（药水等）
                    out.icon32 = index < icons.size() ? icons.get(index) : "";
                    out.variant = fluidVariantOf(view);
                }
                record.outputs.add(out);
            } else {
                RecipeInput input = new RecipeInput();
                input.slot = index;
                if (stack.isPresent()) {
                    input.registerName = BuiltInRegistries.ITEM.getKey(stack.get().getItem()).toString();
                    input.name = displayName(stack.get());
                    input.englishName = englishName(stack.get());
                    input.count = stack.get().getCount();
                    input.icon32 = index < icons.size() ? icons.get(index) : "";
                } else {
                    input.kind = RecipeInput.KIND_FLUID;
                    input.fluid = fluidId;
                    input.amount = fluidAmt;
                    // 流体也要给图标，否则预览里是空格子
                    input.icon32 = index < icons.size() ? icons.get(index) : "";
                    // 变体标识：数据组件 SNBT（药水即 potion_contents），null 时为空
                    input.variant = fluidVariantOf(view);
                }
                if (stack.isPresent()) {
                    java.util.List<String> candidates = new java.util.ArrayList<>();
                    for (var typed : view.getAllIngredientsList()) {
                        if (typed != null && typed.getIngredient() instanceof ItemStack is
                                && !is.isEmpty()) {
                            String cid = BuiltInRegistries.ITEM.getKey(is.getItem()).toString();
                            if (!candidates.contains(cid)) {
                                candidates.add(cid);
                            }
                        }
                    }
                    if (tag != null) {
                        input.kind = RecipeInput.KIND_TAG;
                        input.tag = tag;
                        input.name = "";
                        input.englishName = "";
                        input.candidates.addAll(candidates);
                    } else if (candidates.size() > 1) {
                        input.kind = RecipeInput.KIND_ANY;
                        input.candidates.addAll(candidates);
                    }
                }
                record.inputs.add(input);
            }
        });
        // 稳定 id：基于内容签名而不是对象 hashCode（后者跨运行会变）
        StringBuilder sig = new StringBuilder();
        // 签名必须覆盖流体（registerName 为空）以及数据组件，否则药水变体会撞成同一个 id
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
                + io.github.zgxhzhr.meowarchive.exporter.recipe.Hashes
                        .sha256Hex(sig.toString()).substring(0, 8);
        // 配方原文：用该配方自己的 Codec 编码，数据包字段以此为准（含 chance/weight 等）
        record.raw = rawOf(recipe);
        // 合成机器来源：类别 uid 的命名空间即所属模组，写进 machine 字段
        try {
            var uid = category.getRecipeType().getUid();
            var machine = new io.github.zgxhzhr.meowarchive.exporter.recipe.MachineRef();
            machine.categoryId = uid.toString();
            machine.namespace = uid.getNamespace();
            machine.source = io.github.zgxhzhr.meowarchive.exporter.recipe.MachineRef
                    .sourceOf(machine.namespace);
            machine.linked = allowedNamespaces.contains(machine.namespace);
            machine.modName = net.fabricmc.loader.api.FabricLoader.getInstance()
                    .getModContainer(machine.namespace)
                    .map(c -> c.getMetadata().getName()).orElse(machine.namespace);
            if (category.getTitle() != null) {
                machine.name = category.getTitle().getString();
            }
            record.machine = machine;
            // 催化物：这个配方能在哪些机器/方块上做（JEI 的 catalyst 列表）
            try {
                var catalysts = Internal.getJeiRuntime().getRecipeManager()
                        .createRecipeCatalystLookup(category.getRecipeType())
                        .getItemStack()
                        .map(s -> BuiltInRegistries.ITEM.getKey(s.getItem()).toString())
                        .distinct()
                        .toList();
                machine.catalysts.addAll(catalysts);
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

    /** 逐像素相减：完整图里与底图不同的像素保留，其余透明。 */
    /** 取配方的产出物品命名空间；拿不到返回 null（视为未知，放行）。 */
    private static String resultNamespace(Object recipe) {
        try {
            Object raw = recipe;
            if (raw instanceof net.minecraft.world.item.crafting.RecipeHolder<?> holder) {
                raw = holder.value();
            }
            if (!(raw instanceof net.minecraft.world.item.crafting.Recipe<?> r)) {
                return null;
            }
            var mc = net.minecraft.client.Minecraft.getInstance();
            var server = mc.getSingleplayerServer();
            if (server == null) {
                return null;
            }
            net.minecraft.world.item.ItemStack result = primaryResult(r);
            if (result == null || result.isEmpty()) {
                return null;
            }
            return net.minecraft.core.registries.BuiltInRegistries.ITEM
                    .getKey(result.getItem()).getNamespace();
        } catch (Throwable t) {
            return null;
        }
    }

    private static java.awt.image.BufferedImage diffLayer(java.awt.image.BufferedImage full,
                                                          java.awt.image.BufferedImage clean) {
        int w = Math.min(full.getWidth(), clean.getWidth());
        int h = Math.min(full.getHeight(), clean.getHeight());
        java.awt.image.BufferedImage out =
                new java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int a = full.getRGB(x, y);
                int b = clean.getRGB(x, y);
                out.setRGB(x, y, a == b ? 0 : a);
            }
        }
        return out;
    }

    /** 渲染物品图标并登记成资产，返回键；失败返回空串。 */
    private String storeIcon(RecipeCollector collector, ItemStack stack, int size) {
        try {
            // 1.21.9 起物品图标只能异步出图（延迟 GUI 管线），由 renderIconSync 内部等待并设置光照
            java.awt.image.BufferedImage image =
                    renderIconSync(stack, size);
            if (image == null) {
                ExporterLog.LOG.warn("JEI 图标渲染返回 null: {}", stack.getItem().toString());
                return "";
            }
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            javax.imageio.ImageIO.write(image, "png", out);
            byte[] png = out.toByteArray();
            String key = "icon:" + io.github.zgxhzhr.meowarchive.exporter.recipe.Hashes
                    .sha256Hex(png).substring(0, 16);
            collector.assets().add(new io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeAsset(
                    key, io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeAsset.TYPE_ICON,
                    image.getWidth(), image.getHeight(),
                    java.util.Base64.getEncoder().encodeToString(png)));
            return key;
        } catch (Throwable t) {
            ExporterLog.LOG.warn("JEI 图标渲染失败: {}", t.toString());
            return "";
        }
    }

    private boolean matches(String id) {
        return namespace.isBlank() || (id != null && id.startsWith(namespace + ":"));
    }

    /**
     * 规则：产出物必须命中目标命名空间才导出；没有产出物的配方一律不导出
     * （它们无法满足"产出物含有目标模组物品"这条判据）。
     */
    private boolean keep(RecipeRecord record) {
        // 只排除 JEI 运行时合成的铁砧组合（附魔/修复），它们是组合而非配方；
        // 其余拿不到 raw 的类别照常导出，否则整类机器配方会被静默丢掉
        String catId = record.recipeId.split("#")[0];
        // 只保留原版合成逻辑与目标模组自己的合成逻辑（自己的机器/祭坛/魔法等），
        // 其它模组的机器不导出（例如用 Create 机器产出 AE2 物品的配方）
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
        // targets：这条配方命中了目标命名空间的哪些物品（供站点按物品归档）
        for (RecipeOutput target : record.outputs) {
            if (matches(target.registerName)) {
                record.targets.add(target.registerName);
            }
        }
        if (namespace.isBlank()) {
            return true;
        }
        // 注意：联动模组只放行"机器/合成逻辑"（类别），产出物仍必须属于目标模组，
        // 否则会把别的模组自己的配方也带进来。
        for (RecipeOutput output : record.outputs) {
            if (matches(output.registerName)) {
                return true;
            }
            // 流体产出：按流体 id 匹配命名空间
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
        IJeiRuntime rt;
        try {
            rt = Internal.getJeiRuntime();
        } catch (Throwable t) {
            return out;
        }
        IRecipeManager manager = rt.getRecipeManager();
        if (!CAT_LOG_DONE) {
            CAT_LOG_DONE = true;
            ExporterLog.LOG.info("JEI 类别清单: {}",
                    rt.getRecipeManager().createRecipeCategoryLookup().includeHidden().get()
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
            java.util.List<?> recipes = manager.createRecipeLookup((IRecipeType) category.getRecipeType())
                    .includeHidden().get().toList();
            // 每类别计数：便于和 JEI 界面显示的数量对照，定位漏导
            io.github.zgxhzhr.meowarchive.exporter.ExporterLog.LOG.info(
                    "CAT|{}|{}", uid, recipes.size());
            // GUI 导出只需要底图：每个类别渲染一条即可，其余跳过
            boolean guiOnly = io.github.zgxhzhr.meowarchive.exporter.recipe.api.RecipeExportApi
                    .guisOnly();
            if (guiOnly) {
                // 只要产出物命中目标模组的配方：它的布局就是这张底图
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
                    if (uid.startsWith("create:automatic_brewing")) {
                        io.github.zgxhzhr.meowarchive.exporter.ExporterLog.LOG.info(
                                "ACC|reject|{}", ingredientSummary(recipe));
                    }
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
        io.github.zgxhzhr.meowarchive.exporter.ExporterLog.LOG.info(
                "枚举：类别 {}，放行 {}，扫过配方 {}，进入渲染 {}（guiOnly={}，联动={}）",
                catTotal, catAllowed, scanned, out.size(),
                io.github.zgxhzhr.meowarchive.exporter.recipe.api.RecipeExportApi.guisOnly(),
                allowedNamespaces);
        return out;
    }

    /** 渲染并映射单条配方；失败返回 null。 */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public boolean renderOne(Object entryObj, RecipeCollector collector) {
        try {
            Entry entry = (Entry) entryObj;
            IJeiRuntime rt = Internal.getJeiRuntime();
            java.util.Optional<?> opt = rt.getRecipeManager().createRecipeLayoutDrawable(
                    (IRecipeCategory) entry.category(), entry.recipe(),
                    rt.getJeiHelpers().getFocusFactory().getEmptyFocusGroup());
            if (opt.isEmpty()) {
                io.github.zgxhzhr.meowarchive.exporter.ExporterLog.LOG.warn(
                        "布局不可用: {}", entry.category().getRecipeType().getUid());
                return false;
            }
            IRecipeLayoutDrawable<?> layout = (IRecipeLayoutDrawable<?>) opt.get();
            RecipeRecord record = build(entry.category(), entry.recipe(), layout, collector);
            if (record == null) {
                io.github.zgxhzhr.meowarchive.exporter.ExporterLog.LOG.warn(
                        "build 返回 null: {}", entry.category().getRecipeType().getUid());
                return false;
            }
            if (entry.category().getRecipeType().getUid().toString()
                    .startsWith("create:automatic_brewing")) {
                io.github.zgxhzhr.meowarchive.exporter.ExporterLog.LOG.info(
                        "REC|{}|outs={}|variant={}", record.recipeId, record.outputs.size(),
                        record.outputs.isEmpty() ? "" : record.outputs.get(0).variant);
            }
            collector.accept(record);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 转 PNG 字节：帧以压缩形式保存，长序列也不吃内存。 */
    private static byte[] toPng(java.awt.image.BufferedImage image) {
        try {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            javax.imageio.ImageIO.write(image, "png", out);
            return out.toByteArray();
        } catch (Throwable t) {
            return new byte[0];
        }
    }

    /** 流体变体标识：取该槽位流体堆的数据组件 SNBT。 */
    private static String fluidVariantOf(mezz.jei.api.gui.ingredient.IRecipeSlotView view) {
        try {
            for (var typed : view.getAllIngredientsList()) {
                if (typed != null && typed.getIngredient() instanceof IJeiFluidIngredient fi
                        && isFluidPresent(fi)) {
                    var patch = fi.getFluidVariant().getComponents();
                    if (patch != null && !patch.isEmpty()) {
                        return patch.toString();
                    }
                }
            }
        } catch (Throwable ignored) {
            // 取不到就当无变体
        }
        return "";
    }

    /** 图案键：类别 + 尺寸 + 被填充的槽位序号。与像素无关，动画类也稳定。 */
    private static String patternKey(String uid, IRecipeLayoutDrawable<?> layout) {
        StringBuilder sb = new StringBuilder(uid).append('|')
                .append(layout.getRect().getWidth()).append('x')
                .append(layout.getRect().getHeight()).append('|');
        int index = 0;
        try {
            for (var view : layout.getRecipeSlotsView().getSlotViews()) {
                // isEmpty() 基于配方材料本身，不依赖是否已渲染；
                // getDisplayedItemStack() 在未渲染时恒为空，会导致扫描与渲染阶段键不一致
                boolean filled = !view.isEmpty();
                if (filled) {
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
            var rect = layout.getRect();
            for (var view : layout.getRecipeSlotsView().getSlotViews()) {
                if (view instanceof mezz.jei.api.gui.ingredient.IRecipeSlotDrawable d) {
                    var r = d.getAreaIncludingBackground();
                    // 只用槽位相对布局的坐标：渲染会 setPosition 改原点，
                    // 加上 origin 会让渲染前后算出不同指纹
                    sb.append(r.getX()).append(',').append(r.getY())
                            .append(',').append(r.getWidth()).append('x').append(r.getHeight()).append(';');
                }
            }
            return Integer.toHexString(sb.toString().hashCode());
        } catch (Throwable t) {
            return "?";
        }
    }

    /** 大图（底图 PNG/GIF）直接落盘，资产表只留路径，避免长时间导出把堆吃满。 */
    private static String storeBigBytes(
            io.github.zgxhzhr.meowarchive.exporter.recipe.AssetTable assets, byte[] bytes,
            String ext, String type, int width, int height) {
        return storeBigBytesWithKey(assets, null, bytes, ext, type, width, height);
    }

    /** 指定键写入大图：键由调用方决定（例如像素哈希），便于跨编码去重。 */
    private static String storeBigBytesWithKey(
            io.github.zgxhzhr.meowarchive.exporter.recipe.AssetTable assets, String forcedKey,
            byte[] bytes, String ext, String type, int width, int height) {
        try {
            String key = forcedKey != null && !forcedKey.isBlank() ? forcedKey
                    : "bg:" + io.github.zgxhzhr.meowarchive.exporter.recipe.Hashes
                            .sha256Hex(bytes).substring(0, 16);
            java.nio.file.Path root = io.github.zgxhzhr.meowarchive.exporter.recipe.api
                    .RecipeExportApi.outputRoot();
            String rel = "";
            if (root != null) {
                String ns = io.github.zgxhzhr.meowarchive.exporter.recipe.api
                        .RecipeExportApi.exportNamespace();
                java.nio.file.Path dir = root.resolve(ns == null ? "" : ns).resolve("guis");
                java.nio.file.Files.createDirectories(dir);
                String fileName = key.replaceAll("[^A-Za-z0-9_-]", "_") + "." + ext;
                java.nio.file.Files.write(dir.resolve(fileName), bytes);
                rel = "guis/" + fileName;
            }
            if (wroteOnce == 0) {
                wroteOnce = 1;
                io.github.zgxhzhr.meowarchive.exporter.ExporterLog.LOG.info(
                        "WRITE|root={}|ns={}|rel={}",
                        root == null ? "null" : root.toString(),
                        io.github.zgxhzhr.meowarchive.exporter.recipe.api
                                .RecipeExportApi.exportNamespace(), rel);
            }
            assets.add(new io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeAsset(
                    key, type, width, height, "", rel));
            return key;
        } catch (Throwable t) {
            return "";
        }
    }

    /** 阶段 A：只把底图（首帧 PNG + 动图 GIF）写进资产与缓存，不产出记录。 */
    private void storeBackgroundOnly(
            io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeCollector collector, Entry entry) {
        try {
            if (animFramePng == null || animFramePng.isEmpty()) {
                return;
            }
            String cacheKey = patternKey(entry.category().getRecipeType().getUid().toString(),
                    animLayout);
            java.awt.image.BufferedImage first = javax.imageio.ImageIO.read(
                    new java.io.ByteArrayInputStream(animFramePng.get(0)));
            String bgKey = "";
            if (first != null) {
                byte[] png = io.github.zgxhzhr.meowarchive.exporter.render.ImageUtil.png(first);
                // 立即落盘，资产表只留路径
                bgKey = storeBigBytesWithKey(collector.assets(), "bg:" + pixelHash(first),
                        png, "png",
                        io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeAsset.TYPE_BACKGROUND,
                        first.getWidth(), first.getHeight());
            }
            String animKey = "";
            int frames = 0;
            if (animFramePng.size() >= 2) {
                java.util.List<java.awt.image.BufferedImage> list = new java.util.ArrayList<>();
                for (byte[] png : animFramePng) {
                    java.awt.image.BufferedImage img = javax.imageio.ImageIO.read(
                            new java.io.ByteArrayInputStream(png));
                    if (img != null) {
                        list.add(img);
                    }
                }
                if (list.size() >= 2) {
                    // 合并相邻相同帧，丢弃重复画面
                    java.util.List<byte[]> merged = new java.util.ArrayList<>();
                    java.util.List<Integer> delays = new java.util.ArrayList<>();
                    byte[] prevPng = null;
                    for (byte[] png : animFramePng) {
                        // 字节级去重：不解码，内存只留 PNG
                        if (prevPng != null && java.util.Arrays.equals(prevPng, png)) {
                            int last = delays.size() - 1;
                            delays.set(last, delays.get(last) + FRAME_DELAY_MS);
                        } else {
                            merged.add(png);
                            delays.add(FRAME_DELAY_MS);
                        }
                        prevPng = png;
                    }
                    byte[] gif = merged.size() >= 2
                            ? io.github.zgxhzhr.meowarchive.exporter.recipe.GifEncoder
                                    .encodeFromPngs(merged, delays)
                            : null;
                    if (gif != null && gif.length > 0) {
                        animKey = storeBigBytes(collector.assets(), gif, "gif",
                                io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeAsset.TYPE_BACKGROUND,
                                animWidth, animHeight);
                        frames = list.size();
                    }
                }
            }
            dumpDebugPair(bgKey);
            io.github.zgxhzhr.meowarchive.exporter.ExporterLog.LOG.info(
                    "BGDEC|{}|anim={}|frames={}|maxDiffFirst={}",
                    bgKey, animKey == null || animKey.isBlank() ? "none" : animKey, frames,
                    String.format("%.5f", animMaxDiffFromFirst));
            BG_CACHE.put(cacheKey, new CachedBg(bgKey, animKey, frames, ""));
            // 图案键本身就是稳定标识，采集完直接登记，不需要再渲染比对像素
            if (animKey != null && !animKey.isBlank()) {
                animFor.add(cacheKey);
                categoryAnimated.put(entry.category().getRecipeType().getUid().toString(), true);
            } else {
                // 登记为静态：后续同画面探针命中即可跳过采集
                if (animFirstImage != null) {
                    animByShape.put("shape:" + entry.category().getRecipeType().getUid()
                            + "|" + pixelHash(animFirstImage), "");
                }
            }
        } catch (Throwable ignored) {
            // 单类别失败不影响整体
        }
    }

    /** 非空流体：有流体、有变体且数量为正。 */
    private static boolean isFluidPresent(IJeiFluidIngredient ingredient) {
        return ingredient != null && !ingredient.getFluidVariant().isBlank()
                && ingredient.getAmount() > 0;
    }

    /** 流体静态平面图标：复用导出机的流体渲染。 */
    private static String storeFluidIcon(
            io.github.zgxhzhr.meowarchive.exporter.recipe.AssetTable assets,
            IJeiFluidIngredient fi, int size) {
        try {
            FluidVariant variant = fi.getFluidVariant();
            var fluid = variant.getFluid();
            var id = net.minecraft.core.registries.BuiltInRegistries.FLUID.getKey(fluid);
            var target = io.github.zgxhzhr.meowarchive.exporter.core.Target
                    .fluid(id, fluid);
            // 填真实贴图：Target.fluid 只建对象，不填 still/flow，否则 renderFlat 无图可画。
            // 26.x 起 FluidVariantRendering 不再提供 getSprites/getSprite，改从流体模型取。
            var modelManager = net.minecraft.client.Minecraft.getInstance().getModelManager();
            var fluidModel = modelManager.getFluidStateModelSet().get(fluid.defaultFluidState());
            var stillSprite = fluidModel.stillMaterial().sprite();
            var flowingSprite = fluidModel.flowingMaterial().sprite();
            if (stillSprite != null) {
                target.stillTexture = stillSprite.atlasLocation();
            }
            if (flowingSprite != null) {
                target.flowingTexture = flowingSprite.atlasLocation();
            }
            target.fluidColor = net.fabricmc.fabric.api.transfer.v1.client.fluid
                    .FluidVariantRendering.getColor(variant);
            // 药水颜色在组件里（PotionContents.getColor），流体变体的 tint 只是默认色
            var potion = variant.getComponents()
                    .get(net.minecraft.core.component.DataComponents.POTION_CONTENTS);
            var image = renderFluidFlatSync(target, size);
            if (image == null) {
                io.github.zgxhzhr.meowarchive.exporter.ExporterLog.LOG.warn(
                        "FICON|{}|renderFlat=null|still={}|flow={}",
                        id, target.stillTexture, target.flowingTexture);
                return "";
            }
            return storePng(assets, image, size);
        } catch (Throwable t) {
            io.github.zgxhzhr.meowarchive.exporter.ExporterLog.LOG.warn(
                    "FICON|exception|{}", t.toString());
            return "";
        }
    }

    /** 流体动图：贴图本身有动画时才有（平面）。 */
    private static String storeFluidAnimIcon(
            io.github.zgxhzhr.meowarchive.exporter.recipe.AssetTable assets,
            IJeiFluidIngredient fi, int size) {
        try {
            FluidVariant variant = fi.getFluidVariant();
            var fluid = variant.getFluid();
            var id = net.minecraft.core.registries.BuiltInRegistries.FLUID.getKey(fluid);
            var target = io.github.zgxhzhr.meowarchive.exporter.core.Target
                    .fluid(id, fluid);
            var sprite = net.minecraft.client.Minecraft.getInstance().getModelManager()
                    .getFluidStateModelSet()
                    .get(fluid.defaultFluidState())
                    .stillMaterial()
                    .sprite();
            if (sprite == null) {
                return "";
            }
            target.stillTexture = sprite.atlasLocation();
            target.fluidColor = net.fabricmc.fabric.api.transfer.v1.client.fluid
                    .FluidVariantRendering.getColor(variant);
            var anim = io.github.zgxhzhr.meowarchive.exporter.render.FluidCubeAnimator
                    .renderFlat(target, size);
            return anim == null ? "" : storeGif(assets, anim.frames, anim.delaysMillis);
        } catch (Throwable t) {
            return "";
        }
    }

    /** 物品动图图标：复用导出机的 AnimatedIconRenderer. */
    private static String storeItemAnimIcon(
            io.github.zgxhzhr.meowarchive.exporter.recipe.AssetTable assets,
            net.minecraft.world.item.ItemStack stack, int size) {
        try {
            var reason = new StringBuilder();
            var anim = io.github.zgxhzhr.meowarchive.exporter.render.AnimatedIconRenderer
                    .render(stack, size, reason);
            return anim == null ? "" : storeGif(assets, anim.frames, anim.delaysMillis);
        } catch (Throwable t) {
            return "";
        }
    }

    private static String storePng(
            io.github.zgxhzhr.meowarchive.exporter.recipe.AssetTable assets,
            java.awt.image.BufferedImage image, int size) throws java.io.IOException {
        byte[] png = io.github.zgxhzhr.meowarchive.exporter.render.ImageUtil.png(image);
        String key = "icon:" + io.github.zgxhzhr.meowarchive.exporter.recipe.Hashes
                .sha256Hex(png).substring(0, 16);
        assets.add(new io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeAsset(
                key, io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeAsset.TYPE_ICON,
                size, size, java.util.Base64.getEncoder().encodeToString(png)));
        return key;
    }

    private static String storeGif(
            io.github.zgxhzhr.meowarchive.exporter.recipe.AssetTable assets,
            java.util.List<java.awt.image.BufferedImage> frames,
            java.util.List<Integer> delays) throws java.io.IOException {
        if (frames == null || frames.size() < 2) {
            return "";
        }
        byte[] gif = io.github.zgxhzhr.meowarchive.exporter.render.ImageUtil.gif(frames, delays);
        if (gif == null || gif.length == 0) {
            return "";
        }
        String key = "icon:" + io.github.zgxhzhr.meowarchive.exporter.recipe.Hashes
                .sha256Hex(gif).substring(0, 16);
        assets.add(new io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeAsset(
                key, io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeAsset.TYPE_ICON,
                frames.get(0).getWidth(), frames.get(0).getHeight(),
                java.util.Base64.getEncoder().encodeToString(gif)));
        return key;
    }

    /** 统计每个像素在本次观察中"变化"的次数：反复变化的才是动画，噪声是随机的。 */
    private void accumulateChanges(java.awt.image.BufferedImage a,
            java.awt.image.BufferedImage b) {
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
            java.nio.file.Path root = io.github.zgxhzhr.meowarchive.exporter.recipe.api
                    .RecipeExportApi.outputRoot();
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
    private static boolean hasCoherentChange(java.awt.image.BufferedImage a,
            java.awt.image.BufferedImage b) {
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
    private static String pixelHash(java.awt.image.BufferedImage image) {
        try {
            int w = image.getWidth();
            int h = image.getHeight();
            int[] px = image.getRGB(0, 0, w, h, null, 0, w);
            java.nio.ByteBuffer buf = java.nio.ByteBuffer.allocate(px.length * 4 + 8);
            buf.putInt(w).putInt(h);
            for (int p : px) {
                buf.putInt(p);
            }
            return io.github.zgxhzhr.meowarchive.exporter.recipe.Hashes
                    .sha256Hex(buf.array()).substring(0, 16);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 两帧之间不同的像素数量；用于"变化占比"与"相同帧合并"。 */
    private static int diffPixels(java.awt.image.BufferedImage a, java.awt.image.BufferedImage b) {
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
    private static String coarseSig(java.awt.image.BufferedImage image) {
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
    private static String hashImage(java.awt.image.BufferedImage image) {
        try {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            javax.imageio.ImageIO.write(image, "png", out);
            return io.github.zgxhzhr.meowarchive.exporter.recipe.Hashes
                    .sha256Hex(out.toByteArray()).substring(0, 16);
        } catch (Throwable t) {
            return String.valueOf(System.nanoTime());
        }
    }

    // ---- 跨帧采集：动图由类别按 tick/墙钟驱动，必须跨渲染帧采 ----
    private Object animEntry;
    private IRecipeLayoutDrawable<?> animLayout;
    private java.util.List<byte[]> animFramePng;
    private java.util.List<String> animSigs;
    /** 本次采集出现过的粗签名，用于判断画面是否真有变化。 */
    private final java.util.Set<String> animSeenSigs = new java.util.HashSet<>();
    /** 上一帧图像，用于按"变化像素占比"判断是否算变化。 */
    private java.awt.image.BufferedImage animLastImage;
    /** 本次采集中相邻帧差异占比的最大值。 */
    private double animMaxDiffRatio;
    /** 首帧图像与"相对首帧的最大变化占比"，慢动画也能被识别。 */
    private java.awt.image.BufferedImage animFirstImage;
    private double animMaxDiffFromFirst;
    /** 观察期内是否出现过成块的真实变化。 */
    private boolean animCoherentChange;
    /** 上次存帧时"相对首帧的差异比例"，用于判断差异是否还在增长。 */
    private double animSavedDiff;
    /** 每个像素的变化次数。 */
    private int[] animChangeCounts;
    private int animWidth;
    private int animHeight;
    private long animLastSample;
    private boolean animPeriodic = true;
    private String animCacheKey;
    private int animSamples;
    private long animStart;

    @Override
    public String scanPattern(Object entryObj,
            io.github.zgxhzhr.meowarchive.exporter.recipe.AssetTable assets) {
        try {
            Entry entry = (Entry) entryObj;
            IJeiRuntime rt = Internal.getJeiRuntime();
            var opt = rt.getRecipeManager().createRecipeLayoutDrawable(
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
            IJeiRuntime rt = Internal.getJeiRuntime();
            var opt = rt.getRecipeManager().createRecipeLayoutDrawable(
                    (IRecipeCategory) entry.category(), entry.recipe(),
                    rt.getJeiHelpers().getFocusFactory().getEmptyFocusGroup());
            if (opt.isEmpty()) {
                return null;
            }
            var layout = (IRecipeLayoutDrawable<?>) opt.get();
            // 与缓存键完全一致：类别 + 尺寸 + 槽位指纹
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
            IJeiRuntime rt = Internal.getJeiRuntime();
            java.util.Optional<?> opt = rt.getRecipeManager().createRecipeLayoutDrawable(
                    (IRecipeCategory) entry.category(), entry.recipe(),
                    rt.getJeiHelpers().getFocusFactory().getEmptyFocusGroup());
            if (opt.isEmpty()) {
                return true;
            }
            IRecipeLayoutDrawable<?> layout = (IRecipeLayoutDrawable<?>) opt.get();
            String cacheKey = patternKey(entry.category().getRecipeType().getUid().toString(), layout);
            // 阶段 A 期间：先用静态渲染盘点图案（不采动画），采到新图案才开始采
            if (io.github.zgxhzhr.meowarchive.exporter.recipe.api.RecipeExportApi
                    .backgroundPhase()) {
                // 不做像素级复用：不同类别/不同配方的底图可能像素相同但动画不同，
                // 复用会导致"该动的一直是静态图"。只按图案键去重。
                // 用图案键判定（像素哈希会随动画相位漂移，不能作为标识）
                // 只按单个图案判定，不做类别级短路：
                // 同类别里可能同时存在静态图案和动画图案，整类跳过会漏掉动画
                boolean skip = animFor.contains(cacheKey) || !animAttempted.add(cacheKey);
                if (skip) {
                    // 跳过采集也必须登记缓存，否则导出阶段会认为是新图案又采一遍
                    if (!BG_CACHE.containsKey(cacheKey)) {
                        RecipeExportRenderer.Rendered still =
                                RecipeExportRenderer.render(layout, true, true, 20);
                        String stillKey = storeImage(collector.assets(), still.image());
                        BG_CACHE.put(cacheKey, new CachedBg(stillKey, "", 0, ""));
                    }
                    return true;
                }
            }
            // 该布局已采过动画时，还要看这条配方的「填充模式」是否也采过：
            // 同布局不同图案（哪些格子有料）画面不同，必须各自采一次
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
            io.github.zgxhzhr.meowarchive.exporter.ExporterLog.LOG.info(
                    "ANIMCAP|{}|{}", cacheKey, animFor.size());
            if (!io.github.zgxhzhr.meowarchive.exporter.recipe.api.RecipeExportApi
                    .animatedEnabled()
                    && !io.github.zgxhzhr.meowarchive.exporter.recipe.api.RecipeExportApi
                            .isForceAnimated("", entry.category().getRecipeType().getUid().toString())) {
                // 未启用动图导出：直接渲染一帧静态底图
                renderOne(entryObj, collector);
                return true;
            }
            animCacheKey = cacheKey;
            // 首帧与后续逐帧采样用相同的 warmup（1），
            // 否则首帧与其余帧相差若干帧的动画进度，会被误判成"画面在变"
            RecipeExportRenderer.Rendered first = RecipeExportRenderer.render(layout, true, true, 20);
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
            // 按 ~50ms（一 tick）采样：动画状态按 tick 变化，逐帧采样只会得到重复帧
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
                // JEI 官方动画（IDrawableAnimated）走 TickTimer，可被拨快：
                // 每次采样推进 1 秒，让一个周期在几十帧内走完
                mezz.jei.common.export.ExportClock.advance(1000L);
                // 快进时相位跳步，"回到首帧"很难精确命中，直接按帧数封顶
                if (animFramePng != null && animFramePng.size() >= 120) {
                    finishFrames(collector);
                    return true;
                }
            }
            RecipeExportRenderer.Rendered next = RecipeExportRenderer.render(animLayout, true, true, 20);
            byte[] png = toPng(next.image());
            // 变化像素占比 < 0.1% 视为未变化（渲染抖动不影响判定）
            java.awt.image.BufferedImage prevImage = animLastImage;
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
            // 有"成块"的真实变化才算动画；零散噪声不算
            if (!animCoherentChange && hasCoherentChange(animFirstImage, next.image())) {
                animCoherentChange = true;
            }
            accumulateChanges(prevImage, next.image());
            // 是否"值得存一帧"由成块变化决定：渐进式动画每帧只变一点点，
            // 用比例阈值会永远存不下帧，最后被当成静态
            // 相对首帧的差异还在增长 → 说明画面在持续变化，存这一帧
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
            // 静态判定：至少观察 1 秒，且相对首帧的变化始终很小 → 静态
            // 判据：8 秒内相对首帧从没出现过"超过容差"的像素差异 → 才算静态
            // 实测：静态抖动约 0.3%，真动画 ≥3%；阈值取 1% 可稳定区分
            if (elapsedMs >= 3000 && animSamples >= 12 && animMaxDiffFromFirst < 0.01) {
                finishFrames(collector);
                return true;
            }
            // 只用"相对首帧的累积变化"作为静态判据；
            // 之前的"签名种类<=2"会误杀慢动画（单帧变化小但总变化大）

            if (sig.equals(animSigs.get(animSigs.size() - 1))) {
                // 状态没变：继续等到下一个 tick，或到 30 秒兜底
                if (elapsedMs >= capMs) {
                    finishFrames(collector);
                    return true;
                }
                return false;
            }
            animFramePng.add(png);
            animSigs.add(sig);

            // 回到首帧 = 完整周期（至少 20 帧才认，避免前几帧巧合相同就收尾）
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

    /** 返回最小周期（帧），找不到返回 0。要求至少覆盖一个完整重复段。 */
    private static int periodFrames(java.util.List<String> sigs) {
        int n = sigs.size();
        for (int t = 1; t <= n / 2; t++) {
            boolean ok = true;
            for (int i = 0; i + t < n; i++) {
                if (!sigs.get(i).equals(sigs.get(i + t))) {
                    ok = false;
                    break;
                }
            }
            if (ok) {
                return t;
            }
        }
        return 0;
    }

    private int framesLogged;

    private void finishFrames(RecipeCollector collector) {
        try {
            if (framesLogged < 8 && animFramePng != null) {
                framesLogged++;
                io.github.zgxhzhr.meowarchive.exporter.ExporterLog.LOG.info(
                        "跨帧采集：{} 帧（{}）", animFramePng.size(),
                        ((Entry) animEntry).category().getRecipeType().getUid());
            }
            io.github.zgxhzhr.meowarchive.exporter.ExporterLog.LOG.info(
                    "CAPDONE|{}|frames={}|maxDiffFirst={}|seen={}",
                    ((Entry) animEntry).category().getRecipeType().getUid(),
                    animFramePng == null ? 0 : animFramePng.size(),
                    String.format("%.5f", animMaxDiffFromFirst),
                    animSeenSigs.size());
            Entry entry = (Entry) animEntry;
            if (io.github.zgxhzhr.meowarchive.exporter.recipe.api.RecipeExportApi
                    .backgroundPhase()) {
                storeBackgroundOnly(collector, entry);
                return;
            }
            RecipeRecord record = build(entry.category(), entry.recipe(), animLayout, collector);
            if (record == null) {
                io.github.zgxhzhr.meowarchive.exporter.ExporterLog.LOG.warn(
                        "动图记录为空: {}", entry.category().getRecipeType().getUid());
                return;
            }
            if (animFramePng != null && animFramePng.size() >= 2) {
                int total;
                if (animPeriodic) {
                    // 末尾那帧等于首帧，去掉后循环才无缝
                    total = animFramePng.size() > 1 ? animFramePng.size() - 1 : animFramePng.size();
                } else {
                    // 非周期：保留全部已采帧（最多 1200 帧 = 60 秒），
                    // 截成固定窗口会让动画看起来"没有完整周期"
                    total = Math.min(1200, animFramePng.size());
                }
                int take = total;
                java.util.List<java.awt.image.BufferedImage> outFrames = new java.util.ArrayList<>(take);
                java.util.List<byte[]> srcFrames = animFramePng.subList(0, take);
                for (byte[] png : srcFrames) {
                    try {
                        outFrames.add(javax.imageio.ImageIO.read(
                                new java.io.ByteArrayInputStream(png)));
                    } catch (Exception ignored) {
                        // 单帧解不开就跳过
                    }
                }
                // 合并相邻相同帧：丢弃重复画面，把时长累加到前一帧
                java.util.List<byte[]> merged = new java.util.ArrayList<>();
                    java.util.List<Integer> delays = new java.util.ArrayList<>();
                    byte[] prevPng = null;
                    for (byte[] png : animFramePng) {
                        // 字节级去重：不解码，内存只留 PNG
                        if (prevPng != null && java.util.Arrays.equals(prevPng, png)) {
                            int last = delays.size() - 1;
                            delays.set(last, delays.get(last) + FRAME_DELAY_MS);
                        } else {
                            merged.add(png);
                            delays.add(FRAME_DELAY_MS);
                        }
                        prevPng = png;
                    }
                    byte[] gif = merged.size() >= 2
                            ? io.github.zgxhzhr.meowarchive.exporter.recipe.GifEncoder
                                    .encodeFromPngs(merged, delays)
                            : null;
                if (gif == null) {
                    io.github.zgxhzhr.meowarchive.exporter.ExporterLog.LOG.warn(
                            "动图编码返回 null: {} 帧", animFramePng.size());
                }
                if (gif != null) {
                    // GIF 直接落盘，资产表只留路径
                    String animKey = storeBigBytes(collector.assets(), gif, "gif",
                            io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeAsset.TYPE_BACKGROUND,
                            animWidth, animHeight);
                    if (animKey != null && !animKey.isBlank()) {
                        record.backgroundAnim = animKey;
                        record.backgroundFrames = outFrames.size();
                    }
                }
            }
            if (false && animCacheKey != null && record.background != null) {
                BG_CACHE.put(animCacheKey, new CachedBg(record.background,
                        record.backgroundAnim, record.backgroundFrames,
                        animSigs == null || animSigs.isEmpty() ? "" : animSigs.get(0)));
            }
            collector.accept(record);
        } catch (Throwable ignored) {
            // 单段失败不影响整体
        } finally {
            // 立刻释放本段帧缓存：109 个图案累积起来会吃光堆内存
            animFramePng = null;
            animSigs = null;
            animEntry = null;
            animLayout = null;
        }
    }

    /** 目标模组的物品 id 集合（导出开始算一次）。 */
    private java.util.Set<String> targetItems;

    private java.util.Set<String> targetItems() {
        if (targetItems != null) {
            return targetItems;
        }
        java.util.Set<String> set = new java.util.HashSet<>();
        for (net.minecraft.world.item.Item item : net.minecraft.core.registries.BuiltInRegistries.ITEM) {
            var key = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(item);
            if (key != null && key.getNamespace().equals(namespace)) {
                set.add(key.toString());
            }
        }
        targetItems = set;
        return set;
    }

    /** 这条配方的产出是否属于目标模组的物品集。 */
    /** 诊断用：把配方输入物品拼成一行，便于定位被过滤的配方。 */
    private static String ingredientSummary(Object recipe) {
        try {
            var r = (net.minecraft.world.item.crafting.Recipe<?>) recipe;
            java.util.List<String> ids = new java.util.ArrayList<>();
            for (var ing : r.placementInfo().ingredients()) {
                for (var st : ing.items().toList()) {
                    ids.add(net.minecraft.core.registries.BuiltInRegistries.ITEM
                            .getKey(st.value()).toString());
                }
            }
            return recipe.getClass().getSimpleName() + "|" + ids;
        } catch (Throwable t) {
            return String.valueOf(recipe);
        }
    }

    private Boolean producesTarget(Object recipe) {
        try {
            Object raw = recipe;
            if (raw instanceof net.minecraft.world.item.crafting.RecipeHolder<?> holder) {
                raw = holder.value();
            }
            if (!(raw instanceof net.minecraft.world.item.crafting.Recipe<?> r)) {
                return null;
            }
            var mc = net.minecraft.client.Minecraft.getInstance();
            var server = mc.getSingleplayerServer();
            if (server == null) {
                return null;
            }
            net.minecraft.world.item.ItemStack result = primaryResult(r);
            if (result == null || result.isEmpty()) {
                return null;
            }
            String id = net.minecraft.core.registries.BuiltInRegistries.ITEM
                    .getKey(result.getItem()).toString();
            return targetItems().contains(id);
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean guiOnlyMode() {
        return io.github.zgxhzhr.meowarchive.exporter.recipe.api.RecipeExportApi.guisOnly();
    }

    /** 缓存的底图（按类别 + 尺寸）。 */
    private static final class CachedBg {
        String key;
        String anim;
        int frames;
        String hash;
        boolean stable;
        boolean rejected;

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
    /** 类别是否已判定为静态：静态类别的其余图案不必再等超时。 */
    private static final java.util.Map<String, Boolean> categoryAnimated = new java.util.HashMap<>();
    /** 每类别已连续判为静态的图案数；满 3 个才把整类视为静态。 */
    private static final java.util.Map<String, Integer> categoryStaticStreak = new java.util.HashMap<>();

    /** 静态底图哈希 → 已采好的动图键：画面相同就复用，避免重复采集。 */
    private static final java.util.Map<String, String> animByShape = new java.util.HashMap<>();

    /** 已经采过的图案键：同一图案键最多采一次，防止标识漂移导致无限重采。 */
    private static int wroteOnce;

    /** -Dmeowarchive.fastJeiClock=true 时，按帧推进 JEI 动画时钟而不是等真实时间。 */
    private static final boolean fastJeiClock =
            Boolean.parseBoolean(System.getProperty("meowarchive.fastJeiClock", "false"));

    /** 每帧代表的时长：快进时钟下每帧推进 1 秒，GIF 也按 1 秒播。 */
    private static final int FRAME_DELAY_MS = fastJeiClock ? 1000 : 50;

    private static final java.util.Set<String> animAttempted = new java.util.HashSet<>();

    /** 图案哈希 → 动图资产键（显式表，避免靠推断）。 */
    private static final java.util.Map<String, String> animOfPattern = new java.util.HashMap<>();

    /** 已经有动图变体的底图哈希（按填充模式，而不是按布局）。 */
    private static final java.util.Set<String> animFor = new java.util.HashSet<>();
    private static int bgCacheHits;

    /** 导出开始时清缓存统计。 */
    static void resetBgCache() {
        BG_CACHE.clear();
        animAttached.clear();
        animFor.clear();
        animOfPattern.clear();
        animAttempted.clear();
        animByShape.clear();
        categoryAnimated.clear();
        categoryStaticStreak.clear();
        bgCacheHits = 0;
    }

    private static final java.util.Map<String, String> EN_CACHE = new java.util.HashMap<>();
    private static final java.util.Set<String> EN_LOADED = new java.util.HashSet<>();

    /** 从物品所属命名空间的 en_us.json 取英文名；读不到就退回注册名的 path。 */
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
            var id = BuiltInRegistries.ITEM.getKey(stack.getItem());
            String ns = id.getNamespace();
            String cacheKey = ns + "/" + lang;
            if (EN_LOADED.add(cacheKey)) {
                var rm = net.minecraft.client.Minecraft.getInstance().getResourceManager();
                var res = rm.getResource(net.minecraft.resources.Identifier
                        .fromNamespaceAndPath(ns, "lang/" + lang + ".json"));
                if (res.isPresent()) {
                    try (var in = res.get().open()) {
                        var json = com.google.gson.JsonParser.parseReader(
                                new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8));
                        for (var e : json.getAsJsonObject().entrySet()) {
                            EN_CACHE.put(cacheKey + "|" + e.getKey(), e.getValue().getAsString());
                        }
                    }
                }
            }
            return EN_CACHE.get(cacheKey + "|" + stack.getItem().getDescriptionId());
        } catch (Throwable t) {
            return null;
        }
    }

    /** 用配方自身的 Codec 编码出原文 JSON；不支持的配方返回 null。 */
    /** 优先读数据包原文；读不到再用 Codec 编码；都不行返回 null。 */
    /** 配方实例 → 数据包 id 的身份映射（JEI 运行时持有全部 RecipeHolder）。 */
    private static java.util.Map<Object, net.minecraft.resources.Identifier> ID_MAP;

    private static java.util.Map<Object, net.minecraft.resources.Identifier> idMap() {
        if (ID_MAP == null) {
            ID_MAP = new java.util.IdentityHashMap<>();
            try {
                var holders = mezz.jei.common.Internal.getClientSyncedRecipes();
                if (holders != null) {
                    for (var h : holders.values()) {
                        ID_MAP.put(h.value(), h.id().identifier());
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return ID_MAP;
    }

    private static com.google.gson.JsonObject rawOf(Object recipe) {
        try {
            if (recipe instanceof net.minecraft.world.item.crafting.RecipeHolder<?> holder) {
                var raw = rawFromPack(holder.id().identifier());
                if (raw != null) {
                    return raw;
                }
                Object value = holder.value();
                if (value instanceof net.minecraft.world.item.crafting.Recipe<?> r) {
                    return encode(r);
                }
                return null;
            }
            if (recipe instanceof net.minecraft.world.item.crafting.Recipe<?> r) {
                return encode(r);
            }
        } catch (Throwable t) {
            ExporterLog.LOG.debug("配方原文获取失败: {}", t.toString());
        }
        return null;
    }

    private static com.google.gson.JsonObject encode(net.minecraft.world.item.crafting.Recipe<?> r) {
        var encoded = net.minecraft.world.item.crafting.Recipe.DIRECT_CODEC
                .encodeStart(com.mojang.serialization.JsonOps.INSTANCE, r);
        return encoded.result().map(v -> v.getAsJsonObject()).orElse(null);
    }

    /** 按配方 id 在资源包里找 data/<ns>/recipe/<path>.json —— 这是数据包原文，含全部字段。 */

    private static com.google.gson.JsonObject rawFromPack(net.minecraft.resources.Identifier id) {
        // 不同模组把配方放在 recipe/ 或 recipes/ 下，两种都要试
        for (String dir : new String[]{"recipe", "recipes"}) {
            var raw = rawFromPackDir(id, dir);
            if (raw != null) {
                return raw;
            }
        }
        return null;
    }

    private static com.google.gson.JsonObject rawFromPackDir(net.minecraft.resources.Identifier id,
                                                             String dir) {
        // 配方 id 的 path 可能以 "/" 开头，必须规范掉，否则拼出 "recipe//xxx.json" 并刷屏报错
        String sub = id.getPath().startsWith("/") ? id.getPath().substring(1) : id.getPath();
        var loc = net.minecraft.resources.Identifier.fromNamespaceAndPath(
                id.getNamespace(), dir + "/" + sub + ".json");
        // 数据包在服务端资源里；客户端资源管理器看不到模组数据，必须先问单机服务端
        var mc = net.minecraft.client.Minecraft.getInstance();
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
            if (raw.has("neoforge:conditions")) {
                raw.getAsJsonArray("neoforge:conditions")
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
            // root 级 weight（部分模组放在顶层）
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

    /** 把图片存进资产表并返回键。 */
    private static String storeImage(io.github.zgxhzhr.meowarchive.exporter.recipe.AssetTable assets,
                                     java.awt.image.BufferedImage image) {
        try {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            javax.imageio.ImageIO.write(image, "png", out);
            byte[] png = out.toByteArray();
            String key = "bg:" + pixelHash(image);
            return storeBigBytesWithKey(assets, key, png, "png",
                    io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeAsset.TYPE_BACKGROUND,
                    image.getWidth(), image.getHeight());
        } catch (Throwable t) {
            return "";
        }
    }

    /** 渲染物品图标并登记成资产，返回键；失败返回空串。 */
    private static String storeIcon(io.github.zgxhzhr.meowarchive.exporter.recipe.AssetTable assets,
                                    ItemStack stack, int size) {
        try {
            java.awt.image.BufferedImage image =
                    renderIconSync(stack, size);
            if (image == null) {
                return "";
            }
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            javax.imageio.ImageIO.write(image, "png", out);
            byte[] png = out.toByteArray();
            String key = "icon:" + io.github.zgxhzhr.meowarchive.exporter.recipe.Hashes
                    .sha256Hex(png).substring(0, 16);
            assets.add(new io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeAsset(
                    key, io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeAsset.TYPE_ICON,
                    image.getWidth(), image.getHeight(),
                    java.util.Base64.getEncoder().encodeToString(png)));
            return key;
        } catch (Throwable t) {
            return "";
        }
    }

    /**
     * 同步版物品图标渲染。
     *
     * <p>1.21.9 起 {@code ItemIconRenderer} 只有 {@code renderAsync}：离屏结果经由 GPU 围栏任务
     * 回调交付。这里自己轮询 {@code executePendingTasks()} 把它等成同步结果，调用方无需改结构。
     */
    private static java.awt.image.BufferedImage renderIconSync(ItemStack stack, int size) {
        java.awt.image.BufferedImage[] holder = new java.awt.image.BufferedImage[1];
        boolean[] finished = new boolean[1];
        io.github.zgxhzhr.meowarchive.exporter.render.ItemIconRenderer.renderAsync(stack, size, image -> {
            holder[0] = image;
            finished[0] = true;
        });
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (!finished[0] && System.nanoTime() < deadline) {
            com.mojang.blaze3d.systems.RenderSystem.executePendingTasks();
            if (!finished[0]) {
                try {
                    Thread.sleep(1L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        return holder[0];
    }

    /**
     * 流体平面图标的同步包装：26.2 起 {@code FluidIconRenderer} 只有带回调的 {@code renderFlat}，
     * 与 {@code renderIconSync} 同样的轮询方式把它等成同步结果。
     */
    private static java.awt.image.BufferedImage renderFluidFlatSync(
            io.github.zgxhzhr.meowarchive.exporter.core.Target target, int size) {
        java.awt.image.BufferedImage[] holder = new java.awt.image.BufferedImage[1];
        boolean[] finished = new boolean[1];
        io.github.zgxhzhr.meowarchive.exporter.render.FluidIconRenderer
                .renderFlat(target, size, image -> {
                    holder[0] = image;
                    finished[0] = true;
                });
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (!finished[0] && System.nanoTime() < deadline) {
            com.mojang.blaze3d.systems.RenderSystem.executePendingTasks();
            if (!finished[0]) {
                try {
                    Thread.sleep(1L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        return holder[0];
    }

    /** 取配方的首个产物；1.21.9 起 {@code Recipe#getResultItem} 被 display 取代。 */
    private static ItemStack primaryResult(net.minecraft.world.item.crafting.Recipe<?> recipe) {
        var level = net.minecraft.client.Minecraft.getInstance().level;
        if (level == null) {
            return ItemStack.EMPTY;
        }
        var context = net.minecraft.world.item.crafting.display.SlotDisplayContext.fromLevel(level);
        for (var display : recipe.display()) {
            ItemStack stack = display.result().resolveForFirstStack(context);
            if (stack != null && !stack.isEmpty()) {
                return stack;
            }
        }
        return ItemStack.EMPTY;
    }
}
























