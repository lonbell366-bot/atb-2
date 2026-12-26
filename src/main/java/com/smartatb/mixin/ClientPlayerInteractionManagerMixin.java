package com.smartatb.mixin;

import com.smartatb.AtbEasyPlace;
import com.smartatb.AtbMovement;
import com.smartatb.AtbSpoofPipeline;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.network.ClientPlayerInteractionManager;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ClientPlayerInteractionManager.class)
public abstract class ClientPlayerInteractionManagerMixin implements AtbSpoofPipeline.SlotSyncAccessor {

  @Shadow protected abstract void syncSelectedSlot();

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
    if (AtbMovement.isBotAdjusting()) return;

    if (!AtbEasyPlace.internalPlacing && !AtbSpoofPipeline.isReplaying()) {
      ClientPlayerInteractionManager self = (ClientPlayerInteractionManager) (Object) this;
      if (AtbEasyPlace.onBeforeInteractBlock(self, player, hand, hitResult)) {
        cir.setReturnValue(ActionResult.SUCCESS);
      }
    }
  }
}
