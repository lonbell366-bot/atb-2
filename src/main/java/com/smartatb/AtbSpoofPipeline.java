package com.smartatb;

import com.smartatb.AtbCore.HumanDelay;
import com.smartatb.AtbLitematica.LayerPlanner;
import com.smartatb.mixin.BlockItemInvoker;
import net.minecraft.block.AbstractRailBlock;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.HopperBlock;
import net.minecraft.block.PillarBlock;
import net.minecraft.block.TorchBlock;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.network.PlayerListEntry;
import net.minecraft.entity.Entity;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemPlacementContext;
import net.minecraft.item.ItemStack;
import net.minecraft.state.property.Properties;
import net.minecraft.state.property.Property;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.StringIdentifiable;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

public final class AtbSpoofPipeline {

  public interface SlotSyncAccessor {
    void smartatb$syncSelectedSlot();
  }

  public record RotTarget(float yaw, float pitch) {}
  public enum ConfirmOutcome { NONE, CONFIRMED, REVERTED, MISMATCH }
  private enum OrientationProfile { NONE, FACE_ONLY, HORIZONTAL_4, FULL_6, ORIENTATION_12, ROTATION_16, GENERIC_FALLBACK }

  private static final class PendingPlace {
    final ClientPlayerEntity player;
    final Hand hand;
    final BlockHitResult hit;
    final RotTarget rot;
    final BlockPos targetPos;
    final BlockState expectedState;
    final boolean isFluid;
    final HumanDelay delay;
    final Runnable onFinished;
    boolean spoofVerified = false;
    int waitTicks = 0;

    PendingPlace(
      ClientPlayerEntity player, Hand hand, BlockHitResult hit, RotTarget rot,
      BlockPos targetPos, BlockState expectedState, boolean isFluid,
      HumanDelay delay, Runnable onFinished
    ) {
      this.player = player; this.hand = hand; this.hit = hit; this.rot = rot;
      this.targetPos = targetPos != null ? targetPos.toImmutable() : null;
      this.expectedState = expectedState;
      this.isFluid = isFluid; this.delay = delay; this.onFinished = onFinished;
    }
  }

  private static final Set<String> ORIENTATION_PROPS = Set.of(
    "facing", "axis", "rotation", "half", "type", "face", "hinge", "orientation", "attachment", "vertical_direction", "shape"
  );
  private static final float[] CARDINAL_YAWS = {0f, 90f, 180f, -90f};
  private static final float[] FALLBACK_PITCHES = {0f, 30f, -30f, 65f, -65f, 89f, -89f};

  private static PendingPlace pending = null;
  private static volatile boolean replaying = false;

  private static volatile float wireYaw = Float.NaN;
  private static volatile float wirePitch = Float.NaN;
  private static volatile float lastPlacedWireYaw = Float.NaN;
  private static volatile float lastPlacedWirePitch = Float.NaN;
  private static volatile boolean lastPlaceUsedSpoof = false;

  private static volatile BlockPos trackedPos = null;
  private static volatile BlockState trackedExpected = null;
  private static volatile boolean trackedFluid = false;
  private static volatile long trackedAtMs = 0L;
  private static volatile ConfirmOutcome lastOutcome = ConfirmOutcome.NONE;
  private static volatile BlockState lastServerState = null;
  private static volatile long cooldownUntilMs = 0L;
  private static volatile int consecutiveRejections = 0;

  private AtbSpoofPipeline() {}

  public static boolean isBusy() { return pending != null; }
  public static boolean isReplaying() { return replaying; }
  public static boolean isCoolingDown() { return System.currentTimeMillis() < cooldownUntilMs; }
  public static ConfirmOutcome getLastOutcome() { return lastOutcome; }
  public static BlockState getLastServerState() { return lastServerState; }
  public static long getTrackedAtMs() { return trackedAtMs; }
  public static int getConsecutiveRejections() { return consecutiveRejections; }

  public static void recordConfirmed() { consecutiveRejections = 0; }

  public static void recordGhostBackoff() {
    consecutiveRejections = Math.min(8, consecutiveRejections + 1);
    long waitMs = Math.min(1400L, 260L + consecutiveRejections * 200L);
    cooldownUntilMs = Math.max(cooldownUntilMs, System.currentTimeMillis() + waitMs);
  }

