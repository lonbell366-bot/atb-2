package com.smartatb;

import com.smartatb.AtbCore.Config;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.state.property.Properties;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.shape.VoxelShape;

import java.util.*;

public final class AtbPathfinder {

  private record Node(BlockPos pos, double g, double f, Node parent) {}
  private final Map<BlockPos, Long> tempBlocked = new HashMap<>();

  public void markTempBlocked(BlockPos pos, long durationMs) {
    if (pos != null) tempBlocked.put(pos.toImmutable(), System.currentTimeMillis() + durationMs);
  }

  public void clearTempBlocked() { tempBlocked.clear(); }

  private boolean isBlockedNow(BlockPos pos, long now) {
    Long until = tempBlocked.get(pos);
    if (until == null) return false;
    if (now >= until) { tempBlocked.remove(pos); return false; }
    return true;
  }

  public static BlockPos standPos(ClientPlayerEntity p) {
    return new BlockPos((int) Math.floor(p.getX()), (int) Math.floor(p.getY() + 0.51), (int) Math.floor(p.getZ()));
  }

  public static Direction getExactHorizontalSupport(BlockState exp) {
    if (exp == null) return null;
    if (exp.contains(Properties.HOPPER_FACING)) {
      Direction hf = exp.get(Properties.HOPPER_FACING);
      return hf != Direction.DOWN ? hf : null;
    }
    if (exp.contains(Properties.HORIZONTAL_FACING) && (
      exp.isOf(Blocks.REDSTONE_WALL_TORCH) || exp.isOf(Blocks.WALL_TORCH) || exp.isOf(Blocks.SOUL_WALL_TORCH)
        || exp.isOf(Blocks.LADDER) || exp.isOf(Blocks.TRIPWIRE_HOOK)
        || "wall".equals(AtbSpoofPipeline.getPropValByName(exp, "face"))
    )) {
      return exp.get(Properties.HORIZONTAL_FACING).getOpposite();
    }
    return null;
  }

  public static BlockPos resolveSafeStart(ClientWorld w, ClientPlayerEntity p) {
    BlockPos raw = standPos(p);
    if (w == null || (hasFloorStatic(w, raw.down()) && isFeetPassableStatic(w, raw) && isHeadPassableStatic(w, raw.up()))) return raw;
    double px = p.getX(), pz = p.getZ(), bestD2 = Double.MAX_VALUE;
    int sy = raw.getY();
    BlockPos best = raw;
    double[] offs = {-0.29, 0.0, 0.29};
    for (double ox : offs)
      for (double oz : offs) {
        BlockPos c = new BlockPos((int) Math.floor(px + ox), sy, (int) Math.floor(pz + oz));
        if (hasFloorStatic(w, c.down()) && isFeetPassableStatic(w, c) && isHeadPassableStatic(w, c.up())) {
          double d2 = (px - (c.getX() + 0.5)) * (px - (c.getX() + 0.5)) + (pz - (c.getZ() + 0.5)) * (pz - (c.getZ() + 0.5));
          if (d2 < bestD2) { bestD2 = d2; best = c; }
        }
      }
    return best;
  }

  public List<BlockPos> findPathToPos(ClientWorld world, ClientPlayerEntity player, BlockPos dest, int maxSteps) {
    if (world == null || player == null || dest == null) return List.of();
    long now = System.currentTimeMillis();
    BlockPos start = resolveSafeStart(world, player);
    Set<BlockPos> goals = new HashSet<>();
    for (int dy = -1; dy <= 1; dy++)
      for (int dx = -1; dx <= 1; dx++)
        for (int dz = -1; dz <= 1; dz++) {
          BlockPos cand = dest.add(dx, dy, dz);
          if (cand.getSquaredDistance(dest) <= 1.5 && canStandBasic(world, cand)) goals.add(cand);
        }
    if (goals.isEmpty()) return List.of();
    int minY = Math.min(start.getY(), dest.getY());
    List<BlockPos> dry = searchGoals(world, start, goals, minY, dest.getY() - 2, false, maxSteps, now);
    return !dry.isEmpty() ? dry : searchGoals(world, start, goals, minY - 1, dest.getY() - 2, true, maxSteps, now);
  }

  public List<BlockPos> findPathToPlace(ClientWorld w, ClientPlayerEntity p, BlockPos s, BlockPos t, BlockState e, boolean nb, boolean na, int y, boolean rl) {
    return findPathInternal(w, p, t, e, nb, na, y, rl, false);
  }

