package com.smartatb;

import com.smartatb.AtbCore.Config;
import com.smartatb.AtbCore.HumanDelay;
import com.smartatb.AtbCore.InvHelper;
import com.smartatb.AtbCore.LegitRotator;
import com.smartatb.AtbLitematica.LayerPlanner;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.LeavesBlock;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.entity.Entity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.PlayerActionC2SPacket;
import net.minecraft.registry.Registries;
import net.minecraft.state.property.Properties;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;

public final class AtbMovement {

  private static long noSneakUntilMs = 0L;
  private static long sneakHoldUntilMs = 0L;
  private static int jumpHoldTicks = 0;
  private static volatile boolean guardBreaking = false;
  private static volatile boolean botAdjusting = false;

  // Tham so nhan tao hoa di chuyen (Anti-Macro)
  private static BlockPos lastOffsetNode = null;
  private static double nodeOffX = 0.0, nodeOffZ = 0.0;
  private static float walkPitchTarget = 16.0f;
  private static float peekPitchTarget = 76.0f;
  private static long nextWalkPitchRollMs = 0L;

  private AtbMovement() {}

  public static int randInt(int min, int max) {
    return (max <= min) ? min : ThreadLocalRandom.current().nextInt(min, max + 1);
  }

  public static long randLong(long min, long max) {
    return (max <= min) ? min : ThreadLocalRandom.current().nextLong(min, max + 1L);
  }

  public static long gaussianMs(double mean, double std, long min, long max) {
    double val = mean + ThreadLocalRandom.current().nextGaussian() * std;
    return Math.max(min, Math.min(max, Math.round(val)));
  }

  public static BlockPos standPos(ClientPlayerEntity p) {
    return AtbPathfinder.standPos(p);
  }

  public static boolean shouldGuardBreaking() { return guardBreaking; }
  public static boolean isBotAdjusting() { return botAdjusting; }
  public static void triggerCornerUnstuck() {}

  public static void cancelBreakingClean(MinecraftClient c) {
    guardBreaking = false;
    if (c != null && c.interactionManager != null) c.interactionManager.cancelBlockBreaking();
  }

  // Chong spam bat/tat Shift lien tuc moi tick (giu Shift toi thieu 145-235ms truoc khi nha, bat Shift thi luon bat ngay)
  public static void setSneak(MinecraftClient c, boolean wantSneak) {
    if (c == null || c.options == null) return;
    long now = System.currentTimeMillis();
    boolean cur = c.options.sneakKey.isPressed();
    if (wantSneak) {
      if (!cur) sneakHoldUntilMs = now + randLong(145L, 235L);
    } else if (cur && now < sneakHoldUntilMs) {
      return;
    }
    if (c.options.getSneakToggled().getValue()) {
      if (cur != wantSneak) c.options.sneakKey.setPressed(true);
    } else {
      c.options.sneakKey.setPressed(wantSneak);
    }
  }

  public static boolean isSneakActive(MinecraftClient c) {
    return c != null && c.options != null && c.options.sneakKey.isPressed();
  }

  public static boolean canPlaceNow(MinecraftClient client, ClientPlayerEntity player, LayerPlanner.Task t, AtbEasyPlace easyPlace) {
    // Anti-Ban: tat han silent rotation spoof, chi dat o vi tri nhin that 100% legit!
    return checkCanPlace(client, player, t, easyPlace, false);
  }

  public static boolean isLegitNoSpoofNow(MinecraftClient client, ClientPlayerEntity player, LayerPlanner.Task t, AtbEasyPlace easyPlace) {
    return checkCanPlace(client, player, t, easyPlace, false);
  }

