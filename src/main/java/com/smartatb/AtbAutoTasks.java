package com.smartatb;

import com.smartatb.AtbCore.Config;
import com.smartatb.AtbCore.HumanDelay;
import com.smartatb.AtbCore.InvHelper;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.client.gui.screen.ingame.InventoryScreen;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.SlotActionType;

import java.util.*;

public final class AtbAutoTasks {

  private AtbAutoTasks() {}

  public static final class InvPull {
    private enum State { IDLE, OPEN_E, WAIT_OPEN, CLICK_MOVE, WAIT_CLOSE }

    private State state = State.IDLE;
    private Item targetItem = null;
    private int targetHotbarSlot = 7;
    private long stateMs = 0L;

    public boolean isActive() { return state != State.IDLE; }

    public String getStatusText() {
      return (state == State.IDLE || targetItem == null) ? "Idle" : ("Mo E lay: " + targetItem.getName().getString());
    }

    public boolean startIfNeeded(ClientPlayerEntity p, Item item, int preferredSlot) {
      if (p == null || item == null || item == Items.AIR) return false;
      PlayerInventory inv = p.getInventory();
      for (int i = 0; i < 9; i++) if (inv.getStack(i).isOf(item)) return false;
      if (!InvHelper.hasItemAnywhere(inv, item)) return false;
      this.targetItem = item;
      this.targetHotbarSlot = preferredSlot;
      transition(State.OPEN_E);
      return true;
    }

    public void abort(MinecraftClient c) {
      if (c != null && c.player != null && c.currentScreen instanceof InventoryScreen) {
        c.player.closeHandledScreen();
        c.setScreen(null);
      }
      state = State.IDLE; targetItem = null;
    }

    public void tick(MinecraftClient c, HumanDelay delay) {
      if (state == State.IDLE || c.player == null || c.interactionManager == null || targetItem == null) { state = State.IDLE; return; }
      ClientPlayerEntity p = c.player;
      if (System.currentTimeMillis() - stateMs > 4500L) { abort(c); return; }

      switch (state) {
        case OPEN_E -> {
          if (!delay.canAct(HumanDelay.ActionType.GUI_CLICK)) return;
          c.setScreen(new InventoryScreen(p));
          delay.markActed(HumanDelay.ActionType.GUI_OPEN_WAIT);
          transition(State.WAIT_OPEN);
        }
        case WAIT_OPEN -> {
          if (!(c.currentScreen instanceof InventoryScreen)) {
            if (System.currentTimeMillis() - stateMs > 600L) abort(c);
            return;
          }
          if (!delay.canAct(HumanDelay.ActionType.GUI_OPEN_WAIT)) return;
          transition(State.CLICK_MOVE);
        }
        case CLICK_MOVE -> {
          if (!(c.currentScreen instanceof InventoryScreen)) { state = State.IDLE; return; }
          if (!delay.canAct(HumanDelay.ActionType.GUI_CLICK)) return;
          int syncId = p.playerScreenHandler.syncId;

          if (!p.playerScreenHandler.getCursorStack().isEmpty()) {
            for (int i = 9; i < 45 && i < p.playerScreenHandler.slots.size(); i++) {
              if (p.playerScreenHandler.getSlot(i).getStack().isEmpty()) {
                c.interactionManager.clickSlot(syncId, i, 0, SlotActionType.PICKUP, p);
                delay.markActed(HumanDelay.ActionType.GUI_CLICK);
                return;
              }
            }
            abort(c); return;
          }

          int src = -1, max = Math.min(36, p.playerScreenHandler.slots.size());
          for (int i = 9; i < max; i++) {
            ItemStack st = p.playerScreenHandler.getSlot(i).getStack();
            if (!st.isEmpty() && st.isOf(targetItem)) { src = i; break; }
          }
          if (src == -1) { closeE(c, delay); return; }

          PlayerInventory inv = p.getInventory();
          int empty = -1;
          for (int i = 0; i < 9; i++) if (inv.getStack(i).isEmpty()) { empty = i; break; }

          if (empty != -1) {
            c.interactionManager.clickSlot(syncId, src, 0, SlotActionType.QUICK_MOVE, p);
          } else {
            int dest = pickSafeHotbar(inv, targetHotbarSlot, targetItem);
            c.interactionManager.clickSlot(syncId, src, dest, SlotActionType.SWAP, p);
          }
          delay.markActed(HumanDelay.ActionType.GUI_CLICK);
          delay.markActed(HumanDelay.ActionType.GUI_CLOSE_WAIT);
          transition(State.WAIT_CLOSE);
        }
        case WAIT_CLOSE -> {
          if (!delay.canAct(HumanDelay.ActionType.GUI_CLOSE_WAIT)) return;
          closeE(c, delay);
        }
        case IDLE -> {}
      }
    }

