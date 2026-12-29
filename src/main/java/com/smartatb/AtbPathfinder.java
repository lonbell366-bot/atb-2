package com.smartatb;

import com.smartatb.AtbCore.Config;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.BlockPos;

import java.util.*;

public final class AtbPathfinder {

  private record Node(BlockPos pos, double g, double f, Node parent) {}

  public static BlockPos resolveSafeStart(ClientWorld w, ClientPlayerEntity p) {
    BlockPos raw = p.getBlockPos();
    if (w == null) return raw;
    if (!w.getBlockState(raw.down()).getCollisionShape(w, raw.down()).isEmpty()) return raw;
    double px = p.getX(), py = p.getY(), pz = p.getZ();
    BlockPos best = raw;
    double bestD2 = Double.MAX_VALUE;
    double[] offs = {-0.29, 0.0, 0.29};
    for (double ox : offs) {
      for (double oz : offs) {
        BlockPos cand = BlockPos.ofFloored(px + ox, py + 0.05, pz + oz);
        if (!w.getBlockState(cand.down()).getCollisionShape(w, cand.down()).isEmpty()
          && w.getBlockState(cand).getCollisionShape(w, cand).isEmpty()
          && w.getBlockState(cand.up()).getCollisionShape(w, cand.up()).isEmpty()) {
          double d2 = (px - (cand.getX() + 0.5)) * (px - (cand.getX() + 0.5))
            + (pz - (cand.getZ() + 0.5)) * (pz - (cand.getZ() + 0.5));
          if (d2 < bestD2) { bestD2 = d2; best = cand; }
        }
      }
    }
    return best;
  }

  public List<BlockPos> findPathToPlace(
    ClientWorld world, ClientPlayerEntity player, BlockPos start,
    BlockPos target, BlockState expected, boolean needsBreak, boolean needsAdjust,
    int buildLayerY, boolean requireLegitSpot
  ) {
    return findPathInternal(world, player, start, target, expected, needsBreak, needsAdjust, buildLayerY, requireLegitSpot, false);
  }

  public List<BlockPos> findPathAboveOnly(
    ClientWorld world, ClientPlayerEntity player, BlockPos start,
    BlockPos target, BlockState expected, boolean needsBreak, boolean needsAdjust,
    int buildLayerY, boolean requireLegitSpot
  ) {
    return findPathInternal(world, player, start, target, expected, needsBreak, needsAdjust, buildLayerY, requireLegitSpot, true);
  }

  private List<BlockPos> findPathInternal(
    ClientWorld world, ClientPlayerEntity player, BlockPos start,
    BlockPos target, BlockState expected, boolean needsBreak, boolean needsAdjust,
    int buildLayerY, boolean requireLegitSpot, boolean aboveOnly
  ) {
    BlockPos safeStart = resolveSafeStart(world, player);
    boolean targetHasWater = world.isChunkLoaded(target.getX() >> 4, target.getZ() >> 4)
      && !world.getBlockState(target).getFluidState().isEmpty();
    double reach = targetHasWater
      ? Math.min(3.35, Math.max(3.00, Config.get().closePlaceReach))
      : Math.min(4.15, Math.max(3.95, Config.get().closePlaceReach));

    boolean onlyLegitGate = !needsBreak && !needsAdjust && AtbEasyPlace.isNoSpoofGate(expected);
    boolean strictLegit = requireLegitSpot || onlyLegitGate;
    boolean wantAbove = !needsBreak && !needsAdjust;
    int flexMinY = Math.min(safeStart.getY(), buildLayerY) - 2;

    if (wantAbove) {
      if (safeStart.getY() >= buildLayerY + 1) {
        List<BlockPos> stayTop = search(world, player, safeStart, target, expected, false, false, reach,
          buildLayerY + 1, buildLayerY, false, strictLegit, true, false, true, 8000);
        if (!stayTop.isEmpty()) return stayTop;

        List<BlockPos> stayTopWet = search(world, player, safeStart, target, expected, false, false, reach,
          buildLayerY + 1, buildLayerY, false, onlyLegitGate, true, true, true, 8000);
        if (!stayTopWet.isEmpty()) return stayTopWet;
      }

      List<BlockPos> climbDry = search(world, player, safeStart, target, expected, false, false, reach,
        flexMinY, buildLayerY, false, strictLegit, true, false, true, 8000);
      if (!climbDry.isEmpty()) return climbDry;

      List<BlockPos> climbWet = search(world, player, safeStart, target, expected, false, false, reach,
        flexMinY, buildLayerY, false, onlyLegitGate, true, true, true, 9000);
      if (!climbWet.isEmpty()) return climbWet;

      if (aboveOnly) return List.of();
    }

    List<BlockPos> dryPath = search(world, player, safeStart, target, expected, needsBreak, needsAdjust, reach,
      flexMinY, buildLayerY, false, strictLegit, true, false, false, 7000);
    if (!dryPath.isEmpty()) return dryPath;

    List<BlockPos> anyPath = search(world, player, safeStart, target, expected, needsBreak, needsAdjust, reach,
      flexMinY, buildLayerY, false, onlyLegitGate, true, true, false, 9500);
    if (!anyPath.isEmpty()) return anyPath;

    return search(world, player, safeStart, target, expected, needsBreak, needsAdjust, reach,
      flexMinY, buildLayerY, true, false, true, true, false, 9500);
  }

