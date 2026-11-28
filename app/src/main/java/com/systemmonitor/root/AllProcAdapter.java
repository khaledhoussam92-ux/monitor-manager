package com.systemmonitor.root;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * Raw (ungrouped) process rows for the "All processes" page: safety dot,
 * name, pid/uid/system/state, memory, CPU, and a per-process Stop button
 * (green = safe, amber = caution, hidden = protected).
 */
final class AllProcAdapter extends BaseAdapter {
    interface StopListener {
        void onStop(ProcInfo p, Safety.Level level);
    }

    static final class Item {
        final ProcInfo p;
        final Safety.Level level;

        Item(ProcInfo p, Safety.Level level) {
            this.p = p;
            this.level = level;
        }
    }

    private final Context ctx;
    private final Apps apps;
    private final Ui.Theme t;
    private final boolean compact;
    private final StopListener stopListener;
    private final List<Item> items = new ArrayList<>();

    AllProcAdapter(Context context, Apps apps, Ui.Theme theme, boolean compact, StopListener stopListener) {
        this.ctx = context;
        this.apps = apps;
        this.t = theme;
        this.compact = compact;
        this.stopListener = stopListener;
    }

    void set(List<Item> newItems) {
        items.clear();
        items.addAll(newItems);
        notifyDataSetChanged();
    }

    @Override
    public int getCount() {
        return items.size();
    }

    @Override
    public Item getItem(int i) {
        return items.get(i);
    }

    @Override
    public long getItemId(int i) {
        return items.get(i).p.pid;
    }

    private static final class H {
        View dot;
        ImageView icon;
        TextView title;
        TextView sub;
        TextView mem;
        TextView cpu;
        TextView stop;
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
            row.setGravity(Gravity.CENTER_VERTICAL);
            int padH = dp(compact ? 10 : 14);
            row.setPadding(padH, dp(8), padH, dp(8));
            row.setBackground(Ui.pressable(0, t.cardPressed, 0));
            h.dot = new View(ctx);
            LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(9), dp(9));
            dotLp.rightMargin = dp(8);
            row.addView(h.dot, dotLp);
            h.icon = new ImageView(ctx);
            int iconPx = dp(compact ? 26 : 32);
            LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(iconPx, iconPx);
            iconLp.rightMargin = dp(compact ? 8 : 10);
            row.addView(h.icon, iconLp);
            LinearLayout texts = new LinearLayout(ctx);
            texts.setOrientation(LinearLayout.VERTICAL);
            h.title = new TextView(ctx);
            h.title.setTextColor(t.text);
            h.title.setTextSize(compact ? 13 : 14);
            h.title.setTypeface(Typeface.DEFAULT_BOLD);
            h.title.setSingleLine();
            h.title.setEllipsize(TextUtils.TruncateAt.END);
            h.sub = new TextView(ctx);
            h.sub.setTextColor(t.text2);
            h.sub.setTextSize(11);
            h.sub.setSingleLine();
            h.sub.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            texts.addView(h.title);
            texts.addView(h.sub);
            row.addView(texts, new LinearLayout.LayoutParams(0, -2, 1.0f));
            h.mem = col(compact ? 12 : 13, t.text, true);
            row.addView(h.mem, new LinearLayout.LayoutParams(dp(compact ? 64 : 84), -2));
            h.cpu = col(compact ? 12 : 13, t.text2, false);
            row.addView(h.cpu, new LinearLayout.LayoutParams(dp(compact ? 46 : 56), -2));
            h.stop = new TextView(ctx);
            h.stop.setText("Stop");
            h.stop.setTextSize(12);
            h.stop.setGravity(Gravity.CENTER);
            h.stop.setPadding(dp(10), dp(6), dp(10), dp(6));
            LinearLayout.LayoutParams stopLp = new LinearLayout.LayoutParams(dp(compact ? 54 : 62), -2);
            stopLp.leftMargin = dp(6);
            row.addView(h.stop, stopLp);
            row.setTag(h);
            view = row;
        } else {
            h = (H) convert.getTag();
            view = convert;
        }

        Item item = items.get(i);
        ProcInfo p = item.p;

        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        dotBg.setColor(item.level == Safety.Level.SAFE ? t.ok
                : item.level == Safety.Level.CAUTION ? t.warn : t.track);
        h.dot.setBackground(dotBg);

        Drawable icon = p.pkg != null ? apps.icon(p.pkg) : null;
        if (icon != null) {
            h.icon.setImageDrawable(icon);
            h.icon.setBackground(null);
        } else {
            h.icon.setImageDrawable(null);
            GradientDrawable oval = new GradientDrawable();
            oval.setShape(GradientDrawable.OVAL);
            oval.setColor(p.isApp() ? t.accentSoft : t.track);
            h.icon.setBackground(oval);
        }

        h.title.setText(p.name);
        StringBuilder sb = new StringBuilder();
        sb.append("pid ").append(p.pid).append(" · uid ").append(p.uid)
                .append(" · ").append(Safety.isSystem(p) ? "System" : "User");
        String ol = ProcInfo.oomLabel(p.oom);
        if (!ol.isEmpty()) {
            sb.append(" · ").append(ol);
        }
        h.sub.setText(sb.toString());

        h.mem.setText(Ui.mem(p.memKb()));
        h.mem.setTextColor(p.pssKb >= 0 ? t.text : t.text2);
        h.cpu.setText(Ui.pct(p.cpu));
        h.cpu.setTextColor(p.cpu >= 50.0f ? t.danger : (p.cpu >= 10.0f ? t.warn : t.text2));

        if (item.level == Safety.Level.PROTECTED) {
            h.stop.setVisibility(View.INVISIBLE);
            h.stop.setOnClickListener(null);
        } else {
            h.stop.setVisibility(View.VISIBLE);
            boolean safe = item.level == Safety.Level.SAFE;
            h.stop.setTextColor(safe ? t.ok : t.warn);
            h.stop.setBackground(Ui.pressable(t.chip, t.cardPressed, dp(8)));
            h.stop.setOnClickListener(v -> stopListener.onStop(p, item.level));
        }
        return view;
    }

    private TextView col(int sizeSp, int color, boolean bold) {
        TextView tv = new TextView(ctx);
        tv.setTextColor(color);
        tv.setTextSize(sizeSp);
        tv.setTypeface(Typeface.MONOSPACE, bold ? Typeface.BOLD : Typeface.NORMAL);
        tv.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        tv.setSingleLine();
        return tv;
    }
}
