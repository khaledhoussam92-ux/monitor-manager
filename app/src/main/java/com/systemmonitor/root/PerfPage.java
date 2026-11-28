package com.systemmonitor.root;

import android.content.Context;
import android.graphics.Typeface;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.TrafficStats;
import android.os.Build;
import android.os.Environment;
import android.os.StatFs;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.net.Inet4Address;

/** Performance tab: resource tiles + big chart + stat blocks + details. */
final class PerfPage {
    private static final String[][] BLOCKS = {
            {"Usage", "Speed", "Processes", "Threads", "Uptime"},
            {"Used", "Available", "Cached", "Swap used"},
            {"Read", "Write", "Used"},
            {"Received", "Sent"},
            {"GPU memory", "RAM share", "Temperature"},
            {"Level", "Temperature", "Voltage", "Status"}
    };
    private static final String[][] KV = {
            {"Chip", "Device", "Max speed", "Logical cores", "Clusters", "Temperature"},
            {"Total", "Swap (zram)", "GPU memory"},
            {"Capacity", "Used", "Free", "Type"},
            {"Connection", "IPv4 address", "Received since boot", "Sent since boot"},
            {"Model", "Memory type", "GPU load"},
            {"Health", "Technology", "Voltage", "Temperature"}
    };
    private static final String[] NAMES = {"CPU", "Memory", "Storage", "Network", "GPU", "Battery"};
    private static final String[] YLABELS = {
            "% Usage", "Memory usage", "Transfer rate (read ─, write ┄)",
            "Throughput (received ─, sent ┄)", "GPU memory (% of RAM)", "Charge level (%)"
    };

    enum Res {CPU, MEM, DISK, NET, GPU, BATT}

    private static final int NRES = 6;

    private final Context ctx;
    private final Ui.Theme t;
    private final boolean wide;
    private final boolean compact;
    final View root;

    private final Ui.Chart[] mini = new Ui.Chart[NRES];
    private final Ui.Chart[] big = new Ui.Chart[NRES];
    private final LinearLayout[] tiles = new LinearLayout[NRES];
    private final TextView[] tileSub = new TextView[NRES];
    private final TextView[] tileSub2 = new TextView[NRES];
    private Ui.Chart[] coreCharts = new Ui.Chart[0];
    private TextView[] blockVals = new TextView[0];
    private TextView[] kvVals = new TextView[0];

    private final FrameLayout chartHolder;
    private final LinearLayout coreGrid;
    private final TextView coreToggle;
    private final LinearLayout blocks;
    private final LinearLayout kv;
    private final TextView title;
    private final TextView rightName;
    private final TextView yLabel;
    private final TextView yMax;
    private final TextView xLabel;
    private final TextView xMin;
    private final Ui.StackBar memBar;
    private final TextView memBarLabel;
    private final TextView thermalText;

    private Res cur = Res.CPU;
    private boolean perCore;
    private int intervalMs = 2000;
    private final long[] stamps = new long[60];
    private int stampCount;
    private Sampler.Snapshot last;

