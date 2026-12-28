package com.smartatb;

import com.smartatb.AtbCore.Config;
import com.smartatb.AtbCore.InvHelper;
import com.smartatb.AtbLitematica.LayerPlanner;
import com.smartatb.AtbWorld.BuildEngine;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.item.Items;
import net.minecraft.text.*;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.MathHelper;

import java.lang.reflect.*;
import java.util.*;
import java.util.function.*;

public final class AtbClientGui {

  private AtbClientGui() {}

  // 1. FONT CLIENT THANH MANH (Tu dong bat minecraft:uniform 1.21.11)
  private static final Style FNT = resolveFont();
  private static final Style BLD = FNT.withBold(true);

  private static Style resolveFont() {
    try {
      Identifier id = Identifier.of("minecraft", "uniform");
      for (Method m : Style.class.getMethods()) {
        if (!"withFont".equals(m.getName()) || m.getParameterCount() != 1) continue;
        Class<?> pt = m.getParameterTypes()[0];
        if (pt == Identifier.class) return (Style) m.invoke(Style.EMPTY, id);
        Object d = makeDesc(pt, id);
        if (d != null) return (Style) m.invoke(Style.EMPTY, d);
      }
    } catch (Throwable ignored) {}
    return Style.EMPTY;
  }

  private static Object makeDesc(Class<?> cls, Identifier id) {
    try { return cls.getConstructor(Identifier.class).newInstance(id); } catch (Throwable ignored) {}
    for (Class<?> sub : cls.getDeclaredClasses()) {
      try { var c = sub.getConstructor(Identifier.class); c.setAccessible(true); return c.newInstance(id); } catch (Throwable ignored) {}
    }
    return null;
  }

  public static MutableText font(String s) { return Text.literal(s == null ? "" : s).setStyle(FNT); }
  public static MutableText fontBold(String s) { return Text.literal(s == null ? "" : s).setStyle(BLD); }
  public static void drawTxt(DrawContext g, TextRenderer tr, String s, int x, int y, int col, boolean b) {
    g.drawText(tr, b ? fontBold(s) : font(s), x, y, col, false);
  }
  public static void drawTxtSh(DrawContext g, TextRenderer tr, String s, int x, int y, int col, boolean b) {
    MutableText t = b ? fontBold(s) : font(s);
    g.drawText(tr, t, x + 1, y + 1, 0x66000000, false);
    g.drawText(tr, t, x, y, col, false);
  }
  public static int txtW(TextRenderer tr, String s, boolean b) { return tr.getWidth(b ? fontBold(s) : font(s)); }
  private static String trim(TextRenderer tr, String s, int maxW, boolean b) {
    if (s == null) return "";
    if (txtW(tr, s, b) <= maxW) return s;
    int ew = txtW(tr, "...", b), e = s.length();
    while (e > 0 && txtW(tr, s.substring(0, e), b) + ew > maxW) e--;
    return s.substring(0, Math.max(0, e)) + "...";
  }

  // 2. MONOCHROME DEN-TRANG + HIEU UNG DONG NUOC CHAY + NUT GAT ON/OFF MUOT
  private static int lerpCol(int c1, int c2, float t) {
    t = MathHelper.clamp(t, 0f, 1f);
    int a = Math.round(((c1 >>> 24) & 0xFF) + (((c2 >>> 24) & 0xFF) - ((c1 >>> 24) & 0xFF)) * t);
    int r = Math.round(((c1 >>> 16) & 0xFF) + (((c2 >>> 16) & 0xFF) - ((c1 >>> 16) & 0xFF)) * t);
    int g = Math.round(((c1 >>> 8) & 0xFF) + (((c2 >>> 8) & 0xFF) - ((c1 >>> 8) & 0xFF)) * t);
    int b = Math.round((c1 & 0xFF) + ((c2 & 0xFF) - (c1 & 0xFF)) * t);
    return (a << 24) | (r << 16) | (g << 8) | b;
  }

  private static void rFill(DrawContext g, int x, int y, int w, int h, int c) {
    if (w < 4 || h < 4) { g.fill(x, y, x + w, y + h, c); return; }
    g.fill(x + 1, y, x + w - 1, y + 1, c);
    g.fill(x, y + 1, x + w, y + h - 1, c);
    g.fill(x + 1, y + h - 1, x + w - 1, y + h, c);
  }

  private static void rGrad(DrawContext g, int x, int y, int w, int h, int c1, int c2) {
    if (w < 4 || h < 4) { g.fillGradient(x, y, x + w, y + h, c1, c2); return; }
    g.fill(x + 1, y, x + w - 1, y + 1, c1);
    g.fillGradient(x, y + 1, x + w, y + h - 1, c1, c2);
    g.fill(x + 1, y + h - 1, x + w - 1, y + h, c2);
  }

