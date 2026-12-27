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

  public List<BlockPos> findPathToPlace(
    ClientWorld world, ClientPlayerEntity player, BlockPos start,
    BlockPos target, BlockState expected, boolean needsBreak, boolean needsAdjust,
    int buildLayerY, boolean requireLegitSpot
  ) {
    boolean targetHasWater = world.isChunkLoaded(target.getX() >> 4, target.getZ() >> 4)
      && !world.getBlockState(target).getFluidState().isEmpty();
    double reach = targetHasWater
      ? Math.min(3.35, Math.max(3.00, Config.get().closePlaceReach))
      : Math.min(4.15, Math.max(3.95, Config.get().closePlaceReach));

    boolean lookUp = !needsBreak && !needsAdjust && AtbEasyPlace.needsLookUp(expected);
    boolean strictNoSpoof = !needsBreak && !needsAdjust && AtbEasyPlace.isStrictNoSpoof(expected);
    boolean strictLegit = requireLegitSpot || strictNoSpoof;

    boolean startOnTop = start.getY() >= buildLayerY + 1;
    if (startOnTop && !lookUp) {
      List<BlockPos> onTop = search(world, player, start, target, expected, needsBreak, needsAdjust, reach,
        buildLayerY + 1, buildLayerY, false, strictLegit, false, false, 3600);
      if (!onTop.isEmpty()) return onTop;
    }

    int flexMinY = Math.min(start.getY(), buildLayerY) - (lookUp ? 3 : 2);
    List<BlockPos> dryWalk = search(world, player, start, target, expected, needsBreak, needsAdjust, reach,
      flexMinY, buildLayerY, false, strictLegit, false, lookUp, 6500);
    if (!dryWalk.isEmpty()) return dryWalk;

    if (startOnTop && !lookUp) {
      List<BlockPos> onTopJump = search(world, player, start, target, expected, needsBreak, needsAdjust, reach,
        buildLayerY + 1, buildLayerY, false, strictLegit, true, false, 3200);
      if (!onTopJump.isEmpty()) return onTopJump;
    }
    List<BlockPos> dryJump = search(world, player, start, target, expected, needsBreak, needsAdjust, reach,
      flexMinY, buildLayerY, false, strictLegit, true, lookUp, 5500);
    if (!dryJump.isEmpty()) return dryJump;

    if (strictLegit && !strictNoSpoof) {
      List<BlockPos> relaxed = search(world, player, start, target, expected, needsBreak, needsAdjust, reach,
        flexMinY, buildLayerY, false, false, true, lookUp, 4000);
      if (!relaxed.isEmpty()) return relaxed;
    }

    if (lookUp) {
      return List.of();
    }

    return search(world, player, start, target, expected, needsBreak, needsAdjust, reach,
      flexMinY, buildLayerY, true, false, false, false, 4500);
  }

  private List<BlockPos> search(
    ClientWorld world, ClientPlayerEntity player, BlockPos start, BlockPos target,
    BlockState expected, boolean needsBreak, boolean needsAdjust, double reach,
    int minAllowedY, int buildLayerY, boolean allowPartial, boolean requireLegitSpot,
    boolean allowGapJump, boolean lookUp, int maxSteps
  ) {
    PriorityQueue<Node> open = new PriorityQueue<>(Comparator.comparingDouble(Node::f));
    Map<BlockPos, Double> bestG = new HashMap<>();
    double startDist = Math.sqrt(start.getSquaredDistance(target));
    Node startNode = new Node(start, 0.0, startDist * 1.15, null);
    open.add(startNode);
    bestG.put(start, 0.0);

    Node closest = startNode;
    double closestD2 = start.getSquaredDistance(target);

    Node bestSpoofFallback = null;
    int extraStepsAfterFallback = 0;
    boolean targetLoaded = world.isChunkLoaded(target.getX() >> 4, target.getZ() >> 4);
    double maxCheckD2 = (reach + 0.65) * (reach + 0.65);
    int minDy = lookUp ? -3 : -1;
    int maxDy = lookUp ? -2 : 2;

    int steps = 0;
    while (!open.isEmpty() && steps++ < maxSteps) {
      Node cur = open.poll();
      if (cur.g > bestG.getOrDefault(cur.pos, Double.MAX_VALUE) + 1e-6) continue;

      double d2 = cur.pos.getSquaredDistance(target);
      if (cur != startNode && !cur.pos.equals(target) && !cur.pos.up().equals(target)) {
        if (d2 < closestD2) { closestD2 = d2; closest = cur; }

        int dy = cur.pos.getY() - target.getY();
        if (d2 >= 1.0 && d2 <= maxCheckD2 && dy >= minDy && dy <= maxDy && !hasFluid(world, cur.pos)) {
          if (!targetLoaded) return smoothPath(world, rebuild(cur));
          int quality = AtbEasyPlace.evalStandSpot(world, player, cur.pos, target, expected, needsBreak, needsAdjust, reach);
          if (quality == 2) {
            return smoothPath(world, rebuild(cur));
          }
          if (!requireLegitSpot && quality == 1 && bestSpoofFallback == null) {
            bestSpoofFallback = cur;
          }
        }
      }

      if (bestSpoofFallback != null && ++extraStepsAfterFallback >= 55) {
        return smoothPath(world, rebuild(bestSpoofFallback));
      }

      boolean curInFluid = hasFluid(world, cur.pos);
      for (BlockPos nxt : neighbors(world, cur.pos, minAllowedY, buildLayerY, allowGapJump, lookUp, curInFluid)) {
        if (nxt.equals(target) || nxt.up().equals(target)) continue;
        double stepDist = Math.sqrt(cur.pos.getSquaredDistance(nxt));
        double stepCost = stepDist;
        if (stepDist > 1.6) stepCost += 5.5;
        if (!lookUp && nxt.getY() < cur.pos.getY()) stepCost += 2.2;
        if (!lookUp && nxt.getY() < buildLayerY + 1) stepCost += 1.4;
        if (nxt.getY() > cur.pos.getY()) stepCost += 0.55;
        if (hasFluid(world, nxt)) stepCost += 15.0;
        if (isSlipperyIce(world, nxt.down())) stepCost += 2.5;
        if (isEdgeExposed(world, nxt)) stepCost += 0.35;

        double ng = cur.g + stepCost;
        if (ng < bestG.getOrDefault(nxt, Double.MAX_VALUE)) {
          bestG.put(nxt, ng);
          double h = Math.sqrt(nxt.getSquaredDistance(target)) * 1.15;
          open.add(new Node(nxt, ng, ng + h, cur));
        }
      }
    }

    if (bestSpoofFallback != null) {
      return smoothPath(world, rebuild(bestSpoofFallback));
    }
    if (allowPartial && closest != startNode) {
      double endDist = Math.sqrt(closestD2);
      if (endDist + 2.2 < startDist) {
        return smoothPath(world, rebuild(closest));
      }
    }
    return List.of();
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
      if (raw.get(i).getSquaredDistance(raw.get(i + 1)) > 2.5) {
        out.add(raw.get(i + 1));
        i++;
        continue;
      }
      int farthest = i + 1;
      int maxLook = Math.min(raw.size() - 1, i + 6);
      for (int j = maxLook; j > i + 1; j--) {
        if (j + 1 < raw.size() && raw.get(j).getSquaredDistance(raw.get(j + 1)) > 2.5) continue;
        if (hasSafeFlatLine(world, raw.get(i), raw.get(j))) { farthest = j; break; }
      }
      out.add(raw.get(farthest));
      i = farthest;
    }
    return out;
  }

  private boolean hasSafeFlatLine(ClientWorld world, BlockPos a, BlockPos b) {
    if (a.getY() != b.getY()) return false;
    double dx = b.getX() - a.getX(), dz = b.getZ() - a.getZ(), dist = Math.hypot(dx, dz);
    if (dist < 0.01) return true;
    int samples = Math.max(3, (int) Math.ceil(dist * 3.5));
    for (int s = 1; s < samples; s++) {
      double t = (double) s / samples;
      double x = a.getX() + 0.5 + dx * t, z = a.getZ() + 0.5 + dz * t;
      double px = -dz / dist * 0.34, pz = dx / dist * 0.34;
      if (!canStandDry(world, BlockPos.ofFloored(x, a.getY(), z))) return false;
      if (!canStandDry(world, BlockPos.ofFloored(x + px, a.getY(), z + pz))) return false;
      if (!canStandDry(world, BlockPos.ofFloored(x - px, a.getY(), z - pz))) return false;
    }
    return true;
  }

  private List<BlockPos> rebuild(Node end) {
    LinkedList<BlockPos> path = new LinkedList<>();
    for (Node n = end; n != null; n = n.parent) path.addFirst(n.pos);
    return path;
  }

  private List<BlockPos> neighbors(
    ClientWorld w, BlockPos p, int minAllowedY, int buildLayerY, boolean allowGapJump, boolean lookUp, boolean curInFluid
  ) {
    List<BlockPos> list = new ArrayList<>(20);
    int[][] dirs = {{1,0},{-1,0},{0,1},{0,-1},{1,1},{1,-1},{-1,1},{-1,-1}};
    int maxDrop = lookUp ? 3 : 2;
    for (int[] d : dirs) {
      int dx = d[0], dz = d[1];
      if (dx != 0 && dz != 0) {
        if (!isPassable(w, p.add(dx, 0, 0)) || !isPassable(w, p.add(dx, 1, 0))) continue;
        if (!isPassable(w, p.add(0, 0, dz)) || !isPassable(w, p.add(0, 1, dz))) continue;
        if (!hasFloor(w, p.add(dx, -1, 0)) || !hasFloor(w, p.add(0, -1, dz))) continue;
      }
      BlockPos flat = p.add(dx, 0, dz);
      if (flat.getY() >= minAllowedY && canStandForMove(w, flat, buildLayerY, curInFluid)) { list.add(flat); continue; }
      BlockPos up = p.add(dx, 1, dz);
      if (up.getY() >= minAllowedY && isPassable(w, p.up(2)) && canStandForMove(w, up, buildLayerY, curInFluid)) { list.add(up); continue; }
      for (int drop = 1; drop <= maxDrop; drop++) {
        BlockPos dn = p.add(dx, -drop, dz);
        if (dn.getY() >= minAllowedY && isPassable(w, p.add(dx, 0, dz)) && isPassable(w, p.add(dx, 1, dz))
          && canStandDry(w, dn) && !(dn.getY() <= buildLayerY && isSlipperyIce(w, dn.down()))) {
          list.add(dn);
          break;
        }
      }
    }

    if (allowGapJump && !curInFluid && isPassable(w, p.up(2))) {
      int[][] jumps = {{2,0},{-2,0},{0,2},{0,-2}};
      for (int[] j : jumps) {
        BlockPos mid = p.add(j[0] / 2, 0, j[1] / 2);
        BlockPos land = p.add(j[0], 0, j[1]);
        if (land.getY() < minAllowedY) continue;
        if (hasFloor(w, mid.down())) continue;
        if (isPassable(w, mid) && isPassable(w, mid.up()) && isPassable(w, mid.up(2))
          && canStandDry(w, land) && isPassable(w, land.up(2))) {
          list.add(land);
        }
      }
    }
    return list;
  }

  private boolean canStandForMove(ClientWorld w, BlockPos feet, int buildLayerY, boolean curInFluid) {
    if (!canStandBasic(w, feet)) return false;
    if (hasFluid(w, feet)) return curInFluid;
    if (!curInFluid && feet.getY() <= buildLayerY && isSlipperyIce(w, feet.down())) return false;
    return true;
  }

  private boolean canStandDry(ClientWorld w, BlockPos feet) {
    return canStandBasic(w, feet) && !hasFluid(w, feet);
  }

  private boolean canStandBasic(ClientWorld w, BlockPos feet) {
    if (!hasFloor(w, feet.down()) || !isPassable(w, feet) || !isPassable(w, feet.up())) return false;
    BlockState fl = w.getBlockState(feet.down());
    return !fl.isOf(Blocks.LAVA) && !fl.isOf(Blocks.MAGMA_BLOCK) && !fl.isOf(Blocks.CACTUS) && !fl.isOf(Blocks.CAMPFIRE);
  }

  private boolean hasFluid(ClientWorld w, BlockPos p) {
    return !w.getBlockState(p).getFluidState().isEmpty();
  }

  private boolean isSlipperyIce(ClientWorld w, BlockPos p) {
    BlockState s = w.getBlockState(p);
    return s.isOf(Blocks.ICE) || s.isOf(Blocks.PACKED_ICE) || s.isOf(Blocks.BLUE_ICE);
  }

  private boolean hasFloor(ClientWorld w, BlockPos p) {
    BlockState s = w.getBlockState(p);
    return !s.isAir() && !s.getCollisionShape(w, p).isEmpty();
  }

  private boolean isPassable(ClientWorld w, BlockPos p) {
    BlockState s = w.getBlockState(p);
    return s.getCollisionShape(w, p).isEmpty() && !s.isOf(Blocks.LAVA);
  }
}
