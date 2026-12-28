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

import java.lang.reflect.Method;
import java.util.*;
import java.util.function.Predicate;

public final class AtbLitematica {

  public record SchematicHit(BlockPos pos, BlockState state) {}
  public record SyncedSchematic(String displayName, Map<BlockPos, BlockState> worldBlocks) {}
  private static final class PosList extends ArrayList<BlockPos> {}

  private record LayerFilter(boolean active, String mode, String axis, int singleVal, int minVal, int maxVal, Object rangeObj, Method withinIntMethod) {
    boolean allows(int x, int y, int z) {
      if (!active) return true;
      if (rangeObj != null && withinIntMethod != null) {
        try {
          return Boolean.TRUE.equals(withinIntMethod.invoke(rangeObj, x, y, z));
        } catch (Throwable ignored) {}
      }
      int coord = "X".equalsIgnoreCase(axis) ? x : ("Z".equalsIgnoreCase(axis) ? z : y);
      return switch (mode) {
        case "SINGLE_LAYER" -> coord == singleVal;
        case "ALL_BELOW" -> coord <= maxVal;
        case "ALL_ABOVE" -> coord >= minVal;
        case "LAYER_RANGE" -> coord >= minVal && coord <= maxVal;
        default -> true;
      };
    }

    int clampMinY(int y1) {
      if (!active || !"Y".equalsIgnoreCase(axis)) return y1;
      return switch (mode) {
        case "SINGLE_LAYER" -> Math.max(y1, singleVal);
        case "ALL_ABOVE", "LAYER_RANGE" -> Math.max(y1, minVal);
        default -> y1;
      };
    }

    int clampMaxY(int y2) {
      if (!active || !"Y".equalsIgnoreCase(axis)) return y2;
      return switch (mode) {
        case "SINGLE_LAYER" -> Math.min(y2, singleVal);
        case "ALL_BELOW", "LAYER_RANGE" -> Math.min(y2, maxVal);
        default -> y2;
      };
    }
  }

  private AtbLitematica() {}

  public static World getSchematicWorld() {
    try {
      Class<?> handler = Class.forName("fi.dy.masa.litematica.world.SchematicWorldHandler");
      Object w = handler.getMethod("getSchematicWorld").invoke(null);
      return (w instanceof World world) ? world : null;
    } catch (Throwable ignored) { return null; }
  }

  private static LayerFilter readLitematicaLayerFilter() {
    try {
      Class<?> dm = Class.forName("fi.dy.masa.litematica.data.DataManager");
      Object lr = dm.getMethod("getRenderLayerRange").invoke(null);
      if (lr == null) return new LayerFilter(false, "ALL", "Y", 0, Integer.MIN_VALUE, Integer.MAX_VALUE, null, null);

      Object modeObj = lr.getClass().getMethod("getLayerMode").invoke(lr);
      String mode = (modeObj != null) ? modeObj.toString().toUpperCase(Locale.ROOT) : "ALL";
      if (mode.equals("ALL") || mode.isBlank()) {
        return new LayerFilter(false, "ALL", "Y", 0, Integer.MIN_VALUE, Integer.MAX_VALUE, lr, null);
      }

      String axis = "Y";
      try {
        Object ax = lr.getClass().getMethod("getAxis").invoke(lr);
        if (ax != null) axis = ax.toString().toUpperCase(Locale.ROOT);
      } catch (Throwable ignored) {}

      int singleVal = invokeInt(lr, "getLayerSingle", 0);
      int belowVal = invokeInt(lr, "getLayerBelow", Integer.MAX_VALUE);
      int aboveVal = invokeInt(lr, "getLayerAbove", Integer.MIN_VALUE);
      int rangeMin = invokeInt(lr, "getLayerRangeMin", Integer.MIN_VALUE);
      int rangeMax = invokeInt(lr, "getLayerRangeMax", Integer.MAX_VALUE);

      int minVal = "ALL_ABOVE".equals(mode) ? aboveVal : rangeMin;
      int maxVal = "ALL_BELOW".equals(mode) ? belowVal : rangeMax;

      Method m = null;
      try {
        m = lr.getClass().getMethod("isPositionWithinRange", int.class, int.class, int.class);
      } catch (Throwable ignored) {}

      return new LayerFilter(true, mode, axis, singleVal, minVal, maxVal, lr, m);
    } catch (Throwable ignored) {
      return new LayerFilter(false, "ALL", "Y", 0, Integer.MIN_VALUE, Integer.MAX_VALUE, null, null);
    }
  }

