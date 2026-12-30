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
import net.minecraft.util.math.Vec3i;
import net.minecraft.world.World;

import java.lang.reflect.Method;
import java.util.*;
import java.util.function.Predicate;

public final class AtbLitematica {

  public record SchematicHit(BlockPos pos, BlockState state) {}
  public record SyncedSchematic(String displayName, Map<BlockPos, BlockState> worldBlocks) {}
  private static final class PosList extends ArrayList<BlockPos> {}

  private AtbLitematica() {}

  public static World getSchematicWorld() {
    try {
      Object w = Class.forName("fi.dy.masa.litematica.world.SchematicWorldHandler").getMethod("getSchematicWorld").invoke(null);
      return (w instanceof World world) ? world : null;
    } catch (Throwable ignored) { return null; }
  }

  public static boolean tryAdvanceSingleLayer(MinecraftClient client, int nextY) { return false; }

  public static Optional<SyncedSchematic> readActiveSchematic(MinecraftClient client) {
    World sw = getSchematicWorld();
    if (sw == null || client.player == null) return Optional.empty();
    Map<BlockPos, BlockState> blocks = new HashMap<>();
    String name = "Litematica";
    try {
      Object pm = Class.forName("fi.dy.masa.litematica.data.DataManager").getMethod("getSchematicPlacementManager").invoke(null);
      Object allObj = pm.getClass().getMethod("getAllSchematicsPlacements").invoke(pm);
      if (allObj instanceof Collection<?> placements) {
        for (Object p : placements) {
          boolean enabled = true;
          try { enabled = Boolean.TRUE.equals(p.getClass().getMethod("isEnabled").invoke(p)); } catch (Throwable ignored) {}
          if (!enabled) continue;
          try { Object n = p.getClass().getMethod("getName").invoke(p); if (n instanceof String s && !s.isBlank()) name = s; } catch (Throwable ignored) {}
          for (BlockPos[] box : extractPlacementBoxes(p)) scanBox(sw, box[0], box[1], blocks);
        }
      }
    } catch (Throwable ignored) {}
    if (blocks.isEmpty()) {
      BlockPos c = client.player.getBlockPos();
      int r = 96;
      scanBox(sw, new BlockPos(c.getX() - r, sw.getBottomY(), c.getZ() - r), new BlockPos(c.getX() + r, sw.getTopYInclusive(), c.getZ() + r), blocks);
    }
    return blocks.isEmpty() ? Optional.empty() : Optional.of(new SyncedSchematic(name, blocks));
  }

  private static List<BlockPos[]> extractPlacementBoxes(Object placement) {
    List<BlockPos[]> out = new ArrayList<>();
    try {
      for (Method m : placement.getClass().getMethods()) {
        if (!m.getName().contains("SubRegionBox")) continue;
        Object res = null;
        if (m.getParameterCount() == 0) res = m.invoke(placement);
        else if (m.getParameterCount() == 1 && m.getParameterTypes()[0].isEnum()) {
          Object[] cs = m.getParameterTypes()[0].getEnumConstants();
          Object chosen = cs[0];
          for (Object c : cs) {
            String cn = String.valueOf(c).toUpperCase(Locale.ROOT);
            if (cn.contains("PLACEMENT_ENABLED") || cn.equals("BOTH")) { chosen = c; break; }
          }
          res = m.invoke(placement, chosen);
        }
        collectBoxPairs(res, out);
        if (!out.isEmpty()) return out;
      }
    } catch (Throwable ignored) {}
    for (String mName : new String[]{"getEnclosingBox", "getEclosingBox"}) {
      try { collectBoxPairs(placement.getClass().getMethod(mName).invoke(placement), out); if (!out.isEmpty()) return out; } catch (Throwable ignored) {}
    }
    try {
      Object oriObj = placement.getClass().getMethod("getOrigin").invoke(placement);
      Object schObj = placement.getClass().getMethod("getSchematic").invoke(placement);
      if (oriObj instanceof BlockPos ori && schObj != null && schObj.getClass().getMethod("getTotalSize").invoke(schObj) instanceof Vec3i sz) {
        int pad = Math.max(Math.abs(sz.getX()), Math.abs(sz.getZ())) + 4, h = Math.abs(sz.getY()) + 4;
        out.add(new BlockPos[]{ori.add(-pad, -4, -pad), ori.add(pad, h, pad)});
      }
    } catch (Throwable ignored) {}
    return out;
  }

