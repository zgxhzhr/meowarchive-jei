/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */
/*
 * Copyright mezz/JustEnoughItems contributors. Licensed under the MIT License.
 * See LICENSE.txt at the project root.
 *
 * Added by MeowArchive on 2026-12-09 for recipe image export.
 *
 * 本文件是 1.19.x/1.18.x（PoseStack 时代，没有 GuiGraphics）的版本：
 * 离屏渲染用 RenderSystem + TextureTarget 手工搭投影/光照，配方由
 * 类别自己的 {@code draw(recipe, slotsView, poseStack, mouseX, mouseY)} 画。
 */

package mezz.jei.library.export;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Matrix4f;
import mezz.jei.api.gui.IRecipeLayoutDrawable;
import mezz.jei.api.gui.ingredient.IRecipeSlotDrawable;
import mezz.jei.api.gui.ingredient.IRecipeSlotView;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.Rect2i;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

/**
 * 把一条 JEI 配方离屏渲染成图。
 *
 * <p>做法参照 REI 的既有导出器：开一个窗口大小的 {@link TextureTarget}，设置正交投影与
 * 3D 物品光照，然后调用配方自己的 {@code drawRecipe}，最后按布局矩形裁剪。
 * 这样渲染者仍是 JEI 自己，不需要我们复刻各分类的绘制逻辑。
 *
 * <p>槽位矩形直接读 JEI 的 API（{@code IRecipeSlotDrawable#getRect}），
 * 与图像同源，因此叠物品图层时不会错位。
 */
public final class RecipeExportRenderer {

	/** 导出时固定使用的 GUI 缩放（与玩家设置无关）。 */
	private static final double EXPORT_GUI_SCALE = 3.0;
	/** 正式绘制前的预热帧数：让动画型类别推进到稳定相位。 */
	private static final int WARMUP_FRAMES = 20;

	public record Rendered(BufferedImage image, List<RecipeExportSupport.SlotBounds> slots) {
	}

	private RecipeExportRenderer() {
	}

	/**
	 * @param layout    要渲染的配方布局
	 * @param skipItems true 时只画底板（干净底图），false 时画完整配方
	 */
	public static Rendered render(IRecipeLayoutDrawable<?> layout, boolean skipItems) {
		return render(layout, skipItems, WARMUP_FRAMES);
	}