    PerfPage(Context context, Ui.Theme theme, boolean wide, boolean compact, boolean shortHeight) {
        this.ctx = context;
        this.t = theme;
        this.wide = wide;
        this.compact = compact;
        int[] colors = {theme.cCpu, theme.cMem, theme.cDisk, theme.cNet, theme.cGpu, theme.cBatt};

        LinearLayout tilesRow = new LinearLayout(context);
        tilesRow.setOrientation(wide ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        for (int i = 0; i < NRES; i++) {
            final Res res = Res.values()[i];
            LinearLayout tile = new LinearLayout(context);
            tile.setOrientation(LinearLayout.HORIZONTAL);
            tile.setGravity(android.view.Gravity.CENTER_VERTICAL);
            if (compact) {
                tile.setPadding(dp(8), dp(6), dp(8), dp(6));
            } else {
                tile.setPadding(dp(10), dp(8), dp(12), dp(8));
            }
            tile.setBackground(Ui.pressable(0, t.cardPressed, dp(8)));
            tile.setOnClickListener(v -> select(res));
            mini[i] = new Ui.Chart(context, colors[i], false);
            big[i] = new Ui.Chart(context, colors[i], true);
            if (res == Res.DISK || res == Res.NET) {
                float floor = res == Res.DISK ? 262144.0f : 16384.0f;
                mini[i].setAuto(floor);
                big[i].setAuto(floor);
            } else if (res == Res.GPU) {
                mini[i].setAuto(10.0f);
                big[i].setAuto(10.0f);
            }
            LinearLayout.LayoutParams miniLp = compact
                    ? new LinearLayout.LayoutParams(dp(44), dp(34))
                    : new LinearLayout.LayoutParams(dp(68), dp(44));
            miniLp.rightMargin = dp(compact ? 8 : 12);
            tile.addView(mini[i], miniLp);
            LinearLayout texts = new LinearLayout(context);
            texts.setOrientation(LinearLayout.VERTICAL);
            TextView name = text(compact ? 14 : 15, t.text, true);
            name.setText(NAMES[i]);
            tileSub[i] = text(compact ? 11 : 12, t.text2, false);
            tileSub2[i] = text(compact ? 11 : 12, t.text2, false);
            tileSub[i].setSingleLine();
            tileSub[i].setEllipsize(TextUtils.TruncateAt.END);
            tileSub2[i].setSingleLine();
            tileSub2[i].setEllipsize(TextUtils.TruncateAt.END);
            texts.addView(name);
            texts.addView(tileSub[i]);
            texts.addView(tileSub2[i]);
            tile.addView(texts, new LinearLayout.LayoutParams(wide ? 0 : dp(compact ? 92 : 150), -2, wide ? 1.0f : 0.0f));
            tiles[i] = tile;
            LinearLayout.LayoutParams tileLp = new LinearLayout.LayoutParams(wide ? -1 : -2, -2);
            tileLp.bottomMargin = wide ? dp(4) : 0;
            tileLp.rightMargin = wide ? 0 : dp(4);
            tilesRow.addView(tile, tileLp);
        }

        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(wide ? 20 : 4), dp(compact ? 8 : 4), dp(4), dp(16));
        LinearLayout titleRow = row();
        title = text(compact ? 22 : 28, t.text, false);
        titleRow.addView(title, new LinearLayout.LayoutParams(0, -2, 1.0f));
        rightName = text(compact ? 12 : 14, t.text, false);
        rightName.setGravity(android.view.Gravity.END);
        titleRow.addView(rightName, new LinearLayout.LayoutParams(0, -2, 1.4f));
        content.addView(titleRow);
        LinearLayout yRow = row();
        yLabel = text(12, t.text2, false);
        yMax = text(12, t.text2, false);
        yRow.addView(yLabel, new LinearLayout.LayoutParams(0, -2, 1.0f));
        yRow.addView(yMax);
        LinearLayout.LayoutParams yLp = lp();
        yLp.topMargin = dp(6);
        content.addView(yRow, yLp);
        chartHolder = new FrameLayout(context);
        content.addView(chartHolder, new LinearLayout.LayoutParams(-1, dp(wide ? 300 : shortHeight ? 140 : compact ? 180 : 200)));
        coreGrid = new LinearLayout(context);
        coreGrid.setOrientation(LinearLayout.VERTICAL);
        coreGrid.setVisibility(View.GONE);
        content.addView(coreGrid, lp());
        LinearLayout xRow = row();
        xLabel = text(12, t.text2, false);
        xMin = text(12, t.text2, false);
        xMin.setText("0");
        xRow.addView(xLabel, new LinearLayout.LayoutParams(0, -2, 1.0f));
        coreToggle = text(12, t.accent, true);
        coreToggle.setText("Per-core graph");
        coreToggle.setPadding(dp(10), dp(4), dp(10), dp(4));
        coreToggle.setBackground(Ui.pressable(0, t.cardPressed, dp(6)));
        coreToggle.setOnClickListener(v -> {
            perCore = !perCore;
            showChart();
        });
        xRow.addView(coreToggle);
        xRow.addView(xMin);
        content.addView(xRow);
        memBarLabel = text(12, t.text2, false);
        memBar = new Ui.StackBar(context, t.track);
        LinearLayout.LayoutParams mbLp = lp();
        mbLp.topMargin = dp(12);
        content.addView(memBarLabel, mbLp);
        LinearLayout.LayoutParams mbBarLp = new LinearLayout.LayoutParams(-1, dp(22));
        mbBarLp.topMargin = dp(4);
        content.addView(memBar, mbBarLp);

        LinearLayout statsRow = new LinearLayout(context);
        statsRow.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        blocks = new LinearLayout(context);
        blocks.setOrientation(LinearLayout.VERTICAL);
        kv = new LinearLayout(context);
        kv.setOrientation(LinearLayout.VERTICAL);
        statsRow.addView(blocks, new LinearLayout.LayoutParams(wide ? 0 : -1, -2, wide ? 1.0f : 0.0f));
        LinearLayout.LayoutParams kvLp = new LinearLayout.LayoutParams(wide ? 0 : -1, -2, wide ? 1.0f : 0.0f);
        if (wide) {
            kvLp.leftMargin = dp(24);
        } else {
            kvLp.topMargin = dp(12);
        }
        statsRow.addView(kv, kvLp);
        LinearLayout.LayoutParams statsLp = lp();
        statsLp.topMargin = dp(16);
        content.addView(statsRow, statsLp);
        thermalText = text(12, t.text2, false);
        LinearLayout.LayoutParams thLp = lp();
        thLp.topMargin = dp(12);
        content.addView(thermalText, thLp);

        ScrollView contentScroll = new ScrollView(context);
        if (!shortHeight || wide) {
            contentScroll.addView(content);
        }
        if (wide) {
            LinearLayout rootWide = new LinearLayout(context);
            rootWide.setOrientation(LinearLayout.HORIZONTAL);
            ScrollView tilesScroll = new ScrollView(context);
            tilesScroll.addView(tilesRow);
            rootWide.addView(tilesScroll, new LinearLayout.LayoutParams(dp(260), -1));
            View divider = new View(context);
            divider.setBackgroundColor(t.track);
            rootWide.addView(divider, new LinearLayout.LayoutParams(1, -1));
            rootWide.addView(contentScroll, new LinearLayout.LayoutParams(0, -1, 1.0f));
            root = rootWide;
        } else {
            LinearLayout rootPhone = new LinearLayout(context);
            rootPhone.setOrientation(LinearLayout.VERTICAL);
            HorizontalScrollView hScroll = new HorizontalScrollView(context);
            hScroll.setHorizontalScrollBarEnabled(false);
            hScroll.addView(tilesRow);
            if (shortHeight) {
                rootPhone.addView(hScroll, lp());
                rootPhone.addView(content, lp());
                ScrollView all = new ScrollView(context);
                all.addView(rootPhone);
                root = all;
            } else {
                rootPhone.addView(hScroll, lp());
                rootPhone.addView(contentScroll, new LinearLayout.LayoutParams(-1, 0, 1.0f));
                root = rootPhone;
            }
        }
        select(Res.CPU);
    }