  private static int invokeInt(Object obj, String method, int def) {
    try {
      Object v = obj.getClass().getMethod(method).invoke(obj);
      if (v instanceof Number n) return n.intValue();
    } catch (Throwable ignored) {}
    return def;
  }

  public static boolean tryAdvanceSingleLayer(MinecraftClient client, int nextY) {
    World schemWorld = getSchematicWorld();
    if (schemWorld == null || client == null || client.player == null) return false;
    LayerFilter f = readLitematicaLayerFilter();
    if (!f.active() || !"SINGLE_LAYER".equals(f.mode()) || !"Y".equalsIgnoreCase(f.axis()) || f.rangeObj() == null) {
      return false;
    }

    int foundY = findNextLayerYWithBlocks(schemWorld, client, nextY);
    if (foundY == Integer.MIN_VALUE) return false;

    try {
      f.rangeObj().getClass().getMethod("setLayerSingle", int.class).invoke(f.rangeObj(), foundY);
      return true;
    } catch (Throwable ignored) {
      try {
        f.rangeObj().getClass().getMethod("moveLayer", int.class).invoke(f.rangeObj(), foundY - f.singleVal());
        return true;
      } catch (Throwable ignored2) {
        return false;
      }
    }
  }

  private static int findNextLayerYWithBlocks(World schemWorld, MinecraftClient client, int startY) {
    int bestY = Integer.MAX_VALUE;
    try {
      Class<?> dm = Class.forName("fi.dy.masa.litematica.data.DataManager");
      Object pm = dm.getMethod("getSchematicPlacementManager").invoke(null);
      Object allObj = pm.getClass().getMethod("getAllSchematicsPlacements").invoke(pm);
      if (allObj instanceof Collection<?> placements) {
        for (Object p : placements) {
          boolean enabled = true;
          try { enabled = Boolean.TRUE.equals(p.getClass().getMethod("isEnabled").invoke(p)); } catch (Throwable ignored) {}
          if (!enabled) continue;
          Object boxesObj = null;
          for (String mName : new String[]{"getAllSubRegionBoxes", "getSubRegionBoxes"}) {
            try { boxesObj = p.getClass().getMethod(mName).invoke(p); break; } catch (Throwable ignored) {}
          }
          Collection<?> boxes = (boxesObj instanceof Map<?, ?> mp) ? mp.values()
            : (boxesObj instanceof Collection<?> col ? col : List.of());
          for (Object box : boxes) {
            int y = findFirstNonAirYInBox(schemWorld, box, startY, bestY - 1);
            if (y != Integer.MIN_VALUE && y < bestY) bestY = y;
          }
          if (boxes.isEmpty()) {
            try {
              Object enc = p.getClass().getMethod("getEnclosingBox").invoke(p);
              int y = findFirstNonAirYInBox(schemWorld, enc, startY, bestY - 1);
              if (y != Integer.MIN_VALUE && y < bestY) bestY = y;
            } catch (Throwable ignored) {}
          }
        }
      }
    } catch (Throwable ignored) {}
    return bestY == Integer.MAX_VALUE ? Integer.MIN_VALUE : bestY;
  }

