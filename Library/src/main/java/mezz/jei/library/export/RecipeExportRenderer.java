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

import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PoseStack;
import mezz.jei.api.gui.IRecipeLayoutDrawable;
import mezz.jei.api.gui.ingredient.IRecipeSlotDrawable;
import mezz.jei.api.gui.ingredient.IRecipeSlotView;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.renderer.Projection;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher.PreparedFrame;
import net.minecraft.client.renderer.item.TrackingItemStackRenderState;
import net.minecraft.client.renderer.state.gui.BlitRenderState;
import net.minecraft.client.renderer.state.gui.GlyphRenderState;
import net.minecraft.client.renderer.state.gui.GuiElementRenderState;
import net.minecraft.client.renderer.state.gui.GuiItemRenderState;
import net.minecraft.client.renderer.state.gui.GuiRenderState;
import net.minecraft.client.renderer.state.gui.GuiTextRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;

/**
 * 把一条 JEI 配方离屏渲染成图。
 *
 * <p>MC 26.x 的 GUI 渲染是"延迟管线"：{@link GuiGraphicsExtractor} 不再直接画，而是把
 * {@link GuiElementRenderState} / {@link GuiItemRenderState} / {@link GuiTextRenderState}
 * 提交进 {@link GuiRenderState}，由 {@code GuiRenderer} 在帧末统一合成。所以离屏渲染
 * 不能像 1.21.1 那样"开个 framebuffer 让 category 直接画"，要分三步：
 *
 * <ol>
 * <li>用 {@code new GuiGraphicsExtractor(client, state, -1, -1)} 让 category 把绘制提交进一个
 *     我们自己持有的 {@link GuiRenderState}；</li>
 * <li>把 state 里的文字与物品"预烘焙"成可绘制的图元：文字调用
 *     {@code ensurePrepared().visit(...)} 转成字形图元，物品先画进一张自建的物品图集
 *     （与 {@code GuiRenderer} 同样的做法），再换成图集的 blit 图元；</li>
 * <li>自己写一个最小的合成器，把 state 里的图元按 pipeline / 贴图 / 裁剪区打包成
 *     mesh，用 {@link RenderPass} 直接画进一个窗口大小的 {@link TextureTarget}，
 *     最后回读成 {@link BufferedImage}。</li>
 * </ol>
 *
 * <p>之所以自己合成而不复用 {@code GuiRenderer}：它的 {@code draw} 硬编码
 * {@code minecraft.getMainRenderTarget()}，没法重定向到离屏目标。
 *
 * <p>槽位矩形由 {@link RecipeExportSupport#recordSlot} 在渲染期采集，与图像同源，
 * 因此叠物品图层时不会错位。
 */
public final class RecipeExportRenderer {

	/** 导出时固定使用的 GUI 缩放（与玩家设置无关）。 */
	private static final double EXPORT_GUI_SCALE = 3.0;
	/** 正式绘制前的预热帧数：让动画型类别推进到稳定相位。 */
	private static final int WARMUP_FRAMES = 20;
	/** 物品图集的初始边长（像素）。 */
	private static final int ITEM_ATLAS_MIN_SIZE = 512;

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
		Window window = client.getWindow();
		// 导出固定用 GUI 缩放 3：输出尺寸与玩家的界面缩放无关，同类底图唯一
		final double guiScale = EXPORT_GUI_SCALE;
		// 先定位再取矩形：rect 在 setPosition 之前是 (0,0)，会导致裁剪原点为负数
		final int pad = 8;
		layout.setPosition(pad, pad);
		Rect2i rect = layout.getRect();
		int width = Math.max(1, rect.getWidth());
		int height = Math.max(1, rect.getHeight());

		int originalGuiScale = window.getGuiScale();

		// 预热：动画型类别（如 Create 的装配序列）按帧推进，先空跑若干帧到稳定相位。
		// 每次都新建 state 且不提交渲染，等于纯 CPU 侧的推进。
		for (int warm = 0; warm < warmupFrames; warm++) {
			GuiRenderState warmState = new GuiRenderState();
			GuiGraphicsExtractor warmGraphics = createGraphics(client, warmState, skipItems && skipText);
			RecipeExportSupport.begin(skipItems, false);
			try {
				layout.drawRecipe(warmGraphics, -1, -1);
			} finally {
				RecipeExportSupport.end();
			}
		}