  public List<BlockPos> findPathAboveOnly(ClientWorld w, ClientPlayerEntity p, BlockPos s, BlockPos t, BlockState e, boolean nb, boolean na, int y, boolean rl) {
    return findPathInternal(w, p, t, e, nb, na, y, rl, true);
  }

  private List<BlockPos> findPathInternal(
    ClientWorld world, ClientPlayerEntity player, BlockPos target, BlockState expected,
    boolean needsBreak, boolean needsAdjust, int buildLayerY, boolean requireLegitSpot, boolean aboveOnly
  ) {
    long now = System.currentTimeMillis();
    tempBlocked.entrySet().removeIf(e -> now >= e.getValue());
    BlockPos safeStart = resolveSafeStart(world, player);

    if (!world.isChunkLoaded(target.getX() >> 4, target.getZ() >> 4)) {
      return searchToTargetUnloaded(world, safeStart, target, buildLayerY, now);
    }

    boolean targetHasWater = !world.getBlockState(target).getFluidState().isEmpty();
    double reach = targetHasWater
      ? Math.min(3.35, Math.max(3.00, Config.get().closePlaceReach))
      : Math.min(4.15, Math.max(3.95, Config.get().closePlaceReach));

    boolean onlyLegitGate = !needsBreak && !needsAdjust && AtbEasyPlace.isNoSpoofGate(expected);
    boolean strictLegit = requireLegitSpot || onlyLegitGate;
    boolean wantAbove = !needsBreak && !needsAdjust;
    boolean onTopLayer = safeStart.getY() >= buildLayerY + 1;

    Set<BlockPos> topLegitDry = new HashSet<>(), anyLegitDry = new HashSet<>(), legitWet = new HashSet<>();
    Set<BlockPos> topSpoofDry = new HashSet<>(), spoofAll = new HashSet<>();
    collectGoalSpots(world, player, safeStart, target, expected, needsBreak, needsAdjust, reach, now,
      topLegitDry, anyLegitDry, legitWet, topSpoofDry, spoofAll);

    // Khi dang dung tren mat tang xay (Y >= buildLayerY + 1), LUON giu chan tren tang (minY = buildLayerY + 1) truoc!
    int topMinY = onTopLayer ? (buildLayerY + 1) : safeStart.getY();
    int flexMinY = onTopLayer ? buildLayerY : (safeStart.getY() - 1);

    // TIER 1: Dung TREN MAT TANG (Y >= targetY + 1) + 100% LEGIT + KHONG NHAY QUA HO!
    if (wantAbove && !topLegitDry.isEmpty()) {
      List<BlockPos> p = searchGoals(world, safeStart, topLegitDry, topMinY, buildLayerY, false, 4500, now);
      if (!p.isEmpty()) return p;
    }

    // TIER 1.5: Di tren mat tang toi dung o mat tua (Y = targetY + 1) de nhoai mep EDGE_PEEK!
    if (wantAbove && !AtbSpoofPipeline.prefersLegitStandSpot(expected)) {
      Set<BlockPos> topPeekDry = collectTopPeekSpots(world, target, expected, now);
      if (!topPeekDry.isEmpty()) {
        List<BlockPos> p = searchGoals(world, safeStart, topPeekDry, topMinY, buildLayerY, false, 4500, now);
        if (!p.isEmpty()) return p;
      }
    }

    // TIER 1.8: Thu lai Tier 1 voi phep ha toi da 1 block (chi cho phep khi chac chan leo len lai duoc)
    if (wantAbove && !topLegitDry.isEmpty() && flexMinY < topMinY) {
      List<BlockPos> p = searchGoals(world, safeStart, topLegitDry, flexMinY, buildLayerY, false, 4500, now);
      if (!p.isEmpty()) return p;
    }

    // TIER 2: O legit ngang tang (KHONG bao gio nhay qua khe ho!)
    if (!aboveOnly) {
      Set<BlockPos> allLegitDry = union(topLegitDry, anyLegitDry);
      if (!allLegitDry.isEmpty()) {
        List<BlockPos> p = searchGoals(world, safeStart, allLegitDry, flexMinY, buildLayerY, false, 5000, now);
        if (!p.isEmpty()) return p;
      }
      Set<BlockPos> allLegit = union(allLegitDry, legitWet);
      if (!allLegit.isEmpty()) {
        List<BlockPos> p = searchGoals(world, safeStart, allLegit, flexMinY, buildLayerY, true, 5500, now);
        if (!p.isEmpty()) return p;
      }
    }

    if (strictLegit) return List.of();

    // TIER 3: Spoof fallback tren tang truoc
    if (wantAbove && !topSpoofDry.isEmpty()) {
      List<BlockPos> p = searchGoals(world, safeStart, topSpoofDry, topMinY, buildLayerY, false, 3500, now);
      if (!p.isEmpty()) return p;
      if (flexMinY < topMinY) {
        p = searchGoals(world, safeStart, topSpoofDry, flexMinY, buildLayerY, false, 4000, now);
        if (!p.isEmpty()) return p;
      }
    }
    if (aboveOnly) return List.of();
    return spoofAll.isEmpty() ? List.of() : searchGoals(world, safeStart, spoofAll, flexMinY, buildLayerY, true, 5500, now);
  }