    private void closeE(MinecraftClient c, HumanDelay delay) {
      ClientPlayerEntity p = c.player;
      if (p != null) {
        p.closeHandledScreen();
        if (c.currentScreen instanceof InventoryScreen) c.setScreen(null);
        if (targetItem != null) {
          for (int i = 0; i < 9; i++) {
            if (p.getInventory().getStack(i).isOf(targetItem)) { InvHelper.setSelectedSlot(p.getInventory(), i); break; }
          }
        }
      }
      delay.markActed(HumanDelay.ActionType.SWITCH_HOTBAR);
      state = State.IDLE; targetItem = null;
    }

    private int pickSafeHotbar(PlayerInventory inv, int pref, Item incoming) {
      int cl = Math.max(0, Math.min(8, pref));
      if (isSafe(inv.getStack(cl), incoming)) return cl;
      for (int i = 8; i >= 0; i--) if (isSafe(inv.getStack(i), incoming)) return i;
      return cl;
    }

    private boolean isSafe(ItemStack s, Item incoming) {
      if (s.isEmpty() || s.isOf(incoming)) return true;
      if (s.isOf(Items.COOKED_BEEF) || s.isOf(Items.TOTEM_OF_UNDYING) || s.isOf(Items.WATER_BUCKET)) return false;
      return s.getMaxDamage() == 0;
    }

    private void transition(State s) { this.state = s; this.stateMs = System.currentTimeMillis(); }
  }

  public static final class AutoEat {
    private boolean eating = false;
    private int prevSlot = -1;
    private long startMs = 0L;

    public boolean isEating() { return eating; }

    public boolean shouldStartEating(ClientPlayerEntity p) {
      if (!Config.get().autoEatEnabled || p == null || p.isCreative() || p.isSpectator()) return false;
      return p.getHungerManager().getFoodLevel() <= Config.get().autoEatHungerThreshold
        && InvHelper.hasItemAnywhere(p.getInventory(), Items.COOKED_BEEF);
    }

    public void stopEating(MinecraftClient c) {
      if (c != null && c.options != null) c.options.useKey.setPressed(false);
      if (eating && c != null && c.player != null && prevSlot >= 0 && prevSlot < 9) {
        InvHelper.setSelectedSlot(c.player.getInventory(), prevSlot);
      }
      eating = false; prevSlot = -1;
    }

    public void tick(MinecraftClient c, HumanDelay delay) {
      ClientPlayerEntity p = c.player;
      if (p == null || c.options == null) { eating = false; return; }

      if (!eating) {
        if (!shouldStartEating(p) || !delay.canAct(HumanDelay.ActionType.EAT_REACT)) return;
        prevSlot = InvHelper.getSelectedSlot(p.getInventory());
        if (!InvHelper.selectFromHotbar(c, Items.COOKED_BEEF, delay)) return;
        eating = true; startMs = System.currentTimeMillis();
        delay.markActed(HumanDelay.ActionType.EAT_REACT);
      }

      if (!p.getMainHandStack().isOf(Items.COOKED_BEEF)
        || p.getHungerManager().getFoodLevel() >= Config.get().autoEatStopThreshold
        || System.currentTimeMillis() - startMs > 6000L) {
        stopEating(c);
        return;
      }
      c.options.useKey.setPressed(true);
    }
  }
  public static final class OrderRestock {
    private enum State { IDLE, SEND_CMD, WAIT_GUI, HANDLE_GUI, WAIT_CLOSE }

    private final Map<Item, Integer> queue = new LinkedHashMap<>();
    private final Map<Item, Long> itemCooldown = new HashMap<>();
    private State state = State.IDLE;
    private Item curItem = null;
    private int curTargetTotal = 0, curWantAdd = 0, startCount = 0;
    private int lastSyncId = -1, pageMoves = 0, collectClicks = 0, yourOrderClicks = 0;
    private String lastTitle = "";
    private long stateMs = 0L, lastClickMs = 0L;

    public boolean isActive() { return state != State.IDLE; }

    public String getStatusText() {
      return (state == State.IDLE || curItem == null) ? "Order: Idle" : ("/order: " + curItem.getName().getString());
    }

    public boolean isOnCooldown(Item item) {
      return item != null && itemCooldown.getOrDefault(item, 0L) > System.currentTimeMillis();
    }