  private static boolean checkCanPlace(
    MinecraftClient client, ClientPlayerEntity player, LayerPlanner.Task t, AtbEasyPlace easyPlace, boolean allowSpoof
  ) {
    BlockState act = client.world.getBlockState(t.pos());
    boolean isFluid = LayerPlanner.needsWaterBucketAction(act, t.expected())
      || LayerPlanner.needsDryBucketAction(act, t.expected());
    if (!isFluid && !t.needsBreak() && !t.needsAdjust()
      && player.getBoundingBox().expand(0.08, 0.0, 0.08).intersects(new Box(t.pos()).contract(0.0, 0.01, 0.0))) {
      return false;
    }
    boolean hasWater = !act.getFluidState().isEmpty();
    double reach = hasWater
      ? Math.min(3.40, Math.max(3.10, Config.get().closePlaceReach))
      : Math.min(4.10, Math.max(3.85, Config.get().closePlaceReach));

    if (player.getEyePos().squaredDistanceTo(Vec3d.ofCenter(t.pos())) > (reach + 0.55) * (reach + 0.55)) return false;
    if (t.needsBreak() || t.needsAdjust()) return findVisibleTargetHit(client, player, t.pos(), reach) != null;
    Optional<AtbEasyPlace.PlacementPlan> opt = easyPlace.solvePlacement(client.world, player, t.pos(), t.expected(), reach);
    if (opt.isEmpty()) return false;
    return !opt.get().needsSpoof();
  }

  public static BlockHitResult findVisibleTargetHit(MinecraftClient c, ClientPlayerEntity p, BlockPos targetPos, double maxReach) {
    return AtbEasyPlace.findVisibleTargetHit(c.world, p, p.getEyePos(), targetPos, maxReach);
  }

  public static BlockHitResult findVisibleBreakHit(MinecraftClient c, ClientPlayerEntity p, BlockPos targetPos, double maxReach) {
    return findVisibleTargetHit(c, p, targetPos, maxReach);
  }

  // Lech nhe diem ngam tren mat block nhu tay nguoi that (tranh bam 100 lan trung dung tam 0.500)
  public static Vec3d humanizeHitPoint(
    MinecraftClient c, ClientPlayerEntity p, BlockPos supportPos, Direction face, Vec3d basePt, double reach
  ) {
    if (c == null || c.world == null || p == null || supportPos == null || face == null || basePt == null) return basePt;
    ThreadLocalRandom rng = ThreadLocalRandom.current();
    for (int i = 0; i < 4; i++) {
      double u = MathHelper.clamp(rng.nextGaussian() * 0.055, -0.11, 0.11);
      double v = MathHelper.clamp(rng.nextGaussian() * 0.055, -0.11, 0.11);
      double jx = basePt.x, jy = basePt.y, jz = basePt.z;
      switch (face.getAxis()) {
        case X -> { jy += u; jz += v; }
        case Y -> { jx += u; jz += v; }
        case Z -> { jx += u; jy += v; }
      }
      Vec3d cand = new Vec3d(jx, jy, jz);
      if (AtbEasyPlace.hitsExactFace(c.world, p, p.getEyePos(), cand, supportPos, face, reach)) return cand;
    }
    return basePt;
  }

  // Xoay camera rat nhe luc dang nghi tay Anti-Ban cho giong nguoi cam chuot
  public static void idleMicroSway(MinecraftClient c, ClientPlayerEntity p) {
    if (c == null || p == null) return;
    double sens = c.options.getMouseSensitivity().getValue();
    double f = sens * 0.6 + 0.2, gcd = Math.max(0.008, f * f * f * 1.2);
    ThreadLocalRandom rng = ThreadLocalRandom.current();
    float dy = (float) (rng.nextGaussian() * 1.15);
    float dp = (float) (rng.nextGaussian() * 0.65);
    float sy = (float) (Math.round(MathHelper.clamp(dy, -2.8f, 2.8f) / gcd) * gcd);
    float sp = (float) (Math.round(MathHelper.clamp(dp, -1.6f, 1.6f) / gcd) * gcd);
    p.setYaw(p.getYaw() + sy);
    p.setPitch(MathHelper.clamp(p.getPitch() + sp, -88.5f, 88.5f));
  }

