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

public final class AtbMovement {

  private static long noSneakUntilMs = 0L;
  private static int jumpHoldTicks = 0;
  private static volatile boolean guardBreaking = false;
  private static volatile boolean botAdjusting = false;

  private AtbMovement() {}

  public static boolean shouldGuardBreaking() { return guardBreaking; }
  public static boolean isBotAdjusting() { return botAdjusting; }

  public static void cancelBreakingClean(MinecraftClient c) {
    guardBreaking = false;
    if (c != null && c.interactionManager != null) {
      c.interactionManager.cancelBlockBreaking();
    }
  }

  public static void setSneak(MinecraftClient c, boolean wantSneak) {
    if (c == null || c.options == null) return;
    if (c.options.getSneakToggled().getValue()) {
      if (c.options.sneakKey.isPressed() != wantSneak) c.options.sneakKey.setPressed(true);
    } else {
      c.options.sneakKey.setPressed(wantSneak);
    }
  }

  public static boolean isSneakActive(MinecraftClient c) {
    return c != null && c.options != null && c.options.sneakKey.isPressed();
  }

  public static boolean canPlaceNow(
    MinecraftClient client, ClientPlayerEntity player, LayerPlanner.Task t, AtbEasyPlace easyPlace
  ) {
    return checkCanPlace(client, player, t, easyPlace, true);
  }

  public static boolean isLegitNoSpoofNow(
    MinecraftClient client, ClientPlayerEntity player, LayerPlanner.Task t, AtbEasyPlace easyPlace
  ) {
    return checkCanPlace(client, player, t, easyPlace, false);
  }

  private static boolean checkCanPlace(
    MinecraftClient client, ClientPlayerEntity player, LayerPlanner.Task t, AtbEasyPlace easyPlace, boolean allowSpoof
  ) {
    BlockState act = client.world.getBlockState(t.pos());
    boolean isFluid = LayerPlanner.needsWaterBucketAction(act, t.expected())
      || LayerPlanner.needsDryBucketAction(act, t.expected());
    if (!isFluid && !t.needsBreak() && !t.needsAdjust()
      && player.getBoundingBox().expand(0.03, 0.0, 0.03).intersects(new Box(t.pos()))) {
      return false;
    }
    boolean hasWater = !act.getFluidState().isEmpty();
    double reach = hasWater
      ? Math.min(3.40, Math.max(3.10, Config.get().closePlaceReach))
      : (allowSpoof
          ? Math.min(3.85, Math.max(3.50, Config.get().closePlaceReach))
          : Math.min(3.95, Math.max(3.75, Config.get().closePlaceReach)));

    if (player.getEyePos().squaredDistanceTo(Vec3d.ofCenter(t.pos())) > (reach + 0.45) * (reach + 0.45)) return false;
    if (t.needsBreak() || t.needsAdjust()) {
      return findVisibleTargetHit(client, player, t.pos(), reach) != null;
    }
    Optional<AtbEasyPlace.PlacementPlan> opt = easyPlace.solvePlacement(client.world, player, t.pos(), t.expected(), reach);
    if (opt.isEmpty()) return false;
    boolean effectiveAllowSpoof = allowSpoof && !AtbEasyPlace.isStrictNoSpoof(t.expected());
    return effectiveAllowSpoof || !opt.get().needsSpoof();
  }

  public static BlockHitResult findVisibleTargetHit(MinecraftClient c, ClientPlayerEntity p, BlockPos targetPos, double maxReach) {
    return AtbEasyPlace.findVisibleTargetHit(c.world, p, p.getEyePos(), targetPos, maxReach);
  }

  public static BlockHitResult findVisibleBreakHit(MinecraftClient c, ClientPlayerEntity p, BlockPos targetPos, double maxReach) {
    return findVisibleTargetHit(c, p, targetPos, maxReach);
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
    if (bestSlot != InvHelper.getSelectedSlot(p.getInventory()) && delay.canAct(HumanDelay.ActionType.SWITCH_HOTBAR)) {
      InvHelper.setSelectedSlot(p.getInventory(), bestSlot);
      AtbSpoofPipeline.syncSlot(c);
      delay.markActed(HumanDelay.ActionType.SWITCH_HOTBAR);
    }
  }

