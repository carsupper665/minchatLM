package minechatlm.client;

import java.net.URI;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.ConfirmLinkScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

/** Markdown layout in framebuffer pixels using antialiased UiFonts. */
public final class MarkdownView {
    private static final Pattern ITEM = Pattern.compile("\\[item:([a-z0-9_./:-]+)]", Pattern.CASE_INSENSITIVE);
    private static final Pattern LINK = Pattern.compile("\\[([^\\]]+)]\\((https?://[^)]+)\\)");
    private static final Pattern IMG = Pattern.compile("!\\[([^\\]]*)]\\((https?://[^)]+)\\)");
    private static final Pattern BOLD = Pattern.compile("\\*\\*([^*]+)\\*\\*");
    private static final Pattern ITAL = Pattern.compile("(?<!\\*)\\*([^*]+)\\*(?!\\*)");
    private static final Pattern CODE = Pattern.compile("`([^`]+)`");

    public static final class Hit {
        public final String url;
        public final ItemStack item;
        /** Span bounds in the same coordinate space as {@link #hit}'s origin (framebuffer). */
        public final int x, y, w, h;
        public Hit(String url, ItemStack item) {
            this(url, item, 0, 0, 0, 0);
        }
        public Hit(String url, ItemStack item, int x, int y, int w, int h) {
            this.url = url;
            this.item = item;
            this.x = x; this.y = y; this.w = w; this.h = h;
        }
    }

    private static final class Span {
        int x, y, w, h;
        String text;
        int color;
        boolean code;
        boolean heading;
        boolean italic;
        boolean bold;
        ItemStack item;
        String url;
        String imageUrl;
        int imageW, imageH;
        boolean quoteBar;
        boolean hr;
        boolean codeBg;
        boolean tableBox;
        int px;
        UiFonts.Style style;
        int charStart = -1, charEnd = -1;
        /** Text length before this span, newlines not counted; unlike charStart it does not move when wrapping changes. */
        int textStart;
    }

    private final List<Span> spans = new ArrayList<>();
    private int contentHeight;
    private int width;

    public int height() { return contentHeight; }

    public void layout(String markdown, int width) {
        this.width = width;
        spans.clear();
        contentHeight = 0;
        UiFonts.ensure();
        if (markdown == null) markdown = "";
        String[] rawLines = markdown.replace("\r\n", "\n").split("\n", -1);
        boolean inFence = false;
        List<String> fence = new ArrayList<>();
        List<String> table = new ArrayList<>();
        int y = 0;
        for (int i = 0; i <= rawLines.length; i++) {
            String line = i < rawLines.length ? rawLines[i] : null;
            if (line != null && line.startsWith("```")) {
                if (inFence) {
                    y = emitFence(fence, y, width);
                    fence.clear();
                    inFence = false;
                } else {
                    y = flushTable(table, y, width);
                    inFence = true;
                }
                continue;
            }
            if (inFence) {
                if (line != null) fence.add(line);
                continue;
            }
            if (line != null && line.trim().startsWith("|") && line.contains("|")) {
                table.add(line);
                continue;
            } else {
                y = flushTable(table, y, width);
            }
            if (line == null) break;
            if (line.isBlank()) {
                y += 8;
                continue;
            }
            if (line.startsWith("# ")) {
                y = emitWrapped(line.substring(2), y, width, UiTheme.ACCENT, UiFonts.Style.BOLD, UiTheme.HEADING, false);
                y += 6;
            } else if (line.startsWith("## ")) {
                y = emitWrapped(line.substring(3), y, width, UiTheme.ACCENT, UiFonts.Style.BOLD, UiTheme.HEADING2, false);
                y += 4;
            } else if (line.startsWith("### ")) {
                y = emitWrapped(line.substring(4), y, width, UiTheme.ACCENT, UiFonts.Style.BOLD, UiTheme.TITLE, false);
                y += 2;
            } else if (line.startsWith("> ")) {
                int start = y;
                int indent = 16;
                y = emitInlines(line.substring(2), indent, y, width - indent,
                        UiTheme.QUOTE, UiFonts.Style.ITALIC, UiTheme.BODY, false);
                Span bar = new Span();
                bar.x = 0;
                bar.y = start;
                bar.w = 3;
                bar.h = Math.max(14, y - start);
                bar.quoteBar = true;
                bar.color = 0xFF7AA0A8;
                spans.add(bar);
            } else if (line.startsWith("- ") || line.startsWith("* ")) {
                y = emitWrapped("• " + line.substring(2), y, width, UiTheme.TEXT, UiFonts.Style.REGULAR, UiTheme.BODY, false);
            } else if (line.matches("\\d+\\.\\s+.*")) {
                y = emitWrapped(line, y, width, UiTheme.TEXT, UiFonts.Style.REGULAR, UiTheme.BODY, false);
            } else if (line.trim().matches("-{3,}|\\*{3,}|_{3,}")) {
                Span hr = new Span();
                hr.x = 0;
                hr.y = y + 8;
                hr.w = width;
                hr.h = 1;
                hr.hr = true;
                hr.color = 0xFF3A3A46;
                spans.add(hr);
                y += 18;
            } else {
                y = emitWrapped(line, y, width, UiTheme.TEXT, UiFonts.Style.REGULAR, UiTheme.BODY, false);
            }
        }
        contentHeight = y + 4;
        indexChars();
    }

