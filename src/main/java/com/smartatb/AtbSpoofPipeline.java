package com.smartatb;

import com.smartatb.AtbCore.HumanDelay;
import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemPlacementContext;
import net.minecraft.item.ItemStack;
import net.minecraft.state.property.Property;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.MathHelper;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

public final class AtbSpoofPipeline {

  public record RotTarget(float yaw, float pitch) {}

  private static final class PendingPlace {
    final Hand hand;
    final BlockHitResult hit;
    final RotTarget rot;
    final boolean isFluid;
    final HumanDelay delay;
    boolean packetSent = false;
    int waitTicks = 0;

    PendingPlace(Hand hand, BlockHitResult hit, RotTarget rot, boolean isFluid, HumanDelay delay) {
      this.hand = hand; this.hit = hit; this.rot = rot; this.isFluid = isFluid; this.delay = delay;
    }
  }

  private static final Set<String> ORIENTATION_PROPS = Set.of(
    "facing", "axis", "rotation", "half", "type", "face", "hinge", "orientation", "attachment", "vertical_direction"
  );
  private static final float[] CARDINAL_YAWS = {0f, 90f, 180f, -90f};
  private static final float[] TEST_PITCHES = {0f, -89f, 89f, -65f, 65f, -35f, 35f};

  private static PendingPlace pending = null;

  private AtbSpoofPipeline() {}

  public static boolean isBusy() { return pending != null; }
  public static void reset() { pending = null; }

  public static RotTarget peekSpoofRotation() {
    PendingPlace p = pending;
    return (p != null && !p.packetSent) ? p.rot : null;
  }

  public static void onMovementPacketSent() {
    PendingPlace p = pending;
    if (p != null) p.packetSent = true;
  }

  public static float alignYawNear(float referenceYaw, float targetYaw) {
    return referenceYaw + MathHelper.wrapDegrees(targetYaw - referenceYaw);
  }

  public static void enqueue(Hand hand, BlockHitResult hit, RotTarget rot, boolean isFluid, HumanDelay delay) {
    pending = new PendingPlace(hand, hit, rot, isFluid, delay);
  }

  public static void onStartClientTick(MinecraftClient client) {
    PendingPlace p = pending;
    if (p == null) return;
    if (client.player == null || client.world == null || client.interactionManager == null) { pending = null; return; }

    if (!p.packetSent) {
      if (++p.waitTicks > 6) {
        pending = null;
        AtbDiagnostics.warn("SPOOF_TIMEOUT", "Het thoi gian dong bo goc xoay EasyPlace", p.hit.getBlockPos());
      }
      return;
    }

    pending = null;
    ActionResult res;
    AtbEasyPlace.internalPlacing = true;
    try {
      res = client.interactionManager.interactBlock(client.player, p.hand, p.hit);
      if (p.isFluid && !res.isAccepted()) res = client.interactionManager.interactItem(client.player, p.hand);
    } finally {
      AtbEasyPlace.internalPlacing = false;
    }
    if (res.isAccepted()) client.player.swingHand(p.hand);
    if (p.delay != null) p.delay.markActed(HumanDelay.ActionType.PLACE_BLOCK);
  }

  public static BlockState simulate(
    ClientPlayerEntity player, Hand hand, ItemStack stack, BlockHitResult hit, float testYaw, float testPitch
  ) {
    if (!(stack.getItem() instanceof BlockItem blockItem)) return null;
    float origYaw = player.getYaw(), origPitch = player.getPitch();
    float origHead = player.headYaw, origBody = player.bodyYaw;
    try {
      player.setYaw(testYaw);
      player.setPitch(MathHelper.clamp(testPitch, -89.5f, 89.5f));
      player.headYaw = testYaw;
      player.bodyYaw = testYaw;
      ItemPlacementContext rawCtx = new ItemPlacementContext(player, hand, stack, hit);
      ItemPlacementContext ctx = blockItem.getPlacementContext(rawCtx);
      return (ctx != null) ? blockItem.getBlock().getPlacementState(ctx) : null;
    } catch (Throwable ignored) {
      return null;
    } finally {
      player.setYaw(origYaw); player.setPitch(origPitch);
      player.headYaw = origHead; player.bodyYaw = origBody;
    }
  }

  public static boolean matchesOrientation(BlockState actual, BlockState expected) {
    if (actual == null || expected == null || actual.getBlock() != expected.getBlock()) return false;
    for (Property<?> prop : expected.getProperties()) {
      if (!ORIENTATION_PROPS.contains(prop.getName())) continue;
      if (!actual.contains(prop) || !actual.get(prop).equals(expected.get(prop))) return false;
    }
    return true;
  }

  public static boolean isCurrentViewMatch(
    ClientPlayerEntity player, Hand hand, ItemStack stack, BlockHitResult hit, BlockState expected
  ) {
    return isRobustMatch(player, hand, stack, hit, expected, player.getYaw(), player.getPitch(), 3.0f);
  }

  public static RotTarget solveForPlayer(
    ClientPlayerEntity player, Hand hand, ItemStack stack, BlockHitResult hit, BlockState expected
  ) {
    float curYaw = player.getYaw(), curPitch = player.getPitch();
    if (isRobustMatch(player, hand, stack, hit, expected, curYaw, curPitch, 3.0f)) {
      return new RotTarget(curYaw, curPitch);
    }

    List<RotTarget> candidates = new ArrayList<>(48);
    for (float y : CARDINAL_YAWS) {
      for (float p : TEST_PITCHES) candidates.add(new RotTarget(alignYawNear(curYaw, y), p));
    }
    for (int i = 0; i < 16; i++) candidates.add(new RotTarget(alignYawNear(curYaw, i * 22.5f - 180f), 0f));

    candidates.sort(Comparator.comparingDouble(c -> {
      double dy = MathHelper.wrapDegrees(c.yaw() - curYaw), dp = c.pitch() - curPitch;
      return dy * dy + dp * dp;
    }));

    RotTarget weakMatch = null;
    for (RotTarget cand : candidates) {
      if (isRobustMatch(player, hand, stack, hit, expected, cand.yaw(), cand.pitch(), 3.5f)) return cand;
      if (weakMatch == null && matchesOrientation(simulate(player, hand, stack, hit, cand.yaw(), cand.pitch()), expected)) weakMatch = cand;
    }
    return weakMatch;
  }

  private static boolean isRobustMatch(
    ClientPlayerEntity player, Hand hand, ItemStack stack, BlockHitResult hit,
    BlockState expected, float yaw, float pitch, float margin
  ) {
    if (!matchesOrientation(simulate(player, hand, stack, hit, yaw, pitch), expected)) return false;
    float pUp = MathHelper.clamp(pitch - margin, -89.5f, 89.5f);
    float pDn = MathHelper.clamp(pitch + margin, -89.5f, 89.5f);
    return matchesOrientation(simulate(player, hand, stack, hit, yaw - margin, pitch), expected)
      && matchesOrientation(simulate(player, hand, stack, hit, yaw + margin, pitch), expected)
      && matchesOrientation(simulate(player, hand, stack, hit, yaw, pUp), expected)
      && matchesOrientation(simulate(player, hand, stack, hit, yaw, pDn), expected);
  }
}
