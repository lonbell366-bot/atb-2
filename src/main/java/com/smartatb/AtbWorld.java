package com.smartatb;

import com.smartatb.AtbAutoTasks.*;
import com.smartatb.AtbCore.*;
import com.smartatb.AtbLitematica.LayerPlanner;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.text.Text;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;

import java.util.*;

public final class AtbWorld {

  private AtbWorld() {}

  public static final class BuildEngine {
    private enum State { IDLE, SELECT, WALKING, EDGE_PEEK, AIMING, BREAKING, ADJUSTING, ACTING, VERIFYING, LOOTING }

    private final HumanDelay delay = new HumanDelay();
    private final LegitRotator rotator = new LegitRotator();
    private final AtbEasyPlace easyPlace = new AtbEasyPlace();
    private final LayerPlanner planner = new LayerPlanner();
    private final AtbPathfinder pathfinder = new AtbPathfinder();
    private final OrderRestock orderRestock = new OrderRestock();
    private final AutoSellBuckets sellBuckets = new AutoSellBuckets();
    private final AutoEat autoEat = new AutoEat();
    private final InvPull invPull = new InvPull();
    private final Map<Integer, Long> ignoredLoot = new HashMap<>();

    private State state = State.IDLE;
    private boolean running = false, lastActionFluid = false, headingLegit = false, sawClientConsume = false;
    private LayerPlanner.Task task;
    private AtbEasyPlace.PlacementPlan plan;
    private List<BlockPos> path = List.of();
    private int pathIdx = 0, aimRetry = 0, repath = 0, peekRetry = 0, postRotTicks = 0, crouchTicks = 0, inPlaceRetry = 0, adjustClicks = 0, slotSettleTicks = 0;
    private int lootEntityId = -1, prePlaceCount = -1;
    private Item recentLootItem = Items.AIR, brokenTrackItem = Items.AIR, prePlaceItem = Items.AIR;
    private BlockPos lootOriginPos = null;
    private BlockState prePlaceOrigState = Blocks.AIR.getDefaultState();
    private long verifyMs = 0L, moveChkMs = 0L, peekMs = 0L, breakMs = 0L, adjustWaitMs = 0L, selectHoldUntilMs = 0L, stateEnterMs = 0L, lastCleanupMs = 0L;
    private long lootStartMs = 0L, lootWaitUntilMs = 0L, recentLootUntilMs = 0L, lastPlaceMs = 0L;
    private double lastX = 0, lastZ = 0;
    private String status = "Paused (Bam F10 de xay)";

    public boolean isRunning() { return running; }
    public BlockPos getCurrentTargetBlock() { return task != null ? task.pos() : null; }
    private void setState(State next) { state = next; stateEnterMs = System.currentTimeMillis(); }

    public boolean syncFromLitematicaNow(MinecraftClient c) {
      Optional<AtbLitematica.SyncedSchematic> scOpt = AtbLitematica.readActiveSchematic(c);
      if (scOpt.isEmpty()) { AtbDiagnostics.warn("NO_LITEMATICA", "Khong thay schematic dang bat.", null); return false; }
      AtbLitematica.SyncedSchematic sc = scOpt.get();
      planner.load(sc.displayName(), sc.worldBlocks());
      pathfinder.clearTempBlocked(); ignoredLoot.clear();
      headingLegit = false; lootOriginPos = null;
      AtbDiagnostics.info("LOAD_OK", "Da quet: " + sc.displayName() + " (" + sc.worldBlocks().size() + " blocks)", null);
      if (c.player != null) c.player.sendMessage(Text.literal("§a[SmartATB] Da quet: §f" + sc.displayName() + " (" + sc.worldBlocks().size() + " blocks)"), false);
      return true;
    }