  private static void collectBoxPairs(Object obj, List<BlockPos[]> out) {
    if (obj == null) return;
    if (obj instanceof Map<?, ?> mp) { for (Object v : mp.values()) collectBoxPairs(v, out); return; }
    if (obj instanceof Collection<?> col) { for (Object v : col) collectBoxPairs(v, out); return; }
    BlockPos p1 = tryPos(obj, "getPos1", "pos1"), p2 = tryPos(obj, "getPos2", "pos2");
    if (p1 != null && p2 != null) out.add(new BlockPos[]{p1, p2});
  }

  private static void scanBox(World w, BlockPos p1, BlockPos p2, Map<BlockPos, BlockState> out) {
    if (p1 == null || p2 == null) return;
    int x1 = Math.min(p1.getX(), p2.getX()), x2 = Math.max(p1.getX(), p2.getX());
    int y1 = Math.max(w.getBottomY(), Math.min(p1.getY(), p2.getY())), y2 = Math.min(w.getTopYInclusive(), Math.max(p1.getY(), p2.getY()));
    int z1 = Math.min(p1.getZ(), p2.getZ()), z2 = Math.max(p1.getZ(), p2.getZ());
    if (y1 > y2 || (long) (x2 - x1 + 1) * (y2 - y1 + 1) * (z2 - z1 + 1) > 16_000_000L) return;
    BlockPos.Mutable m = new BlockPos.Mutable();
    for (int cx = x1 >> 4; cx <= (x2 >> 4); cx++) {
      for (int cz = z1 >> 4; cz <= (z2 >> 4); cz++) {
        if (!w.isChunkLoaded(cx, cz)) continue;
        int bx1 = Math.max(x1, cx << 4), bx2 = Math.min(x2, (cx << 4) + 15);
        int bz1 = Math.max(z1, cz << 4), bz2 = Math.min(z2, (cz << 4) + 15);
        for (int y = y1; y <= y2; y++)
          for (int x = bx1; x <= bx2; x++)
            for (int z = bz1; z <= bz2; z++) {
              m.set(x, y, z);
              BlockState st = w.getBlockState(m);
              if (!st.isAir()) out.put(m.toImmutable(), st);
            }
      }
    }
  }

  private static BlockPos tryPos(Object obj, String method, String field) {
    try { Object v = obj.getClass().getMethod(method).invoke(obj); if (v instanceof BlockPos bp) return bp; } catch (Throwable ignored) {}
    try { var f = obj.getClass().getDeclaredField(field); f.setAccessible(true); if (f.get(obj) instanceof BlockPos bp) return bp; } catch (Throwable ignored) {}
    return null;
  }

  public static Optional<SchematicHit> raycastSchematicTarget(MinecraftClient client, LayerPlanner planner, double maxReach) {
    if (client.player == null || client.world == null) return Optional.empty();
    World sw = getSchematicWorld();
    Vec3d eye = client.player.getEyePos(), dir = client.player.getRotationVec(1.0f);
    BlockPos last = null;
    for (double d = 0.35; d <= maxReach; d += 0.12) {
      BlockPos pos = BlockPos.ofFloored(eye.add(dir.multiply(d)));
      if (pos.equals(last)) continue;
      last = pos;
      BlockState exp = (sw != null && !sw.getBlockState(pos).isAir()) ? sw.getBlockState(pos) : (planner != null ? planner.getExpected(pos) : null);
      if (exp == null || exp.isAir()) continue;
      if (!LayerPlanner.isMatch(client.world.getBlockState(pos), exp)) return Optional.of(new SchematicHit(pos, exp));
    }
    return Optional.empty();
  }