  private static void rBorder(DrawContext g, int x, int y, int w, int h, int c1, int c2) {
    g.fill(x + 1, y, x + w - 1, y + 1, c1);
    g.fill(x + 1, y + h - 1, x + w - 1, y + h, c2);
    g.fillGradient(x, y + 1, x + 1, y + h - 1, c1, c2);
    g.fillGradient(x + w - 1, y + 1, x + w, y + h - 1, c1, c2);
  }

  private static void drawWater(DrawContext g, int x, int y, int w, int h, float t, boolean sm) {
    g.enableScissor(x, y, x + w, y + h);
    int sw = Math.max(24, w / 3), sx0 = x - sw + (int) ((t * 36f) % (w + sw * 2));
    g.fillGradient(sx0, y, sx0 + sw, y + h, 0x15FFFFFF, 0x03FFFFFF);
    int step = sm ? 3 : 4;
    int b1 = y + (int) (h * (sm ? 0.58f : 0.68f)), b2 = y + (int) (h * (sm ? 0.72f : 0.78f)), b3 = y + (int) (h * (sm ? 0.84f : 0.87f));
    float a1 = sm ? 3.2f : 8.5f, a2 = sm ? 2.5f : 6.5f, a3 = sm ? 1.8f : 4.8f;
    for (int sx = x; sx < x + w; sx += step) {
      int ex = Math.min(x + w, sx + step);
      float nx = (sx - x) * 0.032f;
      int w1 = b1 + (int) (Math.sin(nx + t * 1.45f) * a1 + Math.cos(nx * 0.55f - t * 0.9f) * (a1 * 0.4f));
      int w2 = b2 + (int) (Math.sin(nx * 1.35f - t * 2.05f + 1.4f) * a2);
      int w3 = b3 + (int) (Math.sin(nx * 1.85f + t * 2.65f + 3.1f) * a3);
      g.fill(sx, w1, ex, y + h, 0x15D8DEE9); g.fill(sx, w1, ex, w1 + 1, 0x3EFFFFFF);
      g.fill(sx, w2, ex, y + h, 0x1DF0F4FA); g.fill(sx, w2, ex, w2 + 1, 0x5EFFFFFF);
      g.fill(sx, w3, ex, y + h, 0x26FFFFFF); g.fill(sx, w3, ex, w3 + 1, 0x8AFFFFFF);
    }
    for (int i = 0; i < (sm ? 6 : 16); i++) {
      float sd = i * 37.17f, pr = ((t * (10f + (i % 5) * 4.2f) + sd * 3f) % (h + 10f)) / (h + 10f);
      int by = y + h - (int) (pr * (h + 6f)), bx = x + 6 + (int) (Math.abs(Math.sin(sd)) * (w - 12) + Math.sin(t * 1.8f + i) * 5f);
      int sz = (i % 4 == 0) ? 2 : 1, al = (int) (Math.sin(pr * Math.PI) * (sm ? 95.0 : 125.0));
      if (al > 8) g.fill(bx, by, bx + sz, by + sz, (al << 24) | 0xFFFFFF);
    }
    g.disableScissor();
  }

  private static void drawSwitch(DrawContext g, int x, int y, float anim, boolean hov) {
    int w = 32, h = 15;
    int trk = lerpCol(hov ? 0xFF333742 : 0xFF22252E, hov ? 0xFFFFFFFF : 0xFFECEFF4, anim);
    int bdr = lerpCol(hov ? 0xFF707888 : 0xFF424856, 0xFFFFFFFF, anim);
    if (anim > 0.15f) rFill(g, x - 1, y - 1, w + 2, h + 2, ((int) (anim * 48f) << 24) | 0xFFFFFF);
    rFill(g, x, y, w, h, trk); rBorder(g, x, y, w, h, bdr, bdr);
    float ease = anim * anim * (3f - 2f * anim);
    int ks = 11, kx = x + 2 + Math.round(ease * (w - ks - 4)), ky = y + 2;
    rFill(g, kx, ky, ks, ks, lerpCol(0xFF9EA5B5, 0xFF0C0E12, anim));
    g.fill(kx + 4, ky + 4, kx + 7, ky + 7, lerpCol(0xFFE0E4EC, 0xFFFFFFFF, anim));
  }

  // 3. BANG THONG BAO TIEN TRINH KIEU CLIENT (HUD)
  private static float hudPct = 0f, hudRun = 0f;
  private static long hudMs = 0L;

