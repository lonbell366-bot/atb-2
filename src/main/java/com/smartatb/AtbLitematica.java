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
  public static final class LayerPlanner {
    public enum Phase { MAIN(0), FRAGILE(1), FLUID(2); final int prio; Phase(int p) { prio = p; } }
    public record Task(BlockPos pos, BlockState expected, Phase phase, boolean needsBreak) {}

    private final TreeMap<Integer, PosList> layers = new TreeMap<>();
    private final Map<BlockPos, BlockState> map = new HashMap<>();
    private final Map<BlockPos, Integer> failCounts = new HashMap<>();
    private final Map<BlockPos, Long> deferred = new HashMap<>();
    private int currentY = 0, maxY = 0;
    private String loadedName = "Chua load";

    public void load(String name, Map<BlockPos, BlockState> blocks) {
      layers.clear(); map.clear(); failCounts.clear(); deferred.clear();
      map.putAll(blocks); loadedName = name;
      for (BlockPos p : blocks.keySet()) {
        layers.computeIfAbsent(p.getY(), k -> new PosList()).add(p);
      }
      if (!layers.isEmpty()) {
        currentY = layers.firstKey();
        maxY = layers.lastKey();
      }
    }

    public boolean isLoaded() { return !map.isEmpty(); }
    public String getLoadedName() { return loadedName; }
    public BlockState getExpected(BlockPos pos) { return map.get(pos); }

    private List<BlockPos> currentLayerList() {
      PosList l = layers.get(currentY);
      return l != null ? l : List.of();
    }

    public static Item getRequiredItem(BlockState expected, BlockState actual) {
      if (expected.isOf(Blocks.WATER)) return isStillFluid(expected) ? Items.WATER_BUCKET : Items.AIR;
      if (expected.isOf(Blocks.LAVA)) return isStillFluid(expected) ? Items.LAVA_BUCKET : Items.AIR;
      if (needsWaterBucketAction(actual, expected)) return Items.WATER_BUCKET;
      if (needsDryBucketAction(actual, expected)) return Items.BUCKET;
      return expected.getBlock().asItem();
    }

    public static boolean isStillFluid(BlockState s) {
      return s.contains(Properties.LEVEL_15) ? (s.get(Properties.LEVEL_15) == 0) : s.getFluidState().isStill();
    }

    public static boolean needsWaterBucketAction(BlockState actual, BlockState expected) {
      if (expected.isOf(Blocks.WATER) && isStillFluid(expected)) return true;
      return expected.contains(Properties.WATERLOGGED) && expected.get(Properties.WATERLOGGED)
        && actual != null && actual.getBlock() == expected.getBlock()
        && actual.contains(Properties.WATERLOGGED) && !actual.get(Properties.WATERLOGGED);
    }

    public static boolean needsDryBucketAction(BlockState actual, BlockState expected) {
      return expected.contains(Properties.WATERLOGGED) && !expected.get(Properties.WATERLOGGED)
        && actual != null && actual.getBlock() == expected.getBlock()
        && actual.contains(Properties.WATERLOGGED) && actual.get(Properties.WATERLOGGED);
    }

    public Optional<BlockPos> findNearestPlacedStandBlock(ClientWorld world, BlockPos playerPos) {
      BlockPos best = null; double bestD2 = Double.MAX_VALUE;
      for (BlockPos p : currentLayerList()) {
        if (!world.isChunkLoaded(p.getX() >> 4, p.getZ() >> 4)) continue;
        BlockState act = world.getBlockState(p);
        if (act.isAir() || act.getCollisionShape(world, p).isEmpty()) continue;
        if (!world.getBlockState(p.up()).getCollisionShape(world, p.up()).isEmpty()) continue;
        if (!world.getBlockState(p.up(2)).getCollisionShape(world, p.up(2)).isEmpty()) continue;
        double d2 = p.getSquaredDistance(playerPos);
        if (d2 < bestD2) { bestD2 = d2; best = p; }
      }
      return Optional.ofNullable(best);
    }

    public Optional<Task> findNearestStepUpTask(ClientWorld world, BlockPos playerPos, PlayerInventory inv) {
      long now = System.currentTimeMillis();
      Task best = null; double bestScore = Double.MAX_VALUE;
      for (BlockPos p : currentLayerList()) {
        if (!world.isChunkLoaded(p.getX() >> 4, p.getZ() >> 4)) continue;
        BlockState exp = map.get(p), act = world.getBlockState(p);
        if (isMatch(act, exp) || classify(exp, act) != Phase.MAIN || p.equals(playerPos) || p.equals(playerPos.up())) continue;
        if (needsWaterBucketAction(act, exp) || needsDryBucketAction(act, exp)) continue;
        Item item = getRequiredItem(exp, act);
        if (item == Items.AIR || !InvHelper.hasItemAnywhere(inv, item)) continue;
        boolean needsBreak = !act.isAir() && !act.isReplaceable();
        if (!needsBreak && !hasAnySupportNeighbor(world, p)) continue;
        double sc = Math.sqrt(p.getSquaredDistance(playerPos)) + (deferred.getOrDefault(p, 0L) > now ? 15.0 : 0.0);
        if (sc < bestScore) { bestScore = sc; best = new Task(p, exp, Phase.MAIN, needsBreak); }
      }
      return Optional.ofNullable(best);
    }

    public Item findPriorityMissingItem(
      ClientWorld world, BlockPos playerPos, PlayerInventory inv, Predicate<Item> onCooldown
    ) {
      int activePrio = 99;
      for (BlockPos pos : currentLayerList()) {
        if (!world.isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)) continue;
        BlockState exp = map.get(pos), act = world.getBlockState(pos);
        if (isMatch(act, exp)) continue;
        Item item = getRequiredItem(exp, act);
        if (item == Items.AIR) continue;
        int pr = classify(exp, act).prio;
        if (pr < activePrio) activePrio = pr;
      }
      if (activePrio == 99) return null;

      Item nearestMissing = null;
      double nearestMissingD2 = Double.MAX_VALUE;
      double nearestHaveD2 = Double.MAX_VALUE;

      for (BlockPos pos : currentLayerList()) {
        if (!world.isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)) continue;
        BlockState exp = map.get(pos), act = world.getBlockState(pos);
        if (isMatch(act, exp)) continue;
        if (classify(exp, act).prio != activePrio) continue;
        Item item = getRequiredItem(exp, act);
        if (item == Items.AIR) continue;

        double d2 = pos.getSquaredDistance(playerPos);
        if (!InvHelper.hasItemAnywhere(inv, item)) {
          if (onCooldown != null && onCooldown.test(item)) continue;
          if (d2 < nearestMissingD2) { nearestMissingD2 = d2; nearestMissing = item; }
        } else if (d2 < nearestHaveD2) {
          nearestHaveD2 = d2;
        }
      }

      if (nearestMissing == null) return null;
      if (nearestMissingD2 <= 100.0 || nearestMissingD2 < nearestHaveD2) return nearestMissing;
      return null;
    }

    public Map<Item, Integer> computeMissingForCurrentLayer(
      ClientWorld world, BlockPos playerPos, PlayerInventory inv, Predicate<Item> onCooldown
    ) {
      Map<Item, Integer> req = new LinkedHashMap<>();
      Map<Item, Double> minDist = new HashMap<>();

      for (BlockPos pos : currentLayerList()) {
        if (!world.isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)) continue;
        BlockState exp = map.get(pos), act = world.getBlockState(pos);
        if (isMatch(act, exp)) continue;
        Item item = getRequiredItem(exp, act);
        if (item == Items.AIR) continue;
        req.merge(item, 1, Integer::sum);
        double d2 = pos.getSquaredDistance(playerPos);
        if (d2 < minDist.getOrDefault(item, Double.MAX_VALUE)) minDist.put(item, d2);
      }

      List<Item> sorted = new ArrayList<>(req.keySet());
      sorted.sort((a, b) -> {
        boolean aZero = !InvHelper.hasItemAnywhere(inv, a);
        boolean bZero = !InvHelper.hasItemAnywhere(inv, b);
        if (aZero != bZero) return aZero ? -1 : 1;
        return Double.compare(minDist.getOrDefault(a, Double.MAX_VALUE), minDist.getOrDefault(b, Double.MAX_VALUE));
      });

      Map<Item, Integer> missing = new LinkedHashMap<>();
      for (Item item : sorted) {
        if (onCooldown != null && onCooldown.test(item)) continue;
        int have = InvHelper.countItem(inv, item);
        if (item == Items.WATER_BUCKET || item == Items.LAVA_BUCKET || item == Items.BUCKET) {
          if (have == 0) missing.put(item, 2);
          continue;
        }
        int need = req.get(item) - have;
        if (need > 0) missing.put(item, need);
      }
      return missing;
    }

    public int countRemainingInCurrentLayer(ClientWorld world) {
      if (world == null) return 0;
      int rem = 0;
      for (BlockPos pos : currentLayerList()) {
        if (!world.isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)) continue;
        if (!isMatch(world.getBlockState(pos), map.get(pos))) rem++;
      }
      return rem;
    }

    public Optional<Task> selectNext(MinecraftClient client, ClientPlayerEntity player, AtbEasyPlace easyPlace) {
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

      while (currentY <= maxY) {
        List<Task> closeReady = new ArrayList<>(), walkReady = new ArrayList<>(), walkDelayed = new ArrayList<>();
        boolean unfinished = false;
        BlockPos nearestUnloaded = null;
        double nearestUnloadedD2 = Double.MAX_VALUE;

        for (BlockPos pos : currentLayerList()) {
          if (!world.isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)) {
            unfinished = true;
            double d2 = pos.getSquaredDistance(playerPos);
            if (d2 < nearestUnloadedD2) { nearestUnloadedD2 = d2; nearestUnloaded = pos; }
            continue;
          }
          BlockState exp = map.get(pos), act = world.getBlockState(pos);
          if (isMatch(act, exp)) continue;
          unfinished = true;
          boolean water = needsWaterBucketAction(act, exp);
          boolean dry = needsDryBucketAction(act, exp);
          boolean needsBreak = !water && !dry && !act.isAir() && !act.isReplaceable();

          Item item = getRequiredItem(exp, act);
          if (dry && !InvHelper.hasItemAnywhere(inv, Items.BUCKET)) {
            needsBreak = true;
            dry = false;
            item = exp.getBlock().asItem();
          }
          if (!needsBreak && (item == Items.AIR || !InvHelper.hasItemAnywhere(inv, item))) continue;
          if (!needsBreak && !water && !dry && !hasAnySupportNeighbor(world, pos)) continue;
          if (water && act.isAir() && !hasAnySupportNeighbor(world, pos)) continue;

          Task t = new Task(pos, exp, classify(exp, act), needsBreak);
          boolean isDef = deferred.getOrDefault(pos, 0L) > now;
          if (!isDef && AtbMovement.canPlaceNow(client, player, t, easyPlace)) closeReady.add(t);
          else if (!isDef) walkReady.add(t);
          else walkDelayed.add(t);
        }
        if (!unfinished) {
          failCounts.clear(); deferred.clear();
          Integer nextKey = layers.higherKey(currentY);
          if (nextKey == null) { currentY = maxY + 1; break; }
          currentY = nextKey;
          continue;
        }
        if (!closeReady.isEmpty()) {
          int minP = closeReady.stream().mapToInt(t -> t.phase.prio).min().orElse(0);
          return closeReady.stream().filter(t -> t.phase.prio == minP).min(Comparator.comparingDouble(t -> t.pos.getSquaredDistance(playerPos)));
        }
        if (!walkReady.isEmpty()) {
          int minP = walkReady.stream().mapToInt(t -> t.phase.prio).min().orElse(0);
          return walkReady.stream().filter(t -> t.phase.prio == minP).min(Comparator.comparingDouble(t ->
            Math.sqrt(t.pos.getSquaredDistance(playerPos)) + failCounts.getOrDefault(t.pos, 0) * 6.0
          ));
        }
        if (!walkDelayed.isEmpty()) {
          int minP = walkDelayed.stream().mapToInt(t -> t.phase.prio).min().orElse(0);
          return walkDelayed.stream().filter(t -> t.phase.prio == minP).min(Comparator.comparingLong(t ->
            deferred.getOrDefault(t.pos, 0L) + Math.round(Math.sqrt(t.pos.getSquaredDistance(playerPos)) * 10.0)
          ));
        }
        if (nearestUnloaded != null) {
          return Optional.of(new Task(nearestUnloaded, map.get(nearestUnloaded), Phase.MAIN, false));
        }
        return Optional.empty();
      }
      return Optional.empty();
    }

    private boolean hasAnySupportNeighbor(ClientWorld world, BlockPos pos) {
      for (Direction d : Direction.values()) {
        BlockState s = world.getBlockState(pos.offset(d));
        if (!s.isAir() && !s.isReplaceable()) return true;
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
      return false;
    }

    private static boolean matchesNonWaterProps(BlockState a, BlockState e) {
      if (a.getBlock() != e.getBlock()) return false;
      if (e.contains(Properties.FACING) && a.contains(Properties.FACING) && a.get(Properties.FACING) != e.get(Properties.FACING)) return false;
      if (e.contains(Properties.HORIZONTAL_FACING) && a.contains(Properties.HORIZONTAL_FACING) && a.get(Properties.HORIZONTAL_FACING) != e.get(Properties.HORIZONTAL_FACING)) return false;
      if (e.contains(Properties.SLAB_TYPE) && a.contains(Properties.SLAB_TYPE) && a.get(Properties.SLAB_TYPE) != e.get(Properties.SLAB_TYPE)) return false;
      if (e.contains(Properties.BLOCK_HALF) && a.contains(Properties.BLOCK_HALF) && a.get(Properties.BLOCK_HALF) != e.get(Properties.BLOCK_HALF)) return false;
      if (e.contains(Properties.AXIS) && a.contains(Properties.AXIS) && a.get(Properties.AXIS) != e.get(Properties.AXIS)) return false;
      return true;
    }

    public static boolean isMatch(BlockState a, BlockState e) {
      if (e.isOf(Blocks.WATER) || e.isOf(Blocks.LAVA)) {
        return !isStillFluid(e) || (a.getBlock() == e.getBlock() && isStillFluid(a));
      }
      if (!matchesNonWaterProps(a, e)) return false;
      if (e.contains(Properties.WATERLOGGED) && a.contains(Properties.WATERLOGGED) && a.get(Properties.WATERLOGGED) != e.get(Properties.WATERLOGGED)) return false;
      return true;
    }

    public void defer(BlockPos pos, long ms) { deferred.put(pos, System.currentTimeMillis() + ms); }
    public void recordFail(BlockPos pos) { defer(pos, Math.min(6000L, 1200L * failCounts.merge(pos, 1, Integer::sum))); }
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