  private static int findFirstNonAirYInBox(World w, Object box, int minY, int maxAllowedY) {
    if (box == null) return Integer.MIN_VALUE;
    BlockPos p1 = tryPos(box, "getPos1", "pos1"), p2 = tryPos(box, "getPos2", "pos2");
    if (p1 == null || p2 == null) return Integer.MIN_VALUE;
    int x1 = Math.min(p1.getX(), p2.getX()), x2 = Math.max(p1.getX(), p2.getX());
    int y1 = Math.max(minY, Math.min(p1.getY(), p2.getY()));
    int y2 = Math.min(maxAllowedY, Math.max(p1.getY(), p2.getY()));
    int z1 = Math.min(p1.getZ(), p2.getZ()), z2 = Math.max(p1.getZ(), p2.getZ());
    if (y1 > y2 || (long) (x2 - x1 + 1) * (z2 - z1 + 1) > 250_000L) return Integer.MIN_VALUE;

    BlockPos.Mutable m = new BlockPos.Mutable();
    for (int y = y1; y <= y2; y++) {
      for (int x = x1; x <= x2; x++) {
        for (int z = z1; z <= z2; z++) {
          m.set(x, y, z);
          if (!w.getBlockState(m).isAir()) return y;
        }
      }
    }
    return Integer.MIN_VALUE;
  }