  public static void renderHud(DrawContext g, BuildEngine engine) {
    MinecraftClient mc = MinecraftClient.getInstance();
    if (g == null || mc == null || mc.player == null || mc.world == null || engine == null || mc.options.hudHidden) return;
    long now = System.currentTimeMillis();
    float dt = (hudMs == 0L) ? 0.016f : MathHelper.clamp((now - hudMs) / 1000f, 0.001f, 0.1f);
    hudMs = now;
    float t = (now % 600_000L) / 1000f;
    TextRenderer tr = mc.textRenderer;
    LayerPlanner pl = engine.getPlanner();
    boolean run = engine.isRunning();
    double raw = pl.isLoaded() ? pl.getProgressPercent(mc.world) : 0.0;
    hudPct += ((float) MathHelper.clamp(raw / 100.0, 0.0, 1.0) - hudPct) * Math.min(1f, dt * 8f);
    hudRun += ((run ? 1f : 0f) - hudRun) * Math.min(1f, dt * 10f);

    int x = 8, y = 8, w = 186, h = 68;
    rFill(g, x + 2, y + 2, w, h, 0x66000000);
    rGrad(g, x, y, w, h, 0xE20A0C10, 0xE8161922);
    drawWater(g, x + 1, y + 1, w - 2, h - 2, t, true);
    rBorder(g, x, y, w, h, 0xB8FFFFFF, 0x55757C8A);
    g.fill(x + 1, y + 6, x + 3, y + h - 6, lerpCol(0xFF555C68, 0xFFFFFFFF, hudRun));

    int pulse = (int) ((0.55 + 0.45 * Math.sin(t * 5.0)) * 255.0);
    g.fill(x + 8, y + 8, x + 12, y + 12, run ? ((pulse << 24) | 0xFFFFFF) : 0xFF6B7280);
    drawTxtSh(g, tr, "SMART ATB", x + 16, y + 6, 0xFFFFFFFF, true);

    String bd = run ? "ON" : "OFF";
    int bw = txtW(tr, bd, true) + 8, bx = x + 76;
    rFill(g, bx, y + 5, bw, 11, lerpCol(0xFF252932, 0xFFF4F6FA, hudRun));
    drawTxt(g, tr, bd, bx + 4, y + 6, lerpCol(0xFF9CA3AF, 0xFF0A0C10, hudRun), true);
    String sc = pl.isLoaded() ? pl.getLoadedName() : "Chua load";
    drawTxt(g, tr, trim(tr, sc, w - (bx - x + bw + 10), false), bx + bw + 6, y + 6, 0xFFB8C0CC, false);
    g.fillGradient(x + 8, y + 20, x + w - 8, y + 21, 0x55FFFFFF, 0x11FFFFFF);

    String ly = pl.isLoaded() ? ("Tang Y: " + pl.getCurrentY() + "/" + pl.getMaxY()) : "Tang Y: --";
    String pc = String.format(Locale.US, "%.1f%%", raw);
    drawTxt(g, tr, ly, x + 9, y + 24, 0xFFE5E9F0, false);
    drawTxt(g, tr, pc, x + w - 9 - txtW(tr, pc, true), y + 24, 0xFFFFFFFF, true);

    int barX = x + 9, barY = y + 35, barW = w - 18, barH = 6, fw = Math.round(barW * hudPct);
    rFill(g, barX, barY, barW, barH, 0xCC1E222A);
    if (fw > 2) {
      rGrad(g, barX, barY, fw, barH, 0xFFFFFFFF, 0xFFB8C2D1);
      int wp = barX + (int) ((t * 45f) % Math.max(8, fw)), we = Math.min(barX + fw, wp + 14);
      if (we > wp) g.fill(wp, barY + 1, we, barY + barH - 1, 0x66FFFFFF);
    }
    int xo = InvHelper.countItem(mc.player.getInventory(), Items.WATER_BUCKET);
    int bo = InvHelper.countItem(mc.player.getInventory(), Items.COOKED_BEEF);
    drawTxt(g, tr, "Xo: " + xo + "  |  Bo: " + bo + "  |  " + (Config.get().easyPlaceEnabled ? "EP+" : "EP-"), x + 9, y + 44, 0xFFD0D6E2, false);
    drawTxt(g, tr, trim(tr, engine.getStatus(), w - 18, false), x + 9, y + 55, 0xFF9AA3B2, false);
  }

  private static void saveCfg() {
    Config cfg = Config.get();
    try { Method m = Config.class.getMethod("save"); m.invoke((m.getModifiers() & Modifier.STATIC) != 0 ? null : cfg); return; } catch (Throwable ignored) {}
    try { AtbCore.class.getMethod("saveConfig").invoke(null); } catch (Throwable ignored) {}
  }

  private record LogLine(String lv, String tx) {}

  private static List<LogLine> readLogs() {
    List<LogLine> out = new ArrayList<>();
    try {
      for (String n : new String[]{"getEntries", "getLogs", "getRecentLogs", "snapshot", "entries"}) {
        try { if (AtbDiagnostics.class.getMethod(n).invoke(null) instanceof Collection<?> c) { extractLogs(c, out); if (!out.isEmpty()) return out; } } catch (Throwable ignored) {}
      }
      for (Field f : AtbDiagnostics.class.getDeclaredFields()) {
        if (!Collection.class.isAssignableFrom(f.getType())) continue;
        f.setAccessible(true);
        if (f.get(null) instanceof Collection<?> c) { extractLogs(c, out); if (!out.isEmpty()) return out; }
      }
    } catch (Throwable ignored) {}
    return out;
  }