    private void indexChars() {
        int i = 0;
        int textLen = 0;
        int lastY = Integer.MIN_VALUE;
        for (Span s : spans) {
            if (s.text == null || s.text.isEmpty()) continue;
            if (s.item != null || s.imageUrl != null || s.hr || s.quoteBar || s.tableBox || s.codeBg) continue;
            if (lastY != Integer.MIN_VALUE && s.y > lastY) i++; // newline between visual lines
            s.textStart = textLen;
            textLen += s.text.length();
            s.charStart = i;
            s.charEnd = i + s.text.length();
            i = s.charEnd;
            lastY = s.y;
        }
        plainLength = i;
    }

    /** First text span ending below contentY: {its textStart, contentY minus its top}, or null if none. */
    public int[] anchorAt(int contentY) {
        for (Span s : spans) {
            if (s.charStart < 0 || s.y + s.h <= contentY) continue;
            return new int[] {s.textStart, contentY - s.y};
        }
        return null;
    }

    /** Top y of the text span covering textStart (see anchorAt), or -1. */
    public int yOfTextStart(int textStart) {
        for (Span s : spans) {
            if (s.charStart >= 0 && textStart >= s.textStart && textStart < s.textStart + s.text.length()) return s.y;
        }
        return -1;
    }

    private int plainLength;

    public int plainLength() { return plainLength; }

    /** Flattened visible text with newlines between layout lines, for copy/select. */
    public String plainText() {
        StringBuilder sb = new StringBuilder();
        int lastY = Integer.MIN_VALUE;
        for (Span s : spans) {
            if (s.charStart < 0 || s.text == null) continue;
            if (lastY != Integer.MIN_VALUE && s.y > lastY) sb.append("\n");
            // keep');
            sb.append(s.text);
            lastY = s.y;
        }
        return sb.toString();
    }

    public String slice(int a, int b) {
        String p = plainText();
        int lo = Math.max(0, Math.min(a, b));
        int hi = Math.min(p.length(), Math.max(a, b));
        if (lo >= hi) return "";
        return p.substring(lo, hi);
    }

    public int charIndexAt(int originX, int originY, int scroll, int mx, int my) {
        int lx = mx - originX;
        int ly = my - originY + scroll;
        Span best = null;
        int bestDist = Integer.MAX_VALUE;
        for (Span s : spans) {
            if (s.charStart < 0) continue;
            int cx = clamp(lx, s.x, s.x + s.w);
            int cy = clamp(ly, s.y, s.y + s.h);
            int d = Math.abs(cx - lx) + Math.abs(cy - ly);
            if (d < bestDist) { bestDist = d; best = s; }
        }
        if (best == null) return -1;
        String txt = best.text;
        int usePx = best.px > 0 ? best.px : UiTheme.BODY;
        UiFonts.Style st = best.style != null ? best.style : UiFonts.Style.REGULAR;
        int rel = Math.max(0, lx - best.x);
        int idx = txt.length();
        for (int i = 0; i <= txt.length(); i++) {
            int w = UiFonts.width(txt.substring(0, i), st, usePx);
            if (w >= rel) {
                // snap to closer edge
                int prev = i == 0 ? 0 : UiFonts.width(txt.substring(0, i - 1), st, usePx);
                idx = (rel - prev <= w - rel) ? Math.max(0, i - 1) : i;
                break;
            }
        }
        return best.charStart + Math.min(idx, txt.length());
    }

    public int wordStart(int index) {
        String p = plainText();
        int i = Math.max(0, Math.min(index, p.length()));
        while (i > 0 && isWordChar(p.charAt(i - 1))) i--;
        return i;
    }

