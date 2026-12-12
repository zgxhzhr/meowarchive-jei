package mezz.jei;

import mezz.jei.config.JEIClientConfigs;
import mezz.jei.events.PermanentEventSubscriptions;
import mezz.jei.gui.textures.JeiSpriteUploader;
import mezz.jei.gui.textures.Textures;
import mezz.jei.startup.ClientLifecycleHandler;
import mezz.jei.startup.NetworkHandler;
import net.minecraft.client.Minecraft;
import net.minecraftforge.client.event.RegisterClientReloadListenersEvent;

public class JustEnoughItemsClient {
	private final NetworkHandler networkHandler;
	private final PermanentEventSubscriptions subscriptions;

	public JustEnoughItemsClient(NetworkHandler networkHandler, PermanentEventSubscriptions subscriptions) {
		this.networkHandler = networkHandler;
		this.subscriptions = subscriptions;
	}

	public void register() {
		JEIClientConfigs jeiClientConfigs = new JEIClientConfigs();
		jeiClientConfigs.register(subscriptions);
		subscriptions.register(RegisterClientReloadListenersEvent.class, event -> this.onRegisterReloadListenerEvent(event, jeiClientConfigs));

		// Added by MeowArchive: 依赖方向是"本 fork 依赖喵呜档案导出机"，因此只在装了
		// 导出机时才注册提供方；未安装时 JEI 行为与上游一致。
		if (net.minecraftforge.fml.ModList.get().isLoaded("meowarchive")) {
			io.github.zgxhzhr.meowarchive.exporter.recipe.api.RecipeExportApi
				.register(new mezz.jei.export.MeowArchiveRecipeProvider());
		}
	}

	private void onRegisterReloadListenerEvent(RegisterClientReloadListenersEvent event, JEIClientConfigs jeiClientConfigs) {
		// Add the Sprite uploader reload listener
		Minecraft minecraft = Minecraft.getInstance();
		JeiSpriteUploader spriteUploader = new JeiSpriteUploader(minecraft.textureManager);
		Textures textures = new Textures(spriteUploader);
		Internal.setTextures(textures);
		event.registerReloadListener(spriteUploader);

		ClientLifecycleHandler clientLifecycleHandler = new ClientLifecycleHandler(networkHandler, textures, jeiClientConfigs);
		clientLifecycleHandler.register(subscriptions);
		event.registerReloadListener(clientLifecycleHandler.getReloadListener());
	}
}