  private static void extractLogs(Collection<?> col, List<LogLine> out) {
    for (Object it : col) {
      if (it == null) continue;
      String raw = fmtLog(it), up = raw.toUpperCase(Locale.ROOT);
      String lv = (up.contains("ERROR") || up.contains("SERVER_CHAN") || up.contains("GHOST") || up.contains("TREO") || up.contains("KET"))
        ? "ERROR" : ((up.contains("WARN") || up.contains("SAI_") || up.contains("KHONG_")) ? "WARN" : "INFO");
      out.add(new LogLine(lv, raw));
    }
  }

  private static String fmtLog(Object e) {
    String tm = gs(e, "time", "timeStr", "timestamp"), cd = gs(e, "code", "tag", "type"), ms = gs(e, "message", "msg", "detail");
    return (cd != null || ms != null) ? ((tm != null && !tm.isBlank() ? "[" + tm + "] " : "") + (cd != null && !cd.isBlank() ? cd + ": " : "") + (ms != null ? ms : "")) : e.toString();
  }

  private static String gs(Object o, String... ns) {
    for (String n : ns) {
      try { Object v = o.getClass().getMethod(n).invoke(o); if (v != null) return String.valueOf(v); } catch (Throwable ignored) {}
      try { Field f = o.getClass().getDeclaredField(n); f.setAccessible(true); Object v = f.get(o); if (v != null) return String.valueOf(v); } catch (Throwable ignored) {}
    }
    return null;
  }

  private static void clearLogs() {
    for (String n : new String[]{"clear", "clearLogs", "reset"}) {
      try { AtbDiagnostics.class.getMethod(n).invoke(null); return; } catch (Throwable ignored) {}
    }
    try {
      for (Field f : AtbDiagnostics.class.getDeclaredFields()) {
        if (!Collection.class.isAssignableFrom(f.getType())) continue;
        f.setAccessible(true);
        if (f.get(null) instanceof Collection<?> c) c.clear();
      }
    } catch (Throwable ignored) {}
  }

  private static String report(BuildEngine eng) {
    StringBuilder sb = new StringBuilder("=== SMART ATB REPORT ===\n");
    if (eng != null) sb.append("Status: ").append(eng.getStatus()).append("\nY: ").append(eng.getPlanner().getCurrentY()).append("\n");
    for (LogLine l : readLogs()) sb.append("[").append(l.lv()).append("] ").append(l.tx()).append("\n");
    return sb.toString();
  }

  // 4. MAN HINH F8 KIEU CLIENT (Den-Trang + Dong nuoc + Nut gat ON/OFF)
  public static final class ClientConfigScreen extends Screen {
    private enum Tab { SETTINGS, TUNING, LOGS }
    private record TCard(String k, String t, String d, int x, int y, int w, int h, BooleanSupplier g) {}
    private record SCard(String t, String d, Supplier<String> v, float r, int x, int y, int w, int h) {}
    private record PBtn(String l, int x, int y, int w, int h, boolean pri) {}

    private final Screen parent;
    private final BuildEngine engine;
    private final Map<String, Float> anims = new HashMap<>();
    private final List<TCard> toggles = new ArrayList<>();
    private final List<SCard> steppers = new ArrayList<>();
    private final List<PBtn> pills = new ArrayList<>();
    private Tab tab = Tab.SETTINGS;
    private float tabYAnim = 0f, openAnim = 0f, botAnim = 0f;
    private long lastMs = 0L, toastUntil = 0L;
    private int scroll = 0, px, py, pw, ph, sideW, cx, cw;
    private String toast = "";

    public ClientConfigScreen(BuildEngine engine) { this(null, engine); }
    public ClientConfigScreen(Screen parent, BuildEngine engine) { super(fontBold("SMART ATB CLIENT")); this.parent = parent; this.engine = engine; }
    @Override public boolean shouldPause() { return false; }
    @Override public void close() { saveCfg(); if (this.client != null) this.client.setScreen(this.parent); }
    private void toast(String s) { toast = s; toastUntil = System.currentTimeMillis() + 1800L; }
    private int tabY(Tab t) { return py + 76 + t.ordinal() * 25; }
    private static boolean in(int mx, int my, int x, int y, int w, int h) { return mx >= x && mx < x + w && my >= y && my < y + h; }
    @Override
    protected void init() {
      this.clearChildren(); toggles.clear(); steppers.clear(); pills.clear();
      pw = Math.min(452, this.width - 16); ph = Math.min(276, this.height - 14);
      px = (this.width - pw) / 2; py = (this.height - ph) / 2;
      sideW = Math.max(106, Math.min(120, pw / 4)); cx = px + sideW + 10; cw = pw - sideW - 20;
      if (tabYAnim == 0f) tabYAnim = tabY(tab);

      hit(px + 8, py + 40, sideW - 16, 26, () -> {
        if (engine != null && this.client != null) { engine.setRunning(!engine.isRunning(), this.client); toast(engine.isRunning() ? "Da BAT SmartATB" : "Da TAM DUNG SmartATB"); }
      });
      for (Tab t : Tab.values()) hit(px + 8, tabY(t), sideW - 16, 21, () -> { if (tab != t) { tab = t; this.init(); } });
      pill("Quet Schem", px + 8, py + ph - 46, sideW - 16, 17, false, () -> { if (engine != null && this.client != null) toast(engine.syncFromLitematicaNow(this.client) ? "Da quet lai Schematic!" : "Chua bat Schematic!"); });
      pill("Dong (ESC)", px + 8, py + ph - 24, sideW - 16, 17, true, this::close);
      switch (tab) { case SETTINGS -> initSet(); case TUNING -> initTun(); case LOGS -> initLog(); }
    }

