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

import com.mojang.blaze3d.systems.RenderSystem;
import io.github.zgxhzhr.meowarchive.exporter.render.IconCapture;
import mezz.jei.api.gui.IRecipeLayoutDrawable;
import mezz.jei.api.gui.ingredient.IRecipeSlotDrawable;
import mezz.jei.api.gui.ingredient.IRecipeSlotView;
import mezz.jei.common.export.ExportGuiGraphics;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.Rect2i;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 把一条 JEI 配方离屏渲染成图。
 *
 * <p>1.21.5 的渲染管线里，{@code RenderType} 自己决定画到哪个渲染目标（通常是主渲染目标），
 * 外部无法像 1.21.1 那样直接 {@code bindWrite} 到自建 framebuffer。喵呜档案导出机的
 * {@link IconCapture} 用 Mixin 把 {@code OutputStateShard} 的目标临时换掉，正是这条管线
 * 上的唯一正路，这里复用它：自建离屏纹理、设置正交投影与 3D 物品光照、执行配方自己的
 * {@code drawRecipe}，最后把颜色纹理回读到 CPU 并按布局矩形裁剪。
 *
 * <p>槽位矩形由 {@link RecipeExportSupport} 在渲染期采集，与图像同源，因此叠物品图层
 * 时不会错位。
 */
public final class RecipeExportRenderer {

	/** 导出时固定使用的 GUI 缩放（与玩家设置无关）。 */
	private static final double EXPORT_GUI_SCALE = 3.0;
	/** 正式绘制前的预热帧数：让动画型类别推进到稳定相位。 */
	private static final int WARMUP_FRAMES = 20;
	/** 回读是异步的（GPU fence），这里同步等待的上限，避免异常时把游戏卡死。 */
	private static final long READBACK_TIMEOUT_MS = 10_000L;

	/** 渲染结果：图像 + 槽位（相对图像左上角的像素坐标）。 */
	public record Rendered(BufferedImage image, List<RecipeExportSupport.SlotBounds> slots,
			List<TextBounds> texts) {
	}

	/** 一段被记录的文字在图像里的像素坐标。 */
	public record TextBounds(String text, int x, int y) {
	}

	private RecipeExportRenderer() {
	}

	/**
	 * @param layout    要渲染的配方布局
	 * @param skipItems true 时只画底板（干净底图），false 时画完整配方
	 */
	public static Rendered render(IRecipeLayoutDrawable<?> layout, boolean skipItems) {
		return render(layout, skipItems, true, 0);
	}

	/**
	 * @param skipItems 是否抑制物品
	 * @param skipText  是否抑制文字（false 时文字正常绘制，用于生成"文字层"图层）
	 */
	public static Rendered render(IRecipeLayoutDrawable<?> layout, boolean skipItems, boolean skipText) {
		return render(layout, skipItems, skipText, WARMUP_FRAMES);
	}

