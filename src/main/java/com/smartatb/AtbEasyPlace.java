package com.smartatb;

import com.smartatb.AtbCore.Config;
import com.smartatb.AtbCore.HumanDelay;
import com.smartatb.AtbCore.InvHelper;
import com.smartatb.AtbCore.LegitRotator;
import com.smartatb.AtbLitematica.LayerPlanner;
import com.smartatb.AtbWorld.BuildEngine;
import net.minecraft.block.*;
import net.minecraft.block.enums.BlockFace;
import net.minecraft.block.enums.BlockHalf;
import net.minecraft.block.enums.SlabType;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.network.ClientPlayerInteractionManager;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.item.BlockItem;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.state.property.Properties;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.shape.VoxelShape;
import net.minecraft.world.RaycastContext;
import net.minecraft.world.World;

import java.util.List;
import java.util.Optional;

public final class AtbEasyPlace {

  public static volatile boolean internalPlacing = false;
  private static BuildEngine activeEngine = null;

  private static final double[][] UV_FULL = {
    {0.50, 0.50}, {0.50, 0.72}, {0.50, 0.35}, {0.50, 0.86}, {0.50, 0.22},
    {0.70, 0.50}, {0.30, 0.50}, {0.70, 0.74}, {0.30, 0.74}, {0.68, 0.30}, {0.32, 0.30}
  };
  private static final double[][] UV_FLOOR_UP = {
    {0.50, 0.50}, {0.22, 0.50}, {0.78, 0.50}, {0.50, 0.22}, {0.50, 0.78},
    {0.30, 0.30}, {0.70, 0.70}, {0.30, 0.70}, {0.70, 0.30}
  };
  private static final double[][] UV_TOP = {{0.50, 0.76}, {0.66, 0.76}, {0.34, 0.76}, {0.50, 0.82}};
  private static final double[][] UV_BOT = {{0.50, 0.24}, {0.66, 0.24}, {0.34, 0.24}, {0.50, 0.18}};

  public record PlacementPlan(
    BlockPos targetPos, BlockPos supportPos, Direction supportFace, Vec3d hitPoint,
    boolean mustSneak, boolean isFluidPlace, boolean needsSpoof
  ) {}

  private int savedHotbarSlot = -1;
  private long swapBackAtMs = 0L;
  private boolean manualSneakHeld = false;
  private BlockPos lockedManualPos = null;
  private BlockState lockedManualState = null;

  public static void bindEngine(BuildEngine engine) {
    activeEngine = engine;
  }

  public static boolean isNoSpoofGate(BlockState s) {
    if (s == null) return false;
    Block b = s.getBlock();
    return b instanceof RepeaterBlock || b instanceof ComparatorBlock;
  }

  public static boolean needsLookUp(BlockState s) {
    if (s == null) return false;
    Block b = s.getBlock();
    if (b instanceof ObserverBlock && s.contains(Properties.FACING)) {
      return s.get(Properties.FACING) == Direction.UP;
    }
    if (s.contains(Properties.ORIENTATION)) {
      return s.get(Properties.ORIENTATION).getFacing() == Direction.DOWN;
    }
    if (s.contains(Properties.FACING)
      && (b instanceof PistonBlock || b instanceof DispenserBlock)) {
      return s.get(Properties.FACING) == Direction.DOWN;
    }
    return false;
  }

  public static boolean isStrictNoSpoof(BlockState s) {
    return false;
  }

  public static boolean shouldFakeSneakForHit(ClientPlayerEntity player, BlockHitResult hit) {
    if (player == null || hit == null || AtbMovement.isBotAdjusting()) return false;
    MinecraftClient client = MinecraftClient.getInstance();
    if (client == null || client.world == null) return false;
    boolean botRunning = (activeEngine != null && activeEngine.isRunning());
    if (!botRunning && !Config.get().easyPlaceEnabled) return false;
    ItemStack main = player.getMainHandStack();
    ItemStack off = player.getOffHandStack();
    boolean holdingBlock = (main.getItem() instanceof BlockItem) || (off.getItem() instanceof BlockItem)
      || main.isOf(Items.WATER_BUCKET) || main.isOf(Items.BUCKET);
    if (!holdingBlock) return false;
    return isInteractiveBlock(client.world, hit.getBlockPos());
  }