  public static final class LayerPlanner {
    public enum Phase { MAIN(0), FRAGILE(1), FLUID(2); final int prio; Phase(int p) { prio = p; } }
    public record Task(BlockPos pos, BlockState expected, Phase phase, boolean needsBreak, boolean needsAdjust) {}

    private final TreeMap<Integer, PosList> layers = new TreeMap<>();
    private final Map<BlockPos, BlockState> map = new HashMap<>();
    private final Map<BlockPos, Integer> failCounts = new HashMap<>();
    private final Map<BlockPos, Long> deferred = new HashMap<>();
    private final Set<Long> layerCoarseOcc = new HashSet<>(), layerExactXZ = new HashSet<>();
    private int occBuiltY = Integer.MIN_VALUE, currentY = 0, maxY = 0, lastSweepDx = 0, lastSweepDz = 0;
    private String loadedName = "Chua load";
    private BlockPos lastDonePos = null;
    private BlockState lastDoneState = null;
    private double cachedProgressPct = 0.0;
    private long lastProgressCalcMs = 0L;

    public void load(String name, Map<BlockPos, BlockState> blocks) {
      layers.clear(); map.clear(); failCounts.clear(); deferred.clear();
      layerCoarseOcc.clear(); layerExactXZ.clear(); occBuiltY = Integer.MIN_VALUE;
      lastDonePos = null; lastDoneState = null; lastSweepDx = 0; lastSweepDz = 0;
      cachedProgressPct = 0.0; lastProgressCalcMs = 0L;
      map.putAll(blocks); loadedName = name;
      for (BlockPos p : blocks.keySet()) layers.computeIfAbsent(p.getY(), k -> new PosList()).add(p);
      if (!layers.isEmpty()) { currentY = layers.firstKey(); maxY = layers.lastKey(); }
    }

    public void pruneStale(long now) {
      deferred.entrySet().removeIf(e -> now >= e.getValue());
      failCounts.entrySet().removeIf(e -> !deferred.containsKey(e.getKey()) && e.getValue() <= 2);
    }

    public boolean isLoaded() { return !map.isEmpty(); }
    public String getLoadedName() { return loadedName; }
    public BlockState getExpected(BlockPos pos) { return map.get(pos); }
    public void defer(BlockPos pos, long ms) { deferred.put(pos, System.currentTimeMillis() + ms); }
    public void recordFail(BlockPos pos) { defer(pos, Math.min(7000L, 1400L * failCounts.merge(pos, 1, Integer::sum))); }
    public void clearFail(BlockPos pos) { failCounts.remove(pos); deferred.remove(pos); }
    public int getCurrentY() { return currentY; }
    public int getMaxY() { return maxY; }

    public boolean isAllFinished(ClientWorld world) {
      if (map.isEmpty() || world == null) return false;
      for (var e : map.entrySet()) {
        BlockPos k = e.getKey();
        if (!world.isChunkLoaded(k.getX() >> 4, k.getZ() >> 4) || !isMatch(world.getBlockState(k), e.getValue())) return false;
      }
      return true;
    }

    public void recordSuccess(BlockPos pos, BlockState state) {
      failCounts.remove(pos); deferred.remove(pos);
      if (lastDonePos != null && lastDonePos.getY() == pos.getY()) {
        int dx = Integer.compare(pos.getX(), lastDonePos.getX()), dz = Integer.compare(pos.getZ(), lastDonePos.getZ());
        if (dx != 0 || dz != 0) { lastSweepDx = dx; lastSweepDz = dz; }
      }
      lastDonePos = pos; lastDoneState = state;
      if (!map.isEmpty()) cachedProgressPct = Math.min(100.0, cachedProgressPct + (100.0 / map.size()));
    }
    private List<BlockPos> layerList(int y) { PosList l = layers.get(y); return l != null ? l : List.of(); }
    private static long packXZ(int x, int z) { return (((long) x) << 32) | (z & 0xffffffffL); }
    public static boolean isBucketItem(Item item) { return item == Items.LAVA_BUCKET || item == Items.BUCKET; }

