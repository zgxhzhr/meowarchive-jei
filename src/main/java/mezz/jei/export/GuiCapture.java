/*
 * Added by MeowArchive for recipe image export.
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package mezz.jei.export;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GlStateManager;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL30;

import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;

/**
 * 把一段 GUI 绘制塞进离屏帧缓冲再读回来。
 *
 * <p>1.13 没有 {@code RenderSystem}，也没有 {@code GlStateManager} 的下划线版方法
 * （{@code _genTexture} / {@code _texImage2D} 那套是 1.15 之后才有的），因此这里直接用
 * 当年的 {@code GlStateManager.generateTexture/bindTexture/deleteTexture} 加
 * {@code org.lwjgl.opengl.GL11/GL30} 的原始调用，和导出机自己的离屏渲染保持同一套写法。
 *
 * <p>帧缓冲每次新建、用完即删，不复用纹理：复用会让上一次的内容残留在纹理里。
 */
final class GuiCapture {

	private GuiCapture() {
	}

	/**
	 * 以 (0,0)-(width,height) 的 GUI 投影执行 {@code painter}，返回读回的图像（ARGB）。
	 */
	static BufferedImage capture(int width, int height, Runnable painter) {
		if (width <= 0 || height <= 0) {
			return null;
		}
		int framebuffer = GL30.glGenFramebuffers();
		int colorTexture = GlStateManager.generateTexture();
		int depthTexture = GlStateManager.generateTexture();
		try {
			GlStateManager.bindTexture(colorTexture);
			GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, width, height, 0,
					GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, (ByteBuffer) null);
			setNearest();

			GlStateManager.bindTexture(depthTexture);
			GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_DEPTH_COMPONENT, width, height, 0,
					GL11.GL_DEPTH_COMPONENT, GL11.GL_FLOAT, (ByteBuffer) null);
			setNearest();

			GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
			GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0,
					GL11.GL_TEXTURE_2D, colorTexture, 0);
			GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT,
					GL11.GL_TEXTURE_2D, depthTexture, 0);

			int status = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
			if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
				throw new IllegalStateException("离屏帧缓冲不完整: " + status);
			}

			GL11.glViewport(0, 0, width, height);
			// 清屏会被裁剪框 / 颜色掩码 / 深度掩码影响：GUI 阶段的残留状态会让清屏静默失效
			GL11.glDisable(GL11.GL_SCISSOR_TEST);
			GL11.glColorMask(true, true, true, true);
			GL11.glDepthMask(true);
			GL11.glClearColor(0.0F, 0.0F, 0.0F, 0.0F);
			GL11.glClearDepth(1.0D);
			GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);

			GlStateManager.enableBlend();
			GlStateManager.blendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
					GL11.GL_ONE, GL11.GL_ZERO);
			GlStateManager.enableTexture2D();
			GlStateManager.color4f(1.0F, 1.0F, 1.0F, 1.0F);

			setGuiProjection(width, height);
			try {
				painter.run();
			} finally {
				restoreProjection();
			}

			return read(width, height);
		} finally {
			GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
			GlStateManager.deleteTexture(colorTexture);
			GlStateManager.deleteTexture(depthTexture);
			GL30.glDeleteFramebuffers(framebuffer);
			GlStateManager.bindTexture(0);
			GlStateManager.color4f(1.0F, 1.0F, 1.0F, 1.0F);
			// 重新绑定主帧缓冲：它同时把视口改回窗口尺寸，否则 HUD 会画进一个不存在的大视口
			Minecraft minecraft = Minecraft.getInstance();
			if (minecraft != null) {
				minecraft.getFramebuffer().bindFramebuffer(true);
			}
		}
	}

	private static void setNearest() {
		GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
		GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
		GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
		GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
	}

	/** 左上原点、y 向下的 GUI 正交投影（与原版 setupOverlayRendering 一致）。 */
	private static void setGuiProjection(int width, int height) {
		GlStateManager.matrixMode(GL11.GL_PROJECTION);
		GlStateManager.pushMatrix();
		GlStateManager.loadIdentity();
		GlStateManager.ortho(0.0D, (double) width, (double) height, 0.0D, 1000.0D, 3000.0D);
		GlStateManager.matrixMode(GL11.GL_MODELVIEW);
		GlStateManager.pushMatrix();
		GlStateManager.loadIdentity();
		// 1.13 的 GUI 几何在 z≈0～300 之间，近平面是 1000，必须像原版那样整体后移 2000
		GlStateManager.translatef(0.0F, 0.0F, -2000.0F);
	}

	private static void restoreProjection() {
		GlStateManager.matrixMode(GL11.GL_MODELVIEW);
		GlStateManager.popMatrix();
		GlStateManager.matrixMode(GL11.GL_PROJECTION);
		GlStateManager.popMatrix();
		GlStateManager.matrixMode(GL11.GL_MODELVIEW);
	}

	private static BufferedImage read(int width, int height) {
		ByteBuffer buffer = BufferUtils.createByteBuffer(width * height * 4);
		GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
		GL11.glReadPixels(0, 0, width, height, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buffer);
		BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
		boolean any = false;
		for (int y = 0; y < height; y++) {
			for (int x = 0; x < width; x++) {
				int i = ((height - 1 - y) * width + x) * 4;
				int r = buffer.get(i) & 0xFF;
				int g = buffer.get(i + 1) & 0xFF;
				int b = buffer.get(i + 2) & 0xFF;
				int a = buffer.get(i + 3) & 0xFF;
				// 透明背景上按 SRC_ALPHA 混合得到的是预乘颜色，直接写 PNG 会发黑
				if (a > 0 && a < 255) {
					r = Math.min(255, (r * 255 + a / 2) / a);
					g = Math.min(255, (g * 255 + a / 2) / a);
					b = Math.min(255, (b * 255 + a / 2) / a);
				}
				if (a > 8) {
					any = true;
				}
				image.setRGB(x, y, (a << 24) | (r << 16) | (g << 8) | b);
			}
		}
		return any ? image : null;
	}
}