  public static boolean isInteractiveBlock(ClientWorld world, BlockPos pos) {
    if (world == null || pos == null) return false;
    BlockState st = world.getBlockState(pos);
    try {
      if (st.createScreenHandlerFactory(world, pos) != null) return true;
    } catch (Throwable ignored) {}
    Block b = st.getBlock();
    return b instanceof CrafterBlock || b instanceof ChestBlock || b instanceof HopperBlock
      || b instanceof BarrelBlock || b instanceof DispenserBlock || b instanceof AbstractFurnaceBlock
      || b instanceof CraftingTableBlock || b instanceof TrapdoorBlock || b instanceof DoorBlock
      || b instanceof FenceGateBlock || b instanceof ButtonBlock || b instanceof LeverBlock
      || b instanceof RepeaterBlock || b instanceof ComparatorBlock || b instanceof NoteBlock
      || b instanceof AnvilBlock || b instanceof ShulkerBoxBlock || b instanceof BrewingStandBlock
      || b instanceof EnchantingTableBlock || b instanceof GrindstoneBlock || b instanceof StonecutterBlock
      || b instanceof LoomBlock || b instanceof CartographyTableBlock || b instanceof SmithingTableBlock
      || b instanceof BellBlock || b instanceof LecternBlock;
  }

  private static boolean wouldAbsorbWater(ClientWorld world, BlockPos pos) {
    BlockState s = world.getBlockState(pos);
    return s.contains(Properties.WATERLOGGED) && !s.get(Properties.WATERLOGGED);
  }

  public static boolean onBeforeInteractBlock(
    ClientPlayerInteractionManager im, ClientPlayerEntity player, Hand hand, BlockHitResult hit
  ) {
    if (!Config.get().easyPlaceEnabled || player == null || hit == null) return false;
    MinecraftClient client = MinecraftClient.getInstance();
    if (client == null || client.world == null || client.getNetworkHandler() == null) return false;
    if (activeEngine != null && activeEngine.isRunning()) return false;
    if (AtbSpoofPipeline.isBusy()) return true;

    BlockPos hitPos = hit.getBlockPos();
    BlockState hitState = client.world.getBlockState(hitPos);
    BlockPos placePos = hitState.isReplaceable() ? hitPos : hitPos.offset(hit.getSide());

    BlockState expected = lookupSchematicState(placePos);
    if (expected == null || expected.isAir()) return false;

    BlockState curAtPlace = client.world.getBlockState(placePos);
    if (LayerPlanner.isMatch(curAtPlace, expected)) return true;

    Item needed = LayerPlanner.getRequiredItem(expected, curAtPlace);
    if (needed == Items.AIR) return false;

    int oldSlot = InvHelper.getSelectedSlot(player.getInventory());
    if (!player.getStackInHand(hand).isOf(needed)) {
      if (hand != Hand.MAIN_HAND || !Config.get().easyPlaceAutoPullFromInventory) return false;
      int hotbarIdx = -1;
      for (int i = 0; i < 9; i++) {
        if (player.getInventory().getStack(i).isOf(needed)) { hotbarIdx = i; break; }
      }
      if (hotbarIdx != -1) {
        InvHelper.setSelectedSlot(player.getInventory(), hotbarIdx);
        AtbSpoofPipeline.syncSlot(client);
      } else if (activeEngine != null && activeEngine.getInvPull().startIfNeeded(player, needed, Config.get().buildHotbarSlot)) {
        return true;
      } else {
        return true;
      }
    }

    ItemStack held = player.getStackInHand(hand);
    if (!(held.getItem() instanceof BlockItem)) return false;

    BlockHitResult fixedHit = adjustHitForSchematicHalf(hit, expected);
    boolean hitModified = (fixedHit != hit);

    Runnable doneCb = (activeEngine != null)
      ? () -> activeEngine.getEasyPlace().scheduleSwapBack(client, oldSlot)
      : null;

    if (AtbSpoofPipeline.isAngleRobust(player, hand, held, fixedHit, expected, player.getYaw(), player.getPitch(), 2.5f)) {
      if (!hitModified) {
        if (doneCb != null) doneCb.run();
        return false;
      }
      boolean ok = AtbMovement.placeHit(client, player, fixedHit, placePos, expected, false,
        activeEngine != null ? activeEngine.getDelay() : null);
      if (ok && doneCb != null) doneCb.run();
      return true;
    }

    if (!Config.get().allowSpoofFacing) return false;

    AtbSpoofPipeline.RotTarget rot = AtbSpoofPipeline.solveForPlayer(player, hand, held, fixedHit, expected);
    if (rot == null) {
      Optional<PlacementPlan> alt = (activeEngine != null)
        ? activeEngine.getEasyPlace().solvePlacement(client.world, player, placePos, expected, 4.4)
        : Optional.empty();
      if (alt.isEmpty()) return false;
      PlacementPlan ap = alt.get();
      fixedHit = new BlockHitResult(ap.hitPoint(), ap.supportFace(), ap.supportPos(), false);
      rot = AtbSpoofPipeline.solveForPlayer(player, hand, held, fixedHit, expected);
      if (rot == null) return false;
    }

    AtbSpoofPipeline.placeWithInstantSpoof(
      client, player, hand, fixedHit, rot, placePos, expected, false,
      activeEngine != null ? activeEngine.getDelay() : null, doneCb
    );
    return true;
  }