    public void setRunning(boolean run, MinecraftClient c) {
      if (!run) {
        running = false; task = null; plan = null; selectHoldUntilMs = 0L; slotSettleTicks = 0;
        lootEntityId = -1; headingLegit = false;
        recentLootItem = Items.AIR; brokenTrackItem = Items.AIR; prePlaceItem = Items.AIR; prePlaceCount = -1;
        lootOriginPos = null;
        invPull.abort(c); orderRestock.abort(c); sellBuckets.abort(c); autoEat.stopEating(c);
        AtbMovement.stopMove(c, true); rotator.cancel(); AtbSpoofPipeline.reset();
        AtbMovement.cancelBreakingClean(c); pathfinder.clearTempBlocked(); ignoredLoot.clear();
        setState(State.IDLE); status = "Paused (Bam F10 de xay)"; return;
      }
      if (!syncFromLitematicaNow(c) && !planner.isLoaded()) {
        running = false; setState(State.IDLE); status = "Khong tim thay schem!";
        AtbDiagnostics.error("NO_SCHEM", "Chua bat schematic trong Litematica.", null);
        if (c.player != null) c.player.sendMessage(Text.literal("§c[SmartATB] Chua bat schematic trong Litematica."), false);
        return;
      }
      running = true; task = null; plan = null; selectHoldUntilMs = 0L; slotSettleTicks = 0;
      lootEntityId = -1; headingLegit = false;
      recentLootItem = Items.AIR; brokenTrackItem = Items.AIR; lootOriginPos = null;
      AtbSpoofPipeline.reset(); AtbMovement.cancelBreakingClean(c); AtbDiagnostics.onSessionStart();
      setState(State.SELECT); status = "Dang xay...";
    }

    public void onTick(MinecraftClient c) {
      if (c.player == null || c.world == null || c.interactionManager == null) return;
      rotator.tick(c); easyPlace.tickSwapBack(c, delay);
      if (state != State.BREAKING && AtbMovement.shouldGuardBreaking()) AtbMovement.cancelBreakingClean(c);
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

      long now = System.currentTimeMillis();
      if (now - lastCleanupMs > 60_000L) {
        lastCleanupMs = now; planner.pruneStale(now); ignoredLoot.entrySet().removeIf(e -> now >= e.getValue());
      }
      if (task != null && (state == State.AIMING || state == State.ACTING || state == State.ADJUSTING) && (now - stateEnterMs > 3000L)) {
        rotator.cancel(); AtbMovement.releaseMoveKeys(c); failTask(task.pos()); return;
      }
      AtbDiagnostics.checkAfkHealth(running, p, status, planner.getCurrentY(), getCurrentTargetBlock());
      switch (state) {
        case SELECT -> handleSelect(c, p, now);
        case WALKING -> handleWalking(c, p, now);
        case EDGE_PEEK -> handleEdgePeek(c, p, now);
        case AIMING -> handleAiming(c, p, now);
        case BREAKING -> handleBreaking(c, p, now);
        case ADJUSTING -> handleAdjusting(c, p, now);
        case ACTING -> handleActing(c, p, now);
        case VERIFYING -> handleVerifying(c, p, now);
        case LOOTING -> handleLooting(c, p, now);
        case IDLE -> {}
      }
    }

    private boolean wantsLegitStand(LayerPlanner.Task t) {
      return t != null && !t.needsBreak() && !t.needsAdjust() && (AtbEasyPlace.isNoSpoofGate(t.expected()) || AtbSpoofPipeline.prefersLegitStandSpot(t.expected()));
    }

    private boolean canStartEdgePeek(ClientPlayerEntity p, BlockPos pos) {
      return p != null && pos != null && p.getBlockPos().getY() == pos.getY() + 1 && p.getBlockPos().getSquaredDistance(pos) <= 4.5;
    }

    private boolean hasInvRoomFor(PlayerInventory inv, Item item) {
      if (InvHelper.countEmptySlots(inv) > 0) return true;
      for (int i = 0; i < 36; i++) { ItemStack st = inv.getStack(i); if (st.isOf(item) && st.getCount() < st.getMaxCount()) return true; }
      return false;
    }

    private ItemEntity findDroppedItem(MinecraftClient c, ClientPlayerEntity p, long now) {
      Box box = p.getBoundingBox().expand(8.0, 5.0, 8.0);
      List<ItemEntity> drops = c.world.getEntitiesByClass(ItemEntity.class, box, e -> {
        if (!e.isAlive() || e.isRemoved() || ignoredLoot.getOrDefault(e.getId(), 0L) > now || e.getStack().isEmpty()) return false;
        Item it = e.getStack().getItem();
        if (!hasInvRoomFor(p.getInventory(), it)) return false;
        boolean nearBreak = lootOriginPos != null && e.getBlockPos().getSquaredDistance(lootOriginPos) <= 12.0;
        boolean matchItem = recentLootItem != Items.AIR && it == recentLootItem;
        return nearBreak || matchItem;
      });
      ItemEntity best = null; double bestD2 = Double.MAX_VALUE;
      for (ItemEntity it : drops) { double d2 = it.squaredDistanceTo(p); if (d2 < bestD2) { bestD2 = d2; best = it; } }
      return best;
    }