    public int wordEnd(int index) {
        String p = plainText();
        int i = Math.max(0, Math.min(index, p.length()));
        while (i < p.length() && isWordChar(p.charAt(i))) i++;
        return i;
    }

    private static boolean isWordChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN
                || Character.UnicodeScript.of(c) == Character.UnicodeScript.HIRAGANA
                || Character.UnicodeScript.of(c) == Character.UnicodeScript.KATAKANA;
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    public void renderSelection(GuiGraphics g, int originX, int originY, int scroll, int a, int b) {
        if (a == b || a < 0 || b < 0) return;
        int lo = Math.min(a, b), hi = Math.max(a, b);
        for (Span s : spans) {
            if (s.charStart < 0) continue;
            int from = Math.max(lo, s.charStart);
            int to = Math.min(hi, s.charEnd);
            if (from >= to) continue;
            int usePx = s.px > 0 ? s.px : UiTheme.BODY;
            UiFonts.Style st = s.style != null ? s.style : UiFonts.Style.REGULAR;
            int x0 = s.x + UiFonts.width(s.text.substring(0, from - s.charStart), st, usePx);
            int x1 = s.x + UiFonts.width(s.text.substring(0, to - s.charStart), st, usePx);
            int x = originX + x0;
            int y = originY + s.y - scroll;
            g.fill(x, y, originX + x1, y + s.h, 0x664C8CFF);
        }
    }

    private int emitFence(List<String> fence, int y, int width) {
        int pad = 10;
        int start = y;
        int lh = UiFonts.lineHeight(UiFonts.Style.MONO, UiTheme.CODE);
        int innerW = width - pad * 2;
        y += pad;
        for (String line : fence) {
            y = emitPlainWrapped(line.isEmpty() ? " " : line, pad, y, innerW,
                    0xFFC8E0C8, UiFonts.Style.MONO, UiTheme.CODE);
        }
        y += pad;
        Span bg = new Span();
        bg.x = 0;
        bg.y = start;
        bg.w = width;
        bg.h = Math.max(lh + pad * 2, y - start);
        bg.codeBg = true;
        spans.add(0, bg);
        return y + 6;
    }

    private int flushTable(List<String> table, int y, int width) {
        if (table.isEmpty()) return y;
        List<String[]> rows = new ArrayList<>();
        for (String raw : table) {
            String t = raw.trim();
            if (t.startsWith("|")) t = t.substring(1);
            if (t.endsWith("|")) t = t.substring(0, t.length() - 1);
            if (t.matches("\\s*[:\\-|\\s]+")) continue; // separator
            String[] parts = t.split("\\|", -1);
            for (int i = 0; i < parts.length; i++) parts[i] = parts[i].trim();
            rows.add(parts);
        }
        table.clear();
        if (rows.isEmpty()) return y;
        int cols = 0;
        for (String[] r : rows) cols = Math.max(cols, r.length);
        int pad = 8;
        int colW = Math.max(40, (width - 2) / Math.max(1, cols));
        int start = y;
        y += 6;
        for (int ri = 0; ri < rows.size(); ri++) {
            String[] r = rows.get(ri);
            int rowTop = y;
            int rowBottom = y;
            UiFonts.Style st = ri == 0 ? UiFonts.Style.BOLD : UiFonts.Style.REGULAR;
            int color = ri == 0 ? UiTheme.ACCENT : UiTheme.TEXT;
            for (int c = 0; c < cols; c++) {
                String cell = c < r.length ? r[c] : "";
                int cy = emitWrappedAt(cell, c * colW + pad, y, colW - pad * 2, color, st, UiTheme.META, false);
                rowBottom = Math.max(rowBottom, cy);
            }
            y = rowBottom + 4;
            if (ri == 0) {
                Span rule = new Span();
                rule.x = 0;
                rule.y = y;
                rule.w = width;
                rule.h = 1;
                rule.hr = true;
                rule.color = 0xFF3A3A46;
                spans.add(rule);
                y += 6;
            }
            if (y == rowTop) y += UiFonts.lineHeight(st, UiTheme.META);
        }
        Span box = new Span();
        box.x = 0;
        box.y = start;
        box.w = width;
        box.h = y - start + 4;
        box.tableBox = true;
        spans.add(0, box);
        return y + 8;
    }

    private int emitWrapped(String text, int y, int maxW, int color, UiFonts.Style base, int px, boolean heading) {
        return emitInlines(text, 0, y, maxW, color, base, px, heading);
    }