  public static boolean isWireSyncedWithPlayer(ClientPlayerEntity player) {
    if (player == null || Float.isNaN(wireYaw) || Float.isNaN(wirePitch)) return false;
    return Math.abs(MathHelper.wrapDegrees(wireYaw - player.getYaw())) < 0.65f
      && Math.abs(wirePitch - player.getPitch()) < 0.65f;
  }

  public static boolean wasWireMatched(float targetYaw, float targetPitch) {
    if (Float.isNaN(wireYaw) || Float.isNaN(wirePitch)) return false;
    return Math.abs(MathHelper.wrapDegrees(wireYaw - targetYaw)) < 0.5f
      && Math.abs(wirePitch - targetPitch) < 0.5f;
  }

  public static String getWireDebug() {
    if (Float.isNaN(lastPlacedWireYaw) || Float.isNaN(lastPlacedWirePitch)) return "";
    return " [" + (lastPlaceUsedSpoof ? "S" : "R")
      + " " + Math.round(MathHelper.wrapDegrees(lastPlacedWireYaw))
      + "," + Math.round(lastPlacedWirePitch) + "]";
  }

  public static void reset() {
    pending = null; replaying = false;
    consecutiveRejections = 0; cooldownUntilMs = 0L;
    clearTracking();
  }

  public static void clearTracking() {
    trackedPos = null; trackedExpected = null; trackedFluid = false;
    trackedAtMs = 0L; lastOutcome = ConfirmOutcome.NONE; lastServerState = null;
  }

  public static void recordServerRotation(float yaw, float pitch) {
    if (Float.isNaN(wireYaw) || Float.isNaN(wirePitch)) { wireYaw = yaw; wirePitch = pitch; }
  }

  public static void onWireRotationSent(float sentYaw, float sentPitch) {
    wireYaw = sentYaw; wirePitch = sentPitch;
  }

  public static boolean isWireAimedAtFace(ClientPlayerEntity player, BlockHitResult hit) {
    if (player == null || hit == null || Float.isNaN(wireYaw) || Float.isNaN(wirePitch)) return false;
    MinecraftClient mc = MinecraftClient.getInstance();
    if (mc == null || mc.world == null) return false;
    Vec3d eye = player.getEyePos();
    float f = wirePitch * ((float) Math.PI / 180.0F), g = -wireYaw * ((float) Math.PI / 180.0F);
    float h = MathHelper.cos(g), i = MathHelper.sin(g), j = MathHelper.cos(f), k = MathHelper.sin(f);
    Vec3d end = eye.add(new Vec3d(i * j, -k, h * j).multiply(4.6));
    BlockHitResult res = mc.world.raycast(
      new RaycastContext(eye, end, RaycastContext.ShapeType.OUTLINE, RaycastContext.FluidHandling.NONE, player)
    );
    return res.getType() == HitResult.Type.BLOCK
      && res.getBlockPos().equals(hit.getBlockPos())
      && res.getSide() == hit.getSide();
  }

  public static void trackPlacedBlock(BlockPos pos, BlockState expected, boolean isFluid) {
    trackedPos = (pos != null) ? pos.toImmutable() : null;
    trackedExpected = expected; trackedFluid = isFluid;
    trackedAtMs = System.currentTimeMillis();
    lastPlacedWireYaw = wireYaw; lastPlacedWirePitch = wirePitch;
    lastPlaceUsedSpoof = replaying;
    lastOutcome = ConfirmOutcome.NONE; lastServerState = null;
  }

  public static void onServerBlockUpdate(BlockPos pos, BlockState serverState) {
    BlockPos tp = trackedPos; BlockState exp = trackedExpected;
    if (tp == null || exp == null || !tp.equals(pos)) return;
    lastServerState = serverState;
    if (LayerPlanner.isStepComplete(serverState, exp, trackedFluid)) {
      lastOutcome = ConfirmOutcome.CONFIRMED; consecutiveRejections = 0; return;
    }
    if (!serverState.getFluidState().isEmpty() && (System.currentTimeMillis() - trackedAtMs) < 75L) return;
    if (serverState.isAir() || serverState.isReplaceable()) {
      lastOutcome = ConfirmOutcome.REVERTED; recordGhostBackoff();
    } else {
      lastOutcome = ConfirmOutcome.MISMATCH;
      cooldownUntilMs = Math.max(cooldownUntilMs, System.currentTimeMillis() + 160L);
    }
  }