  private List<BlockPos> search(
    ClientWorld world, ClientPlayerEntity player, BlockPos start, BlockPos target,
    BlockState expected, boolean needsBreak, boolean needsAdjust, double reach,
    int minAllowedY, int buildLayerY, boolean allowPartial, boolean requireLegitSpot,
    boolean allowGapJump, boolean allowWet, boolean requireGoalAbove, int maxSteps
  ) {
    PriorityQueue<Node> open = new PriorityQueue<>(Comparator.comparingDouble(Node::f));
    Map<BlockPos, Double> bestG = new HashMap<>();
    double startDist = Math.sqrt(start.getSquaredDistance(target));
    Node startNode = new Node(start, 0.0, startDist * 1.12, null);
    open.add(startNode);
    bestG.put(start, 0.0);

    Node closest = startNode;
    double closestD2 = start.getSquaredDistance(target);

    Node bestSpoofFallback = null;
    int extraStepsAfterFallback = 0;
    boolean targetLoaded = world.isChunkLoaded(target.getX() >> 4, target.getZ() >> 4);
    double maxCheckD2 = (reach + 0.65) * (reach + 0.65);

    int steps = 0;
    while (!open.isEmpty() && steps++ < maxSteps) {
      Node cur = open.poll();
      if (cur.g > bestG.getOrDefault(cur.pos, Double.MAX_VALUE) + 1e-6) continue;

      double d2 = cur.pos.getSquaredDistance(target);
      if (cur != startNode && !cur.pos.equals(target) && !cur.pos.up().equals(target)) {
        if (d2 < closestD2 && (!requireGoalAbove || cur.pos.getY() >= target.getY() + 1)) {
          closestD2 = d2;
          closest = cur;
        }

        int dy = cur.pos.getY() - target.getY();
        boolean heightOk = requireGoalAbove ? (dy >= 1 && dy <= 2) : (dy >= -1 && dy <= 2);
        if (heightOk && d2 >= 1.0 && d2 <= maxCheckD2 && (allowWet || !hasFluid(world, cur.pos))) {
          if (!targetLoaded) return smoothPath(world, rebuild(cur));
          int quality = AtbEasyPlace.evalStandSpot(world, player, cur.pos, target, expected, needsBreak, needsAdjust, reach);
          if (quality == 2) return smoothPath(world, rebuild(cur));
          if (!requireLegitSpot && quality == 1 && bestSpoofFallback == null) bestSpoofFallback = cur;
        }
      }

      if (bestSpoofFallback != null && ++extraStepsAfterFallback >= 28) {
        return smoothPath(world, rebuild(bestSpoofFallback));
      }

      boolean curInFluid = hasFluid(world, cur.pos);
      int prevDx = (cur.parent != null) ? Integer.compare(cur.pos.getX(), cur.parent.pos.getX()) : 0;
      int prevDz = (cur.parent != null) ? Integer.compare(cur.pos.getZ(), cur.parent.pos.getZ()) : 0;

      for (BlockPos nxt : neighbors(world, cur.pos, minAllowedY, buildLayerY, allowGapJump, allowWet || curInFluid)) {
        if (nxt.equals(target) || nxt.up().equals(target)) continue;
        double stepDist = Math.sqrt(cur.pos.getSquaredDistance(nxt));
        double stepCost = stepDist;
        boolean nxtWet = hasFluid(world, nxt);

        if (cur.parent != null) {
          int ndx = Integer.compare(nxt.getX(), cur.pos.getX());
          int ndz = Integer.compare(nxt.getZ(), cur.pos.getZ());
          if (ndx != prevDx || ndz != prevDz) stepCost += 0.25;
        }

        if (stepDist > 1.6) stepCost += 3.8;
        if (nxt.getY() < cur.pos.getY()) stepCost += 3.2;
        if (nxt.getY() <= buildLayerY) stepCost += 5.5;
        if (nxt.getY() > cur.pos.getY()) stepCost += (cur.pos.getY() <= buildLayerY || curInFluid) ? 0.12 : 0.50;
        if (nxtWet) stepCost += curInFluid ? 2.5 : 10.0;
        if (isSlipperyIce(world, nxt.down())) stepCost += 2.2;
        if (isEdgeExposed(world, nxt)) stepCost += 0.25;

        double ng = cur.g + stepCost;
        if (ng < bestG.getOrDefault(nxt, Double.MAX_VALUE)) {
          bestG.put(nxt, ng);
          double h = Math.sqrt(nxt.getSquaredDistance(target)) * 1.12;
          open.add(new Node(nxt, ng, ng + h, cur));
        }
      }
    }

    if (bestSpoofFallback != null) return smoothPath(world, rebuild(bestSpoofFallback));
    if (allowPartial && closest != startNode && Math.sqrt(closestD2) + 1.5 < startDist) {
      return smoothPath(world, rebuild(closest));
    }
    return List.of();
  }