    private int emitWrappedAt(String text, int x, int y, int maxW, int color, UiFonts.Style base, int px, boolean heading) {
        return emitInlines(text, x, y, maxW, color, base, px, heading);
    }

    private int emitPlainWrapped(String text, int x0, int y, int maxW, int color, UiFonts.Style style, int px) {
        int lineH = UiFonts.lineHeight(style, px);
        int x = x0;
        String remain = text;
        while (!remain.isEmpty()) {
            int budget = Math.max(1, x0 + maxW - x);
            int fit = fitChars(style, px, remain, budget);
            if (fit == 0) {
                if (x == x0) {
                    fit = UiFonts.fitMaxChars(style, px, remain, budget);
                    if (fit < 1) fit = 1;
                } else {
                    y += lineH;
                    x = x0;
                    continue;
                }
            }
            String piece = remain.substring(0, fit);
            addTextSpan(x, y, piece, color, style, px, null, false);
            x += UiFonts.width(piece, style, px);
            remain = remain.substring(fit);
            if (!remain.isEmpty()) {
                y += lineH;
                x = x0;
            }
        }
        return y + lineH;
    }

    private int emitInlines(String text, int x0, int y, int maxW, int color, UiFonts.Style base, int px, boolean heading) {
        int lineH = UiFonts.lineHeight(base, px);
        int x = x0;
        for (Tok tok : tokenize(text)) {
            if (tok.imageUrl != null) {
                if (x != x0) {
                    y += lineH;
                    x = x0;
                }
                HttpImages.Entry img = HttpImages.get(tok.imageUrl);
                int maxH = 220;
                int dw, dh;
                if (img != null && img.loc != null && img.w > 0) {
                    int[] fit = UiDraw.fit(img.w, img.h, maxW, maxH);
                    dw = fit[0];
                    dh = fit[1];
                } else {
                    dw = Math.min(maxW, 160);
                    dh = 100;
                }
                Span s = new Span();
                s.x = x0;
                s.y = y;
                s.w = dw;
                s.h = dh;
                s.imageUrl = tok.imageUrl;
                s.imageW = dw;
                s.imageH = dh;
                spans.add(s);
                y += dh + 8;
                x = x0;
                continue;
            }
            if (tok.item != null && !tok.item.isEmpty()) {
                int sz = 24;
                int gap = 8;
                if (x + sz + gap > x0 + maxW && x != x0) {
                    y += lineH;
                    x = x0;
                }
                lineH = Math.max(lineH, sz);
                Span s = new Span();
                s.x = x;
                s.y = y + Math.max(0, (lineH - sz) / 2);
                s.w = sz;
                s.h = sz;
                s.item = tok.item;
                spans.add(s);
                x += sz + gap;
                continue;
            }
            UiFonts.Style st = base;
            if (tok.code) st = UiFonts.Style.MONO;
            else if (tok.bold && tok.italic) st = UiFonts.Style.BOLD_ITALIC;
            else if (tok.bold || heading) st = UiFonts.Style.BOLD;
            else if (tok.italic) st = UiFonts.Style.ITALIC;
            int usePx = tok.code ? UiTheme.CODE : px;
            int useColor = tok.url != null ? UiTheme.LINK : (tok.code ? 0xFFC8E0C8 : color);
            String remain = tok.text == null ? "" : tok.text;
            int tokLineH = UiFonts.lineHeight(st, usePx);
            lineH = Math.max(lineH, tokLineH);
            while (!remain.isEmpty()) {
                int budget = Math.max(1, x0 + maxW - x);
                int fit = fitChars(st, usePx, remain, budget);
                if (fit == 0) {
                    if (x == x0) {
                        fit = UiFonts.fitMaxChars(st, usePx, remain, budget);
                        if (fit < 1) fit = 1;
                    } else {
                        y += lineH;
                        x = x0;
                        continue;
                    }
                }
                String piece = remain.substring(0, fit);
                addTextSpan(x, y, piece, useColor, st, usePx, tok.url, tok.code);
                x += UiFonts.width(piece, st, usePx);
                remain = remain.substring(fit);
                if (!remain.isEmpty()) {
                    y += lineH;
                    x = x0;
                }
            }
        }
        return y + lineH + (heading ? 2 : 1);
    }

