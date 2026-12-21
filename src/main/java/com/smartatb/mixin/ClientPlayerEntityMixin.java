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
  @Unique private boolean smartatb$nudgeToggle;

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
    float nudge = this.smartatb$nudgeToggle ? 0.04f : -0.04f;
    this.smartatb$nudgeToggle = !this.smartatb$nudgeToggle;
    float alignedPitch = MathHelper.clamp(target.pitch() + nudge, -89.4f, 89.4f);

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
      AtbSpoofPipeline.recordServerRotation(self.getYaw(), self.getPitch());
      return;
    }
    self.setYaw(this.smartatb$savedYaw);
    self.setPitch(this.smartatb$savedPitch);
    this.smartatb$spoofed = false;
    AtbSpoofPipeline.onMovementPacketSent(true, this.smartatb$appliedYaw, this.smartatb$appliedPitch);
  }
}
