package com.systemmonitor.root;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * "All processes" page: every running process in one raw list, marked
 * System/User and classified Safe / Caution / Protected (see Safety).
 * One big button stops only the Safe ones; each row has its own Stop
 * button (one tap for Safe, confirm for Caution, none for Protected).
 */
final class AllProcsPage implements AllProcAdapter.StopListener {
    interface Host {
        /** Ask the sampler for a fresh sample (after stops). */
        void onAllProcsChanged();

        void toast(String msg);
    }

    enum Filter {ALL, SYSTEM, USER, SAFE}

    enum Sort {MEM, CPU, NAME}

    private static final long CTX_REFRESH_MS = 15000;
    private static final long MEASURE_WAIT_MS = 1200;

    final View root;

    private final Context ctx;
    private final Ui.Theme t;
    private final boolean compact;
    private final Apps apps;
    private final Host host;
    private final Handler main = new Handler(Looper.getMainLooper());

    private final TextView stopSafeBtn;
    private final TextView[] chips = new TextView[4];
    private final TextView countView;
    private final TextView lName, lMem, lCpu;
    private final AllProcAdapter adapter;
    private final View emptyBox;
    private final TextView emptyText;
    private final ProgressBar emptySpin;

    private List<ProcInfo> procs;
    private Shell.State shell = Shell.State.NONE;
    private Filter filter = Filter.ALL;
    private Sort sort = Sort.MEM;

    // Classification context (locked/media refreshed off-thread).
    private volatile Set<String> lockedPkgs = Collections.emptySet();
    private volatile Set<String> mediaPkgs = Collections.emptySet();
    private volatile String homePkg;
    private volatile long ctxAt;
    private volatile boolean ctxRunning;
    private volatile boolean stopping;