    private void addTextSpan(int x, int y, String piece, int color, UiFonts.Style st, int px, String url, boolean code) {
        Span s = new Span();
        s.x = x;
        s.y = y;
        s.w = UiFonts.width(piece, st, px);
        s.h = UiFonts.lineHeight(st, px);
        s.text = piece;
        s.color = color;
        s.code = code;
        s.url = url;
        s.bold = st == UiFonts.Style.BOLD || st == UiFonts.Style.BOLD_ITALIC;
        s.italic = st == UiFonts.Style.ITALIC || st == UiFonts.Style.BOLD_ITALIC;
        s.px = px;
        s.style = st;
        spans.add(s);
    }

    private static int fitChars(UiFonts.Style st, int px, String s, int maxPx) {
        // 0 = this budget cannot take a whole ASCII word (or nothing fits).
        // Callers wrap to the next line, and only hard-split when already at x0.
        return UiFonts.fitWordAware(st, px, s, maxPx);
    }

    private static final class Tok {
        String text;
        boolean code, bold, italic;
        String url;
        String imageUrl;
        ItemStack item;
        static Tok text(String t) { Tok k = new Tok(); k.text = t; return k; }

        Tok styledText(String text) {
            Tok t = Tok.text(text);
            t.bold = bold;
            t.italic = italic;
            t.code = code;
            return t;
        }
    }

    private static void addBareItems(List<Tok> out, Tok text, int offset, ArrayDeque<BareItemIds.Match> ids) {
        int from = 0;
        while (!ids.isEmpty() && ids.peek().start() < offset + text.text.length()) {
            var id = ids.remove();
            int start = id.start() - offset;
            int end = id.end() - offset;
            if (start < 0 || end > text.text.length()) continue;
            ItemStack stack = itemStack(text.text.substring(start, end));
            if (stack.isEmpty() && id.endWithoutPeriods() < id.end()) {
                stack = itemStack(text.text.substring(start, id.endWithoutPeriods() - offset));
            }
            if (stack.isEmpty()) continue;
            if (start > from) out.add(text.styledText(text.text.substring(from, start)));
            Tok icon = new Tok();
            icon.item = stack;
            out.add(icon);
            from = start;
        }
        out.add(from == 0 ? text : text.styledText(text.text.substring(from)));
    }

    private static List<Tok> tokenize(String src) {
        List<Tok> out = new ArrayList<>();
        var ids = new ArrayDeque<>(BareItemIds.find(src));
        String rest = src;
        while (!rest.isEmpty()) {
            int offset = src.length() - rest.length();
            int nearest = rest.length();
            String kind = null;
            Matcher mItem = ITEM.matcher(rest);
            Matcher mImg = IMG.matcher(rest);
            Matcher mLink = LINK.matcher(rest);
            Matcher mCode = CODE.matcher(rest);
            Matcher mBold = BOLD.matcher(rest);
            Matcher mItal = ITAL.matcher(rest);
            if (mImg.find() && mImg.start() < nearest) { nearest = mImg.start(); kind = "img"; }
            if (mItem.find() && mItem.start() < nearest) { nearest = mItem.start(); kind = "item"; }
            if (mLink.find() && mLink.start() < nearest) { nearest = mLink.start(); kind = "link"; }
            if (mCode.find() && mCode.start() < nearest) { nearest = mCode.start(); kind = "code"; }
            if (mBold.find() && mBold.start() < nearest) { nearest = mBold.start(); kind = "bold"; }
            if (mItal.find() && mItal.start() < nearest) { nearest = mItal.start(); kind = "ital"; }
            if (kind == null) {
                addBareItems(out, Tok.text(rest), offset, ids);
                break;
            }
            if (nearest > 0) addBareItems(out, Tok.text(rest.substring(0, nearest)), offset, ids);
            String tail = rest.substring(nearest);
            mImg = IMG.matcher(tail);
            mItem = ITEM.matcher(tail);
            mLink = LINK.matcher(tail);
            mCode = CODE.matcher(tail);
            mBold = BOLD.matcher(tail);
            mItal = ITAL.matcher(tail);
            if ("img".equals(kind) && mImg.lookingAt()) {
                Tok t = new Tok();
                t.imageUrl = mImg.group(2);
                out.add(t);
                rest = tail.substring(mImg.end());
            } else if ("item".equals(kind) && mItem.lookingAt()) {
                Tok t = new Tok();
                t.item = itemStack(mItem.group(1));
                t.text = mItem.group(1);
                out.add(t);
                rest = tail.substring(mItem.end());
            } else if ("link".equals(kind) && mLink.lookingAt()) {
                Tok t = Tok.text(mLink.group(1));
                t.url = mLink.group(2);
                out.add(t);
                rest = tail.substring(mLink.end());
            } else if ("code".equals(kind) && mCode.lookingAt()) {
                Tok t = Tok.text(mCode.group(1));
                t.code = true;
                addBareItems(out, t, offset + nearest + mCode.start(1), ids);
                rest = tail.substring(mCode.end());
            } else if ("bold".equals(kind) && mBold.lookingAt()) {
                Tok t = Tok.text(mBold.group(1));
                t.bold = true;
                addBareItems(out, t, offset + nearest + mBold.start(1), ids);
                rest = tail.substring(mBold.end());
            } else if ("ital".equals(kind) && mItal.lookingAt()) {
                Tok t = Tok.text(mItal.group(1));
                t.italic = true;
                addBareItems(out, t, offset + nearest + mItal.start(1), ids);
                rest = tail.substring(mItal.end());
            } else {
                out.add(Tok.text(tail.substring(0, 1)));
                rest = tail.substring(1);
            }
        }
        return out;
    }