    private void beginLootAfterBreak(MinecraftClient c, ClientPlayerEntity p, BlockPos brokenPos, Item brokenItem, long now) {
      AtbMovement.releaseMoveKeys(c); rotator.cancel();
      task = null; plan = null;
      lootOriginPos = brokenPos != null ? brokenPos.toImmutable() : null;
      recentLootItem = brokenItem != null ? brokenItem : Items.AIR;
      recentLootUntilMs = now + 5000L;
      lootWaitUntilMs = now + 450L;
      lootStartMs = now;
      lootEntityId = -1;
      path = List.of(); pathIdx = 0;
      moveChkMs = now; lastX = p.getX(); lastZ = p.getZ();
      status = "Lum do vua dap...";
      setState(State.LOOTING);
    }

    private void finishLooting(MinecraftClient c) {
      AtbMovement.releaseMoveKeys(c);
      lootEntityId = -1; recentLootItem = Items.AIR; brokenTrackItem = Items.AIR; lootOriginPos = null;
      setState(State.SELECT);
    }
    private void handleBreaking(MinecraftClient c, ClientPlayerEntity p, long now) {
      if (task == null) { AtbMovement.cancelBreakingClean(c); setState(State.SELECT); return; }
      if (now - breakMs > 9000L) { AtbMovement.cancelBreakingClean(c); AtbDiagnostics.warn("DAP_LOI", "Qua 9s chua dap xong block sai: " + bName(task), task.pos()); failTask(task.pos()); return; }
      if (rotator.isRotating()) return;
      BlockState curState = c.world.getBlockState(task.pos());
      if (!curState.isAir() && !curState.isReplaceable()) brokenTrackItem = curState.getBlock().asItem();
      if (AtbMovement.tickBreak(c, p, task.pos(), delay)) {
        BlockPos brokenPos = task.pos().toImmutable();
        Item bItem = brokenTrackItem;
        planner.clearFail(brokenPos);
        beginLootAfterBreak(c, p, brokenPos, bItem, now);
      }
    }

    private void handleAdjusting(MinecraftClient c, ClientPlayerEntity p, long now) {
      if (task == null) { setState(State.SELECT); return; }
      BlockState act = c.world.getBlockState(task.pos());
      if (LayerPlanner.isMatch(act, task.expected())) { doneTask(); return; }
      if (!LayerPlanner.needsAdjustAction(act, task.expected())) { task = null; setState(State.SELECT); return; }
      if (rotator.isRotating()) return;
      if (!AtbMovement.isPlayerStopped(p) && !p.isTouchingWater() && (now - stateEnterMs) < 160L) return;
      if (AtbMovement.isSneakActive(c) || p.isSneaking()) { AtbMovement.setSneak(c, false); return; }
      if (now < adjustWaitMs) return;
      if (adjustClicks >= 6) { AtbDiagnostics.warn("CHINH_TICK_LOI", "Khong chinh duoc tick/che do: " + bName(task), task.pos()); failTask(task.pos()); return; }
      if (AtbMovement.executeAdjustClick(c, p, task.pos(), rotator, delay)) {
        adjustClicks++; adjustWaitMs = now + Math.max(120L, AtbSpoofPipeline.getPlayerPingMs(c) + 40L);
      } else if (++aimRetry >= 3) failTask(task.pos());
    }

