package com.smartatb;

import com.smartatb.AtbCore.HumanDelay;
import com.smartatb.AtbLitematica.LayerPlanner;
import com.smartatb.mixin.BlockItemInvoker;
import net.minecraft.block.AbstractRailBlock;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.HopperBlock;
import net.minecraft.block.LadderBlock;
import net.minecraft.block.RodBlock;
import net.minecraft.block.TripwireHookBlock;
import net.minecraft.block.WallTorchBlock;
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

  private enum Stage { ROTATING_TO_TARGET, WAIT_WIRE_SYNC, RETURNING }
  private enum OrientationProfile { NONE, HORIZONTAL_4, FULL_6, ORIENTATION_12, ROTATION_16, GENERIC_FALLBACK }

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
    final boolean restoreCamera;
    final float origYaw;
    final float origPitch;
    Stage stage = Stage.ROTATING_TO_TARGET;
    int ticks = 0;

    PendingPlace(
      ClientPlayerEntity player, Hand hand, BlockHitResult hit, RotTarget rot,
      BlockPos targetPos, BlockState expectedState, boolean isFluid,
      HumanDelay delay, Runnable onFinished, boolean restoreCamera
    ) {
      this.player = player; this.hand = hand; this.hit = hit; this.rot = rot;
      this.targetPos = targetPos != null ? targetPos.toImmutable() : null;
      this.expectedState = expectedState;
      this.isFluid = isFluid; this.delay = delay; this.onFinished = onFinished;
      this.restoreCamera = restoreCamera;
      this.origYaw = player.getYaw();
      this.origPitch = player.getPitch();
    }
  }

  private static final Set<String> ORIENTATION_PROPS = Set.of(
    "facing", "axis", "rotation", "half", "type", "face", "hinge", "orientation", "attachment", "vertical_direction", "shape"
  );
  private static final float[] CARDINAL_YAWS = {0f, 90f, 180f, -90f};
  private static final float[] FALLBACK_PITCHES = {0f, 25f, -25f, -89f, 89f, -65f, 65f};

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

  private AtbSpoofPipeline() {}

  public static boolean isBusy() { return pending != null; }
  public static boolean isReplaying() { return replaying; }
  public static boolean isCoolingDown() { return System.currentTimeMillis() < cooldownUntilMs; }
  public static ConfirmOutcome getLastOutcome() { return lastOutcome; }
  public static BlockState getLastServerState() { return lastServerState; }
  public static long getTrackedAtMs() { return trackedAtMs; }

  public static boolean isWireSyncedWithPlayer(ClientPlayerEntity player) {
    if (player == null || Float.isNaN(wireYaw) || Float.isNaN(wirePitch)) return false;
    return Math.abs(MathHelper.wrapDegrees(wireYaw - player.getYaw())) < 0.85f
      && Math.abs(wirePitch - player.getPitch()) < 0.85f;
  }

  public static String getWireDebug() {
    if (Float.isNaN(lastPlacedWireYaw) || Float.isNaN(lastPlacedWirePitch)) return "";
    return " [" + (lastPlaceUsedSpoof ? "G" : "R")
      + " " + Math.round(MathHelper.wrapDegrees(lastPlacedWireYaw))
      + "," + Math.round(lastPlacedWirePitch) + "]";
  }

  public static void reset() {
    pending = null;
    replaying = false;
    clearTracking();
  }

  public static void clearTracking() {
    trackedPos = null;
    trackedExpected = null;
    trackedFluid = false;
    trackedAtMs = 0L;
    lastOutcome = ConfirmOutcome.NONE;
    lastServerState = null;
  }

  public static void recordServerRotation(float yaw, float pitch) {
    if (Float.isNaN(wireYaw) || Float.isNaN(wirePitch)) {
      wireYaw = yaw;
      wirePitch = pitch;
    }
  }

  public static void onWireRotationSent(float sentYaw, float sentPitch) {
    wireYaw = sentYaw;
    wirePitch = sentPitch;
  }

  private static boolean wireMatches(RotTarget rot) {
    if (rot == null || Float.isNaN(wireYaw) || Float.isNaN(wirePitch)) return false;
    return Math.abs(MathHelper.wrapDegrees(wireYaw - rot.yaw())) < 1.5f
      && Math.abs(wirePitch - rot.pitch()) < 1.5f;
  }

  public static boolean isWireAimedAtFace(ClientPlayerEntity player, BlockHitResult hit) {
    if (player == null || hit == null || Float.isNaN(wireYaw) || Float.isNaN(wirePitch)) return false;
    MinecraftClient mc = MinecraftClient.getInstance();
    if (mc == null || mc.world == null) return false;
    Vec3d eye = player.getEyePos();
    float f = wirePitch * ((float) Math.PI / 180.0F);
    float g = -wireYaw * ((float) Math.PI / 180.0F);
    float h = MathHelper.cos(g);
    float i = MathHelper.sin(g);
    float j = MathHelper.cos(f);
    float k = MathHelper.sin(f);
    Vec3d dir = new Vec3d(i * j, -k, h * j);
    Vec3d end = eye.add(dir.multiply(4.6));
    BlockHitResult res = mc.world.raycast(
      new RaycastContext(eye, end, RaycastContext.ShapeType.OUTLINE, RaycastContext.FluidHandling.NONE, player)
    );
    return res.getType() == HitResult.Type.BLOCK
      && res.getBlockPos().equals(hit.getBlockPos())
      && res.getSide() == hit.getSide();
  }

  public static void trackPlacedBlock(BlockPos pos, BlockState expected, boolean isFluid) {
    trackedPos = (pos != null) ? pos.toImmutable() : null;
    trackedExpected = expected;
    trackedFluid = isFluid;
    trackedAtMs = System.currentTimeMillis();
    lastPlacedWireYaw = wireYaw;
    lastPlacedWirePitch = wirePitch;
    lastPlaceUsedSpoof = replaying;
    lastOutcome = ConfirmOutcome.NONE;
    lastServerState = null;
  }

  public static void onServerBlockUpdate(BlockPos pos, BlockState serverState) {
    BlockPos tp = trackedPos;
    BlockState exp = trackedExpected;
    if (tp == null || exp == null || !tp.equals(pos)) return;

    lastServerState = serverState;
    if (LayerPlanner.isStepComplete(serverState, exp, trackedFluid)) {
      lastOutcome = ConfirmOutcome.CONFIRMED;
      return;
    }
    if (!serverState.getFluidState().isEmpty() && (System.currentTimeMillis() - trackedAtMs) < 65L) {
      return;
    }
    if (serverState.isAir() || serverState.isReplaceable()) {
      lastOutcome = ConfirmOutcome.REVERTED;
      cooldownUntilMs = Math.max(cooldownUntilMs, System.currentTimeMillis() + 220L);
    } else {
      lastOutcome = ConfirmOutcome.MISMATCH;
      cooldownUntilMs = Math.max(cooldownUntilMs, System.currentTimeMillis() + 150L);
    }
  }

  public static boolean needsOrientation(BlockState state) {
    return classify(state) != OrientationProfile.NONE;
  }

  public static boolean prefersLegitStandSpot(BlockState state) {
    if (state == null) return false;
    Block b = state.getBlock();
    if (b instanceof HopperBlock || b instanceof WallTorchBlock || b instanceof LadderBlock
      || b instanceof TripwireHookBlock || b instanceof RodBlock) {
      return false;
    }
    if (AtbEasyPlace.needsLookUp(state)) return false;
    if (state.contains(Properties.ORIENTATION)) {
      return state.get(Properties.ORIENTATION).getFacing().getAxis().isHorizontal();
    }
    if (state.contains(Properties.FACING)) {
      return state.get(Properties.FACING).getAxis().isHorizontal();
    }
    return state.contains(Properties.HORIZONTAL_FACING) || state.contains(Properties.ROTATION);
  }

  public static void syncSlot(MinecraftClient client) {
    if (client != null && client.interactionManager instanceof SlotSyncAccessor acc) {
      acc.smartatb$syncSelectedSlot();
    }
  }

  public static long getPlayerPingMs(MinecraftClient client) {
    if (client == null || client.player == null || client.getNetworkHandler() == null) return 150L;
    PlayerListEntry entry = client.getNetworkHandler().getPlayerListEntry(client.player.getUuid());
    if (entry == null) return 150L;
    return MathHelper.clamp(entry.getLatency(), 40, 600);
  }

  public static float alignYawNear(float referenceYaw, float targetYaw) {
    return referenceYaw + MathHelper.wrapDegrees(targetYaw - referenceYaw);
  }

  public static void enqueue(
    ClientPlayerEntity player, Hand hand, BlockHitResult hit, RotTarget rot,
    BlockPos targetPos, BlockState expectedState, boolean isFluid,
    HumanDelay delay, Runnable onFinished
  ) {
    enqueue(player, hand, hit, rot, targetPos, expectedState, isFluid, delay, onFinished, false);
  }

  public static void enqueue(
    ClientPlayerEntity player, Hand hand, BlockHitResult hit, RotTarget rot,
    BlockPos targetPos, BlockState expectedState, boolean isFluid,
    HumanDelay delay, Runnable onFinished, boolean restoreCamera
  ) {
    PendingPlace p = new PendingPlace(player, hand, hit, rot, targetPos, expectedState, isFluid, delay, onFinished, restoreCamera);
    pending = p;
    MinecraftClient mc = MinecraftClient.getInstance();
    if (mc != null && player != null) {
      if (stepGcdToward(mc, player, rot.yaw(), rot.pitch(), 55.0f, 52.0f)) {
        p.stage = Stage.WAIT_WIRE_SYNC;
      }
    }
  }

  private static boolean stepGcdToward(
    MinecraftClient client, ClientPlayerEntity player,
    float targetYaw, float targetPitch, float maxYawStep, float maxPitchStep
  ) {
    double sens = client.options.getMouseSensitivity().getValue();
    double f = sens * 0.6 + 0.2;
    double gcd = Math.max(0.005, f * f * f * 1.2);

    float dyaw = MathHelper.wrapDegrees(targetYaw - player.getYaw());
    float clampedPitch = MathHelper.clamp(targetPitch, -89.4f, 89.4f);
    float dpitch = clampedPitch - player.getPitch();

    boolean yawDone = Math.abs(dyaw) <= maxYawStep;
    boolean pitchDone = Math.abs(dpitch) <= maxPitchStep;

    float stepY = MathHelper.clamp(dyaw, -maxYawStep, maxYawStep);
    float stepP = MathHelper.clamp(dpitch, -maxPitchStep, maxPitchStep);

    float qY = (float) (Math.round(stepY / gcd) * gcd);
    float qP = (float) (Math.round(stepP / gcd) * gcd);

    if (Math.abs(dyaw) > gcd && Math.abs(qY) < gcd) qY = (float) (Math.signum(dyaw) * gcd);
    if (Math.abs(dpitch) > gcd && Math.abs(qP) < gcd) qP = (float) (Math.signum(dpitch) * gcd);

    player.setYaw(player.getYaw() + qY);
    player.setPitch(MathHelper.clamp(player.getPitch() + qP, -89.4f, 89.4f));

    return yawDone && pitchDone
      && Math.abs(MathHelper.wrapDegrees(targetYaw - player.getYaw())) < 1.2f
      && Math.abs(clampedPitch - player.getPitch()) < 1.2f;
  }

  public static void onStartClientTick(MinecraftClient client) {
    PendingPlace p = pending;
    if (p == null) return;
    if (client.player == null || client.world == null || client.interactionManager == null
      || client.getNetworkHandler() == null || client.currentScreen != null
      || !client.player.isAlive() || p.player != client.player) {
      pending = null;
      return;
    }

    if (++p.ticks > 14) {
      pending = null;
      AtbDiagnostics.warn("SPOOF_TIMEOUT", "Het thoi gian xoay EasyPlace", p.hit.getBlockPos());
      return;
    }

    ClientPlayerEntity player = client.player;
    if (p.stage == Stage.ROTATING_TO_TARGET) {
      if (stepGcdToward(client, player, p.rot.yaw(), p.rot.pitch(), 55.0f, 52.0f)) {
        p.stage = Stage.WAIT_WIRE_SYNC;
      }
      return;
    }

    if (p.stage == Stage.WAIT_WIRE_SYNC) {
      if (!wireMatches(p.rot)) {
        stepGcdToward(client, player, p.rot.yaw(), p.rot.pitch(), 55.0f, 52.0f);
        return;
      }

      if (!p.isFluid && p.targetPos != null && !client.world.getBlockState(p.targetPos).isReplaceable()) {
        pending = null;
        return;
      }

      replaying = true;
      AtbEasyPlace.internalPlacing = true;
      try {
        syncSlot(client);
        if (p.targetPos != null && p.expectedState != null) {
          trackPlacedBlock(p.targetPos, p.expectedState, p.isFluid);
        }
        ActionResult res = client.interactionManager.interactBlock(player, p.hand, p.hit);
        if (p.isFluid && !res.isAccepted()) {
          res = client.interactionManager.interactItem(player, p.hand);
        }
        if (res.isAccepted()) {
          player.swingHand(p.hand);
          cooldownUntilMs = Math.max(cooldownUntilMs, System.currentTimeMillis() + 95L);
        } else {
          cooldownUntilMs = Math.max(cooldownUntilMs, System.currentTimeMillis() + 180L);
        }
        if (p.delay != null) p.delay.markActed(HumanDelay.ActionType.PLACE_BLOCK);
        if (p.onFinished != null) p.onFinished.run();
      } finally {
        AtbEasyPlace.internalPlacing = false;
        replaying = false;
      }

      if (p.restoreCamera) {
        p.stage = Stage.RETURNING;
        p.ticks = 0;
      } else {
        pending = null;
      }
      return;
    }

    if (p.stage == Stage.RETURNING) {
      if (stepGcdToward(client, player, p.origYaw, p.origPitch, 62.0f, 58.0f) || p.ticks > 6) {
        pending = null;
      }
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
      float p = MathHelper.clamp(testPitch, -89.5f, 89.5f);
      player.setYaw(testYaw);
      player.setPitch(p);
      ent.lastYaw = testYaw;
      ent.lastPitch = p;
      player.headYaw = testYaw;
      player.lastHeadYaw = testYaw;
      player.bodyYaw = testYaw;

      ItemPlacementContext rawCtx = new ItemPlacementContext(player, hand, stack, hit);
      ItemPlacementContext ctx = blockItem.getPlacementContext(rawCtx);
      if (ctx == null) return null;
      return ((BlockItemInvoker) blockItem).smartatb$getPlacementState(ctx);
    } catch (Throwable ignored) {
      return null;
    } finally {
      player.setYaw(origYaw);
      player.setPitch(origPitch);
      ent.lastYaw = origLastYaw;
      ent.lastPitch = origLastPitch;
      player.headYaw = origHead;
      player.lastHeadYaw = origLastHead;
      player.bodyYaw = origBody;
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
      if (!actual.contains(prop)) return false;
      if (!propVal(actual, prop).equals(propVal(expected, prop))) return false;
    }
    return true;
  }

  private static String propVal(BlockState state, Property<?> prop) {
    Object v = state.get(prop);
    if (v instanceof StringIdentifiable si) return si.asString();
    return String.valueOf(v);
  }

  private static boolean expectsHorizontalIn6Way(BlockState s) {
    if (s == null) return false;
    if (s.contains(Properties.FACING)) return s.get(Properties.FACING).getAxis().isHorizontal();
    if (s.contains(Properties.ORIENTATION)) return s.get(Properties.ORIENTATION).getFacing().getAxis().isHorizontal();
    return false;
  }

  public static boolean isAngleRobust(
    ClientPlayerEntity player, Hand hand, ItemStack stack, BlockHitResult hit,
    BlockState expected, float yaw, float pitch, float margin
  ) {
    boolean horiz6 = expectsHorizontalIn6Way(expected);
    if (horiz6 && Math.abs(pitch) > 39.0f) return false;
    float safeMargin = horiz6 ? Math.max(margin, 4.0f) : Math.max(margin, 2.5f);
    return isRobustMatch(player, hand, stack, hit, expected, yaw, pitch, safeMargin);
  }

  public static boolean isCurrentViewRobust(
    ClientPlayerEntity player, Hand hand, ItemStack stack, BlockHitResult hit, BlockState expected, float margin
  ) {
    if (Float.isNaN(wireYaw) || Float.isNaN(wirePitch)) return false;
    boolean horiz6 = expectsHorizontalIn6Way(expected);
    if (horiz6 && (Math.abs(player.getPitch()) > 39.0f || Math.abs(wirePitch) > 39.0f)) {
      return false;
    }
    float safeMargin = horiz6 ? Math.max(margin, 4.0f) : Math.max(margin, 2.5f);
    return isRobustMatch(player, hand, stack, hit, expected, player.getYaw(), player.getPitch(), safeMargin)
      && isRobustMatch(player, hand, stack, hit, expected, wireYaw, wirePitch, safeMargin);
  }

  public static boolean isServerViewRobust(
    ClientPlayerEntity player, Hand hand, ItemStack stack, BlockHitResult hit, BlockState expected, float margin
  ) {
    if (Float.isNaN(wireYaw) || Float.isNaN(wirePitch)) return false;
    boolean horiz6 = expectsHorizontalIn6Way(expected);
    if (horiz6 && (Math.abs(player.getPitch()) > 39.0f || Math.abs(wirePitch) > 39.0f)) {
      return false;
    }
    if (!isWireAimedAtFace(player, hit)) return false;
    float safeMargin = horiz6 ? Math.max(margin, 4.0f) : Math.max(margin, 2.5f);
    return isRobustMatch(player, hand, stack, hit, expected, player.getYaw(), player.getPitch(), safeMargin)
      && isRobustMatch(player, hand, stack, hit, expected, wireYaw, wirePitch, safeMargin);
  }

  public static RotTarget solveForPlayer(
    ClientPlayerEntity player, Hand hand, ItemStack stack, BlockHitResult hit, BlockState expected
  ) {
    float curYaw = player.getYaw(), curPitch = player.getPitch();
    OrientationProfile prof = classify(expected);

    if (isAngleRobust(player, hand, stack, hit, expected, curYaw, curPitch, 3.0f)) {
      return new RotTarget(curYaw, curPitch);
    }

    if (prof == OrientationProfile.ORIENTATION_12 && expected.contains(Properties.ORIENTATION)) {
      RotTarget direct = solveOrientation12Direct(curYaw, curPitch, expected);
      if (direct != null && isRobustMatch(player, hand, stack, hit, expected, direct.yaw(), direct.pitch(), 3.0f)) {
        return direct;
      }
    }

    List<RotTarget> cands = generateCandidates(prof, curYaw, curPitch);
    for (RotTarget cand : cands) {
      if (isRobustMatch(player, hand, stack, hit, expected, cand.yaw(), cand.pitch(), 3.0f)) {
        return cand;
      }
    }
    if (prof != OrientationProfile.GENERIC_FALLBACK) {
      for (RotTarget cand : generateCandidates(OrientationProfile.GENERIC_FALLBACK, curYaw, curPitch)) {
        if (isRobustMatch(player, hand, stack, hit, expected, cand.yaw(), cand.pitch(), 2.5f)) {
          return cand;
        }
      }
    }
    return null;
  }

  private static RotTarget solveOrientation12Direct(float curYaw, float curPitch, BlockState expected) {
    String[] parts = expected.get(Properties.ORIENTATION).asString().split("_");
    if (parts.length != 2) return null;
    String front = parts[0], top = parts[1];
    float nearHorizPitch = MathHelper.clamp(curPitch, -28f, 28f);
    return switch (front) {
      case "north" -> new RotTarget(alignYawNear(curYaw, 0f), nearHorizPitch);
      case "south" -> new RotTarget(alignYawNear(curYaw, 180f), nearHorizPitch);
      case "west" -> new RotTarget(alignYawNear(curYaw, -90f), nearHorizPitch);
      case "east" -> new RotTarget(alignYawNear(curYaw, 90f), nearHorizPitch);
      case "up" -> new RotTarget(alignYawNear(curYaw, yawForDirName(top)), 89f);
      case "down" -> new RotTarget(alignYawNear(curYaw, yawForOppositeDirName(top)), -89f);
      default -> null;
    };
  }

  private static float yawForDirName(String d) {
    return switch (d) {
      case "south" -> 0f;
      case "west" -> 90f;
      case "north" -> 180f;
      case "east" -> -90f;
      default -> 0f;
    };
  }

  private static float yawForOppositeDirName(String d) {
    return switch (d) {
      case "north" -> 0f;
      case "east" -> 90f;
      case "south" -> 180f;
      case "west" -> -90f;
      default -> 0f;
    };
  }

  private static OrientationProfile classify(BlockState s) {
    if (s == null) return OrientationProfile.NONE;
    if (s.contains(Properties.ORIENTATION)) return OrientationProfile.ORIENTATION_12;
    if (s.contains(Properties.ROTATION)) return OrientationProfile.ROTATION_16;
    if (s.contains(Properties.FACING) || s.contains(Properties.VERTICAL_DIRECTION)) return OrientationProfile.FULL_6;
    if (s.contains(Properties.HORIZONTAL_FACING) || s.contains(Properties.HOPPER_FACING)) return OrientationProfile.HORIZONTAL_4;
    for (Property<?> p : s.getProperties()) {
      if ("axis".equals(p.getName()) || "shape".equals(p.getName())) return OrientationProfile.HORIZONTAL_4;
    }
    for (Property<?> p : s.getProperties()) {
      if (ORIENTATION_PROPS.contains(p.getName())) return OrientationProfile.GENERIC_FALLBACK;
    }
    return OrientationProfile.NONE;
  }

  private static List<RotTarget> generateCandidates(OrientationProfile prof, float curYaw, float curPitch) {
    List<RotTarget> list = new ArrayList<>(40);
    float nearP = MathHelper.clamp(curPitch, -28f, 28f);
    switch (prof) {
      case NONE -> list.add(new RotTarget(curYaw, curPitch));
      case HORIZONTAL_4 -> {
        for (float y : CARDINAL_YAWS) {
          float ay = alignYawNear(curYaw, y);
          list.add(new RotTarget(ay, nearP));
          list.add(new RotTarget(ay, 0f));
        }
      }
      case FULL_6 -> {
        for (float y : CARDINAL_YAWS) {
          float ay = alignYawNear(curYaw, y);
          list.add(new RotTarget(ay, nearP));
          list.add(new RotTarget(ay, 0f));
        }
        list.add(new RotTarget(curYaw, -89f));
        list.add(new RotTarget(curYaw, 89f));
      }
      case ORIENTATION_12 -> {
        for (float y : CARDINAL_YAWS) {
          float ay = alignYawNear(curYaw, y);
          list.add(new RotTarget(ay, nearP));
          list.add(new RotTarget(ay, 0f));
          list.add(new RotTarget(ay, -89f));
          list.add(new RotTarget(ay, 89f));
        }
      }
      case ROTATION_16 -> {
        for (int i = 0; i < 16; i++) {
          list.add(new RotTarget(alignYawNear(curYaw, MathHelper.wrapDegrees(i * 22.5f)), nearP));
        }
      }
      case GENERIC_FALLBACK -> {
        for (float y : CARDINAL_YAWS) {
          float ay = alignYawNear(curYaw, y);
          for (float p : FALLBACK_PITCHES) list.add(new RotTarget(ay, p));
        }
        for (int i = 0; i < 8; i++) {
          list.add(new RotTarget(alignYawNear(curYaw, MathHelper.wrapDegrees(i * 45f)), 0f));
        }
      }
    }
    list.sort(Comparator.comparingDouble(c -> {
      double dy = MathHelper.wrapDegrees(c.yaw() - curYaw), dp = c.pitch() - curPitch;
      return dy * dy + dp * dp;
    }));
    return list;
  }

  private static boolean isRobustMatch(
    ClientPlayerEntity player, Hand hand, ItemStack stack, BlockHitResult hit,
    BlockState expected, float yaw, float pitch, float margin
  ) {
    if (!matchesOrientation(simulate(player, hand, stack, hit, yaw, pitch), expected)) return false;
    if (margin <= 0f) return true;
    float pUp = MathHelper.clamp(pitch - margin, -89.5f, 89.5f);
    float pDn = MathHelper.clamp(pitch + margin, -89.5f, 89.5f);
    return matchesOrientation(simulate(player, hand, stack, hit, yaw - margin, pitch), expected)
      && matchesOrientation(simulate(player, hand, stack, hit, yaw + margin, pitch), expected)
      && matchesOrientation(simulate(player, hand, stack, hit, yaw, pUp), expected)
      && matchesOrientation(simulate(player, hand, stack, hit, yaw, pDn), expected);
  }
}