  public static void equipBestBreakTool(MinecraftClient c, ClientPlayerEntity p, BlockState state, HumanDelay delay) {
    boolean wantSilk = requiresSilkTouch(state);
    boolean isLeaves = state.getBlock() instanceof LeavesBlock;
    int bestSlot = InvHelper.getSelectedSlot(p.getInventory());
    float bestScore = scoreTool(p.getMainHandStack(), state, wantSilk, isLeaves);
    for (int i = 0; i < 9; i++) {
      float sc = scoreTool(p.getInventory().getStack(i), state, wantSilk, isLeaves);
      if (sc > bestScore) { bestScore = sc; bestSlot = i; }
    }
    if (bestSlot != InvHelper.getSelectedSlot(p.getInventory()) && (delay == null || delay.canAct(HumanDelay.ActionType.SWITCH_HOTBAR))) {
      InvHelper.setSelectedSlot(p.getInventory(), bestSlot);
      AtbSpoofPipeline.syncSlot(c);
      if (delay != null) delay.markActed(HumanDelay.ActionType.SWITCH_HOTBAR);
    }
  }

  private static float scoreTool(ItemStack st, BlockState state, boolean wantSilk, boolean isLeaves) {
    if (st.isEmpty()) return 0.5f;
    float spd = st.getMiningSpeedMultiplier(state);
    if (wantSilk && hasSilkTouch(st)) spd += 100.0f;
    if (isLeaves && st.isOf(Items.SHEARS)) spd += 100.0f;
    return spd;
  }

  // KHONG bao gio snap 1-tick tuc thi: luon xoay muot co gioi han toc do + GCD chuan chuot!
  public static void snapAimExactGcd(MinecraftClient c, ClientPlayerEntity p, Vec3d targetPt) {
    smoothAimStepGcd(c, p, targetPt, 14.5f);
  }

  public static boolean smoothAimStepGcd(MinecraftClient c, ClientPlayerEntity p, Vec3d targetPt, float maxStepDeg) {
    if (c == null || p == null || targetPt == null) return false;
    Vec3d eye = p.getEyePos();
    double dx = targetPt.x - eye.x, dy = targetPt.y - eye.y, dz = targetPt.z - eye.z;
    double horiz = Math.hypot(dx, dz);
    if (horiz < 1e-5 && Math.abs(dy) < 1e-5) return true;

    float targetYaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
    float targetPitch = MathHelper.clamp((float) (-Math.toDegrees(Math.atan2(dy, horiz))), -89.2f, 89.2f);
    double sens = c.options.getMouseSensitivity().getValue();
    double f = sens * 0.6 + 0.2, gcd = Math.max(0.008, f * f * f * 1.2);

    float dyaw = MathHelper.wrapDegrees(targetYaw - p.getYaw());
    float dpitch = targetPitch - p.getPitch();
    float jitter = (float) (0.85 + ThreadLocalRandom.current().nextDouble() * 0.30);
    float cap = Math.max(4.0f, maxStepDeg * jitter);

    float moveY = MathHelper.clamp(dyaw * 0.58f, -cap, cap);
    float moveP = MathHelper.clamp(dpitch * 0.58f, -cap * 0.8f, cap * 0.8f);
    if (Math.abs(dyaw) <= cap * 0.55f) moveY = dyaw;
    if (Math.abs(dpitch) <= cap * 0.45f) moveP = dpitch;

    float stepY = (float) (Math.round(moveY / gcd) * gcd);
    float stepP = (float) (Math.round(moveP / gcd) * gcd);
    p.setYaw(p.getYaw() + stepY);
    p.setPitch(MathHelper.clamp(p.getPitch() + stepP, -89.2f, 89.2f));
    return Math.abs(MathHelper.wrapDegrees(targetYaw - p.getYaw())) < 2.2f
      && Math.abs(targetPitch - p.getPitch()) < 2.2f;
  }

  public static boolean executeAdjustClick(
    MinecraftClient c, ClientPlayerEntity p, BlockPos targetPos, LegitRotator rotator, HumanDelay delay
  ) {
    double rayReach = Math.min(4.20, Math.max(3.95, Config.get().maxPlaceReach));
    Vec3d eye = p.getEyePos();
    Vec3d end = eye.add(p.getRotationVec(1.0f).multiply(rayReach));
    BlockHitResult hit = c.world.raycast(
      new RaycastContext(eye, end, RaycastContext.ShapeType.OUTLINE, RaycastContext.FluidHandling.NONE, p)
    );
    if (hit.getType() != HitResult.Type.BLOCK || !hit.getBlockPos().equals(targetPos)) {
      BlockHitResult visible = findVisibleTargetHit(c, p, targetPos, rayReach);
      if (visible == null) return false;
      rotator.cancel();
      smoothAimStepGcd(c, p, visible.getPos(), 13.0f);
      return false;
    }

    ActionResult res;
    botAdjusting = true; AtbEasyPlace.internalPlacing = true;
    try {
      AtbSpoofPipeline.syncSlot(c);
      res = c.interactionManager.interactBlock(p, Hand.MAIN_HAND, hit);
    } finally {
      AtbEasyPlace.internalPlacing = false; botAdjusting = false;
    }
    if (res.isAccepted()) p.swingHand(Hand.MAIN_HAND);
    if (delay != null) delay.markActed(HumanDelay.ActionType.PLACE_BLOCK);
    return res.isAccepted();
  }

