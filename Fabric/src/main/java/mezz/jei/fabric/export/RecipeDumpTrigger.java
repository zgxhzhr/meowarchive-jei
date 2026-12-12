/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */
/*
 * Copyright mezz/JustEnoughItems contributors. Licensed under the MIT License.
 * See LICENSE.txt at the project root.
 *
 * Added by MeowArchive on 2026-12-09 as a debug entry for the recipe image exporter.
 */

package mezz.jei.fabric.export;

import mezz.jei.api.gui.IRecipeLayoutDrawable;
import mezz.jei.api.recipe.IRecipeManager;
import mezz.jei.api.recipe.types.IRecipeType;
import mezz.jei.api.recipe.category.IRecipeCategory;
import mezz.jei.api.runtime.IJeiRuntime;
import mezz.jei.common.Internal;
import mezz.jei.library.export.RecipeExportRenderer;
import mezz.jei.library.export.RecipeExportSupport;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;

import javax.imageio.ImageIO;
import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * 无界面触发：游戏目录下放 {@code jei_dump.txt}（首行条数），读取一次后删除。
 *
 * <p>渲染是**分帧**的：每 tick 处理一条，这样界面不卡，也能显示进度条。
 * 同步跑完 1500 条会让游戏假死，且没有任何进度反馈——这一点在 REI 那次已经吃过亏。
 */
public final class RecipeDumpTrigger {
	private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger("JEIDump");

	private record Job(IRecipeCategory<?> category, Object recipe, String tag) {
	}

	private static boolean checked;
	private static int waitTicks;
	private static final List<Job> queue = new ArrayList<>();
	private static int cursor;
	private static int total;
	private static int written;
	private static File outDir;
	private static boolean running;

	private RecipeDumpTrigger() {
	}

	/** Fabric 接线：客户端 tick 检查触发文件，HUD 层绘制进度条。 */
	public static void register() {
		ClientTickEvents.END_CLIENT_TICK.register(RecipeDumpTrigger::onClientTick);
		// 26.x 起 HudRenderCallback 被 HudElementRegistry 取代
		HudElementRegistry.addLast(
				net.minecraft.resources.Identifier.fromNamespaceAndPath("jei", "export_progress"),
				(graphics, deltaTracker) -> onRenderGui(graphics));
	}

	/** 每 tick 检查触发文件，并在有任务时渲染一条。 */
	private static void onClientTick(Minecraft mc) {
		if (!running && !checked) {
			checked = true;
			File trigger = new File(mc.gameDirectory, "jei_dump.txt");
			if (trigger.isFile()) {
				int count = 2;
				try {
					List<String> lines = Files.readAllLines(trigger.toPath());
					if (!lines.isEmpty() && !lines.get(0).isBlank()) {
						count = Integer.parseInt(lines.get(0).trim());
					}
				} catch (Exception ignored) {
				}
				// 先确认 JEI runtime 就绪；未就绪时保留触发文件等下一 tick
				IJeiRuntime ready;
				try {
					ready = Internal.getJeiRuntime();
				} catch (Throwable t) {
					checked = false;
					waitTicks++;
					if (waitTicks % 40 == 1) {
						LOGGER.info("JEI dump: 等待 JEI runtime 就绪… (tick={}, {})", waitTicks, t.toString());
					}
					return;
				}
				if (ready == null) {
					checked = false;
					return;
				}
				trigger.delete();
				startJob(mc, count, ready);
				// 下一 tick 开始渲染，避免在事件回调里直接开 framebuffer
				return;
			}
		}
		if (running) {
			step(mc);
		}
	}

	private static void startJob(Minecraft mc, int count, IJeiRuntime runtime) {
		queue.clear();
		cursor = 0;
		written = 0;
		outDir = new File(mc.gameDirectory, "jei_exports_debug");
		//noinspection ResultOfMethodCallIgnored
		outDir.mkdirs();
		IRecipeManager manager = runtime.getRecipeManager();
		try {
			for (IRecipeCategory<?> category : manager.createRecipeCategoryLookup()
					.includeHidden().get().toList()) {
				if (queue.size() >= count) {
					break;
				}
				@SuppressWarnings({"unchecked", "rawtypes"})
				List<?> recipes = manager.createRecipeLookup((IRecipeType) category.getRecipeType())
						.includeHidden().get().toList();
				if (!recipes.isEmpty()) {
					Object recipe = recipes.get(0);
					queue.add(new Job(category, recipe, category.getRecipeType().getUid().toString()));
				}
			}
		} catch (Throwable t) {
			LOGGER.warn("JEI dump: 枚举失败 {}", t.toString());
		}
		waitTicks = 0;
		total = queue.size();
		running = total > 0;
		LOGGER.info("JEI dump: 开始，共 {} 条，输出 {}", total, outDir);
	}

