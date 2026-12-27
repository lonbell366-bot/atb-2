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
  @Unique private boolean smartatb$nudgedReal;
  @Unique private float smartatb$savedYaw;
  @Unique private float smartatb$savedPitch;
  @Unique private float smartatb$spoofYaw;
  @Unique private float smartatb$spoofPitch;
  @Unique private boolean smartatb$nudgeFlip;

  @Inject(method = "sendMovementPackets", at = @At("HEAD"))
  private void smartatb$beforeMovementPackets(CallbackInfo ci) {
    this.smartatb$spoofed = false;
    this.smartatb$nudgedReal = false;

    ClientPlayerEntity self = (ClientPlayerEntity) (Object) this;
    MinecraftClient mc = MinecraftClient.getInstance();
    boolean badCam = self.hasVehicle() || (mc != null && mc.getCameraEntity() != self);

    if (AtbSpoofPipeline.needsRealAimPacket()) {
      if (badCam) {
        AtbSpoofPipeline.onMovementPacketSent(false, self.getYaw(), self.getPitch());
        return;
      }
      this.smartatb$savedYaw = self.getYaw();
      this.smartatb$savedPitch = self.getPitch();
      float nudge = this.smartatb$nudgeFlip ? 0.02f : -0.02f;
      this.smartatb$nudgeFlip = !this.smartatb$nudgeFlip;
      self.setPitch(MathHelper.clamp(this.smartatb$savedPitch + nudge, -89.4f, 89.4f));
      this.smartatb$nudgedReal = true;
      return;
    }

    AtbSpoofPipeline.RotTarget target = AtbSpoofPipeline.peekSpoofRotation();
    if (target == null) return;
    if (badCam) {
      AtbSpoofPipeline.onMovementPacketSent(false, self.getYaw(), self.getPitch());
      return;
    }

    AtbSpoofPipeline.syncSlot(mc);
    this.smartatb$savedYaw = self.getYaw();
    this.smartatb$savedPitch = self.getPitch();

    float alignedYaw = AtbSpoofPipeline.alignYawNear(this.smartatb$savedYaw, target.yaw());
    float nudge = this.smartatb$nudgeFlip ? 0.03f : -0.03f;
    this.smartatb$nudgeFlip = !this.smartatb$nudgeFlip;
    float alignedPitch = MathHelper.clamp(target.pitch() + nudge, -89.4f, 89.4f);

    this.smartatb$spoofYaw = alignedYaw;
    this.smartatb$spoofPitch = alignedPitch;
    self.setYaw(alignedYaw);
    self.setPitch(alignedPitch);
    this.smartatb$spoofed = true;
  }

  @Inject(method = "sendMovementPackets", at = @At("RETURN"))
  private void smartatb$afterMovementPackets(CallbackInfo ci) {
    ClientPlayerEntity self = (ClientPlayerEntity) (Object) this;
    if (this.smartatb$nudgedReal) {
      self.setYaw(this.smartatb$savedYaw);
      self.setPitch(this.smartatb$savedPitch);
      this.smartatb$nudgedReal = false;
      AtbSpoofPipeline.onRealAimPacketCycleFinished();
      return;
    }
    if (this.smartatb$spoofed) {
      MinecraftClient mc = MinecraftClient.getInstance();
      try {
        AtbSpoofPipeline.executePendingAfterMove(mc, self, this.smartatb$spoofYaw, this.smartatb$spoofPitch);
      } finally {
        self.setYaw(this.smartatb$savedYaw);
        self.setPitch(this.smartatb$savedPitch);
        this.smartatb$spoofed = false;
      }
      return;
    }
    AtbSpoofPipeline.recordServerRotation(self.getYaw(), self.getPitch());
  }
}