  public static boolean needsOrientation(BlockState state) { return classify(state) != OrientationProfile.NONE; }
  public static boolean isFaceOnly(BlockState state) { return classify(state) == OrientationProfile.FACE_ONLY; }

  public static boolean prefersLegitStandSpot(BlockState state) {
    OrientationProfile p = classify(state);
    return p != OrientationProfile.NONE && p != OrientationProfile.FACE_ONLY;
  }

  public static boolean isHorizontalFull6(BlockState s) {
    if (s == null || !s.contains(Properties.FACING)) return false;
    return s.get(Properties.FACING).getAxis().isHorizontal();
  }

  public static String getPropValByName(BlockState s, String propName) {
    if (s == null || propName == null) return null;
    for (Property<?> p : s.getProperties()) {
      if (propName.equals(p.getName())) return propVal(s, p);
    }
    return null;
  }

  public static void syncSlot(MinecraftClient client) {
    if (client != null && client.interactionManager instanceof SlotSyncAccessor acc) {
      acc.smartatb$syncSelectedSlot();
    }
  }

  public static long getPlayerPingMs(MinecraftClient client) {
    if (client == null || client.player == null || client.getNetworkHandler() == null) return 150L;
    PlayerListEntry entry = client.getNetworkHandler().getPlayerListEntry(client.player.getUuid());
    return entry == null ? 150L : MathHelper.clamp(entry.getLatency(), 40, 600);
  }

  public static float alignYawNear(float referenceYaw, float targetYaw) {
    return referenceYaw + MathHelper.wrapDegrees(targetYaw - referenceYaw);
  }

  public static RotTarget peekSpoofRotation() {
    PendingPlace p = pending;
    return (p == null || p.spoofVerified) ? null : p.rot;
  }

  public static void onMovementPacketSent(boolean verified) {
    PendingPlace p = pending;
    if (p == null) return;
    if (verified) { p.spoofVerified = true; return; }
    if (++p.waitTicks > 4) pending = null;
  }

  public static boolean placeWithInstantSpoof(
    MinecraftClient client, ClientPlayerEntity player, Hand hand, BlockHitResult hit,
    RotTarget rot, BlockPos targetPos, BlockState expectedState, boolean isFluid,
    HumanDelay delay, Runnable onFinished
  ) {
    if (client == null || player == null || hit == null || rot == null) return false;
    enqueue(player, hand, hit, rot, targetPos, expectedState, isFluid, delay, onFinished);
    return true;
  }

  public static void enqueue(
    ClientPlayerEntity player, Hand hand, BlockHitResult hit, RotTarget rot,
    BlockPos targetPos, BlockState expectedState, boolean isFluid,
    HumanDelay delay, Runnable onFinished
  ) {
    pending = new PendingPlace(player, hand, hit, rot, targetPos, expectedState, isFluid, delay, onFinished);
  }