	@SuppressWarnings({"unchecked", "rawtypes"})
	private static void step(Minecraft mc) {
		if (cursor >= total) {
			running = false;
			LOGGER.info("JEI dump: 完成 {}/{} 条", written, total);
			if (mc.player != null) {
				// 26.x 起 LocalPlayer#displayClientMessage 改名为 sendSystemMessage(Component)
				mc.player.sendSystemMessage(net.minecraft.network.chat.Component
						.literal("JEI dump 完成：" + written + "/" + total));
			}
			return;
		}
		Job job = queue.get(cursor);
		IJeiRuntime runtime = Internal.getJeiRuntime();
		try {
			IRecipeManager manager = runtime.getRecipeManager();
			java.util.Optional<?> opt = manager.createRecipeLayoutDrawable(
					(IRecipeCategory) job.category(), job.recipe(),
					runtime.getJeiHelpers().getFocusFactory().getEmptyFocusGroup());
			if (opt.isPresent()) {
				IRecipeLayoutDrawable<?> layout = (IRecipeLayoutDrawable<?>) opt.get();
				layout.setPosition(0, 0);
				writeOne("clean_" + written, layout, true, job.tag());
				writeOne("full_" + written, layout, false, job.tag());
				written++;
			} else {
				LOGGER.warn("JEI dump: [{}] {} drawable 为空，跳过", cursor + 1, job.tag());
			}
		} catch (Throwable t) {
			LOGGER.warn("JEI dump: [{}] {} 失败 {}", cursor + 1, job.tag(), t.toString());
		}
		cursor++;
	}

	private static void writeOne(String name, IRecipeLayoutDrawable<?> layout,
								 boolean skipItems, String tag) {
		try {
			RecipeExportRenderer.Rendered rendered = RecipeExportRenderer.render(layout, skipItems);
			ImageIO.write(rendered.image(), "png", new File(outDir, name + ".png"));
			java.awt.image.BufferedImage img = rendered.image();
			long opaque = 0;
			for (int y = 0; y < img.getHeight(); y++) {
				for (int x = 0; x < img.getWidth(); x++) {
					if (((img.getRGB(x, y) >>> 24) & 0xFF) > 0) {
						opaque++;
					}
				}
			}
			LOGGER.info("JEI dump: [{}/{}] {} {} size={}x{} slots={} opaque={}pix",
					cursor + 1, total, tag, name,
					img.getWidth(), img.getHeight(), rendered.slots().size(), opaque);
			if (skipItems) {
				outDir.mkdirs();
				StringBuilder sb = new StringBuilder();
				for (RecipeExportSupport.SlotBounds slot : rendered.slots()) {
					sb.append('[').append(slot.x()).append(',').append(slot.y())
							.append(',').append(slot.width()).append(',').append(slot.height()).append(']');
				}
				java.io.File txt = new File(outDir, name + ".txt");
				Files.writeString(txt.toPath(), sb.toString());
				LOGGER.info("JEI dump: {} 槽位落盘 {} 条 -> {}", name, rendered.slots().size(), txt.getName());
			}
		} catch (Throwable t) {
			LOGGER.warn("JEI dump: [{}] {} {} 渲染失败 {}", cursor + 1, tag, name, t.toString());
			t.printStackTrace();
		}
	}

	/** 屏幕左上角的进度条：分帧渲染期间每帧绘制。 */
	private static void onRenderGui(GuiGraphicsExtractor graphics) {
		int x = 8;
		int y = 8;
		int width = 160;
		int height = 8;
		graphics.fill(x - 1, y - 1, x + width + 1, y + height + 1, 0xC0000000);
		int filled = total == 0 ? 0 : (int) ((long) width * cursor / total);
		graphics.fill(x, y, x + filled, y + height, 0xFF4CAF50);
		Minecraft mc = Minecraft.getInstance();
		graphics.text(mc.font, "JEI dump " + cursor + "/" + total, x, y + height + 3, 0xFFFFFFFF, true);
	}
}





