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
  @Unique private boolean smartatb$nudgeFlip;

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

    AtbSpoofPipeline.syncSlot(mc);
    this.smartatb$savedYaw = self.getYaw();
    this.smartatb$savedPitch = self.getPitch();

    double sens = (mc != null) ? mc.options.getMouseSensitivity().getValue() : 0.5;
    double f = sens * 0.6 + 0.2;
    double gcd = Math.max(0.005, f * f * f * 1.2);
    float nudge = this.smartatb$nudgeFlip ? (float) gcd : (float) -gcd;
    this.smartatb$nudgeFlip = !this.smartatb$nudgeFlip;

    float dy = MathHelper.wrapDegrees(target.yaw() - this.smartatb$savedYaw);
    float dp = MathHelper.clamp(target.pitch() + nudge, -89.4f, 89.4f) - this.smartatb$savedPitch;
    float alignedYaw = this.smartatb$savedYaw + (float) (Math.round(dy / gcd) * gcd);
    float alignedPitch = MathHelper.clamp(this.smartatb$savedPitch + (float) (Math.round(dp / gcd) * gcd), -89.4f, 89.4f);

    self.setYaw(alignedYaw);
    self.setPitch(alignedPitch);
    this.smartatb$spoofed = true;
  }

  @Inject(method = "sendMovementPackets", at = @At("RETURN"))
  private void smartatb$afterMovementPackets(CallbackInfo ci) {
    ClientPlayerEntity self = (ClientPlayerEntity) (Object) this;
    if (this.smartatb$spoofed) {
      float sentYaw = self.getYaw();
      float sentPitch = self.getPitch();
      self.setYaw(this.smartatb$savedYaw);
      self.setPitch(this.smartatb$savedPitch);
      this.smartatb$spoofed = false;
      AtbSpoofPipeline.onMovementPacketSent(true, sentYaw, sentPitch);
      return;
    }
    AtbSpoofPipeline.recordServerRotation(self.getYaw(), self.getPitch());
  }
}
