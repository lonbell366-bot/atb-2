package com.smartatb;

import com.smartatb.AtbCore.Config;
import com.smartatb.AtbWorld.BuildEngine;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.util.Identifier;
import org.lwjgl.glfw.GLFW;

import java.lang.reflect.Method;
import java.util.Optional;

public final class SmartAtbClient implements ClientModInitializer {

  private static final KeyBinding.Category CATEGORY = KeyBinding.Category.create(Identifier.of("smartatb", "main"));
  private static final BuildEngine ENGINE = new BuildEngine();

  private static KeyBinding configKey;
  private static KeyBinding easyPlaceKey;
  private static KeyBinding toggleBotKey;

  public static BuildEngine getEngine() {
    return ENGINE;
  }

  @Override
  public void onInitializeClient() {
    loadConfigSafe();
    AtbEasyPlace.bindEngine(ENGINE);

    configKey = KeyBindingHelper.registerKeyBinding(
      new KeyBinding("key.smartatb.config", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_F8, CATEGORY)
    );
    easyPlaceKey = KeyBindingHelper.registerKeyBinding(
      new KeyBinding("key.smartatb.easyplace", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_F9, CATEGORY)
    );
    toggleBotKey = KeyBindingHelper.registerKeyBinding(
      new KeyBinding("key.smartatb.toggle", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_F10, CATEGORY)
    );

    ClientTickEvents.START_CLIENT_TICK.register(AtbSpoofPipeline::onStartClientTick);

    ClientTickEvents.END_CLIENT_TICK.register(client -> {
      if (client == null || client.player == null || client.world == null) return;

      while (configKey.wasPressed()) {
        if (client.currentScreen instanceof AtbClientGui.ClientConfigScreen) {
          client.setScreen(null);
        } else {
          client.setScreen(new AtbClientGui.ClientConfigScreen(client.currentScreen, ENGINE));
        }
      }

      while (toggleBotKey.wasPressed()) {
        if (client.currentScreen == null) {
          ENGINE.setRunning(!ENGINE.isRunning(), client);
        }
      }

      if (!ENGINE.isRunning() && client.currentScreen == null && Config.get().easyPlaceEnabled) {
        if (easyPlaceKey.isPressed()) {
          Optional<AtbLitematica.SchematicHit> hit = AtbLitematica.raycastSchematicTarget(
            client, ENGINE.getPlanner(), Math.max(4.15, Config.get().maxPlaceReach)
          );
          if (hit.isPresent()) {
            ENGINE.getEasyPlace().tryAssistManualPlace(
              client, hit.get().pos(), hit.get().state(), ENGINE.getDelay(), ENGINE.getInvPull()
            );
          } else if (ENGINE.getEasyPlace().hasManualPending()) {
            ENGINE.getEasyPlace().tryAssistManualPlace(client, null, null, ENGINE.getDelay(), ENGINE.getInvPull());
          }
        } else {
          ENGINE.getEasyPlace().releaseManualSneakIfHeld(client);
        }
      }

      ENGINE.onTick(client);
    });

    ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
      ENGINE.setRunning(false, client);
      AtbSpoofPipeline.reset();
    });

    HudElementRegistry.attachElementAfter(
      VanillaHudElements.HOTBAR,
      Identifier.of("smartatb", "client_hud"),
      (drawContext, tickCounter) -> AtbClientGui.renderHud(drawContext, ENGINE)
    );
  }

  private static void loadConfigSafe() {
    try {
      Method m = Config.class.getMethod("load");
      m.invoke(null);
      return;
    } catch (Throwable ignored) {}
    Config.get();
  }
}