  public static boolean executeSmartPlace(
    MinecraftClient c, ClientPlayerEntity p, AtbEasyPlace.PlacementPlan plan,
    BlockState expected, LegitRotator rotator, HumanDelay delay
  ) {
    double rayReach = Math.min(4.20, Math.max(3.95, Config.get().maxPlaceReach));
    BlockHitResult hit = rotator.verifyLegitRaycast(c, plan.supportPos(), plan.supportFace(), rayReach);
    if (hit == null) {
      if (AtbEasyPlace.hitsExactFace(c.world, p, p.getEyePos(), plan.hitPoint(), plan.supportPos(), plan.supportFace(), rayReach)) {
        rotator.cancel();
        smoothAimStepGcd(c, p, plan.hitPoint(), 12.5f);
      }
      return false;
    }

    // Anti-Ban: KHONG gui goi spoof xoay ngam 1-tick! Chi dat khi goc nhin that da chuan 100%
    boolean needsDir = !plan.isFluidPlace() && AtbSpoofPipeline.needsOrientation(expected);
    if (needsDir) {
      if (!AtbSpoofPipeline.isServerViewRobust(p, Hand.MAIN_HAND, p.getMainHandStack(), hit, expected, 3.0f)) {
        return false;
      }
    } else if (!AtbSpoofPipeline.isWireAimedAtFace(p, hit)) {
      return false;
    }
    return placeHit(c, p, hit, plan.targetPos(), expected, plan.isFluidPlace(), delay);
  }

  public static void syncGhostBlock(MinecraftClient client, BlockPos pos) {
    if (client == null || pos == null || client.getNetworkHandler() == null) return;
    client.getNetworkHandler().sendPacket(new PlayerActionC2SPacket(PlayerActionC2SPacket.Action.ABORT_DESTROY_BLOCK, pos, Direction.UP));
  }

  public static boolean isPlayerStopped(ClientPlayerEntity player) {
    Vec3d v = player.getVelocity();
    return Math.hypot(v.x, v.z) < 0.032;
  }

  public static int skipCurrentPosIndex(List<BlockPos> p, BlockPos feet) {
    return (p.size() > 1 && p.get(0).equals(feet)) ? 1 : 0;
  }

