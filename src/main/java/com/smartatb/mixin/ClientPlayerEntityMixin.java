package com.smartatb.mixin;

import com.smartatb.AtbSpoofPipeline;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPlayerEntity.class)
public abstract class ClientPlayerEntityMixin {

  @Unique private boolean smartatb$spoofApplied;
  @Unique private float smartatb$savedYaw;
  @Unique private float smartatb$savedPitch;
  @Unique private float smartatb$targetYaw;
  @Unique private float smartatb$targetPitch;

  @Inject(method = "sendMovementPackets", at = @At("HEAD"))
  private void smartatb$beforeMovementPackets(CallbackInfo ci) {
    this.smartatb$spoofApplied = false;

    AtbSpoofPipeline.RotTarget target = AtbSpoofPipeline.peekSpoofRotation();
    if (target == null) return;

    ClientPlayerEntity self = (ClientPlayerEntity) (Object) this;
    MinecraftClient mc = MinecraftClient.getInstance();
    if (self.hasVehicle() || (mc != null && mc.getCameraEntity() != self)) {
      AtbSpoofPipeline.onMovementPacketSent(false);
      return;
    }

    this.smartatb$savedYaw = self.getYaw();
    this.smartatb$savedPitch = self.getPitch();

    float alignedYaw = AtbSpoofPipeline.alignYawNear(this.smartatb$savedYaw, target.yaw());
    this.smartatb$targetYaw = alignedYaw;
    this.smartatb$targetPitch = target.pitch();

    self.setYaw(alignedYaw);
    self.setPitch(target.pitch());
    this.smartatb$spoofApplied = true;
  }

  @Inject(method = "sendMovementPackets", at = @At("TAIL"))
  private void smartatb$afterMovementPackets(CallbackInfo ci) {
    ClientPlayerEntity self = (ClientPlayerEntity) (Object) this;
    if (!this.smartatb$spoofApplied) {
      AtbSpoofPipeline.recordServerRotation(self.getYaw(), self.getPitch());
      return;
    }

    this.smartatb$spoofApplied = false;
    boolean verified = AtbSpoofPipeline.wasWireMatched(this.smartatb$targetYaw, this.smartatb$targetPitch);

    self.setYaw(this.smartatb$savedYaw);
    self.setPitch(this.smartatb$savedPitch);

    AtbSpoofPipeline.onMovementPacketSent(verified);
  }
}
