package com.smartatb;

import com.smartatb.AtbAutoTasks.AutoEat;
import com.smartatb.AtbAutoTasks.AutoSellBuckets;
import com.smartatb.AtbAutoTasks.InvPull;
import com.smartatb.AtbAutoTasks.OrderRestock;
import com.smartatb.AtbCore.Config;
import com.smartatb.AtbCore.HumanDelay;
import com.smartatb.AtbCore.InvHelper;
import com.smartatb.AtbCore.LegitRotator;
import com.smartatb.AtbLitematica.LayerPlanner;
import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.item.Item;
import net.minecraft.item.Items;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;

import java.util.List;
import java.util.Map;
import java.util.Optional;

public final class AtbWorld {

  private AtbWorld() {}

  public static final class BuildEngine {
    private enum State { IDLE, SELECT, WALKING, CLIMB_BLOCK, EDGE_PEEK, AIMING, BREAKING, ACTING, VERIFYING }

    private final HumanDelay delay = new HumanDelay();
    private final LegitRotator rotator = new LegitRotator();
    private final AtbEasyPlace easyPlace = new AtbEasyPlace();
    private final LayerPlanner planner = new LayerPlanner();
    private final AtbPathfinder pathfinder = new AtbPathfinder();
    private final OrderRestock orderRestock = new OrderRestock();
    private final AutoSellBuckets sellBuckets = new AutoSellBuckets();
    private final AutoEat autoEat = new AutoEat();
    private final InvPull invPull = new InvPull();

    private State state = State.IDLE;
    private boolean running = false, climbAfterPlace = false, lastActionFluid = false;
    private BlockPos climbTargetPos = null;
    private LayerPlanner.Task task;
    private AtbEasyPlace.PlacementPlan plan;
    private List<BlockPos> path = List.of();
    private int pathIdx = 0, aimRetry = 0, repath = 0, postRotTicks = 0, crouchTicks = 0;
    private long verifyMs = 0L, moveChkMs = 0L, climbMs = 0L, climbRetryMs = 0L, peekMs = 0L;
    private double lastX = 0, lastZ = 0;
    private String status = "Paused (Bam F10 de xay)";

    public boolean isRunning() { return running; }
    public BlockPos getCurrentTargetBlock() { return task != null ? task.pos() : null; }

    public boolean syncFromLitematicaNow(MinecraftClient client) {
      Optional<AtbLitematica.SyncedSchematic> scOpt = AtbLitematica.readActiveSchematic(client);
      if (scOpt.isEmpty()) { AtbDiagnostics.warn("NO_LITEMATICA", "Khong thay schematic dang bat.", null); return false; }
      AtbLitematica.SyncedSchematic sc = scOpt.get();
      planner.load(sc.displayName(), sc.worldBlocks());
      climbRetryMs = 0L;
      AtbDiagnostics.info("LOAD_OK", "Da quet: " + sc.displayName() + " (" + sc.worldBlocks().size() + " blocks)", null);
      if (client.player != null) client.player.sendMessage(Text.literal("§a[SmartATB] Da quet: §f" + sc.displayName() + " (" + sc.worldBlocks().size() + " blocks)"), false);
      return true;
    }

    public void setRunning(boolean run, MinecraftClient client) {
      if (!run) {
        running = false; task = null; plan = null; climbTargetPos = null; climbAfterPlace = false;
        invPull.abort(client); orderRestock.abort(client); sellBuckets.abort(client); autoEat.stopEating(client);
        AtbMovement.stopMove(client, true); rotator.cancel(); AtbSpoofPipeline.reset();
        state = State.IDLE; status = "Paused (Bam F10 de xay)"; return;
      }
      if (!syncFromLitematicaNow(client) && !planner.isLoaded()) {
        running = false; state = State.IDLE; status = "Khong tim thay schem!";
        AtbDiagnostics.error("NO_SCHEM", "Chua bat schematic trong Litematica.", null);
        if (client.player != null) client.player.sendMessage(Text.literal("§c[SmartATB] Chua bat schematic trong Litematica."), false);
        return;
      }
      running = true; task = null; plan = null; climbTargetPos = null; climbAfterPlace = false;
      climbRetryMs = 0L; AtbDiagnostics.onSessionStart();
      state = State.SELECT; status = "Dang xay...";
    }

