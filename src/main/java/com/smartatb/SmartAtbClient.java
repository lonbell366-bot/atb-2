package com.smartatb;

import com.smartatb.AtbCore.Config;
import com.smartatb.AtbCore.InvHelper;
import com.smartatb.AtbWorld.BuildEngine;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.item.Items;
import net.minecraft.util.Identifier;
import org.lwjgl.glfw.GLFW;

import java.util.Locale;
import java.util.Optional;

public final class SmartAtbClient implements ClientModInitializer {

  private static final KeyBinding.Category CATEGORY =
    KeyBinding.Category.create(Identifier.of("smartatb", "main"));

  private final BuildEngine engine = new BuildEngine();
  private KeyBinding keySettings;
  private KeyBinding keyEasyPlace;
  private KeyBinding keyToggle;

  @Override
  public void onInitializeClient() {
    keySettings = KeyBindingHelper.registerKeyBinding(
      new KeyBinding("key.smartatb.settings", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_F8, CATEGORY)
    );
    keyEasyPlace = KeyBindingHelper.registerKeyBinding(
      new KeyBinding("key.smartatb.easyplace", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_F9, CATEGORY)
    );
    keyToggle = KeyBindingHelper.registerKeyBinding(
      new KeyBinding("key.smartatb.toggle", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_F10, CATEGORY)
    );

    ClientTickEvents.START_CLIENT_TICK.register(AtbSpoofPipeline::onStartClientTick);
    ClientTickEvents.END_CLIENT_TICK.register(this::onEndTick);

    ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
      engine.setRunning(false, client);
      AtbSpoofPipeline.reset();
    });

    HudElementRegistry.addLast(Identifier.of("smartatb", "hud"), (ctx, tickCounter) -> renderHud(ctx));
  }

  private void onEndTick(MinecraftClient client) {
    if (client.player == null || client.world == null) return;

    while (keySettings.wasPressed()) {
      if (client.currentScreen == null) client.setScreen(new AtbSettingsScreen(engine));
    }
    while (keyToggle.wasPressed()) {
      if (client.currentScreen == null) engine.setRunning(!engine.isRunning(), client);
    }

    engine.onTick(client);

    if (client.currentScreen == null && !engine.isRunning()) {
      boolean holdKey = keyEasyPlace.isPressed()
        || (Config.get().easyPlaceEnabled && client.options.useKey.isPressed() && !client.player.isUsingItem());

      if (holdKey) {
        Optional<AtbLitematica.SchematicHit> hit = AtbLitematica.raycastSchematicTarget(
          client, engine.getPlanner(), Math.max(4.4, Config.get().maxPlaceReach)
        );
        if (hit.isPresent()) {
          engine.getEasyPlace().tryAssistManualPlace(
            client, hit.get().pos(), hit.get().state(), engine.getDelay(), engine.getInvPull()
          );
        } else if (engine.getEasyPlace().hasManualPending()) {
          engine.getEasyPlace().tryAssistManualPlace(client, null, null, engine.getDelay(), engine.getInvPull());
        }
      } else {
        engine.getEasyPlace().releaseManualSneakIfHeld(client);
      }
    }
  }

  private void renderHud(DrawContext ctx) {
    MinecraftClient client = MinecraftClient.getInstance();
    if (!Config.get().showHud || client.player == null || client.world == null) return;
    if (client.getDebugHud().shouldShowDebugHud()) return;

    int x = 8, y = 8, w = 220;
    int unread = AtbDiagnostics.getUnreadCount();
    int h = unread > 0 ? 74 : 56;

    ctx.fill(x, y, x + w, y + h, 0xB80B1220);
    ctx.fill(x, y, x + 2, y + h, engine.isRunning() ? 0xFF22C55E : 0xFF38BDF8);

    String stateTag = engine.isRunning() ? "§a[ON]" : "§7[OFF]";
    String schemName = engine.getPlanner().getLoadedName();
    if (schemName.length() > 16) schemName = schemName.substring(0, 16) + "..";
    ctx.drawTextWithShadow(client.textRenderer, "§fSmartATB " + stateTag + " §b" + schemName, x + 7, y + 5, 0xFFFFFFFF);

    double pct = engine.getPlanner().getProgressPercent(client.world);
    String l2 = String.format(Locale.US, "Tang Y: %d/%d | %.1f%%",
      engine.getPlanner().getCurrentY(), engine.getPlanner().getMaxY(), pct);
    ctx.drawTextWithShadow(client.textRenderer, l2, x + 7, y + 17, 0xFFE2E8F0);

    int buckets = InvHelper.countItem(client.player.getInventory(), Items.BUCKET);
    int beef = InvHelper.countItem(client.player.getInventory(), Items.COOKED_BEEF);
    String epTag = Config.get().easyPlaceEnabled ? (Config.get().allowSpoofFacing ? "§aEP+" : "§eEP") : "§7OFF";
    String l3 = "Xo: " + buckets + "/" + Config.get().emptyBucketSellThreshold + " | Bo: " + beef + " | " + epTag;
    ctx.drawTextWithShadow(client.textRenderer, l3, x + 7, y + 29, 0xFFCBD5E1);

    String st = engine.getStatus();
    if (st.length() > 32) st = st.substring(0, 32) + "..";
    ctx.drawTextWithShadow(client.textRenderer, "TT: " + st, x + 7, y + 41, 0xFF93C5FD);

    int barX = x + 7, barY = y + 52, barW = w - 14;
    ctx.fill(barX, barY, barX + barW, barY + 2, 0xFF1E293B);
    ctx.fill(barX, barY, barX + (int) Math.round(barW * Math.min(100.0, pct) / 100.0), barY + 2, 0xFF38BDF8);

    if (unread > 0) {
      ctx.fill(x + 4, y + 57, x + w - 4, y + 71, 0xCC7F1D1D);
      ctx.drawTextWithShadow(client.textRenderer, "§f! Co " + unread + " canh bao/loi -> Bam F8 xem", x + 8, y + 60, 0xFFFFFFFF);
    }
  }
}