    private void ensureLayerOccupancy(int y) {
      if (occBuiltY == y) return;
      occBuiltY = y; layerCoarseOcc.clear(); layerExactXZ.clear();
      for (BlockPos p : layerList(y)) {
        layerExactXZ.add(packXZ(p.getX(), p.getZ()));
        layerCoarseOcc.add(packXZ(Math.floorDiv(p.getX(), 2), Math.floorDiv(p.getZ(), 2)));
      }
    }

    private boolean isSameWing(BlockPos a, BlockPos b, int layerY) {
      if (a == null || b == null) return true;
      double dist = Math.hypot(a.getX() - b.getX(), a.getZ() - b.getZ());
      if (dist <= 4.5) return true;
      ensureLayerOccupancy(layerY);
      int steps = Math.max(3, Math.min(12, (int) Math.ceil(dist / 3.0)));
      for (int i = 1; i < steps; i++) {
        double t = (double) i / steps;
        int mx = Math.floorDiv((int) Math.round(a.getX() + (b.getX() - a.getX()) * t), 2);
        int mz = Math.floorDiv((int) Math.round(a.getZ() + (b.getZ() - a.getZ()) * t), 2);
        boolean found = false;
        for (int dx = -1; dx <= 1 && !found; dx++)
          for (int dz = -1; dz <= 1; dz++)
            if (layerCoarseOcc.contains(packXZ(mx + dx, mz + dz))) { found = true; break; }
        if (!found) return false;
      }
      return true;
    }

    private int localDensity(BlockPos p, int layerY) {
      ensureLayerOccupancy(layerY);
      int c = 0;
      for (int dx = -1; dx <= 1; dx++)
        for (int dz = -1; dz <= 1; dz++)
          if (layerExactXZ.contains(packXZ(p.getX() + dx, p.getZ() + dz))) c++;
      return c;
    }

    public static Item getRequiredItem(BlockState expected, BlockState actual) {
      if (expected.isOf(Blocks.WATER)) return isStillFluid(expected) ? Items.WATER_BUCKET : Items.AIR;
      if (expected.isOf(Blocks.LAVA)) return isStillFluid(expected) ? Items.LAVA_BUCKET : Items.AIR;
      if (needsWaterBucketAction(actual, expected)) return Items.WATER_BUCKET;
      if (needsDryBucketAction(actual, expected)) return Items.BUCKET;
      if (needsAdjustAction(actual, expected)) return Items.AIR;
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

    public static boolean needsAdjustAction(BlockState actual, BlockState expected) {
      if (actual == null || expected == null || actual.getBlock() != expected.getBlock()) return false;
      if (!AtbSpoofPipeline.matchesOrientation(actual, expected)) return false;
      if (expected.contains(Properties.DELAY) && actual.contains(Properties.DELAY)
        && !actual.get(Properties.DELAY).equals(expected.get(Properties.DELAY))) return true;
      if (expected.contains(Properties.COMPARATOR_MODE) && actual.contains(Properties.COMPARATOR_MODE)
        && actual.get(Properties.COMPARATOR_MODE) != expected.get(Properties.COMPARATOR_MODE)) return true;
      return expected.getBlock() instanceof LeverBlock
        && expected.contains(Properties.POWERED) && actual.contains(Properties.POWERED)
        && actual.get(Properties.POWERED) != expected.get(Properties.POWERED);
    }

    public Item findPriorityMissingItem(ClientWorld world, BlockPos playerPos, PlayerInventory inv, Predicate<Item> onCooldown) {
      int activePrio = 99;
      for (BlockPos pos : layerList(currentY)) {
        if (!world.isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)) continue;
        BlockState exp = map.get(pos), act = world.getBlockState(pos);
        if (isMatch(act, exp)) continue;
        Item item = getRequiredItem(exp, act);
        if (item == Items.AIR || isBucketItem(item)) continue;
        activePrio = Math.min(activePrio, classify(exp, act).prio);
      }
      if (activePrio == 99) return null;
      Item nearestMiss = null;
      double missD2 = Double.MAX_VALUE, haveD2 = Double.MAX_VALUE;
      for (BlockPos pos : layerList(currentY)) {
        if (!world.isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)) continue;
        BlockState exp = map.get(pos), act = world.getBlockState(pos);
        if (isMatch(act, exp) || classify(exp, act).prio != activePrio) continue;
        Item item = getRequiredItem(exp, act);
        if (item == Items.AIR || isBucketItem(item)) continue;
        double d2 = pos.getSquaredDistance(playerPos);
        if (!InvHelper.hasItemAnywhere(inv, item)) {
          if (onCooldown != null && onCooldown.test(item)) continue;
          if (d2 < missD2) { missD2 = d2; nearestMiss = item; }
        } else if (d2 < haveD2) haveD2 = d2;
      }
      return (nearestMiss != null && (missD2 <= 100.0 || missD2 < haveD2)) ? nearestMiss : null;
    }

