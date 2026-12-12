package mezz.jei.forge;

import mezz.jei.api.constants.ModIds;
import mezz.jei.common.Constants;
import mezz.jei.common.config.IServerConfig;
import mezz.jei.common.util.MinecraftLocaleSupplier;
import mezz.jei.common.util.Translator;
import mezz.jei.forge.config.ServerConfig;
import mezz.jei.forge.events.PermanentEventSubscriptions;
import mezz.jei.forge.network.NetworkHandler;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;

@Mod(ModIds.JEI_ID)
public class JustEnoughItems {
	public JustEnoughItems() {
		Translator.setLocaleSupplier(new MinecraftLocaleSupplier());
		IEventBus eventBus = MinecraftForge.EVENT_BUS;
		IEventBus modEventBus = FMLJavaModLoadingContext.get().getModEventBus();
		PermanentEventSubscriptions subscriptions = new PermanentEventSubscriptions(eventBus, modEventBus);

		ModLoadingContext modLoadingContext = ModLoadingContext.get();
		IServerConfig serverConfig = ServerConfig.register(modLoadingContext);

		NetworkHandler networkHandler = new NetworkHandler(Constants.NETWORK_CHANNEL_ID, 2);
		JustEnoughItemsCommon jeiCommon = new JustEnoughItemsCommon(networkHandler, serverConfig);
		jeiCommon.register(subscriptions);

		JustEnoughItemsClientSafeRunner clientSafeRunner = new JustEnoughItemsClientSafeRunner(networkHandler, subscriptions, serverConfig);
		DistExecutor.safeRunWhenOn(Dist.CLIENT, () -> clientSafeRunner::registerClient);
		// 依赖方向：本 fork 依赖喵呜档案导出机；装了导出机就把配方导出能力注册进去
		DistExecutor.safeRunWhenOn(Dist.CLIENT, () -> () -> {
			if (net.minecraftforge.fml.ModList.get().isLoaded("meowarchive")) {
				io.github.zgxhzhr.meowarchive.exporter.recipe.api.RecipeExportApi
						.register(new mezz.jei.forge.export.MeowArchiveRecipeProvider());
				// Modified by MeowArchive: debug trigger + progress bar for recipe image export
				// 只有装了导出机才注册，避免没装的用户踩到导出类的链接错误
				eventBus.addListener(mezz.jei.forge.export.RecipeDumpTrigger::onClientTick);
				eventBus.addListener(mezz.jei.forge.export.RecipeDumpTrigger::onRenderGui);
			}
		});
	}
}
