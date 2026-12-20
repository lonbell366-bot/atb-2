package com.smartatb;

import com.smartatb.AtbCore.Config;
import com.smartatb.AtbWorld.BuildEngine;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.text.Text;

import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

public final class AtbSettingsScreen extends Screen {

  private enum Tab { SETTINGS, LOGS, TUNING }

  private final BuildEngine engine;
  private Tab activeTab = Tab.SETTINGS;
  private int logScroll = 0;
  private int px, py, pw, ph;

  public AtbSettingsScreen(BuildEngine engine) {
    super(Text.literal("SmartATB"));
    this.engine = engine;
  }

  @Override
  protected void init() {
    this.clearChildren();
    pw = Math.min(430, this.width - 24);
    ph = Math.min(286, this.height - 24);
    px = (this.width - pw) / 2;
    py = (this.height - ph) / 2;

    int pad = 10;
    int tabW = (pw - pad * 2 - 12) / 3;
    int tabY = py + 32;

    this.addDrawableChild(ButtonWidget.builder(Text.literal("Cai Dat"), b -> switchTab(Tab.SETTINGS))
      .dimensions(px + pad, tabY, tabW, 20).build());

    int totalLogs = AtbDiagnostics.snapshot().size();
    this.addDrawableChild(ButtonWidget.builder(Text.literal("Bao Loi (" + totalLogs + ")"), b -> {
      AtbDiagnostics.markAllRead();
      switchTab(Tab.LOGS);
    }).dimensions(px + pad + tabW + 6, tabY, tabW, 20).build());

    this.addDrawableChild(ButtonWidget.builder(Text.literal("Tinh Chinh"), b -> switchTab(Tab.TUNING))
      .dimensions(px + pad + (tabW + 6) * 2, tabY, tabW, 20).build());

    this.addDrawableChild(ButtonWidget.builder(
      Text.literal(engine.isRunning() ? "§aDANG CHAY" : "§cTAM DUNG"),
      b -> { engine.setRunning(!engine.isRunning(), this.client); this.init(); }
    ).dimensions(px + pw - 86, py + 6, 76, 18).build());

    int contentY = py + 62;
    int contentW = pw - pad * 2;
    switch (activeTab) {
      case SETTINGS -> buildSettingsTab(px + pad, contentY, contentW);
      case LOGS -> buildLogsTab(px + pad, contentY, contentW);
      case TUNING -> buildTuningTab(px + pad, contentY, contentW);
    }

    this.addDrawableChild(ButtonWidget.builder(Text.literal("Dong"), b -> this.close())
      .dimensions(px + pw - 74, py + ph - 26, 64, 20).build());
  }

  private void switchTab(Tab tab) {
    this.activeTab = tab;
    this.logScroll = 0;
    this.init();
  }

  private void buildSettingsTab(int x, int y, int w) {
    Config cfg = Config.get();
    int cw = (w - 8) / 2, ch = 22, gap = 6;

    addToggle(x, y, cw, ch, "EasyPlace (F9/RClick)", () -> cfg.easyPlaceEnabled, () -> cfg.easyPlaceEnabled = !cfg.easyPlaceEnabled);
    addToggle(x + cw + 8, y, cw, ch, "Spoof Huong (Obser UP)", () -> cfg.allowSpoofFacing, () -> cfg.allowSpoofFacing = !cfg.allowSpoofFacing);
    y += ch + gap;

    addToggle(x, y, cw, ch, "Ngoi Truoc Khi Dat", () -> cfg.sneakBeforePlace, () -> cfg.sneakBeforePlace = !cfg.sneakBeforePlace);
    addToggle(x + cw + 8, y, cw, ch, "Leo Len Mat Tang", () -> cfg.cornerStepUpPerLayer, () -> cfg.cornerStepUpPerLayer = !cfg.cornerStepUpPerLayer);
    y += ch + gap;

    addToggle(x, y, cw, ch, "Tu Lay Do /order", () -> cfg.autoOrderRestockEnabled, () -> cfg.autoOrderRestockEnabled = !cfg.autoOrderRestockEnabled);
    addToggle(x + cw + 8, y, cw, ch, "Tu /sell Xo Rong", () -> cfg.autoSellBucketsEnabled, () -> cfg.autoSellBucketsEnabled = !cfg.autoSellBucketsEnabled);
    y += ch + gap;

    addToggle(x, y, cw, ch, "AutoEat Thit Bo", () -> cfg.autoEatEnabled, () -> cfg.autoEatEnabled = !cfg.autoEatEnabled);
    addToggle(x + cw + 8, y, cw, ch, "Swap-Back Thu Cong", () -> cfg.easyPlaceSwapBackAfterManual, () -> cfg.easyPlaceSwapBackAfterManual = !cfg.easyPlaceSwapBackAfterManual);
    y += ch + gap + 6;

    this.addDrawableChild(ButtonWidget.builder(Text.literal("Quet Lai Schematic Litematica"), b -> {
      if (this.client != null) engine.syncFromLitematicaNow(this.client);
      this.init();
    }).dimensions(x, y, w, 22).build());
  }