    public boolean startRestockForLayer(Map<Item, Integer> missingByItem) {
      if (isActive() || missingByItem.isEmpty()) return false;
      long now = System.currentTimeMillis();
      queue.clear();
      for (var e : missingByItem.entrySet()) {
        if (e.getKey() != Items.AIR && e.getValue() > 0 && itemCooldown.getOrDefault(e.getKey(), 0L) <= now) {
          queue.put(e.getKey(), e.getValue());
        }
      }
      return !queue.isEmpty() && advanceNextItem(null);
    }

    public void abort(MinecraftClient c) {
      closeScreen(c); queue.clear(); curItem = null; state = State.IDLE;
    }

    public void tick(MinecraftClient c, HumanDelay delay) {
      if (state == State.IDLE || c.player == null || c.interactionManager == null) return;
      ClientPlayerEntity p = c.player;
      long now = System.currentTimeMillis();

      if (now - stateMs > 9000L) {
        if (curItem != null) {
          itemCooldown.put(curItem, now + 30_000L);
          AtbDiagnostics.warn("ORDER_TIMEOUT", "Qua 9s khong lay duoc " + curItem.getName().getString() + " tu /order", p.getBlockPos());
        }
        closeScreen(c);
        if (!advanceNextItem(p)) state = State.IDLE;
        return;
      }

      switch (state) {
        case SEND_CMD -> {
          if (curItem == null) { state = State.IDLE; return; }
          int have = InvHelper.countItem(p.getInventory(), curItem);
          if (curTargetTotal == 0) {
            startCount = have;
            curTargetTotal = have + Math.max(1, curWantAdd);
          }
          if (have >= curTargetTotal || InvHelper.countEmptySlots(p.getInventory()) <= Config.get().orderMinFreeSlotsToKeep) {
            if (!advanceNextItem(p)) state = State.IDLE;
            return;
          }
          if (!delay.canAct(HumanDelay.ActionType.CHAT_COMMAND)) return;
          if (c.currentScreen instanceof HandledScreen) closeScreen(c);
          String cmd = Config.get().orderCommand.trim();
          if (cmd.startsWith("/")) cmd = cmd.substring(1);
          p.networkHandler.sendChatCommand(cmd);
          delay.markActed(HumanDelay.ActionType.CHAT_COMMAND);
          delay.markActed(HumanDelay.ActionType.GUI_OPEN_WAIT);
          lastSyncId = -1; lastTitle = ""; pageMoves = 0; collectClicks = 0; yourOrderClicks = 0;
          transition(State.WAIT_GUI);
        }

        case WAIT_GUI -> {
          if (!(c.currentScreen instanceof HandledScreen)) return;
          if (!delay.canAct(HumanDelay.ActionType.GUI_OPEN_WAIT)) return;
          transition(State.HANDLE_GUI);
        }

        case HANDLE_GUI -> {
          if (!(c.currentScreen instanceof HandledScreen screen)) {
            if (!advanceNextItem(p)) state = State.IDLE;
            return;
          }
          if (!delay.canAct(HumanDelay.ActionType.GUI_CLICK)) return;

          ScreenHandler h = screen.getScreenHandler();
          String title = screen.getTitle().getString().toLowerCase(Locale.ROOT);
          if (h.syncId != lastSyncId || !title.equals(lastTitle)) {
            lastSyncId = h.syncId;
            lastTitle = title;
            collectClicks = 0;
            yourOrderClicks = 0;
            delay.markActed(HumanDelay.ActionType.GUI_OPEN_WAIT);
            transition(State.WAIT_GUI);
            return;
          }

          int topSize = Math.max(0, h.slots.size() - 36);
          if (topSize == 0) { transition(State.WAIT_CLOSE); return; }

          if (title.contains("collect")) {
            int have = InvHelper.countItem(p.getInventory(), curItem);
            if (have >= curTargetTotal || InvHelper.countEmptySlots(p.getInventory()) <= Config.get().orderMinFreeSlotsToKeep) {
              delay.markActed(HumanDelay.ActionType.GUI_CLOSE_WAIT);
              transition(State.WAIT_CLOSE);
              return;
            }
            int takeSlot = -1;
            for (int i = 0; i < topSize; i++) {
              ItemStack st = h.getSlot(i).getStack();
              if (!st.isEmpty() && st.isOf(curItem)) { takeSlot = i; break; }
            }
            if (takeSlot != -1) {
              c.interactionManager.clickSlot(h.syncId, takeSlot, 0, SlotActionType.QUICK_MOVE, p);
              delay.markActed(HumanDelay.ActionType.GUI_CLICK);
              stateMs = now;
              return;
            }
            if (InvHelper.countItem(p.getInventory(), curItem) <= startCount) {
              itemCooldown.put(curItem, now + 30_000L);
              AtbDiagnostics.warn("ORDER_HET_DO", "Order " + curItem.getName().getString() + " da het do trong Collect Items", p.getBlockPos());
            }
            delay.markActed(HumanDelay.ActionType.GUI_CLOSE_WAIT);
            transition(State.WAIT_CLOSE);
            return;
          }

          if (title.contains("edit order") || title.contains("edit")) {
            if (collectClicks >= 2 && now - lastClickMs > 900L) {
              itemCooldown.put(curItem, now + 30_000L);
              AtbDiagnostics.warn("ORDER_CHUA_CO_DO", "Order " + curItem.getName().getString() + " chua co do de Collect", p.getBlockPos());
              delay.markActed(HumanDelay.ActionType.GUI_CLOSE_WAIT);
              transition(State.WAIT_CLOSE);
              return;
            }
            int collectSlot = findSlotByNameOrItem(h, 0, topSize, Items.CHEST, "collect");
            if (collectSlot != -1) {
              collectClicks++;
              lastClickMs = now;
              c.interactionManager.clickSlot(h.syncId, collectSlot, 0, SlotActionType.PICKUP, p);
              delay.markActed(HumanDelay.ActionType.GUI_CLICK);
              stateMs = now;
              return;
            }
            itemCooldown.put(curItem, now + 30_000L);
            AtbDiagnostics.warn("ORDER_LOI_EDIT", "Khong thay ruong Collect trong Edit Order", p.getBlockPos());
            delay.markActed(HumanDelay.ActionType.GUI_CLOSE_WAIT);
            transition(State.WAIT_CLOSE);
            return;
          }

          if (title.contains("your order") || title.contains("my order")) {
            int contentLimit = (topSize >= 18) ? (topSize - 9) : topSize;
            int orderSlot = -1;
            for (int i = 0; i < contentLimit; i++) {
              ItemStack st = h.getSlot(i).getStack();
              if (!st.isEmpty() && st.isOf(curItem)) { orderSlot = i; break; }
            }
            if (orderSlot != -1) {
              c.interactionManager.clickSlot(h.syncId, orderSlot, 0, SlotActionType.PICKUP, p);
              delay.markActed(HumanDelay.ActionType.GUI_CLICK);
              stateMs = now;
              return;
            }
            if (pageMoves < 2) {
              int nextBtn = findBtnByName(h, contentLimit, topSize, "next", "trang sau", "->");
              if (nextBtn != -1) {
                pageMoves++;
                c.interactionManager.clickSlot(h.syncId, nextBtn, 0, SlotActionType.PICKUP, p);
                delay.markActed(HumanDelay.ActionType.GUI_CLICK);
                stateMs = now;
                return;
              }
            }
            itemCooldown.put(curItem, now + 30_000L);
            AtbDiagnostics.warn("ORDER_KHONG_CO", "Khong thay order " + curItem.getName().getString() + " trong Your Orders", p.getBlockPos());
            delay.markActed(HumanDelay.ActionType.GUI_CLOSE_WAIT);
            transition(State.WAIT_CLOSE);
            return;
          }

          int navStart = Math.max(0, topSize - 9);
          int yourBtn = findSlotByNameOrItem(h, navStart, topSize, Items.BARREL, "your order", "my order");
          if (yourBtn != -1 && yourOrderClicks < 2) {
            yourOrderClicks++;
            c.interactionManager.clickSlot(h.syncId, yourBtn, 0, SlotActionType.PICKUP, p);
            delay.markActed(HumanDelay.ActionType.GUI_CLICK);
            stateMs = now;
            return;
          }

          itemCooldown.put(curItem, now + 30_000L);
          AtbDiagnostics.warn("ORDER_KHONG_THAY_NUT", "Khong thay nut Your Orders trong GUI /order", p.getBlockPos());
          delay.markActed(HumanDelay.ActionType.GUI_CLOSE_WAIT);
          transition(State.WAIT_CLOSE);
        }

        case WAIT_CLOSE -> {
          if (!delay.canAct(HumanDelay.ActionType.GUI_CLOSE_WAIT)) return;
          closeScreen(c);
          if (!advanceNextItem(p)) state = State.IDLE;
        }

        case IDLE -> {}
      }
    }