  private static BlockHitResult adjustHitForSchematicHalf(BlockHitResult hit, BlockState expected) {
    Boolean upper = resolveUpperHalf(expected);
    if (upper == null || hit.getSide().getAxis().isVertical()) return hit;
    Vec3d pos = hit.getPos();
    BlockPos bp = hit.getBlockPos();
    double localY = pos.y - bp.getY();
    if (upper && localY <= 0.52) {
      return new BlockHitResult(new Vec3d(pos.x, bp.getY() + 0.76, pos.z), hit.getSide(), bp, hit.isInsideBlock());
    }
    if (!upper && localY >= 0.48) {
      return new BlockHitResult(new Vec3d(pos.x, bp.getY() + 0.24, pos.z), hit.getSide(), bp, hit.isInsideBlock());
    }
    return hit;
  }

  private static BlockState lookupSchematicState(BlockPos pos) {
    World sw = AtbLitematica.getSchematicWorld();
    if (sw != null) {
      BlockState s = sw.getBlockState(pos);
      if (!s.isAir()) return s;
    }
    return (activeEngine != null) ? activeEngine.getPlanner().getExpected(pos) : null;
  }

  public static BlockHitResult findVisibleTargetHit(
    ClientWorld world, ClientPlayerEntity player, Vec3d eye, BlockPos targetPos, double maxReach
  ) {
    if (world == null || player == null || eye == null || targetPos == null) return null;
    BlockState st = world.getBlockState(targetPos);
    if (st.isAir()) return null;

    Box box;
    try {
      VoxelShape shape = st.getOutlineShape(world, targetPos);
      box = shape.isEmpty() ? new Box(0, 0, 0, 1, 1, 1) : shape.getBoundingBox();
    } catch (Throwable ignored) {
      box = new Box(0, 0, 0, 1, 1, 1);
    }

    double cx = targetPos.getX() + (box.minX + box.maxX) * 0.5;
    double cy = targetPos.getY() + (box.minY + box.maxY) * 0.5;
    double cz = targetPos.getZ() + (box.minZ + box.maxZ) * 0.5;

    Vec3d[] pts = new Vec3d[]{
      new Vec3d(cx, targetPos.getY() + box.maxY - 0.01, cz),
      new Vec3d(cx, cy, cz),
      new Vec3d(targetPos.getX() + box.minX + 0.01, cy, cz),
      new Vec3d(targetPos.getX() + box.maxX - 0.01, cy, cz),
      new Vec3d(cx, cy, targetPos.getZ() + box.minZ + 0.01),
      new Vec3d(cx, cy, targetPos.getZ() + box.maxZ - 0.01),
      new Vec3d(cx, targetPos.getY() + box.minY + 0.01, cz)
    };

    for (Vec3d pt : pts) {
      if (eye.squaredDistanceTo(pt) > maxReach * maxReach) continue;
      Vec3d dir = pt.subtract(eye);
      double len = dir.length();
      if (len < 1e-4) continue;
      Vec3d end = eye.add(dir.multiply(Math.min(maxReach, len + 0.35) / len));
      BlockHitResult hit = world.raycast(
        new RaycastContext(eye, end, RaycastContext.ShapeType.OUTLINE, RaycastContext.FluidHandling.NONE, player)
      );
      if (hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(targetPos)) {
        return hit;
      }
    }
    return null;
  }

