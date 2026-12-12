/*
 * Added by MeowArchive for recipe image export.
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package mezz.jei.export;

import com.mojang.blaze3d.platform.GlStateManager;
import net.minecraft.client.Minecraft;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL30;
import org.lwjgl.system.MemoryUtil;

import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;

/**
 * 把一段 GUI 绘制塞进离屏帧缓冲再读回来。
 *
 * <p>1.14 的 JEI 类别底板是 {@code IDrawable}，只能"画出来"才能得到像素；
 * 这里自己建帧缓冲而不用原版 RenderTarget，避免它的纹理与 GlStateManager 缓存
 * 在不同尺寸之间串味（上次的内容残留在纹理里）。
 *
 * <p>1.14 既没有 {@code RenderSystem}，也没有 {@code PoseStack}：矩阵走
 * {@link GlStateManager} 的固定管线栈（matrixMode / pushMatrix / ortho），
 * 纹理与帧缓冲直接调 LWJGL；纹理绑定前后从 GL 侧读回旧值再还原，
 * 免得绕过 GlStateManager 的缓存导致后续绘制拿错纹理。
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
		int previousTexture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
		int framebuffer = GL30.glGenFramebuffers();
		int colorTexture = GL11.glGenTextures();
		int depthBuffer = GL30.glGenRenderbuffers();
		try {
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, colorTexture);
			GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, width, height, 0,
					GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, (IntBuffer) null);
			GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
			GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
			GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
			GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);

			GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
			GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0,
					GL11.GL_TEXTURE_2D, colorTexture, 0);

			GL30.glBindRenderbuffer(GL30.GL_RENDERBUFFER, depthBuffer);
			GL30.glRenderbufferStorage(GL30.GL_RENDERBUFFER, GL30.GL_DEPTH_COMPONENT16, width, height);
			GL30.glFramebufferRenderbuffer(GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT,
					GL30.GL_RENDERBUFFER, depthBuffer);

			int status = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
			if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
				throw new IllegalStateException("离屏帧缓冲不完整: " + status);
			}

			GL11.glViewport(0, 0, width, height);
			GL11.glDisable(GL11.GL_SCISSOR_TEST);
			// 清屏会被颜色掩码 / 深度掩码影响：GUI 阶段的残留状态会让清屏静默失效
			GlStateManager.colorMask(true, true, true, true);
			GlStateManager.depthMask(true);
			GL11.glClearColor(0.0F, 0.0F, 0.0F, 0.0F);
			GL11.glClearDepth(1.0D);
			GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);

			GlStateManager.enableBlend();
			GlStateManager.blendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
			GL11.glEnable(GL11.GL_TEXTURE_2D);
			GlStateManager.color4f(1.0F, 1.0F, 1.0F, 1.0F);

			setGuiProjection(width, height);
			try {
				painter.run();
			} finally {
				restoreProjection();
			}

			return read(width, height);
		} finally {
			Minecraft minecraft = Minecraft.getInstance();
			if (minecraft != null && minecraft.getFramebuffer() != null) {
				minecraft.getFramebuffer().bindFramebuffer(true);
			}
			GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
			GL11.glDeleteTextures(colorTexture);
			GL30.glDeleteFramebuffers(framebuffer);
			GL30.glDeleteRenderbuffers(depthBuffer);
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, previousTexture);
			GlStateManager.color4f(1.0F, 1.0F, 1.0F, 1.0F);
		}
	}

	/** 左上原点、y 向下的 GUI 正交投影（与原版 GuiScreen 一致）。 */
	private static void setGuiProjection(int width, int height) {
		GlStateManager.matrixMode(GL11.GL_PROJECTION);
		GlStateManager.pushMatrix();
		GlStateManager.loadIdentity();
		GlStateManager.ortho(0.0D, (double) width, (double) height, 0.0D, 1000.0D, 3000.0D);
		GlStateManager.matrixMode(GL11.GL_MODELVIEW);
		GlStateManager.pushMatrix();
		GlStateManager.loadIdentity();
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
		ByteBuffer buffer = MemoryUtil.memAlloc(width * height * 4);
		try {
			GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
			GL11.glReadPixels(0, 0, width, height, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buffer);
			BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
			byte[] row = new byte[width * 4];
			boolean any = false;
			for (int y = 0; y < height; y++) {
				buffer.position((height - 1 - y) * width * 4);
				buffer.get(row);
				for (int x = 0; x < width; x++) {
					int r = row[x * 4] & 0xFF;
					int g = row[x * 4 + 1] & 0xFF;
					int b = row[x * 4 + 2] & 0xFF;
					int a = row[x * 4 + 3] & 0xFF;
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
		} finally {
			MemoryUtil.memFree(buffer);
		}
	}
}