    private void hit(int x, int y, int w, int h, Runnable r) { this.addSelectableChild(ButtonWidget.builder(Text.empty(), b -> r.run()).dimensions(x, y, w, h).build()); }
    private void pill(String l, int x, int y, int w, int h, boolean p, Runnable r) { pills.add(new PBtn(l, x, y, w, h, p)); hit(x, y, w, h, r); }
    private void tog(String k, String t, String d, int y, int h, BooleanSupplier g, Consumer<Boolean> s) {
      toggles.add(new TCard(k, t, d, cx, y, cw, h, g)); anims.putIfAbsent(k, g.getAsBoolean() ? 1f : 0f);
      hit(cx, y, cw, h, () -> { s.accept(!g.getAsBoolean()); saveCfg(); });
    }
    private void stp(String t, String d, Supplier<String> v, float r, int y, int h, Runnable dec, Runnable inc) {
      steppers.add(new SCard(t, d, v, r, cx, y, cw, h));
      int bw = 20, bh = Math.min(18, h - 10), by = y + (h - bh) / 2, pX = cx + cw - bw - 6;
      pill("-", pX - bw - 44, by, bw, bh, false, () -> { dec.run(); saveCfg(); this.init(); });
      pill("+", pX, by, bw, bh, true, () -> { inc.run(); saveCfg(); this.init(); });
    }

    private void initSet() {
      Config c = Config.get(); int h = Math.min(25, Math.max(19, (ph - 56) / 8)), g = h + 2, y = py + 33;
      tog("ep", "Easy Place (F9 / RClick)", "Tu chinh huong & dat nhanh theo schematic", y, h, () -> c.easyPlaceEnabled, v -> c.easyPlaceEnabled = v); y += g;
      tog("sp", "Spoof Goc Xoay Ngam", "Giu camera dung im khi dat block xoay huong", y, h, () -> c.allowSpoofFacing, v -> c.allowSpoofFacing = v); y += g;
      tog("pl", "Tu Rut Do Trong Tui", "Tu keo vat lieu tu tui len thanh hotbar", y, h, () -> c.easyPlaceAutoPullFromInventory, v -> c.easyPlaceAutoPullFromInventory = v); y += g;
      tog("sw", "Tra Lai Slot Sau Dat Tay", "Tu chuyen ve o cu sau khi EasyPlace", y, h, () -> c.easyPlaceSwapBackAfterManual, v -> c.easyPlaceSwapBackAfterManual = v); y += g;
      tog("or", "Tu Dong /order Mua Do", "Het vat lieu / xo nuoc tu mo /order lay", y, h, () -> c.autoOrderRestockEnabled, v -> c.autoOrderRestockEnabled = v); y += g;
      tog("sn", "Ngoi Shift Truoc Khi Dat", "Chong mo GUI block & bam mep an toan", y, h, () -> c.sneakBeforePlace, v -> c.sneakBeforePlace = v); y += g;
      tog("sf", "SafeWalk Chong Roi", "Tu giu Shift khi di sat mep vuc / ho", y, h, () -> c.safeWalk, v -> c.safeWalk = v); y += g;
      tog("vf", "Xac Minh Block Server", "Kiem tra ghost block & tu sua khi sai huong", y, h, () -> c.verifyServerBlockState, v -> c.verifyServerBlockState = v);
    }

