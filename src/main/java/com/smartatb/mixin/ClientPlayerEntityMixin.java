package com.smartatb.mixin;

import com.smartatb.AtbSpoofPipeline;
import net.minecraft.client.network.ClientPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPlayerEntity.class)
public abstract class ClientPlayerEntityMixin {

  @Unique private boolean smartatb$spoofed;
  @Unique private float smartatb$savedYaw;
  @Unique private float smartatb$savedPitch;

  @Inject(method = "sendMovementPackets", at = @At("HEAD"))
  private void smartatb$beforeMovementPackets(CallbackInfo ci) {
    this.smartatb$spoofed = false;
    AtbSpoofPipeline.RotTarget target = AtbSpoofPipeline.peekSpoofRotation();
    if (target == null) return;

    ClientPlayerEntity self = (ClientPlayerEntity) (Object) this;
    if (self.hasVehicle()) return;

    this.smartatb$savedYaw = self.getYaw();
    this.smartatb$savedPitch = self.getPitch();
    self.setYaw(AtbSpoofPipeline.alignYawNear(this.smartatb$savedYaw, target.yaw()));
    self.setPitch(target.pitch());
    this.smartatb$spoofed = true;
  }

  @Inject(method = "sendMovementPackets", at = @At("RETURN"))
  private void smartatb$afterMovementPackets(CallbackInfo ci) {
    if (!this.smartatb$spoofed) return;
    ClientPlayerEntity self = (ClientPlayerEntity) (Object) this;
    self.setYaw(this.smartatb$savedYaw);
    self.setPitch(this.smartatb$savedPitch);
    this.smartatb$spoofed = false;
    AtbSpoofPipeline.onMovementPacketSent();
  }
}