  private Set<BlockPos> collectTopPeekSpots(ClientWorld w, BlockPos target, BlockState exp, long now) {
    Set<BlockPos> out = new HashSet<>();
    Direction exactSup = getExactHorizontalSupport(exp);
    if (exactSup != null) {
      BlockPos cand = target.offset(exactSup).up();
      if (!isBlockedNow(cand, now) && canStandDry(w, cand)) out.add(cand);
      return out;
    }
    for (Direction d : Direction.Type.HORIZONTAL) {
      BlockPos cand = target.offset(d).up();
      if (!isBlockedNow(cand, now) && canStandDry(w, cand)) out.add(cand);
    }
    return out;
  }

  private void collectGoalSpots(
    ClientWorld w, ClientPlayerEntity p, BlockPos start, BlockPos target, BlockState exp,
    boolean needsBreak, boolean needsAdjust, double reach, long now,
    Set<BlockPos> topLegitDry, Set<BlockPos> anyLegitDry, Set<BlockPos> legitWet,
    Set<BlockPos> topSpoofDry, Set<BlockPos> spoofAll
  ) {
    int r = (int) Math.ceil(reach);
    double maxD2 = (reach + 0.65) * (reach + 0.65);
    boolean directional = !needsBreak && !needsAdjust && AtbSpoofPipeline.prefersLegitStandSpot(exp);
    List<BlockPos> cands = new ArrayList<>(96);
    for (int dy = 1; dy <= 2; dy++) collectRing(w, target, dy, r, maxD2, now, cands);
    for (int dy = 0; dy >= -1; dy--) collectRing(w, target, dy, r, maxD2, now, cands);

    cands.sort(Comparator.comparingDouble(c -> (c.getY() >= target.getY() + 1 ? 0.0 : 40.0) + c.getSquaredDistance(start)));

    int evals = 0, maxEvals = directional ? 180 : 56;
    for (BlockPos cand : cands) {
      if (topLegitDry.size() >= 10 && cand.getY() >= target.getY() + 1) continue;
      if (++evals > maxEvals && (!topLegitDry.isEmpty() || !anyLegitDry.isEmpty())) break;
      int q = AtbEasyPlace.evalStandSpot(w, p, cand, target, exp, needsBreak, needsAdjust, reach);
      if (q == 0) continue;
      boolean wet = hasFluid(w, cand), above = cand.getY() >= target.getY() + 1;
      if (q == 2) {
        if (wet) legitWet.add(cand);
        else if (above) topLegitDry.add(cand);
        else anyLegitDry.add(cand);
      } else {
        if (!wet && above) topSpoofDry.add(cand);
        spoofAll.add(cand);
      }
    }
  }

  private void collectRing(ClientWorld w, BlockPos target, int dy, int r, double maxD2, long now, List<BlockPos> out) {
    for (int dx = -r; dx <= r; dx++)
      for (int dz = -r; dz <= r; dz++) {
        if (dx == 0 && dz == 0 && (dy == 0 || dy == -1)) continue;
        BlockPos c = target.add(dx, dy, dz);
        double d2 = c.getSquaredDistance(target);
        if (d2 >= 1.0 && d2 <= maxD2 && !isBlockedNow(c, now) && canStandBasic(w, c)) out.add(c);
      }
  }