  public static int evalStandSpot(
    ClientWorld world, ClientPlayerEntity player, BlockPos standFeet,
    BlockPos targetPos, BlockState expected, boolean needsBreak, boolean needsAdjust, double maxReach
  ) {
    if (world == null || player == null || standFeet == null || targetPos == null) return 0;
    if (standFeet.equals(targetPos) || standFeet.up().equals(targetPos)) return 0;

    boolean targetHasWater = !world.getBlockState(targetPos).getFluidState().isEmpty();
    double effReach = targetHasWater ? Math.min(maxReach, 3.35) : Math.min(maxReach, 4.15);

    double eyeH = (!needsBreak && !needsAdjust && Config.get().sneakBeforePlace) ? 1.27 : 1.62;
    Vec3d eye = new Vec3d(standFeet.getX() + 0.5, standFeet.getY() + eyeH, standFeet.getZ() + 0.5);
    if (eye.squaredDistanceTo(Vec3d.ofCenter(targetPos)) > (effReach + 0.65) * (effReach + 0.65)) return 0;

    if (needsBreak || needsAdjust) {
      return findVisibleTargetHit(world, player, eye, targetPos, effReach) != null ? 2 : 0;
    }

    if (expected == null) return 1;
    BlockState existing = world.getBlockState(targetPos);
    if (LayerPlanner.needsWaterBucketAction(existing, expected) || LayerPlanner.needsDryBucketAction(existing, expected)) {
      if (!existing.isAir() && !existing.isReplaceable() && existing.getBlock() == expected.getBlock()) {
        return findVisibleTargetHit(world, player, eye, targetPos, effReach) != null ? 2 : 0;
      }
      boolean pouringWater = expected.isOf(Blocks.WATER);
      for (Direction nDir : new Direction[]{Direction.DOWN, Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST, Direction.UP}) {
        BlockPos sup = targetPos.offset(nDir);
        if (!isSolidSupport(world, sup)) continue;
        if (pouringWater && wouldAbsorbWater(world, sup)) continue;
        Direction f = nDir.getOpposite();
        double[][] uvs = (f == Direction.UP || f == Direction.DOWN)
          ? UV_FLOOR_UP
          : new double[][]{{0.50, 0.50}, {0.50, 0.72}, {0.50, 0.28}};
        for (double[] uv : uvs) {
          Vec3d pt = LegitRotator.facePoint(sup, f, uv[0], uv[1]);
          if (eye.squaredDistanceTo(pt) <= effReach * effReach && hitsExactFace(world, player, eye, pt, sup, f, effReach)) return 2;
        }
      }
      return 0;
    }

    boolean gateOnly = isNoSpoofGate(expected);
    boolean needsDir = AtbSpoofPipeline.needsOrientation(expected);
    Item item = expected.getBlock().asItem();
    ItemStack testStack = (item != Items.AIR) ? new ItemStack(item) : ItemStack.EMPTY;
    Boolean upper = resolveUpperHalf(expected);
    int bestQuality = 0;

    if (standFeet.getY() == targetPos.getY() + 1) {
      int dx = targetPos.getX() - standFeet.getX();
      int dz = targetPos.getZ() - standFeet.getZ();
      if (Math.abs(dx) + Math.abs(dz) == 1) {
        BlockPos under = standFeet.down();
        Direction face = Direction.fromVector(dx, 0, dz, null);
        if (face != null && isSolidSupport(world, under) && getAllowedSupportNeighbors(expected).contains(face.getOpposite())) {
          Vec3d peekEye = new Vec3d(
            standFeet.getX() + 0.5 + dx * 0.78,
            standFeet.getY() + 1.27,
            standFeet.getZ() + 0.5 + dz * 0.78
          );
          double vTest = (upper == null) ? 0.45 : (upper ? 0.76 : 0.24);
          Vec3d pt = LegitRotator.facePoint(under, face, 0.50, vTest);
          if (peekEye.squaredDistanceTo(pt) <= effReach * effReach
            && hitsExactFace(world, player, peekEye, pt, under, face, effReach)) {
            if (!needsDir) return 2;
            if (!testStack.isEmpty()) {
              BlockHitResult fakeHit = new BlockHitResult(pt, face, under, false);
              float yaw = lookYaw(peekEye, pt), pitch = lookPitch(peekEye, pt);
              if (AtbSpoofPipeline.isAngleRobust(player, Hand.MAIN_HAND, testStack, fakeHit, expected, yaw, pitch, gateOnly ? 4.0f : 3.0f)) {
                return 2;
              }
            }
            if (!gateOnly && Config.get().allowSpoofFacing) {
              return 2;
            }
          }
        }
      }
    }

    for (Direction nDir : getAllowedSupportNeighbors(expected)) {
      BlockPos sup = targetPos.offset(nDir);
      if (!isSolidSupport(world, sup)) continue;
      Direction face = nDir.getOpposite();
      if (upper != null && (face == Direction.UP || face == Direction.DOWN)
        && !((face == Direction.DOWN && upper) || (face == Direction.UP && !upper))) continue;

      double[][] uvSamples = (face == Direction.UP || face == Direction.DOWN)
        ? UV_FLOOR_UP
        : (upper == null ? new double[][]{{0.50, 0.50}, {0.50, 0.72}, {0.50, 0.35}} : (upper ? UV_TOP : UV_BOT));

      for (double[] uv : uvSamples) {
        Vec3d pt = LegitRotator.facePoint(sup, face, uv[0], uv[1]);
        if (eye.squaredDistanceTo(pt) > effReach * effReach) continue;
        if (!hitsExactFace(world, player, eye, pt, sup, face, effReach)) continue;

        if (!needsDir) return 2;
        if (!testStack.isEmpty()) {
          BlockHitResult fakeHit = new BlockHitResult(pt, face, sup, false);
          float yaw = lookYaw(eye, pt), pitch = lookPitch(eye, pt);
          if (AtbSpoofPipeline.isAngleRobust(player, Hand.MAIN_HAND, testStack, fakeHit, expected, yaw, pitch, gateOnly ? 4.0f : 3.0f)) {
            return 2;
          }
        }
        if (!gateOnly && Config.get().allowSpoofFacing) {
          return 2;
        }
      }
    }
    return bestQuality;
  }
  private static Vec3d effectivePlaceEye(ClientPlayerEntity player) {
    if (Config.get().sneakBeforePlace && !player.isSneaking()) {
      return new Vec3d(player.getX(), player.getY() + 1.27, player.getZ());
    }
    return player.getEyePos();
  }