  public static void onStartClientTick(MinecraftClient client) {
    PendingPlace p = pending;
    if (p == null) return;
    if (client.player == null || client.world == null || client.interactionManager == null
      || client.getNetworkHandler() == null || client.currentScreen != null
      || !client.player.isAlive() || p.player != client.player) {
      pending = null; return;
    }
    if (!p.spoofVerified) { if (++p.waitTicks > 5) pending = null; return; }
    if (!wasWireMatched(p.rot.yaw(), p.rot.pitch())) { p.spoofVerified = false; if (++p.waitTicks > 5) pending = null; return; }
    if (!p.isFluid && p.targetPos != null && !client.world.getBlockState(p.targetPos).isReplaceable()) { pending = null; return; }

    pending = null;
    ClientPlayerEntity player = client.player;
    Entity ent = player;
    float origYaw = player.getYaw(), origPitch = player.getPitch();
    float origLastYaw = ent.lastYaw, origLastPitch = ent.lastPitch;
    float origHead = player.headYaw;

    replaying = true;
    AtbEasyPlace.internalPlacing = true;
    try {
      syncSlot(client);
      float sy = alignYawNear(origYaw, p.rot.yaw()), sp = p.rot.pitch();
      player.setYaw(sy); player.setPitch(sp);
      ent.lastYaw = sy; ent.lastPitch = sp;
      player.headYaw = sy;

      if (p.targetPos != null && p.expectedState != null) {
        trackPlacedBlock(p.targetPos, p.expectedState, p.isFluid);
      }

      ActionResult res = client.interactionManager.interactBlock(player, p.hand, p.hit);
      if (p.isFluid && !res.isAccepted()) res = client.interactionManager.interactItem(player, p.hand);
      if (res.isAccepted()) {
        player.swingHand(p.hand);
        cooldownUntilMs = Math.max(cooldownUntilMs, System.currentTimeMillis() + 110L);
      } else {
        recordGhostBackoff();
      }
      if (p.delay != null) p.delay.markActed(HumanDelay.ActionType.PLACE_BLOCK);
      if (p.onFinished != null) p.onFinished.run();
    } finally {
      player.setYaw(origYaw); player.setPitch(origPitch);
      ent.lastYaw = origLastYaw; ent.lastPitch = origLastPitch;
      player.headYaw = origHead;
      AtbEasyPlace.internalPlacing = false;
      replaying = false;
    }
  }
  public static BlockState simulate(
    ClientPlayerEntity player, Hand hand, ItemStack stack, BlockHitResult hit, float testYaw, float testPitch
  ) {
    if (player == null || stack == null || !(stack.getItem() instanceof BlockItem blockItem)) return null;
    Entity ent = player;
    float origYaw = player.getYaw(), origPitch = player.getPitch();
    float origLastYaw = ent.lastYaw, origLastPitch = ent.lastPitch;
    float origHead = player.headYaw, origLastHead = player.lastHeadYaw, origBody = player.bodyYaw;
    try {
      float p = MathHelper.clamp(testPitch, -90.0f, 90.0f);
      player.setYaw(testYaw); player.setPitch(p);
      ent.lastYaw = testYaw; ent.lastPitch = p;
      player.headYaw = testYaw; player.lastHeadYaw = testYaw; player.bodyYaw = testYaw;

      ItemPlacementContext rawCtx = new ItemPlacementContext(player, hand, stack, hit);
      ItemPlacementContext ctx = blockItem.getPlacementContext(rawCtx);
      if (ctx == null) return null;
      return ((BlockItemInvoker) blockItem).smartatb$getPlacementState(ctx);
    } catch (Throwable ignored) {
      return null;
    } finally {
      player.setYaw(origYaw); player.setPitch(origPitch);
      ent.lastYaw = origLastYaw; ent.lastPitch = origLastPitch;
      player.headYaw = origHead; player.lastHeadYaw = origLastHead; player.bodyYaw = origBody;
    }
  }

  public static boolean matchesOrientation(BlockState actual, BlockState expected) {
    if (actual == null || expected == null || actual.getBlock() != expected.getBlock()) return false;
    boolean isRail = expected.getBlock() instanceof AbstractRailBlock;
    for (Property<?> prop : expected.getProperties()) {
      String name = prop.getName();
      if (!ORIENTATION_PROPS.contains(name)) continue;
      if ("shape".equals(name)) {
        if (!isRail) continue;
        String val = propVal(expected, prop);
        if (!"north_south".equals(val) && !"east_west".equals(val)) continue;
      }
      if (!actual.contains(prop) || !propVal(actual, prop).equals(propVal(expected, prop))) return false;
    }
    return true;
  }

  private static String propVal(BlockState state, Property<?> prop) {
    Object v = state.get(prop);
    return (v instanceof StringIdentifiable si) ? si.asString() : String.valueOf(v);
  }

  public static boolean isAngleRobust(
    ClientPlayerEntity player, Hand hand, ItemStack stack, BlockHitResult hit,
    BlockState expected, float yaw, float pitch, float margin
  ) {
    if (classify(expected) == OrientationProfile.FACE_ONLY) {
      return matchesOrientation(simulate(player, hand, stack, hit, yaw, pitch), expected);
    }
    if (isHorizontalFull6(expected) && Math.abs(pitch) > 38.0f) return false;
    return isRobustMatch(player, hand, stack, hit, expected, yaw, pitch, Math.max(margin, 3.0f));
  }