  public static boolean hasSafeDryLine(ClientWorld world, double x1, double z1, double x2, double z2, int y) {
    if (world == null) return false;
    double dx = x2 - x1, dz = z2 - z1, dist = Math.hypot(dx, dz);
    if (dist < 0.05) return true;
    int samples = Math.max(4, (int) Math.ceil(dist * 4.0));
    double px = -dz / dist * 0.48, pz = dx / dist * 0.48;
    for (int s = 1; s <= samples; s++) {
      double t = (double) s / samples;
      double x = x1 + dx * t, z = z1 + dz * t;
      if (!isDrySafeStand(world, BlockPos.ofFloored(x, y, z))) return false;
      if (!isDrySafeStand(world, BlockPos.ofFloored(x + px, y, z + pz))) return false;
      if (!isDrySafeStand(world, BlockPos.ofFloored(x - px, y, z - pz))) return false;
    }
    return true;
  }

  private static boolean isDrySafeStand(ClientWorld w, BlockPos feet) {
    BlockState fl = w.getBlockState(feet.down());
    if (fl.isAir() || fl.getCollisionShape(w, feet.down()).isEmpty()) return false;
    if (fl.isOf(Blocks.LAVA) || fl.isOf(Blocks.MAGMA_BLOCK) || fl.isOf(Blocks.CACTUS) || fl.isOf(Blocks.CAMPFIRE)) return false;
    if (!w.getBlockState(feet).getFluidState().isEmpty()) return false;
    return w.getBlockState(feet).getCollisionShape(w, feet).isEmpty()
      && w.getBlockState(feet.up()).getCollisionShape(w, feet.up()).isEmpty()
      && !w.getBlockState(feet).isOf(Blocks.LAVA)
      && !w.getBlockState(feet.up()).isOf(Blocks.LAVA);
  }

  private boolean isEdgeExposed(ClientWorld w, BlockPos feet) {
    return !hasFloor(w, feet.north().down()) || !hasFloor(w, feet.south().down())
      || !hasFloor(w, feet.east().down()) || !hasFloor(w, feet.west().down());
  }

  private List<BlockPos> smoothPath(ClientWorld world, List<BlockPos> raw) {
    if (raw.size() <= 2) return raw;
    List<BlockPos> out = new ArrayList<>();
    int i = 0;
    out.add(raw.get(0));
    while (i < raw.size() - 1) {
      if (raw.get(i).getSquaredDistance(raw.get(i + 1)) > 2.5 || raw.get(i).getY() != raw.get(i + 1).getY()) {
        out.add(raw.get(i + 1));
        i++;
        continue;
      }
      int farthest = i + 1;
      int maxLook = Math.min(raw.size() - 1, i + 7);
      for (int j = maxLook; j > i + 1; j--) {
        if (j + 1 < raw.size() && (raw.get(j).getSquaredDistance(raw.get(j + 1)) > 2.5 || raw.get(j).getY() != raw.get(j + 1).getY())) continue;
        BlockPos a = raw.get(i), b = raw.get(j);
        if (a.getY() == b.getY() && hasSafeDryLine(world, a.getX() + 0.5, a.getZ() + 0.5, b.getX() + 0.5, b.getZ() + 0.5, a.getY())) {
          farthest = j;
          break;
        }
      }
      out.add(raw.get(farthest));
      i = farthest;
    }
    return out;
  }