    private void handleActing(MinecraftClient c, ClientPlayerEntity p, long now) {
      if (rotator.isRotating() || task == null || plan == null || AtbSpoofPipeline.isCoolingDown()) return;
      BlockState act = c.world.getBlockState(task.pos());
      int settle = (!act.getFluidState().isEmpty() || plan.isFluidPlace()) ? 2 : 1;
      if (++postRotTicks < settle) return;
      if (!AtbSpoofPipeline.isWireSyncedWithPlayer(p)) { if (postRotTicks > settle + 5) enterAim(); return; }
      long minGap = 90L + AtbSpoofPipeline.getConsecutiveRejections() * 90L;
      if ((now - lastPlaceMs) < minGap) return;
      if (LayerPlanner.isMatch(act, task.expected())) { doneTask(); return; }
      Item need = LayerPlanner.getRequiredItem(task.expected(), act);
      if (need == Items.AIR || !p.getMainHandStack().isOf(need)) { enterAim(); return; }

      AtbSpoofPipeline.clearTracking();
      lastActionFluid = plan.isFluidPlace();
      prePlaceItem = need;
      prePlaceCount = InvHelper.countItem(p.getInventory(), need);
      prePlaceOrigState = act;
      sawClientConsume = false;

      if (!AtbMovement.executeSmartPlace(c, p, plan, task.expected(), rotator, delay)) {
        if (aimRetry < 2) { aimRetry++; postRotTicks = 0; return; }
        AtbDiagnostics.warn("LECH_HUONG", "Khong ngam trung mat tua/huong chuan: " + bName(task), task.pos()); failTask(task.pos()); return;
      }
      lastPlaceMs = now;
      if (!lastActionFluid && InvHelper.countItem(p.getInventory(), need) < prePlaceCount) sawClientConsume = true;
      if (Config.get().verifyServerBlockState) { verifyMs = now; setState(State.VERIFYING); } else doneTask();
    }

    private void handleVerifying(MinecraftClient c, ClientPlayerEntity p, long now) {
      if (task == null) { setState(State.SELECT); return; }
      AtbSpoofPipeline.ConfirmOutcome out = AtbSpoofPipeline.getLastOutcome();

      boolean itemRefunded = false;
      if (!lastActionFluid && prePlaceItem != Items.AIR && prePlaceCount > 0 && !AtbSpoofPipeline.isBusy()) {
        int curCnt = InvHelper.countItem(p.getInventory(), prePlaceItem);
        if (curCnt < prePlaceCount) sawClientConsume = true;
        else if (sawClientConsume && curCnt >= prePlaceCount) itemRefunded = true;
      }

      if (itemRefunded || out == AtbSpoofPipeline.ConfirmOutcome.REVERTED) {
        AtbSpoofPipeline.clearTracking();
        AtbSpoofPipeline.recordGhostBackoff();
        if (c.world != null) c.world.setBlockState(task.pos(), prePlaceOrigState, 3);
        if (inPlaceRetry < 1) { inPlaceRetry++; aimRetry = 0; slotSettleTicks = 2; enterAim(); return; }
        pathfinder.markTempBlocked(AtbPathfinder.resolveSafeStart(c.world, p), 5000L);
        AtbDiagnostics.error("GHOST_BLOCK", "Server tra do/huy dat: " + bName(task), task.pos());
        failTask(task.pos()); return;
      }

      if (out == AtbSpoofPipeline.ConfirmOutcome.CONFIRMED) {
        AtbSpoofPipeline.clearTracking(); AtbSpoofPipeline.recordConfirmed(); finishPlacedStep(c); return;
      }

      if (out == AtbSpoofPipeline.ConfirmOutcome.MISMATCH) {
        BlockState srv = AtbSpoofPipeline.getLastServerState(); String wDbg = AtbSpoofPipeline.getWireDebug();
        AtbSpoofPipeline.clearTracking();
        pathfinder.markTempBlocked(AtbPathfinder.resolveSafeStart(c.world, p), 10_000L);
        AtbDiagnostics.warn("SAI_HUONG", bName(task) + " -> " + (srv != null ? AtbMovement.describeState(srv) : "?") + " != " + AtbMovement.describeState(task.expected()) + wDbg, task.pos());
        if (inPlaceRetry < 2) {
          inPlaceRetry++; task = new LayerPlanner.Task(task.pos(), task.expected(), task.phase(), true, false);
          plan = null; aimRetry = 0; status = "Dap sua -> " + bName(task); enterAim(); return;
        }
        failTask(task.pos()); return;
      }

      long trAt = AtbSpoofPipeline.getTrackedAtMs();
      if (trAt == 0L && !AtbSpoofPipeline.isBusy() && (now - verifyMs) > 260L) {
        if (inPlaceRetry < 1) { inPlaceRetry++; aimRetry = 0; enterAim(); return; }
        failTask(task.pos()); return;
      }
      long refMs = (trAt > 0L) ? Math.max(verifyMs, trAt) : verifyMs;
      long ping = AtbSpoofPipeline.getPlayerPingMs(c);
      long confirmWait = AtbSpoofPipeline.getConsecutiveRejections() > 0
        ? Math.max(360L, ping * 2L + 140L)
        : Math.max(150L, ping + 45L);
      if ((now - refMs) >= confirmWait) {
        AtbSpoofPipeline.clearTracking();
        BlockState act = c.world.getBlockState(task.pos());
        boolean stillConsumed = lastActionFluid || prePlaceItem == Items.AIR || InvHelper.countItem(p.getInventory(), prePlaceItem) < prePlaceCount;
        if (stillConsumed && LayerPlanner.isStepComplete(act, task.expected(), lastActionFluid)) {
          AtbSpoofPipeline.recordConfirmed(); finishPlacedStep(c); return;
        }
        if (c.world != null && !stillConsumed) c.world.setBlockState(task.pos(), prePlaceOrigState, 3);
        AtbSpoofPipeline.recordGhostBackoff();
        AtbDiagnostics.error("SERVER_CHAN", bName(task) + " -> " + AtbMovement.describeState(act) + " != " + AtbMovement.describeState(task.expected()), task.pos());
        failTask(task.pos());
      }
    }