    void setInterval(int ms) {
        intervalMs = ms;
    }

    Res current() {
        return cur;
    }

    void select(Res res) {
        cur = res;
        for (int i = 0; i < NRES; i++) {
            tiles[i].setBackground(Ui.pressable(
                    Res.values()[i] == res ? t.card : 0, t.cardPressed, dp(8)));
        }
        title.setText(NAMES[res.ordinal()]);
        yLabel.setText(YLABELS[res.ordinal()]);
        coreToggle.setVisibility(res == Res.CPU ? View.VISIBLE : View.GONE);
        boolean mem = res == Res.MEM;
        memBar.setVisibility(mem ? View.VISIBLE : View.GONE);
        memBarLabel.setVisibility(mem ? View.VISIBLE : View.GONE);
        thermalText.setVisibility(res == Res.CPU ? View.VISIBLE : View.GONE);
        buildStats();
        showChart();
        if (last != null) {
            fill(last);
        }
    }

    private void showChart() {
        boolean cores = cur == Res.CPU && perCore && coreCharts.length > 0;
        chartHolder.setVisibility(cores ? View.GONE : View.VISIBLE);
        coreGrid.setVisibility(cores ? View.VISIBLE : View.GONE);
        if (!cores) {
            chartHolder.removeAllViews();
            chartHolder.addView(big[cur.ordinal()], new FrameLayout.LayoutParams(-1, -1));
        }
    }

