package mezz.jei;

import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.fml.event.lifecycle.FMLLoadCompleteEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.eventbus.api.IEventBus;

import mezz.jei.api.constants.ModIds;
import mezz.jei.events.EventBusHelper;
import mezz.jei.startup.ClientLifecycleHandler;
import mezz.jei.startup.NetworkHandler;

@Mod(ModIds.JEI_ID)
public class JustEnoughItems {
	public JustEnoughItems() {
		IEventBus modEventBus = FMLJavaModLoadingContext.get().getModEventBus();
		NetworkHandler networkHandler = new NetworkHandler();
		DistExecutor.runWhenOn(Dist.CLIENT, ()->()-> {
			EventBusHelper.addLifecycleListener(modEventBus, FMLClientSetupEvent.class, setupEvent -> {
				ClientLifecycleHandler clientLifecycleHandler = new ClientLifecycleHandler(networkHandler);
				EventBusHelper.addLifecycleListener(modEventBus, FMLLoadCompleteEvent.class, loadCompleteEvent -> {
					// 依赖方向：本 fork 依赖喵呜档案导出机；装了导出机就把配方导出能力注册进去。
					// 必须放在加载完成阶段：导出机自己在模组构造期注册了一个"只枚举数据"的兜底提供方，
					// 这里晚一步注册才能稳定覆盖它（后者覆盖前者）。
					if (net.minecraftforge.fml.ModList.get().isLoaded("meowarchive")) {
						io.github.zgxhzhr.meowarchive.exporter.recipe.api.RecipeExportApi
							.register(new mezz.jei.export.MeowArchiveRecipeProvider());
					}
					clientLifecycleHandler.onLoadComplete();
				});
			});
		});
		EventBusHelper.addLifecycleListener(modEventBus, FMLCommonSetupEvent.class, event -> {
			networkHandler.createServerPacketHandler();
		});
	}
}