  private void buildLogsTab(int x, int y, int w) {
    int btnY = py + ph - 52;
    int bw = (w - 24) / 5;
    this.addDrawableChild(ButtonWidget.builder(Text.literal("Len"), b -> { logScroll = Math.max(0, logScroll - 1); })
      .dimensions(x, btnY, bw, 20).build());
    this.addDrawableChild(ButtonWidget.builder(Text.literal("Xuong"), b -> {
      int maxS = Math.max(0, AtbDiagnostics.snapshot().size() - 4);
      logScroll = Math.min(maxS, logScroll + 1);
    }).dimensions(x + (bw + 6), btnY, bw, 20).build());
    this.addDrawableChild(ButtonWidget.builder(Text.literal("Copy Loi"), b -> {
      if (this.client != null) this.client.keyboard.setClipboard(AtbDiagnostics.exportForClipboard());
    }).dimensions(x + (bw + 6) * 2, btnY, bw, 20).build());
    this.addDrawableChild(ButtonWidget.builder(Text.literal("Xoa Log"), b -> {
      AtbDiagnostics.clear(); logScroll = 0; this.init();
    }).dimensions(x + (bw + 6) * 3, btnY, bw, 20).build());
    this.addDrawableChild(ButtonWidget.builder(Text.literal("Quet Schem"), b -> {
      if (this.client != null) engine.syncFromLitematicaNow(this.client);
      this.init();
    }).dimensions(x + (bw + 6) * 4, btnY, bw, 20).build());
  }

  private void buildTuningTab(int x, int y, int w) {
    Config cfg = Config.get();
    int rh = 22, gap = 6;

    addStepper(x, y, w, rh, "Tam dat gan (ATB)",
      () -> String.format(Locale.US, "%.2f", cfg.closePlaceReach),
      () -> cfg.closePlaceReach = Math.max(2.2, Math.round((cfg.closePlaceReach - 0.15) * 100.0) / 100.0),
      () -> cfg.closePlaceReach = Math.min(3.8, Math.round((cfg.closePlaceReach + 0.15) * 100.0) / 100.0));
    y += rh + gap;

    addStepper(x, y, w, rh, "Tam voi toi da (Reach)",
      () -> String.format(Locale.US, "%.2f", cfg.maxPlaceReach),
      () -> cfg.maxPlaceReach = Math.max(3.2, Math.round((cfg.maxPlaceReach - 0.2) * 100.0) / 100.0),
      () -> cfg.maxPlaceReach = Math.min(4.4, Math.round((cfg.maxPlaceReach + 0.2) * 100.0) / 100.0));
    y += rh + gap;

    addStepper(x, y, w, rh, "Nguong /sell xo rong",
      () -> cfg.emptyBucketSellThreshold + " xo",
      () -> cfg.emptyBucketSellThreshold = Math.max(2, cfg.emptyBucketSellThreshold - 1),
      () -> cfg.emptyBucketSellThreshold = Math.min(20, cfg.emptyBucketSellThreshold + 1));
    y += rh + gap;

    int cw = (w - 8) / 2;
    addToggle(x, y, cw, rh, "SafeWalk Chong Te", () -> cfg.safeWalk, () -> cfg.safeWalk = !cfg.safeWalk);
    addToggle(x + cw + 8, y, cw, rh, "Hien HUD Goc Trai", () -> cfg.showHud, () -> cfg.showHud = !cfg.showHud);
    y += rh + gap;

    addToggle(x, y, cw, rh, "Xac Thuc Server", () -> cfg.verifyServerBlockState, () -> cfg.verifyServerBlockState = !cfg.verifyServerBlockState);
    addToggle(x + cw + 8, y, cw, rh, "Mo E Rut Kho (EP)", () -> cfg.easyPlaceAutoPullFromInventory, () -> cfg.easyPlaceAutoPullFromInventory = !cfg.easyPlaceAutoPullFromInventory);
  }

  private void addToggle(int x, int y, int w, int h, String label, BooleanSupplier get, Runnable toggle) {
    String txt = label + ": " + (get.getAsBoolean() ? "§aON" : "§cOFF");
    this.addDrawableChild(ButtonWidget.builder(Text.literal(txt), b -> { toggle.run(); this.init(); })
      .dimensions(x, y, w, h).build());
  }