    public Map<Item, Integer> computeMissingForCurrentLayer(ClientWorld world, BlockPos playerPos, PlayerInventory inv, Predicate<Item> onCooldown) {
      Map<Item, Integer> req = new LinkedHashMap<>();
      Map<Item, Double> minDist = new HashMap<>();
      for (BlockPos pos : layerList(currentY)) {
        if (!world.isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)) continue;
        BlockState exp = map.get(pos), act = world.getBlockState(pos);
        if (isMatch(act, exp)) continue;
        Item item = getRequiredItem(exp, act);
        if (item == Items.AIR || isBucketItem(item)) continue;
        req.merge(item, 1, Integer::sum);
        double d2 = pos.getSquaredDistance(playerPos);
        if (d2 < minDist.getOrDefault(item, Double.MAX_VALUE)) minDist.put(item, d2);
      }
      List<Item> sorted = new ArrayList<>(req.keySet());
      sorted.sort((a, b) -> {
        boolean az = !InvHelper.hasItemAnywhere(inv, a), bz = !InvHelper.hasItemAnywhere(inv, b);
        return az != bz ? (az ? -1 : 1) : Double.compare(minDist.getOrDefault(a, Double.MAX_VALUE), minDist.getOrDefault(b, Double.MAX_VALUE));
      });
      int emptySlots = InvHelper.countEmptySlots(inv);
      Map<Item, Integer> missing = new LinkedHashMap<>();
      for (Item item : sorted) {
        if (onCooldown != null && onCooldown.test(item)) continue;
        int need = req.get(item) - InvHelper.countItem(inv, item);
        if (item == Items.WATER_BUCKET) need = Math.min(need, Math.max(1, Math.min(8, emptySlots)));
        if (need > 0) missing.put(item, need);
      }
      return missing;
    }

    public int countRemainingInCurrentLayer(ClientWorld world) {
      if (world == null) return 0;
      int rem = 0;
      for (BlockPos pos : layerList(currentY))
        if (world.isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4) && !isMatch(world.getBlockState(pos), map.get(pos))) rem++;
      return rem;
    }

    private double scoreTask(MinecraftClient client, ClientPlayerEntity player, AtbEasyPlace ep, Task t, BlockPos pPos, boolean close, int layerY) {
      double score = Math.sqrt(t.pos.getSquaredDistance(pPos)) + failCounts.getOrDefault(t.pos, 0) * 10.0;
      if (t.needsBreak && close) score -= 10.0;
      if (t.needsAdjust && close) score -= 14.0;
      if (close && AtbMovement.isLegitNoSpoofNow(client, player, t, ep)) score -= 2.0;
      Item req = getRequiredItem(t.expected, client.world.getBlockState(t.pos));
      if (!t.needsBreak && !t.needsAdjust && req != Items.AIR && player.getMainHandStack().isOf(req)) score -= 2.4;
      BlockPos ref = (lastDonePos != null && lastDonePos.getY() == layerY) ? lastDonePos : pPos;
      if (lastDonePos != null && lastDonePos.getY() == layerY) {
        int dx = t.pos.getX() - lastDonePos.getX(), dz = t.pos.getZ() - lastDonePos.getZ(), man = Math.abs(dx) + Math.abs(dz);
        if (man <= 1) score -= 4.0; else if (man <= 2) score -= 2.0;
        if (man <= 4 && (lastSweepDx != 0 || lastSweepDz != 0) && (Integer.compare(dx, 0) * lastSweepDx + Integer.compare(dz, 0) * lastSweepDz) > 0) score -= 3.2;
      }
      if (lastDoneState != null) {
        if (AtbSpoofPipeline.matchesOrientation(t.expected, lastDoneState)) score -= 3.5;
        else if (t.expected.getBlock() == lastDoneState.getBlock()) score -= 1.0;
      }
      if (!close) {
        if (localDensity(t.pos, layerY) <= 3) score += 16.0;
        if (!isSameWing(ref, t.pos, layerY)) score += 65.0;
      }
      return score;
    }
    public Optional<Task> selectNext(MinecraftClient client, ClientPlayerEntity player, AtbEasyPlace easyPlace) {
      return selectNext(client, player, easyPlace, null);
    }

    public Optional<Task> selectNext(MinecraftClient client, ClientPlayerEntity player, AtbEasyPlace easyPlace, Predicate<Item> onCooldown) {
      ClientWorld world = client.world;
      PlayerInventory inv = player.getInventory();
      BlockPos pPos = player.getBlockPos();
      long now = System.currentTimeMillis();

      for (int y : layers.keySet()) {
        if (y >= currentY) break;
        for (BlockPos pos : layers.get(y)) {
          if (world.isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4) && !isMatch(world.getBlockState(pos), map.get(pos))) { currentY = y; break; }
        }
        if (currentY == y) break;
      }

      Integer scanY = currentY;
      while (scanY != null && scanY <= maxY) {
        int y = scanY;
        ensureLayerOccupancy(y);
        Task bestClose = null, bestWalk = null, bestDelayed = null;
        int minCloseP = 99, minWalkP = 99, minDelP = 99;
        double bestCloseSc = Double.MAX_VALUE, bestWalkSc = Double.MAX_VALUE;
        long bestDelSc = Long.MAX_VALUE;
        boolean unfinished = false, hasOrderableMissing = false;
        BlockPos nearestUnloaded = null;
        double unloadedD2 = Double.MAX_VALUE;

        for (BlockPos pos : layerList(y)) {
          if (!world.isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)) {
            unfinished = true;
            double d2 = pos.getSquaredDistance(pPos);
            if (d2 < unloadedD2) { unloadedD2 = d2; nearestUnloaded = pos; }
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
          if (dry && !InvHelper.hasItemAnywhere(inv, Items.BUCKET)) { needsBreak = true; dry = false; item = exp.getBlock().asItem(); }
          if (needsBreak && !hasExposedFace(world, pos)) continue;
          if (!adjust && !needsBreak) {
            if (item == Items.AIR) continue;
            if (!InvHelper.hasItemAnywhere(inv, item)) {
              if (!isBucketItem(item) && (onCooldown == null || !onCooldown.test(item))) hasOrderableMissing = true;
              continue;
            }
            if (!water && !dry && !hasSupportForExpected(world, pos, exp)) continue;
            if (water && act.isAir() && !hasAnySupportNeighbor(world, pos)) continue;
          }

          Phase ph = adjust ? Phase.MAIN : classify(exp, act);
          Task t = new Task(pos, exp, ph, needsBreak, adjust);
          boolean isDef = deferred.getOrDefault(pos, 0L) > now;
          boolean reqLegit = !needsBreak && !adjust && (AtbEasyPlace.isStrictNoSpoof(exp) || AtbSpoofPipeline.prefersLegitStandSpot(exp));
          boolean readyHere = !isDef && (reqLegit ? AtbMovement.isLegitNoSpoofNow(client, player, t, easyPlace) : AtbMovement.canPlaceNow(client, player, t, easyPlace));

          if (readyHere) {
            if (ph.prio < minCloseP) { minCloseP = ph.prio; bestClose = t; bestCloseSc = scoreTask(client, player, easyPlace, t, pPos, true, y); }
            else if (ph.prio == minCloseP) {
              double sc = scoreTask(client, player, easyPlace, t, pPos, true, y);
              if (sc < bestCloseSc) { bestCloseSc = sc; bestClose = t; }
            }
          } else if (!isDef) {
            if (bestClose == null) {
              if (ph.prio < minWalkP) { minWalkP = ph.prio; bestWalk = t; bestWalkSc = scoreTask(client, player, easyPlace, t, pPos, false, y); }
              else if (ph.prio == minWalkP) {
                double sc = scoreTask(client, player, easyPlace, t, pPos, false, y);
                if (sc < bestWalkSc) { bestWalkSc = sc; bestWalk = t; }
              }
            }
          } else if (bestClose == null && bestWalk == null) {
            long ds = deferred.getOrDefault(pos, 0L) + Math.round(Math.sqrt(pos.getSquaredDistance(pPos)) * 10.0);
            if (ph.prio < minDelP || (ph.prio == minDelP && ds < bestDelSc)) { minDelP = ph.prio; bestDelSc = ds; bestDelayed = t; }
          }
        }

        if (!unfinished) {
          if (y == currentY) {
            failCounts.clear(); deferred.clear(); lastDonePos = null; lastDoneState = null; lastSweepDx = 0; lastSweepDz = 0;
            Integer nk = layers.higherKey(currentY);
            if (nk == null) { currentY = maxY + 1; break; }
            currentY = nk; scanY = currentY; continue;
          }
          scanY = layers.higherKey(y); continue;
        }
        if (bestClose != null) { currentY = y; return Optional.of(bestClose); }
        if (bestWalk != null) { currentY = y; return Optional.of(bestWalk); }
        if (bestDelayed != null) { currentY = y; return Optional.of(bestDelayed); }
        if (nearestUnloaded != null) { currentY = y; return Optional.of(new Task(nearestUnloaded, map.get(nearestUnloaded), Phase.MAIN, false, false)); }
        if (hasOrderableMissing) { currentY = y; return Optional.empty(); }
        scanY = layers.higherKey(y);
      }
      return Optional.empty();
    }

    private boolean hasExposedFace(ClientWorld w, BlockPos p) {
      for (Direction d : Direction.values()) {
        BlockPos np = p.offset(d); BlockState s = w.getBlockState(np);
        if (s.isAir() || s.isReplaceable() || s.getCollisionShape(w, np).isEmpty()) return true;
      }
      return false;
    }

    private boolean isSolidBlock(ClientWorld w, BlockPos p) {
      BlockState s = w.getBlockState(p);
      return !s.isAir() && !s.isReplaceable() && !s.getCollisionShape(w, p).isEmpty();
    }

    private boolean hasSupportForExpected(ClientWorld w, BlockPos p, BlockState exp) {
      String face = AtbSpoofPipeline.getPropValByName(exp, "face");
      if ("floor".equals(face)) return isSolidBlock(w, p.down());
      if ("ceiling".equals(face)) return isSolidBlock(w, p.up());
      if ("wall".equals(face) && exp.contains(Properties.HORIZONTAL_FACING)) {
        return isSolidBlock(w, p.offset(exp.get(Properties.HORIZONTAL_FACING).getOpposite()));
      }
      if ((exp.isOf(Blocks.REDSTONE_WALL_TORCH) || exp.isOf(Blocks.WALL_TORCH) || exp.isOf(Blocks.SOUL_WALL_TORCH)
        || exp.isOf(Blocks.LADDER) || exp.isOf(Blocks.TRIPWIRE_HOOK)) && exp.contains(Properties.HORIZONTAL_FACING)) {
        return isSolidBlock(w, p.offset(exp.get(Properties.HORIZONTAL_FACING).getOpposite()));
      }
      Block b = exp.getBlock();
      if (b instanceof RedstoneWireBlock || b instanceof RepeaterBlock || b instanceof ComparatorBlock
        || b instanceof AbstractRailBlock || b instanceof CarpetBlock || b instanceof SugarCaneBlock
        || b instanceof AbstractPressurePlateBlock || b instanceof SnowBlock
        || exp.isOf(Blocks.REDSTONE_TORCH) || exp.isOf(Blocks.TORCH) || exp.isOf(Blocks.SOUL_TORCH)) {
        return isSolidBlock(w, p.down());
      }
      return hasAnySupportNeighbor(w, p);
    }

    private boolean hasAnySupportNeighbor(ClientWorld w, BlockPos p) {
      for (Direction d : Direction.values()) if (isSolidBlock(w, p.offset(d))) return true;
      return false;
    }

    public static Phase classify(BlockState exp, BlockState act) {
      Block b = exp.getBlock();
      if (b instanceof LeavesBlock && (needsWaterBucketAction(act, exp) || needsDryBucketAction(act, exp))) return Phase.MAIN;
      if (b instanceof FluidBlock || needsWaterBucketAction(act, exp) || needsDryBucketAction(act, exp)) return Phase.FLUID;
      if (b instanceof RedstoneWireBlock || b instanceof TorchBlock || b instanceof AbstractRailBlock
        || b instanceof CarpetBlock || b instanceof SugarCaneBlock || b instanceof LeverBlock
        || b instanceof ButtonBlock || b instanceof RepeaterBlock || b instanceof ComparatorBlock) return Phase.FRAGILE;
      return Phase.MAIN;
    }

    public static boolean isStepComplete(BlockState actual, BlockState expected, boolean wasFluidAction) {
      if (isMatch(actual, expected)) return true;
      if (wasFluidAction) return false;
      return (needsWaterBucketAction(actual, expected) && AtbSpoofPipeline.matchesOrientation(actual, expected))
        || needsAdjustAction(actual, expected);
    }

    public static boolean isMatch(BlockState a, BlockState e) {
      if (a == e) return true;
      if (e.isOf(Blocks.WATER) || e.isOf(Blocks.LAVA)) return !isStillFluid(e) || (a.getBlock() == e.getBlock() && isStillFluid(a));
      if (!AtbSpoofPipeline.matchesOrientation(a, e)) return false;
      if (e.contains(Properties.WATERLOGGED) && a.contains(Properties.WATERLOGGED) && a.get(Properties.WATERLOGGED) != e.get(Properties.WATERLOGGED)) return false;
      if (e.contains(Properties.DELAY) && a.contains(Properties.DELAY) && !a.get(Properties.DELAY).equals(e.get(Properties.DELAY))) return false;
      if (e.contains(Properties.COMPARATOR_MODE) && a.contains(Properties.COMPARATOR_MODE) && a.get(Properties.COMPARATOR_MODE) != e.get(Properties.COMPARATOR_MODE)) return false;
      return !(e.getBlock() instanceof LeverBlock && e.contains(Properties.POWERED) && a.contains(Properties.POWERED) && a.get(Properties.POWERED) != e.get(Properties.POWERED));
    }

    public double getProgressPercent(ClientWorld world) {
      if (map.isEmpty() || world == null) return 0.0;
      long now = System.currentTimeMillis();
      if (now - lastProgressCalcMs < 1000L) return cachedProgressPct;
      lastProgressCalcMs = now;
      int done = 0;
      for (var e : map.entrySet()) {
        BlockPos k = e.getKey();
        if (world.isChunkLoaded(k.getX() >> 4, k.getZ() >> 4) && isMatch(world.getBlockState(k), e.getValue())) done++;
      }
      cachedProgressPct = (done * 100.0) / map.size();
      return cachedProgressPct;
    }
  }
}
