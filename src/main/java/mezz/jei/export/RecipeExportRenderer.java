/*
 * Portions of this file added by MeowArchive are subject to the Mozilla
 * Public License, v. 2.0: https://mozilla.org/MPL/2.0/
 * The unmodified portions remain under the upstream MIT license (see LICENSE.txt).
 *
 * Added by MeowArchive on 2026-12-12 for recipe image export.
 *
 * 本文件是 1.18.x（PoseStack 时代，没有 GuiGraphics）的版本：
 * 离屏渲染用 RenderSystem + TextureTarget 手工搭投影/光照，配方由
 * 类别自己的 {@code draw(recipe, slotsView, poseStack, mouseX, mouseY)} 画。
 */

package mezz.jei.export;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Matrix4f;
import mezz.jei.api.gui.IRecipeLayoutDrawable;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.gui.ingredients.RecipeSlot;
import mezz.jei.gui.ingredients.RecipeSlots;
import mezz.jei.gui.recipes.RecipeLayout;
import mezz.jei.gui.recipes.RecipeLayoutLegacyAdapter;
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
 * <p>槽位矩形直接读 JEI 的 {@link RecipeSlot#getRect()}（确定的布局坐标），
 * 与图像同源，因此叠物品图层时不会错位。
 */
public final class RecipeExportRenderer {

	/** 导出时固定使用的 GUI 缩放（与玩家设置无关）。 */
	private static final double EXPORT_GUI_SCALE = 3.0;
	/** 正式绘制前的预热帧数：让动画型类别推进到稳定相位。 */
	private static final int WARMUP_FRAMES = 20;
	/** 裁剪范围外扩的像素：含 JEI 的配方边框。 */
	private static final int BORDER = 4;

	/** 一个槽位在图像坐标系里的矩形与角色。 */
	public record SlotBounds(int index, int x, int y, int width, int height, boolean output) {
	}

	public record Rendered(BufferedImage image, List<SlotBounds> slots) {
	}

	private RecipeExportRenderer() {
	}

	/**
	 * @param layout    要渲染的配方布局
	 * @param skipItems true 时只画底板（干净底图），false 时画完整配方
	 */
	public static Rendered render(IRecipeLayoutDrawable layout, boolean skipItems) {
		return render(layout, skipItems, WARMUP_FRAMES);
	}

	/**
	 * @param warmupFrames 正式绘制前的预热帧数；动画型类别用，普通类别传 0 省时间
	 */
	public static Rendered render(IRecipeLayoutDrawable layout, boolean skipItems, int warmupFrames) {
		Minecraft client = Minecraft.getInstance();
		Window window = client.getWindow();
		// 导出固定用 GUI 缩放 3：输出尺寸与玩家的界面缩放无关，同类底图唯一
		double guiScale = EXPORT_GUI_SCALE;

		RecipeLayout<?> recipeLayout = toRecipeLayout(layout);
		if (recipeLayout == null) {
			return new Rendered(new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB), List.of());
		}
		// 先定位再取槽位：posX/posY 参与槽位绝对坐标换算
		final int pad = 8;
		layout.setPosition(pad, pad);
		int width = Math.max(1, recipeLayout.getRecipeCategory().getBackground().getWidth()
				+ 2 * BORDER);
		int height = Math.max(1, recipeLayout.getRecipeCategory().getBackground().getHeight()
				+ 2 * BORDER);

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
		// 预热：动画型类别按帧推进，先空跑若干帧到稳定相位
		for (int warm = 0; warm < warmupFrames; warm++) {
			RecipeExportSupport.begin(skipItems);
			try {
				layout.drawRecipe(pose, -1, -1);
			} finally {
				RecipeExportSupport.end();
			}
		}
		client.renderBuffers().bufferSource().endBatch();
		// 清掉预热留下的残留像素，再正式绘制一帧
		RenderSystem.clear(256, Minecraft.ON_OSX);

		RecipeExportSupport.begin(skipItems);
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

		int outWidth = Math.max(1, (int) Math.round(width * guiScale));
		int outHeight = Math.max(1, (int) Math.round(height * guiScale));
		// 图像原点是"布局矩形外扩 BORDER"
		int originX = (int) Math.round((pad - BORDER) * guiScale);
		int originY = (int) Math.round((pad - BORDER) * guiScale);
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

		// 槽位坐标：RecipeSlot#getRect 是布局局部坐标，加布局位移才是屏幕坐标
		int posX = recipeLayout.getPosX();
		int posY = recipeLayout.getPosY();
		List<SlotBounds> slots = new ArrayList<>();
		int index = 0;
		RecipeSlots recipeSlots = recipeLayout.getRecipeSlots();
		for (RecipeSlot slot : recipeSlots.getSlots()) {
			Rect2i r = slot.getRect();
			int sx = (int) Math.round((r.getX() + posX) * guiScale) - originX;
			int sy = (int) Math.round((r.getY() + posY) * guiScale) - originY;
			int sw = (int) Math.round(r.getWidth() * guiScale);
			int sh = (int) Math.round(r.getHeight() * guiScale);
			boolean output = slot.getRole() == RecipeIngredientRole.OUTPUT;
			if (sx >= 0 && sy >= 0 && sx + sw <= outWidth && sy + sh <= outHeight) {
				slots.add(new SlotBounds(index, sx, sy, sw, sh, output));
			}
			index++;
		}

		renderTarget.destroyBuffers();
		client.getMainRenderTarget().bindWrite(true);
		modelView.popPose();
		RenderSystem.applyModelViewMatrix();
		RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);

		return new Rendered(image, slots);
	}

	/** 取布局内部实现：JEI 的 {@code createRecipeLayoutDrawable} 返回的是 legacy 适配器。 */
	private static RecipeLayout<?> toRecipeLayout(IRecipeLayoutDrawable layout) {
		if (layout instanceof RecipeLayoutLegacyAdapter<?> adapter) {
			return adapter.getRecipeLayout();
		}
		return null;
	}

	/** 渲染时把布局挪到的位置（槽位换算要用同一基准）。 */
	public static final int PAD = 8;

	/**
	 * 布局局部槽位矩形 → 图像像素坐标 {@code {x, y, w, h}}。
	 *
	 * <p>与 {@link #render} 里的换算口径完全一致，这样提供方写进记录的槽位与底图同源。
	 */
	public static int[] imageRect(Rect2i r) {
		int originX = (int) Math.round((PAD - BORDER) * EXPORT_GUI_SCALE);
		int originY = (int) Math.round((PAD - BORDER) * EXPORT_GUI_SCALE);
		return new int[]{
				(int) Math.round((r.getX() + PAD) * EXPORT_GUI_SCALE) - originX,
				(int) Math.round((r.getY() + PAD) * EXPORT_GUI_SCALE) - originY,
				(int) Math.round(r.getWidth() * EXPORT_GUI_SCALE),
				(int) Math.round(r.getHeight() * EXPORT_GUI_SCALE)
		};
	}
}
