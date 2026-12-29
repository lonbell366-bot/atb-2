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

  // 1. FONT CLIENT THANH MANH (minecraft:uniform) + CACHE ZERO-GC
  private static final Style FNT = resolveFont(), BLD = FNT.withBold(true);
  private static final Map<String, MutableText> TXT_C = new HashMap<>(96), BLD_C = new HashMap<>(96);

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
    for (Class<?> sub : cls.getDeclaredClasses())
      try { var c = sub.getConstructor(Identifier.class); c.setAccessible(true); return c.newInstance(id); } catch (Throwable ignored) {}
    return null;
  }

  public static MutableText font(String s) {
    String k = s == null ? "" : s;
    if (TXT_C.size() > 240) TXT_C.clear();
    return TXT_C.computeIfAbsent(k, v -> Text.literal(v).setStyle(FNT));
  }

  public static MutableText fontBold(String s) {
    String k = s == null ? "" : s;
    if (BLD_C.size() > 240) BLD_C.clear();
    return BLD_C.computeIfAbsent(k, v -> Text.literal(v).setStyle(BLD));
  }

  public static void drawTxt(DrawContext g, TextRenderer tr, String s, int x, int y, int col, boolean b) {
    g.drawText(tr, b ? fontBold(s) : font(s), x, y, col, false);
  }

  public static void drawTxtSh(DrawContext g, TextRenderer tr, String s, int x, int y, int col, boolean b) {
    MutableText t = b ? fontBold(s) : font(s);
    g.drawText(tr, t, x + 1, y + 1, 0x80000000, false); g.drawText(tr, t, x, y, col, false);
  }

  public static int txtW(TextRenderer tr, String s, boolean b) { return tr.getWidth(b ? fontBold(s) : font(s)); }

  private static String trim(TextRenderer tr, String s, int maxW, boolean b) {
    if (s == null) return "";
    if (txtW(tr, s, b) <= maxW) return s;
    int ew = txtW(tr, "...", b), e = s.length();
    while (e > 0 && txtW(tr, s.substring(0, e), b) + ew > maxW) e--;
    return s.substring(0, Math.max(0, e)) + "...";
  }

  // 2. KINH MO DEN-TRANG + NUOC 3D CHAN THAT + GIOT BAN VAT LY (ZERO ALLOC)
  private static int lerp(int c1, int c2, float t) {
    t = MathHelper.clamp(t, 0f, 1f);
    int a = Math.round(((c1 >>> 24) & 0xFF) + (((c2 >>> 24) & 0xFF) - ((c1 >>> 24) & 0xFF)) * t);
    int r = Math.round(((c1 >>> 16) & 0xFF) + (((c2 >>> 16) & 0xFF) - ((c1 >>> 16) & 0xFF)) * t);
    int g = Math.round(((c1 >>> 8) & 0xFF) + (((c2 >>> 8) & 0xFF) - ((c1 >>> 8) & 0xFF)) * t);
    int b = Math.round((c1 & 0xFF) + ((c2 & 0xFF) - (c1 & 0xFF)) * t);
    return (a << 24) | (r << 16) | (g << 8) | b;
  }

  private static void rFill(DrawContext g, int x, int y, int w, int h, int c) {
    if (w < 4 || h < 4) { g.fill(x, y, x + w, y + h, c); return; }
    g.fill(x + 1, y, x + w - 1, y + 1, c); g.fill(x, y + 1, x + w, y + h - 1, c); g.fill(x + 1, y + h - 1, x + w - 1, y + h, c);
  }

  private static void rGrad(DrawContext g, int x, int y, int w, int h, int c1, int c2) {
    if (w < 4 || h < 4) { g.fillGradient(x, y, x + w, y + h, c1, c2); return; }
    g.fill(x + 1, y, x + w - 1, y + 1, c1); g.fillGradient(x, y + 1, x + w, y + h - 1, c1, c2); g.fill(x + 1, y + h - 1, x + w - 1, y + h, c2);
  }

  private static void rBdr(DrawContext g, int x, int y, int w, int h, int c1, int c2) {
    g.fill(x + 1, y, x + w - 1, y + 1, c1); g.fill(x + 1, y + h - 1, x + w - 1, y + h, c2);
    g.fillGradient(x, y + 1, x + 1, y + h - 1, c1, c2); g.fillGradient(x + w - 1, y + 1, x + w, y + h - 1, c1, c2);
  }

  private static void glass(DrawContext g, int x, int y, int w, int h, int c1, int c2, int b1, int b2) {
    rFill(g, x - 3, y - 1, w + 8, h + 7, 0x16000000); rFill(g, x - 2, y, w + 6, h + 5, 0x26000000);
    rFill(g, x - 1, y + 1, w + 3, h + 3, 0x3A000000); rFill(g, x + 1, y + 2, w + 1, h + 1, 0x55000000);
    rGrad(g, x, y, w, h, c1, c2); rBdr(g, x, y, w, h, b1, b2);
    g.fillGradient(x + 2, y + 1, x + w - 2, y + 2, 0xB8FFFFFF, 0x18FFFFFF);
    g.fill(x + 2, y + h - 2, x + w - 2, y + h - 1, 0x18FFFFFF);
  }

  private static float wY(float lx, float t, float base, float amp, float fr, float spd, float rx, float ra, float rt) {
    float ph = lx * fr + t * spd;
    float h = MathHelper.sin(ph) * amp + MathHelper.sin(ph * 1.93f - t * spd * 0.72f + 1.1f) * (amp * 0.34f) + MathHelper.cos(lx * fr * 0.47f - t * 0.85f) * (amp * 0.28f);
    if (ra > 0.05f) { float d = Math.abs(lx - rx); h += MathHelper.sin(d * 0.24f - rt * 13.5f) * ra * (float) Math.exp(-d * 0.020f - rt * 1.85f); }
    return base + h;
  }

  private static void water3D(DrawContext g, int x, int y, int w, int h, float t, boolean sm, float rx, float ra, float rt) {
    g.enableScissor(x, y, x + w, y + h);
    int shW = Math.max(32, w / 3), shX = x - shW + (int) ((t * 22f) % (w + shW * 2));
    g.fillGradient(shX, y, shX + shW, y + h / 2, 0x0EFFFFFF, 0x00FFFFFF);
    for (int i = 0; i < (sm ? 4 : 10); i++) {
      float sd = i * 53.7f;
      int dx = x + 6 + (int) (Math.abs(MathHelper.sin(sd + t * 0.14f)) * Math.max(8, w - 12));
      int dy = y + 6 + (int) (Math.abs(MathHelper.cos(sd * 1.3f - t * 0.11f)) * Math.max(8, h * 0.52f));
      int al = Math.round((0.35f + 0.65f * Math.abs(MathHelper.sin(t * 1.2f + i))) * (sm ? 38f : 56f));
      if (al > 8) g.fill(dx, dy, dx + 1, dy + 1, (al << 24) | 0xFFFFFF);
    }
    int st = sm ? 3 : 2;
    float bF = y + h * (sm ? 0.74f : 0.69f), bM = y + h * (sm ? 0.82f : 0.77f), bN = y + h * (sm ? 0.89f : 0.85f);
    float aF = sm ? 1.9f : 6.4f, aM = sm ? 1.6f : 5.4f, aN = sm ? 1.3f : 4.3f;
    for (int sx = x; sx < x + w; sx += st) {
      int ex = Math.min(x + w, sx + st), wy = Math.round(wY(sx - x, t, bF, aF, 0.022f, 0.92f, rx, ra * 0.35f, rt));
      if (wy < y + h) { g.fillGradient(sx, wy, ex, y + h, 0x22CBD5E1, 0x0807090D); g.fill(sx, wy, ex, wy + 1, 0x38E2E8F0); }
    }
    int rays = sm ? 4 : 9;
    for (int i = 0; i < rays; i++) {
      int rrx = x + Math.round((i + 0.5f) * (w / (float) rays) + MathHelper.sin(t * 0.72f + i * 1.9f) * (sm ? 7f : 22f));
      int al = Math.round((0.45f + 0.55f * MathHelper.sin(t * 1.55f + i * 2.3f)) * (sm ? 20f : 32f));
      if (al > 4) g.fillGradient(rrx, Math.round(bF) - 2, rrx + (sm ? 7 : 16), y + h, (al << 24) | 0xFFFFFF, 0x00FFFFFF);
    }
    for (int sx = x; sx < x + w; sx += st) {
      int ex = Math.min(x + w, sx + st); float lx = sx - x;
      float w0 = wY(lx, t, bM, aM, 0.031f, -1.55f, rx, ra * 0.65f, rt), w1 = wY(lx + st, t, bM, aM, 0.031f, -1.55f, rx, ra * 0.65f, rt);
      int wy = Math.round(w0);
      if (wy < y + h) { g.fillGradient(sx, wy + 1, ex, y + h, 0x2AE2E8F2, 0x16090B10); g.fill(sx, wy, ex, wy + 1, (Math.round(42f + MathHelper.clamp(0.46f - (w1 - w0) * 0.40f, 0.14f, 1f) * 76f) << 24) | 0xF5F8FC); }
    }
    for (int sx = x; sx < x + w; sx += st) {
      int ex = Math.min(x + w, sx + st); float lx = sx - x;
      float w0 = wY(lx, t, bN, aN, 0.041f, 2.25f, rx, ra, rt), w1 = wY(lx + st, t, bN, aN, 0.041f, 2.25f, rx, ra, rt);
      int wy = Math.round(w0);
      if (wy < y + h) {
        float sp = MathHelper.clamp(0.50f - (w1 - w0) * 0.58f, 0.12f, 1f);
        if (wy > y) g.fill(sx, wy - 1, ex, wy, (Math.round(sp * 54f) << 24) | 0xFFFFFF);
        g.fill(sx, wy, ex, wy + 1, (Math.round(78f + sp * 165f) << 24) | 0xFFFFFF);
        int sB = Math.min(y + h, wy + (sm ? 3 : 6));
        g.fillGradient(sx, wy + 1, ex, sB, (Math.round(32f + sp * 62f) << 24) | 0xEDF2FA, 0x1C647082);
        if (sB < y + h) g.fillGradient(sx, sB, ex, y + h, 0x2494A3B8, 0x3C05070B);
        if (!sm && sp > 0.84f && (((sx + (int) (t * 28f)) & 15) == 0)) g.fill(sx, wy - 1, sx + 2, wy, 0xCCFFFFFF);
      }
    }
    for (int i = 0; i < (sm ? 5 : 15); i++) {
      float sd = i * 41.37f, cyc = (t * (0.22f + (i % 5) * 0.07f) + (sd % 1f)) % 1f;
      float lx = 8f + Math.abs(MathHelper.sin(sd)) * Math.max(8, w - 16) + MathHelper.sin(t * 2.2f + i) * 3.5f;
      int sy = Math.round(wY(lx, t, bN, aN, 0.041f, 2.25f, rx, ra, rt)), bx = x + Math.round(lx);
      if (cyc < 0.86f) {
        float r = cyc / 0.86f; int by = (y + h - 2) - Math.round(r * Math.max(4, (y + h) - sy - 2)), al = Math.round(MathHelper.sin(r * (float) Math.PI) * (sm ? 115f : 165f));
        if (by > sy + 1 && al > 12) { int sz = (i % 3 == 0 && !sm) ? 3 : 2; g.fill(bx, by, bx + sz, by + sz, ((al / 3) << 24) | 0xCBD5E1); g.fill(bx, by, bx + 1, by + 1, (al << 24) | 0xFFFFFF); }
      } else {
        float p = (cyc - 0.86f) / 0.14f; int rw = Math.round(2f + p * (sm ? 5f : 10f)), al = Math.round((1f - p) * 155f);
        if (al > 10) g.fill(bx - rw / 2, sy, bx + rw / 2, sy + 1, (al << 24) | 0xFFFFFF);
      }
    }
    g.disableScissor();
  }

  private static void drawSw(DrawContext g, int x, int y, float a, float hv, float br) {
    int w = 34, h = 16;
    if (br > 0.02f) { int ex = Math.round((1f - br) * 8f), ba = Math.round(br * 105f); rBdr(g, x - ex, y - ex / 2, w + ex * 2, h + ex, (ba << 24) | 0xFFFFFF, (ba << 24) | 0xFFFFFF); }
    int t1 = lerp(lerp(0xFF191C23, 0xFF2C313D, hv), lerp(0xFFEAEEF5, 0xFFFFFFFF, hv), a);
    int t2 = lerp(lerp(0xFF101319, 0xFF1E222B, hv), 0xFFD4DBE6, a);
    int bd = lerp(lerp(0xFF3E4452, 0xFF8892A6, hv), 0xFFFFFFFF, a);
    if (a > 0.12f) rFill(g, x - 1, y - 1, w + 2, h + 2, (Math.round(a * 58f) << 24) | 0xFFFFFF);
    rGrad(g, x, y, w, h, t1, t2); rBdr(g, x, y, w, h, bd, lerp(0xFF252A34, 0xFFCFD6E2, a));
    float ez = a * a * (3f - 2f * a); int ks = 12, kx = x + 2 + Math.round(ez * (w - ks - 4)), ky = y + 2;
    rFill(g, kx + 1, ky + 1, ks, ks, 0x4A000000);
    rGrad(g, kx, ky, ks, ks, lerp(0xFFC2CAD8, 0xFF1D212A, a), lerp(0xFF7D8596, 0xFF06080B, a));
    g.fill(kx + 2, ky + 2, kx + 6, ky + 3, lerp(0xFFFFFFFF, 0x99FFFFFF, a));
    g.fill(kx + 4, ky + 5, kx + 8, ky + 7, lerp(0xFFEAEEF5, 0xFFFFFFFF, a));
  }

  // 3. HUD TIEN TRINH (CACHE 250MS -> TREO HANG GIO KHONG LAG!)
  private static float hudPct = 0f, hudRun = 0f;
  private static long hudMs = 0L, hudCacheMs = 0L;
  private static String cSchem = "Chua load", cLayer = "Tang Y: --", cPct = "0.0%", cInfo = "Xo: 0 | Bo: 0 | EP+", cStatus = "";
  private static double cRawPct = 0.0;

  public static void renderHud(DrawContext g, BuildEngine engine) {
    MinecraftClient mc = MinecraftClient.getInstance();
    if (g == null || mc == null || mc.player == null || mc.world == null || engine == null || mc.options.hudHidden) return;
    long now = System.currentTimeMillis();
    float dt = (hudMs == 0L) ? 0.016f : MathHelper.clamp((now - hudMs) / 1000f, 0.001f, 0.1f);
    hudMs = now;
    float t = (now % 600_000L) / 1000f;
    TextRenderer tr = mc.textRenderer; LayerPlanner pl = engine.getPlanner(); boolean run = engine.isRunning();
    int x = 8, y = 8, w = 194, h = 76;

    if (now - hudCacheMs >= 250L) {
      hudCacheMs = now;
      cRawPct = pl.isLoaded() ? pl.getProgressPercent(mc.world) : 0.0;
      cSchem = trim(tr, pl.isLoaded() ? pl.getLoadedName() : "Chua load", 80, false);
      cLayer = pl.isLoaded() ? ("Tang Y: " + pl.getCurrentY() + "/" + pl.getMaxY()) : "Tang Y: --";
      cPct = String.format(Locale.US, "%.1f%%", cRawPct);
      cInfo = "Xo: " + InvHelper.countItem(mc.player.getInventory(), Items.WATER_BUCKET) + "  |  Bo: " + InvHelper.countItem(mc.player.getInventory(), Items.COOKED_BEEF) + "  |  " + (Config.get().easyPlaceEnabled ? "EP+" : "EP-");
      cStatus = trim(tr, engine.getStatus(), w - 20, false);
    }

    hudPct += ((float) MathHelper.clamp(cRawPct / 100.0, 0.0, 1.0) - hudPct) * Math.min(1f, dt * 8f);
    hudRun += ((run ? 1f : 0f) - hudRun) * Math.min(1f, dt * 10f);

    glass(g, x, y, w, h, 0xEC07090D, 0xF212161F, 0xD2FFFFFF, 0x5A757D8C);
    water3D(g, x + 1, y + 1, w - 2, h - 2, t, true, 0f, 0f, 10f);
    rFill(g, x + 5, y + 4, w - 10, 56, 0x6606080C);
    g.fill(x + 1, y + 7, x + 3, y + h - 7, lerp(0xFF525866, 0xFFFFFFFF, hudRun));
    int pls = Math.round((0.52f + 0.48f * MathHelper.sin(t * 5.0f)) * 255f);
    g.fill(x + 9, y + 9, x + 13, y + 13, run ? ((pls << 24) | 0xFFFFFF) : 0xFF6B7280);
    drawTxtSh(g, tr, "SMART ATB", x + 17, y + 7, 0xFFFFFFFF, true);

    String bd = run ? "ON" : "OFF"; int bw = txtW(tr, bd, true) + 8, bx = x + 78;
    rFill(g, bx, y + 6, bw, 11, lerp(0xFF232730, 0xFFF5F7FA, hudRun));
    drawTxt(g, tr, bd, bx + 4, y + 7, lerp(0xFF9CA3AF, 0xFF080A0E, hudRun), true);
    drawTxt(g, tr, cSchem, bx + bw + 6, y + 7, 0xFFC8D0DC, false);
    g.fillGradient(x + 8, y + 21, x + w - 8, y + 22, 0x6EFFFFFF, 0x0CFFFFFF);
    drawTxtSh(g, tr, cLayer, x + 9, y + 25, 0xFFECF0F6, false);
    drawTxtSh(g, tr, cPct, x + w - 9 - txtW(tr, cPct, true), y + 25, 0xFFFFFFFF, true);

    int barX = x + 9, barY = y + 36, barW = w - 18, barH = 6, fw = Math.round(barW * hudPct);
    rFill(g, barX, barY, barW, barH, 0xD8141820); rBdr(g, barX, barY, barW, barH, 0x48FFFFFF, 0x22555E6E);
    if (fw > 2) {
      rGrad(g, barX + 1, barY + 1, Math.max(1, fw - 2), barH - 2, 0xFFFFFFFF, 0xFFAAB4C4);
      int wp = barX + 1 + (int) ((t * 54f) % Math.max(8, fw)), we = Math.min(barX + fw - 1, wp + 20);
      if (we > wp) g.fill(wp, barY + 1, we, barY + 3, 0xAAFFFFFF);
      g.fill(barX + fw - 2, barY + 1, barX + fw, barY + barH - 1, 0xFFFFFFFF);
    }
    drawTxtSh(g, tr, cInfo, x + 9, y + 46, 0xFFDCE2EC, false);
    drawTxtSh(g, tr, cStatus, x + 9, y + 58, 0xFFB8C2D2, false);
  }

  private static void saveCfg() {
    Config cfg = Config.get();
    try { Method m = Config.class.getMethod("save"); m.invoke((m.getModifiers() & Modifier.STATIC) != 0 ? null : cfg); return; } catch (Throwable ignored) {}
    try { AtbCore.class.getMethod("saveConfig").invoke(null); } catch (Throwable ignored) {}
  }

  private record LogLine(String lv, String tx) {}
  private static List<LogLine> cachedLogs = List.of();
  private static long cachedLogsMs = 0L;

  private static List<LogLine> readLogsCached() {
    long now = System.currentTimeMillis();
    if (now - cachedLogsMs < 400L) return cachedLogs;
    cachedLogsMs = now; cachedLogs = readLogsRaw();
    return cachedLogs;
  }

  private static List<LogLine> readLogsRaw() {
    List<LogLine> out = new ArrayList<>();
    try {
      for (String n : new String[]{"getEntries", "getLogs", "getRecentLogs", "snapshot", "entries"})
        try { if (AtbDiagnostics.class.getMethod(n).invoke(null) instanceof Collection<?> c) { extractLogs(c, out); if (!out.isEmpty()) return out; } } catch (Throwable ignored) {}
      for (Field f : AtbDiagnostics.class.getDeclaredFields())
        if (Collection.class.isAssignableFrom(f.getType())) { f.setAccessible(true); if (f.get(null) instanceof Collection<?> c) { extractLogs(c, out); if (!out.isEmpty()) return out; } }
    } catch (Throwable ignored) {}
    return out;
  }

  private static void extractLogs(Collection<?> col, List<LogLine> out) {
    for (Object it : col) {
      if (it == null) continue;
      String raw = fmtLog(it), up = raw.toUpperCase(Locale.ROOT);
      out.add(new LogLine((up.contains("ERROR") || up.contains("SERVER_CHAN") || up.contains("GHOST") || up.contains("TREO") || up.contains("KET")) ? "ERROR"
        : ((up.contains("WARN") || up.contains("SAI_") || up.contains("KHONG_")) ? "WARN" : "INFO"), raw));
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
    cachedLogs = List.of(); cachedLogsMs = 0L;
    for (String n : new String[]{"clear", "clearLogs", "reset"}) try { AtbDiagnostics.class.getMethod(n).invoke(null); return; } catch (Throwable ignored) {}
    try { for (Field f : AtbDiagnostics.class.getDeclaredFields()) if (Collection.class.isAssignableFrom(f.getType())) { f.setAccessible(true); if (f.get(null) instanceof Collection<?> c) c.clear(); } } catch (Throwable ignored) {}
  }

  private static String report(BuildEngine eng) {
    StringBuilder sb = new StringBuilder("=== SMART ATB REPORT ===\n");
    if (eng != null) sb.append("Status: ").append(eng.getStatus()).append("\nY: ").append(eng.getPlanner().getCurrentY()).append("\n");
    for (LogLine l : readLogsRaw()) sb.append("[").append(l.lv()).append("] ").append(l.tx()).append("\n");
    return sb.toString();
  }

  // 4. MAN HINH F8 KIEU CLIENT CAO CAP (Kinh Den-Trang + Nuoc 3D + Giot ban + Hover Muot)
  public static final class ClientConfigScreen extends Screen {
    private enum Tab { SETTINGS, TUNING, LOGS }
    private record TCard(String k, String t, String d, int x, int y, int w, int h, BooleanSupplier g) {}
    private record SCard(String t, String d, Supplier<String> v, float r, int x, int y, int w, int h) {}
    private record PBtn(String l, int x, int y, int w, int h, boolean pri) {}

    private final Screen parent;
    private final BuildEngine engine;
    private final Map<String, Float> anims = new HashMap<>(), bursts = new HashMap<>(), hovA = new HashMap<>();
    private final List<TCard> toggles = new ArrayList<>();
    private final List<SCard> steppers = new ArrayList<>();
    private final List<PBtn> pills = new ArrayList<>();
    private final float[] dpX = new float[16], dpY = new float[16], dpVx = new float[16], dpVy = new float[16], dpL = new float[16];
    private int dpN = 0, scroll = 0, px, py, pw, ph, sideW, cx, cw, lastMx = -999;
    private Tab tab = Tab.SETTINGS;
    private float tabYAnim = 0f, openAnim = 0f, botAnim = 0f, botHov = 0f, botBurst = 0f, ripX = 0f, ripAmp = 0f, ripAge = 10f;
    private long lastMs = 0L, toastUntil = 0L;
    private String toast = "";

    public ClientConfigScreen(BuildEngine engine) { this(null, engine); }
    public ClientConfigScreen(Screen parent, BuildEngine engine) { super(fontBold("SMART ATB CLIENT")); this.parent = parent; this.engine = engine; }
    @Override public boolean shouldPause() { return false; }
    @Override public void close() { saveCfg(); if (this.client != null) this.client.setScreen(this.parent); }
    private void toast(String s) { toast = s; toastUntil = System.currentTimeMillis() + 1800L; }
    private int tabY(Tab t) { return py + 76 + t.ordinal() * 25; }
    private static boolean in(int mx, int my, int x, int y, int w, int h) { return mx >= x && mx < x + w && my >= y && my < y + h; }

    private void splash(float lx, float pwr, boolean drops) {
      ripX = lx; ripAmp = pwr; ripAge = 0f;
      if (!drops) return;
      float sy = py + ph * 0.84f;
      for (int i = 0; i < 5; i++) {
        int id = dpN++ & 15;
        dpX[id] = px + lx + (i - 2) * 3f; dpY[id] = sy;
        dpVx[id] = (i - 2) * 18f + MathHelper.sin(id * 7.3f) * 10f; dpVy[id] = -(45f + (i % 3) * 18f); dpL[id] = 1f;
      }
    }

    @Override
    protected void init() {
      this.clearChildren(); toggles.clear(); steppers.clear(); pills.clear();
      pw = Math.min(460, this.width - 16); ph = Math.min(282, this.height - 14);
      px = (this.width - pw) / 2; py = (this.height - ph) / 2;
      sideW = Math.max(108, Math.min(122, pw / 4)); cx = px + sideW + 10; cw = pw - sideW - 20;
      if (tabYAnim == 0f) tabYAnim = tabY(tab);
      hit(px + 8, py + 40, sideW - 16, 26, () -> { if (engine != null && this.client != null) { engine.setRunning(!engine.isRunning(), this.client); botBurst = 1f; splash(sideW * 0.5f, 8f, true); toast(engine.isRunning() ? "Da BAT SmartATB" : "Da TAM DUNG SmartATB"); } });
      for (Tab t : Tab.values()) hit(px + 8, tabY(t), sideW - 16, 21, () -> { if (tab != t) { tab = t; splash(pw * 0.45f, 6.2f, true); this.init(); } });
      pill("Quet Schem", px + 8, py + ph - 46, sideW - 16, 17, false, () -> { if (engine != null && this.client != null) { splash(sideW * 0.5f, 6.8f, true); toast(engine.syncFromLitematicaNow(this.client) ? "Da quet lai toan bo Schematic!" : "Chua bat Schematic!"); } });
      pill("Dong (ESC)", px + 8, py + ph - 24, sideW - 16, 17, true, this::close);
      switch (tab) { case SETTINGS -> initSet(); case TUNING -> initTun(); case LOGS -> initLog(); }
    }

    private void hit(int x, int y, int w, int h, Runnable r) { this.addSelectableChild(ButtonWidget.builder(Text.empty(), b -> r.run()).dimensions(x, y, w, h).build()); }
    private void pill(String l, int x, int y, int w, int h, boolean p, Runnable r) { pills.add(new PBtn(l, x, y, w, h, p)); hit(x, y, w, h, r); }
    private void tog(String k, String t, String d, int y, int h, BooleanSupplier g, Consumer<Boolean> s) {
      toggles.add(new TCard(k, t, d, cx, y, cw, h, g)); anims.putIfAbsent(k, g.getAsBoolean() ? 1f : 0f);
      hit(cx, y, cw, h, () -> { s.accept(!g.getAsBoolean()); bursts.put(k, 1f); splash((cx - px) + cw - 22f, 7.6f, true); saveCfg(); });
    }
    private void stp(String t, String d, Supplier<String> v, float r, int y, int h, Runnable dec, Runnable inc) {
      steppers.add(new SCard(t, d, v, r, cx, y, cw, h));
      int bw = 20, bh = Math.min(18, h - 10), by = y + (h - bh) / 2, pX = cx + cw - bw - 6;
      pill("-", pX - bw - 44, by, bw, bh, false, () -> { dec.run(); splash(pX - px - 40f, 5.2f, true); saveCfg(); this.init(); });
      pill("+", pX, by, bw, bh, true, () -> { inc.run(); splash(pX - px, 5.2f, true); saveCfg(); this.init(); });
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
      float ez = 1f - (1f - openAnim) * (1f - openAnim) * (1f - openAnim);
      int off = Math.round((1f - ez) * 10f);

      tabYAnim += (tabY(tab) - tabYAnim) * Math.min(1f, dt * 16f);
      boolean run = engine != null && engine.isRunning();
      botAnim += ((run ? 1f : 0f) - botAnim) * Math.min(1f, dt * 14f);
      botBurst = Math.max(0f, botBurst - dt * 3.2f);
      botHov += ((in(mx, my, px + 8, py + 40, sideW - 16, 26) ? 1f : 0f) - botHov) * Math.min(1f, dt * 14f);

      if (in(mx, my, px, py, pw, ph) && Math.abs(mx - lastMx) > 10 && my > py + ph * 0.52f) { splash(mx - px, 4f, false); lastMx = mx; }
      if (ripAmp > 0.02f) { ripAge += dt; ripAmp = Math.max(0f, ripAmp - dt * 2.1f); }
      for (TCard tc : toggles) {
        float cur = anims.getOrDefault(tc.k(), tc.g().getAsBoolean() ? 1f : 0f), trg = tc.g().getAsBoolean() ? 1f : 0f;
        cur += (trg - cur) * Math.min(1f, dt * 14f); anims.put(tc.k(), Math.abs(trg - cur) < 0.004f ? trg : cur);
        float hv = hovA.getOrDefault(tc.k(), 0f); hovA.put(tc.k(), hv + ((in(mx, my, tc.x(), tc.y(), tc.w(), tc.h()) ? 1f : 0f) - hv) * Math.min(1f, dt * 14f));
        float b = bursts.getOrDefault(tc.k(), 0f); if (b > 0f) bursts.put(tc.k(), Math.max(0f, b - dt * 3.2f));
      }

      int bgA = Math.round(ez * 176f), oy = py + off;
      g.fillGradient(0, 0, this.width, this.height, (bgA << 24) | 0x030406, (Math.min(220, bgA + 22) << 24) | 0x080A10);
      glass(g, px, oy, pw, ph, 0xF507090D, 0xF8131721, 0xE0FFFFFF, 0x6A757D8C);
      water3D(g, px + 1, oy + 1, pw - 2, ph - 2, t, false, ripX, ripAmp, ripAge);
      drawDrops(g, dt, oy);
      rGrad(g, px + 1, oy + 1, sideW - 1, ph - 2, 0xD605070A, 0xCC0D1017);
      g.fillGradient(px + sideW, oy + 6, px + sideW + 1, oy + ph - 6, 0x88FFFFFF, 0x18FFFFFF);

      drawSide(g, mx, my, run, off);
      drawHead(g, off);
      switch (tab) { case SETTINGS -> drawSet(g, off); case TUNING -> drawTun(g, mx, my, off); case LOGS -> drawLog(g, off); }
      drawPills(g, mx, my, off);

      if (now < toastUntil && !toast.isEmpty()) {
        int tw = txtW(this.textRenderer, toast, true) + 20, tx = px + (pw - tw) / 2, ty = Math.max(4, oy - 20);
        rFill(g, tx + 1, ty + 2, tw, 15, 0x55000000); rFill(g, tx, ty, tw, 15, 0xF6FFFFFF);
        drawTxt(g, this.textRenderer, toast, tx + 10, ty + 4, 0xFF07090D, true);
      }
    }

    private void drawDrops(DrawContext g, float dt, int oy) {
      g.enableScissor(px + 1, oy + 1, px + pw - 1, oy + ph - 1);
      for (int i = 0; i < 16; i++) {
        if (dpL[i] <= 0f) continue;
        dpVy[i] += 190f * dt; dpX[i] += dpVx[i] * dt; dpY[i] += dpVy[i] * dt; dpL[i] -= dt * 1.45f;
        if (dpL[i] > 0.05f) { int dx = Math.round(dpX[i]), dy = Math.round(dpY[i]); g.fill(dx, dy, dx + 2, dy + 2, (Math.round(dpL[i] * 210f) << 24) | 0xFFFFFF); }
      }
      g.disableScissor();
    }

    private void drawSide(DrawContext g, int mx, int my, boolean run, int off) {
      TextRenderer tr = this.textRenderer; int lx = px + 10, ly = py + 10 + off;
      rFill(g, lx, ly, 16, 16, 0xFFF5F7FA); g.fill(lx + 4, ly + 4, lx + 12, ly + 12, 0xFF07090D); g.fill(lx + 6, ly + 6, lx + 10, ly + 10, 0xFFFFFFFF);
      drawTxtSh(g, tr, "SMART ATB", lx + 21, ly + 1, 0xFFFFFFFF, true);
      drawTxt(g, tr, "CLIENT 1.21.11", lx + 21, ly + 10, 0xFF8E97A8, false);
      int bx = px + 8, by = py + 40 + off, bw = sideW - 16, bh = 26;
      rFill(g, bx, by, bw, bh, lerp(0xBC10131A, 0xD41D222C, botHov));
      rBdr(g, bx, by, bw, bh, lerp(0x48808896, 0xD8FFFFFF, Math.max(botAnim, botHov * 0.6f)), 0x33606875);
      drawTxt(g, tr, run ? "CHAY" : "DUNG", bx + 7, by + 5, run ? 0xFFFFFFFF : 0xFFA0A8B8, true);
      drawTxt(g, tr, "F10", bx + 7, by + 15, 0xFF6E7685, false);
      drawSw(g, bx + bw - 38, by + 5, botAnim, botHov, botBurst);
      int iy = Math.round(tabYAnim) + off;
      rGrad(g, px + 8, iy, sideW - 16, 21, 0x30FFFFFF, 0x16FFFFFF);
      g.fill(px + 8, iy + 3, px + 10, iy + 18, 0xFFFFFFFF);
      List<LogLine> logs = readLogsCached();
      drawTab(g, Tab.SETTINGS, "Cai Dat", mx, my, off);
      drawTab(g, Tab.TUNING, "Tinh Chinh", mx, my, off);
      drawTab(g, Tab.LOGS, logs.isEmpty() ? "Bao Loi" : ("Bao Loi (" + logs.size() + ")"), mx, my, off);
    }

    private void drawTab(DrawContext g, Tab t, String lbl, int mx, int my, int off) {
      int tx = px + 8, ty = tabY(t) + off, tw = sideW - 16, th = 21;
      boolean act = (tab == t), hov = in(mx, my, tx, tabY(t), tw, th);
      if (!act && hov) rFill(g, tx, ty, tw, th, 0x1AFFFFFF);
      drawTxt(g, this.textRenderer, lbl, tx + 9, ty + 6, act ? 0xFFFFFFFF : (hov ? 0xFFE2E8F0 : 0xFF8C94A4), act);
    }

    private void drawHead(DrawContext g, int off) {
      TextRenderer tr = this.textRenderer;
      String hd = switch (tab) { case SETTINGS -> "CAI DAT CHUC NANG"; case TUNING -> "TINH CHINH THONG SO"; case LOGS -> "NHAT KY & BAO LOI"; };
      drawTxtSh(g, tr, hd, cx, py + 10 + off, 0xFFFFFFFF, true);
      String sub = "F8: Menu  |  F9: EasyPlace  |  F10: AutoBuild";
      drawTxt(g, tr, sub, cx + cw - txtW(tr, sub, false), py + 11 + off, 0xFF8892A4, false);
      g.fillGradient(cx, py + 24 + off, cx + cw, py + 25 + off, 0xAAFFFFFF, 0x14FFFFFF);
    }

    private void drawSet(DrawContext g, int off) {
      TextRenderer tr = this.textRenderer;
      for (TCard tc : toggles) {
        int ty = tc.y() + off;
        float a = anims.getOrDefault(tc.k(), tc.g().getAsBoolean() ? 1f : 0f), hv = hovA.getOrDefault(tc.k(), 0f), br = bursts.getOrDefault(tc.k(), 0f);
        rFill(g, tc.x(), ty, tc.w(), tc.h(), lerp(0xB00C0F15, 0xCE1C212C, hv));
        if (hv > 0.05f) g.fillGradient(tc.x() + 1, ty + 1, tc.x() + tc.w() - 1, ty + 3, (Math.round(hv * 42f) << 24) | 0xFFFFFF, 0x00FFFFFF);
        rBdr(g, tc.x(), ty, tc.w(), tc.h(), lerp(lerp(0x36656D7D, 0x80AAB4C4, hv), 0xB8FFFFFF, a * 0.72f), 0x26505664);
        if (a > 0.05f) g.fill(tc.x() + 1, ty + 4, tc.x() + 3, ty + tc.h() - 4, (Math.round(a * 245f) << 24) | 0xFFFFFF);
        boolean sd = tc.h() >= 22;
        drawTxt(g, tr, tc.t(), tc.x() + 8, sd ? ty + 3 : ty + (tc.h() - 8) / 2, lerp(0xFFC4CBD8, 0xFFFFFFFF, a), true);
        if (sd) drawTxt(g, tr, trim(tr, tc.d(), tc.w() - 80, false), tc.x() + 8, ty + 13, 0xFF838C9E, false);
        String st = a >= 0.5f ? "ON" : "OFF"; int swX = tc.x() + tc.w() - 40, swY = ty + (tc.h() - 16) / 2;
        drawTxt(g, tr, st, swX - txtW(tr, st, true) - 6, ty + (tc.h() - 8) / 2, lerp(0xFF6B7280, 0xFFFFFFFF, a), true);
        drawSw(g, swX, swY, a, hv, br);
      }
    }

    private void drawTun(DrawContext g, int mx, int my, int off) {
      TextRenderer tr = this.textRenderer;
      for (SCard sc : steppers) {
        int sy = sc.y() + off; boolean hov = in(mx, my, sc.x(), sc.y(), sc.w(), sc.h());
        rFill(g, sc.x(), sy, sc.w(), sc.h(), hov ? 0xCC1C212C : 0xB00C0F15);
        rBdr(g, sc.x(), sy, sc.w(), sc.h(), hov ? 0x99FFFFFF : 0x3A707888, 0x26505664);
        drawTxt(g, tr, sc.t(), sc.x() + 8, sy + 4, 0xFFFFFFFF, true);
        drawTxt(g, tr, trim(tr, sc.d(), sc.w() - 104, false), sc.x() + 8, sy + 14, 0xFF838C9E, false);
        int bx = sc.x() + 8, by = sy + sc.h() - 5, bw = sc.w() - 104, fw = Math.round(bw * MathHelper.clamp(sc.r(), 0f, 1f));
        g.fill(bx, by, bx + bw, by + 2, 0x553A404D);
        if (fw > 0) g.fillGradient(bx, by, bx + fw, by + 2, 0xFFFFFFFF, 0xFF9EA6B8);
        String v = sc.v().get();
        drawTxt(g, tr, v, sc.x() + sc.w() - 48 - txtW(tr, v, true) / 2, sy + (sc.h() - 8) / 2, 0xFFFFFFFF, true);
      }
    }

    private void drawLog(DrawContext g, int off) {
      TextRenderer tr = this.textRenderer; List<LogLine> logs = readLogsCached();
      int sy = py + 32 + off, sh = 17;
      rFill(g, cx, sy, cw, sh, 0xC811151D); rBdr(g, cx, sy, cw, sh, 0x58FFFFFF, 0x22606875);
      String sum = "Tong log: " + logs.size() + "  |  Y=" + (engine != null ? engine.getPlanner().getCurrentY() : 0) + "  |  " + (engine != null ? trim(tr, engine.getStatus(), cw - 118, false) : "");
      drawTxt(g, tr, sum, cx + 7, sy + 5, 0xFFE5E9F0, false);
      int by = sy + 21, bh = ph - (by - (py + off)) - 32;
      rFill(g, cx, by, cw, bh, 0xCC07090D); rBdr(g, cx, by, cw, bh, 0x488890A0, 0x22404652);
      g.enableScissor(cx + 2, by + 2, cx + cw - 2, by + bh - 2);
      if (logs.isEmpty()) {
        String em = "Khong co loi nao - He thong dang chay em!";
        drawTxt(g, tr, em, cx + (cw - txtW(tr, em, false)) / 2, by + bh / 2 - 4, 0xFF8C94A4, false);
      } else {
        int lh = 13, maxV = Math.max(1, (bh - 8) / lh); scroll = Math.min(scroll, Math.max(0, logs.size() - maxV));
        int ly = by + 5;
        for (int i = scroll; i < Math.min(logs.size(), scroll + maxV + 1); i++) {
          LogLine l = logs.get(logs.size() - 1 - i); boolean err = "ERROR".equals(l.lv()), wrn = "WARN".equals(l.lv());
          g.fill(cx + 6, ly + 1, cx + 8, ly + 10, err ? 0xFFFFFFFF : (wrn ? 0xFFB8C0CC : 0xFF5A6270));
          drawTxt(g, tr, trim(tr, l.tx(), cw - 18, false), cx + 12, ly + 2, err ? 0xFFFFFFFF : (wrn ? 0xFFD4DBE6 : 0xFF9AA3B2), err);
          ly += lh;
        }
      }
      g.disableScissor();
    }

    private void drawPills(DrawContext g, int mx, int my, int off) {
      TextRenderer tr = this.textRenderer;
      for (PBtn b : pills) {
        int by = b.y() + off; boolean hov = in(mx, my, b.x(), b.y(), b.w(), b.h());
        int fill = b.pri() ? (hov ? 0xFFFFFFFF : 0xFFEAEEF5) : (hov ? 0xD2282E3A : 0xBC151922);
        int bdr = b.pri() ? 0xFFFFFFFF : (hov ? 0xB8FFFFFF : 0x48808896);
        int tc = b.pri() ? 0xFF07090D : (hov ? 0xFFFFFFFF : 0xFFD4DBE6);
        rFill(g, b.x(), by, b.w(), b.h(), fill); rBdr(g, b.x(), by, b.w(), b.h(), bdr, bdr);
        drawTxt(g, tr, b.l(), b.x() + (b.w() - txtW(tr, b.l(), b.pri())) / 2, by + (b.h() - 8) / 2, tc, b.pri());
      }
    }
  }
}