    AllProcsPage(Context context, Ui.Theme theme, boolean compact, Apps apps, Host host) {
        this.ctx = context;
        this.t = theme;
        this.compact = compact;
        this.apps = apps;
        this.host = host;

        LinearLayout col = new LinearLayout(context);
        col.setOrientation(LinearLayout.VERTICAL);
        // No own padding: the host Processes tab provides it.
        col.setPadding(0, 0, 0, 0);

        // Big "stop safe" button
        stopSafeBtn = new TextView(context);
        stopSafeBtn.setTextSize(14);
        stopSafeBtn.setTypeface(Typeface.DEFAULT_BOLD);
        stopSafeBtn.setTextColor(-1);
        stopSafeBtn.setGravity(Gravity.CENTER);
        stopSafeBtn.setPadding(dp(12), dp(11), dp(12), dp(11));
        stopSafeBtn.setBackground(Ui.pressable(t.ok, t.cardPressed, dp(8)));
        stopSafeBtn.setOnClickListener(v -> stopSafe());
        col.addView(stopSafeBtn, lp());

        TextView hint = text(11, t.text2, false);
        hint.setText("Green = safe to stop · Amber = may restart or lose work · Grey = protected");
        LinearLayout.LayoutParams hintLp = lp();
        hintLp.topMargin = dp(6);
        col.addView(hint, hintLp);

        // Filter chips
        LinearLayout chipsRow = row();
        String[] names = {"All", "System", "User", "Safe only"};
        for (int i = 0; i < 4; i++) {
            final Filter f = Filter.values()[i];
            chips[i] = chip(names[i], v -> {
                filter = f;
                syncChips();
                render();
            });
            LinearLayout.LayoutParams clp = chipLp();
            if (compact) {
                clp.width = 0;
                clp.weight = 1.0f;
                if (i == 0) {
                    clp.leftMargin = 0;
                }
            }
            chipsRow.addView(chips[i], clp);
        }
        LinearLayout.LayoutParams chipsLp = lp();
        chipsLp.topMargin = dp(8);
        col.addView(chipsRow, chipsLp);
        syncChips();

        // Header: summary + sortable columns
        LinearLayout head = row();
        head.setGravity(Gravity.BOTTOM);
        int pad = dp(compact ? 10 : 14);
        head.setPadding(pad, dp(10), pad, dp(6));
        LinearLayout nameCol = new LinearLayout(context);
        nameCol.setOrientation(LinearLayout.VERTICAL);
        nameCol.setBackground(Ui.pressable(0, t.cardPressed, dp(6)));
        nameCol.setOnClickListener(v -> {
            sort = Sort.NAME;
            syncSort();
            render();
        });
        countView = text(12, t.text2, false);
        lName = text(12, t.text2, true);
        lName.setText("Name");
        nameCol.addView(countView);
        nameCol.addView(lName);
        head.addView(nameCol, new LinearLayout.LayoutParams(0, -2, 1.0f));
        lMem = headCell(head, compact ? 64 : 84, "Memory", Sort.MEM);
        lCpu = headCell(head, compact ? 46 : 56, "CPU", Sort.CPU);
        // Spacer matching the Stop button column
        View spacer = new View(context);
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(dp(compact ? 60 : 68), 1);
        spLp.leftMargin = dp(6);
        head.addView(spacer, spLp);
        LinearLayout.LayoutParams headLp = lp();
        headLp.topMargin = dp(4);
        col.addView(head, headLp);
        View divider = new View(context);
        divider.setBackgroundColor(t.track);
        col.addView(divider, new LinearLayout.LayoutParams(-1, 1));
        syncSort();

        ListView list = new ListView(context);
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setSelector(android.R.color.transparent);
        adapter = new AllProcAdapter(context, apps, t, compact, this);
        list.setAdapter(adapter);
        FrameLayout frame = new FrameLayout(context);
        frame.addView(list, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout empty = new LinearLayout(context);
        empty.setOrientation(LinearLayout.VERTICAL);
        empty.setGravity(Gravity.CENTER_HORIZONTAL);
        empty.setPadding(dp(24), dp(48), dp(24), dp(24));
        emptySpin = new ProgressBar(context);
        emptySpin.setIndeterminate(true);
        empty.addView(emptySpin, new LinearLayout.LayoutParams(dp(36), dp(36)));
        emptyText = text(14, t.text2, false);
        emptyText.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams etLp = new LinearLayout.LayoutParams(-2, -2);
        etLp.topMargin = dp(12);
        empty.addView(emptyText, etLp);
        frame.addView(empty, new FrameLayout.LayoutParams(-1, -2));
        emptyBox = empty;
        list.setEmptyView(empty);
        col.addView(frame, new LinearLayout.LayoutParams(-1, 0, 1.0f));
        root = col;
        updateEmpty();
        syncStopBtn(0);
    }

    // ---------------- lifecycle / data ----------------

    void onShown() {
        refreshCtx();
        render();
    }

    void update(Sampler.Snapshot snap, List<ProcInfo> newProcs) {
        shell = snap.shell;
        procs = newProcs;
        if (SystemClock.elapsedRealtime() - ctxAt > CTX_REFRESH_MS) {
            refreshCtx();
        }
        render();
    }

    private Safety.Ctx buildCtx(List<ProcInfo> list) {
        Safety.Ctx c = new Safety.Ctx();
        c.ownPkg = ctx.getPackageName();
        c.servicePkgs = Safety.servicePackages(list);
        c.activePkgs = Safety.activePackages(list);
        c.lockedPkgs = lockedPkgs;
        c.mediaPkgs = mediaPkgs;
        Set<String> prot = new HashSet<>();
        String home = homePkg;
        if (home != null) {
            prot.add(home);
        }
        c.protectedPkgs = prot;
        return c;
    }

    private void refreshCtx() {
        if (ctxRunning) {
            return;
        }
        ctxRunning = true;
        ctxAt = SystemClock.elapsedRealtime();
        new Thread(() -> {
            try {
                String lockedOut = read("settings get system locked_apps");
                Set<String> locked = Cleaner.parseLocked(lockedOut);
                Set<String> media = Cleaner.parseMediaPlaying(read("dumpsys media_session"));
                lockedPkgs = locked;
                mediaPkgs = media;
                homePkg = Cleaner.homePackage(ctx);
            } finally {
                ctxRunning = false;
                main.post(this::render);
            }
        }, "allprocs-ctx").start();
    }

    private static String read(String cmd) {
        try {
            Shell.Result r = Shell.runOut(cmd);
            return r.ok() ? r.out : null;
        } catch (Exception e) {
            return null;
        }
    }

    // ---------------- rendering ----------------

    private void render() {
        List<ProcInfo> list = procs;
        if (list == null) {
            adapter.set(Collections.emptyList());
            countView.setText("");
            syncStopBtn(0);
            updateEmpty();
            return;
        }
        Safety.Ctx c = buildCtx(list);
        List<AllProcAdapter.Item> items = new ArrayList<>();
        int safe = 0;
        int caution = 0;
        int prot = 0;
        for (ProcInfo p : list) {
            Safety.Level level = Safety.classify(p, c);
            if (level == Safety.Level.SAFE) {
                safe++;
            } else if (level == Safety.Level.CAUTION) {
                caution++;
            } else {
                prot++;
            }
            boolean system = Safety.isSystem(p);
            if (filter == Filter.SYSTEM && !system) {
                continue;
            }
            if (filter == Filter.USER && system) {
                continue;
            }
            if (filter == Filter.SAFE && level != Safety.Level.SAFE) {
                continue;
            }
            items.add(new AllProcAdapter.Item(p, level));
        }
        Collections.sort(items, (a, b) -> {
            switch (sort) {
                case CPU:
                    return Float.compare(b.p.cpu, a.p.cpu);
                case NAME:
                    return a.p.name.compareToIgnoreCase(b.p.name);
                default:
                    return Long.compare(b.p.memKb(), a.p.memKb());
            }
        });
        countView.setText(list.size() + " processes · " + safe + " safe · "
                + caution + " caution · " + prot + " protected");
        syncStopBtn(safe);
        adapter.set(items);
        updateEmpty();
    }

    private void syncStopBtn(int safeCount) {
        if (stopping) {
            stopSafeBtn.setText("Stopping…");
            stopSafeBtn.setEnabled(false);
            stopSafeBtn.setAlpha(0.6f);
        } else {
            stopSafeBtn.setText("Stop safe processes (" + safeCount + ")");
            stopSafeBtn.setEnabled(safeCount > 0);
            stopSafeBtn.setAlpha(safeCount > 0 ? 1.0f : 0.5f);
        }
    }

    private void syncChips() {
        for (int i = 0; i < 4; i++) {
            boolean sel = Filter.values()[i] == filter;
            chips[i].setBackground(Ui.pressable(sel ? t.chipOn : t.chip, t.cardPressed, dp(8)));
            chips[i].setTextColor(sel ? -1 : t.text);
        }
    }

    private void syncSort() {
        lName.setText(sort == Sort.NAME ? "Name ▾" : "Name");
        lMem.setText(sort == Sort.MEM ? "Memory ▾" : "Memory");
        lCpu.setText(sort == Sort.CPU ? "CPU ▾" : "CPU");
        lName.setTextColor(sort == Sort.NAME ? t.accent : t.text2);
        lMem.setTextColor(sort == Sort.MEM ? t.accent : t.text2);
        lCpu.setTextColor(sort == Sort.CPU ? t.accent : t.text2);
    }

    private void updateEmpty() {
        if (procs == null) {
            emptySpin.setVisibility(View.VISIBLE);
            emptyText.setText("Loading…");
            return;
        }
        emptySpin.setVisibility(View.GONE);
        if (shell == Shell.State.NONE) {
            emptyText.setText("No shell available.\nOpen Setup for help.");
        } else if (shell == Shell.State.FALLBACK) {
            emptyText.setText("Privileged access not granted — only limited data.\nOpen Setup to grant Root or Shizuku.");
        } else {
            emptyText.setText("No processes match the filter.");
        }
    }

    // ---------------- stopping ----------------

    @Override
    public void onStop(ProcInfo p, Safety.Level level) {
        if (level == Safety.Level.PROTECTED) {
            return;
        }
        if (level == Safety.Level.CAUTION) {
            Safety.Ctx c = buildCtx(procs != null ? procs : Collections.emptyList());
            new AlertDialog.Builder(ctx)
                    .setTitle("Stop " + p.name + "?")
                    .setMessage(Safety.cautionReason(p, c) + "\n\nStop anyway?")
                    .setPositiveButton("Stop", (d, w) -> stopOne(p))
                    .setNegativeButton("Cancel", null)
                    .show();
        } else {
            stopOne(p);
        }
    }

    private void stopOne(ProcInfo p) {
        new Thread(() -> {
            boolean ok = Safety.killGuarded(p);
            main.post(() -> {
                host.toast(ok ? "Stopped: " + p.name : "Already stopped: " + p.name);
                host.onAllProcsChanged();
            });
        }, "stop-one").start();
    }

    private void stopSafe() {
        List<ProcInfo> list = procs;
        if (list == null || stopping) {
            return;
        }
        Safety.Ctx c = buildCtx(list);
        List<ProcInfo> safe = new ArrayList<>();
        int caution = 0;
        int prot = 0;
        for (ProcInfo p : list) {
            Safety.Level level = Safety.classify(p, c);
            if (level == Safety.Level.SAFE) {
                safe.add(p);
            } else if (level == Safety.Level.CAUTION) {
                caution++;
            } else {
                prot++;
            }
        }
        if (safe.isEmpty()) {
            return;
        }
        stopping = true;
        syncStopBtn(safe.size());
        final int leftCaution = caution;
        final int leftProt = prot;
        new Thread(() -> {
            long before = memAvailKb();
            String script = Safety.killScript(safe);
            if (!script.isEmpty()) {
                try {
                    Shell.run(script);
                } catch (Exception ignored) {
                }
            }
            int stopped = Cleaner.countGone(safe);
            try {
                Thread.sleep(MEASURE_WAIT_MS);
            } catch (InterruptedException ignored) {
            }
            long freed = before >= 0 ? memAvailKb() - before : -1;
            main.post(() -> {
                stopping = false;
                render();
                showSummary(stopped, freed, leftCaution, leftProt);
                host.onAllProcsChanged();
            });
        }, "stop-safe").start();
    }

    private void showSummary(int stopped, long freedKb, int caution, int prot) {
        StringBuilder sb = new StringBuilder();
        sb.append("Stopped: ").append(stopped).append(" processes");
        if (freedKb > 0) {
            sb.append("\nRAM freed: +").append(Ui.mem(freedKb));
        }
        sb.append("\nLeft alone: ").append(caution).append(" caution · ")
                .append(prot).append(" protected");
        new AlertDialog.Builder(ctx)
                .setTitle("Safe processes stopped")
                .setMessage(sb.toString())
                .setPositiveButton("OK", null)
                .show();
    }

    private static long memAvailKb() {
        try (BufferedReader br = new BufferedReader(new FileReader("/proc/meminfo"))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.startsWith("MemAvailable:")) {
                    return Sampler.kbOf(line);
                }
            }
        } catch (IOException ignored) {
        }
        return -1;
    }

    // ---------------- small helpers ----------------

    private int dp(float v) {
        return Ui.dp(ctx, v);
    }

    private LinearLayout row() {
        LinearLayout l = new LinearLayout(ctx);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    private LinearLayout.LayoutParams lp() {
        return new LinearLayout.LayoutParams(-1, -2);
    }

    private LinearLayout.LayoutParams chipLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.leftMargin = dp(6);
        return lp;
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

    private TextView chip(String label, View.OnClickListener listener) {
        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextSize(13);
        tv.setTextColor(t.text);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(12), dp(8), dp(12), dp(8));
        tv.setBackground(Ui.pressable(t.chip, t.chipOn, dp(8)));
        tv.setOnClickListener(listener);
        return tv;
    }

    private TextView headCell(LinearLayout parent, int widthDp, String label, Sort s) {
        TextView name = text(12, t.text2, true);
        name.setGravity(Gravity.END);
        name.setText(label);
        name.setBackground(Ui.pressable(0, t.cardPressed, dp(6)));
        name.setPadding(dp(4), dp(2), 0, dp(2));
        name.setOnClickListener(v -> {
            sort = s;
            syncSort();
            render();
        });
        parent.addView(name, new LinearLayout.LayoutParams(dp(widthDp), -2));
        return name;
    }
}