    private void finishPlacedStep(MinecraftClient c) {
      if (task != null && c.world != null && LayerPlanner.needsAdjustAction(c.world.getBlockState(task.pos()), task.expected())) {
        task = new LayerPlanner.Task(task.pos(), task.expected(), LayerPlanner.Phase.MAIN, false, true);
        plan = null; aimRetry = 0; adjustClicks = 0; status = "Chinh tick -> " + bName(task); enterAim(); return;
      }
      doneTask();
    }

    private void startTask(MinecraftClient c, ClientPlayerEntity p, LayerPlanner.Task t, long now) {
      task = t; plan = null; aimRetry = 0; repath = 0; peekRetry = 0; postRotTicks = 0; crouchTicks = 0; inPlaceRetry = 0; adjustClicks = 0; lastActionFluid = false; headingLegit = false;
      int rem = planner.countRemainingInCurrentLayer(c.world);
      BlockState cur = c.world.getBlockState(t.pos());
      String tag = t.needsBreak() ? ((cur.getBlock() == t.expected().getBlock()) ? "Dap sai huong -> " : ("Dap " + cur.getBlock().getName().getString() + " -> "))
        : (t.needsAdjust() ? "Chinh tick -> " : (LayerPlanner.needsWaterBucketAction(cur, t.expected()) ? "Do nuoc -> " : (LayerPlanner.needsDryBucketAction(cur, t.expected()) ? "Muc nuoc -> " : "")));
      status = "Y=" + planner.getCurrentY() + " (" + rem + ") | " + tag + bName(t);

      boolean wantLegit = wantsLegitStand(t), strictGate = !t.needsBreak() && !t.needsAdjust() && AtbEasyPlace.isNoSpoofGate(t.expected());
      boolean loaded = c.world.isChunkLoaded(t.pos().getX() >> 4, t.pos().getZ() >> 4), above = p.getBlockPos().getY() >= t.pos().getY() + 1;
      boolean canLegit = loaded && AtbMovement.isLegitNoSpoofNow(c, p, t, easyPlace), canAny = loaded && AtbMovement.canPlaceNow(c, p, t, easyPlace);

      if (((t.needsBreak() || t.needsAdjust()) && canAny) || (canLegit && above)) { AtbMovement.releaseMoveKeys(c); enterAim(); return; }
      BlockPos safe = AtbPathfinder.resolveSafeStart(c.world, p);

      if (loaded && !t.needsBreak() && !t.needsAdjust() && !wantLegit && canStartEdgePeek(p, t.pos()) && p.getBlockPos().getSquaredDistance(t.pos()) <= 2.5) {
        AtbMovement.releaseMoveKeys(c); AtbMovement.setSneak(c, true); peekMs = now; setState(State.EDGE_PEEK); return;
      }

      if (loaded && wantLegit) {
        if (canLegit) {
          List<BlockPos> topL = pathfinder.findPathAboveOnly(c.world, p, safe, t.pos(), t.expected(), false, false, planner.getCurrentY(), true);
          int tIdx = AtbMovement.skipCurrentPosIndex(topL, p.getBlockPos());
          if (!topL.isEmpty() && tIdx < topL.size()) { startWalk(c, p, topL, tIdx, true, now); return; }
          AtbMovement.releaseMoveKeys(c); enterAim(); return;
        }
        List<BlockPos> lp = pathfinder.findPathToPlace(c.world, p, safe, t.pos(), t.expected(), false, false, planner.getCurrentY(), true);
        int lIdx = AtbMovement.skipCurrentPosIndex(lp, p.getBlockPos());
        if (!lp.isEmpty() && lIdx < lp.size()) { startWalk(c, p, lp, lIdx, true, now); return; }
        if (canStartEdgePeek(p, t.pos())) { headingLegit = true; AtbMovement.releaseMoveKeys(c); AtbMovement.setSneak(c, true); peekMs = now; setState(State.EDGE_PEEK); return; }
        if (!strictGate && canAny) { AtbMovement.releaseMoveKeys(c); enterAim(); return; }
      }
      if (loaded && !t.needsBreak() && !t.needsAdjust() && !wantLegit && !above) {
        List<BlockPos> cp = pathfinder.findPathAboveOnly(c.world, p, safe, t.pos(), t.expected(), false, false, planner.getCurrentY(), false);
        int cIdx = AtbMovement.skipCurrentPosIndex(cp, p.getBlockPos());
        if (!cp.isEmpty() && cIdx < cp.size()) { startWalk(c, p, cp, cIdx, false, now); return; }
        if (canAny) { AtbMovement.releaseMoveKeys(c); enterAim(); return; }
      }
      List<BlockPos> fp = pathfinder.findPathToPlace(c.world, p, safe, t.pos(), t.expected(), t.needsBreak(), t.needsAdjust(), planner.getCurrentY(), strictGate);
      int fIdx = AtbMovement.skipCurrentPosIndex(fp, p.getBlockPos());
      if (fp.isEmpty() || fIdx >= fp.size()) {
        if (loaded && !strictGate && canAny) { AtbMovement.releaseMoveKeys(c); enterAim(); return; }
        if (canStartEdgePeek(p, t.pos())) { AtbMovement.releaseMoveKeys(c); AtbMovement.setSneak(c, true); peekMs = now; setState(State.EDGE_PEEK); return; }
        AtbDiagnostics.warn("KHONG_DUONG", "Khong tim duoc cho dung dat: " + bName(t), t.pos());
        planner.defer(t.pos(), 8000L); selectHoldUntilMs = now + 120L; task = null; setState(State.SELECT);
      } else startWalk(c, p, fp, fIdx, false, now);
    }