		GuiRenderState state = new GuiRenderState();
		// 导出期用子类 graphics：文字被记录并跳过绘制，底图保持干净
		// 抑制文字时用子类（记录并跳过）；否则用普通 graphics，让文字正常提交
		GuiGraphicsExtractor graphics = createGraphics(client, state, skipText);
		RecipeExportSupport.begin(skipItems, true);
		try {
			// 鼠标坐标传 -1：传 0,0 会落在第一格上，JEI 会画悬停高亮
			layout.drawRecipe(graphics, -1, -1);
		} finally {
			RecipeExportSupport.end();
		}

		window.setGuiScale((int) guiScale);
		TextureTarget renderTarget = new TextureTarget("JEI recipe export",
				window.getWidth(), window.getHeight(), GpuFormat.RGBA8_UNORM, GpuFormat.D32_FLOAT);
		BufferedImage image = null;
		try {
			RenderSystem.getDevice().createCommandEncoder().clearColorAndDepthTextures(
					renderTarget.getColorTexture(), new Vector4f(0.0F, 0.0F, 0.0F, 0.0F),
					renderTarget.getDepthTexture(), 1.0);
			StateRasterizer rasterizer = new StateRasterizer(client, state,
					renderTarget.width, renderTarget.height);
			try {
				rasterizer.prepare();
				rasterizer.draw(renderTarget);
			} finally {
				rasterizer.close();
			}

			// 裁剪范围外扩 4 像素，含底板边框
			final int border = 4;
			int outWidth = Math.max(1, (int) Math.round((width + border * 2) * guiScale));
			int outHeight = Math.max(1, (int) Math.round((height + border * 2) * guiScale));
			// 图像原点是"布局矩形外扩 border"，而不是 pad - border：
			// 有的类别槽位跟随布局位置，有的写死局部坐标，必须按各自基准换算。
			int originX = (int) Math.round((rect.getX() - border) * guiScale);
			int originY = (int) Math.round((rect.getY() - border) * guiScale);
			image = readBack(renderTarget, originX, originY, outWidth, outHeight);
		} finally {
			renderTarget.destroyBuffers();
			window.setGuiScale(originalGuiScale);
		}

		List<RecipeExportSupport.SlotBounds> slots = new ArrayList<>();
		// 图像原点（像素）用来把 GUI 坐标换算进裁剪后的图
		int originXpx = (int) Math.round((rect.getX() - 4) * guiScale);
		int originYpx = (int) Math.round((rect.getY() - 4) * guiScale);
		int outWidth = image.getWidth();
		int outHeight = image.getHeight();
		// 槽位坐标直接读 JEI 的 API（getRect 是确定的布局坐标），不再靠绘制拦截 + 启发式
		for (IRecipeSlotView view : layout.getRecipeSlotsView().getSlotViews()) {
			if (view instanceof IRecipeSlotDrawable drawable) {
				Rect2i r = drawable.getAreaIncludingBackground();
				int sx = (int) Math.round((r.getX() + rect.getX()) * guiScale) - originXpx;
				int sy = (int) Math.round((r.getY() + rect.getY()) * guiScale) - originYpx;
				int sw = (int) Math.round(r.getWidth() * guiScale);
				int sh = (int) Math.round(r.getHeight() * guiScale);
				if (sx >= 0 && sy >= 0 && sx + sw <= outWidth && sy + sh <= outHeight) {
					slots.add(new RecipeExportSupport.SlotBounds(slots.size(), sx, sy, sw, sh));
				}
			}
		}

		// 文字同样从 GUI 单位换算到图像像素（与槽位一致的口径）
		List<TextBounds> texts = new ArrayList<>();
		for (var t : mezz.jei.common.export.ExportTextCapture.collected()) {
			int tx = (int) Math.round(t.x() * guiScale) - originXpx;
			int ty = (int) Math.round(t.y() * guiScale) - originYpx;
			if (tx >= 0 && ty >= 0 && tx < outWidth && ty < outHeight) {
				texts.add(new TextBounds(t.text(), tx, ty));
			}
		}