    private void initTun() {
      Config c = Config.get(); int h = Math.min(34, Math.max(26, (ph - 60) / 5)), g = h + 4, y = py + 35;
      stp("Tam Dat Toi Da", "Khoang cach toi da bot voi toi block", () -> String.format(Locale.US, "%.2f", c.maxPlaceReach), (float) ((c.maxPlaceReach - 3.0) / 1.5), y, h,
        () -> c.maxPlaceReach = Math.max(3.0, Math.round((c.maxPlaceReach - 0.1) * 10.0) / 10.0), () -> c.maxPlaceReach = Math.min(4.5, Math.round((c.maxPlaceReach + 0.1) * 10.0) / 10.0)); y += g;
      stp("Tam Dat Gan (Close)", "Khoang cach uu tien dung lai truoc khi dat", () -> String.format(Locale.US, "%.2f", c.closePlaceReach), (float) ((c.closePlaceReach - 2.6) / 1.6), y, h,
        () -> c.closePlaceReach = Math.max(2.6, Math.round((c.closePlaceReach - 0.1) * 10.0) / 10.0), () -> c.closePlaceReach = Math.min(4.2, Math.round((c.closePlaceReach + 0.1) * 10.0) / 10.0)); y += g;
      stp("O Xay Dung (Hotbar)", "O dung de rut vat lieu tu tui len (1 - 9)", () -> "O " + (c.buildHotbarSlot + 1), c.buildHotbarSlot / 8f, y, h,
        () -> c.buildHotbarSlot = Math.max(0, c.buildHotbarSlot - 1), () -> c.buildHotbarSlot = Math.min(8, c.buildHotbarSlot + 1)); y += g;
      stp("O Thuc An (AutoEat)", "O cam thit bo chin khi doi (1 - 9)", () -> "O " + (c.foodHotbarSlot + 1), c.foodHotbarSlot / 8f, y, h,
        () -> c.foodHotbarSlot = Math.max(0, c.foodHotbarSlot - 1), () -> c.foodHotbarSlot = Math.min(8, c.foodHotbarSlot + 1)); y += g;
      stp("Nguong Ban Xo Rong", "Du so xo rong nay bot se tu /sell", () -> c.emptyBucketSellThreshold + " xo", (c.emptyBucketSellThreshold - 1) / 15f, y, h,
        () -> c.emptyBucketSellThreshold = Math.max(1, c.emptyBucketSellThreshold - 1), () -> c.emptyBucketSellThreshold = Math.min(16, c.emptyBucketSellThreshold + 1));
    }

    private void initLog() {
      int by = py + ph - 26, bw = (cw - 18) / 4;
      pill("Len", cx, by, bw, 17, false, () -> scroll = Math.max(0, scroll - 3));
      pill("Xuong", cx + bw + 6, by, bw, 17, false, () -> scroll += 3);
      pill("Copy Loi", cx + (bw + 6) * 2, by, bw, 17, true, () -> { if (this.client != null && this.client.keyboard != null) { this.client.keyboard.setClipboard(report(engine)); toast("Da copy bao cao loi!"); } });
      pill("Xoa Log", cx + (bw + 6) * 3, by, bw, 17, false, () -> { clearLogs(); scroll = 0; toast("Da xoa sach log!"); });
    }

    @Override
    public void render(DrawContext g, int mx, int my, float delta) {
      long now = System.currentTimeMillis();
      float dt = (lastMs == 0L) ? 0.016f : MathHelper.clamp((now - lastMs) / 1000f, 0.001f, 0.1f);
      lastMs = now;
      float t = (now % 600_000L) / 1000f;
      openAnim = Math.min(1f, openAnim + dt * 7.5f);
      tabYAnim += (tabY(tab) - tabYAnim) * Math.min(1f, dt * 15f);
      boolean run = engine != null && engine.isRunning();
      botAnim += ((run ? 1f : 0f) - botAnim) * Math.min(1f, dt * 13f);
      for (TCard tc : toggles) {
        float cur = anims.getOrDefault(tc.k(), tc.g().getAsBoolean() ? 1f : 0f), trg = tc.g().getAsBoolean() ? 1f : 0f;
        cur += (trg - cur) * Math.min(1f, dt * 14f);
        anims.put(tc.k(), Math.abs(trg - cur) < 0.004f ? trg : cur);
      }

      g.fill(0, 0, this.width, this.height, ((int) (openAnim * 165f) << 24) | 0x050608);
      rFill(g, px + 4, py + 4, pw, ph, 0x77000000);
      rGrad(g, px, py, pw, ph, 0xF20A0C10, 0xF6141720);
      drawWater(g, px + 1, py + 1, pw - 2, ph - 2, t, false);
      rBorder(g, px, py, pw, ph, 0xCCFFFFFF, 0x55757D8C);
      rGrad(g, px + 1, py + 1, sideW - 1, ph - 2, 0xCC07080B, 0xCC0E1117);
      g.fillGradient(px + sideW, py + 6, px + sideW + 1, py + ph - 6, 0x66FFFFFF, 0x18FFFFFF);

      drawSide(g, mx, my, run);
      drawHead(g);
      switch (tab) { case SETTINGS -> drawSet(g, mx, my); case TUNING -> drawTun(g, mx, my); case LOGS -> drawLog(g); }
      drawPills(g, mx, my);

      if (now < toastUntil && !toast.isEmpty()) {
        int tw = txtW(this.textRenderer, toast, true) + 18, tx = px + (pw - tw) / 2, ty = Math.max(4, py - 19);
        rFill(g, tx, ty, tw, 15, 0xEEFFFFFF);
        drawTxt(g, this.textRenderer, toast, tx + 9, ty + 4, 0xFF0A0C10, true);
      }
    }