	/**
	 * @param warmupFrames 正式绘制前的预热帧数；动画型类别用，普通类别传 0 省时间
	 */
	public static Rendered render(IRecipeLayoutDrawable<?> layout, boolean skipItems, boolean skipText,
			int warmupFrames) {
		Minecraft client = Minecraft.getInstance();
		// 导出固定用 GUI 缩放 3：输出尺寸与玩家的界面缩放无关，同类底图唯一
		final double guiScale = EXPORT_GUI_SCALE;
		// 先定位再取矩形：rect 在 setPosition 之前是 (0,0)，会导致裁剪原点为负数
		final int pad = 8;
		layout.setPosition(pad, pad);
		Rect2i rect = layout.getRect();
		int width = Math.max(1, rect.getWidth());
		int height = Math.max(1, rect.getHeight());
		// 裁剪范围外扩 4 像素，含底板边框
		final int border = 4;
		int outWidth = Math.max(1, (int) Math.round((width + border * 2) * guiScale));
		int outHeight = Math.max(1, (int) Math.round((height + border * 2) * guiScale));
		// 图像原点是"布局矩形外扩 border"：绘制从 pad 开始，所以画布要能盖住 pad + 布局 + border
		int originX = (int) Math.round((rect.getX() - border) * guiScale);
		int originY = (int) Math.round((rect.getY() - border) * guiScale);
		// IconCapture 只支持正方形画布（它按 size×size 建纹理与正交投影）
		int canvas = Math.max(
				(int) Math.ceil((pad + width + border) * guiScale),
				(int) Math.ceil((pad + height + border) * guiScale)) + 2;

		AtomicReference<BufferedImage> captured = new AtomicReference<>();
		AtomicBoolean done = new AtomicBoolean();
		List<RecipeExportSupport.SlotBounds> recordedSlots;
		List<mezz.jei.common.export.ExportTextCapture.Record> recordedTexts;

		try {
			IconCapture.renderAsync(canvas, (graphics, buffers) -> {
				// 抑制文字时用子类（记录并跳过绘制）；否则用普通 graphics，让文字正常绘制
				GuiGraphics g = skipText
						? new ExportGuiGraphics(client, buffers)
						: new GuiGraphics(client, buffers);
				// 固定按 guiScale 放大：投影是 1 GUI 单位 = 1 像素
				g.pose().scale((float) guiScale, (float) guiScale, 1.0F);
				// 预热：动画型类别（如 Create 的装配序列）按帧推进，先空跑到稳定相位
				for (int warm = 0; warm < warmupFrames; warm++) {
					RecipeExportSupport.begin(skipItems, true);
					try {
						layout.drawRecipe(g, -1, -1);
					} finally {
						RecipeExportSupport.end();
					}
				}
				RecipeExportSupport.begin(skipItems, true);
				try {
					// 鼠标坐标传 -1：传 0,0 会落在第一格上，JEI 会画悬停高亮
					layout.drawRecipe(g, -1, -1);
				} finally {
					RecipeExportSupport.end();
				}
				g.flush();
			}, image -> {
				captured.set(image);
				done.set(true);
			});
		} catch (Throwable t) {
			throw new IllegalStateException("配方离屏渲染失败", t);
		} finally {
			// 槽位与文字在绘制时采集，必须在 drawRecipe 之后立刻取走
			recordedSlots = RecipeExportSupport.collectedSlots();
			recordedTexts = mezz.jei.common.export.ExportTextCapture.collected();
		}

		// 回读走 GPU fence：这里主动把待执行的回读任务推进掉，保持对外是同步接口
		long deadline = System.nanoTime() + READBACK_TIMEOUT_MS * 1_000_000L;
		while (!done.get() && System.nanoTime() < deadline) {
			RenderSystem.executePendingTasks();
			Thread.onSpinWait();
		}
		BufferedImage full = captured.get();
		if (full == null) {
			throw new IllegalStateException("配方回读超时或被跳过");
		}

		BufferedImage image = new BufferedImage(outWidth, outHeight, BufferedImage.TYPE_INT_ARGB);
		for (int y = 0; y < outHeight; y++) {
			int sy = originY + y;
			if (sy < 0 || sy >= full.getHeight()) {
				continue;
			}
			for (int x = 0; x < outWidth; x++) {
				int sx = originX + x;
				if (sx < 0 || sx >= full.getWidth()) {
					continue;
				}
				image.setRGB(x, y, full.getRGB(sx, sy));
			}
		}

		// 槽位坐标从 GUI 单位换算到图像像素：与底板同源，不会错位
		List<RecipeExportSupport.SlotBounds> slots = new ArrayList<>();
		for (RecipeExportSupport.SlotBounds slot : recordedSlots) {
			int sx = (int) Math.round(slot.x() * guiScale) - originX;
			int sy = (int) Math.round(slot.y() * guiScale) - originY;
			int sw = (int) Math.round(slot.width() * guiScale);
			int sh = (int) Math.round(slot.height() * guiScale);
			if (sx >= 0 && sy >= 0 && sx + sw <= outWidth && sy + sh <= outHeight) {
				slots.add(new RecipeExportSupport.SlotBounds(slot.index(), sx, sy, sw, sh));
			}
		}
		if (slots.isEmpty()) {
			// 兜底：槽位没被采集到时，直接用 JEI 的布局坐标（同为绝对坐标）
			int index = 0;
			for (IRecipeSlotView view : layout.getRecipeSlotsView().getSlotViews()) {
				if (view instanceof IRecipeSlotDrawable d) {
					Rect2i r = d.getRect();
					int sx = (int) Math.round(r.getX() * guiScale) - originX;
					int sy = (int) Math.round(r.getY() * guiScale) - originY;
					int sw = (int) Math.round(r.getWidth() * guiScale);
					int sh = (int) Math.round(r.getHeight() * guiScale);
					if (sx >= 0 && sy >= 0 && sx + sw <= outWidth && sy + sh <= outHeight) {
						slots.add(new RecipeExportSupport.SlotBounds(index, sx, sy, sw, sh));
					}
				}
				index++;
			}
		}

		// 文字同样从 GUI 单位换算到图像像素（与槽位一致的口径）
		List<TextBounds> texts = new ArrayList<>();
		for (mezz.jei.common.export.ExportTextCapture.Record t : recordedTexts) {
			int tx = (int) Math.round(t.x() * guiScale) - originX;
			int ty = (int) Math.round(t.y() * guiScale) - originY;
			if (tx >= 0 && ty >= 0 && tx < outWidth && ty < outHeight) {
				texts.add(new TextBounds(t.text(), tx, ty));
			}
		}

		return new Rendered(image, slots, texts);
	}
}
