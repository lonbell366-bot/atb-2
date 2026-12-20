package com.smartatb.mixin;

import com.smartatb.AtbEasyPlace;
import com.smartatb.AtbSpoofPipeline;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.network.ClientPlayerInteractionManager;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ClientPlayerInteractionManager.class)
public abstract class ClientPlayerInteractionManagerMixin implements AtbSpoofPipeline.SlotSyncAccessor {

  @Override
  @Invoker("syncSelectedSlot")
  public abstract void smartatb$syncSelectedSlot();

  @Inject(method = "interactBlock", at = @At("HEAD"), cancellable = true)
  private void smartatb$beforeInteractBlock(
    ClientPlayerEntity player, Hand hand, BlockHitResult hitResult, CallbackInfoReturnable<ActionResult> cir
  ) {
    if (AtbSpoofPipeline.isReplaying() || AtbEasyPlace.internalPlacing) return;
    if (AtbEasyPlace.onBeforeInteractBlock((ClientPlayerInteractionManager) (Object) this, player, hand, hitResult)) {
      cir.setReturnValue(ActionResult.SUCCESS);
    }
  }
}