    private static ItemStack itemStack(String id) {
        try {
            ResourceLocation loc = ResourceLocation.parse(id);
            var item = BuiltInRegistries.ITEM.get(loc);
            if (item == null) return ItemStack.EMPTY;
            return new ItemStack(item);
        } catch (Exception e) {
            return ItemStack.EMPTY;
        }
    }

    public void render(GuiGraphics g, int originX, int originY, int clipX, int clipY, int clipW, int clipH, int scroll) {
        // Parent (AdvisorScreen) already scissors the conversation column.
        for (Span s : spans) {
            int x = originX + s.x;
            int y = originY + s.y - scroll;
            if (y + s.h < clipY || y > clipY + clipH) continue;
            if (s.quoteBar || s.hr || s.tableBox || s.codeBg) {
                if (s.codeBg || s.tableBox) {
                    UiDraw.rounded(g, x, y, s.w, s.h, 10, 0xE0101016);
                } else {
                    g.fill(x, y, x + Math.max(1, s.w), y + Math.max(1, s.h), s.color);
                }
                continue;
            }
            if (s.item != null && !s.item.isEmpty()) {
                UiDraw.item(g, s.item, x, y, s.h);
                continue;
            }
            if (s.imageUrl != null) {
                HttpImages.Entry img = HttpImages.get(s.imageUrl);
                if (img != null && img.loc != null) {
                    UiDraw.blitLinear(g, img.loc, x, y, s.w, s.h, img.w, img.h);
                } else {
                    UiDraw.rounded(g, x, y, s.w, s.h, 10, 0xFF2A2A32);
                    String label = img != null && img.failed ? "圖片載入失敗" : "載入圖片…";
                    UiFonts.draw(g, label, x + 10, y + Math.max(0, s.h / 2 - 8),
                            UiFonts.Style.REGULAR, UiTheme.META, UiTheme.TEXT_DIM);
                }
                continue;
            }
            if (s.text != null && !s.text.isEmpty()) {
                if (s.code) {
                    UiDraw.rounded(g, x - 3, y + 1, s.w + 6, s.h - 2, 5, 0xAA101018);
                }
                UiFonts.Style st = s.style != null ? s.style : UiFonts.Style.REGULAR;
                int usePx = s.px > 0 ? s.px : UiTheme.BODY;
                UiFonts.draw(g, s.text, x, y, st, usePx, s.color);
                if (s.url != null) {
                    int underlineY = y + s.h - 5;
                    g.fill(x, underlineY, x + s.w, underlineY + 1, UiTheme.LINK);
                }
            }
        }
    }

    public Hit hit(int originX, int originY, int scroll, double mx, double my) {
        int lx = (int) mx - originX;
        int ly = (int) my - originY + scroll;
        for (int i = spans.size() - 1; i >= 0; i--) {
            Span s = spans.get(i);
            if (lx >= s.x && lx < s.x + s.w && ly >= s.y && ly < s.y + s.h) {
                int sx = originX + s.x;
                int sy = originY + s.y - scroll;
                if (s.url != null && s.url.startsWith("http")) return new Hit(s.url, null, sx, sy, s.w, s.h);
                if (s.item != null) return new Hit(null, s.item, sx, sy, s.w, s.h);
            }
        }
        return null;
    }

    public static void openLink(Screen parent, String url) {
        try {
            URI uri = URI.create(url);
            if (!"https".equalsIgnoreCase(uri.getScheme()) && !"http".equalsIgnoreCase(uri.getScheme())) return;
            ConfirmLinkScreen.confirmLinkNow(parent, uri);
        } catch (Exception ignored) {}
    }
}
