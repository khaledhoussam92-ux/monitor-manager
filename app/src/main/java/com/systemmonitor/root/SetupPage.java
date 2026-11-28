package com.systemmonitor.root;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Setup tab: privileged-backend selector (Root or Shizuku) with live status
 * for each, plus a short checklist (network stats permission, battery
 * exemption). The selected backend is persisted and takes effect
 * immediately; if it is unavailable the app falls back to limited data.
 */
final class SetupPage {
    interface Host {
        void onSetupChecked();

        void onSetupContinue();

        void onBackendChanged();
    }

    static final int REQ_SHIZUKU_PERMISSION = 1001;
    private static final String SHIZUKU_PKG = "moe.shizuku.privileged.api";
    private static final String SHIZUKU_DOWNLOAD_URL = "https://github.com/RikkaApps/Shizuku/releases";

    static final class Step {
        final String id;
        final String title;
        final String desc;
        final Boolean done; // null = unknown/confirmable
        final boolean required;
        final boolean confirmable;
        final String button;
        final Runnable action;

        Step(String id, String title, String desc, Boolean done, boolean required,
             boolean confirmable, String button, Runnable action) {
            this.id = id;
            this.title = title;
            this.desc = desc;
            this.done = done;
            this.required = required;
            this.confirmable = confirmable;
            this.button = button;
            this.action = action;
        }
    }

    private final Activity activity;
    private final Ui.Theme t;
    private final Host host;
    private final LinearLayout list;
    final View root;
    private final Set<String> confirmed = new HashSet<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    // Cached check results (refreshed on a background thread; Shell.state()
    // may block while su spawns, so never call it on the UI thread).
    private volatile Shell.State lastState;
    private volatile Shell.Backend lastBackend = Shell.Backend.ROOT;
    private volatile Shell.ShizukuStatus lastShizuku = Shell.ShizukuStatus.NOT_RUNNING;
    private volatile boolean lastNet;
    private volatile boolean lastBatt;

