package com.systemmonitor.root;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** Process list rows: app groups (expandable) and single/child processes. */
final class ProcAdapter extends BaseAdapter {
    private final Context ctx;
    private final Apps apps;
    private final Ui.Theme t;
    private final boolean compact;
    private final List<Row> rows = new ArrayList<>();
    private boolean showNet;

    ProcAdapter(Context context, Apps apps, Ui.Theme theme, boolean compact) {
        this.ctx = context;
        this.apps = apps;
        this.t = theme;
        this.compact = compact;
    }

    static final class Group {
        String pkg;
        int uid;
        final List<ProcInfo> procs = new ArrayList<>();
        String oom;
        private int bestRank = 99;

        void add(ProcInfo p) {
            procs.add(p);
            int r = ProcInfo.oomRank(p.oom);
            if (r < bestRank) {
                bestRank = r;
                oom = p.oom;
            }
        }

        long memKb() {
            long s = 0;
            for (ProcInfo p : procs) {
                s += p.memKb();
            }
            return s;
        }

        long gpuKb() {
            long s = 0;
            for (ProcInfo p : procs) {
                if (p.gpuKb > 0) {
                    s += p.gpuKb;
                }
            }
            return s;
        }

        float cpu() {
            float s = 0;
            for (ProcInfo p : procs) {
                s += p.cpu;
            }
            return s;
        }

        long netBytes() {
            long rx = -1;
            long tx = 0;
            for (ProcInfo p : procs) {
                if (p.rxBytes >= 0) {
                    rx = Math.max(rx, p.rxBytes);
                    tx = Math.max(tx, p.txBytes);
                }
            }
            return rx < 0 ? -1 : rx + Math.max(0, tx);
        }
    }

    static final class Row {
        final ProcInfo p;
        final Group g;
        final boolean child;
        boolean expanded;

        Row(ProcInfo p, Group g, boolean child) {
            this.p = p;
            this.g = g;
            this.child = child;
        }

        long memKb() {
            return g != null ? g.memKb() : p.memKb();
        }

        long gpuKb() {
            return g != null ? g.gpuKb() : Math.max(0, p.gpuKb);
        }

        float cpu() {
            return g != null ? g.cpu() : p.cpu;
        }

        long netBytes() {
            return g != null ? g.netBytes() : p.netBytes();
        }
    }

    void set(List<Row> newRows, boolean netOk) {
        rows.clear();
        rows.addAll(newRows);
        showNet = netOk;
        notifyDataSetChanged();
    }

    @Override
    public int getCount() {
        return rows.size();
    }

    @Override
    public Row getItem(int i) {
        return rows.get(i);
    }

    @Override
    public long getItemId(int i) {
        Row r = rows.get(i);
        return r.p != null ? r.p.pid : -1L - (r.g.pkg.hashCode() & 0xFFFFFFFFL);
    }

    private static final class H {
        LinearLayout row;
        int padLeft;
        TextView chev;
        ImageView icon;
        TextView title;
        TextView sub;
        TextView mem;
        TextView gpu;
        TextView net;
        TextView cpu;
    }

    private int dp(float v) {
        return Ui.dp(ctx, v);
    }