  private static float scoreTool(ItemStack st, BlockState state, boolean wantSilk, boolean isLeaves) {
    if (st.isEmpty()) return 0.5f;
    float spd = st.getMiningSpeedMultiplier(state);
    if (wantSilk && hasSilkTouch(st)) spd += 100.0f;
    if (isLeaves && st.isOf(Items.SHEARS)) spd += 100.0f;
    return spd;
  }

  public static void snapAimExactGcd(MinecraftClient c, ClientPlayerEntity p, Vec3d targetPt) {
    if (c == null || p == null || targetPt == null) return;
    Vec3d eye = p.getEyePos();
    double dx = targetPt.x - eye.x, dy = targetPt.y - eye.y, dz = targetPt.z - eye.z;
    double horiz = Math.hypot(dx, dz);
    if (horiz < 1e-5 && Math.abs(dy) < 1e-5) return;

    float targetYaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
    float targetPitch = (float) (-Math.toDegrees(Math.atan2(dy, horiz)));

    double sens = c.options.getMouseSensitivity().getValue();
    double f = sens * 0.6 + 0.2;
    double gcd = Math.max(0.005, f * f * f * 1.2);

    float dyaw = MathHelper.wrapDegrees(targetYaw - p.getYaw());
    float dpitch = MathHelper.clamp(targetPitch, -89.4f, 89.4f) - p.getPitch();

    float stepY = (float) (Math.round(dyaw / gcd) * gcd);
    float stepP = (float) (Math.round(dpitch / gcd) * gcd);

    p.setYaw(p.getYaw() + stepY);
    p.setPitch(MathHelper.clamp(p.getPitch() + stepP, -89.4f, 89.4f));
  }

  public static boolean executeAdjustClick(
    MinecraftClient c, ClientPlayerEntity p, BlockPos targetPos, LegitRotator rotator, HumanDelay delay
  ) {
    double rayReach = Math.min(4.10, Math.max(3.85, Config.get().maxPlaceReach));
    Vec3d eye = p.getEyePos();
    Vec3d end = eye.add(p.getRotationVec(1.0f).multiply(rayReach));
    BlockHitResult hit = c.world.raycast(
      new RaycastContext(eye, end, RaycastContext.ShapeType.OUTLINE, RaycastContext.FluidHandling.NONE, p)
    );
    if (hit.getType() != HitResult.Type.BLOCK || !hit.getBlockPos().equals(targetPos)) {
      BlockHitResult visible = findVisibleTargetHit(c, p, targetPos, rayReach);
      if (visible == null) return false;
      rotator.cancel();
      snapAimExactGcd(c, p, visible.getPos());
      end = eye.add(p.getRotationVec(1.0f).multiply(rayReach));
      hit = c.world.raycast(
        new RaycastContext(eye, end, RaycastContext.ShapeType.OUTLINE, RaycastContext.FluidHandling.NONE, p)
      );
      if (hit.getType() != HitResult.Type.BLOCK || !hit.getBlockPos().equals(targetPos)) return false;
    }

    ActionResult res;
    botAdjusting = true;
    AtbEasyPlace.internalPlacing = true;
    try {
      AtbSpoofPipeline.syncSlot(c);
      res = c.interactionManager.interactBlock(p, Hand.MAIN_HAND, hit);
    } finally {
      AtbEasyPlace.internalPlacing = false;
      botAdjusting = false;
    }
    if (res.isAccepted()) p.swingHand(Hand.MAIN_HAND);
    if (delay != null) delay.markActed(HumanDelay.ActionType.PLACE_BLOCK);
    return res.isAccepted();
  }