    SetupPage(Activity activity, Ui.Theme theme, Host host) {
        this.activity = activity;
        this.t = theme;
        this.host = host;
        LinearLayout col = new LinearLayout(activity);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(16), dp(12), dp(16), dp(16));
        TextView title = text(20, t.text, true);
        title.setText("Setup");
        col.addView(title);
        TextView sub = text(13, t.text2, false);
        sub.setText("SystemMonitor reads processes, CPU, GPU and temperatures through "
                + "root (su) or Shizuku — pick either below. Without one of them it still "
                + "shows basic CPU, memory and network data.");
        LinearLayout.LayoutParams subLp = lp();
        subLp.topMargin = dp(4);
        col.addView(sub, subLp);
        list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams listLp = lp();
        listLp.topMargin = dp(12);
        col.addView(list, listLp);
        TextView cont = chip("Continue");
        cont.setBackground(Ui.pressable(t.accent, t.chipOn, dp(8)));
        cont.setTextColor(-1);
        cont.setOnClickListener(v -> host.onSetupContinue());
        LinearLayout.LayoutParams contLp = lp();
        contLp.topMargin = dp(16);
        col.addView(cont, contLp);
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(col);
        root = scroll;
        refresh();
    }

    /** Titles of unfinished required steps (for the "setup incomplete" dialog). */
    List<String> missingRequired() {
        List<String> out = new ArrayList<>();
        if (lastState == null) {
            return out; // not checked yet
        }
        if (lastBackend == Shell.Backend.SHIZUKU) {
            if (lastState != Shell.State.SHIZUKU) {
                out.add("Shizuku access (required)");
            }
        } else if (lastState != Shell.State.ROOT) {
            out.add("Root access (su) (required)");
        }
        return out;
    }

    boolean privilegedReady() {
        return Shell.privileged(lastState);
    }

    void refresh() {
        new Thread(() -> {
            Shell.State st = Shell.state(activity);
            Shell.Backend backend = Shell.backend(activity);
            Shell.ShizukuStatus shizuku = Shell.shizukuStatus(activity);
            boolean net = new Net(activity, 0).checkPermission();
            boolean batt = isIgnoringBatteryOpt();
            lastState = st;
            lastBackend = backend;
            lastShizuku = shizuku;
            lastNet = net;
            lastBatt = batt;
            main.post(() -> render(st, backend, shizuku, net, batt));
        }, "setup-check").start();
    }

    private void render(Shell.State st, Shell.Backend backend, Shell.ShizukuStatus shizuku,
                        boolean net, boolean batt) {
        list.removeAllViews();
        TextView section = text(13, t.text2, true);
        section.setText("SYSTEM ACCESS");
        LinearLayout.LayoutParams sectionLp = lp();
        sectionLp.bottomMargin = dp(8);
        list.addView(section, sectionLp);
        list.addView(rootCard(st, backend));
        list.addView(shizukuCard(backend, shizuku));
        for (Step s : steps(st, backend, net, batt)) {
            list.addView(stepView(s));
        }
        host.onSetupChecked();
    }

    // ---------------- backend cards ----------------

    private View rootCard(Shell.State st, Shell.Backend backend) {
        boolean selected = backend == Shell.Backend.ROOT;
        boolean granted = st == Shell.State.ROOT;
        String status;
        if (selected) {
            status = granted
                    ? "Granted — uid 0. All data sources are available."
                    : st == Shell.State.FALLBACK
                    ? "Not granted — running with limited data (own processes only). "
                    + "Tap \"Request root\" and allow the prompt (Magisk / KernelSU / APatch)."
                    : "No shell available. Install a root manager (Magisk, KernelSU or APatch) "
                    + "and grant SystemMonitor.";
        } else {
            status = "Full access through su. Switch to Root to check and use it.";
        }
        List<Object[]> buttons = new ArrayList<>();
        if (!selected) {
            buttons.add(new Object[]{"Use Root", (Runnable) () -> switchBackend(Shell.Backend.ROOT)});
        } else if (!granted) {
            buttons.add(new Object[]{"Request root", (Runnable) () -> new Thread(() -> {
                Shell.recheck();
                main.post(this::refresh);
            }, "root-recheck").start()});
        }
        return backendCard("Root (su)", status, selected, granted, buttons);
    }

    private View shizukuCard(Shell.Backend backend, Shell.ShizukuStatus shizuku) {
        boolean selected = backend == Shell.Backend.SHIZUKU;
        String status;
        List<Object[]> buttons = new ArrayList<>();
        switch (shizuku) {
            case NOT_INSTALLED:
                status = "Shizuku is not installed. Install it, start it once, then grant SystemMonitor.";
                buttons.add(new Object[]{"Get Shizuku", (Runnable) this::openShizukuDownload});
                break;
            case NOT_RUNNING:
                status = "Installed, but the Shizuku service is not running. Open Shizuku and start it.";
                buttons.add(new Object[]{"Open Shizuku", (Runnable) this::openShizukuApp});
                break;
            case NO_PERMISSION:
                status = "Running — permission not granted yet.";
                buttons.add(new Object[]{"Grant permission",
                        (Runnable) () -> Shell.requestShizukuPermission(REQ_SHIZUKU_PERMISSION)});
                break;
            default: // READY
                int uid = Shell.shizukuUid();
                int version = Shell.shizukuVersion();
                status = "Ready" + (uid >= 0 ? " — uid " + uid : "")
                        + (version > 0 ? ", server v" + version : "")
                        + ". All data sources are available.";
                break;
        }
        if (!selected) {
            buttons.add(0, new Object[]{"Use Shizuku", (Runnable) () -> switchBackend(Shell.Backend.SHIZUKU)});
        }
        return backendCard("Shizuku", status, selected, shizuku == Shell.ShizukuStatus.READY, buttons);
    }

    private View backendCard(String title, String status, boolean selected, boolean ready,
                             List<Object[]> buttons) {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(android.view.Gravity.TOP);
        card.setPadding(dp(12), dp(10), dp(12), dp(10));
        card.setBackground(Ui.round(selected ? t.accentSoft : t.card, dp(10)));
        LinearLayout.LayoutParams cardLp = lp();
        cardLp.bottomMargin = dp(8);
        card.setLayoutParams(cardLp);

        TextView mark = text(16, ready ? t.ok : t.warn, true);
        mark.setText(ready ? "✓" : "!");
        mark.setGravity(android.view.Gravity.CENTER);
        card.addView(mark, new LinearLayout.LayoutParams(dp(24), -2));

        LinearLayout texts = new LinearLayout(activity);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView titleView = text(15, t.text, true);
        titleView.setText(title + (selected ? "  ·  selected" : ""));
        TextView desc = text(12, t.text2, false);
        desc.setText(status);
        texts.addView(titleView);
        texts.addView(desc);
        card.addView(texts, new LinearLayout.LayoutParams(0, -2, 1.0f));

        if (!buttons.isEmpty()) {
            LinearLayout btnCol = new LinearLayout(activity);
            btnCol.setOrientation(LinearLayout.VERTICAL);
            for (Object[] b : buttons) {
                TextView btn = chip((String) b[0]);
                btn.setOnClickListener(v -> ((Runnable) b[1]).run());
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-2, -2);
                blp.leftMargin = dp(8);
                blp.bottomMargin = dp(6);
                btnCol.addView(btn, blp);
            }
            card.addView(btnCol);
        }
        return card;
    }

    private void switchBackend(Shell.Backend backend) {
        Shell.setBackend(activity, backend);
        host.onBackendChanged();
        refresh();
    }

    private void openShizukuApp() {
        try {
            Intent i = activity.getPackageManager().getLaunchIntentForPackage(SHIZUKU_PKG);
            if (i != null) {
                activity.startActivity(i);
                return;
            }
        } catch (Exception ignored) {
        }
        Toast.makeText(activity, "Could not open Shizuku", Toast.LENGTH_SHORT).show();
    }

    private void openShizukuDownload() {
        try {
            activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(SHIZUKU_DOWNLOAD_URL)));
        } catch (Exception ignored) {
            Toast.makeText(activity, "Could not open the download page", Toast.LENGTH_SHORT).show();
        }
    }

    // ---------------- checklist steps ----------------

    private List<Step> steps(Shell.State st, Shell.Backend backend, boolean net, boolean batt) {
        List<Step> out = new ArrayList<>();
        boolean privileged = Shell.privileged(st);
        out.add(new Step("network", "Per-app network stats",
                "For the Network column in the Processes tab. Granted through the selected "
                        + "backend, no settings screen needed.",
                net, false, false, (!privileged || net) ? null : "Allow", () -> {
            new Thread(() -> {
                Shell.grantUsageStats(activity.getPackageName());
                main.post(this::refresh);
            }, "net-grant").start();
        }));
        out.add(new Step("battery", "Battery optimization exemption",
                batt ? "Exemption granted — sampling won't be throttled while SystemMonitor is open."
                        : "Keeps sampling smooth while SystemMonitor is open. Optional.",
                batt, false, false, "Open settings", this::openBatterySettings));
        if (backend == Shell.Backend.SHIZUKU) {
            out.add(new Step("boot", "Shizuku after reboot",
                    "Shizuku must be started again after each reboot (unless it runs as root). "
                            + "Open the Shizuku app and tap Start — SystemMonitor reconnects automatically.",
                    null, false, true, null, null));
        } else {
            out.add(new Step("boot", "Root after reboot",
                    "Root grants persist across reboots in Magisk/KernelSU/APatch — nothing else to set up. "
                            + "If your manager asks again after a restart, allow SystemMonitor once more.",
                    null, false, true, null, null));
        }
        return out;
    }

    /**
     * Open the battery-optimization exemption dialog. The direct request
     * needs REQUEST_IGNORE_BATTERY_OPTIMIZATIONS (declared in the manifest);
     * some OEMs don't resolve it, so fall back to the settings list and
     * finally tell the user instead of failing silently.
     */
    private void openBatterySettings() {
        try {
            Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + activity.getPackageName()));
            activity.startActivity(i);
            return;
        } catch (Exception ignored) {
            // Fall through to the settings list.
        }
        try {
            activity.startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            return;
        } catch (Exception ignored) {
            // Fall through to the toast.
        }
        Toast.makeText(activity, "Could not open battery settings on this device",
                Toast.LENGTH_SHORT).show();
    }

    private boolean isIgnoringBatteryOpt() {
        try {
            PowerManager pm = activity.getSystemService(PowerManager.class);
            return pm != null && pm.isIgnoringBatteryOptimizations(activity.getPackageName());
        } catch (Throwable t) {
            return false;
        }
    }

    private View stepView(Step s) {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(android.view.Gravity.TOP);
        card.setPadding(dp(12), dp(10), dp(12), dp(10));
        card.setBackground(Ui.round(t.card, dp(10)));
        LinearLayout.LayoutParams cardLp = lp();
        cardLp.bottomMargin = dp(8);
        card.setLayoutParams(cardLp);

        boolean done = Boolean.TRUE.equals(s.done) || (s.done == null && confirmed.contains(s.id));
        TextView mark = text(16, done ? t.ok : t.warn, true);
        mark.setText(done ? "✓" : "!");
        mark.setGravity(android.view.Gravity.CENTER);
        card.addView(mark, new LinearLayout.LayoutParams(dp(24), -2));

        LinearLayout texts = new LinearLayout(activity);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView title = text(15, t.text, true);
        title.setText(s.title + (s.required ? " (required)" : ""));
        TextView desc = text(12, t.text2, false);
        desc.setText(s.desc);
        texts.addView(title);
        texts.addView(desc);
        card.addView(texts, new LinearLayout.LayoutParams(0, -2, 1.0f));

        if (s.button != null && s.action != null) {
            TextView btn = chip(s.button);
            btn.setOnClickListener(v -> s.action.run());
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-2, -2);
            blp.leftMargin = dp(8);
            card.addView(btn, blp);
        } else if (s.confirmable && s.done == null) {
            TextView btn = chip(done ? "Confirmed" : "Confirm");
            btn.setOnClickListener(v -> {
                if (confirmed.contains(s.id)) {
                    confirmed.remove(s.id);
                } else {
                    confirmed.add(s.id);
                }
                refresh();
            });
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-2, -2);
            blp.leftMargin = dp(8);
            card.addView(btn, blp);
        }
        return card;
    }

    private TextView chip(String label) {
        TextView tv = new TextView(activity);
        tv.setText(label);
        tv.setTextSize(13);
        tv.setTextColor(t.text);
        tv.setPadding(dp(14), dp(8), dp(14), dp(8));
        tv.setBackground(Ui.pressable(t.chip, t.cardPressed, dp(8)));
        tv.setGravity(android.view.Gravity.CENTER);
        return tv;
    }

    private TextView text(int sizeSp, int color, boolean bold) {
        TextView tv = new TextView(activity);
        tv.setTextSize(sizeSp);
        tv.setTextColor(color);
        if (bold) {
            tv.setTypeface(Typeface.DEFAULT_BOLD);
        }
        return tv;
    }

    private LinearLayout.LayoutParams lp() {
        return new LinearLayout.LayoutParams(-1, -2);
    }

    private int dp(float v) {
        return Ui.dp(activity, v);
    }
}
