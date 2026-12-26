package com.smartatb;

import com.smartatb.AtbCore.InvHelper;
import net.minecraft.block.*;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.Item;
import net.minecraft.item.Items;
import net.minecraft.state.property.Properties;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

import java.util.*;
import java.util.function.Predicate;

public final class AtbLitematica {

  public record SchematicHit(BlockPos pos, BlockState state) {}
  public record SyncedSchematic(String displayName, Map<BlockPos, BlockState> worldBlocks) {}
  private static final class PosList extends ArrayList<BlockPos> {}

  private AtbLitematica() {}

  public static World getSchematicWorld() {
    try {
      Class<?> handler = Class.forName("fi.dy.masa.litematica.world.SchematicWorldHandler");
      Object w = handler.getMethod("getSchematicWorld").invoke(null);
      return (w instanceof World world) ? world : null;
    } catch (Throwable ignored) { return null; }
  }

  public static Optional<SyncedSchematic> readActiveSchematic(MinecraftClient client) {
    World schemWorld = getSchematicWorld();
    if (schemWorld == null || client.player == null) return Optional.empty();

    Map<BlockPos, BlockState> blocks = new HashMap<>();
    String name = "Litematica";

    try {
      Class<?> dm = Class.forName("fi.dy.masa.litematica.data.DataManager");
      Object pm = dm.getMethod("getSchematicPlacementManager").invoke(null);
      Object allObj = pm.getClass().getMethod("getAllSchematicsPlacements").invoke(pm);

      if (allObj instanceof Collection<?> placements) {
        for (Object p : placements) {
          boolean enabled = true;
          try { enabled = Boolean.TRUE.equals(p.getClass().getMethod("isEnabled").invoke(p)); } catch (Throwable ignored) {}
          if (!enabled) continue;

          try {
            Object n = p.getClass().getMethod("getName").invoke(p);
            if (n instanceof String s && !s.isBlank()) name = s;
          } catch (Throwable ignored) {}

          Object boxesObj = null;
          for (String mName : new String[]{"getAllSubRegionBoxes", "getSubRegionBoxes"}) {
            try { boxesObj = p.getClass().getMethod(mName).invoke(p); break; } catch (Throwable ignored) {}
          }
          if (boxesObj instanceof Map<?, ?> mapBoxes) {
            for (Object box : mapBoxes.values()) scanBox(schemWorld, box, blocks);
          } else if (boxesObj instanceof Collection<?> colBoxes) {
            for (Object box : colBoxes) scanBox(schemWorld, box, blocks);
          } else {
            try {
              Object enc = p.getClass().getMethod("getEnclosingBox").invoke(p);
              if (enc != null) scanBox(schemWorld, enc, blocks);
            } catch (Throwable ignored) {}
          }
        }
      }
    } catch (Throwable ignored) {}

    if (blocks.isEmpty()) {
      BlockPos c = client.player.getBlockPos();
      int r = 48, minY = Math.max(schemWorld.getBottomY(), c.getY() - 24);
      int maxY = Math.min(schemWorld.getTopYInclusive(), c.getY() + 40);
      BlockPos.Mutable m = new BlockPos.Mutable();
      for (int y = minY; y <= maxY; y++) {
        for (int x = c.getX() - r; x <= c.getX() + r; x++) {
          for (int z = c.getZ() - r; z <= c.getZ() + r; z++) {
            m.set(x, y, z);
            BlockState st = schemWorld.getBlockState(m);
            if (!st.isAir()) blocks.put(m.toImmutable(), st);
          }
        }
      }
    }
    return blocks.isEmpty() ? Optional.empty() : Optional.of(new SyncedSchematic(name, blocks));
  }

  private static void scanBox(World w, Object box, Map<BlockPos, BlockState> out) {
    if (box == null) return;
    BlockPos p1 = tryPos(box, "getPos1", "pos1"), p2 = tryPos(box, "getPos2", "pos2");
    if (p1 == null || p2 == null) return;
    int x1 = Math.min(p1.getX(), p2.getX()), x2 = Math.max(p1.getX(), p2.getX());
    int y1 = Math.min(p1.getY(), p2.getY()), y2 = Math.max(p1.getY(), p2.getY());
    int z1 = Math.min(p1.getZ(), p2.getZ()), z2 = Math.max(p1.getZ(), p2.getZ());
    if ((long) (x2 - x1 + 1) * (y2 - y1 + 1) * (z2 - z1 + 1) > 2_000_000L) return;

    BlockPos.Mutable m = new BlockPos.Mutable();
    for (int y = y1; y <= y2; y++) {
      for (int x = x1; x <= x2; x++) {
        for (int z = z1; z <= z2; z++) {
          m.set(x, y, z);
          BlockState st = w.getBlockState(m);
          if (!st.isAir()) out.put(m.toImmutable(), st);
        }
      }
    }
  }