  private void addStepper(int x, int y, int w, int h, String label, Supplier<String> val, Runnable dec, Runnable inc) {
    int btnW = 24;
    this.addDrawableChild(ButtonWidget.builder(Text.literal("-"), b -> { dec.run(); this.init(); })
      .dimensions(x + w - btnW * 2 - 4, y, btnW, h).build());
    this.addDrawableChild(ButtonWidget.builder(Text.literal("+"), b -> { inc.run(); this.init(); })
      .dimensions(x + w - btnW, y, btnW, h).build());
    ButtonWidget labelBtn = ButtonWidget.builder(Text.literal(label + ": §b" + val.get()), b -> {})
      .dimensions(x, y, w - btnW * 2 - 8, h).build();
    labelBtn.active = false;
    this.addDrawableChild(labelBtn);
  }

  @Override
  public void render(DrawContext ctx, int mouseX, int mouseY, float delta) {
    ctx.fill(px, py, px + pw, py + ph, 0xE60F172A);
    ctx.fill(px, py, px + pw, py + 2, 0xFF38BDF8);
    ctx.fill(px, py + ph - 2, px + pw, py + ph, 0xFF1E293B);
    ctx.fill(px, py + 28, px + pw, py + 29, 0xFF1E293B);
    ctx.fill(px, py + ph - 30, px + pw, py + ph - 29, 0xFF1E293B);

    ctx.drawTextWithShadow(this.textRenderer, "§b■ §lSMART ATB §71.21.11", px + 10, py + 10, 0xFFFFFFFF);

    int errs = AtbDiagnostics.countByLevel(AtbDiagnostics.Level.ERROR);
    int warns = AtbDiagnostics.countByLevel(AtbDiagnostics.Level.WARN);
    if (errs > 0) ctx.drawTextWithShadow(this.textRenderer, "§c! " + errs + " LOI", px + pw - 148, py + 10, 0xFFFFFFFF);
    else if (warns > 0) ctx.drawTextWithShadow(this.textRenderer, "§e! " + warns + " CB", px + pw - 148, py + 10, 0xFFFFFFFF);

    if (activeTab == Tab.LOGS) renderLogsList(ctx);

    ctx.drawTextWithShadow(this.textRenderer, "§7F8: Cai Dat | F9/RClick: EasyPlace | F10: Bat/Tat", px + 10, py + ph - 20, 0xFF94A3B8);
    super.render(ctx, mouseX, mouseY, delta);
  }

  private void renderLogsList(DrawContext ctx) {
    int x = px + 10, w = pw - 20, y = py + 62;
    ctx.fill(x, y, x + w, y + 18, 0xFF1E293B);
    String stat = "Da dat: " + AtbDiagnostics.getSessionPlaced()
      + " | Uptime: " + AtbDiagnostics.getUptimeText()
      + " | Cach day: " + AtbDiagnostics.getSecondsSinceLastPlace() + "s"
      + " | Y=" + engine.getPlanner().getCurrentY();
    ctx.drawTextWithShadow(this.textRenderer, stat, x + 6, y + 5, 0xFF93C5FD);
    y += 22;

    List<AtbDiagnostics.LogEntry> logs = AtbDiagnostics.snapshot();
    if (logs.isEmpty()) {
      ctx.drawTextWithShadow(this.textRenderer, "§aKhong co canh bao hay loi nao.", x + 6, y + 10, 0xFFFFFFFF);
      return;
    }
    int maxVisible = 4;
    int start = Math.max(0, Math.min(logScroll, Math.max(0, logs.size() - maxVisible)));
    for (int i = start; i < Math.min(logs.size(), start + maxVisible); i++) {
      AtbDiagnostics.LogEntry e = logs.get(i);
      ctx.fill(x, y, x + w, y + 32, 0xCC111827);
      ctx.fill(x, y, x + 3, y + 32, e.level.color);
      String head = "[" + e.formattedTime() + "] " + e.code + (e.count > 1 ? " (x" + e.count + ")" : "");
      ctx.drawTextWithShadow(this.textRenderer, head, x + 7, y + 4, e.level.color);
      if (e.pos != null) {
        String ps = "(" + e.pos.toShortString() + ")";
        ctx.drawTextWithShadow(this.textRenderer, ps, x + w - this.textRenderer.getWidth(ps) - 6, y + 4, 0xFF94A3B8);
      }
      ctx.drawTextWithShadow(this.textRenderer, e.message, x + 7, y + 18, 0xFFE2E8F0);
      y += 35;
    }
  }

  @Override
  public boolean shouldPause() { return false; }
}