  public static int advancePathIndex(ClientPlayerEntity p, List<BlockPos> path, int idx) {
    MinecraftClient mc = MinecraftClient.getInstance();
    int playerY = standPos(p).getY();
    boolean overhanging = (mc != null && keepSafeWalk(mc));
    while (idx < path.size()) {
      BlockPos cur = path.get(idx);
      double cx = cur.getX() + 0.5, cz = cur.getZ() + 0.5;
      double dCur = Math.hypot(p.getX() - cx, p.getZ() - cz), dyCur = Math.abs(p.getY() - cur.getY());
      boolean nextIsSpecial = (idx + 1 < path.size())
        && (cur.getSquaredDistance(path.get(idx + 1)) > 2.5 || path.get(idx + 1).getY() != cur.getY());
      if (overhanging && idx == 0 && dCur >= 0.36) break;
      double thresh = nextIsSpecial ? 0.34 : 0.48;
      if (dCur < thresh && dyCur <= 0.72) { idx++; continue; }
      if (!overhanging && !nextIsSpecial && idx + 1 < path.size() && mc != null && mc.world != null
        && cur.getY() == playerY && path.get(idx + 1).getY() == playerY && dCur < 1.25) {
        BlockPos nxt = path.get(idx + 1);
        double vx = (nxt.getX() + 0.5) - cx, vz = (nxt.getZ() + 0.5) - cz;
        if (((p.getX() - cx) * vx + (p.getZ() - cz) * vz) > 0.05
          && AtbPathfinder.hasSafeDryLine(mc.world, p.getX(), p.getZ(), nxt.getX() + 0.5, nxt.getZ() + 0.5, playerY)) {
          idx++; continue;
        }
      }
      break;
    }
    return idx;
  }
  public static void followPathNode(MinecraftClient c, List<BlockPos> path, int pathIdx, LegitRotator rotator) {
    ClientPlayerEntity p = c.player;
    if (p == null || pathIdx < 0 || pathIdx >= path.size()) return;
    rotator.cancel(); releaseSideKeys(c);

    BlockPos node = path.get(pathIdx);
    int playerY = standPos(p).getY();
    boolean goingUp = node.getY() > playerY, goingDown = node.getY() < playerY;
    boolean nextGoingDown = (pathIdx + 1 < path.size()) && path.get(pathIdx + 1).getY() < playerY;
    boolean inWater = p.isTouchingWater(), onIce = isStandingOnIce(c, p);
    boolean onNarrow = isOnNarrowStrip(c, p);

    // Random nhe tam o buoc khi di tren san rong de khong di thang tap .500 nhu robot
    if (!node.equals(lastOffsetNode)) {
      lastOffsetNode = node.toImmutable();
      if (!onNarrow) {
        ThreadLocalRandom rng = ThreadLocalRandom.current();
        nodeOffX = MathHelper.clamp(rng.nextGaussian() * 0.055, -0.10, 0.10);
        nodeOffZ = MathHelper.clamp(rng.nextGaussian() * 0.055, -0.10, 0.10);
      } else {
        nodeOffX = 0.0; nodeOffZ = 0.0;
      }
    }

    double aimX = node.getX() + 0.5 + (onNarrow ? 0.0 : nodeOffX);
    double aimZ = node.getZ() + 0.5 + (onNarrow ? 0.0 : nodeOffZ);
    double dx = aimX - p.getX(), dz = aimZ - p.getZ(), dist = Math.hypot(dx, dz);
    if (dist < 0.16 && Math.abs(p.getY() - node.getY()) <= 0.65) { releaseMoveKeys(c); return; }

    long now = System.currentTimeMillis();
    if (now >= nextWalkPitchRollMs) {
      walkPitchTarget = 10.5f + (float) (ThreadLocalRandom.current().nextDouble() * 14.0);
      peekPitchTarget = 72.5f + (float) (ThreadLocalRandom.current().nextDouble() * 8.5);
      nextWalkPitchRollMs = now + randLong(1600L, 4200L);
    }

    // Xoay dau muot kieu nguoi (toi da 18-30 do/tick, co easing + jitter nhe) thay vi snap 85 do/tick!
    float desiredYaw = (dist > 0.06) ? (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0) : p.getYaw();
    float curDiff = Math.abs(MathHelper.wrapDegrees(desiredYaw - p.getYaw()));
    float maxTurn = curDiff > 45.0f ? 28.0f : (curDiff > 18.0f ? 20.0f : 13.0f);
    float yawDiff = steerYawHumanGcd(c, p, desiredYaw, maxTurn);
    levelPitchWhileWalking(c, p, walkPitchTarget);

    double dirX = dist > 1e-4 ? dx / dist : 0.0, dirZ = dist > 1e-4 ? dz / dist : 0.0;
    Vec3d vel = p.getVelocity();
    double speed = Math.hypot(vel.x, vel.z);
    double dotVel = (dist > 1e-4) ? ((vel.x * dx + vel.z * dz) / dist) : 0.0;
    boolean orbitBrake = !inWater && dist < 1.10 && speed > 0.11 && dotVel < 0.02;

    float maxWalkAngle = (dist < 1.0 || onNarrow) ? 16.0f : 26.0f;
    boolean walkForward = !orbitBrake && yawDiff < maxWalkAngle && dist >= 0.12;
    c.options.forwardKey.setPressed(walkForward);

    if (inWater) {
      c.options.sprintKey.setPressed(false); setSneak(c, false);
      c.options.jumpKey.setPressed(goingUp || p.horizontalCollision || p.isSubmergedInWater() || p.getY() < node.getY() - 0.08);
      noSneakUntilMs = now + 450L; return;
    }

    boolean sharpTurnAhead = false;
    if (pathIdx + 1 < path.size()) {
      BlockPos nxt = path.get(pathIdx + 1);
      float nextYaw = (float) (Math.toDegrees(Math.atan2((nxt.getZ() + 0.5) - aimZ, (nxt.getX() + 0.5) - aimX)) - 90.0);
      sharpTurnAhead = Math.abs(MathHelper.wrapDegrees(nextYaw - desiredYaw)) > 30.0f;
    }
    boolean isLastNode = (pathIdx >= path.size() - 1);
    boolean nearLedge = Config.get().safeWalk && isNearAnyDrop(c, p, dirX, dirZ, dist);

    boolean canSafeSprint = walkForward && yawDiff < 14.0f && !onIce && !onNarrow && !nearLedge
      && !goingDown && !nextGoingDown && !goingUp && p.getHungerManager().getFoodLevel() > 6
      && dist > 2.5 && !(sharpTurnAhead && dist < 2.4) && !(isLastNode && dist < 2.5)
      && c.world != null && AtbPathfinder.hasSafeDryLine(c.world, p.getX(), p.getZ(), aimX, aimZ, playerY);
    c.options.sprintKey.setPressed(canSafeSprint);

    if (jumpHoldTicks > 0) {
      jumpHoldTicks--; c.options.jumpKey.setPressed(jumpHoldTicks > 0);
    } else if (walkForward && p.isOnGround() && goingUp && dist <= 1.28) {
      sneakHoldUntilMs = 0L; setSneak(c, false);
      c.options.jumpKey.setPressed(true);
      jumpHoldTicks = 2; noSneakUntilMs = now + 480L;
    } else {
      c.options.jumpKey.setPressed(false);
    }

    if (!p.isOnGround() || goingUp || goingDown || nextGoingDown || now < noSneakUntilMs) {
      sneakHoldUntilMs = 0L; setSneak(c, false);
    } else {
      boolean brakeFinal = isLastNode && dist < 0.55 && speed > 0.12;
      setSneak(c, nearLedge || orbitBrake || (onIce && dist < 1.20) || brakeFinal);
    }
  }