  private static BlockPos tryPos(Object obj, String method, String field) {
    try {
      Object v = obj.getClass().getMethod(method).invoke(obj);
      if (v instanceof BlockPos bp) return bp;
    } catch (Throwable ignored) {}
    try {
      var f = obj.getClass().getDeclaredField(field);
      f.setAccessible(true);
      if (f.get(obj) instanceof BlockPos bp) return bp;
    } catch (Throwable ignored) {}
    return null;
  }

  public static Optional<SchematicHit> raycastSchematicTarget(MinecraftClient client, LayerPlanner planner, double maxReach) {
    if (client.player == null || client.world == null) return Optional.empty();
    World schemWorld = getSchematicWorld();
    Vec3d eye = client.player.getEyePos(), dir = client.player.getRotationVec(1.0f);
    BlockPos last = null;

    for (double d = 0.35; d <= maxReach; d += 0.12) {
      BlockPos pos = BlockPos.ofFloored(eye.add(dir.multiply(d)));
      if (pos.equals(last)) continue;
      last = pos;

      BlockState expected = null;
      if (schemWorld != null) {
        BlockState s = schemWorld.getBlockState(pos);
        if (!s.isAir()) expected = s;
      }
      if (expected == null && planner != null) expected = planner.getExpected(pos);
      if (expected == null || expected.isAir()) continue;
      if (!LayerPlanner.isMatch(client.world.getBlockState(pos), expected)) {
        return Optional.of(new SchematicHit(pos, expected));
      }
    }
    return Optional.empty();
  }
    private double scoreTask(
      MinecraftClient client, ClientPlayerEntity player, AtbEasyPlace easyPlace,
      Task t, BlockPos playerPos, boolean close, int layerY
    ) {
      double dist = Math.sqrt(t.pos.getSquaredDistance(playerPos));
      double score = dist + failCounts.getOrDefault(t.pos, 0) * 10.0;
      if (t.needsBreak && close) score -= 12.0;
      if (t.needsAdjust && close) score -= 14.0;
      if (close && AtbMovement.isLegitNoSpoofNow(client, player, t, easyPlace)) score -= 2.0;

      BlockPos ref = (lastDonePos != null && lastDonePos.getY() == layerY) ? lastDonePos : playerPos;
      if (lastDonePos != null && lastDonePos.getY() == layerY) {
        int man = Math.abs(t.pos.getX() - lastDonePos.getX()) + Math.abs(t.pos.getZ() - lastDonePos.getZ());
        if (man <= 1) score -= 3.0;
        else if (man <= 2) score -= 1.5;
      }
      if (lastDoneState != null) {
        if (AtbSpoofPipeline.matchesOrientation(t.expected, lastDoneState)) {
          score -= 3.5;
        } else if (t.expected.getBlock() == lastDoneState.getBlock()) {
          score -= 0.8;
        }
      }

      if (!close) {
        if (localDensity(t.pos, layerY) <= 3) score += 18.0;
        if (!isSameWing(ref, t.pos, layerY)) score += 75.0;
      }
      return score;
    }

    public Optional<Task> selectNext(MinecraftClient client, ClientPlayerEntity player, AtbEasyPlace easyPlace) {
      return selectNext(client, player, easyPlace, null);
    }

    public Optional<Task> selectNext(
      MinecraftClient client, ClientPlayerEntity player, AtbEasyPlace easyPlace, Predicate<Item> onCooldown
    ) {
      ClientWorld world = client.world;
      PlayerInventory inv = player.getInventory();
      BlockPos playerPos = player.getBlockPos();
      long now = System.currentTimeMillis();

      if (!layers.isEmpty()) {
        for (int y : layers.keySet()) {
          if (y >= currentY) break;
          for (BlockPos pos : layers.get(y)) {
            if (!world.isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)) continue;
            if (!isMatch(world.getBlockState(pos), map.get(pos))) {
              currentY = y;
              break;
            }
          }
          if (currentY == y) break;
        }
      }

