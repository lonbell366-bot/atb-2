package com.smartatb.mixin;

import com.smartatb.AtbEasyPlace;
import com.smartatb.AtbMovement;
import com.smartatb.AtbSpoofPipeline;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.network.ClientPlayerInteractionManager;
import net.minecraft.network.packet.c2s.play.PlayerInputC2SPacket;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.PlayerInput;
import net.minecraft.util.hit.BlockHitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ClientPlayerInteractionManager.class)
public abstract class ClientPlayerInteractionManagerMixin implements AtbSpoofPipeline.SlotSyncAccessor {

  @Shadow protected abstract void syncSelectedSlot();

  @Unique private boolean smartatb$fakeSneaking;
  @Unique private boolean smartatb$wasSprinting;
  @Unique private PlayerInput smartatb$previousInput;

  @Override
  public void smartatb$syncSelectedSlot() {
    this.syncSelectedSlot();
  }

  @Inject(method = "cancelBlockBreaking", at = @At("HEAD"), cancellable = true)
  private void smartatb$guardCancelBlockBreaking(CallbackInfo ci) {
    if (AtbMovement.shouldGuardBreaking()) {
      ci.cancel();
    }
  }

  @Inject(method = "interactBlock", at = @At("HEAD"), cancellable = true)
  private void smartatb$beforeInteractBlock(
    ClientPlayerEntity player, Hand hand, BlockHitResult hitResult,
    CallbackInfoReturnable<ActionResult> cir
  ) {
    this.smartatb$fakeSneaking = false;
    this.smartatb$previousInput = null;
    if (AtbMovement.isBotAdjusting()) return;

    if (!AtbEasyPlace.internalPlacing && !AtbSpoofPipeline.isReplaying()) {
      ClientPlayerInteractionManager self = (ClientPlayerInteractionManager) (Object) this;
      if (AtbEasyPlace.onBeforeInteractBlock(self, player, hand, hitResult)) {
        cir.setReturnValue(ActionResult.SUCCESS);
        return;
      }
    }

    if (player != null && !player.isSneaking() && player.networkHandler != null
      && AtbEasyPlace.shouldFakeSneakForHit(player, hitResult)) {
      MinecraftClient mc = MinecraftClient.getInstance();
      PlayerInput prev = (mc != null && mc.options != null)
        ? new PlayerInput(
            mc.options.forwardKey.isPressed(),
            mc.options.backKey.isPressed(),
            mc.options.leftKey.isPressed(),
            mc.options.rightKey.isPressed(),
            mc.options.jumpKey.isPressed(),
            mc.options.sneakKey.isPressed(),
            mc.options.sprintKey.isPressed()
          )
        : PlayerInput.DEFAULT;
      this.smartatb$previousInput = prev;
      this.smartatb$wasSprinting = player.isSprinting();
      PlayerInput sneakInput = new PlayerInput(
        prev.forward(), prev.backward(), prev.left(), prev.right(),
        prev.jump(), true, prev.sprint()
      );
      player.networkHandler.sendPacket(new PlayerInputC2SPacket(sneakInput));
      this.smartatb$fakeSneaking = true;
    }
  }

  @Inject(method = "interactBlock", at = @At("RETURN"))
  private void smartatb$afterInteractBlock(
    ClientPlayerEntity player, Hand hand, BlockHitResult hitResult,
    CallbackInfoReturnable<ActionResult> cir
  ) {
    if (this.smartatb$fakeSneaking) {
      this.smartatb$fakeSneaking = false;
      if (player != null && player.networkHandler != null && this.smartatb$previousInput != null) {
        player.networkHandler.sendPacket(new PlayerInputC2SPacket(this.smartatb$previousInput));
      }
      if (player != null && this.smartatb$wasSprinting && !player.horizontalCollision) {
        player.setSprinting(true);
      }
      this.smartatb$wasSprinting = false;
      this.smartatb$previousInput = null;
    }
  }
}