    private void ensureCores(int n) {
        if (coreCharts.length == n) {
            return;
        }
        coreCharts = new Ui.Chart[n];
        coreGrid.removeAllViews();
        int perRow = wide ? 4 : 2;
        LinearLayout row = null;
        for (int i = 0; i < n; i++) {
            if (i % perRow == 0) {
                row = row();
                LinearLayout.LayoutParams rlp = lp();
                rlp.bottomMargin = dp(6);
                coreGrid.addView(row, rlp);
            }
            coreCharts[i] = new Ui.Chart(ctx, t.cCpu, true);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, dp(70), 1.0f);
            if (i % perRow > 0) {
                clp.leftMargin = dp(6);
            }
            row.addView(coreCharts[i], clp);
        }
        if (cur == Res.CPU) {
            showChart();
        }
    }

    private void buildStats() {
        blocks.removeAllViews();
        kv.removeAllViews();
        String[] blockNames = BLOCKS[cur.ordinal()];
        blockVals = new TextView[blockNames.length];
        LinearLayout row = null;
        for (int i = 0; i < blockNames.length; i++) {
            if (i % 3 == 0) {
                row = row();
                row.setGravity(android.view.Gravity.TOP);
                LinearLayout.LayoutParams rlp = lp();
                rlp.bottomMargin = dp(10);
                blocks.addView(row, rlp);
            }
            LinearLayout cell = new LinearLayout(ctx);
            cell.setOrientation(LinearLayout.VERTICAL);
            TextView label = text(12, t.text2, false);
            label.setText(blockNames[i]);
            blockVals[i] = text(22, t.text, false);
            blockVals[i].setMaxLines(1);
            blockVals[i].setAutoSizeTextTypeUniformWithConfiguration(12, 22, 1, 2);
            cell.addView(label);
            cell.addView(blockVals[i], new LinearLayout.LayoutParams(-1, dp(32)));
            row.addView(cell, new LinearLayout.LayoutParams(0, -2, 1.0f));
        }
        int rem = blockNames.length % 3;
        if (rem != 0 && row != null) {
            while (rem < 3) {
                row.addView(new View(ctx), new LinearLayout.LayoutParams(0, 1, 1.0f));
                rem++;
            }
        }
        String[] kvNames = KV[cur.ordinal()];
        kvVals = new TextView[kvNames.length];
        for (int i = 0; i < kvNames.length; i++) {
            LinearLayout r = row();
            r.setGravity(android.view.Gravity.TOP);
            TextView label = text(13, t.text2, false);
            label.setText(kvNames[i] + ":");
            kvVals[i] = text(13, t.text, false);
            r.addView(label, new LinearLayout.LayoutParams(dp(150), -2));
            r.addView(kvVals[i], new LinearLayout.LayoutParams(0, -2, 1.0f));
            LinearLayout.LayoutParams rlp = lp();
            rlp.bottomMargin = dp(4);
            kv.addView(r, rlp);
        }
    }

    private void updateXLabel() {
        if (stampCount < 2) {
            xLabel.setText("");
            return;
        }
        long span = stamps[(stampCount - 1) % 60] - stamps[Math.max(0, stampCount - 60) % 60];
        xLabel.setText(Math.max(1, Math.round(span / 1000.0f)) + " seconds");
    }

    void update(Sampler.Snapshot s) {
        last = s;
        long now = SystemClock.elapsedRealtime();
        if (stampCount > 0 && now - stamps[(stampCount - 1) % 60] > Math.max(intervalMs, 1000) * 3L) {
            stampCount = 0;
        }
        stamps[stampCount % 60] = now;
        stampCount++;
        updateXLabel();

        long usedKb = s.memTotalKb - s.memAvailKb;
        float memPct = s.memTotalKb > 0 ? (usedKb * 100.0f) / s.memTotalKb : 0.0f;
        float gpuPct = (s.memTotalKb <= 0 || s.gpuMemKb < 0) ? 0.0f : (s.gpuMemKb * 100.0f) / s.memTotalKb;
        boolean hasProcs = s.procs != null;
        if (s.cpuValid) {
            push(Res.CPU, s.cpuTotal, Float.NaN);
        }
        push(Res.MEM, memPct, Float.NaN);
        if (s.diskReadBps >= 0) {
            push(Res.DISK, s.diskReadBps, s.diskWriteBps);
        }
        if (s.netRxBps >= 0) {
            push(Res.NET, s.netRxBps, s.netTxBps);
        }
        if (s.gpuMemKb >= 0) {
            push(Res.GPU, gpuPct, Float.NaN);
        }
        if (s.battLevel >= 0) {
            push(Res.BATT, s.battLevel, Float.NaN);
        }
        if (s.corePct != null) {
            ensureCores(s.corePct.length);
            for (int i = 0; i < s.corePct.length; i++) {
                coreCharts[i].push(s.corePct[i]);
            }
        }

        String needRoot = "Needs root";
        tileSub[0].setText(s.cpuValid ? Ui.pct(s.cpuTotal) + "  " + Ui.ghz(s.cpuFreqKhz) : hasProcs ? "–" : needRoot);
        tileSub2[0].setText(s.cpuTemp >= 0 ? Ui.degC(s.cpuTemp) : "");
        tileSub[1].setText(Ui.gb(usedKb) + " / " + Ui.gb(s.memTotalKb));
        tileSub2[1].setText(String.format(Ui.US, "%.0f%%", memPct));
        tileSub[2].setText(s.diskReadBps >= 0 ? "R: " + Ui.rateFull(s.diskReadBps) : hasProcs ? "–" : needRoot);
        tileSub2[2].setText(s.diskWriteBps >= 0 ? "W: " + Ui.rateFull(s.diskWriteBps) : "");
        tileSub[3].setText(s.netTxBps >= 0 ? "↑ " + Ui.rateFull(s.netTxBps) : "–");
        tileSub2[3].setText(s.netRxBps >= 0 ? "↓ " + Ui.rateFull(s.netRxBps) : "");
        tileSub[4].setText(s.gpuModel != null ? s.gpuModel : hasProcs ? "–" : needRoot);
        String gpuSub = "";
        if (s.gpuBusyPct >= 0) {
            gpuSub = Ui.pct(s.gpuBusyPct) + " load";
        } else if (s.gpuMemKb >= 0) {
            gpuSub = String.format(Ui.US, "%.1f%% RAM", gpuPct);
        }
        if (s.gpuTemp >= 0) {
            gpuSub += (gpuSub.isEmpty() ? "" : " · ") + Ui.degC(s.gpuTemp);
        }
        tileSub2[4].setText(gpuSub);
        tileSub[5].setText(s.battLevel >= 0 ? s.battLevel + "%" : "–");
        tileSub2[5].setText(s.battStatus + (s.battTempC >= 0 ? " · " + Ui.degC(s.battTempC) : ""));
        fill(s);
    }

    private void push(Res res, float v, float v2) {
        mini[res.ordinal()].push(v, v2);
        big[res.ordinal()].push(v, v2);
    }

    private void fill(Sampler.Snapshot s) {
        Ui.Chart chart = big[cur.ordinal()];
        long usedKb = s.memTotalKb - s.memAvailKb;
        switch (cur) {
            case CPU: {
                rightName.setText(s.socName != null ? s.socName.replaceFirst(" \\(.*\\)$", "") : "");
                yMax.setText("100%");
                set(blockVals, 0, s.cpuValid ? Ui.pct(s.cpuTotal) : "–");
                set(blockVals, 1, Ui.ghz(s.cpuFreqKhz));
                set(blockVals, 2, s.procCount > 0 ? String.valueOf(s.procCount) : "–");
                set(blockVals, 3, s.threadCount > 0 ? String.valueOf(s.threadCount) : "–");
                set(blockVals, 4, Ui.uptime(SystemClock.elapsedRealtime()));
                set(kvVals, 0, s.socName != null ? s.socName : "–");
                set(kvVals, 1, s.deviceName != null ? s.deviceName : Build.MODEL);
                set(kvVals, 2, s.coreMaxKhz != null ? Ui.ghz(max(s.coreMaxKhz)) : "–");
                set(kvVals, 3, String.valueOf(s.ncpu > 0 ? s.ncpu : Runtime.getRuntime().availableProcessors()));
                set(kvVals, 4, clusters(s.coreMaxKhz));
                set(kvVals, 5, s.cpuTemp >= 0 ? Ui.degC(s.cpuTemp) : "–");
                thermalText.setText(thermalSummary(s));
                break;
            }
            case MEM: {
                rightName.setText(Ui.gb(s.memTotalKb));
                yMax.setText(Ui.gb(s.memTotalKb));
                long cached = Math.max(0L, Math.min(s.memAvailKb, s.memCachedKb + s.memBuffersKb));
                long free = Math.max(0L, s.memAvailKb - cached);
                float total = Math.max(1L, s.memTotalKb);
                memBar.set(new float[]{usedKb / total, cached / total, free / total},
                        new int[]{t.cMem, (t.cMem & 0xFFFFFF) | 0x66000000, t.track});
                memBarLabel.setText("Composition: used " + Ui.gb(usedKb) + " · cached " + Ui.gb(cached) + " · free " + Ui.gb(free));
                set(blockVals, 0, Ui.gb(usedKb));
                set(blockVals, 1, Ui.gb(s.memAvailKb));
                set(blockVals, 2, Ui.gb(cached));
                set(blockVals, 3, Ui.gb(s.swapTotalKb - s.swapFreeKb));
                set(kvVals, 0, Ui.gb(s.memTotalKb));
                set(kvVals, 1, Ui.gb(s.swapTotalKb));
                set(kvVals, 2, s.gpuMemKb >= 0 ? Ui.mem(s.gpuMemKb) + " (part of RAM)" : "–");
                break;
            }
            case DISK: {
                rightName.setText("Internal storage");
                yMax.setText(Ui.rateFull(chart.max()));
                set(blockVals, 0, Ui.rateFull(Math.max(0.0f, s.diskReadBps)));
                set(blockVals, 1, Ui.rateFull(Math.max(0.0f, s.diskWriteBps)));
                try {
                    StatFs fs = new StatFs(Environment.getDataDirectory().getPath());
                    long totalB = fs.getTotalBytes();
                    long availB = fs.getAvailableBytes();
                    long usedB = totalB - availB;
                    set(blockVals, 2, String.format(Ui.US, "%.0f%%", (usedB * 100.0d) / Math.max(1L, totalB)));
                    set(kvVals, 0, Ui.bytesFull(totalB));
                    set(kvVals, 1, Ui.bytesFull(usedB));
                    set(kvVals, 2, Ui.bytesFull(availB));
                } catch (Exception e) {
                    set(blockVals, 2, "–");
                }
                set(kvVals, 3, "Internal flash (UFS)");
                break;
            }
            case NET: {
                yMax.setText(Ui.rateFull(chart.max()));
                set(blockVals, 0, Ui.rateFull(Math.max(0.0f, s.netRxBps)));
                set(blockVals, 1, Ui.rateFull(Math.max(0.0f, s.netTxBps)));
                String conn = "Not connected";
                String ip = "–";
                try {
                    ConnectivityManager cm = ctx.getSystemService(ConnectivityManager.class);
                    Network active = cm != null ? cm.getActiveNetwork() : null;
                    NetworkCapabilities caps = active != null ? cm.getNetworkCapabilities(active) : null;
                    if (caps != null) {
                        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                            conn = "Wi-Fi";
                        } else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
                            conn = "Cellular";
                        } else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
                            conn = "Ethernet";
                        } else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                            conn = "VPN";
                        } else {
                            conn = "Other";
                        }
                    }
                    LinkProperties lp = active != null ? cm.getLinkProperties(active) : null;
                    if (lp != null) {
                        for (LinkAddress la : lp.getLinkAddresses()) {
                            if (la.getAddress() instanceof Inet4Address) {
                                ip = la.getAddress().getHostAddress();
                                break;
                            }
                        }
                    }
                } catch (Exception ignored) {
                }
                rightName.setText(conn);
                set(kvVals, 0, conn);
                set(kvVals, 1, ip);
                long rx = TrafficStats.getTotalRxBytes();
                long tx = TrafficStats.getTotalTxBytes();
                set(kvVals, 2, rx == -1 ? "–" : Ui.bytesFull(rx));
                set(kvVals, 3, tx == -1 ? "–" : Ui.bytesFull(tx));
                break;
            }
            case GPU: {
                rightName.setText(s.gpuModel != null ? s.gpuModel : "");
                yMax.setText(String.format(Ui.US, "%.0f%%", chart.max()));
                float total = Math.max(1L, s.memTotalKb);
                set(blockVals, 0, s.gpuMemKb >= 0 ? Ui.mem(s.gpuMemKb) : "–");
                set(blockVals, 1, s.gpuMemKb >= 0 ? String.format(Ui.US, "%.1f%%", (s.gpuMemKb * 100.0f) / total) : "–");
                set(blockVals, 2, s.gpuTemp >= 0 ? Ui.degC(s.gpuTemp) : "–");
                set(kvVals, 0, s.gpuModel != null ? s.gpuModel : "–");
                set(kvVals, 1, "Shared with RAM (unified)");
                set(kvVals, 2, s.gpuBusyPct >= 0 ? Ui.pct(s.gpuBusyPct) : "Not readable on this device");
                break;
            }
            case BATT: {
                rightName.setText(s.battStatus);
                yMax.setText("100%");
                set(blockVals, 0, s.battLevel >= 0 ? s.battLevel + "%" : "–");
                set(blockVals, 1, s.battTempC >= 0 ? Ui.degC(s.battTempC) : "–");
                set(blockVals, 2, s.battVoltageMv > 0 ? String.format(Ui.US, "%.2f V", s.battVoltageMv / 1000.0f) : "–");
                set(blockVals, 3, s.battStatus);
                set(kvVals, 0, s.battHealth);
                set(kvVals, 1, s.battTech.isEmpty() ? "–" : s.battTech);
                set(kvVals, 2, s.battVoltageMv > 0 ? s.battVoltageMv + " mV" : "–");
                set(kvVals, 3, s.battTempC >= 0 ? Ui.degC(s.battTempC) : "–");
                break;
            }
        }
    }

    private static String thermalSummary(Sampler.Snapshot s) {
        if (s.thermalZones == null || s.thermalZones.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder("Thermal zones: ");
        int shown = 0;
        for (String[] z : s.thermalZones) {
            if (shown > 0) {
                sb.append(" · ");
            }
            sb.append(z[0]).append(' ').append(z[1]).append("°");
            shown++;
            if (shown >= 12) {
                sb.append(" …");
                break;
            }
        }
        return sb.toString();
    }

    private static void set(TextView[] arr, int i, String v) {
        if (i < arr.length) {
            arr[i].setText(v);
        }
    }

    private static long max(long[] arr) {
        long m = 0;
        for (long v : arr) {
            m = Math.max(m, v);
        }
        return m;
    }

    private static String clusters(long[] freqs) {
        if (freqs == null || freqs.length == 0) {
            return "–";
        }
        StringBuilder sb = new StringBuilder();
        int i = 0;
        while (i < freqs.length) {
            int j = i;
            while (j < freqs.length && freqs[j] == freqs[i]) {
                j++;
            }
            if (sb.length() > 0) {
                sb.append(" + ");
            }
            sb.append(j - i).append(" × ").append(Ui.ghz(freqs[i]));
            i = j;
        }
        return sb.toString();
    }

    private int dp(float v) {
        return Ui.dp(ctx, v);
    }

    private LinearLayout row() {
        LinearLayout l = new LinearLayout(ctx);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(android.view.Gravity.CENTER_VERTICAL);
        return l;
    }

    private LinearLayout.LayoutParams lp() {
        return new LinearLayout.LayoutParams(-1, -2);
    }

    private TextView text(int sizeSp, int color, boolean bold) {
        TextView tv = new TextView(ctx);
        tv.setTextSize(sizeSp);
        tv.setTextColor(color);
        if (bold) {
            tv.setTypeface(Typeface.DEFAULT_BOLD);
        }
        return tv;
    }
}