      Integer scanY = currentY;
      while (scanY != null && scanY <= maxY) {
        int y = scanY;
        ensureLayerOccupancy(y);
        List<Task> closeReady = new ArrayList<>(), walkReady = new ArrayList<>(), walkDelayed = new ArrayList<>();
        boolean unfinished = false;
        boolean hasOrderableMissing = false;
        BlockPos nearestUnloaded = null;
        double nearestUnloadedD2 = Double.MAX_VALUE;

        for (BlockPos pos : layerList(y)) {
          if (!world.isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)) {
            unfinished = true;
            double d2 = pos.getSquaredDistance(playerPos);
            if (d2 < nearestUnloadedD2) { nearestUnloadedD2 = d2; nearestUnloaded = pos; }
            continue;
          }
          BlockState exp = map.get(pos), act = world.getBlockState(pos);
          if (isMatch(act, exp)) continue;
          unfinished = true;

          boolean adjust = needsAdjustAction(act, exp);
          boolean water = !adjust && needsWaterBucketAction(act, exp);
          boolean dry = !adjust && needsDryBucketAction(act, exp);
          boolean needsBreak = !adjust && !water && !dry && !act.isAir() && !act.isReplaceable();

          Item item = getRequiredItem(exp, act);
          if (dry && !InvHelper.hasItemAnywhere(inv, Items.BUCKET)) {
            needsBreak = true;
            dry = false;
            item = exp.getBlock().asItem();
          }

          if (!adjust && !needsBreak) {
            if (item == Items.AIR) continue;
            if (!InvHelper.hasItemAnywhere(inv, item)) {
              if (!isBucketItem(item) && (onCooldown == null || !onCooldown.test(item))) {
                hasOrderableMissing = true;
              }
              continue;
            }
            if (!water && !dry && !hasSupportForExpected(world, pos, exp)) continue;
            if (water && act.isAir() && !hasAnySupportNeighbor(world, pos)) continue;
          }

          Task t = new Task(pos, exp, adjust ? Phase.MAIN : classify(exp, act), needsBreak, adjust);
          boolean isDef = deferred.getOrDefault(pos, 0L) > now;
          boolean requireLegitHere = !t.needsBreak() && !t.needsAdjust()
            && (AtbEasyPlace.isNoSpoofGate(exp) || AtbSpoofPipeline.prefersLegitStandSpot(exp));
          boolean readyHere = requireLegitHere
            ? AtbMovement.isLegitNoSpoofNow(client, player, t, easyPlace)
            : AtbMovement.canPlaceNow(client, player, t, easyPlace);

          if (!isDef && readyHere) closeReady.add(t);
          else if (!isDef) walkReady.add(t);
          else walkDelayed.add(t);
        }

        if (!unfinished) {
          if (y == currentY) {
            failCounts.clear(); deferred.clear();
            lastDonePos = null; lastDoneState = null;
            Integer nextKey = layers.higherKey(currentY);
            if (nextKey == null) { currentY = maxY + 1; break; }
            currentY = nextKey;
            scanY = currentY;
            continue;
          }
          scanY = layers.higherKey(y);
          continue;
        }
        if (!closeReady.isEmpty()) {
          currentY = y;
          int minP = closeReady.stream().mapToInt(t -> t.phase.prio).min().orElse(0);
          return closeReady.stream().filter(t -> t.phase.prio == minP)
            .min(Comparator.comparingDouble(t -> scoreTask(client, player, easyPlace, t, playerPos, true, y)));
        }
        if (!walkReady.isEmpty()) {
          currentY = y;
          int minP = walkReady.stream().mapToInt(t -> t.phase.prio).min().orElse(0);
          return walkReady.stream().filter(t -> t.phase.prio == minP)
            .min(Comparator.comparingDouble(t -> scoreTask(client, player, easyPlace, t, playerPos, false, y)));
        }
        if (!walkDelayed.isEmpty()) {
          currentY = y;
          int minP = walkDelayed.stream().mapToInt(t -> t.phase.prio).min().orElse(0);
          return walkDelayed.stream().filter(t -> t.phase.prio == minP).min(Comparator.comparingLong(t ->
            deferred.getOrDefault(t.pos, 0L) + Math.round(Math.sqrt(t.pos.getSquaredDistance(playerPos)) * 10.0)
          ));
        }
        if (nearestUnloaded != null) {
          currentY = y;
          return Optional.of(new Task(nearestUnloaded, map.get(nearestUnloaded), Phase.MAIN, false, false));
        }