		return new Rendered(image, slots, texts);
	}

	private static GuiGraphicsExtractor createGraphics(Minecraft client, GuiRenderState state, boolean captureText) {
		return captureText
				? new mezz.jei.common.export.ExportGuiGraphics(client, state, -1, -1)
				: new GuiGraphicsExtractor(client, state, -1, -1);
	}

	/**
	 * 把离屏目标回读成 {@link BufferedImage}。
	 *
	 * <p>{@code copyTextureToBuffer} 的回调是排在 GPU 围栏任务里的，GL 后端其实已经同步
	 * {@code glReadPixels} 完，只是回调要等 {@link RenderSystem#executePendingTasks()} 轮询到；
	 * 这里自旋等待，保证拿到图。
	 */
	private static BufferedImage readBack(RenderTarget target, int originX, int originY,
			int outWidth, int outHeight) {
		GpuTexture colorTexture = target.getColorTexture();
		if (colorTexture == null) {
			throw new IllegalStateException("JEI export: 离屏目标没有颜色贴图");
		}
		int texWidth = target.width;
		int texHeight = target.height;
		int pixelSize = colorTexture.getFormat().blockSize();
		GpuBuffer buffer = RenderSystem.getDevice().createBuffer(() -> "JEI recipe export buffer",
				GpuBuffer.USAGE_MAP_READ | GpuBuffer.USAGE_COPY_DST,
				(long) texWidth * texHeight * pixelSize);
		CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
		BufferedImage[] holder = new BufferedImage[1];
		encoder.copyTextureToBuffer(colorTexture, buffer, 0L, () -> {
			try (GpuBufferSlice.MappedView view = buffer.slice().map(true, false)) {
				ByteBuffer data = view.data();
				BufferedImage image = new BufferedImage(outWidth, outHeight, BufferedImage.TYPE_INT_ARGB);
				for (int y = 0; y < outHeight; y++) {
					// glReadPixels 是自下而上的，这里顺便翻正
					int srcY = texHeight - 1 - (y + originY);
					for (int x = 0; x < outWidth; x++) {
						int srcX = x + originX;
						if (srcX < 0 || srcX >= texWidth || srcY < 0 || srcY >= texHeight) {
							continue;
						}
						int abgr = data.getInt((srcX + srcY * texWidth) * pixelSize);
						int a = (abgr >>> 24) & 0xFF;
						int b = (abgr >>> 16) & 0xFF;
						int g = (abgr >>> 8) & 0xFF;
						int r = abgr & 0xFF;
						image.setRGB(x, y, (a << 24) | (r << 16) | (g << 8) | b);
					}
				}
				holder[0] = image;
			}
			buffer.close();
		}, 0);

		long deadline = System.nanoTime() + 10_000_000_000L;
		while (holder[0] == null && System.nanoTime() < deadline) {
			RenderSystem.executePendingTasks();
			if (holder[0] == null) {
				try {
					Thread.sleep(1L);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
					break;
				}
			}
		}
		if (holder[0] == null) {
			throw new IllegalStateException("JEI export: 回读离屏目标超时");
		}
		return holder[0];
	}

	/**
	 * 延迟管线状态的最小合成器：把 {@link GuiRenderState} 里的图元画进一个离屏目标。
	 *
	 * <p>逻辑对齐 {@code GuiRenderer} 的 {@code prepare}/{@code addElementToMesh}/{@code executeDraw}，
	 * 区别只有两点：目标是外部传入的、没有 blur 分层、物品图集按单帧重建。
	 */
	private static final class StateRasterizer implements AutoCloseable {

		private final Minecraft client;
		private final GuiRenderState state;
		private final int targetWidth;
		private final int targetHeight;
		private final ByteBufferBuilder byteBufferBuilder = new ByteBufferBuilder(786432);
		private final Projection guiProjection = new Projection();
		private final ProjectionMatrixBuffer guiProjectionBuffer =
				new ProjectionMatrixBuffer("JEI recipe export gui");
		private final Projection itemsProjection = new Projection();
		private final ProjectionMatrixBuffer itemsProjectionBuffer =
				new ProjectionMatrixBuffer("JEI recipe export items");

		private GpuTexture itemsAtlas;
		private GpuTextureView itemsAtlasView;
		private GpuTexture itemsAtlasDepth;
		private GpuTextureView itemsAtlasDepthView;

		private RenderPass pass;
		private BufferBuilder bufferBuilder;
		private RenderPipeline currentPipeline;
		private TextureSetup currentTextureSetup;
		private ScreenRectangle currentScissor;

		StateRasterizer(Minecraft client, GuiRenderState state, int targetWidth, int targetHeight) {
			this.client = client;
			this.state = state;
			this.targetWidth = targetWidth;
			this.targetHeight = targetHeight;
		}

		/** 把文字与物品转成可直接绘制图元；必须在 {@link #draw} 之前调用。 */
		void prepare() {
			prepareItems();
			prepareText();
		}

		private void prepareItems() {
			Set<Object> identities = state.getItemModelIdentities();
			if (identities.isEmpty()) {
				return;
			}
			int guiScale = client.getWindow().getGuiScale();
			int itemSize = 16 * guiScale;
			int atlasSize = calculateAtlasSize(identities.size(), itemSize);
			createAtlasTextures(atlasSize);

			itemsProjection.setupOrtho(-1000.0F, 1000.0F, atlasSize, atlasSize, true);
			RenderSystem.setProjectionMatrix(itemsProjectionBuffer.getBuffer(itemsProjection),
					ProjectionType.ORTHOGRAPHIC);

			PoseStack poseStack = new PoseStack();
			Map<Object, int[]> positions = new HashMap<>();
			int[] cursor = {0, 0};
			state.forEachItem(itemRenderState -> {
				TrackingItemStackRenderState itemState = itemRenderState.itemStackRenderState();
				Object identity = itemState.getModelIdentity();
				int[] position = positions.get(identity);
				if (position == null) {
					position = allocateSlot(cursor, itemSize, atlasSize);
					if (position == null) {
						// 图集满了，这一条只能放弃（正常配方不会到这一步）
						return;
					}
					positions.put(identity, position);
					renderItemToAtlas(itemState, poseStack, position[0], position[1], itemSize);
				}
				submitItemBlit(itemRenderState, position[0], position[1], itemSize, atlasSize);
			});
		}

		private static int[] allocateSlot(int[] cursor, int itemSize, int atlasSize) {
			if (cursor[0] + itemSize > atlasSize) {
				cursor[0] = 0;
				cursor[1] += itemSize;
			}
			if (cursor[1] + itemSize > atlasSize) {
				return null;
			}
			int[] position = {cursor[0], cursor[1]};
			cursor[0] += itemSize;
			return position;
		}

		private void renderItemToAtlas(TrackingItemStackRenderState itemState, PoseStack poseStack,
				int x, int y, int size) {
			FeatureRenderDispatcher dispatcher = client.gameRenderer.featureRenderDispatcher();
			// 26.3 起物品渲染要显式给一个 RenderPass（不再有 outputColorTextureOverride）
			SubmitNodeStorage storage = new SubmitNodeStorage();
			poseStack.pushPose();
			poseStack.translate(x + size / 2.0F, y + size / 2.0F, 0.0F);
			poseStack.scale(size, -size, size);
			Lighting lighting = client.gameRenderer.lighting();
			lighting.setupFor(itemState.usesBlockLight()
					? Lighting.Entry.ITEMS_3D
					: Lighting.Entry.ITEMS_FLAT);
			RenderSystem.enableScissorForRenderTypeDraws(
					x, itemsAtlas.getHeight(0) - y - size, size, size);
			try {
				itemState.submit(poseStack, (SubmitNodeCollector) storage,
						15728880, OverlayTexture.NO_OVERLAY, 0);
				PreparedFrame frame = dispatcher.prepareFrame(storage);
				RenderPass itemPass = RenderSystem.getDevice().createCommandEncoder()
						.createRenderPass(() -> "JEI recipe export item",
								itemsAtlasView, Optional.empty(),
								itemsAtlasDepthView, OptionalDouble.empty());
				try {
					RenderSystem.bindDefaultUniforms(itemPass);
					FeatureRenderDispatcher.renderAllFeatures(itemPass, frame);
				} finally {
					itemPass.close();
				}
			} finally {
				RenderSystem.disableScissorForRenderTypeDraws();
				poseStack.popPose();
			}
		}

		private void submitItemBlit(GuiItemRenderState itemRenderState, int atlasX, int atlasY,
				int itemSize, int atlasSize) {
			float u0 = (float) atlasX / atlasSize;
			float u1 = u0 + (float) itemSize / atlasSize;
			// 物品在图集里是上下翻转画的（见 renderItemToAtlas 的负 y 缩放），V 要反向取
			float v0 = (float) (atlasSize - atlasY) / atlasSize;
			float v1 = v0 - (float) itemSize / atlasSize;
			state.addBlitToCurrentLayer(new BlitRenderState(
					RenderPipelines.GUI_TEXTURED_PREMULTIPLIED_ALPHA,
					TextureSetup.singleTexture(itemsAtlasView,
							RenderSystem.getSamplerCache().getRepeat(FilterMode.NEAREST)),
					itemRenderState.pose(),
					itemRenderState.x(), itemRenderState.y(),
					itemRenderState.x() + 16, itemRenderState.y() + 16,
					u0, u1, v0, v1, -1,
					itemRenderState.scissorArea()));
		}

		private void prepareText() {
			state.forEachText(textRenderState -> {
				Font.PreparedText prepared = textRenderState.ensurePrepared();
				prepared.visit(new Font.GlyphVisitor() {
					@Override
					public void acceptGlyph(net.minecraft.client.gui.font.TextRenderable.Styled glyph) {
						submit(glyph);
					}

					@Override
					public void acceptEffect(net.minecraft.client.gui.font.TextRenderable effect) {
						submit(effect);
					}

					private void submit(net.minecraft.client.gui.font.TextRenderable renderable) {
						state.addGlyphToCurrentLayer(new GlyphRenderState(
								textRenderState.pose, renderable, textRenderState.scissor));
					}
				});
			});
		}

		void draw(RenderTarget target) {
			Window window = client.getWindow();
			int guiScale = window.getGuiScale();
			guiProjection.setupOrtho(1000.0F, 11000.0F,
					(float) targetWidth / guiScale, (float) targetHeight / guiScale, true);
			RenderSystem.setProjectionMatrix(guiProjectionBuffer.getBuffer(guiProjection),
					ProjectionType.ORTHOGRAPHIC);
			GpuBufferSlice dynamicTransforms = RenderSystem.getDynamicUniforms().writeTransform(
					new Matrix4f().setTranslation(0.0F, 0.0F, -11000.0F),
					new Vector4f(1.0F, 1.0F, 1.0F, 1.0F),
					new Vector3f(),
					new Matrix4f());

			CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
			RenderPass renderPass = encoder.createRenderPass(() -> "JEI recipe export",
					target.getColorTextureView(), Optional.empty(),
					target.getDepthTextureView(), OptionalDouble.of(1.0));
			try {
				this.pass = renderPass;
				RenderSystem.bindDefaultUniforms(renderPass);
				renderPass.setUniform("DynamicTransforms", dynamicTransforms);
				state.forEachElement(this::addElement, GuiRenderState.TraverseRange.ALL);
				flushMesh();
			} finally {
				this.pass = null;
				renderPass.close();
			}
		}

		private void addElement(GuiElementRenderState element) {
			RenderPipeline pipeline = element.pipeline();
			TextureSetup textureSetup = element.textureSetup();
			ScreenRectangle scissor = element.scissorArea();
			if (bufferBuilder == null || pipeline != currentPipeline
					|| !Objects.equals(textureSetup, currentTextureSetup)
					|| !Objects.equals(scissor, currentScissor)) {
				flushMesh();
				bufferBuilder = new BufferBuilder(byteBufferBuilder,
						pipeline.getPrimitiveTopology(), pipeline.getVertexFormatBinding(0));
				currentPipeline = pipeline;
				currentTextureSetup = textureSetup;
				currentScissor = scissor;
			}
			element.buildVertices(bufferBuilder);
		}

		private void flushMesh() {
			BufferBuilder builder = this.bufferBuilder;
			if (builder == null) {
				return;
			}
			this.bufferBuilder = null;
			MeshData meshData = builder.build();
			if (meshData == null) {
				return;
			}
			try {
				MeshData.DrawState drawState = meshData.drawState();
				GpuBuffer vertexBuffer = RenderSystem.getDevice().createBuffer(
						() -> "JEI recipe export mesh", GpuBuffer.USAGE_VERTEX,
						meshData.vertexBuffer());
				try {
					// 26.3 起 RenderPass 只接收编译后的管线
					pass.setPipeline(RenderSystem.getCompiledPipeline(currentPipeline));
					pass.setVertexBuffer(0, vertexBuffer.slice());
					TextureSetup textureSetup = currentTextureSetup;
					// 26.3 起贴图绑定并入 setUniform
					if (textureSetup.texure0() != null) {
						pass.setUniform("Sampler0", textureSetup.texure0(), textureSetup.sampler0());
					}
					if (textureSetup.texure1() != null) {
						pass.setUniform("Sampler1", textureSetup.texure1(), textureSetup.sampler1());
					}
					if (textureSetup.texure2() != null) {
						pass.setUniform("Sampler2", textureSetup.texure2(), textureSetup.sampler2());
					}
					if (currentScissor != null) {
						enableScissor(currentScissor);
					} else {
						pass.disableScissor();
					}
					RenderSystem.AutoStorageIndexBuffer indexBuffer =
							RenderSystem.getSequentialBuffer(drawState.primitiveTopology());
					pass.setIndexBuffer(indexBuffer.getBuffer(drawState.indexCount()), indexBuffer.type());
					// 26.2 起多一个 firstInstance 参数
					pass.drawIndexed(0, 0, drawState.indexCount(), 1, 0);
				} finally {
					// GL 的删除是延迟生效的，画完立刻释放没有问题
					vertexBuffer.close();
				}
			} finally {
				meshData.close();
			}
		}

		private void enableScissor(ScreenRectangle area) {
			int guiScale = client.getWindow().getGuiScale();
			double left = area.left() * (double) guiScale;
			double bottom = targetHeight - area.bottom() * (double) guiScale;
			double width = area.width() * (double) guiScale;
			double height = area.height() * (double) guiScale;
			pass.enableScissor((int) left, (int) bottom,
					Math.max(0, (int) width), Math.max(0, (int) height));
		}

		private int calculateAtlasSize(int itemCount, int itemSize) {
			GpuDevice device = RenderSystem.getDevice();
			int perRow = Math.max(1, (int) Math.ceil(Math.sqrt(itemCount)));
			int needed = perRow * itemSize;
			int size = ITEM_ATLAS_MIN_SIZE;
			while (size < needed) {
				size *= 2;
			}
			return Math.min(size, device.getDeviceInfo().limits().maxTextureSize());
		}

		private void createAtlasTextures(int atlasSize) {
			GpuDevice device = RenderSystem.getDevice();
			itemsAtlas = device.createTexture("JEI recipe export item atlas", 12,
					GpuFormat.RGBA8_UNORM, atlasSize, atlasSize, 1, 1);
			itemsAtlasView = device.createTextureView(itemsAtlas);
			itemsAtlasDepth = device.createTexture(() -> "JEI recipe export item atlas depth", 8,
					GpuFormat.D32_FLOAT, atlasSize, atlasSize, 1, 1);
			itemsAtlasDepthView = device.createTextureView(itemsAtlasDepth);
			device.createCommandEncoder()
					.clearColorAndDepthTextures(itemsAtlas, new Vector4f(0.0F, 0.0F, 0.0F, 0.0F),
							itemsAtlasDepth, 1.0);
		}

		@Override
		public void close() {
			byteBufferBuilder.close();
			guiProjectionBuffer.close();
			itemsProjectionBuffer.close();
			if (itemsAtlas != null) {
				itemsAtlas.close();
			}
			if (itemsAtlasView != null) {
				itemsAtlasView.close();
			}
			if (itemsAtlasDepth != null) {
				itemsAtlasDepth.close();
			}
			if (itemsAtlasDepthView != null) {
				itemsAtlasDepthView.close();
			}
		}
	}
}