    private void startWalk(MinecraftClient c, ClientPlayerEntity p, List<BlockPos> lp, int idx, boolean legit, long now) {
      headingLegit = legit; rotator.cancel();
      if (!AtbMovement.keepSafeWalk(c)) AtbMovement.setSneak(c, false);
      path = lp; pathIdx = idx; moveChkMs = now; lastX = p.getX(); lastZ = p.getZ(); setState(State.WALKING);
    }

    private void enterAim() { crouchTicks = 0; postRotTicks = 0; setState(State.AIMING); }
    private String bName(LayerPlanner.Task t) { return t.expected().getBlock().getName().getString(); }

    private void doneTask() {
      BlockPos fin = task.pos(); BlockState exp = task.expected();
      AtbDiagnostics.recordPlaced(); planner.recordSuccess(fin, exp);
      task = null; plan = null; setState(State.SELECT);
    }

    private void failTask(BlockPos pos) { planner.recordFail(pos); selectHoldUntilMs = System.currentTimeMillis() + 120L; task = null; plan = null; setState(State.SELECT); }
    public LayerPlanner getPlanner() { return planner; }
    public AtbEasyPlace getEasyPlace() { return easyPlace; }
    public HumanDelay getDelay() { return delay; }
    public InvPull getInvPull() { return invPull; }
    public String getStatus() { return status; }
  }
}