    private boolean advanceNextItem(ClientPlayerEntity p) {
      if (queue.isEmpty()) { curItem = null; state = State.IDLE; return false; }
      var it = queue.entrySet().iterator();
      var next = it.next();
      it.remove();
      curItem = next.getKey(); curWantAdd = next.getValue();
      startCount = (p != null) ? InvHelper.countItem(p.getInventory(), curItem) : 0;
      curTargetTotal = (p != null) ? (startCount + curWantAdd) : 0;
      transition(State.SEND_CMD);
      return true;
    }

    private int findSlotByNameOrItem(ScreenHandler h, int from, int to, Item fallbackItem, String... kws) {
      int fallback = -1;
      for (int i = from; i < to && i < h.slots.size(); i++) {
        ItemStack st = h.getSlot(i).getStack();
        if (st.isEmpty()) continue;
        String nm = st.getName().getString().toLowerCase(Locale.ROOT);
        for (String kw : kws) if (nm.contains(kw)) return i;
        if (fallback == -1 && fallbackItem != null && st.isOf(fallbackItem)) fallback = i;
      }
      return fallback;
    }

    private int findBtnByName(ScreenHandler h, int from, int to, String... kws) {
      for (int i = from; i < to && i < h.slots.size(); i++) {
        ItemStack st = h.getSlot(i).getStack();
        if (st.isEmpty()) continue;
        String nm = st.getName().getString().toLowerCase(Locale.ROOT);
        for (String kw : kws) if (nm.contains(kw)) return i;
      }
      return -1;
    }

