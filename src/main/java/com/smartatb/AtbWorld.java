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
    private enum State { IDLE, SELECT, WALKING, EDGE_PEEK, AIMING, BREAKING, ADJUSTING, ACTING, VERIFYING, LOOTING, HOME_TP }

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
    private boolean running = false, lastActionFluid = false, justLooted = false, headingLegit = false, sawClientConsume = false;
    private LayerPlanner.Task task;
    private AtbEasyPlace.PlacementPlan plan;
    private List<BlockPos> path = List.of();
    private int pathIdx = 0, aimRetry = 0, repath = 0, peekRetry = 0, postRotTicks = 0, crouchTicks = 0, inPlaceRetry = 0, adjustClicks = 0, slotSettleTicks = 0;
    private int lootEntityId = -1, noPathStreak = 0, prePlaceCount = -1;
    private Item recentLootItem = Items.AIR, brokenTrackItem = Items.AIR, prePlaceItem = Items.AIR;
    private BlockPos lootOriginPos = null, lootReturnPos = null;
    private BlockState prePlaceOrigState = Blocks.AIR.getDefaultState();
    private long verifyMs = 0L, moveChkMs = 0L, peekMs = 0L, breakMs = 0L, adjustWaitMs = 0L, selectHoldUntilMs = 0L, stateEnterMs = 0L, lastCleanupMs = 0L;
    private long lootStartMs = 0L, lootWaitUntilMs = 0L, recentLootUntilMs = 0L, lastHomeCmdMs = 0L, homeStartMs = 0L;
    private double lastX = 0, lastZ = 0, homeOriginX = 0, homeOriginY = 0, homeOriginZ = 0;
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
      noPathStreak = 0; justLooted = false; headingLegit = false; lootOriginPos = null; lootReturnPos = null;
      AtbDiagnostics.info("LOAD_OK", "Da quet: " + sc.displayName() + " (" + sc.worldBlocks().size() + " blocks)", null);
      if (c.player != null) c.player.sendMessage(Text.literal("§a[SmartATB] Da quet: §f" + sc.displayName() + " (" + sc.worldBlocks().size() + " blocks)"), false);
      return true;
    }

    public void setRunning(boolean run, MinecraftClient c) {
      if (!run) {
        running = false; task = null; plan = null; selectHoldUntilMs = 0L; slotSettleTicks = 0;
        lootEntityId = -1; justLooted = false; headingLegit = false; noPathStreak = 0;
        recentLootItem = Items.AIR; brokenTrackItem = Items.AIR; prePlaceItem = Items.AIR; prePlaceCount = -1;
        lootOriginPos = null; lootReturnPos = null;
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
      lootEntityId = -1; justLooted = false; headingLegit = false; noPathStreak = 0;
      recentLootItem = Items.AIR; brokenTrackItem = Items.AIR; lootOriginPos = null; lootReturnPos = null;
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
      if (delay.isInMicroPause()) { AtbMovement.stopMove(c, false); status = "Micro-pause (Anti-Ban)"; return; }

      long now = System.currentTimeMillis();
      if (now - lastCleanupMs > 60_000L) {
        lastCleanupMs = now; planner.pruneStale(now); ignoredLoot.entrySet().removeIf(e -> now >= e.getValue());
      }
      if (task != null && (state == State.AIMING || state == State.ACTING || state == State.ADJUSTING) && (now - stateEnterMs > 3500L)) {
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
        case HOME_TP -> handleHomeTp(c, p, now);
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
      lootReturnPos = AtbPathfinder.resolveSafeStart(c.world, p);
      recentLootItem = brokenItem != null ? brokenItem : Items.AIR;
      recentLootUntilMs = now + 6000L;
      lootWaitUntilMs = now + 650L;
      lootStartMs = now;
      lootEntityId = -1;
      path = List.of(); pathIdx = 0;
      moveChkMs = now; lastX = p.getX(); lastZ = p.getZ();
      status = "Cho lum do vua dap...";
      setState(State.LOOTING);
    }

    private void finishLooting(MinecraftClient c, ClientPlayerEntity p, long now) {
      AtbMovement.releaseMoveKeys(c);
      lootEntityId = -1; recentLootItem = Items.AIR; brokenTrackItem = Items.AIR; lootOriginPos = null;
      justLooted = true;
      if (lootReturnPos != null && p.getBlockPos().getSquaredDistance(lootReturnPos) > 2.2) {
        List<BlockPos> back = pathfinder.findPathToPos(c.world, p, lootReturnPos, 2400);
        if (back.isEmpty() && tryTriggerHome1(c, p, now, "Lum do xong bi ket duoi ho")) {
          lootReturnPos = null; return;
        }
      }
      setState(State.SELECT);
    }
    private void handleLooting(MinecraftClient c, ClientPlayerEntity p, long now) {
      if ((now - lootStartMs) > 6500L) {
        if (lootEntityId != -1) ignoredLoot.put(lootEntityId, now + 15_000L);
        finishLooting(c, p, now); return;
      }

      if (lootEntityId == -1) {
        ItemEntity best = findDroppedItem(c, p, now);
        if (best == null) {
          AtbMovement.releaseMoveKeys(c);
          if (now >= lootWaitUntilMs) finishLooting(c, p, now);
          return;
        }
        if (best.squaredDistanceTo(p) <= 1.35) {
          AtbMovement.releaseMoveKeys(c);
          if (now >= lootWaitUntilMs + 350L) finishLooting(c, p, now);
          return;
        }
        List<BlockPos> lp = pathfinder.findPathToPos(c.world, p, best.getBlockPos(), 2600);
        int idx = AtbMovement.skipCurrentPosIndex(lp, p.getBlockPos());
        if (lp.isEmpty() || idx >= lp.size()) {
          ignoredLoot.put(best.getId(), now + 15_000L);
          if (now >= lootWaitUntilMs) finishLooting(c, p, now);
          return;
        }
        rotator.cancel();
        if (!AtbMovement.keepSafeWalk(c)) AtbMovement.setSneak(c, false);
        path = lp; pathIdx = idx; lootEntityId = best.getId();
        moveChkMs = now; lastX = p.getX(); lastZ = p.getZ();
        status = "Di lum: " + best.getStack().getItem().getName().getString();
      }

      var ent = c.world.getEntityById(lootEntityId);
      if (!(ent instanceof ItemEntity it) || !it.isAlive() || it.isRemoved()) {
        lootEntityId = -1;
        ItemEntity more = findDroppedItem(c, p, now);
        if (more == null) { finishLooting(c, p, now); return; }
        lootWaitUntilMs = now + 200L; return;
      }
      if (it.squaredDistanceTo(p) <= 1.25) {
        AtbMovement.releaseMoveKeys(c);
        return;
      }

      pathIdx = AtbMovement.advancePathIndex(p, path, pathIdx);
      if (pathIdx >= path.size()) {
        List<BlockPos> lp = pathfinder.findPathToPos(c.world, p, it.getBlockPos(), 1800);
        int idx = AtbMovement.skipCurrentPosIndex(lp, p.getBlockPos());
        if (lp.isEmpty() || idx >= lp.size()) {
          ignoredLoot.put(lootEntityId, now + 15_000L); finishLooting(c, p, now); return;
        }
        path = lp; pathIdx = idx;
      }
      if (now - moveChkMs > 900L) {
        double moved = Math.hypot(p.getX() - lastX, p.getZ() - lastZ); moveChkMs = now; lastX = p.getX(); lastZ = p.getZ();
        if (moved < 0.16) { ignoredLoot.put(lootEntityId, now + 15_000L); finishLooting(c, p, now); return; }
      }
      AtbMovement.followPathNode(c, path, pathIdx, rotator);
    }

    private boolean tryTriggerHome1(MinecraftClient c, ClientPlayerEntity p, long now, String reason) {
      if (c.getNetworkHandler() == null || (now - lastHomeCmdMs) < 12_000L) return false;
      lastHomeCmdMs = now; homeStartMs = now; homeOriginX = p.getX(); homeOriginY = p.getY(); homeOriginZ = p.getZ();
      justLooted = false; noPathStreak = 0; task = null; plan = null; lootReturnPos = null;
      AtbMovement.stopMove(c, true); rotator.cancel();
      c.getNetworkHandler().sendChatCommand("home 1");
      AtbDiagnostics.warn("VE_HOME_1", reason + " -> Tu dong /home 1!", p.getBlockPos());
      p.sendMessage(Text.literal("§e[SmartATB] " + reason + " -> Tu dong /home 1!"), false);
      status = "Dang /home 1 (dung yen)..."; setState(State.HOME_TP); return true;
    }

    private void handleHomeTp(MinecraftClient c, ClientPlayerEntity p, long now) {
      AtbMovement.stopMove(c, true);
      double movedSq = Math.pow(p.getX() - homeOriginX, 2) + Math.pow(p.getY() - homeOriginY, 2) + Math.pow(p.getZ() - homeOriginZ, 2);
      if (movedSq > 16.0) { pathfinder.clearTempBlocked(); selectHoldUntilMs = now + 450L; status = "Da ve /home 1 -> Xay tiep..."; setState(State.SELECT); return; }
      if (now - homeStartMs > 6500L) { selectHoldUntilMs = now + 400L; setState(State.SELECT); }
    }

    private void handleSelect(MinecraftClient c, ClientPlayerEntity p, long now) {
      if (AtbSpoofPipeline.isCoolingDown() || now < selectHoldUntilMs) return;
      if (recentLootItem != Items.AIR && now <= recentLootUntilMs) {
        ItemEntity drop = findDroppedItem(c, p, now);
        if (drop != null && drop.squaredDistanceTo(p) > 1.35) {
          beginLootAfterBreak(c, p, drop.getBlockPos(), recentLootItem, now);
          return;
        }
      }

      int y = planner.getCurrentY();
      Item pMiss = planner.findPriorityMissingItem(c.world, p.getBlockPos(), p.getInventory(), orderRestock::isOnCooldown);
      if (Config.get().autoOrderRestockEnabled && pMiss != null && !LayerPlanner.isBucketItem(pMiss) && OrderRestock.hasRoomFor(p.getInventory(), pMiss, false)) {
        Map<Item, Integer> m = planner.computeMissingForCurrentLayer(c.world, p.getBlockPos(), p.getInventory(), orderRestock::isOnCooldown);
        if (!m.isEmpty() && orderRestock.startRestockForLayer(p.getInventory(), m, false)) { AtbMovement.stopMove(c, true); status = "Lay /order: " + pMiss.getName().getString(); return; }
      }
      Optional<LayerPlanner.Task> next = planner.selectNext(c, p, easyPlace, orderRestock::isOnCooldown);
      if (next.isEmpty()) {
        AtbMovement.stopMove(c, true);
        Map<Item, Integer> m = planner.computeMissingForCurrentLayer(c.world, p.getBlockPos(), p.getInventory(), orderRestock::isOnCooldown);
        if (!m.isEmpty()) {
          if (Config.get().autoOrderRestockEnabled) {
            if (orderRestock.startRestockForLayer(p.getInventory(), m, true)) { status = "Thieu " + m.size() + " loai -> /order"; return; }
            if (sellBuckets.hasAnyEmptyBucket(p)) { sellBuckets.start(); status = "Tui day -> Ban xo rong lay o"; return; }
            if (InvHelper.countEmptySlots(p.getInventory()) == 0) { AtbDiagnostics.warn("TUI_DAY", "Tui do da day 0 o trong!", p.getBlockPos()); status = "Tui day! Can trong >= 1 o"; selectHoldUntilMs = now + 1500L; return; }
          }
          AtbDiagnostics.reportMissingMaterials(m, y, p.getBlockPos()); status = "Thieu vat lieu tang Y=" + y; selectHoldUntilMs = now + 1200L; return;
        }
        if (planner.isAllFinished(c.world)) {
          running = false; task = null; plan = null; setState(State.IDLE); status = "Hoan thanh 100%!";
          AtbDiagnostics.info("DONE_ALL", "Da xay xong 100% schematic!", p.getBlockPos());
          p.sendMessage(Text.literal("§a[SmartATB] Da xay xong 100% schematic!"), false); return;
        }
        if (justLooted && tryTriggerHome1(c, p, now, "Lum do xong khong co duong xay")) return;
        status = "Cho vat lieu / cooldown Y=" + planner.getCurrentY(); selectHoldUntilMs = now + 700L; return;
      }
      LayerPlanner.Task t = next.get();
      if (!t.needsBreak() && !t.needsAdjust() && AtbMovement.entityBlocking(c, t.pos())) { planner.defer(t.pos(), 1800L); selectHoldUntilMs = now + 200L; return; }
      startTask(c, p, t, now);
    }

    private void handleWalking(MinecraftClient c, ClientPlayerEntity p, long now) {
      if (task == null) { setState(State.SELECT); return; }
      boolean wantLegit = wantsLegitStand(task);
      boolean loaded = c.world.isChunkLoaded(task.pos().getX() >> 4, task.pos().getZ() >> 4);
      int destY = path.isEmpty() ? p.getBlockPos().getY() : path.get(path.size() - 1).getY();
      boolean headingAbove = !task.needsBreak() && !task.needsAdjust() && destY > task.pos().getY();
      if (loaded) {
        BlockState act = c.world.getBlockState(task.pos());
        if (LayerPlanner.isMatch(act, task.expected())) { doneTask(); return; }
        Item need = LayerPlanner.getRequiredItem(task.expected(), act);
        if (!task.needsBreak() && !task.needsAdjust() && (need == Items.AIR || !InvHelper.hasItemAnywhere(p.getInventory(), need))) { AtbMovement.stopMove(c, true); task = null; setState(State.SELECT); return; }
        boolean hOk = !headingAbove || p.getBlockPos().getY() >= task.pos().getY() + 1;
        boolean canStop = hOk && (headingLegit ? AtbMovement.isLegitNoSpoofNow(c, p, task, easyPlace) : AtbMovement.canPlaceNow(c, p, task, easyPlace));
        if (!p.isTouchingWater() && canStop) { AtbMovement.releaseMoveKeys(c); enterAim(); return; }
      }
      pathIdx = AtbMovement.advancePathIndex(p, path, pathIdx);
      if (pathIdx >= path.size()) {
        AtbMovement.releaseMoveKeys(c);
        boolean readyEnd = loaded && (headingLegit ? AtbMovement.isLegitNoSpoofNow(c, p, task, easyPlace) : AtbMovement.canPlaceNow(c, p, task, easyPlace));
        if (readyEnd) { enterAim(); return; }
        if (loaded && !task.needsBreak() && !task.needsAdjust() && canStartEdgePeek(p, task.pos()) && peekRetry < 2) {
          peekRetry++; AtbMovement.setSneak(c, true); peekMs = now; setState(State.EDGE_PEEK); return;
        }
        if (repath < 2) {
          repath++;
          BlockPos safePos = AtbPathfinder.resolveSafeStart(c.world, p);
          pathfinder.markTempBlocked(safePos, 3500L);
          path = pathfinder.findPathToPlace(c.world, p, safePos, task.pos(), task.expected(), task.needsBreak(), task.needsAdjust(), planner.getCurrentY(), headingLegit);
          pathIdx = AtbMovement.skipCurrentPosIndex(path, p.getBlockPos());
          if (path.isEmpty() || pathIdx >= path.size()) { if (loaded && AtbMovement.canPlaceNow(c, p, task, easyPlace)) { enterAim(); return; } failTask(task.pos()); }
        } else {
          if (loaded && AtbMovement.canPlaceNow(c, p, task, easyPlace)) { enterAim(); return; }
          AtbDiagnostics.warn("GOC_KHUAT", "Khong thay mat tua: " + bName(task), task.pos()); failTask(task.pos());
        }
        return;
      }
      if (now - moveChkMs > 850L) {
        double moved = Math.hypot(p.getX() - lastX, p.getZ() - lastZ); moveChkMs = now; lastX = p.getX(); lastZ = p.getZ();
        if (moved < 0.18) {
          if (canStartEdgePeek(p, task.pos()) && peekRetry < 2) { peekRetry++; AtbMovement.releaseMoveKeys(c); AtbMovement.setSneak(c, true); peekMs = now; setState(State.EDGE_PEEK); return; }
          if (pathIdx < path.size()) pathfinder.markTempBlocked(path.get(pathIdx), 4500L);
          if (!AtbMovement.keepSafeWalk(c)) AtbMovement.setSneak(c, false);
          if (repath < 2) {
            repath++;
            path = pathfinder.findPathToPlace(c.world, p, AtbPathfinder.resolveSafeStart(c.world, p), task.pos(), task.expected(), task.needsBreak(), task.needsAdjust(), planner.getCurrentY(), wantLegit && headingLegit);
            pathIdx = AtbMovement.skipCurrentPosIndex(path, p.getBlockPos());
            if (!path.isEmpty() && pathIdx < path.size()) return;
          }
          if (justLooted && tryTriggerHome1(c, p, now, "Ket sau khi lum do")) return;
          AtbDiagnostics.error("KET_DI_CHUYEN", "Bi ket khi di toi " + bName(task), task.pos());
          AtbMovement.stopMove(c, false); failTask(task.pos()); return;
        }
      }
      AtbMovement.followPathNode(c, path, pathIdx, rotator);
    }

    private void handleEdgePeek(MinecraftClient c, ClientPlayerEntity p, long now) {
      if (task == null) { setState(State.SELECT); return; }
      AtbMovement.setSneak(c, true);
      boolean ok = headingLegit ? AtbMovement.isLegitNoSpoofNow(c, p, task, easyPlace) : AtbMovement.canPlaceNow(c, p, task, easyPlace);
      if (ok) { AtbMovement.releaseMoveKeys(c); enterAim(); return; }
      if (now - peekMs > 2400L) { AtbMovement.releaseMoveKeys(c); AtbDiagnostics.warn("KHONG_MAT_TUA", "Khong thay mat tua cho " + bName(task), task.pos()); failTask(task.pos()); return; }
      AtbMovement.sneakEdgePeek(c, task.pos(), rotator);
    }

    private void handleAiming(MinecraftClient c, ClientPlayerEntity p, long now) {
      if (task == null) { setState(State.SELECT); return; }
      AtbMovement.releaseMoveKeys(c);
      if (AtbSpoofPipeline.isCoolingDown()) return;
      if (!AtbMovement.isPlayerStopped(p) && !p.isTouchingWater() && (now - stateEnterMs) < 380L) return;
      BlockState act = c.world.getBlockState(task.pos());
      if (LayerPlanner.isMatch(act, task.expected())) { doneTask(); return; }
      double reach = Math.min(4.15, Math.max(3.95, Config.get().maxPlaceReach));
      if (task.needsBreak()) {
        if (act.isAir() || act.isReplaceable()) { startTask(c, p, new LayerPlanner.Task(task.pos(), task.expected(), task.phase(), false, false), now); return; }
        brokenTrackItem = act.getBlock().asItem();
        AtbMovement.equipBestBreakTool(c, p, act, delay);
        if (AtbMovement.requiresSilkTouch(act) && !AtbMovement.hasSilkTouch(p.getMainHandStack())) { AtbDiagnostics.warn("CAN_SILK", "Can Silk Touch: " + act.getBlock().getName().getString(), task.pos()); failTask(task.pos()); return; }
        BlockHitResult hit = AtbMovement.findVisibleBreakHit(c, p, task.pos(), reach);
        if (hit == null) { failTask(task.pos()); return; }
        if (!delay.canAct(HumanDelay.ActionType.ROTATE_RETARGET)) return;
        rotator.aimAt(p, hit.getPos(), delay); breakMs = now; setState(State.BREAKING); return;
      }
      if (task.needsAdjust()) {
        if (!LayerPlanner.needsAdjustAction(act, task.expected())) { task = null; setState(State.SELECT); return; }
        if (AtbMovement.isSneakActive(c) || p.isSneaking()) { AtbMovement.setSneak(c, false); return; }
        BlockHitResult hit = AtbMovement.findVisibleTargetHit(c, p, task.pos(), reach);
        if (hit == null) { failTask(task.pos()); return; }
        if (!delay.canAct(HumanDelay.ActionType.ROTATE_RETARGET)) return;
        rotator.aimAt(p, hit.getPos(), delay); adjustClicks = 0; adjustWaitMs = now; setState(State.ADJUSTING); return;
      }
      if (Config.get().sneakBeforePlace && !p.isTouchingWater()) {
        if (!AtbMovement.isSneakActive(c)) {
          if (!delay.canAct(HumanDelay.ActionType.SNEAK_TOGGLE)) return;
          AtbMovement.setSneak(c, true); delay.markActed(HumanDelay.ActionType.SNEAK_TOGGLE); crouchTicks = 0; return;
        }
        if (++crouchTicks < 2 || (!p.isSneaking() && crouchTicks < 6)) return;
      }
      Optional<AtbEasyPlace.PlacementPlan> solved = easyPlace.solvePlacement(c.world, p, task.pos(), task.expected(), reach);
      if (solved.isEmpty()) {
        if (canStartEdgePeek(p, task.pos()) && peekRetry < 2) { peekRetry++; AtbMovement.setSneak(c, true); peekMs = now; setState(State.EDGE_PEEK); return; }
        AtbDiagnostics.warn("KHONG_MAT_TUA", "Khong thay mat tua cho " + bName(task), task.pos()); failTask(task.pos()); return;
      }
      Item need = LayerPlanner.getRequiredItem(task.expected(), act);
      if (need == Items.AIR || !InvHelper.hasItemAnywhere(p.getInventory(), need)) { task = null; setState(State.SELECT); return; }
      if (!p.getMainHandStack().isOf(need)) {
        if (invPull.startIfNeeded(p, need, Config.get().buildHotbarSlot)) { slotSettleTicks = 3; return; }
        if (InvHelper.selectFromHotbar(c, need, delay)) { AtbSpoofPipeline.syncSlot(c); slotSettleTicks = 3; }
        return;
      }
      if (slotSettleTicks > 0) { slotSettleTicks--; return; }
      plan = solved.get(); postRotTicks = 0;
      if (rotator.verifyLegitRaycast(c, plan.supportPos(), plan.supportFace(), Math.min(4.25, reach + 0.1)) != null) { postRotTicks = 1; setState(State.ACTING); return; }
      if (!delay.canAct(HumanDelay.ActionType.ROTATE_RETARGET)) return;
      rotator.aimAt(p, plan.hitPoint(), delay); setState(State.ACTING);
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
      if (!AtbMovement.isPlayerStopped(p) && !p.isTouchingWater() && (now - stateEnterMs) < 400L) return;
      if (AtbMovement.isSneakActive(c) || p.isSneaking()) { AtbMovement.setSneak(c, false); return; }
      if (now < adjustWaitMs || !delay.canAct(HumanDelay.ActionType.PLACE_BLOCK)) return;
      if (adjustClicks >= 6) { AtbDiagnostics.warn("CHINH_TICK_LOI", "Khong chinh duoc tick/che do: " + bName(task), task.pos()); failTask(task.pos()); return; }
      if (AtbMovement.executeAdjustClick(c, p, task.pos(), rotator, delay)) {
        adjustClicks++; adjustWaitMs = now + Math.max(190L, AtbSpoofPipeline.getPlayerPingMs(c) + 80L);
      } else if (++aimRetry >= 3) failTask(task.pos());
    }

    private void handleActing(MinecraftClient c, ClientPlayerEntity p, long now) {
      if (rotator.isRotating() || task == null || plan == null || AtbSpoofPipeline.isCoolingDown()) return;
      if (!AtbMovement.isPlayerStopped(p) && !p.isTouchingWater() && (now - stateEnterMs) < 350L) return;
      BlockState act = c.world.getBlockState(task.pos());
      int settle = (!act.getFluidState().isEmpty() || plan.isFluidPlace()) ? 4 : 3;
      if (++postRotTicks < settle) return;
      if (!AtbSpoofPipeline.isWireSyncedWithPlayer(p)) { if (postRotTicks > settle + 6) enterAim(); return; }
      if (!delay.canAct(HumanDelay.ActionType.PLACE_BLOCK)) return;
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
        if (inPlaceRetry < 1) { inPlaceRetry++; aimRetry = 0; slotSettleTicks = 3; enterAim(); return; }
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
      if (trAt == 0L && !AtbSpoofPipeline.isBusy() && (now - verifyMs) > 400L) {
        if (inPlaceRetry < 1) { inPlaceRetry++; aimRetry = 0; enterAim(); return; }
        failTask(task.pos()); return;
      }
      long refMs = (trAt > 0L) ? Math.max(verifyMs, trAt) : verifyMs;
      long confirmWait = Math.max(380L, AtbSpoofPipeline.getPlayerPingMs(c) * 2L + 160L);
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

      if (((t.needsBreak() || t.needsAdjust()) && canAny) || (canLegit && above)) { justLooted = false; noPathStreak = 0; AtbMovement.releaseMoveKeys(c); enterAim(); return; }
      BlockPos safe = AtbPathfinder.resolveSafeStart(c.world, p);

      if (loaded && !t.needsBreak() && !t.needsAdjust() && !wantLegit && canStartEdgePeek(p, t.pos()) && p.getBlockPos().getSquaredDistance(t.pos()) <= 2.5) {
        justLooted = false; noPathStreak = 0; AtbMovement.releaseMoveKeys(c); AtbMovement.setSneak(c, true); peekMs = now; setState(State.EDGE_PEEK); return;
      }

      if (loaded && wantLegit) {
        if (canLegit) {
          List<BlockPos> topL = pathfinder.findPathAboveOnly(c.world, p, safe, t.pos(), t.expected(), false, false, planner.getCurrentY(), true);
          int tIdx = AtbMovement.skipCurrentPosIndex(topL, p.getBlockPos());
          if (!topL.isEmpty() && tIdx < topL.size()) { startWalk(c, p, topL, tIdx, true, now); return; }
          justLooted = false; noPathStreak = 0; AtbMovement.releaseMoveKeys(c); enterAim(); return;
        }
        List<BlockPos> lp = pathfinder.findPathToPlace(c.world, p, safe, t.pos(), t.expected(), false, false, planner.getCurrentY(), true);
        int lIdx = AtbMovement.skipCurrentPosIndex(lp, p.getBlockPos());
        if (!lp.isEmpty() && lIdx < lp.size()) { startWalk(c, p, lp, lIdx, true, now); return; }
        if (canStartEdgePeek(p, t.pos())) { justLooted = false; noPathStreak = 0; headingLegit = true; AtbMovement.releaseMoveKeys(c); AtbMovement.setSneak(c, true); peekMs = now; setState(State.EDGE_PEEK); return; }
        if (!strictGate && canAny) { justLooted = false; noPathStreak = 0; AtbMovement.releaseMoveKeys(c); enterAim(); return; }
      }
      if (loaded && !t.needsBreak() && !t.needsAdjust() && !wantLegit && !above) {
        List<BlockPos> cp = pathfinder.findPathAboveOnly(c.world, p, safe, t.pos(), t.expected(), false, false, planner.getCurrentY(), false);
        int cIdx = AtbMovement.skipCurrentPosIndex(cp, p.getBlockPos());
        if (!cp.isEmpty() && cIdx < cp.size()) { startWalk(c, p, cp, cIdx, false, now); return; }
        if (canAny) { justLooted = false; noPathStreak = 0; AtbMovement.releaseMoveKeys(c); enterAim(); return; }
      }
      List<BlockPos> fp = pathfinder.findPathToPlace(c.world, p, safe, t.pos(), t.expected(), t.needsBreak(), t.needsAdjust(), planner.getCurrentY(), strictGate);
      int fIdx = AtbMovement.skipCurrentPosIndex(fp, p.getBlockPos());
      if (fp.isEmpty() || fIdx >= fp.size()) {
        if (loaded && !strictGate && canAny) { justLooted = false; noPathStreak = 0; AtbMovement.releaseMoveKeys(c); enterAim(); return; }
        if (canStartEdgePeek(p, t.pos())) { justLooted = false; noPathStreak = 0; AtbMovement.releaseMoveKeys(c); AtbMovement.setSneak(c, true); peekMs = now; setState(State.EDGE_PEEK); return; }
        noPathStreak++;
        if ((justLooted || noPathStreak >= 3) && tryTriggerHome1(c, p, now, "Lum do xong khong co duong ra")) return;
        AtbDiagnostics.warn("KHONG_DUONG", "Khong tim duoc cho dung dat: " + bName(t), t.pos());
        planner.defer(t.pos(), 8000L); selectHoldUntilMs = now + 260L; task = null; setState(State.SELECT);
      } else startWalk(c, p, fp, fIdx, false, now);
    }

    private void startWalk(MinecraftClient c, ClientPlayerEntity p, List<BlockPos> lp, int idx, boolean legit, long now) {
      justLooted = false; noPathStreak = 0; headingLegit = legit; rotator.cancel();
      if (!AtbMovement.keepSafeWalk(c)) AtbMovement.setSneak(c, false);
      path = lp; pathIdx = idx; moveChkMs = now; lastX = p.getX(); lastZ = p.getZ(); setState(State.WALKING);
    }

    private void enterAim() { crouchTicks = 0; postRotTicks = 0; setState(State.AIMING); }
    private String bName(LayerPlanner.Task t) { return t.expected().getBlock().getName().getString(); }

    private void doneTask() {
      BlockPos fin = task.pos(); BlockState exp = task.expected();
      justLooted = false; noPathStreak = 0; lootReturnPos = null;
      AtbDiagnostics.recordPlaced(); planner.recordSuccess(fin, exp);
      task = null; plan = null; setState(State.SELECT);
    }

    private void failTask(BlockPos pos) { planner.recordFail(pos); selectHoldUntilMs = System.currentTimeMillis() + 260L; task = null; plan = null; setState(State.SELECT); }
    public LayerPlanner getPlanner() { return planner; }
    public AtbEasyPlace getEasyPlace() { return easyPlace; }
    public HumanDelay getDelay() { return delay; }
    public InvPull getInvPull() { return invPull; }
    public String getStatus() { return status; }
  }
}