  public static boolean isCurrentViewRobust(
    ClientPlayerEntity player, Hand hand, ItemStack stack, BlockHitResult hit, BlockState expected, float margin
  ) {
    if (classify(expected) == OrientationProfile.FACE_ONLY) {
      return matchesOrientation(simulate(player, hand, stack, hit, player.getYaw(), player.getPitch()), expected);
    }
    if (isHorizontalFull6(expected) && Math.abs(player.getPitch()) > 38.0f) return false;
    return isRobustMatch(player, hand, stack, hit, expected, player.getYaw(), player.getPitch(), Math.max(margin, 3.0f));
  }

  public static boolean isServerViewRobust(
    ClientPlayerEntity player, Hand hand, ItemStack stack, BlockHitResult hit, BlockState expected, float margin
  ) {
    if (Float.isNaN(wireYaw) || Float.isNaN(wirePitch) || !isWireAimedAtFace(player, hit)) return false;
    if (classify(expected) == OrientationProfile.FACE_ONLY) {
      return matchesOrientation(simulate(player, hand, stack, hit, player.getYaw(), player.getPitch()), expected);
    }
    if (isHorizontalFull6(expected) && (Math.abs(player.getPitch()) > 38.0f || Math.abs(wirePitch) > 38.0f)) return false;
    float m = Math.max(margin, 3.0f);
    return isRobustMatch(player, hand, stack, hit, expected, player.getYaw(), player.getPitch(), m)
      && isRobustMatch(player, hand, stack, hit, expected, wireYaw, wirePitch, m);
  }

  public static RotTarget solveForPlayer(
    ClientPlayerEntity player, Hand hand, ItemStack stack, BlockHitResult hit, BlockState expected
  ) {
    float curYaw = player.getYaw(), curPitch = player.getPitch();
    OrientationProfile prof = classify(expected);
    if (prof == OrientationProfile.NONE || prof == OrientationProfile.FACE_ONLY) {
      return matchesOrientation(simulate(player, hand, stack, hit, curYaw, curPitch), expected)
        ? new RotTarget(curYaw, curPitch) : null;
    }
    if (prof == OrientationProfile.FULL_6 && isHorizontalFull6(expected)) {
      for (float y : CARDINAL_YAWS) {
        float ay = alignYawNear(curYaw, y);
        if (isRobustMatch(player, hand, stack, hit, expected, ay, 0.0f, 4.0f)) return new RotTarget(ay, 0.0f);
      }
    }
    for (RotTarget cand : generateCandidates(prof, curYaw, curPitch)) {
      if (isRobustMatch(player, hand, stack, hit, expected, cand.yaw(), cand.pitch(), 3.0f)) return cand;
    }
    if (prof != OrientationProfile.GENERIC_FALLBACK) {
      for (RotTarget cand : generateCandidates(OrientationProfile.GENERIC_FALLBACK, curYaw, curPitch)) {
        if (isRobustMatch(player, hand, stack, hit, expected, cand.yaw(), cand.pitch(), 2.0f)) return cand;
      }
    }
    return null;
  }