  public static boolean executeSmartPlace(
    MinecraftClient c, ClientPlayerEntity p, AtbEasyPlace.PlacementPlan plan,
    BlockState expected, LegitRotator rotator, HumanDelay delay
  ) {
    double rayReach = Math.min(4.10, Math.max(3.85, Config.get().maxPlaceReach));
    BlockHitResult hit = rotator.verifyLegitRaycast(c, plan.supportPos(), plan.supportFace(), rayReach);

    if (hit == null && AtbEasyPlace.hitsExactFace(c.world, p, p.getEyePos(), plan.hitPoint(), plan.supportPos(), plan.supportFace(), rayReach)) {
      rotator.cancel();
      snapAimExactGcd(c, p, plan.hitPoint());
      hit = rotator.verifyLegitRaycast(c, plan.supportPos(), plan.supportFace(), rayReach);
    }
    if (hit == null) return false;

    boolean strictNoSpoof = AtbEasyPlace.isStrictNoSpoof(expected);
    boolean needsDir = !plan.isFluidPlace() && AtbSpoofPipeline.needsOrientation(expected);
    if (needsDir) {
      if (!AtbSpoofPipeline.isServerViewRobust(p, Hand.MAIN_HAND, p.getMainHandStack(), hit, expected, 2.5f)) {
        if (strictNoSpoof || !Config.get().allowSpoofFacing) return false;
        AtbSpoofPipeline.RotTarget rot = AtbSpoofPipeline.solveForPlayer(
          p, Hand.MAIN_HAND, p.getMainHandStack(), hit, expected
        );
        if (rot == null) return false;
        AtbSpoofPipeline.enqueue(p, Hand.MAIN_HAND, hit, rot, plan.targetPos(), expected, false, delay, null);
        return true;
      }
    } else if (!plan.isFluidPlace() && !AtbSpoofPipeline.isWireAimedAtFace(p, hit)) {
      return false;
    }
    return placeHit(c, p, hit, plan.targetPos(), expected, plan.isFluidPlace(), delay);
  }

  public static void syncGhostBlock(MinecraftClient client, BlockPos pos) {
    if (client == null || pos == null || client.getNetworkHandler() == null) return;
    client.getNetworkHandler().sendPacket(
      new PlayerActionC2SPacket(PlayerActionC2SPacket.Action.ABORT_DESTROY_BLOCK, pos, Direction.UP)
    );
  }

  public static boolean isPlayerStopped(ClientPlayerEntity player) {
    Vec3d v = player.getVelocity();
    return Math.hypot(v.x, v.z) < 0.045;
  }

  public static int skipCurrentPosIndex(List<BlockPos> p, BlockPos feet) {
    return (p.size() > 1 && p.get(0).equals(feet)) ? 1 : 0;
  }