  public static Optional<SyncedSchematic> readActiveSchematic(MinecraftClient client) {
    World schemWorld = getSchematicWorld();
    if (schemWorld == null || client.player == null) return Optional.empty();

    LayerFilter filter = readLitematicaLayerFilter();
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
            for (Object box : mapBoxes.values()) scanBox(schemWorld, box, filter, blocks);
          } else if (boxesObj instanceof Collection<?> colBoxes) {
            for (Object box : colBoxes) scanBox(schemWorld, box, filter, blocks);
          } else {
            try {
              Object enc = p.getClass().getMethod("getEnclosingBox").invoke(p);
              if (enc != null) scanBox(schemWorld, enc, filter, blocks);
            } catch (Throwable ignored) {}
          }
        }
      }
    } catch (Throwable ignored) {}

    if (blocks.isEmpty()) {
      BlockPos c = client.player.getBlockPos();
      int r = 48;
      int minY = filter.clampMinY(Math.max(schemWorld.getBottomY(), c.getY() - 24));
      int maxY = filter.clampMaxY(Math.min(schemWorld.getTopYInclusive(), c.getY() + 40));
      BlockPos.Mutable m = new BlockPos.Mutable();
      for (int y = minY; y <= maxY; y++) {
        for (int x = c.getX() - r; x <= c.getX() + r; x++) {
          for (int z = c.getZ() - r; z <= c.getZ() + r; z++) {
            if (!filter.allows(x, y, z)) continue;
            m.set(x, y, z);
            BlockState st = schemWorld.getBlockState(m);
            if (!st.isAir()) blocks.put(m.toImmutable(), st);
          }
        }
      }
    }
    return blocks.isEmpty() ? Optional.empty() : Optional.of(new SyncedSchematic(name, blocks));
  }

  private static void scanBox(World w, Object box, LayerFilter filter, Map<BlockPos, BlockState> out) {
    if (box == null) return;
    BlockPos p1 = tryPos(box, "getPos1", "pos1"), p2 = tryPos(box, "getPos2", "pos2");
    if (p1 == null || p2 == null) return;
    int x1 = Math.min(p1.getX(), p2.getX()), x2 = Math.max(p1.getX(), p2.getX());
    int y1 = filter.clampMinY(Math.min(p1.getY(), p2.getY()));
    int y2 = filter.clampMaxY(Math.max(p1.getY(), p2.getY()));
    if (y1 > y2) return;
    int z1 = Math.min(p1.getZ(), p2.getZ()), z2 = Math.max(p1.getZ(), p2.getZ());
    if ((long) (x2 - x1 + 1) * (y2 - y1 + 1) * (z2 - z1 + 1) > 2_000_000L) return;

    BlockPos.Mutable m = new BlockPos.Mutable();
    for (int y = y1; y <= y2; y++) {
      for (int x = x1; x <= x2; x++) {
        for (int z = z1; z <= z2; z++) {
          if (!filter.allows(x, y, z)) continue;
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
    LayerFilter filter = readLitematicaLayerFilter();
    Vec3d eye = client.player.getEyePos(), dir = client.player.getRotationVec(1.0f);
    BlockPos last = null;

    for (double d = 0.35; d <= maxReach; d += 0.12) {
      BlockPos pos = BlockPos.ofFloored(eye.add(dir.multiply(d)));
      if (pos.equals(last)) continue;
      last = pos;
      if (!filter.allows(pos.getX(), pos.getY(), pos.getZ())) continue;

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
    public record Task(BlockPos pos, BlockState expected, Phase phase, boolean needsBreak, boolean needsAdjust) {}

    private final TreeMap<Integer, PosList> layers = new TreeMap<>();
    private final Map<BlockPos, BlockState> map = new HashMap<>();
    private final Map<BlockPos, Integer> failCounts = new HashMap<>();
    private final Map<BlockPos, Long> deferred = new HashMap<>();
    private final Set<Long> layerCoarseOcc = new HashSet<>();
    private final Set<Long> layerExactXZ = new HashSet<>();
    private int occBuiltY = Integer.MIN_VALUE;
    private int currentY = 0, maxY = 0;
    private String loadedName = "Chua load";
    private BlockPos lastDonePos = null;
    private BlockState lastDoneState = null;
    private int lastSweepDx = 0, lastSweepDz = 0;

    public void load(String name, Map<BlockPos, BlockState> blocks) {
      layers.clear(); map.clear(); failCounts.clear(); deferred.clear();
      layerCoarseOcc.clear(); layerExactXZ.clear(); occBuiltY = Integer.MIN_VALUE;
      lastDonePos = null; lastDoneState = null; lastSweepDx = 0; lastSweepDz = 0;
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

    public boolean isAllFinished(ClientWorld world) {
      if (map.isEmpty() || world == null) return false;
      if (currentY > maxY) return true;
      for (var e : map.entrySet()) {
        BlockPos k = e.getKey();
        if (!world.isChunkLoaded(k.getX() >> 4, k.getZ() >> 4)) return false;
        if (!isMatch(world.getBlockState(k), e.getValue())) return false;
      }
      return true;
    }

    public void recordSuccess(BlockPos pos, BlockState state) {
      failCounts.remove(pos);
      deferred.remove(pos);
      if (lastDonePos != null && lastDonePos.getY() == pos.getY()) {
        int dx = Integer.compare(pos.getX(), lastDonePos.getX());
        int dz = Integer.compare(pos.getZ(), lastDonePos.getZ());
        if (dx != 0 || dz != 0) { lastSweepDx = dx; lastSweepDz = dz; }
      }
      lastDonePos = pos;
      lastDoneState = state;
    }

    private List<BlockPos> layerList(int y) {
      PosList l = layers.get(y);
      return l != null ? l : List.of();
    }

    private List<BlockPos> currentLayerList() {
      return layerList(currentY);
    }

    private static long packXZ(int x, int z) {
      return (((long) x) << 32) | (z & 0xffffffffL);
    }

    public static boolean isBucketItem(Item item) {
      return item == Items.LAVA_BUCKET || item == Items.BUCKET;
    }

    private void ensureLayerOccupancy(int y) {
      if (occBuiltY == y) return;
      occBuiltY = y;
      layerCoarseOcc.clear();
      layerExactXZ.clear();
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
        for (int dx = -1; dx <= 1 && !found; dx++) {
          for (int dz = -1; dz <= 1; dz++) {
            if (layerCoarseOcc.contains(packXZ(mx + dx, mz + dz))) { found = true; break; }
          }
        }
        if (!found) return false;
      }
      return true;
    }

    private int localDensity(BlockPos p, int layerY) {
      ensureLayerOccupancy(layerY);
      int c = 0;
      for (int dx = -1; dx <= 1; dx++) {
        for (int dz = -1; dz <= 1; dz++) {
          if (layerExactXZ.contains(packXZ(p.getX() + dx, p.getZ() + dz))) c++;
        }
      }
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
      if (!AtbSpoofPipeline.matchesOrientation(actual, expected)) r    public Item findPriorityMissingItem(
      ClientWorld world, BlockPos playerPos, PlayerInventory inv, Predicate<Item> onCooldown
    ) {
      int activePrio = 99;
      for (BlockPos pos : currentLayerList()) {
        if (!world.isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)) continue;
        BlockState exp = map.get(pos), act = world.getBlockState(pos);
        if (isMatch(act, exp)) continue;
        Item item = getRequiredItem(exp, act);
        if (item == Items.AIR || isBucketItem(item)) continue;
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
        if (item == Items.AIR || isBucketItem(item)) continue;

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
        if (item == Items.AIR || isBucketItem(item)) continue;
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

      int emptySlots = InvHelper.countEmptySlots(inv);
      Map<Item, Integer> missing = new LinkedHashMap<>();
      for (Item item : sorted) {
        if (onCooldown != null && onCooldown.test(item)) continue;
        int have = InvHelper.countItem(inv, item);
        int need = req.get(item) - have;
        if (item == Items.WATER_BUCKET) {
          int cap = Math.max(1, Math.min(8, emptySlots));
          need = Math.min(need, cap);
        }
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

    private double scoreTask(
      MinecraftClient client, ClientPlayerEntity player, AtbEasyPlace easyPlace,
      Task t, BlockPos playerPos, boolean close, int layerY
    ) {
      double dist = Math.sqrt(t.pos.getSquaredDistance(playerPos));
      double score = dist + failCounts.getOrDefault(t.pos, 0) * 10.0;
      if (t.needsBreak && close) score -= 10.0;
      if (t.needsAdjust && close) score -= 14.0;
      if (close && AtbMovement.isLegitNoSpoofNow(client, player, t, easyPlace)) score -= 2.0;

      Item reqItem = getRequiredItem(t.expected, client.world.getBlockState(t.pos));
      if (!t.needsBreak && !t.needsAdjust && reqItem != Items.AIR && player.getMainHandStack().isOf(reqItem)) {
        score -= 2.4;
      }

      BlockPos ref = (lastDonePos != null && lastDonePos.getY() == layerY) ? lastDonePos : playerPos;
      if (lastDonePos != null && lastDonePos.getY() == layerY) {
        int dx = t.pos.getX() - lastDonePos.getX();
        int dz = t.pos.getZ() - lastDonePos.getZ();
        int man = Math.abs(dx) + Math.abs(dz);
        if (man <= 1) score -= 4.0;
        else if (man <= 2) score -= 2.0;
        if (man <= 4 && (lastSweepDx != 0 || lastSweepDz != 0)) {
          int dot = Integer.compare(dx, 0) * lastSweepDx + Integer.compare(dz, 0) * lastSweepDz;
          if (dot > 0) score -= 3.2;
        }
      }
      if (lastDoneState != null) {
        if (AtbSpoofPipeline.matchesOrientation(t.expected, lastDoneState)) {
          score -= 3.5;
        } else if (t.expected.getBlock() == lastDoneState.getBlock()) {
          score -= 1.0;
        }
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

          if (needsBreak && !hasExposedFace(world, pos)) {
            continue;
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
            && (AtbEasyPlace.isStrictNoSpoof(exp) || AtbSpoofPipeline.prefersLegitStandSpot(exp));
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
            lastDonePos = null; lastDoneState = null; lastSweepDx = 0; lastSweepDz = 0;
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

    private boolean hasExposedFace(ClientWorld world, BlockPos pos) {
      for (Direction d : Direction.values()) {
        BlockPos np = pos.offset(d);
        BlockState s = world.getBlockState(np);
        if (s.isAir() || s.isReplaceable() || s.getCollisionShape(world, np).isEmpty()) return true;
      }
      return false;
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