    @Override
    public View getView(int i, View convert, ViewGroup parent) {
        H h;
        View view;
        if (convert == null) {
            h = new H();
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            int padH = dp(compact ? 10 : 14);
            int padV = dp(9);
            row.setPadding(padH, padV, padH, padV);
            row.setBackground(Ui.pressable(0, t.cardPressed, 0));
            h.row = row;
            h.padLeft = padH;
            h.chev = new TextView(ctx);
            h.chev.setTextColor(t.text2);
            h.chev.setTextSize(12);
            h.chev.setGravity(android.view.Gravity.CENTER);
            row.addView(h.chev, new LinearLayout.LayoutParams(dp(compact ? 14 : 18), -2));
            h.icon = new ImageView(ctx);
            int iconPx = dp(compact ? 30 : 36);
            LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(iconPx, iconPx);
            iconLp.rightMargin = dp(compact ? 8 : 12);
            row.addView(h.icon, iconLp);
            LinearLayout texts = new LinearLayout(ctx);
            texts.setOrientation(LinearLayout.VERTICAL);
            h.title = new TextView(ctx);
            h.title.setTextColor(t.text);
            h.title.setTextSize(15);
            h.title.setTypeface(Typeface.DEFAULT_BOLD);
            h.title.setSingleLine();
            h.title.setEllipsize(TextUtils.TruncateAt.END);
            h.sub = new TextView(ctx);
            h.sub.setTextColor(t.text2);
            h.sub.setTextSize(12);
            h.sub.setSingleLine();
            h.sub.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            texts.addView(h.title);
            texts.addView(h.sub);
            row.addView(texts, new LinearLayout.LayoutParams(0, -2, 1.0f));
            h.mem = col(14, t.text, true);
            row.addView(h.mem, colLp(compact ? 74 : 92));
            h.gpu = col(14, t.text2, false);
            row.addView(h.gpu, colLp(84));
            if (compact) {
                h.gpu.setVisibility(View.GONE);
            }
            h.net = col(13, t.text2, false);
            row.addView(h.net, colLp(84));
            h.cpu = col(14, t.text2, false);
            row.addView(h.cpu, colLp(compact ? 56 : 64));
            if (compact) {
                h.title.setTextSize(14);
                h.mem.setTextSize(13);
                h.cpu.setTextSize(13);
            }
            row.setTag(h);
            view = row;
        } else {
            h = (H) convert.getTag();
            view = convert;
        }

        Row row = rows.get(i);
        ProcInfo p = row.p;
        String pkg = row.g != null ? row.g.pkg : p.pkg;
        String label;
        Drawable icon = null;
        if (pkg != null) {
            label = apps.label(pkg);
            icon = apps.icon(pkg);
        } else {
            label = p.name;
        }
        int indent = row.child ? dp(compact ? 28 : 40) : 0;
        h.row.setPadding(h.padLeft + indent, h.row.getPaddingTop(), h.padLeft, h.row.getPaddingBottom());
        h.chev.setVisibility(row.g != null ? View.VISIBLE : (row.child ? View.GONE : View.INVISIBLE));
        h.chev.setText(row.expanded ? "▾" : "▸");
        h.icon.setVisibility(row.child ? View.GONE : View.VISIBLE);
        h.title.setTypeface(row.child ? Typeface.DEFAULT : Typeface.DEFAULT_BOLD);
        h.title.setTextSize(row.child ? 14 : 15);
        if (row.child) {
            h.title.setText(p.name);
        } else {
            h.title.setText(label);
            if (icon != null) {
                h.icon.setImageDrawable(icon);
                h.icon.setBackground(null);
            } else {
                h.icon.setImageDrawable(null);
                GradientDrawable oval = new GradientDrawable();
                oval.setShape(GradientDrawable.OVAL);
                oval.setColor(p == null || !p.isApp() ? t.track : t.accentSoft);
                h.icon.setBackground(oval);
            }
        }
        StringBuilder sb = new StringBuilder();
        if (row.g != null) {
            sb.append(row.g.procs.size()).append(" processes");
            String ol = ProcInfo.oomLabel(row.g.oom);
            if (!ol.isEmpty()) {
                sb.append(" · ").append(ol);
            }
            sb.append(" · ").append(row.g.pkg);
        } else {
            if (!row.child && p.pkg != null && !p.name.equals(label)) {
                sb.append(p.name).append(" · ");
            }
            sb.append("pid ").append(p.pid);
            String ol = ProcInfo.oomLabel(p.oom);
            if (!ol.isEmpty()) {
                sb.append(" · ").append(ol);
            }
        }
        h.sub.setText(sb.toString());
        h.mem.setText(Ui.mem(row.memKb()));
        h.mem.setTextColor(row.g != null || p.pssKb >= 0 ? t.text : t.text2);
        long gpuKb = row.gpuKb();
        h.gpu.setText(gpuKb > 0 ? Ui.mem(gpuKb) : "–");
        h.gpu.setTextColor(gpuKb >= 102400 ? t.text : t.text2);
        h.net.setVisibility(showNet && !compact ? View.VISIBLE : View.GONE);
        boolean netRow = !row.child && (row.g != null || p.isApp());
        long netBytes = netRow ? row.netBytes() : -1L;
        h.net.setText(netRow ? Ui.bytes(netBytes) : "");
        h.net.setTextColor(netBytes >= 52428800 ? t.text : t.text2);
        float cpu = row.cpu();
        h.cpu.setText(Ui.pct(cpu));
        h.cpu.setTextColor(cpu >= 50.0f ? t.danger : (cpu >= 10.0f ? t.warn : t.text2));
        return view;
    }

    private TextView col(int sizeSp, int color, boolean bold) {
        TextView tv = new TextView(ctx);
        tv.setTextColor(color);
        tv.setTextSize(sizeSp);
        tv.setTypeface(Typeface.MONOSPACE, bold ? Typeface.BOLD : Typeface.NORMAL);
        tv.setGravity(android.view.Gravity.END | android.view.Gravity.CENTER_VERTICAL);
        tv.setSingleLine();
        return tv;
    }

    private LinearLayout.LayoutParams colLp(int widthDp) {
        return new LinearLayout.LayoutParams(dp(widthDp), -2);
    }
}