        if (hasOrderableMissing) {
          currentY = y;
          return Optional.empty();
        }
        scanY = layers.higherKey(y);
      }
      return Optional.empty();
    }

    private boolean hasSupportForExpected(ClientWorld world, BlockPos pos, BlockState exp) {
      Block b = exp.getBlock();
      if (b instanceof RedstoneWireBlock || b instanceof RepeaterBlock || b instanceof ComparatorBlock
        || b instanceof AbstractRailBlock || b instanceof CarpetBlock || b instanceof SugarCaneBlock
        || b instanceof AbstractPressurePlateBlock || b instanceof SnowBlock) {
        BlockPos below = pos.down();
        BlockState s = world.getBlockState(below);
        return !s.isAir() && !s.isReplaceable() && !s.getCollisionShape(world, below).isEmpty();
      }
      return hasAnySupportNeighbor(world, pos);
    }

    private boolean hasAnySupportNeighbor(ClientWorld world, BlockPos pos) {
      for (Direction d : Direction.values()) {
        BlockPos np = pos.offset(d);
        BlockState s = world.getBlockState(np);
        if (!s.isAir() && !s.isReplaceable() && !s.getCollisionShape(world, np).isEmpty()) return true;
      }
      return false;
    }

    public static Phase classify(BlockState exp, BlockState act) {
      Block b = exp.getBlock();
      if (b instanceof LeavesBlock && (needsWaterBucketAction(act, exp) || needsDryBucketAction(act, exp))) {
        return Phase.MAIN;
      }
      if (b instanceof FluidBlock || needsWaterBucketAction(act, exp) || needsDryBucketAction(act, exp)) return Phase.FLUID;
      if (b instanceof RedstoneWireBlock || b instanceof TorchBlock || b instanceof AbstractRailBlock
        || b instanceof CarpetBlock || b instanceof SugarCaneBlock || b instanceof LeverBlock
        || b instanceof ButtonBlock || b instanceof RepeaterBlock || b instanceof ComparatorBlock) return Phase.FRAGILE;
      return Phase.MAIN;
    }

    public static boolean isStepComplete(BlockState actual, BlockState expected, boolean wasFluidAction) {
      if (isMatch(actual, expected)) return true;
      if (wasFluidAction) return false;
      if (needsWaterBucketAction(actual, expected) && matchesNonWaterProps(actual, expected)) return true;
      if (needsAdjustAction(actual, expected)) return true;
      return false;
    }

    private static boolean matchesNonWaterProps(BlockState a, BlockState e) {
      return AtbSpoofPipeline.matchesOrientation(a, e);
    }

    public static boolean isMatch(BlockState a, BlockState e) {
      if (e.isOf(Blocks.WATER) || e.isOf(Blocks.LAVA)) {
        return !isStillFluid(e) || (a.getBlock() == e.getBlock() && isStillFluid(a));
      }
      if (!matchesNonWaterProps(a, e)) return false;
      if (e.contains(Properties.WATERLOGGED) && a.contains(Properties.WATERLOGGED)
        && a.get(Properties.WATERLOGGED) != e.get(Properties.WATERLOGGED)) return false;
      if (e.contains(Properties.DELAY) && a.contains(Properties.DELAY)
        && !a.get(Properties.DELAY).equals(e.get(Properties.DELAY))) return false;
      if (e.contains(Properties.COMPARATOR_MODE) && a.contains(Properties.COMPARATOR_MODE)
        && a.get(Properties.COMPARATOR_MODE) != e.get(Properties.COMPARATOR_MODE)) return false;
      return true;
    }

    public void defer(BlockPos pos, long ms) { deferred.put(pos, System.currentTimeMillis() + ms); }
    public void recordFail(BlockPos pos) { defer(pos, Math.min(7000L, 1400L * failCounts.merge(pos, 1, Integer::sum))); }
    public void clearFail(BlockPos pos) { failCounts.remove(pos); deferred.remove(pos); }
    public int getCurrentY() { return currentY; }
    public int getMaxY() { return maxY; }

    public double getProgressPercent(ClientWorld world) {
      if (map.isEmpty() || world == null) return 0.0;
      int done = 0;
      for (var e : map.entrySet()) {
        BlockPos k = e.getKey();
        if (world.isChunkLoaded(k.getX() >> 4, k.getZ() >> 4) && isMatch(world.getBlockState(k), e.getValue())) done++;
      }
      return (done * 100.0) / map.size();
    }
  }
}