    private void drawSide(DrawContext g, int mx, int my, boolean run) {
      TextRenderer tr = this.textRenderer;
      int lx = px + 10, ly = py + 10;
      rFill(g, lx, ly, 16, 16, 0xFFF2F4F8); g.fill(lx + 4, ly + 4, lx + 12, ly + 12, 0xFF0A0C10); g.fill(lx + 6, ly + 6, lx + 10, ly + 10, 0xFFFFFFFF);
      drawTxtSh(g, tr, "SMART ATB", lx + 21, ly + 1, 0xFFFFFFFF, true);
      drawTxt(g, tr, "CLIENT 1.21.11", lx + 21, ly + 10, 0xFF8C94A4, false);

      int bx = px + 8, by = py + 40, bw = sideW - 16, bh = 26;
      boolean hb = in(mx, my, bx, by, bw, bh);
      rFill(g, bx, by, bw, bh, hb ? 0xCC1E222B : 0xB814171E);
      rBorder(g, bx, by, bw, bh, run ? 0xBBFFFFFF : 0x44808896, 0x33606875);
      drawTxt(g, tr, run ? "CHAY" : "DUNG", bx + 7, by + 5, run ? 0xFFFFFFFF : 0xFFA0A8B8, true);
      drawTxt(g, tr, "F10", bx + 7, by + 15, 0xFF6E7685, false);
      drawSwitch(g, bx + bw - 36, by + 5, botAnim, hb);

      int iy = Math.round(tabYAnim);
      rFill(g, px + 8, iy, sideW - 16, 21, 0x26FFFFFF);
      g.fill(px + 8, iy + 4, px + 10, iy + 17, 0xFFFFFFFF);
      List<LogLine> logs = readLogs();
      drawTab(g, Tab.SETTINGS, "Cai Dat", mx, my);
      drawTab(g, Tab.TUNING, "Tinh Chinh", mx, my);
      drawTab(g, Tab.LOGS, logs.isEmpty() ? "Bao Loi" : ("Bao Loi (" + logs.size() + ")"), mx, my);
    }

    private void drawTab(DrawContext g, Tab t, String lbl, int mx, int my) {
      int tx = px + 8, ty = tabY(t), tw = sideW - 16, th = 21;
      boolean act = (tab == t), hov = in(mx, my, tx, ty, tw, th);
      if (!act && hov) rFill(g, tx, ty, tw, th, 0x16FFFFFF);
      drawTxt(g, this.textRenderer, lbl, tx + 9, ty + 6, act ? 0xFFFFFFFF : (hov ? 0xFFD8DEE9 : 0xFF8C94A4), act);
    }

    private void drawHead(DrawContext g) {
      TextRenderer tr = this.textRenderer;
      String hd = switch (tab) { case SETTINGS -> "CAI DAT CHUC NANG"; case TUNING -> "TINH CHINH THONG SO"; case LOGS -> "NHAT KY & BAO LOI"; };
      drawTxtSh(g, tr, hd, cx, py + 10, 0xFFFFFFFF, true);
      String sub = "F8: Menu  |  F9: EasyPlace  |  F10: AutoBuild";
      drawTxt(g, tr, sub, cx + cw - txtW(tr, sub, false), py + 11, 0xFF7D8596, false);
      g.fillGradient(cx, py + 24, cx + cw, py + 25, 0x88FFFFFF, 0x15FFFFFF);
    }

    private void drawSet(DrawContext g, int mx, int my) {
      TextRenderer tr = this.textRenderer;
      for (TCard tc : toggles) {
        boolean hov = in(mx, my, tc.x(), tc.y(), tc.w(), tc.h());
        float a = anims.getOrDefault(tc.k(), tc.g().getAsBoolean() ? 1f : 0f);
        rFill(g, tc.x(), tc.y(), tc.w(), tc.h(), hov ? 0xCC1C2029 : 0xB312151C);
        rBorder(g, tc.x(), tc.y(), tc.w(), tc.h(), lerpCol(hov ? 0x669099AA : 0x33656D7D, 0x99FFFFFF, a * 0.65f), 0x22505664);
        if (a > 0.05f) g.fill(tc.x() + 1, tc.y() + 4, tc.x() + 3, tc.y() + tc.h() - 4, ((int) (a * 235f) << 24) | 0xFFFFFF);
        boolean sd = tc.h() >= 22;
        drawTxt(g, tr, tc.t(), tc.x() + 8, sd ? tc.y() + 3 : tc.y() + (tc.h() - 8) / 2, lerpCol(0xFFC0C7D4, 0xFFFFFFFF, a), true);
        if (sd) drawTxt(g, tr, trim(tr, tc.d(), tc.w() - 78, false), tc.x() + 8, tc.y() + 13, 0xFF7C8494, false);
        String st = a >= 0.5f ? "ON" : "OFF";
        int swX = tc.x() + tc.w() - 38, swY = tc.y() + (tc.h() - 15) / 2;
        drawTxt(g, tr, st, swX - txtW(tr, st, true) - 6, tc.y() + (tc.h() - 8) / 2, lerpCol(0xFF6B7280, 0xFFFFFFFF, a), true);
        drawSwitch(g, swX, swY, a, hov);
      }
    }