  private static Set<BlockPos> union(Set<BlockPos> a, Set<BlockPos> b) {
    if (a.isEmpty()) return b;
    if (b.isEmpty()) return a;
    Set<BlockPos> u = new HashSet<>(a.size() + b.size());
    u.addAll(a); u.addAll(b); return u;
  }

  private static double boxDist(BlockPos p, int minX, int maxX, int minY, int maxY, int minZ, int maxZ) {
    int dx = p.getX() < minX ? minX - p.getX() : (p.getX() > maxX ? p.getX() - maxX : 0);
    int dy = p.getY() < minY ? minY - p.getY() : (p.getY() > maxY ? p.getY() - maxY : 0);
    int dz = p.getZ() < minZ ? minZ - p.getZ() : (p.getZ() > maxZ ? p.getZ() - maxZ : 0);
    return Math.sqrt(dx * dx + dy * dy + dz * dz);
  }
  private List<BlockPos> searchGoals(
    ClientWorld world, BlockPos start, Set<BlockPos> goals,
    int minAllowedY, int buildLayerY, boolean allowWet, int maxSteps, long now
  ) {
    if (goals.contains(start)) return List.of(start);
    int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, minY = Integer.MAX_VALUE, maxY = Integer.MIN_VALUE, minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;
    for (BlockPos g : goals) {
      if (g.getX() < minX) minX = g.getX(); if (g.getX() > maxX) maxX = g.getX();
      if (g.getY() < minY) minY = g.getY(); if (g.getY() > maxY) maxY = g.getY();
      if (g.getZ() < minZ) minZ = g.getZ(); if (g.getZ() > maxZ) maxZ = g.getZ();
    }

    PriorityQueue<Node> open = new PriorityQueue<>(Comparator.comparingDouble(Node::f));
    Map<BlockPos, Double> bestG = new HashMap<>();
    Node startNode = new Node(start, 0.0, boxDist(start, minX, maxX, minY, maxY, minZ, maxZ) * 1.08, null);
    open.add(startNode); bestG.put(start, 0.0);

    int steps = 0;
    while (!open.isEmpty() && steps++ < maxSteps) {
      Node cur = open.poll();
      if (cur.g > bestG.getOrDefault(cur.pos, Double.MAX_VALUE) + 1e-6) continue;
      if (cur != startNode && goals.contains(cur.pos)) return smoothPath(world, rebuild(cur));

      boolean curInFluid = hasFluid(world, cur.pos);
      int pDx = (cur.parent != null) ? Integer.compare(cur.pos.getX(), cur.parent.pos.getX()) : 0;
      int pDz = (cur.parent != null) ? Integer.compare(cur.pos.getZ(), cur.parent.pos.getZ()) : 0;

      for (BlockPos nxt : neighbors(world, cur.pos, minAllowedY, buildLayerY, allowWet || curInFluid, now)) {
        double sd = Math.sqrt(cur.pos.getSquaredDistance(nxt)), cost = sd;
        boolean nxtWet = hasFluid(world, nxt);
        if (cur.parent != null && (Integer.compare(nxt.getX(), cur.pos.getX()) != pDx || Integer.compare(nxt.getZ(), cur.pos.getZ()) != pDz)) cost += 0.20;
        if (nxt.getY() < cur.pos.getY()) cost += 6.0;
        if (nxt.getY() <= buildLayerY) cost += 8.0;
        if (nxt.getY() > cur.pos.getY()) cost += (cur.pos.getY() <= buildLayerY || curInFluid) ? 0.15 : 0.45;
        if (nxtWet) cost += curInFluid ? 2.5 : 10.0;
        if (isSlipperyIce(world, nxt.down())) cost += 2.0;
        if (floorHeight(world, nxt) > 0.01) cost += 0.7;

        double ng = cur.g + cost;
        if (ng < bestG.getOrDefault(nxt, Double.MAX_VALUE)) {
          bestG.put(nxt, ng);
          open.add(new Node(nxt, ng, ng + boxDist(nxt, minX, maxX, minY, maxY, minZ, maxZ) * 1.08, cur));
        }
      }
    }
    return List.of();
  }

