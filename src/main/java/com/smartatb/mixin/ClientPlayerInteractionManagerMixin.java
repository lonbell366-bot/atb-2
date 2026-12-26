package com.smartatb.mixin;

import com.smartatb.AtbEasyPlace;
import com.smartatb.AtbMovement;
import com.smartatb.AtbSpoofPipeline;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.network.ClientPlayerInteractionManager;
import net.minecraft.network.packet.c2s.play.ClientCommandC2SPacket;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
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

  @Unique private boolean smartatb$fakeSneaked;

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
    this.smartatb$fakeSneaked = false;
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
      player.networkHandler.sendPacket(new ClientCommandC2SPacket(player, ClientCommandC2SPacket.Mode.PRESS_SHIFT_KEY));
      this.smartatb$fakeSneaked = true;
    }
  }

  @Inject(method = "interactBlock", at = @At("RETURN"))
  private void smartatb$afterInteractBlock(
    ClientPlayerEntity player, Hand hand, BlockHitResult hitResult,
    CallbackInfoReturnable<ActionResult> cir
  ) {
    if (this.smartatb$fakeSneaked) {
      this.smartatb$fakeSneaked = false;
      if (player != null && !player.isSneaking() && player.networkHandler != null) {
        player.networkHandler.sendPacket(new ClientCommandC2SPacket(player, ClientCommandC2SPacket.Mode.RELEASE_SHIFT_KEY));
      }
    }
  }
}