    public void onTick(MinecraftClient c) {
      if (c.player == null || c.world == null || c.interactionManager == null) return;
      rotator.tick(c); easyPlace.tickSwapBack(c, delay);
      ClientPlayerEntity p = c.player;

      if (invPull.isActive()) { AtbMovement.stopMove(c, false); rotator.cancel(); status = invPull.getStatusText(); invPull.tick(c, delay); return; }
      if (AtbSpoofPipeline.isBusy()) { AtbMovement.releaseMoveKeys(c); return; }

      if (autoEat.isEating() || autoEat.shouldStartEating(p)) {
        AtbMovement.stopMove(c, false);
        if (!autoEat.isEating() && invPull.startIfNeeded(p, Items.COOKED_BEEF, Config.get().foodHotbarSlot)) { status = invPull.getStatusText(); return; }
        status = "AutoEat: Thit bo chin (<=3 dui)"; autoEat.tick(c, delay); return;
      }
      if (!running || !planner.isLoaded()) return;

      if (sellBuckets.isActive() || (!orderRestock.isActive() && sellBuckets.shouldTrigger(p))) {
        AtbMovement.stopMove(c, false); if (!sellBuckets.isActive()) sellBuckets.start();
        status = "AutoSell: >= " + Config.get().emptyBucketSellThreshold + " xo rong"; sellBuckets.tick(c, delay); return;
      }
      if (orderRestock.isActive()) { AtbMovement.stopMove(c, false); status = orderRestock.getStatusText(); orderRestock.tick(c, delay); return; }
      if (delay.isInMicroPause()) { AtbMovement.stopMove(c, false); status = "Micro-pause (Anti-Ban)"; return; }

      AtbDiagnostics.checkAfkHealth(running, p, status, planner.getCurrentY(), getCurrentTargetBlock());
      long now = System.currentTimeMillis();
      switch (state) {
        case SELECT -> handleSelect(c, p, now);
        case CLIMB_BLOCK -> handleClimbBlock(c, p, now);
        case WALKING -> handleWalking(c, p, now);
        case EDGE_PEEK -> handleEdgePeek(c, p, now);
        case AIMING -> handleAiming(c, p, now);
        case BREAKING -> { if (!rotator.isRotating() && task != null && AtbMovement.tickBreak(c, p, task.pos(), delay)) state = State.SELECT; }
        case ACTING -> handleActing(c, p, now);
        case VERIFYING -> handleVerifying(c, now);
        case IDLE -> {}
      }
    }

    private void handleSelect(MinecraftClient c, ClientPlayerEntity p, long now) {
      int y = planner.getCurrentY();

      Item priorityMiss = planner.findPriorityMissingItem(c.world, p.getBlockPos(), p.getInventory(), orderRestock::isOnCooldown);
      if (Config.get().autoOrderRestockEnabled && priorityMiss != null
        && InvHelper.countEmptySlots(p.getInventory()) > Config.get().orderMinFreeSlotsToKeep) {
        Map<Item, Integer> m = planner.computeMissingForCurrentLayer(c.world, p.getBlockPos(), p.getInventory(), orderRestock::isOnCooldown);
        if (!m.isEmpty() && orderRestock.startRestockForLayer(m)) {
          AtbMovement.stopMove(c, true); status = "Lay /order: " + priorityMiss.getName().getString(); return;
        }
      }

      if (Config.get().cornerStepUpPerLayer && p.getBlockPos().getY() <= y && now >= climbRetryMs) {
        Optional<BlockPos> near = planner.findNearestPlacedStandBlock(c.world, p.getBlockPos());
        if (near.isPresent() && near.get().getSquaredDistance(p.getBlockPos()) <= 144.0) { startClimb(c, p, near.get(), now); return; }
        Optional<LayerPlanner.Task> st = planner.findNearestStepUpTask(c.world, p.getBlockPos(), p.getInventory());
        if (st.isPresent()) { climbAfterPlace = true; climbTargetPos = st.get().pos(); startTask(c, p, st.get(), now); status = "Dat 1 block & leo len Y=" + (y + 1); return; }
      }

      climbAfterPlace = false;
      Optional<LayerPlanner.Task> next = planner.selectNext(c, p, easyPlace);
      if (next.isEmpty()) {
        AtbMovement.stopMove(c, true);
        Map<Item, Integer> m = planner.computeMissingForCurrentLayer(c.world, p.getBlockPos(), p.getInventory(), orderRestock::isOnCooldown);
        if (!m.isEmpty()) {
          if (Config.get().autoOrderRestockEnabled && orderRestock.startRestockForLayer(m)) { status = "Thieu " + m.size() + " loai -> /order"; return; }
          AtbDiagnostics.reportMissingMaterials(m, y, p.getBlockPos()); status = "Thieu vat lieu tang Y=" + y; return;
        }
        status = "Hoan thanh / Cho tang Y=" + y; return;
      }
      LayerPlanner.Task t = next.get();
      if (AtbMovement.entityBlocking(c, t.pos())) { planner.defer(t.pos(), 1800L); return; }
      startTask(c, p, t, now);
    }

