/*
 * Portions of this file modified by MeowArchive are subject to the Mozilla
 * Public License, v. 2.0: https://mozilla.org/MPL/2.0/
 * The unmodified portions remain under the upstream MIT license (see LICENSE.txt).
 */
package mezz.jei.neoforge;

import mezz.jei.api.constants.ModIds;
import mezz.jei.common.config.IServerConfig;
import mezz.jei.common.util.MinecraftLocaleSupplier;
import mezz.jei.common.util.Translator;
import mezz.jei.neoforge.config.ServerConfig;
import mezz.jei.neoforge.events.PermanentEventSubscriptions;
import mezz.jei.neoforge.network.NetworkHandler;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;

@Mod(ModIds.JEI_ID)
public class JustEnoughItems {

	public JustEnoughItems(IEventBus modEventBus, Dist dist) {
		Translator.setLocaleSupplier(new MinecraftLocaleSupplier());
		IEventBus eventBus = NeoForge.EVENT_BUS;
		PermanentEventSubscriptions subscriptions = new PermanentEventSubscriptions(eventBus, modEventBus);

		IServerConfig serverConfig = ServerConfig.register(subscriptions);

		NetworkHandler networkHandler = new NetworkHandler("3", serverConfig);
		networkHandler.registerPacketHandlers(subscriptions);

		JustEnoughItemsClientSafeRunner clientSafeRunner = new JustEnoughItemsClientSafeRunner(networkHandler, subscriptions);
		// 依赖方向：本 fork 依赖喵呜档案导出机；装了导出机就把配方导出能力注册进去
		if (dist.isClient() && net.neoforged.fml.ModList.get().isLoaded("meowarchive")) {
			io.github.zgxhzhr.meowarchive.exporter.recipe.api.RecipeExportApi
					.register(new mezz.jei.neoforge.export.MeowArchiveRecipeProvider());
			// Modified by MeowArchive: debug trigger + progress bar for recipe image export
			// 只有装了导出机才注册，避免没装的用户踩到导出类的链接错误
			eventBus.addListener(mezz.jei.neoforge.export.RecipeDumpTrigger::onClientTick);
			eventBus.addListener(mezz.jei.neoforge.export.RecipeDumpTrigger::onRenderGui);
		}
		if (dist.isClient()) {
			clientSafeRunner.registerClient();
		}
	}
}