  private List<BlockPos> searchToTargetUnloaded(ClientWorld world, BlockPos start, BlockPos target, int buildLayerY, long now) {
    PriorityQueue<Node> open = new PriorityQueue<>(Comparator.comparingDouble(Node::f));
    Map<BlockPos, Double> bestG = new HashMap<>();
    Node startNode = new Node(start, 0.0, Math.sqrt(start.getSquaredDistance(target)), null);
    open.add(startNode); bestG.put(start, 0.0);
    Node closest = startNode; double bestD2 = start.getSquaredDistance(target);
    int minY = Math.min(start.getY(), buildLayerY), steps = 0;
    while (!open.isEmpty() && steps++ < 2800) {
      Node cur = open.poll();
      if (cur.g > bestG.getOrDefault(cur.pos, Double.MAX_VALUE) + 1e-6) continue;
      double d2 = cur.pos.getSquaredDistance(target);
      if (d2 < bestD2) { bestD2 = d2; closest = cur; }
      if (d2 <= 16.0) return smoothPath(world, rebuild(cur));
      for (BlockPos nxt : neighbors(world, cur.pos, minY, buildLayerY, true, now)) {
        double ng = cur.g + Math.sqrt(cur.pos.getSquaredDistance(nxt));
        if (ng < bestG.getOrDefault(nxt, Double.MAX_VALUE)) {
          bestG.put(nxt, ng);
          open.add(new Node(nxt, ng, ng + Math.sqrt(nxt.getSquaredDistance(target)) * 1.15, cur));
        }
      }
    }
    return (closest != startNode) ? smoothPath(world, rebuild(closest)) : List.of();
  }

  public static boolean hasSafeDryLine(ClientWorld world, double x1, double z1, double x2, double z2, int y) {
    if (world == null) return false;
    double dx = x2 - x1, dz = z2 - z1, dist = Math.hypot(dx, dz);
    if (dist < 0.05) return true;
    int samples = Math.max(4, (int) Math.ceil(dist * 4.0));
    double px = -dz / dist * 0.48, pz = dx / dist * 0.48;
    for (int s = 1; s <= samples; s++) {
      double t = (double) s / samples, x = x1 + dx * t, z = z1 + dz * t;
      if (!isDrySafeStand(world, BlockPos.ofFloored(x, y, z)) || !isDrySafeStand(world, BlockPos.ofFloored(x + px, y, z + pz))
        || !isDrySafeStand(world, BlockPos.ofFloored(x - px, y, z - pz))) return false;
    }
    return true;
  }

  private static boolean isDrySafeStand(ClientWorld w, BlockPos feet) {
    if (!hasFloorStatic(w, feet.down())) return false;
    BlockState fl = w.getBlockState(feet.down());
    if (fl.isOf(Blocks.LAVA) || fl.isOf(Blocks.MAGMA_BLOCK) || fl.isOf(Blocks.CACTUS) || fl.isOf(Blocks.CAMPFIRE)) return false;
    return w.getBlockState(feet).getFluidState().isEmpty() && isFeetPassableStatic(w, feet) && isHeadPassableStatic(w, feet.up());
  }

  private List<BlockPos> smoothPath(ClientWorld world, List<BlockPos> raw) {
    if (raw.size() <= 2) return raw;
    List<BlockPos> out = new ArrayList<>();
    int i = 0; out.add(raw.get(0));
    while (i < raw.size() - 1) {
      if (raw.get(i).getSquaredDistance(raw.get(i + 1)) > 2.5 || raw.get(i).getY() != raw.get(i + 1).getY()) { out.add(raw.get(i + 1)); i++; continue; }
      int far = i + 1;
      for (int j = Math.min(raw.size() - 1, i + 7); j > i + 1; j--) {
        if (j + 1 < raw.size() && (raw.get(j).getSquaredDistance(raw.get(j + 1)) > 2.5 || raw.get(j).getY() != raw.get(j + 1).getY())) continue;
        BlockPos a = raw.get(i), b = raw.get(j);
        if (a.getY() == b.getY() && hasSafeDryLine(world, a.getX() + 0.5, a.getZ() + 0.5, b.getX() + 0.5, b.getZ() + 0.5, a.getY())) { far = j; break; }
      }
      out.add(raw.get(far)); i = far;
    }
    return out;
  }

  private List<BlockPos> rebuild(Node end) {
    LinkedList<BlockPos> path = new LinkedList<>();
    for (Node n = end; n != null; n = n.parent) path.addFirst(n.pos);
    return path;
  }