    private void closeScreen(MinecraftClient c) {
      if (c != null && c.player != null && c.currentScreen instanceof HandledScreen) c.player.closeHandledScreen();
    }

    private void transition(State s) { this.state = s; this.stateMs = System.currentTimeMillis(); }
  }

  public static final class AutoSellBuckets {
    private enum State { IDLE, SEND_SELL, WAIT_OPEN, MOVE_BUCKETS, WAIT_CLOSE }
    private State state = State.IDLE;
    private long stateMs = 0L;

    public boolean isActive() { return state != State.IDLE; }

    public boolean shouldTrigger(ClientPlayerEntity p) {
      return Config.get().autoSellBucketsEnabled && p != null
        && InvHelper.countItem(p.getInventory(), Items.BUCKET) >= Config.get().emptyBucketSellThreshold;
    }

    public void start() { transition(State.SEND_SELL); }
    public void abort(MinecraftClient c) {
      if (c != null && c.player != null && c.currentScreen instanceof HandledScreen) c.player.closeHandledScreen();
      state = State.IDLE;
    }

    public void tick(MinecraftClient c, HumanDelay delay) {
      if (state == State.IDLE || c.player == null || c.interactionManager == null) return;
      ClientPlayerEntity p = c.player;
      if (System.currentTimeMillis() - stateMs > 7000L) { abort(c); return; }

      switch (state) {
        case SEND_SELL -> {
          if (!delay.canAct(HumanDelay.ActionType.CHAT_COMMAND)) return;
          String cmd = Config.get().sellCommand.trim();
          if (cmd.startsWith("/")) cmd = cmd.substring(1);
          p.networkHandler.sendChatCommand(cmd);
          delay.markActed(HumanDelay.ActionType.CHAT_COMMAND);
          delay.markActed(HumanDelay.ActionType.GUI_OPEN_WAIT);
          transition(State.WAIT_OPEN);
        }
        case WAIT_OPEN -> {
          if (!(c.currentScreen instanceof HandledScreen) || !delay.canAct(HumanDelay.ActionType.GUI_OPEN_WAIT)) return;
          transition(State.MOVE_BUCKETS);
        }
        case MOVE_BUCKETS -> {
          if (!(c.currentScreen instanceof HandledScreen screen)) { state = State.IDLE; return; }
          if (!delay.canAct(HumanDelay.ActionType.GUI_CLICK)) return;
          ScreenHandler h = screen.getScreenHandler();
          int invStart = Math.max(0, h.slots.size() - 36), slot = -1;
          for (int i = invStart; i < h.slots.size(); i++) {
            if (h.getSlot(i).getStack().isOf(Items.BUCKET)) { slot = i; break; }
          }
          if (slot == -1) { delay.markActed(HumanDelay.ActionType.GUI_CLOSE_WAIT); transition(State.WAIT_CLOSE); return; }
          c.interactionManager.clickSlot(h.syncId, slot, 0, SlotActionType.QUICK_MOVE, p);
          delay.markActed(HumanDelay.ActionType.GUI_CLICK); stateMs = System.currentTimeMillis();
        }
        case WAIT_CLOSE -> {
          if (!delay.canAct(HumanDelay.ActionType.GUI_CLOSE_WAIT)) return;
          if (c.currentScreen instanceof HandledScreen) p.closeHandledScreen();
          state = State.IDLE;
        }
        case IDLE -> {}
      }
    }

    private void transition(State s) { this.state = s; this.stateMs = System.currentTimeMillis(); }
  }
}