    private void startClimb(MinecraftClient c, ClientPlayerEntity p, BlockPos pos, long now) {
      rotator.cancel(); climbTargetPos = pos; climbMs = now;
      path = pathfinder.findPathToTopOf(c.world, p.getBlockPos(), pos);
      pathIdx = AtbMovement.skipCurrentPosIndex(path, p.getBlockPos());
      state = State.CLIMB_BLOCK; status = "Leo len mat tang Y=" + (planner.getCurrentY() + 1);
    }
    private void handleClimbBlock(MinecraftClient c, ClientPlayerEntity p, long now) {
      if (p.getBlockPos().getY() >= planner.getCurrentY() + 1) { AtbMovement.releaseMoveKeys(c); climbTargetPos = null; state = State.SELECT; return; }
      if (climbTargetPos == null || now - climbMs > 4500L) {
        AtbMovement.releaseMoveKeys(c); climbRetryMs = now + 2500L;
        if (climbTargetPos != null) { AtbDiagnostics.warn("LEO_LOI", "Khong leo len duoc tang Y=" + planner.getCurrentY(), climbTargetPos); planner.defer(climbTargetPos, 2500L); }
        climbTargetPos = null; state = State.SELECT; return;
      }
      if (pathIdx < path.size()) {
        AtbMovement.followPathNode(c, path, pathIdx, rotator);
        if (AtbMovement.reachedNode(p, path.get(pathIdx), 0.50, 0.9)) pathIdx++;
        return;
      }
      AtbMovement.climbOntoBlock(c, climbTargetPos, rotator);
    }

    private void handleWalking(MinecraftClient c, ClientPlayerEntity p, long now) {
      if (task == null) { state = State.SELECT; return; }
      Item need = LayerPlanner.getRequiredItem(task.expected(), c.world.getBlockState(task.pos()));
      if (!task.needsBreak() && (need == Items.AIR || !InvHelper.hasItemAnywhere(p.getInventory(), need))) {
        AtbMovement.stopMove(c, true); task = null; state = State.SELECT; return;
      }
      if (AtbMovement.canPlaceNow(c, p, task, easyPlace)) { AtbMovement.releaseMoveKeys(c); enterAim(); return; }
      if (pathIdx >= path.size()) {
        AtbMovement.releaseMoveKeys(c);
        if (AtbMovement.canPlaceNow(c, p, task, easyPlace)) enterAim();
        else if (p.getBlockPos().getY() == task.pos().getY() + 1 && p.getBlockPos().getSquaredDistance(task.pos()) <= 4.5) { peekMs = now; state = State.EDGE_PEEK; }
        else if (p.getBlockPos().getSquaredDistance(task.pos()) > 14.0 && repath < 2) {
          repath++; path = pathfinder.findPathToPlace(c.world, p.getBlockPos(), task.pos(), planner.getCurrentY());
          pathIdx = AtbMovement.skipCurrentPosIndex(path, p.getBlockPos());
          if (path.isEmpty() || pathIdx >= path.size()) failTask(task.pos());
        } else { AtbDiagnostics.warn("GOC_KHUAT", "Mat tua bi che: " + bName(task), task.pos()); failTask(task.pos()); }
        return;
      }
      if (now - moveChkMs > 1800L) {
        double moved = Math.hypot(p.getX() - lastX, p.getZ() - lastZ);
        moveChkMs = now; lastX = p.getX(); lastZ = p.getZ();
        if (moved < 0.22) {
          if (repath < 1) {
            repath++; path = pathfinder.findPathToPlace(c.world, p.getBlockPos(), task.pos(), planner.getCurrentY());
            pathIdx = AtbMovement.skipCurrentPosIndex(path, p.getBlockPos());
            if (!path.isEmpty() && pathIdx < path.size()) return;
          }
          AtbDiagnostics.error("KET_DI_CHUYEN", "Bi ket khi di toi " + bName(task), task.pos());
          AtbMovement.stopMove(c, false); failTask(task.pos()); return;
        }
      }
      AtbMovement.followPathNode(c, path, pathIdx, rotator);
      if (AtbMovement.reachedNode(p, path.get(pathIdx), 0.50, 1.0)) pathIdx++;
    }