  public static void sneakEdgePeek(MinecraftClient c, BlockPos targetPos, LegitRotator rotator) {
    ClientPlayerEntity p = c.player;
    if (p == null) return;
    rotator.cancel();
    c.options.sprintKey.setPressed(false);
    setSneak(c, true);
    c.options.jumpKey.setPressed(false);
    releaseSideKeys(c);
    double dx = (targetPos.getX() + 0.5) - p.getX(), dz = (targetPos.getZ() + 0.5) - p.getZ();
    if (Math.hypot(dx, dz) < 0.22) { c.options.forwardKey.setPressed(false); return; }
    float diff = steerYawHumanGcd(c, p, (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0), 22.0f);
    levelPitchWhileWalking(c, p, peekPitchTarget);
    c.options.forwardKey.setPressed(p.isSneaking() && diff < 26.0f);
  }

  private static float steerYawHumanGcd(MinecraftClient c, ClientPlayerEntity p, float desiredYaw, float maxStepDeg) {
    float diff = MathHelper.wrapDegrees(desiredYaw - p.getYaw());
    if (Math.abs(diff) > 1.2f) {
      double sens = c.options.getMouseSensitivity().getValue();
      double f = sens * 0.6 + 0.2, gcd = Math.max(0.01, f * f * f * 1.2);
      float jitter = (float) (0.82 + ThreadLocalRandom.current().nextDouble() * 0.36);
      float eased = diff * (0.42f + (float) ThreadLocalRandom.current().nextDouble() * 0.18f);
      float step = MathHelper.clamp(eased, -maxStepDeg * jitter, maxStepDeg * jitter);
      if (Math.abs(step) < gcd) step = (float) (Math.signum(diff) * gcd);
      p.setYaw(p.getYaw() + (float) (Math.round(step / gcd) * gcd));
    }
    return Math.abs(MathHelper.wrapDegrees(desiredYaw - p.getYaw()));
  }