  private List<BlockPos> rebuild(Node end) {
    LinkedList<BlockPos> path = new LinkedList<>();
    for (Node n = end; n != null; n = n.parent) path.addFirst(n.pos);
    return path;
  }

  private List<BlockPos> neighbors(
    ClientWorld w, BlockPos p, int minAllowedY, int buildLayerY, boolean allowGapJump, boolean allowWet
  ) {
    List<BlockPos> list = new ArrayList<>(20);
    int[][] dirs = {{1,0},{-1,0},{0,1},{0,-1},{1,1},{1,-1},{-1,1},{-1,-1}};
    for (int[] d : dirs) {
      int dx = d[0], dz = d[1];
      if (dx != 0 && dz != 0) {
        if (!isPassable(w, p.add(dx, 0, 0)) || !isPassable(w, p.add(dx, 1, 0))) continue;
        if (!isPassable(w, p.add(0, 0, dz)) || !isPassable(w, p.add(0, 1, dz))) continue;
        if (!hasFloor(w, p.add(dx, -1, 0)) || !hasFloor(w, p.add(0, -1, dz))) continue;
      }
      BlockPos flat = p.add(dx, 0, dz);
      if (flat.getY() >= minAllowedY && canStandForMove(w, flat, buildLayerY, allowWet)) { list.add(flat); continue; }
      BlockPos up = p.add(dx, 1, dz);
      if (up.getY() >= minAllowedY && isPassable(w, p.up(2)) && canStandForMove(w, up, buildLayerY, allowWet)) { list.add(up); continue; }
      for (int drop = 1; drop <= 2; drop++) {
        BlockPos dn = p.add(dx, -drop, dz);
        if (dn.getY() >= minAllowedY && isPassable(w, p.add(dx, 0, dz)) && isPassable(w, p.add(dx, 1, dz))
          && canStandForMove(w, dn, buildLayerY, allowWet)) {
          list.add(dn);
          break;
        }
      }
    }

    if (allowGapJump && !hasFluid(w, p) && isPassable(w, p.up(2))) {
      int[][] jumps = {{2,0},{-2,0},{0,2},{0,-2}};
      for (int[] j : jumps) {
        BlockPos mid = p.add(j[0] / 2, 0, j[1] / 2);
        BlockPos land = p.add(j[0], 0, j[1]);
        if (land.getY() < minAllowedY || hasFloor(w, mid.down())) continue;
        if (isPassable(w, mid) && isPassable(w, mid.up()) && isPassable(w, mid.up(2))
          && canStandDry(w, land) && isPassable(w, land.up(2))) {
          list.add(land);
        }
      }
    }
    return list;
  }

  private boolean canStandForMove(ClientWorld w, BlockPos feet, int buildLayerY, boolean allowWet) {
    if (!canStandBasic(w, feet)) return false;
    if (!allowWet) {
      if (hasFluid(w, feet)) return false;
      if (feet.getY() <= buildLayerY && isSlipperyIce(w, feet.down())) return false;
    }
    return true;
  }

  private boolean canStandDry(ClientWorld w, BlockPos feet) { return canStandBasic(w, feet) && !hasFluid(w, feet); }

  private boolean canStandBasic(ClientWorld w, BlockPos feet) {
    if (!hasFloor(w, feet.down()) || !isPassable(w, feet) || !isPassable(w, feet.up())) return false;
    BlockState fl = w.getBlockState(feet.down());
    return !fl.isOf(Blocks.LAVA) && !fl.isOf(Blocks.MAGMA_BLOCK) && !fl.isOf(Blocks.CACTUS) && !fl.isOf(Blocks.CAMPFIRE);
  }

  private boolean hasFluid(ClientWorld w, BlockPos p) { return !w.getBlockState(p).getFluidState().isEmpty(); }
  private boolean isSlipperyIce(ClientWorld w, BlockPos p) { BlockState s = w.getBlockState(p); return s.isOf(Blocks.ICE) || s.isOf(Blocks.PACKED_ICE) || s.isOf(Blocks.BLUE_ICE); }
  private boolean hasFloor(ClientWorld w, BlockPos p) { BlockState s = w.getBlockState(p); return !s.isAir() && !s.getCollisionShape(w, p).isEmpty(); }
  private boolean isPassable(ClientWorld w, BlockPos p) { BlockState s = w.getBlockState(p); return s.getCollisionShape(w, p).isEmpty() && !s.isOf(Blocks.LAVA); }
}