  public Optional<PlacementPlan> solvePlacement(
    ClientWorld world, ClientPlayerEntity player, BlockPos targetPos, BlockState expected, double maxReach
  ) {
    return solvePlacementInternal(world, player, targetPos, expected, maxReach, false);
  }

  private Optional<PlacementPlan> solvePlacementInternal(
    ClientWorld world, ClientPlayerEntity player, BlockPos targetPos, BlockState expected,
    double maxReach, boolean allowHiddenEdgeFallback
  ) {
    Vec3d eye = effectivePlaceEye(player);
    BlockState existing = world.getBlockState(targetPos);

    if (LayerPlanner.needsWaterBucketAction(existing, expected) || LayerPlanner.needsDryBucketAction(existing, expected)) {
      return solveFluidPlacement(world, player, eye, targetPos, existing, expected, Math.min(maxReach, 3.85));
    }

    if (player.getBoundingBox().expand(0.02, 0.0, 0.02).intersects(new Box(targetPos).contract(0.0, 0.06, 0.0))) {
      return Optional.empty();
    }

    boolean targetHasWater = !existing.getFluidState().isEmpty();
    double effReach = targetHasWater ? Math.min(maxReach, 3.55) : Math.min(maxReach, 4.15);

    if (expected.contains(Properties.SLAB_TYPE) && expected.get(Properties.SLAB_TYPE) == SlabType.DOUBLE
      && existing.getBlock() == expected.getBlock() && existing.contains(Properties.SLAB_TYPE)) {
      Direction face = (existing.get(Properties.SLAB_TYPE) == SlabType.BOTTOM) ? Direction.UP : Direction.DOWN;
      Vec3d pt = LegitRotator.facePoint(targetPos, face, 0.5, 0.5);
      if (eye.squaredDistanceTo(pt) <= effReach * effReach && hitsExactFace(world, player, eye, pt, targetPos, face, effReach)) {
        return Optional.of(new PlacementPlan(targetPos, targetPos, face, pt, Config.get().sneakBeforePlace, false, false));
      }
    }

    Boolean upper = resolveUpperHalf(expected);
    boolean gateOnly = isNoSpoofGate(expected);
    boolean needsDir = AtbSpoofPipeline.needsOrientation(expected);
    Item item = expected.getBlock().asItem();
    ItemStack testStack = (item != Items.AIR) ? new ItemStack(item) : ItemStack.EMPTY;

    PlacementPlan bestPlan = null;
    double bestScore = -1e9;

    for (Direction nDir : getAllowedSupportNeighbors(expected)) {
      BlockPos sup = targetPos.offset(nDir);
      if (!isSolidSupport(world, sup)) continue;
      Direction face = nDir.getOpposite();
      if (upper != null && (face == Direction.UP || face == Direction.DOWN)
        && !((face == Direction.DOWN && upper) || (face == Direction.UP && !upper))) continue;

      boolean interactive = isInteractiveBlock(world, sup);
      boolean mustSneak = Config.get().sneakBeforePlace || interactive;
      double[][] uvs = (face == Direction.UP || face == Direction.DOWN)
        ? UV_FLOOR_UP
        : (upper == null ? UV_FULL : (upper ? UV_TOP : UV_BOT));

      for (double[] uv : uvs) {
        double u = uv[0], v = uv[1];
        Vec3d pt = LegitRotator.facePoint(sup, face, u, v);
        double d2 = eye.squaredDistanceTo(pt);
        if (d2 > effReach * effReach) continue;
        if (!hitsExactFace(world, player, eye, pt, sup, face, effReach)) continue;

        boolean planNeedsSpoof = false;
        if (needsDir && !testStack.isEmpty()) {
          BlockHitResult testHit = new BlockHitResult(pt, face, sup, false);
          float yaw = lookYaw(eye, pt), pitch = lookPitch(eye, pt);
          boolean legitOk = AtbSpoofPipeline.isAngleRobust(player, Hand.MAIN_HAND, testStack, testHit, expected, yaw, pitch, gateOnly ? 4.0f : 3.0f);
          if (!legitOk) {
            if (gateOnly || !Config.get().allowSpoofFacing) continue;
            if (AtbSpoofPipeline.solveForPlayer(player, Hand.MAIN_HAND, testStack, testHit, expected) == null) continue;
            planNeedsSpoof = true;
          }
        }

        int clearNeighbors = countClearUvNeighbors(world, player, eye, sup, face, u, v, effReach);
        double centerDist = Math.hypot(u - 0.5, v - 0.5);
        double score = (planNeedsSpoof ? 0.0 : 120.0)
          + clearNeighbors * 12.0
          - centerDist * 14.0
          - Math.sqrt(d2) * 2.0
          - (interactive ? 5.0 : 0.0)
          + (face == Direction.UP ? 3.0 : 0.0);

        if (score > bestScore) {
          bestScore = score;
          bestPlan = new PlacementPlan(targetPos, sup, face, pt, mustSneak, false, planNeedsSpoof);
        }
      }
    }

    if (bestPlan == null && allowHiddenEdgeFallback) {
      for (Direction nDir : getAllowedSupportNeighbors(expected)) {
        BlockPos sup = targetPos.offset(nDir);
        if (!isSolidSupport(world, sup)) continue;
        Direction face = nDir.getOpposite();
        if (upper != null && (face == Direction.UP || face == Direction.DOWN)
          && !((face == Direction.DOWN && upper) || (face == Direction.UP && !upper))) continue;
        double v = (upper == null) ? 0.50 : (upper ? 0.76 : 0.24);
        Vec3d pt = LegitRotator.facePoint(sup, face, 0.50, v);
        if (eye.squaredDistanceTo(pt) > effReach * effReach) continue;
        boolean interactive = isInteractiveBlock(world, sup);
        boolean mustSneak = Config.get().sneakBeforePlace || interactive;
        return Optional.of(new PlacementPlan(targetPos, sup, face, pt, mustSneak, false, needsDir));
      }
    }

    return Optional.ofNullable(bestPlan);
  }