    private void handleEdgePeek(MinecraftClient c, ClientPlayerEntity p, long now) {
      if (task == null) { state = State.SELECT; return; }
      if (AtbMovement.canPlaceNow(c, p, task, easyPlace)) { AtbMovement.releaseMoveKeys(c); enterAim(); return; }
      if (now - peekMs > 1100L) { AtbMovement.releaseMoveKeys(c); failTask(task.pos()); return; }
      AtbMovement.sneakEdgePeek(c, task.pos(), rotator);
    }

    private void handleAiming(MinecraftClient c, ClientPlayerEntity p, long now) {
      if (task == null) { state = State.SELECT; return; }
      AtbMovement.releaseMoveKeys(c);
      if (!AtbMovement.isPlayerStopped(p)) return;

      BlockState act = c.world.getBlockState(task.pos());
      if (task.needsBreak()) {
        if (act.isAir() || act.isReplaceable()) { state = State.SELECT; return; }
        if (AtbMovement.requiresSilkTouch(act) && !AtbMovement.hasSilkTouch(p.getMainHandStack())) {
          AtbDiagnostics.warn("CAN_SILK", "Can Silk Touch: " + act.getBlock().getName().getString(), task.pos());
          failTask(task.pos()); return;
        }
        if (!delay.canAct(HumanDelay.ActionType.ROTATE_RETARGET)) return;
        rotator.aimAt(p, Vec3d.ofCenter(task.pos()), delay); state = State.BREAKING; return;
      }

      if (Config.get().sneakBeforePlace) {
        if (!AtbMovement.isSneakActive(c)) {
          if (!delay.canAct(HumanDelay.ActionType.SNEAK_TOGGLE)) return;
          AtbMovement.setSneak(c, true); delay.markActed(HumanDelay.ActionType.SNEAK_TOGGLE); crouchTicks = 0; return;
        }
        if (++crouchTicks < 2 || (!p.isSneaking() && crouchTicks < 5)) return;
      }

      double reach = Math.max(4.2, Config.get().maxPlaceReach);
      Optional<AtbEasyPlace.PlacementPlan> solved = easyPlace.solvePlacement(c.world, p, task.pos(), task.expected(), reach);
      if (solved.isEmpty()) {
        if (p.getBlockPos().getY() == task.pos().getY() + 1 && p.getBlockPos().getSquaredDistance(task.pos()) <= 4.5) { peekMs = now; state = State.EDGE_PEEK; return; }
        AtbDiagnostics.warn("KHONG_MAT_TUA", "Khong thay mat tua cho " + bName(task), task.pos()); failTask(task.pos()); return;
      }

      Item need = LayerPlanner.getRequiredItem(task.expected(), act);
      if (need == Items.AIR || !InvHelper.hasItemAnywhere(p.getInventory(), need)) { task = null; state = State.SELECT; return; }
      if (!p.getMainHandStack().isOf(need)) {
        if (invPull.startIfNeeded(p, need, Config.get().buildHotbarSlot)) return;
        if (InvHelper.selectFromHotbar(c, need, delay)) {
          AtbSpoofPipeline.syncSlot(c);
        }
        return;
      }

      plan = solved.get(); postRotTicks = 0;
      if (rotator.verifyLegitRaycast(c, plan.supportPos(), plan.supportFace(), Math.max(4.4, reach)) != null) {
        postRotTicks = 1; state = State.ACTING; return;
      }
      if (!delay.canAct(HumanDelay.ActionType.ROTATE_RETARGET)) return;
      rotator.aimAt(p, plan.hitPoint(), delay); state = State.ACTING;
    }