  // TUYET DOI KHONG NHAY VUOT KHE HO (NO GAP JUMP) + KHONG ROI XUONG HO > 1 BLOCK!
  private List<BlockPos> neighbors(ClientWorld w, BlockPos p, int minY, int buildY, boolean allowWet, long now) {
    List<BlockPos> list = new ArrayList<>(12);
    int[][] card = {{1,0},{-1,0},{0,1},{0,-1}};
    for (int[] d : card) {
      int dx = d[0], dz = d[1];
      BlockPos flat = p.add(dx, 0, dz);
      if (flat.getY() >= minY && !isBlockedNow(flat, now) && canStandForMove(w, flat, buildY, allowWet)) list.add(flat);
      BlockPos up = p.add(dx, 1, dz);
      if (up.getY() >= minY && !isBlockedNow(up, now) && isHeadPassableStatic(w, p.up(2)) && canStandForMove(w, up, buildY, allowWet)) list.add(up);
      BlockPos dn = p.add(dx, -1, dz);
      if (dn.getY() >= minY && !isBlockedNow(dn, now)
        && isFeetPassableStatic(w, p.add(dx, 0, dz)) && isHeadPassableStatic(w, p.add(dx, 1, dz))
        && isHeadPassableStatic(w, dn.up(2)) && canStandForMove(w, dn, buildY, allowWet)) {
        list.add(dn);
      }
    }
    int[][] diag = {{1,1},{1,-1},{-1,1},{-1,-1}};
    for (int[] d : diag) {
      int dx = d[0], dz = d[1];
      BlockPos flat = p.add(dx, 0, dz);
      if (flat.getY() < minY || isBlockedNow(flat, now)) continue;
      if (!isFeetPassableStatic(w, p.add(dx, 0, 0)) || !isHeadPassableStatic(w, p.add(dx, 1, 0))) continue;
      if (!isFeetPassableStatic(w, p.add(0, 0, dz)) || !isHeadPassableStatic(w, p.add(0, 1, dz))) continue;
      if (!hasFloorStatic(w, p.add(dx, -1, 0)) || !hasFloorStatic(w, p.add(0, -1, dz))) continue;
      if (canStandForMove(w, flat, buildY, allowWet)) list.add(flat);
    }
    return list;
  }

  private boolean canStandForMove(ClientWorld w, BlockPos feet, int buildY, boolean allowWet) {
    if (!canStandBasic(w, feet)) return false;
    if (!allowWet && (hasFluid(w, feet) || (feet.getY() <= buildY && isSlipperyIce(w, feet.down())))) return false;
    return true;
  }

  private boolean canStandDry(ClientWorld w, BlockPos feet) { return canStandBasic(w, feet) && !hasFluid(w, feet); }
  private boolean canStandBasic(ClientWorld w, BlockPos feet) {
    if (!hasFloorStatic(w, feet.down()) || !isFeetPassableStatic(w, feet) || !isHeadPassableStatic(w, feet.up())) return false;
    BlockState fl = w.getBlockState(feet.down());
    return !fl.isOf(Blocks.LAVA) && !fl.isOf(Blocks.MAGMA_BLOCK) && !fl.isOf(Blocks.CACTUS) && !fl.isOf(Blocks.CAMPFIRE);
  }
  private static double floorHeight(ClientWorld w, BlockPos p) { VoxelShape sh = w.getBlockState(p).getCollisionShape(w, p); return sh.isEmpty() ? 0.0 : sh.getMax(Direction.Axis.Y); }
  private static boolean hasFloorStatic(ClientWorld w, BlockPos p) { double h = floorHeight(w, p); return h >= 0.45 && h <= 1.05; }
  private static boolean isFeetPassableStatic(ClientWorld w, BlockPos p) { BlockState s = w.getBlockState(p); return !s.isOf(Blocks.LAVA) && !s.isOf(Blocks.FIRE) && !s.isOf(Blocks.SWEET_BERRY_BUSH) && floorHeight(w, p) <= 0.25; }
  private static boolean isHeadPassableStatic(ClientWorld w, BlockPos p) { BlockState s = w.getBlockState(p); return s.getCollisionShape(w, p).isEmpty() && !s.isOf(Blocks.LAVA); }
  private boolean hasFluid(ClientWorld w, BlockPos p) { return !w.getBlockState(p).getFluidState().isEmpty(); }
  private boolean isSlipperyIce(ClientWorld w, BlockPos p) { BlockState s = w.getBlockState(p); return s.isOf(Blocks.ICE) || s.isOf(Blocks.PACKED_ICE) || s.isOf(Blocks.BLUE_ICE); }
}