  private static void levelPitchWhileWalking(MinecraftClient c, ClientPlayerEntity p, float targetPitch) {
    float diff = targetPitch - p.getPitch();
    if (Math.abs(diff) > 6.0f) {
      double sens = c.options.getMouseSensitivity().getValue();
      double f = sens * 0.6 + 0.2, gcd = Math.max(0.01, f * f * f * 1.2);
      float step = MathHelper.clamp(diff * (0.24f + (float) ThreadLocalRandom.current().nextDouble() * 0.12f), -9.5f, 9.5f);
      p.setPitch(MathHelper.clamp(p.getPitch() + (float) (Math.round(step / gcd) * gcd), -88.8f, 88.8f));
    }
  }

  private static boolean isStandingOnIce(MinecraftClient c, ClientPlayerEntity p) {
    if (c.world == null) return false;
    BlockState s = c.world.getBlockState(standPos(p).down());
    return s.isOf(Blocks.ICE) || s.isOf(Blocks.PACKED_ICE) || s.isOf(Blocks.BLUE_ICE);
  }

  private static boolean isOnNarrowStrip(MinecraftClient c, ClientPlayerEntity p) {
    if (c.world == null) return false;
    BlockPos floor = standPos(p).down();
    return c.world.getBlockState(floor.north()).getCollisionShape(c.world, floor.north()).isEmpty()
      || c.world.getBlockState(floor.south()).getCollisionShape(c.world, floor.south()).isEmpty()
      || c.world.getBlockState(floor.east()).getCollisionShape(c.world, floor.east()).isEmpty()
      || c.world.getBlockState(floor.west()).getCollisionShape(c.world, floor.west()).isEmpty();
  }

  private static boolean isNearAnyDrop(MinecraftClient c, ClientPlayerEntity p, double dirX, double dirZ, double distToNode) {
    if (c.world == null) return false;
    int floorY = standPos(p).getY() - 1;
    double px = p.getX(), pz = p.getZ();
    if (isAirFloorY(c, px, floorY, pz)) return true;
    if (isAirFloorY(c, px + 0.30, floorY, pz + 0.30) || isAirFloorY(c, px - 0.30, floorY, pz + 0.30)
      || isAirFloorY(c, px + 0.30, floorY, pz - 0.30) || isAirFloorY(c, px - 0.30, floorY, pz - 0.30)) return true;
    double probe = Math.min(0.55, Math.max(0.28, distToNode));
    double ax = px + dirX * probe, az = pz + dirZ * probe;
    if (isAirFloorY(c, ax, floorY, az)) return true;
    double rx = -dirZ * 0.28, rz = dirX * 0.28;
    return isAirFloorY(c, ax + rx, floorY, az + rz) || isAirFloorY(c, ax - rx, floorY, az - rz);
  }

  public static boolean keepSafeWalk(MinecraftClient c) {
    if (!Config.get().safeWalk || c.player == null || c.world == null || !c.player.isOnGround()) return false;
    if (System.currentTimeMillis() < noSneakUntilMs) return false;
    int floorY = standPos(c.player).getY() - 1;
    double px = c.player.getX(), pz = c.player.getZ();
    return isAirFloorY(c, px, floorY, pz)
      || isAirFloorY(c, px + 0.30, floorY, pz + 0.30) || isAirFloorY(c, px - 0.30, floorY, pz + 0.30)
      || isAirFloorY(c, px + 0.30, floorY, pz - 0.30) || isAirFloorY(c, px - 0.30, floorY, pz - 0.30);
  }

  private static boolean isAirFloorY(MinecraftClient c, double x, int floorY, double z) {
    BlockPos pos = new BlockPos((int) Math.floor(x), floorY, (int) Math.floor(z));
    return c.world.getBlockState(pos).getCollisionShape(c.world, pos).isEmpty();
  }

  private static void releaseSideKeys(MinecraftClient c) {
    if (c == null || c.options == null) return;
    c.options.backKey.setPressed(false); c.options.leftKey.setPressed(false); c.options.rightKey.setPressed(false);
  }

