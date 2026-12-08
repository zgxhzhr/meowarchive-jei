/*
 * Copyright mezz/JustEnoughItems contributors. Licensed under the MIT License.
 * See LICENSE.txt at the project root.
 *
 * Added by MeowArchive on 2026-12-09 for recipe image export.
 */

package mezz.jei.library.export;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexSorting;
import mezz.jei.api.gui.IRecipeLayoutDrawable;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.Rect2i;
import org.joml.Matrix4f;
import org.joml.Matrix4fStack;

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
 * <p>槽位矩形由 {@link RecipeExportSupport#recordSlot} 在渲染期采集，与图像同源，
 * 因此叠物品图层时不会错位。
 */
public final class RecipeExportRenderer {

	/** 渲染结果：图像 + 槽位（相对图像左上角的像素坐标）。 */
	public record Rendered(BufferedImage image, List<RecipeExportSupport.SlotBounds> slots) {
	}

	private RecipeExportRenderer() {
	}

	/**
	 * @param layout    要渲染的配方布局
	 * @param skipItems true 时只画底板（干净底图），false 时画完整配方
	 */
	public static Rendered render(IRecipeLayoutDrawable<?> layout, boolean skipItems) {
		Minecraft client = Minecraft.getInstance();
		Window window = client.getWindow();
		double guiScale = window.getGuiScale();
		// 先定位再取矩形：rect 在 setPosition 之前是 (0,0)，会导致裁剪原点为负数
		final int padEarly = 8;
		layout.setPosition(padEarly, padEarly);
		Rect2i rect = layout.getRect();
		int width = Math.max(1, rect.getWidth());
		int height = Math.max(1, rect.getHeight());

		RenderTarget renderTarget = new TextureTarget(window.getWidth(), window.getHeight(), true, false);
		renderTarget.bindWrite(true);
		RenderSystem.clear(256, Minecraft.ON_OSX);

		Matrix4f ortho = new Matrix4f().setOrtho(0.0F,
				(float) ((double) window.getWidth() / guiScale),
				(float) ((double) window.getHeight() / guiScale),
				0.0F, 1000.0F, 3000.0F);
		RenderSystem.setProjectionMatrix(ortho, VertexSorting.ORTHOGRAPHIC_Z);

		Matrix4fStack poseStack = RenderSystem.getModelViewStack();
		poseStack.pushMatrix();
		poseStack.identity();
		poseStack.translate(0.0F, 0.0F, -2000.0F);
		RenderSystem.applyModelViewMatrix();
		Lighting.setupFor3DItems();

		GuiGraphics graphics = new GuiGraphics(client, client.renderBuffers().bufferSource());
		// 绘制起点内移：JEI 的底板会画到布局矩形外面几像素，留出余量才不会被裁掉
		final int pad = padEarly;
		RecipeExportSupport.begin(skipItems, true);
		try {
			// 鼠标坐标传 -1：传 0,0 会落在第一格上，JEI 会画悬停高亮
			layout.drawRecipe(graphics, -1, -1);
		} finally {
			RecipeExportSupport.end();
		}
		graphics.flush();

		NativeImage downloaded = new NativeImage(renderTarget.width, renderTarget.height, false);
		RenderSystem.bindTexture(renderTarget.getColorTextureId());
		downloaded.downloadTexture(0, false);
		downloaded.flipY();

		// 裁剪范围外扩 4 像素，含底板边框
		final int border = 4;
		int outWidth = Math.max(1, (int) Math.round((width + border * 2) * guiScale));
		int outHeight = Math.max(1, (int) Math.round((height + border * 2) * guiScale));
		// 图像原点是"布局矩形外扩 border"，而不是 pad - border：
		// 有的类别槽位跟随布局位置，有的写死局部坐标，必须按各自基准换算。
		int originX = (int) Math.round((rect.getX() - border) * guiScale);
		int originY = (int) Math.round((rect.getY() - border) * guiScale);
		int borderPx = (int) Math.round(border * guiScale);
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

		List<RecipeExportSupport.SlotBounds> slots = new ArrayList<>();
		// 采集到多少个、过滤掉多少个，直接打出来，避免再靠猜
		List<RecipeExportSupport.SlotBounds> rawSlots = RecipeExportSupport.collectedSlots();
		int dropped = 0;
		for (RecipeExportSupport.SlotBounds slot : rawSlots) {
			// 槽位坐标小于布局原点 → 说明它是局部坐标（没吃到 setPosition 偏移）
			boolean local = slot.x() < rect.getX() || slot.y() < rect.getY();
			int sx = local
					? (int) Math.round(slot.x() * guiScale) + borderPx
					: (int) Math.round(slot.x() * guiScale) - originX;
			int sy = local
					? (int) Math.round(slot.y() * guiScale) + borderPx
					: (int) Math.round(slot.y() * guiScale) - originY;
			int sw = (int) Math.round(slot.width() * guiScale);
			int sh = (int) Math.round(slot.height() * guiScale);
			if (sx >= 0 && sy >= 0 && sx + sw <= outWidth && sy + sh <= outHeight) {
				slots.add(new RecipeExportSupport.SlotBounds(slot.index(), sx, sy, sw, sh));
			} else {
				dropped++;
			}
		}
		org.slf4j.LoggerFactory.getLogger("JEIDump").info(
				"render slots: raw={} kept={} dropped={} image={}x{} origin={},{} 第一个=[{},{},{},{}]",
				rawSlots.size(), slots.size(), dropped, outWidth, outHeight, originX, originY,
				rawSlots.isEmpty() ? -1 : rawSlots.get(0).x(),
				rawSlots.isEmpty() ? -1 : rawSlots.get(0).y(),
				rawSlots.isEmpty() ? -1 : rawSlots.get(0).width(),
				rawSlots.isEmpty() ? -1 : rawSlots.get(0).height());

		renderTarget.destroyBuffers();
		client.levelRenderer.graphicsChanged();
		client.getMainRenderTarget().bindWrite(true);
		poseStack.popMatrix();
		RenderSystem.applyModelViewMatrix();

		return new Rendered(image, slots);
	}
}




