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
    g.drawText(tr, t, x, y + 1, 0x70000000, false); g.drawText(tr, t, x, y, col, false);
  }

  public static int txtW(TextRenderer tr, String s, boolean b) { return tr.getWidth(b ? fontBold(s) : font(s)); }

  private static String trim(TextRenderer tr, String s, int maxW, boolean b) {
    if (s == null) return "";
    if (txtW(tr, s, b) <= maxW) return s;
    int ew = txtW(tr, "...", b), e = s.length();
    while (e > 0 && txtW(tr, s.substring(0, e), b) + ew > maxW) e--;
    return s.substring(0, Math.max(0, e)) + "...";
  }

  // 2. KINH MO KHOI + NUOC FRESNEL THUC TE + GIOT DONG KINH (KHONG NHUA)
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
    g.fill(x + 2, y, x + w - 2, y + 1, c); g.fill(x + 1, y + 1, x + w - 1, y + 2, c);
    g.fill(x, y + 2, x + w, y + h - 2, c);
    g.fill(x + 1, y + h - 2, x + w - 1, y + h - 1, c); g.fill(x + 2, y + h - 1, x + w - 2, y + h, c);
  }

  private static void rGrad(DrawContext g, int x, int y, int w, int h, int c1, int c2) {
    if (w < 4 || h < 4) { g.fillGradient(x, y, x + w, y + h, c1, c2); return; }
    g.fill(x + 2, y, x + w - 2, y + 1, c1); g.fill(x + 1, y + 1, x + w - 1, y + 2, c1);
    g.fillGradient(x, y + 2, x + w, y + h - 2, c1, c2);
    g.fill(x + 1, y + h - 2, x + w - 1, y + h - 1, c2); g.fill(x + 2, y + h - 1, x + w - 2, y + h, c2);
  }

  private static void rHair(DrawContext g, int x, int y, int w, int h, int top, int bot) {
    g.fill(x + 2, y, x + w - 2, y + 1, top); g.fill(x + 2, y + h - 1, x + w - 2, y + h, bot);
    g.fillGradient(x, y + 2, x + 1, y + h - 2, top, bot); g.fillGradient(x + w - 1, y + 2, x + w, y + h - 2, top, bot);
    int c1 = ((top >>> 25) << 24) | (top & 0xFFFFFF), c2 = ((bot >>> 25) << 24) | (bot & 0xFFFFFF);
    g.fill(x + 1, y + 1, x + 2, y + 2, c1); g.fill(x + w - 2, y + 1, x + w - 1, y + 2, c1);
    g.fill(x + 1, y + h - 2, x + 2, y + h - 1, c2); g.fill(x + w - 2, y + h - 2, x + w - 1, y + h - 1, c2);
  }

  private static void smokedGlass(DrawContext g, int x, int y, int w, int h, int mx, boolean act) {
    rFill(g, x - 4, y - 1, w + 8, h + 8, 0x0C000000); rFill(g, x - 3, y, w + 6, h + 6, 0x16000000);
    rFill(g, x - 2, y + 1, w + 4, h + 4, 0x24000000); rFill(g, x - 1, y + 2, w + 2, h + 2, 0x34000000);
    rGrad(g, x, y, w, h, 0xC607090D, 0xD80D1016);
    g.fillGradient(x + 1, y + 1, x + w - 1, y + Math.max(10, h / 3), 0x0EFFFFFF, 0x00FFFFFF);
    int sg = w > 250 ? 14 : 11;
    for (int gy = y + 4; gy < y + h - 4; gy += sg)
      for (int gx = x + 4 + ((gy * 17) & 7); gx < x + w - 4; gx += sg)
        if (((gx * 73 + gy * 151) & 31) < 4) g.fill(gx, gy, gx + 1, gy + 1, 0x08FFFFFF);
    rHair(g, x, y, w, h, act ? 0x46FFFFFF : 0x30FFFFFF, 0x12FFFFFF);
    int glW = Math.min(w - 16, 110);
    int glX = (mx >= x && mx <= x + w) ? MathHelper.clamp(mx - glW / 2, x + 6, x + w - glW - 6) : (x + 10);
    g.fillGradient(glX, y, glX + glW / 2, y + 1, 0x10FFFFFF, 0x5EFFFFFF);
    g.fillGradient(glX + glW / 2, y, glX + glW, y + 1, 0x5EFFFFFF, 0x10FFFFFF);
  }

  private static float sampleSpr(float[] a, int cols, float u) {
    if (a == null || cols <= 1) return 0f;
    float p = MathHelper.clamp(u, 0f, 1f) * (cols - 1);
    int i0 = Math.min(cols - 1, (int) p), i1 = Math.min(cols - 1, i0 + 1);
    return a[i0] + (a[i1] - a[i0]) * (p - i0);
  }

  private static void realLiquid(DrawContext g, int x, int y, int w, int h, float t, boolean sm, float[] spr, int cols) {
    g.enableScissor(x + 1, y + 1, x + w - 1, y + h - 1);
    int st = sm ? 3 : 2;
    float bB = y + h * (sm ? 0.78f : 0.75f), bF = y + h * (sm ? 0.85f : 0.82f);
    float aB = sm ? 1.5f : 4.2f, aF = sm ? 1.2f : 3.4f;

    for (int sx = x + 1; sx < x + w - 1; sx += st) {
      int ex = Math.min(x + w - 1, sx + st); float lx = sx - x;
      int wy = Math.round(bB + sampleSpr(spr, cols, lx / Math.max(1f, w)) * 0.45f
        + MathHelper.sin(lx * 0.021f + t * 0.85f) * aB + MathHelper.cos(lx * 0.013f - t * 0.62f) * (aB * 0.45f));
      if (wy < y + h - 1) { g.fillGradient(sx, wy, ex, y + h - 1, 0x18B8C6D8, 0x0C04060A); g.fill(sx, wy, ex, wy + 1, 0x1EFFFFFF); }
    }
    int rays = sm ? 4 : 8;
    for (int i = 0; i < rays; i++) {
      int rx = x + Math.round((i + 0.5f) * (w / (float) rays) + MathHelper.sin(t * 0.58f + i * 2.1f) * (sm ? 6f : 18f));
      int rw = sm ? 9 : 18, al = Math.round((0.5f + 0.5f * MathHelper.sin(t * 1.25f + i * 1.7f)) * (sm ? 11f : 17f));
      if (al > 2) g.fillGradient(rx - rw / 2, Math.round(bB) - 1, rx + rw / 2, y + h - 1, (al << 24) | 0xDDE6F2, 0x00DDE6F2);
    }
    for (int sx = x + 1; sx < x + w - 1; sx += st) {
      int ex = Math.min(x + w - 1, sx + st); float lx = sx - x;
      float w0 = bF + sampleSpr(spr, cols, lx / Math.max(1f, w)) + MathHelper.sin(lx * 0.032f - t * 1.38f) * aF + MathHelper.sin(lx * 0.058f + t * 1.95f + 1.2f) * (aF * 0.30f);
      float w1 = bF + sampleSpr(spr, cols, Math.min(1f, (lx + st) / Math.max(1f, w))) + MathHelper.sin((lx + st) * 0.032f - t * 1.38f) * aF + MathHelper.sin((lx + st) * 0.058f + t * 1.95f + 1.2f) * (aF * 0.30f);
      int wy = Math.round(w0);
      if (wy < y + h - 1) {
        float fr = MathHelper.clamp(0.42f - (w1 - w0) * 0.45f, 0.10f, 1f);
        if (wy > y + 1) g.fill(sx, wy - 1, ex, wy, (Math.round(fr * 22f) << 24) | 0xE8F0F8);
        g.fill(sx, wy, ex, wy + 1, (Math.round(28f + fr * 78f) << 24) | 0xF0F6FC);
        int sB = Math.min(y + h - 1, wy + (sm ? 3 : 5));
        g.fillGradient(sx, wy + 1, ex, sB, (Math.round(16f + fr * 30f) << 24) | 0xD4DFEE, 0x1436404E);
        if (sB < y + h - 1) g.fillGradient(sx, sB, ex, y + h - 1, 0x1C6E7C90, 0x36040609);
      }
    }
    for (int i = 0; i < (sm ? 3 : 8); i++) {
      float sd = i * 67.31f, sl = (t * (0.045f + (i % 3) * 0.022f) + (sd % 1f)) % 1f;
      int dx = x + 10 + (int) (Math.abs(MathHelper.sin(sd)) * Math.max(8, w - 20)), dy = y + 8 + Math.round(sl * Math.max(10, h - 18));
      int al = Math.round(MathHelper.sin(sl * (float) Math.PI) * (sm ? 75f : 105f));
      if (al > 14) { g.fill(dx, dy + 2, dx + 2, dy + 3, ((al / 3) << 24)); g.fill(dx, dy, dx + 2, dy + 2, ((al / 4) << 24) | 0xD8E4F2); g.fill(dx, dy, dx + 1, dy + 1, (al << 24) | 0xFFFFFF); }
    }
    for (int i = 0; i < (sm ? 4 : 10); i++) {
      float sd = i * 43.17f, cyc = (t * (0.18f + (i % 4) * 0.06f) + (sd % 1f)) % 1f;
      int sy = Math.round(bF), bx = x + Math.round(10f + Math.abs(MathHelper.sin(sd)) * Math.max(8, w - 20) + MathHelper.sin(t * 1.8f + i) * 2.5f);
      if (cyc < 0.88f) {
        float r = cyc / 0.88f; int by = (y + h - 3) - Math.round(r * Math.max(4, (y + h - 3) - sy)), al = Math.round(MathHelper.sin(r * (float) Math.PI) * (sm ? 65f : 95f));
        if (by > sy + 2 && al > 10) g.fill(bx, by, bx + 1, by + 1, (al << 24) | 0xEEF4FC);
      } else {
        float p = (cyc - 0.88f) / 0.12f; int rw = Math.round(2f + p * (sm ? 4f : 7f)), al = Math.round((1f - p) * 75f);
        if (al > 8) g.fill(bx - rw / 2, sy, bx + rw / 2, sy + 1, (al << 24) | 0xE8F0F8);
      }
    }
    g.disableScissor();
  }

  private static void realSwitch(DrawContext g, int x, int y, float anim, float hv, float br) {
    int w = 32, h = 15;
    if (br > 0.02f) { int ex = Math.round((1f - br) * 5f), ba = Math.round(br * 48f); rHair(g, x - ex, y - ex / 2, w + ex * 2, h + ex, (ba << 24) | 0xFFFFFF, (ba << 24) | 0xFFFFFF); }
    float a = MathHelper.clamp(anim, 0f, 1f);
    rGrad(g, x, y, w, h, lerp(lerp(0xB8090B0F, 0xCC12161E, hv), lerp(0xFFD2DAE6, 0xFFE6ECF5, hv), a), lerp(lerp(0xCC12151C, 0xD81B202A, hv), 0xFFB8C2D2, a));
    if (a < 0.7f) g.fill(x + 2, y + 1, x + w - 2, y + 2, (Math.round((1f - a) * 70f) << 24));
    rHair(g, x, y, w, h, lerp(lerp(0x28FFFFFF, 0x48FFFFFF, hv), 0x99FFFFFF, a), lerp(0x14FFFFFF, 0x48FFFFFF, a));
    int ks = 11, kx = x + 2 + Math.round(MathHelper.clamp(anim, -0.08f, 1.08f) * (w - ks - 4)), ky = y + 2;
    rFill(g, kx, ky + 1, ks, ks, 0x48000000);
    rGrad(g, kx, ky, ks, ks, lerp(0xFF9AA3B4, 0xFF1F242E, a), lerp(0xFF6B7384, 0xFF0A0C10, a));
    g.fill(kx + 2, ky + 1, kx + ks - 2, ky + 2, lerp(0x99FFFFFF, 0x44FFFFFF, a));
  }

  // 3. HUD TIEN TRINH KINH KHOI (CACHE 250MS -> TREO HANG GIO KHONG LAG, HET NHUA!)
  private static float hudPct = 0f, hudRun = 0f;
  private static long hudMs = 0L, hudCacheMs = 0L;
  private static String cSchem = "Chua load", cLayer = "Tang Y: --", cPct = "0.0%", cInfo = "Xo: 0 · Bo: 0 · EP+", cStatus = "";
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
      cSchem = trim(tr, pl.isLoaded() ? pl.getLoadedName() : "Chua load", 82, false);
      cLayer = pl.isLoaded() ? ("Tang Y: " + pl.getCurrentY() + "/" + pl.getMaxY()) : "Tang Y: --";
      cPct = String.format(Locale.US, "%.1f%%", cRawPct);
      cInfo = "Xo: " + InvHelper.countItem(mc.player.getInventory(), Items.WATER_BUCKET) + "  ·  Bo: " + InvHelper.countItem(mc.player.getInventory(), Items.COOKED_BEEF) + "  ·  " + (Config.get().easyPlaceEnabled ? "EP+" : "EP-");
      cStatus = trim(tr, engine.getStatus(), w - 20, false);
    }

    hudPct += ((float) MathHelper.clamp(cRawPct / 100.0, 0.0, 1.0) - hudPct) * Math.min(1f, dt * 8f);
    hudRun += ((run ? 1f : 0f) - hudRun) * Math.min(1f, dt * 10f);

    smokedGlass(g, x, y, w, h, -999, run);
    realLiquid(g, x, y, w, h, t, true, null, 0);
    g.fill(x + 2, y + 8, x + 3, y + h - 8, lerp(0x44808896, 0xCCFFFFFF, hudRun));
    int pls = Math.round((0.55f + 0.45f * MathHelper.sin(t * 4.5f)) * 225f);
    g.fill(x + 9, y + 9, x + 12, y + 12, run ? ((pls << 24) | 0xFFFFFF) : 0xFF5A6270);
    drawTxtSh(g, tr, "SMART ATB", x + 16, y + 7, 0xFFF2F5FA, true);

    String bd = run ? "ON" : "OFF"; int bw = txtW(tr, bd, true) + 8, bx = x + 76;
    rFill(g, bx, y + 6, bw, 11, lerp(0x661C2028, 0xDDDCE4F0, hudRun));
    drawTxt(g, tr, bd, bx + 4, y + 7, lerp(0xFF8C94A4, 0xFF0A0C10, hudRun), true);
    drawTxt(g, tr, cSchem, bx + bw + 6, y + 7, 0xFFB8C2D2, false);
    g.fillGradient(x + 9, y + 21, x + w - 9, y + 22, 0x26FFFFFF, 0x04FFFFFF);
    drawTxtSh(g, tr, cLayer, x + 9, y + 25, 0xFFE2E8F0, false);
    drawTxtSh(g, tr, cPct, x + w - 9 - txtW(tr, cPct, true), y + 25, 0xFFF5F8FC, true);

    int barX = x + 9, barY = y + 36, barW = w - 18, barH = 5, fw = Math.round(barW * hudPct);
    rFill(g, barX, barY, barW, barH, 0x9906080C); rHair(g, barX, barY, barW, barH, 0x24FFFFFF, 0x10FFFFFF);
    if (fw > 2) {
      rGrad(g, barX + 1, barY + 1, Math.max(1, fw - 2), barH - 2, 0xDCE8EFF8, 0xB89AA6B8);
      int wp = barX + 1 + (int) ((t * 42f) % Math.max(8, fw)), we = Math.min(barX + fw - 1, wp + 18);
      if (we > wp) g.fill(wp, barY + 1, we, barY + 2, 0x66FFFFFF);
    }
    drawTxtSh(g, tr, cInfo, x + 9, y + 45, 0xFFC8D2E0, false);
    drawTxtSh(g, tr, cStatus, x + 9, y + 57, 0xFF9EA8B8, false);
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
        : ((up.contains("WARN") || up.contains("SAI_") || up.contains("KHONG_") || up.contains("VE_HOME")) ? "WARN" : "INFO"), raw));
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

  // 4. MAN HINH F8 CLIENT KINH KHOI + SONG NUOC VAT LY 1D + NUT GAT LO XO THAT
  public static final class ClientConfigScreen extends Screen {
    private enum Tab { SETTINGS, TUNING, LOGS }
    private record TCard(String k, String t, String d, int x, int y, int w, int h, BooleanSupplier g) {}
    private record SCard(String t, String d, Supplier<String> v, float r, int x, int y, int w, int h) {}
    private record PBtn(String l, int x, int y, int w, int h, boolean pri) {}

    private static final int WCOLS = 44;
    private final float[] wH = new float[WCOLS], wV = new float[WCOLS], wTmp = new float[WCOLS];
    private final float[] dpX = new float[16], dpY = new float[16], dpVx = new float[16], dpVy = new float[16], dpL = new float[16];
    private final Map<String, Float> swP = new HashMap<>(), swV = new HashMap<>(), bursts = new HashMap<>(), hovA = new HashMap<>();
    private final List<TCard> toggles = new ArrayList<>();
    private final List<SCard> steppers = new ArrayList<>();
    private final List<PBtn> pills = new ArrayList<>();
    private final Screen parent;
    private final BuildEngine engine;
    private int dpN = 0, scroll = 0, px, py, pw, ph, sideW, cx, cw, lastMx = -999;
    private Tab tab = Tab.SETTINGS;
    private float tabYAnim = 0f, openAnim = 0f, botP = 0f, botV = 0f, botH = 0f, botB = 0f;
    private long lastMs = 0L, toastUntil = 0L;
    private String toast = "";

    public ClientConfigScreen(BuildEngine engine) { this(null, engine); }
    public ClientConfigScreen(Screen parent, BuildEngine engine) { super(fontBold("SMART ATB CLIENT")); this.parent = parent; this.engine = engine; }
    @Override public boolean shouldPause() { return false; }
    @Override public void close() { saveCfg(); if (this.client != null) this.client.setScreen(this.parent); }
    private void toast(String s) { toast = s; toastUntil = System.currentTimeMillis() + 1800L; }
    private int tabY(Tab t) { return py + 76 + t.ordinal() * 25; }
    private static boolean in(int mx, int my, int x, int y, int w, int h) { return mx >= x && mx < x + w && my >= y && my < y + h; }

    private void disturb(float lx, float f, boolean drops) {
      int idx = MathHelper.clamp(Math.round((lx / Math.max(1f, pw)) * (WCOLS - 1)), 1, WCOLS - 2);
      wV[idx] += f; wV[idx - 1] += f * 0.5f; wV[idx + 1] += f * 0.5f;
      if (!drops) return;
      float sy = py + ph * 0.82f;
      for (int i = 0; i < 4; i++) {
        int id = dpN++ & 15;
        dpX[id] = px + lx + (i - 1.5f) * 3f; dpY[id] = sy;
        dpVx[id] = (i - 1.5f) * 16f + MathHelper.sin(id * 5.7f) * 8f; dpVy[id] = -(38f + (i % 3) * 14f); dpL[id] = 1f;
      }
    }

    private void stepWater(float dt) {
      float sdt = Math.min(dt, 0.032f);
      for (int i = 0; i < WCOLS; i++) {
        wV[i] += (-28f * wH[i] - 2.6f * wV[i]) * sdt;
        wH[i] = MathHelper.clamp(wH[i] + wV[i] * sdt, -10f, 10f);
      }
      for (int pass = 0; pass < 2; pass++) {
        for (int i = 0; i < WCOLS; i++) {
          float d = (i > 0 ? (wH[i - 1] - wH[i]) : 0f) + (i < WCOLS - 1 ? (wH[i + 1] - wH[i]) : 0f);
          wTmp[i] = d * 0.24f;
        }
        for (int i = 0; i < WCOLS; i++) { wV[i] += wTmp[i] * 9f; wH[i] += wTmp[i] * 0.35f; }
      }
    }

    @Override
    protected void init() {
      this.clearChildren(); toggles.clear(); steppers.clear(); pills.clear();
      pw = Math.min(460, this.width - 16); ph = Math.min(282, this.height - 14);
      px = (this.width - pw) / 2; py = (this.height - ph) / 2;
      sideW = Math.max(108, Math.min(122, pw / 4)); cx = px + sideW + 10; cw = pw - sideW - 20;
      if (tabYAnim == 0f) tabYAnim = tabY(tab);
      if (engine != null && botP == 0f && engine.isRunning()) botP = 1f;
      hit(px + 8, py + 40, sideW - 16, 26, () -> { if (engine != null && this.client != null) { engine.setRunning(!engine.isRunning(), this.client); botB = 1f; disturb(sideW * 0.5f, 48f, true); toast(engine.isRunning() ? "Da BAT SmartATB" : "Da TAM DUNG SmartATB"); } });
      for (Tab t : Tab.values()) hit(px + 8, tabY(t), sideW - 16, 21, () -> { if (tab != t) { tab = t; disturb(pw * 0.45f, 36f, false); this.init(); } });
      pill("Quet Schem", px + 8, py + ph - 46, sideW - 16, 17, false, () -> { if (engine != null && this.client != null) { disturb(sideW * 0.5f, 42f, true); toast(engine.syncFromLitematicaNow(this.client) ? "Da quet lai toan bo Schematic!" : "Chua bat Schematic!"); } });
      pill("Dong (ESC)", px + 8, py + ph - 24, sideW - 16, 17, true, this::close);
      switch (tab) { case SETTINGS -> initSet(); case TUNING -> initTun(); case LOGS -> initLog(); }
    }

    private void hit(int x, int y, int w, int h, Runnable r) { this.addSelectableChild(ButtonWidget.builder(Text.empty(), b -> r.run()).dimensions(x, y, w, h).build()); }
    private void pill(String l, int x, int y, int w, int h, boolean p, Runnable r) { pills.add(new PBtn(l, x, y, w, h, p)); hit(x, y, w, h, r); }
    private void tog(String k, String t, String d, int y, int h, BooleanSupplier g, Consumer<Boolean> s) {
      toggles.add(new TCard(k, t, d, cx, y, cw, h, g)); swP.putIfAbsent(k, g.getAsBoolean() ? 1f : 0f); swV.putIfAbsent(k, 0f);
      hit(cx, y, cw, h, () -> { s.accept(!g.getAsBoolean()); bursts.put(k, 1f); disturb((cx - px) + cw - 24f, 46f, true); saveCfg(); });
    }
    private void stp(String t, String d, Supplier<String> v, float r, int y, int h, Runnable dec, Runnable inc) {
      steppers.add(new SCard(t, d, v, r, cx, y, cw, h));
      int bw = 20, bh = Math.min(18, h - 10), by = y + (h - bh) / 2, pX = cx + cw - bw - 6;
      pill("-", pX - bw - 44, by, bw, bh, false, () -> { dec.run(); disturb(pX - px - 40f, 30f, false); saveCfg(); this.init(); });
      pill("+", pX, by, bw, bh, true, () -> { inc.run(); disturb(pX - px, 30f, false); saveCfg(); this.init(); });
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
      float dt = (lastMs == 0L) ? 0.016f : MathHelper.clamp((now - lastMs) / 1000f, 0.001f, 0.05f);
      lastMs = now;
      float t = (now % 600_000L) / 1000f;
      openAnim = Math.min(1f, openAnim + dt * 7.5f);
      float ez = 1f - (1f - openAnim) * (1f - openAnim) * (1f - openAnim);
      int off = Math.round((1f - ez) * 9f);

      tabYAnim += (tabY(tab) - tabYAnim) * Math.min(1f, dt * 16f);
      boolean run = engine != null && engine.isRunning();
      float bT = run ? 1f : 0f;
      botV += ((bT - botP) * 210f - botV * 20f) * dt; botP += botV * dt;
      if (Math.abs(bT - botP) < 0.002f && Math.abs(botV) < 0.01f) { botP = bT; botV = 0f; }
      botB = Math.max(0f, botB - dt * 3f);
      botH += ((in(mx, my, px + 8, py + 40, sideW - 16, 26) ? 1f : 0f) - botH) * Math.min(1f, dt * 14f);

      if (in(mx, my, px, py, pw, ph) && Math.abs(mx - lastMx) > 8 && my > py + ph * 0.56f) { disturb(mx - px, 22f, false); lastMx = mx; }
      stepWater(dt);

      for (TCard tc : toggles) {
        float p = swP.getOrDefault(tc.k(), tc.g().getAsBoolean() ? 1f : 0f), v = swV.getOrDefault(tc.k(), 0f), trg = tc.g().getAsBoolean() ? 1f : 0f;
        v += ((trg - p) * 220f - v * 20f) * dt; p += v * dt;
        if (Math.abs(trg - p) < 0.002f && Math.abs(v) < 0.01f) { p = trg; v = 0f; }
        swP.put(tc.k(), p); swV.put(tc.k(), v);
        float hv = hovA.getOrDefault(tc.k(), 0f); hovA.put(tc.k(), hv + ((in(mx, my, tc.x(), tc.y(), tc.w(), tc.h()) ? 1f : 0f) - hv) * Math.min(1f, dt * 14f));
        float b = bursts.getOrDefault(tc.k(), 0f); if (b > 0f) bursts.put(tc.k(), Math.max(0f, b - dt * 3f));
      }

      int bgA = Math.round(ez * 148f), oy = py + off;
      g.fillGradient(0, 0, this.width, this.height, (bgA << 24) | 0x030406, (Math.min(195, bgA + 20) << 24) | 0x07090E);
      smokedGlass(g, px, oy, pw, ph, mx, true);
      realLiquid(g, px, oy, pw, ph, t, false, wH, WCOLS);
      drawDrops(g, dt, oy);
      rGrad(g, px + 1, oy + 1, sideW - 1, ph - 2, 0xA8040609, 0x9E0B0E14);
      g.fillGradient(px + sideW, oy + 8, px + sideW + 1, oy + ph - 8, 0x36FFFFFF, 0x0CFFFFFF);

      drawSide(g, mx, my, run, off);
      drawHead(g, off);
      switch (tab) { case SETTINGS -> drawSet(g, off); case TUNING -> drawTun(g, mx, my, off); case LOGS -> drawLog(g, off); }
      drawPills(g, mx, my, off);

      if (now < toastUntil && !toast.isEmpty()) {
        int tw = txtW(this.textRenderer, toast, true) + 20, tx = px + (pw - tw) / 2, ty = Math.max(4, oy - 20);
        rFill(g, tx + 1, ty + 2, tw, 15, 0x48000000); rGrad(g, tx, ty, tw, 15, 0xF0ECF1F8, 0xE6D4DCE8);
        drawTxt(g, this.textRenderer, toast, tx + 10, ty + 4, 0xFF07090D, true);
      }
    }

    private void drawDrops(DrawContext g, float dt, int oy) {
      g.enableScissor(px + 1, oy + 1, px + pw - 1, oy + ph - 1);
      for (int i = 0; i < 16; i++) {
        if (dpL[i] <= 0f) continue;
        dpVy[i] += 185f * dt; dpX[i] += dpVx[i] * dt; dpY[i] += dpVy[i] * dt; dpL[i] -= dt * 1.45f;
        if (dpL[i] > 0.05f) { int dx = Math.round(dpX[i]), dy = Math.round(dpY[i]); g.fill(dx, dy, dx + 2, dy + 2, (Math.round(dpL[i] * 140f) << 24) | 0xE8F0F8); }
      }
      g.disableScissor();
    }

    private void drawSide(DrawContext g, int mx, int my, boolean run, int off) {
      TextRenderer tr = this.textRenderer; int lx = px + 10, ly = py + 10 + off;
      rGrad(g, lx, ly, 16, 16, 0xFFEAEFF6, 0xFFB8C2D2); g.fill(lx + 4, ly + 4, lx + 12, ly + 12, 0xFF080A0E); g.fill(lx + 6, ly + 6, lx + 10, ly + 10, 0xFFEAEFF6);
      drawTxtSh(g, tr, "SMART ATB", lx + 21, ly + 1, 0xFFF2F5FA, true);
      drawTxt(g, tr, "CLIENT 1.21.11", lx + 21, ly + 10, 0xFF7D8698, false);
      int bx = px + 8, by = py + 40 + off, bw = sideW - 16, bh = 26;
      rFill(g, bx, by, bw, bh, lerp(0x880B0E14, 0xAA171C26, botH));
      rHair(g, bx, by, bw, bh, lerp(0x22FFFFFF, 0x58FFFFFF, Math.max(MathHelper.clamp(botP, 0f, 1f), botH * 0.6f)), 0x10FFFFFF);
      drawTxt(g, tr, run ? "CHAY" : "DUNG", bx + 7, by + 5, run ? 0xFFF4F7FB : 0xFF98A1B2, true);
      drawTxt(g, tr, "F10", bx + 7, by + 15, 0xFF666E7E, false);
      realSwitch(g, bx + bw - 36, by + 5, botP, botH, botB);
      int iy = Math.round(tabYAnim) + off;
      rGrad(g, px + 8, iy, sideW - 16, 21, 0x1EFFFFFF, 0x0BFFFFFF); g.fill(px + 8, iy + 4, px + 10, iy + 17, 0xDDFFFFFF);
      List<LogLine> logs = readLogsCached();
      drawTab(g, Tab.SETTINGS, "Cai Dat", mx, my, off);
      drawTab(g, Tab.TUNING, "Tinh Chinh", mx, my, off);
      drawTab(g, Tab.LOGS, logs.isEmpty() ? "Bao Loi" : ("Bao Loi (" + logs.size() + ")"), mx, my, off);
    }

    private void drawTab(DrawContext g, Tab t, String lbl, int mx, int my, int off) {
      int tx = px + 8, ty = tabY(t) + off, tw = sideW - 16, th = 21;
      boolean act = (tab == t), hov = in(mx, my, tx, tabY(t), tw, th);
      if (!act && hov) rFill(g, tx, ty, tw, th, 0x12FFFFFF);
      drawTxt(g, this.textRenderer, lbl, tx + 9, ty + 6, act ? 0xFFF4F7FB : (hov ? 0xFFD4DCE8 : 0xFF838C9E), act);
    }

    private void drawHead(DrawContext g, int off) {
      TextRenderer tr = this.textRenderer;
      String hd = switch (tab) { case SETTINGS -> "CAI DAT CHUC NANG"; case TUNING -> "TINH CHINH THONG SO"; case LOGS -> "NHAT KY & BAO LOI"; };
      drawTxtSh(g, tr, hd, cx, py + 10 + off, 0xFFF4F7FB, true);
      String sub = "F8: Menu  ·  F9: EasyPlace  ·  F10: AutoBuild";
      drawTxt(g, tr, sub, cx + cw - txtW(tr, sub, false), py + 11 + off, 0xFF7A8396, false);
      g.fillGradient(cx, py + 24 + off, cx + cw, py + 25 + off, 0x38FFFFFF, 0x06FFFFFF);
    }

    private void drawSet(DrawContext g, int off) {
      TextRenderer tr = this.textRenderer;
      for (TCard tc : toggles) {
        int ty = tc.y() + off;
        float pos = swP.getOrDefault(tc.k(), tc.g().getAsBoolean() ? 1f : 0f), a = MathHelper.clamp(pos, 0f, 1f), hv = hovA.getOrDefault(tc.k(), 0f), br = bursts.getOrDefault(tc.k(), 0f);
        rFill(g, tc.x(), ty, tc.w(), tc.h(), lerp(0x8A0A0D13, 0xAC161B25, hv));
        if (hv > 0.05f) g.fillGradient(tc.x() + 2, ty + 1, tc.x() + tc.w() - 2, ty + 3, (Math.round(hv * 26f) << 24) | 0xFFFFFF, 0x00FFFFFF);
        rHair(g, tc.x(), ty, tc.w(), tc.h(), lerp(lerp(0x1EFFFFFF, 0x3CFFFFFF, hv), 0x4EFFFFFF, a * 0.7f), 0x0EFFFFFF);
        if (a > 0.05f) g.fill(tc.x() + 1, ty + 5, tc.x() + 2, ty + tc.h() - 5, (Math.round(a * 195f) << 24) | 0xFFFFFF);
        boolean sd = tc.h() >= 22;
        drawTxt(g, tr, tc.t(), tc.x() + 8, sd ? ty + 3 : ty + (tc.h() - 8) / 2, lerp(0xFFB8C0CE, 0xFFF4F7FB, a), true);
        if (sd) drawTxt(g, tr, trim(tr, tc.d(), tc.w() - 80, false), tc.x() + 8, ty + 13, 0xFF7B8496, false);
        String st = a >= 0.5f ? "ON" : "OFF"; int swX = tc.x() + tc.w() - 38, swY = ty + (tc.h() - 15) / 2;
        drawTxt(g, tr, st, swX - txtW(tr, st, true) - 6, ty + (tc.h() - 8) / 2, lerp(0xFF666E7E, 0xFFE8EEF6, a), true);
        realSwitch(g, swX, swY, pos, hv, br);
      }
    }

    private void drawTun(DrawContext g, int mx, int my, int off) {
      TextRenderer tr = this.textRenderer;
      for (SCard sc : steppers) {
        int sy = sc.y() + off; boolean hov = in(mx, my, sc.x(), sc.y(), sc.w(), sc.h());
        rFill(g, sc.x(), sy, sc.w(), sc.h(), hov ? 0xAC161B25 : 0x8A0A0D13);
        rHair(g, sc.x(), sy, sc.w(), sc.h(), hov ? 0x44FFFFFF : 0x1EFFFFFF, 0x0EFFFFFF);
        drawTxt(g, tr, sc.t(), sc.x() + 8, sy + 4, 0xFFF4F7FB, true);
        drawTxt(g, tr, trim(tr, sc.d(), sc.w() - 104, false), sc.x() + 8, sy + 14, 0xFF7B8496, false);
        int bx = sc.x() + 8, by = sy + sc.h() - 5, bw = sc.w() - 104, fw = Math.round(bw * MathHelper.clamp(sc.r(), 0f, 1f));
        g.fill(bx, by, bx + bw, by + 2, 0x443A404D);
        if (fw > 0) g.fillGradient(bx, by, bx + fw, by + 2, 0xDCE8EFF8, 0xAA94A0B4);
        String v = sc.v().get();
        drawTxt(g, tr, v, sc.x() + sc.w() - 48 - txtW(tr, v, true) / 2, sy + (sc.h() - 8) / 2, 0xFFF4F7FB, true);
      }
    }

    private void drawLog(DrawContext g, int off) {
      TextRenderer tr = this.textRenderer; List<LogLine> logs = readLogsCached();
      int sy = py + 32 + off, sh = 17;
      rFill(g, cx, sy, cw, sh, 0x9C0D1017); rHair(g, cx, sy, cw, sh, 0x2AFFFFFF, 0x0EFFFFFF);
      String sum = "Tong log: " + logs.size() + "  ·  Y=" + (engine != null ? engine.getPlanner().getCurrentY() : 0) + "  ·  " + (engine != null ? trim(tr, engine.getStatus(), cw - 118, false) : "");
      drawTxt(g, tr, sum, cx + 7, sy + 5, 0xFFDCE2EC, false);
      int by = sy + 21, bh = ph - (by - (py + off)) - 32;
      rFill(g, cx, by, cw, bh, 0xA806080C); rHair(g, cx, by, cw, bh, 0x24FFFFFF, 0x0EFFFFFF);
      g.enableScissor(cx + 2, by + 2, cx + cw - 2, by + bh - 2);
      if (logs.isEmpty()) {
        String em = "Khong co loi nao - He thong dang chay em!";
        drawTxt(g, tr, em, cx + (cw - txtW(tr, em, false)) / 2, by + bh / 2 - 4, 0xFF838C9E, false);
      } else {
        int lh = 13, maxV = Math.max(1, (bh - 8) / lh); scroll = Math.min(scroll, Math.max(0, logs.size() - maxV));
        int ly = by + 5;
        for (int i = scroll; i < Math.min(logs.size(), scroll + maxV + 1); i++) {
          LogLine l = logs.get(logs.size() - 1 - i); boolean err = "ERROR".equals(l.lv()), wrn = "WARN".equals(l.lv());
          g.fill(cx + 6, ly + 1, cx + 7, ly + 10, err ? 0xEEFFFFFF : (wrn ? 0xAAB8C0CC : 0x665A6270));
          drawTxt(g, tr, trim(tr, l.tx(), cw - 18, false), cx + 11, ly + 2, err ? 0xFFF4F7FB : (wrn ? 0xFFD0D8E4 : 0xFF8E97A8), err);
          ly += lh;
        }
      }
      g.disableScissor();
    }

    private void drawPills(DrawContext g, int mx, int my, int off) {
      TextRenderer tr = this.textRenderer;
      for (PBtn b : pills) {
        int by = b.y() + off; boolean hov = in(mx, my, b.x(), b.y(), b.w(), b.h());
        int fill = b.pri() ? (hov ? 0xF5F2F6FC : 0xDDDCE4F0) : (hov ? 0xB8222834 : 0x9611151D);
        int bdr = b.pri() ? 0x99FFFFFF : (hov ? 0x4AFFFFFF : 0x22FFFFFF);
        int tc = b.pri() ? 0xFF07090D : (hov ? 0xFFF4F7FB : 0xFFC4CEDC);
        rFill(g, b.x(), by, b.w(), b.h(), fill); rHair(g, b.x(), by, b.w(), b.h(), bdr, 0x10FFFFFF);
        drawTxt(g, tr, b.l(), b.x() + (b.w() - txtW(tr, b.l(), b.pri())) / 2, by + (b.h() - 8) / 2, tc, b.pri());
      }
    }
  }
}