    private void handleActing(MinecraftClient c, ClientPlayerEntity p, long now) {
      if (rotator.isRotating() || task == null || plan == null || !AtbMovement.isPlayerStopped(p)) return;
      if (++postRotTicks < 2 || !delay.canAct(HumanDelay.ActionType.PLACE_BLOCK)) return;

      lastActionFluid = plan.isFluidPlace();
      boolean placed = AtbMovement.executeSmartPlace(c, p, plan, task.expected(), rotator, delay);
      if (!placed) {
        if (aimRetry < 2) { aimRetry++; postRotTicks = 0; rotator.aimAt(p, plan.hitPoint(), delay); return; }
        AtbDiagnostics.warn("LECH_RAYCAST", "Tam ngam chua trung: " + bName(task), task.pos()); failTask(task.pos()); return;
      }
      if (Config.get().verifyServerBlockState) {
        verifyMs = now + (AtbSpoofPipeline.isBusy() ? 160L : 0L);
        state = State.VERIFYING;
      } else {
        doneTask(c, p, now);
      }
    }

    private void handleVerifying(MinecraftClient c, long now) {
      if (task == null) { state = State.SELECT; return; }
      long elapsed = now - verifyMs;
      long ping = AtbSpoofPipeline.getPlayerPingMs(c);
      long minWait = Math.max(260L, ping + 120L);
      long maxWait = Math.max(1050L, ping * 3L + 450L);

      if (elapsed < minWait) return;
      BlockState act = c.world.getBlockState(task.pos());
      if (LayerPlanner.isStepComplete(act, task.expected(), lastActionFluid)) {
        doneTask(c, c.player, now);
        return;
      }
      if (elapsed > maxWait) {
        AtbMovement.syncGhostBlock(c, task.pos());
        AtbDiagnostics.error("SERVER_CHAN", bName(task) + " -> " + AtbMovement.describeState(act) + " != " + AtbMovement.describeState(task.expected()), task.pos());
        failTask(task.pos());
      }
    }

    private void startTask(MinecraftClient c, ClientPlayerEntity p, LayerPlanner.Task t, long now) {
      task = t; plan = null; aimRetry = 0; repath = 0; postRotTicks = 0; crouchTicks = 0; lastActionFluid = false;
      BlockState cur = c.world.getBlockState(t.pos());
      String tag = LayerPlanner.needsWaterBucketAction(cur, t.expected()) ? "Do nuoc -> "
        : (LayerPlanner.needsDryBucketAction(cur, t.expected()) ? "Muc nuoc -> " : "");
      status = "Y=" + planner.getCurrentY() + " | " + tag + bName(t);

      if (AtbMovement.canPlaceNow(c, p, t, easyPlace)) { AtbMovement.releaseMoveKeys(c); enterAim(); return; }
      rotator.cancel();
      if (!AtbMovement.keepSafeWalk(c)) AtbMovement.setSneak(c, false);
      path = pathfinder.findPathToPlace(c.world, p.getBlockPos(), t.pos(), planner.getCurrentY());
      pathIdx = AtbMovement.skipCurrentPosIndex(path, p.getBlockPos());
      moveChkMs = now; lastX = p.getX(); lastZ = p.getZ();
      if (path.isEmpty() || pathIdx >= path.size()) {
        if (p.getBlockPos().getY() == t.pos().getY() + 1 && p.getBlockPos().getSquaredDistance(t.pos()) <= 4.5) { peekMs = now; state = State.EDGE_PEEK; return; }
        AtbDiagnostics.warn("KHONG_DUONG", "Khong tim duoc duong toi " + bName(t), t.pos());
        planner.defer(t.pos(), 8000L); task = null; state = State.SELECT;
      } else state = State.WALKING;
    }

    private void enterAim() { crouchTicks = 0; postRotTicks = 0; state = State.AIMING; }
    private String bName(LayerPlanner.Task t) { return t.expected().getBlock().getName().getString(); }

    private void doneTask(MinecraftClient c, ClientPlayerEntity p, long now) {
      BlockPos fin = task.pos();
      AtbDiagnostics.recordPlaced(); planner.clearFail(fin);
      task = null; plan = null;
      if (climbAfterPlace && fin.equals(climbTargetPos) && p != null) { climbAfterPlace = false; startClimb(c, p, fin, now); }
      else state = State.SELECT;
    }

    private void failTask(BlockPos pos) { planner.recordFail(pos); task = null; plan = null; state = State.SELECT; }

    public LayerPlanner getPlanner() { return planner; }
    public AtbEasyPlace getEasyPlace() { return easyPlace; }
    public HumanDelay getDelay() { return delay; }
    public InvPull getInvPull() { return invPull; }
    public String getStatus() { return status; }
  }
}