  private static int countClearUvNeighbors(
    ClientWorld w, ClientPlayerEntity p, Vec3d eye, BlockPos sup, Direction face, double u, double v, double reach
  ) {
    int ok = 0;
    double[][] offs = {{0.09, 0}, {-0.09, 0}, {0, 0.09}, {0, -0.09}};
    for (double[] o : offs) {
      double nu = MathHelper.clamp(u + o[0], 0.08, 0.92);
      double nv = MathHelper.clamp(v + o[1], 0.08, 0.92);
      Vec3d pt = LegitRotator.facePoint(sup, face, nu, nv);
      if (eye.squaredDistanceTo(pt) <= reach * reach && hitsExactFace(w, p, eye, pt, sup, face, reach)) ok++;
    }
    return ok;
  }

  private static float lookYaw(Vec3d eye, Vec3d pt) {
    return (float) (Math.toDegrees(Math.atan2(pt.z - eye.z, pt.x - eye.x)) - 90.0);
  }

  private static float lookPitch(Vec3d eye, Vec3d pt) {
    double dx = pt.x - eye.x, dy = pt.y - eye.y, dz = pt.z - eye.z;
    return (float) (-Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz))));
  }

  private Optional<PlacementPlan> solveFluidPlacement(
    ClientWorld world, ClientPlayerEntity player, Vec3d eye,
    BlockPos targetPos, BlockState existing, BlockState expected, double maxReach
  ) {
    if (!existing.isAir() && !existing.isReplaceable() && existing.getBlock() == expected.getBlock()) {
      BlockHitResult hit = findVisibleTargetHit(world, player, eye, targetPos, maxReach);
      if (hit != null) {
        return Optional.of(new PlacementPlan(targetPos, targetPos, hit.getSide(), hit.getPos(), Config.get().sneakBeforePlace, true, false));
      }
      return Optional.empty();
    }
    boolean pouringWater = expected.isOf(Blocks.WATER);
    for (Direction nDir : new Direction[]{Direction.DOWN, Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST, Direction.UP}) {
      BlockPos sup = targetPos.offset(nDir);
      if (!isSolidSupport(world, sup)) continue;
      if (pouringWater && wouldAbsorbWater(world, sup)) continue;
      Direction f = nDir.getOpposite();
      double[][] uvs = (f == Direction.UP || f == Direction.DOWN)
        ? UV_FLOOR_UP
        : new double[][]{{0.50, 0.50}, {0.50, 0.72}, {0.50, 0.28}};
      for (double[] uv : uvs) {
        Vec3d pt = LegitRotator.facePoint(sup, f, uv[0], uv[1]);
        if (eye.squaredDistanceTo(pt) <= maxReach * maxReach && hitsExactFace(world, player, eye, pt, sup, f, maxReach)) {
          return Optional.of(new PlacementPlan(targetPos, sup, f, pt, isInteractiveBlock(world, sup), true, false));
        }
      }
    }
    return Optional.empty();
  }

  public static boolean hitsExactFace(ClientWorld w, ClientPlayerEntity p, Vec3d eye, Vec3d pt, BlockPos sup, Direction face, double maxReach) {
    Vec3d end = eye.add(pt.subtract(eye).normalize().multiply(maxReach));
    BlockHitResult hit = w.raycast(new RaycastContext(eye, end, RaycastContext.ShapeType.OUTLINE, RaycastContext.FluidHandling.NONE, p));
    return hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(sup) && hit.getSide() == face;
  }

  public boolean hasManualPending() { return lockedManualPos != null && lockedManualState != null; }
  public void clearManualLock() { lockedManualPos = null; lockedManualState = null; }
  public void releaseManualSneakIfHeld(MinecraftClient client) { clearManualLock(); if (manualSneakHeld) { AtbMovement.setSneak(client, false); manualSneakHeld = false; } }

  public boolean tryAssistManualPlace(
    MinecraftClient client, BlockPos targetPos, BlockState expected, HumanDelay delay, AtbAutoTasks.InvPull invPull
  ) {
    if (!Config.get().easyPlaceEnabled || client.player == null || client.world == null || client.interactionManager == null) return false;
    if (AtbSpoofPipeline.isBusy() || AtbSpoofPipeline.isCoolingDown() || (invPull != null && invPull.isActive())) return false;

    if (lockedManualPos != null && lockedManualState != null
      && !LayerPlanner.isMatch(client.world.getBlockState(lockedManualPos), lockedManualState)) {
      targetPos = lockedManualPos; expected = lockedManualState;
    } else if (targetPos != null && expected != null) {
      lockedManualPos = targetPos; lockedManualState = expected;
    } else { clearManualLock(); return false; }

    if (!delay.canAct(HumanDelay.ActionType.PLACE_BLOCK)) return false;
    Item needed = LayerPlanner.getRequiredItem(expected, client.world.getBlockState(targetPos));
    if (needed == Items.AIR) { clearManualLock(); return false; }

    Optional<PlacementPlan> opt = solvePlacementInternal(
      client.world, client.player, targetPos, expected, Math.max(4.15, Config.get().maxPlaceReach), true
    );
    if (opt.isEmpty()) { clearManualLock(); return false; }
    PlacementPlan plan = opt.get();

    int oldSlot = InvHelper.getSelectedSlot(client.player.getInventory());
    if (!client.player.getMainHandStack().isOf(needed)) {
      if (Config.get().easyPlaceAutoPullFromInventory) {
        if (invPull != null && invPull.startIfNeeded(client.player, needed, Config.get().buildHotbarSlot)) return false;
        if (!InvHelper.selectFromHotbar(client, needed, delay)) return false;
        AtbSpoofPipeline.syncSlot(client);
      } else { clearManualLock(); return false; }
    }

    if (plan.mustSneak() && !AtbMovement.isSneakActive(client)) {
      if (delay.canAct(HumanDelay.ActionType.SNEAK_TOGGLE)) {
        AtbMovement.setSneak(client, true); manualSneakHeld = true; delay.markActed(HumanDelay.ActionType.SNEAK_TOGGLE);
      }
      return false;
    }

    BlockHitResult hit = new BlockHitResult(plan.hitPoint(), plan.supportFace(), plan.supportPos(), false);
    if (!plan.isFluidPlace() && AtbSpoofPipeline.needsOrientation(expected)) {
      if (!AtbSpoofPipeline.isServerViewRobust(
        client.player, Hand.MAIN_HAND, client.player.getMainHandStack(), hit, expected, 2.5f
      )) {
        if (!Config.get().allowSpoofFacing) {
          clearManualLock();
          return false;
        }
        AtbSpoofPipeline.RotTarget rot = AtbSpoofPipeline.solveForPlayer(
          client.player, Hand.MAIN_HAND, client.player.getMainHandStack(), hit, expected
        );
        if (rot != null) {
          boolean ok = AtbSpoofPipeline.placeWithInstantSpoof(
            client, client.player, Hand.MAIN_HAND, hit, rot, targetPos, expected, false, delay,
            () -> scheduleSwapBack(client, oldSlot)
          );
          clearManualLock();
          return ok;
        }
        clearManualLock();
        return false;
      }
    }

    boolean ok = AtbMovement.placeHit(client, client.player, hit, targetPos, expected, plan.isFluidPlace(), delay);
    clearManualLock();
    if (ok) scheduleSwapBack(client, oldSlot);
    return ok;
  }

  public void scheduleSwapBack(MinecraftClient client, int oldSlot) {
    if (client == null || client.player == null) return;
    if (Config.get().easyPlaceSwapBackAfterManual && oldSlot != InvHelper.getSelectedSlot(client.player.getInventory())) {
      savedHotbarSlot = oldSlot;
      swapBackAtMs = System.currentTimeMillis() + HumanDelay.sampleGaussian(180, 290, 230, 25);
    }
  }

  public void tickSwapBack(MinecraftClient client, HumanDelay delay) {
    if (savedHotbarSlot == -1 || client.player == null) return;
    if (System.currentTimeMillis() >= swapBackAtMs && delay.canAct(HumanDelay.ActionType.SWITCH_HOTBAR)) {
      InvHelper.setSelectedSlot(client.player.getInventory(), savedHotbarSlot);
      AtbSpoofPipeline.syncSlot(client);
      delay.markActed(HumanDelay.ActionType.SWITCH_HOTBAR);
      savedHotbarSlot = -1;
    }
  }

  private static Boolean resolveUpperHalf(BlockState s) {
    if (s.contains(Properties.SLAB_TYPE)) {
      SlabType t = s.get(Properties.SLAB_TYPE);
      if (t == SlabType.TOP) return true;
      if (t == SlabType.BOTTOM) return false;
    }
    return s.contains(Properties.BLOCK_HALF) ? (s.get(Properties.BLOCK_HALF) == BlockHalf.TOP) : null;
  }

  private static List<Direction> getAllowedSupportNeighbors(BlockState s) {
    Block b = s.getBlock();
    if (b instanceof RedstoneWireBlock || b instanceof RepeaterBlock || b instanceof ComparatorBlock
      || b instanceof AbstractRailBlock || b instanceof CarpetBlock || b instanceof SugarCaneBlock
      || b instanceof AbstractPressurePlateBlock || b instanceof SnowBlock) {
      return List.of(Direction.DOWN);
    }
    if (b instanceof HopperBlock && s.contains(HopperBlock.FACING)) {
      Direction f = s.get(HopperBlock.FACING);
      return (f == Direction.DOWN) ? List.of(Direction.DOWN, Direction.UP) : List.of(f);
    }
    if (b instanceof RodBlock && s.contains(Properties.FACING)) return List.of(s.get(Properties.FACING).getOpposite());
    if (b instanceof WallTorchBlock && s.contains(Properties.HORIZONTAL_FACING)) return List.of(s.get(Properties.HORIZONTAL_FACING).getOpposite());
    if (b instanceof TorchBlock) return List.of(Direction.DOWN);
    if (b instanceof LadderBlock && s.contains(Properties.HORIZONTAL_FACING)) return List.of(s.get(Properties.HORIZONTAL_FACING).getOpposite());
    if (b instanceof TripwireHookBlock && s.contains(Properties.HORIZONTAL_FACING)) return List.of(s.get(Properties.HORIZONTAL_FACING).getOpposite());
    if (s.contains(Properties.BLOCK_FACE)) {
      BlockFace bf = s.get(Properties.BLOCK_FACE);
      if (bf == BlockFace.FLOOR) return List.of(Direction.DOWN);
      if (bf == BlockFace.CEILING) return List.of(Direction.UP);
      if (s.contains(Properties.HORIZONTAL_FACING)) return List.of(s.get(Properties.HORIZONTAL_FACING).getOpposite());
    }
    if (s.contains(Properties.AXIS)) {
      return switch (s.get(Properties.AXIS)) {
        case X -> List.of(Direction.WEST, Direction.EAST);
        case Y -> List.of(Direction.DOWN, Direction.UP);
        case Z -> List.of(Direction.NORTH, Direction.SOUTH);
      };
    }
    return List.of(Direction.DOWN, Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST, Direction.UP);
  }

  private static boolean isSolidSupport(ClientWorld w, BlockPos p) {
    BlockState s = w.getBlockState(p);
    return !s.isAir() && !s.isReplaceable() && !s.getCollisionShape(w, p).isEmpty();
  }
}
