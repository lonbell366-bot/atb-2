package com.smartatb.mixin;

import com.smartatb.AtbEasyPlace;
import com.smartatb.AtbSpoofPipeline;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.network.ClientPlayerInteractionManager;
import net.minecraft.network.packet.c2s.play.PlayerInputC2SPacket;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.PlayerInput;
import net.minecraft.util.hit.BlockHitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ClientPlayerInteractionManager.class)
public abstract class ClientPlayerInteractionManagerMixin implements AtbSpoofPipeline.SlotSyncAccessor {

  @Unique private boolean smartatb$fakeSneaking;
  @Unique private PlayerInput smartatb$prevInput;

  @Override
  @Invoker("syncSelectedSlot")
  public abstract void smartatb$syncSelectedSlot();

  @Inject(method = "interactBlock", at = @At("HEAD"), cancellable = true)
  private void smartatb$beforeInteractBlock(
    ClientPlayerEntity player, Hand hand, BlockHitResult hitResult, CallbackInfoReturnable<ActionResult> cir
  ) {
    this.smartatb$fakeSneaking = false;
    if (!AtbSpoofPipeline.isReplaying() && !AtbEasyPlace.internalPlacing) {
      if (AtbEasyPlace.onBeforeInteractBlock((ClientPlayerInteractionManager) (Object) this, player, hand, hitResult)) {
        cir.setReturnValue(ActionResult.SUCCESS);
        return;
      }
    }

    if (player != null && hitResult != null && player.networkHandler != null
      && !player.isSneaking() && AtbEasyPlace.shouldFakeSneakForHit(player, hitResult)) {
      PlayerInput cur = (player.input != null && player.input.playerInput != null)
        ? player.input.playerInput : PlayerInput.DEFAULT;
      this.smartatb$prevInput = cur;
      PlayerInput sneakInput = new PlayerInput(
        cur.forward(), cur.backward(), cur.left(), cur.right(), cur.jump(), true, cur.sprint()
      );
      player.networkHandler.sendPacket(new PlayerInputC2SPacket(sneakInput));
      this.smartatb$fakeSneaking = true;
    }
  }

  @Inject(method = "interactBlock", at = @At("RETURN"))
  private void smartatb$afterInteractBlock(
    ClientPlayerEntity player, Hand hand, BlockHitResult hitResult, CallbackInfoReturnable<ActionResult> cir
  ) {
    if (!this.smartatb$fakeSneaking) return;
    this.smartatb$fakeSneaking = false;
    if (player != null && player.networkHandler != null && this.smartatb$prevInput != null) {
      player.networkHandler.sendPacket(new PlayerInputC2SPacket(this.smartatb$prevInput));
    }
    this.smartatb$prevInput = null;
  }
}