  private static OrientationProfile classify(BlockState s) {
    if (s == null) return OrientationProfile.NONE;
    Block b = s.getBlock();
    if ("wall".equals(getPropValByName(s, "face"))) {
      return OrientationProfile.FACE_ONLY;
    }
    if (b instanceof HopperBlock || s.contains(Properties.HOPPER_FACING)
      || b instanceof TorchBlock || b instanceof PillarBlock
      || s.isOf(Blocks.REDSTONE_WALL_TORCH) || s.isOf(Blocks.REDSTONE_TORCH)
      || s.isOf(Blocks.WALL_TORCH) || s.isOf(Blocks.TORCH)
      || s.isOf(Blocks.SOUL_WALL_TORCH) || s.isOf(Blocks.SOUL_TORCH)
      || s.isOf(Blocks.LADDER) || s.isOf(Blocks.TRIPWIRE_HOOK)
      || s.isOf(Blocks.END_ROD) || s.isOf(Blocks.LIGHTNING_ROD)) {
      return OrientationProfile.FACE_ONLY;
    }
    if (s.contains(Properties.ORIENTATION)) return OrientationProfile.ORIENTATION_12;
    if (s.contains(Properties.ROTATION)) return OrientationProfile.ROTATION_16;
    if (s.contains(Properties.FACING) || s.contains(Properties.VERTICAL_DIRECTION)) return OrientationProfile.FULL_6;
    if (s.contains(Properties.HORIZONTAL_FACING)) return OrientationProfile.HORIZONTAL_4;
    for (Property<?> p : s.getProperties()) if ("axis".equals(p.getName()) || "shape".equals(p.getName())) return OrientationProfile.HORIZONTAL_4;
    for (Property<?> p : s.getProperties()) if (ORIENTATION_PROPS.contains(p.getName())) return OrientationProfile.GENERIC_FALLBACK;
    return OrientationProfile.NONE;
  }

  private static List<RotTarget> generateCandidates(OrientationProfile prof, float curYaw, float curPitch) {
    List<RotTarget> list = new ArrayList<>(44);
    float nearP = MathHelper.clamp(curPitch, -25f, 25f);
    list.add(new RotTarget(curYaw, curPitch));
    switch (prof) {
      case NONE, FACE_ONLY -> {}
      case HORIZONTAL_4 -> {
        for (float y : CARDINAL_YAWS) {
          float ay = alignYawNear(curYaw, y);
          list.add(new RotTarget(ay, curPitch));
          list.add(new RotTarget(ay, nearP));
          list.add(new RotTarget(ay, 0f));
        }
      }
      case FULL_6 -> {
        for (float y : CARDINAL_YAWS) { float ay = alignYawNear(curYaw, y); list.add(new RotTarget(ay, 0f)); list.add(new RotTarget(ay, nearP)); }
        list.add(new RotTarget(curYaw, -89f)); list.add(new RotTarget(curYaw, 89f));
        list.add(new RotTarget(curYaw, -65f)); list.add(new RotTarget(curYaw, 65f));
      }
      case ORIENTATION_12 -> { for (float y : CARDINAL_YAWS) { float ay = alignYawNear(curYaw, y); list.add(new RotTarget(ay, 0f)); list.add(new RotTarget(ay, -89f)); list.add(new RotTarget(ay, 89f)); } }
      case ROTATION_16 -> { for (int i = 0; i < 16; i++) list.add(new RotTarget(alignYawNear(curYaw, MathHelper.wrapDegrees(i * 22.5f)), nearP)); }
      case GENERIC_FALLBACK -> {
        for (float y : CARDINAL_YAWS) { float ay = alignYawNear(curYaw, y); for (float p : FALLBACK_PITCHES) list.add(new RotTarget(ay, p)); }
        for (int i = 0; i < 8; i++) list.add(new RotTarget(alignYawNear(curYaw, MathHelper.wrapDegrees(i * 45f)), 0f));
      }
    }
    list.sort(Comparator.comparingDouble(c -> Math.abs(MathHelper.wrapDegrees(c.yaw() - curYaw)) + Math.abs(c.pitch() - curPitch)));
    return list;
  }

  private static boolean isRobustMatch(
    ClientPlayerEntity player, Hand hand, ItemStack stack, BlockHitResult hit,
    BlockState expected, float yaw, float pitch, float margin
  ) {
    if (!matchesOrientation(simulate(player, hand, stack, hit, yaw, pitch), expected)) return false;
    if (margin <= 0f) return true;
    float pUp = MathHelper.clamp(pitch - margin, -90.0f, 90.0f);
    float pDn = MathHelper.clamp(pitch + margin, -90.0f, 90.0f);
    return matchesOrientation(simulate(player, hand, stack, hit, yaw + margin, pitch), expected)
      && matchesOrientation(simulate(player, hand, stack, hit, yaw - margin, pitch), expected)
      && matchesOrientation(simulate(player, hand, stack, hit, yaw, pDn), expected)
      && matchesOrientation(simulate(player, hand, stack, hit, yaw, pUp), expected);
  }
}