    private void drawTun(DrawContext g, int mx, int my) {
      TextRenderer tr = this.textRenderer;
      for (SCard sc : steppers) {
        boolean hov = in(mx, my, sc.x(), sc.y(), sc.w(), sc.h());
        rFill(g, sc.x(), sc.y(), sc.w(), sc.h(), hov ? 0xCC1C2029 : 0xB312151C);
        rBorder(g, sc.x(), sc.y(), sc.w(), sc.h(), hov ? 0x77FFFFFF : 0x38707888, 0x22505664);
        drawTxt(g, tr, sc.t(), sc.x() + 8, sc.y() + 4, 0xFFFFFFFF, true);
        drawTxt(g, tr, trim(tr, sc.d(), sc.w() - 104, false), sc.x() + 8, sc.y() + 14, 0xFF7D8596, false);
        int bx = sc.x() + 8, by = sc.y() + sc.h() - 5, bw = sc.w() - 104, fw = Math.round(bw * MathHelper.clamp(sc.r(), 0f, 1f));
        g.fill(bx, by, bx + bw, by + 2, 0x553A404D);
        if (fw > 0) g.fillGradient(bx, by, bx + fw, by + 2, 0xFFFFFFFF, 0xFF9EA6B8);
        String v = sc.v().get();
        drawTxt(g, tr, v, sc.x() + sc.w() - 48 - txtW(tr, v, true) / 2, sc.y() + (sc.h() - 8) / 2, 0xFFFFFFFF, true);
      }
    }

    private void drawLog(DrawContext g) {
      TextRenderer tr = this.textRenderer;
      List<LogLine> logs = readLogs();
      int sy = py + 32, sh = 17;
      rFill(g, cx, sy, cw, sh, 0xBF141820); rBorder(g, cx, sy, cw, sh, 0x55FFFFFF, 0x22606875);
      String sum = "Tong log: " + logs.size() + "  |  Y=" + (engine != null ? engine.getPlanner().getCurrentY() : 0)
        + "  |  " + (engine != null ? trim(tr, engine.getStatus(), cw - 118, false) : "");
      drawTxt(g, tr, sum, cx + 7, sy + 5, 0xFFE5E9F0, false);

      int by = sy + 21, bh = ph - (by - py) - 32;
      rFill(g, cx, by, cw, bh, 0xCC0A0C10); rBorder(g, cx, by, cw, bh, 0x448890A0, 0x22404652);
      g.enableScissor(cx + 2, by + 2, cx + cw - 2, by + bh - 2);
      if (logs.isEmpty()) {
        String em = "Khong co loi nao - He thong dang chay em!";
        drawTxt(g, tr, em, cx + (cw - txtW(tr, em, false)) / 2, by + bh / 2 - 4, 0xFF8C94A4, false);
      } else {
        int lh = 13, maxV = Math.max(1, (bh - 8) / lh);
        scroll = Math.min(scroll, Math.max(0, logs.size() - maxV));
        int ly = by + 5;
        for (int i = scroll; i < Math.min(logs.size(), scroll + maxV + 1); i++) {
          LogLine l = logs.get(logs.size() - 1 - i);
          boolean err = "ERROR".equals(l.lv()), wrn = "WARN".equals(l.lv());
          g.fill(cx + 6, ly + 1, cx + 8, ly + 10, err ? 0xFFFFFFFF : (wrn ? 0xFFB8C0CC : 0xFF5A6270));
          drawTxt(g, tr, trim(tr, l.tx(), cw - 18, false), cx + 12, ly + 2, err ? 0xFFFFFFFF : (wrn ? 0xFFD4DBE6 : 0xFF9AA3B2), err);
          ly += lh;
        }
      }
      g.disableScissor();
    }

    private void drawPills(DrawContext g, int mx, int my) {
      TextRenderer tr = this.textRenderer;
      for (PBtn b : pills) {
        boolean hov = in(mx, my, b.x(), b.y(), b.w(), b.h());
        int fill = b.pri() ? (hov ? 0xFFFFFFFF : 0xFFE5E9F0) : (hov ? 0xCC282D38 : 0xB8181B23);
        int bdr = b.pri() ? 0xFFFFFFFF : (hov ? 0x99FFFFFF : 0x44808896);
        int tc = b.pri() ? 0xFF0A0C10 : (hov ? 0xFFFFFFFF : 0xFFD0D6E2);
        rFill(g, b.x(), b.y(), b.w(), b.h(), fill); rBorder(g, b.x(), b.y(), b.w(), b.h(), bdr, bdr);
        drawTxt(g, tr, b.l(), b.x() + (b.w() - txtW(tr, b.l(), b.pri())) / 2, b.y() + (b.h() - 8) / 2, tc, b.pri());
      }
    }
  }
}
