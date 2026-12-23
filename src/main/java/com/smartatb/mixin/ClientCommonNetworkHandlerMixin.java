package com.smartatb.mixin;

import com.smartatb.AtbSpoofPipeline;
import net.minecraft.client.network.ClientCommonNetworkHandler;
import net.minecraft.network.packet.Packet;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientCommonNetworkHandler.class)
public abstract class ClientCommonNetworkHandlerMixin {

  @Inject(method = "sendPacket", at = @At("HEAD"))
  private void smartatb$onSendPacket(Packet<?> packet, CallbackInfo ci) {
    if (packet instanceof PlayerMoveC2SPacket move && move.changesLook()) {
      AtbSpoofPipeline.onWireRotationSent(move.getYaw(0.0f), move.getPitch(0.0f));
    }
  }
}
