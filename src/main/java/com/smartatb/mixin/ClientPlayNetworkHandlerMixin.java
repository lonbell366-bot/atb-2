package com.smartatb.mixin;

import com.smartatb.AtbSpoofPipeline;
import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.network.packet.s2c.play.BlockUpdateS2CPacket;
import net.minecraft.network.packet.s2c.play.ChunkDeltaUpdateS2CPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPlayNetworkHandler.class)
public abstract class ClientPlayNetworkHandlerMixin {

  @Inject(method = "onBlockUpdate", at = @At("TAIL"))
  private void smartatb$onBlockUpdate(BlockUpdateS2CPacket packet, CallbackInfo ci) {
    if (packet != null && packet.getPos() != null && packet.getState() != null) {
      AtbSpoofPipeline.onServerBlockUpdate(packet.getPos(), packet.getState());
    }
  }

  @Inject(method = "onChunkDeltaUpdate", at = @At("TAIL"))
  private void smartatb$onChunkDeltaUpdate(ChunkDeltaUpdateS2CPacket packet, CallbackInfo ci) {
    if (packet != null) {
      packet.visitUpdates((pos, state) -> {
        if (pos != null && state != null) {
          AtbSpoofPipeline.onServerBlockUpdate(pos, state);
        }
      });
    }
  }
}