	/**
	 * @param warmupFrames 正式绘制前的预热帧数；动画型类别用，普通类别传 0 省时间
	 */
	public static Rendered render(IRecipeLayoutDrawable<?> layout, boolean skipItems, int warmupFrames) {
		Minecraft client = Minecraft.getInstance();
		Window window = client.getWindow();
		// 导出固定用 GUI 缩放 3：输出尺寸与玩家的界面缩放无关，同类底图唯一
		double guiScale = EXPORT_GUI_SCALE;
		// 先定位再取矩形：rect 在 setPosition 之前是 (0,0)，会导致裁剪原点为负数
		final int pad = 8;
		layout.setPosition(pad, pad);
		Rect2i rect = layout.getRect();
		int width = Math.max(1, rect.getWidth());
		int height = Math.max(1, rect.getHeight());

		// 先冲掉可能还在缓冲里的 GUI 顶点，避免串进离屏纹理
		client.renderBuffers().bufferSource().endBatch();

		RenderTarget renderTarget = new TextureTarget(window.getWidth(), window.getHeight(), true, false);
		renderTarget.bindWrite(true);
		RenderSystem.disableScissor();
		RenderSystem.clear(256, Minecraft.ON_OSX);

		Matrix4f ortho = Matrix4f.orthographic(0.0F,
				(float) ((double) window.getWidth() / guiScale),
				(float) ((double) window.getHeight() / guiScale),
				0.0F, 1000.0F, 3000.0F);
		RenderSystem.setProjectionMatrix(ortho);

		PoseStack modelView = RenderSystem.getModelViewStack();
		modelView.pushPose();
		modelView.setIdentity();
		modelView.translate(0.0D, 0.0D, -2000.0D);
		RenderSystem.applyModelViewMatrix();
		RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
		Lighting.setupFor3DItems();

		PoseStack pose = new PoseStack();
		// 预热：动画型类别（如 Create 的装配序列）按帧推进，先空跑若干帧到稳定相位
		for (int warm = 0; warm < warmupFrames; warm++) {
			RecipeExportSupport.begin(skipItems, true);
			try {
				layout.drawRecipe(pose, -1, -1);
			} finally {
				RecipeExportSupport.end();
			}
		}
		client.renderBuffers().bufferSource().endBatch();
		// 清掉预热留下的残留像素，再正式绘制一帧
		RenderSystem.clear(256, Minecraft.ON_OSX);

		RecipeExportSupport.begin(skipItems, true);
		try {
			// 鼠标坐标传 -1：传 0,0 会落在第一格上，JEI 会画悬停高亮
			layout.drawRecipe(pose, -1, -1);
		} finally {
			RecipeExportSupport.end();
		}
		client.renderBuffers().bufferSource().endBatch();

		NativeImage downloaded = new NativeImage(renderTarget.width, renderTarget.height, false);
		RenderSystem.bindTexture(renderTarget.getColorTextureId());
		downloaded.downloadTexture(0, false);
		downloaded.flipY();

		// 裁剪范围外扩 4 像素，含底板边框
		final int border = 4;
		int outWidth = Math.max(1, (int) Math.round((width + border * 2) * guiScale));
		int outHeight = Math.max(1, (int) Math.round((height + border * 2) * guiScale));
		// 图像原点是"布局矩形外扩 border"
		int originX = (int) Math.round((rect.getX() - border) * guiScale);
		int originY = (int) Math.round((rect.getY() - border) * guiScale);
		BufferedImage image = new BufferedImage(outWidth, outHeight, BufferedImage.TYPE_INT_ARGB);
		for (int y = 0; y < outHeight; y++) {
			for (int x = 0; x < outWidth; x++) {
				int abgr = downloaded.getPixelRGBA(x + originX, y + originY);
				int a = (abgr >>> 24) & 0xFF;
				int b = (abgr >>> 16) & 0xFF;
				int g = (abgr >>> 8) & 0xFF;
				int r = abgr & 0xFF;
				image.setRGB(x, y, (a << 24) | (r << 16) | (g << 8) | b);
			}
		}
		downloaded.close();

		// 槽位坐标直接读 JEI 的 API（getRect 是确定的布局坐标），不再靠绘制拦截+启发式
		List<RecipeExportSupport.SlotBounds> slots = new ArrayList<>();
		List<RecipeExportSupport.SlotBounds> rawSlots = new ArrayList<>();
		for (IRecipeSlotView view : layout.getRecipeSlotsView().getSlotViews()) {
			if (view instanceof IRecipeSlotDrawable drawable) {
				Rect2i r = drawable.getRect();
				rawSlots.add(new RecipeExportSupport.SlotBounds(rawSlots.size(),
						r.getX() + rect.getX(), r.getY() + rect.getY(),
						r.getWidth(), r.getHeight()));
			}
		}
		for (RecipeExportSupport.SlotBounds slot : rawSlots) {
			int sx = (int) Math.round(slot.x() * guiScale) - originX;
			int sy = (int) Math.round(slot.y() * guiScale) - originY;
			int sw = (int) Math.round(slot.width() * guiScale);
			int sh = (int) Math.round(slot.height() * guiScale);
			if (sx >= 0 && sy >= 0 && sx + sw <= outWidth && sy + sh <= outHeight) {
				slots.add(new RecipeExportSupport.SlotBounds(slot.index(), sx, sy, sw, sh));
			}
		}

		renderTarget.destroyBuffers();
		client.levelRenderer.graphicsChanged();
		client.getMainRenderTarget().bindWrite(true);
		modelView.popPose();
		RenderSystem.applyModelViewMatrix();
		RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);

		return new Rendered(image, slots);
	}
}