  public static int advancePathIndex(ClientPlayerEntity p, List<BlockPos> path, int idx) {
    while (idx < path.size()) {
      BlockPos cur = path.get(idx);
      double dCur = Math.hypot(p.getX() - (cur.getX() + 0.5), p.getZ() - (cur.getZ() + 0.5));
      double dyCur = Math.abs(p.getY() - cur.getY());
      boolean nextIsSpecial = (idx + 1 < path.size())
        && (cur.getSquaredDistance(path.get(idx + 1)) > 2.5 || path.get(idx + 1).getY() != cur.getY());
      double thresh = nextIsSpecial ? 0.26 : 0.34;
      if (dCur < thresh && dyCur <= 0.65) { idx++; continue; }
      break;
    }
    return idx;
  }
  public static void followPathNode(MinecraftClient c, List<BlockPos> path, int pathIdx, LegitRotator rotator) {
    ClientPlayerEntity p = c.player;
    if (p == null || pathIdx < 0 || pathIdx >= path.size()) return;
    rotator.cancel();
    c.options.sprintKey.setPressed(false);

    BlockPos node = path.get(pathIdx);
    double dx = (node.getX() + 0.5) - p.getX(), dz = (node.getZ() + 0.5) - p.getZ();
    double dist = Math.hypot(dx, dz);
    if (dist < 0.14) { releaseMoveKeys(c); return; }

    float desiredYaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
    float yawDiff = steerYawSmoothGcd(c, p, desiredYaw, 34.0f);
    levelPitchWhileWalking(c, p, 14.0f);

    int playerY = p.getBlockPos().getY();
    boolean goingUp = node.getY() > playerY, goingDown = node.getY() < playerY;
    boolean nextGoingDown = (pathIdx + 1 < path.size()) && path.get(pathIdx + 1).getY() < playerY;
    double dirX = dx / dist, dirZ = dz / dist;
    boolean airAheadMid = isAirFloor(c, p.getX() + dirX * 0.65, p.getY() - 0.25, p.getZ() + dirZ * 0.65);
    boolean isGapJump = (node.getY() == playerY) && dist > 1.35 && airAheadMid;

    releaseSideKeys(c);
    float maxWalkAngle = isGapJump ? 12.0f : 26.0f;
    boolean walkForward = yawDiff < maxWalkAngle;
    c.options.forwardKey.setPressed(walkForward);

    boolean inWater = p.isTouchingWater();
    boolean onIce = isStandingOnIce(c, p);
    long now = System.currentTimeMillis();

    if (inWater) {
      setSneak(c, false);
      c.options.jumpKey.setPressed(goingUp || p.horizontalCollision || p.isSubmergedInWater() || p.getY() < node.getY() - 0.1);
      noSneakUntilMs = now + 450L;
      return;
    }

    if (isGapJump && walkForward) {
      c.options.sprintKey.setPressed(true);
    }

    if (jumpHoldTicks > 0) {
      jumpHoldTicks--;
      c.options.jumpKey.setPressed(jumpHoldTicks > 0);
    } else if (walkForward && p.isOnGround() && (
      (isGapJump && isAirFloor(c, p.getX() + dirX * 0.42, p.getY() - 0.25, p.getZ() + dirZ * 0.42))
        || (goingUp && dist <= 1.25)
        || (p.horizontalCollision && !goingDown && !airAheadMid)
    )) {
      setSneak(c, false);
      c.options.jumpKey.setPressed(true);
      jumpHoldTicks = isGapJump ? 3 : 2;
      noSneakUntilMs = now + 560L;
    } else {
      c.options.jumpKey.setPressed(false);
    }

    if (isGapJump && !walkForward) {
      setSneak(c, true);
    } else if (!p.isOnGround() || goingUp || goingDown || nextGoingDown || isGapJump || now < noSneakUntilMs) {
      setSneak(c, false);
    } else {
      boolean nearLedge = Config.get().safeWalk && isMovingTowardAnyLedge(c, p, dirX, dirZ);
      boolean narrowWalk = Config.get().safeWalk && isNarrowLedge(c, p) && (yawDiff > 12.0f || dist < 1.0);
      setSneak(c, nearLedge || narrowWalk || (onIce && dist < 1.25));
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
    float diff = steerYawSmoothGcd(c, p, (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0), 22.0f);
    c.options.forwardKey.setPressed(diff < 35.0f);
  }

  private static float steerYawSmoothGcd(MinecraftClient c, ClientPlayerEntity p, float desiredYaw, float maxStepDeg) {
    float diff = MathHelper.wrapDegrees(desiredYaw - p.getYaw());
    if (Math.abs(diff) > 1.2f) {
      double sens = c.options.getMouseSensitivity().getValue();
      double f = sens * 0.6 + 0.2, gcd = Math.max(0.01, f * f * f * 1.2);
      float step = MathHelper.clamp(diff * 0.60f, -maxStepDeg, maxStepDeg);
      if (Math.abs(step) < gcd) step = (float) (Math.signum(diff) * gcd);
      p.setYaw(p.getYaw() + (float) (Math.round(step / gcd) * gcd));
    }
    return Math.abs(MathHelper.wrapDegrees(desiredYaw - p.getYaw()));
  }

  private static void levelPitchWhileWalking(MinecraftClient c, ClientPlayerEntity p, float targetPitch) {
    float diff = targetPitch - p.getPitch();
    if (Math.abs(diff) > 8.0f) {
      double sens = c.options.getMouseSensitivity().getValue();
      double f = sens * 0.6 + 0.2, gcd = Math.max(0.01, f * f * f * 1.2);
      float step = MathHelper.clamp(diff * 0.25f, -8.0f, 8.0f);
      p.setPitch(MathHelper.clamp(p.getPitch() + (float) (Math.round(step / gcd) * gcd), -89.0f, 89.0f));
    }
  }

  private static boolean isStandingOnIce(MinecraftClient c, ClientPlayerEntity p) {
    if (c.world == null) return false;
    BlockState s = c.world.getBlockState(BlockPos.ofFloored(p.getX(), p.getY() - 0.25, p.getZ()));
    return s.isOf(Blocks.ICE) || s.isOf(Blocks.PACKED_ICE) || s.isOf(Blocks.BLUE_ICE);
  }

  private static boolean isNarrowLedge(MinecraftClient c, ClientPlayerEntity p) {
    if (c.world == null) return false;
    BlockPos under = BlockPos.ofFloored(p.getX(), p.getY() - 0.25, p.getZ());
    int airSides = 0;
    if (c.world.getBlockState(under.north()).getCollisionShape(c.world, under.north()).isEmpty()) airSides++;
    if (c.world.getBlockState(under.south()).getCollisionShape(c.world, under.south()).isEmpty()) airSides++;
    if (c.world.getBlockState(under.east()).getCollisionShape(c.world, under.east()).isEmpty()) airSides++;
    if (c.world.getBlockState(under.west()).getCollisionShape(c.world, under.west()).isEmpty()) airSides++;
    return airSides >= 2;
  }

  private static boolean isMovingTowardAnyLedge(MinecraftClient c, ClientPlayerEntity p, double dirX, double dirZ) {
    if (c.world == null) return false;
    double y1 = p.getY() - 0.25;
    if (isAirFloor(c, p.getX(), y1, p.getZ())) return true;
    double rx = -dirZ, rz = dirX, ax = p.getX() + dirX * 0.42, az = p.getZ() + dirZ * 0.42;
    return isAirFloor(c, ax, y1, az)
      || isAirFloor(c, ax + rx * 0.30, y1, az + rz * 0.30)
      || isAirFloor(c, ax - rx * 0.30, y1, az - rz * 0.30);
  }

  public static boolean keepSafeWalk(MinecraftClient c) {
    if (!Config.get().safeWalk || c.player == null || c.world == null || !c.player.isOnGround()) return false;
    if (System.currentTimeMillis() < noSneakUntilMs) return false;
    return isAirFloor(c, c.player.getX(), c.player.getY() - 0.25, c.player.getZ());
  }

  private static boolean isAirFloor(MinecraftClient c, double x, double y, double z) {
    BlockPos pos = BlockPos.ofFloored(x, y, z);
    return c.world.getBlockState(pos).getCollisionShape(c.world, pos).isEmpty();
  }

  private static void releaseSideKeys(MinecraftClient c) {
    if (c == null || c.options == null) return;
    c.options.backKey.setPressed(false);
    c.options.leftKey.setPressed(false);
    c.options.rightKey.setPressed(false);
  }

  public static void releaseMoveKeys(MinecraftClient c) {
    if (c == null || c.options == null) return;
    c.options.forwardKey.setPressed(false);
    c.options.jumpKey.setPressed(false);
    c.options.sprintKey.setPressed(false);
    jumpHoldTicks = 0;
    releaseSideKeys(c);
  }

  public static void stopMove(MinecraftClient c, boolean releaseSneak) {
    releaseMoveKeys(c);
    if (c != null && c.options != null && releaseSneak && !keepSafeWalk(c)) setSneak(c, false);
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
      if (targetPos != null && expected != null) {
        AtbSpoofPipeline.trackPlacedBlock(targetPos, expected, isFluid);
      }
      if (isFluid) {
        res = client.interactionManager.interactItem(player, Hand.MAIN_HAND);
      } else {
        res = client.interactionManager.interactBlock(player, Hand.MAIN_HAND, hit);
      }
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
      delay.markActed(HumanDelay.ActionType.BREAK_WRONG_BLOCK);
      return true;
    }
    equipBestBreakTool(client, player, actual, delay);
    BlockHitResult hit = findVisibleTargetHit(client, player, pos, Math.min(4.1, Math.max(3.75, Config.get().maxPlaceReach)));
    if (hit == null) return false;

    snapAimExactGcd(client, player, hit.getPos());
    guardBreaking = true;
    client.interactionManager.updateBlockBreakingProgress(pos, hit.getSide());
    player.swingHand(Hand.MAIN_HAND);
    return false;
  }
}
