package com.smartatb.mixin;

import com.smartatb.AtbSpoofPipeline;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.util.math.MathHelper;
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
  @Unique private float smartatb$appliedYaw;
  @Unique private float smartatb$appliedPitch;
  @Unique private float smartatb$lastSentYaw = Float.NaN;
  @Unique private float smartatb$lastSentPitch = Float.NaN;

  @Inject(method = "sendMovementPackets", at = @At("HEAD"))
  private void smartatb$beforeMovementPackets(CallbackInfo ci) {
    this.smartatb$spoofed = false;
    AtbSpoofPipeline.RotTarget target = AtbSpoofPipeline.peekSpoofRotation();
    if (target == null) return;

    ClientPlayerEntity self = (ClientPlayerEntity) (Object) this;
    MinecraftClient mc = MinecraftClient.getInstance();
    if (self.hasVehicle() || (mc != null && mc.getCameraEntity() != self)) {
      AtbSpoofPipeline.onMovementPacketSent(false, self.getYaw(), self.getPitch());
      return;
    }

    this.smartatb$savedYaw = self.getYaw();
    this.smartatb$savedPitch = self.getPitch();

    float alignedYaw = AtbSpoofPipeline.alignYawNear(this.smartatb$savedYaw, target.yaw());
    float alignedPitch = MathHelper.clamp(target.pitch(), -89.4f, 89.4f);

    if (!Float.isNaN(this.smartatb$lastSentPitch)
      && Math.abs(alignedYaw - this.smartatb$lastSentYaw) < 1e-4f
      && Math.abs(alignedPitch - this.smartatb$lastSentPitch) < 1e-4f) {
      alignedPitch = (alignedPitch > 0f) ? (alignedPitch - 0.02f) : (alignedPitch + 0.02f);
    }

    this.smartatb$appliedYaw = alignedYaw;
    this.smartatb$appliedPitch = alignedPitch;
    self.setYaw(alignedYaw);
    self.setPitch(alignedPitch);
    this.smartatb$spoofed = true;
  }

  @Inject(method = "sendMovementPackets", at = @At("RETURN"))
  private void smartatb$afterMovementPackets(CallbackInfo ci) {
    ClientPlayerEntity self = (ClientPlayerEntity) (Object) this;
    if (!this.smartatb$spoofed) {
      this.smartatb$lastSentYaw = self.getYaw();
      this.smartatb$lastSentPitch = self.getPitch();
      AtbSpoofPipeline.recordServerRotation(self.getYaw(), self.getPitch());
      return;
    }
    this.smartatb$lastSentYaw = this.smartatb$appliedYaw;
    this.smartatb$lastSentPitch = this.smartatb$appliedPitch;
    self.setYaw(this.smartatb$savedYaw);
    self.setPitch(this.smartatb$savedPitch);
    this.smartatb$spoofed = false;
    AtbSpoofPipeline.onMovementPacketSent(true, this.smartatb$appliedYaw, this.smartatb$appliedPitch);
  }
}