  public static void releaseMoveKeys(MinecraftClient c) {
    if (c == null || c.options == null) return;
    c.options.forwardKey.setPressed(false); c.options.jumpKey.setPressed(false); c.options.sprintKey.setPressed(false);
    jumpHoldTicks = 0; releaseSideKeys(c);
  }

  public static void stopMove(MinecraftClient c, boolean releaseSneak) {
    releaseMoveKeys(c);
    if (c != null && c.options != null && releaseSneak && !keepSafeWalk(c)) {
      sneakHoldUntilMs = 0L; setSneak(c, false);
    }
  }

  public static boolean entityBlocking(MinecraftClient c, BlockPos pos) {
    Box box = new Box(pos);
    for (Entity e : c.world.getOtherEntities(null, box)) if (e.isAlive() && !e.isSpectator()) return true;
    return false;
  }

  public static boolean requiresSilkTouch(BlockState s) {
    String path = Registries.BLOCK.getId(s.getBlock()).getPath();
    return path.contains("ice") || path.contains("glass");
  }

  public static boolean hasSilkTouch(ItemStack stack) {
    return stack.getEnchantments().getEnchantments().stream().anyMatch(e -> e.matchesKey(Enchantments.SILK_TOUCH));
  }

  public static boolean placeHit(
    MinecraftClient client, ClientPlayerEntity player, BlockHitResult hit,
    BlockPos targetPos, BlockState expected, boolean isFluid, HumanDelay delay
  ) {
    ActionResult res;
    AtbEasyPlace.internalPlacing = true;
    try {
      AtbSpoofPipeline.syncSlot(client);
      if (targetPos != null && expected != null) AtbSpoofPipeline.trackPlacedBlock(targetPos, expected, isFluid);
      res = isFluid
        ? client.interactionManager.interactItem(player, Hand.MAIN_HAND)
        : client.interactionManager.interactBlock(player, Hand.MAIN_HAND, hit);
    } finally {
      AtbEasyPlace.internalPlacing = false;
    }
    if (res.isAccepted()) player.swingHand(Hand.MAIN_HAND);
    if (delay != null) delay.markActed(HumanDelay.ActionType.PLACE_BLOCK);
    return res.isAccepted();
  }

  public static String describeState(BlockState s) {
    if (s.isAir()) return "Server chan/Air";
    String base = s.getBlock().getName().getString();
    if (s.contains(Properties.WATERLOGGED)) base += "(wl=" + s.get(Properties.WATERLOGGED) + ")";
    if (s.contains(Properties.DELAY)) base += "(t=" + s.get(Properties.DELAY) + ")";
    if (s.contains(Properties.COMPARATOR_MODE)) base += "(" + s.get(Properties.COMPARATOR_MODE).asString() + ")";
    if (s.contains(Properties.ORIENTATION)) return base + " ori=" + s.get(Properties.ORIENTATION).asString();
    if (s.contains(Properties.FACING)) return base + " facing=" + s.get(Properties.FACING).asString();
    if (s.contains(Properties.HORIZONTAL_FACING)) return base + " facing=" + s.get(Properties.HORIZONTAL_FACING).asString();
    if (s.contains(Properties.HOPPER_FACING)) return base + " facing=" + s.get(Properties.HOPPER_FACING).asString();
    return base;
  }

  public static boolean tickBreak(MinecraftClient client, ClientPlayerEntity player, BlockPos pos, HumanDelay delay) {
    BlockState actual = client.world.getBlockState(pos);
    if (actual.isAir() || actual.isReplaceable()) {
      cancelBreakingClean(client);
      if (delay != null) delay.markActed(HumanDelay.ActionType.BREAK_WRONG_BLOCK);
      return true;
    }
    equipBestBreakTool(client, player, actual, delay);
    BlockHitResult hit = findVisibleTargetHit(client, player, pos, Math.min(4.1, Math.max(3.8, Config.get().maxPlaceReach)));
    if (hit == null) return false;
    if (!smoothAimStepGcd(client, player, hit.getPos(), 13.5f)) return false;
    guardBreaking = true;
    client.interactionManager.updateBlockBreakingProgress(pos, hit.getSide());
    player.swingHand(Hand.MAIN_HAND);
    return false;
  }
}
