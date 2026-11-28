package com.systemmonitor.root;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.AdapterView;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import rikka.shizuku.Shizuku;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Single-activity UI, programmatic Views, faithful to the original
 * SystemMonitor layout: header, 4 tabs (Setup / Processes / Performance /
 * Settings), bottom navigation on phones, left rail on wide screens.
 */
public class MainActivity extends Activity implements Sampler.Listener, SetupPage.Host, Cleaner.Listener, AllProcsPage.Host {
    private static final int TABS = 4;
    private static final int TAB_SETUP = 0;
    private static final int TAB_PROCS = 1;
    private static final int TAB_PERF = 2;
    private static final int TAB_SETTINGS = 3;
    private static final int[] SPEEDS = {1000, 2000, 5000, 0};
    private static final String[] SPEED_NAMES = {"High (1s)", "Normal (2s)", "Low (5s)", "Pause"};
    private static final String[] TAB_NAMES = {"Setup", "Processes", "Performance", "Settings"};
    private static final int[] TAB_ICONS = {Ui.NavIcon.SETUP, Ui.NavIcon.PROCESSES, Ui.NavIcon.PERFORMANCE, Ui.NavIcon.SETTINGS};

    enum Filter {APPS, SYSTEM, ALL}

    enum Sort {MEM, GPU, NET, CPU}

    private Ui.Theme t;
    private Apps apps;
    private Sampler sampler;
    private PerfPage perf;
    private SetupPage setup;
    private AllProcsPage allPage;

    private boolean wide;
    private boolean compact;
    private boolean railExpanded;
    private LinearLayout rail;
    private final View[] pages = new View[TABS];
    private final LinearLayout[] navItems = new LinearLayout[TABS];
    private final Ui.NavIcon[] navIcons = new Ui.NavIcon[TABS];
    private final TextView[] navLabels = new TextView[TABS];
    private final View[] navBars = new View[TABS];
    private int tab = TAB_PROCS;

    private LinearLayout bannerBox;
    private TextView banner;
    private TextView bannerBtn;

    // Processes page (grouped-by-app list + raw all-processes list, toggled)
    private boolean allMode;
    private View groupedCol;
    private final TextView[] segChips = new TextView[2];
    private EditText search;
    private final TextView[] chips = new TextView[3];
    private TextView cleanBtn;
    private TextView countView;
    private TextView hMem, lMem, hGpu, lGpu, hNet, lNet, hCpu, lCpu;
    private View colNetBox;
    private ProcAdapter adapter;
    private View emptyBox;
    private TextView emptyText;
    private ProgressBar emptySpin;
    private List<ProcInfo> all = new ArrayList<>();
    private final Set<String> expanded = new HashSet<>();
    private Filter filter = Filter.APPS;
    private Sort sort = Sort.MEM;
    private String query = "";
    private Sampler.Snapshot last;

    // Settings page
    private final TextView[] speedChips = new TextView[SPEEDS.length];
    private TextView wdStatus;
    private TextView wdAutoBtn;
    private TextView rootStatus;

    private String warnedFor = "";

    /** Shizuku permission result → re-probe the backend and refresh the UI. */
    private final Shizuku.OnRequestPermissionResultListener shizukuPermListener = (requestCode, grantResult) -> {
        if (requestCode != SetupPage.REQ_SHIZUKU_PERMISSION) {
            return;
        }
        new Thread(() -> {
            Shell.recheck();
            runOnUiThread(() -> {
                setup.refresh();
                sampler.refreshForced();
            });
        }, "shizuku-perm").start();
    };

    // ---------------- lifecycle ----------------

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        t = new Ui.Theme(this);
        apps = new Apps(this);
        int widthDp = getResources().getConfiguration().screenWidthDp;
        int heightDp = getResources().getConfiguration().screenHeightDp;
        wide = widthDp >= 900;
        compact = widthDp < 600;
        boolean shortHeight = heightDp < 500;
        railExpanded = App.railExpanded(this, true);

        sampler = new Sampler(this, this);
        int speed = App.speed(this);
        sampler.setInterval(speed == 0 ? 2000 : speed);
        sampler.setPaused(speed == 0);
        Cleaner.addListener(this);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(t.bg);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int top, bottom, left, right;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets i = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                top = i.top;
                bottom = i.bottom;
                left = i.left;
                right = i.right;
            } else {
                top = insets.getSystemWindowInsetTop();
                bottom = insets.getSystemWindowInsetBottom();
                left = insets.getSystemWindowInsetLeft();
                right = insets.getSystemWindowInsetRight();
            }
            v.setPadding(left, top, right, bottom);
            return insets;
        });

        // Header
        LinearLayout header = row();
        header.setPadding(dp(8), dp(8), dp(12), dp(4));
        if (wide) {
            FrameLayout burger = new FrameLayout(this);
            Ui.NavIcon menu = new Ui.NavIcon(this, Ui.NavIcon.MENU);
            menu.setColor(t.text2);
            burger.addView(menu, new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));
            burger.setOnClickListener(v -> {
                railExpanded = !railExpanded;
                App.setRailExpanded(this, railExpanded);
                applyRail(true);
            });
            header.addView(burger, new LinearLayout.LayoutParams(dp(40), dp(40)));
        }
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_launcher);
        LinearLayout.LayoutParams logoLp = new LinearLayout.LayoutParams(dp(26), dp(26));
        logoLp.leftMargin = dp(4);
        logoLp.rightMargin = dp(8);
        header.addView(logo, logoLp);
        TextView title = text(17, t.text, true);
        title.setText("SystemMonitor");
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1.0f));
        root.addView(header, lp());

        // Nav rail / bottom bar
        rail = new LinearLayout(this);
        rail.setOrientation(wide ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        rail.setBackgroundColor(t.rail);
        if (!wide) {
            rail.setPadding(dp(4), dp(4), dp(4), dp(2));
        }
        for (int i = 0; i < TABS; i++) {
            final int idx = i;
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setOnClickListener(v -> showTab(idx));
            View bar = new View(this);
            bar.setBackgroundColor(t.accent);
            navBars[i] = bar;
            Ui.NavIcon icon = new Ui.NavIcon(this, TAB_ICONS[i]);
            navIcons[i] = icon;
            TextView label = text(11, t.text2, false);
            label.setText(TAB_NAMES[i]);
            label.setSingleLine();
            label.setGravity(Gravity.CENTER);
            navLabels[i] = label;
            if (wide) {
                item.setPadding(dp(10), dp(10), dp(10), dp(10));
                item.addView(bar, new LinearLayout.LayoutParams(dp(3), dp(18)));
                LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(22), dp(22));
                iconLp.leftMargin = dp(8);
                iconLp.rightMargin = dp(10);
                item.addView(icon, iconLp);
                item.addView(label);
                rail.addView(item, new LinearLayout.LayoutParams(-1, -2));
                if (i == TAB_SETTINGS - 1) {
                    rail.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 1.0f));
                }
            } else {
                item.setPadding(dp(6), dp(4), dp(6), dp(4));
                item.addView(bar, new LinearLayout.LayoutParams(dp(28), dp(3)));
                LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(22), dp(22));
                iconLp.topMargin = dp(2);
                item.addView(icon, iconLp);
                item.addView(label);
                rail.addView(item, new LinearLayout.LayoutParams(0, -2, 1.0f));
            }
            navItems[i] = item;
        }

        // Content column: banner + pages
        LinearLayout contentCol = new LinearLayout(this);
        contentCol.setOrientation(LinearLayout.VERTICAL);
        bannerBox = buildBanner();
        LinearLayout.LayoutParams bannerLp = lp();
        bannerLp.leftMargin = dp(10);
        bannerLp.rightMargin = dp(10);
        bannerLp.topMargin = dp(6);
        bannerLp.bottomMargin = dp(2);
        contentCol.addView(bannerBox, bannerLp);
        FrameLayout pageHolder = new FrameLayout(this);
        setup = new SetupPage(this, t, this);
        pages[TAB_SETUP] = setup.root;
        allPage = new AllProcsPage(this, t, compact, apps, this);
        pages[TAB_PROCS] = buildProcesses();
        perf = new PerfPage(this, t, wide, compact, shortHeight);
        perf.setInterval(speed == 0 ? 2000 : speed);
        pages[TAB_PERF] = perf.root;
        pages[TAB_SETTINGS] = buildSettings();
        for (View page : pages) {
            pageHolder.addView(page, new FrameLayout.LayoutParams(-1, -1));
        }
        contentCol.addView(pageHolder, new LinearLayout.LayoutParams(-1, 0, 1.0f));

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.HORIZONTAL);
        if (wide) {
            body.addView(rail, new LinearLayout.LayoutParams(dp(railExpanded ? 190 : 60), -1));
        }
        body.addView(contentCol, new LinearLayout.LayoutParams(0, -1, 1.0f));
        root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1.0f));
        if (!wide) {
            View navDivider = new View(this);
            navDivider.setBackgroundColor(t.track);
            root.addView(navDivider, new LinearLayout.LayoutParams(-1, 1));
            root.addView(rail, lp());
        }
        TextView footer = text(11, t.text2, false);
        footer.setText("SystemMonitor 3.0");
        footer.setGravity(Gravity.CENTER);
        footer.setPadding(dp(8), dp(2), dp(8), dp(6));
        root.addView(footer, lp());

        setContentView(root);
        applyRail(false);
        try {
            Shizuku.addRequestPermissionResultListener(shizukuPermListener);
        } catch (Throwable ignored) {
        }

        if (saved != null) {
            int res = saved.getInt("res", 0);
            if (res >= 0 && res < PerfPage.Res.values().length) {
                perf.select(PerfPage.Res.values()[res]);
            }
            showTab(saved.getInt("tab", TAB_PROCS));
        } else {
            showTab(TAB_PROCS);
        }
        root.post(() -> {
            onCleanChanged();
            setup.refresh();
        });
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("tab", tab);
        out.putInt("res", perf.current().ordinal());
    }

    @Override
    protected void onStart() {
        super.onStart();
        App.visible = true;
        App.maybeDisableWirelessDebugging(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        sampler.start();
        setup.refresh();
        syncSetupNav();
    }

    @Override
    protected void onPause() {
        super.onPause();
        sampler.stop();
    }

    @Override
    protected void onStop() {
        super.onStop();
        App.visible = false;
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        try {
            Shizuku.removeRequestPermissionResultListener(shizukuPermListener);
        } catch (Throwable ignored) {
        }
        Cleaner.removeListener(this);
        if (sampler != null) {
            sampler.release();
        }
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_RUNNING_LOW) {
            apps.clear();
        }
    }

    // ---------------- tabs / nav ----------------

    private void showTab(int idx) {
        tab = idx;
        for (int i = 0; i < TABS; i++) {
            boolean sel = i == idx;
            pages[i].setVisibility(sel ? View.VISIBLE : View.GONE);
            navItems[i].setSelected(sel);
            navBars[i].setVisibility(sel ? View.VISIBLE : View.INVISIBLE);
            navIcons[i].setColor(sel ? t.accent : t.text2);
            navLabels[i].setTextColor(sel ? t.text : t.text2);
            navLabels[i].setTypeface(sel ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            if (!wide) {
                navItems[i].setBackground(sel ? Ui.round(t.card, dp(10)) : null);
            }
        }
        sampler.setView(idx == TAB_PROCS ? Sampler.VIEW_PROCS : idx == TAB_PERF ? Sampler.VIEW_PERF : Sampler.VIEW_OTHER);
        if (idx == TAB_PROCS) {
            if (allMode) {
                allPage.onShown();
            } else {
                render();
            }
        }
        if (idx == TAB_SETTINGS) {
            syncSettings();
        }
        if (idx == TAB_SETUP) {
            setup.refresh();
        }
        bannerBox.setVisibility(idx == TAB_SETUP ? View.GONE : bannerBox.getVisibility());
        syncSetupNav();
        if (idx == TAB_PROCS || idx == TAB_PERF) {
            maybeWarnSetup();
        }
    }

    private void applyRail(boolean animate) {
        if (!wide) {
            return;
        }
        int target = dp(railExpanded ? 190 : 60);
        for (TextView label : navLabels) {
            if (label != null) {
                label.setVisibility(railExpanded ? View.VISIBLE : View.GONE);
            }
        }
        ViewGroup.LayoutParams lp = rail.getLayoutParams();
        if (lp == null) {
            return;
        }
        if (!animate) {
            lp.width = target;
            rail.setLayoutParams(lp);
        } else {
            ValueAnimator anim = ValueAnimator.ofInt(rail.getWidth(), target);
            anim.setDuration(160);
            anim.addUpdateListener(a -> {
                lp.width = (Integer) a.getAnimatedValue();
                rail.setLayoutParams(lp);
            });
            anim.start();
        }
    }

    private void syncSetupNav() {
        boolean pending = !setup.missingRequired().isEmpty();
        navIcons[TAB_SETUP].setColor(tab == TAB_SETUP ? t.accent : pending ? t.warn : t.text2);
        navLabels[TAB_SETUP].setText(pending ? "Setup  •" : "Setup");
    }

    private void maybeWarnSetup() {
        List<String> missing = setup.missingRequired();
        if (missing.isEmpty()) {
            return;
        }
        String key = TextUtils.join("|", missing);
        if (key.equals(warnedFor)) {
            return;
        }
        warnedFor = key;
        StringBuilder sb = new StringBuilder("These setup steps are not finished yet, so some data or features may be unavailable:\n\n");
        for (String s : missing) {
            sb.append(s).append('\n');
        }
        new AlertDialog.Builder(this)
                .setTitle("Setup not finished")
                .setMessage(sb.toString().trim())
                .setPositiveButton("Open Setup", (d, w) -> showTab(TAB_SETUP))
                .setNegativeButton("Later", null)
                .show();
    }

    @Override
    public void onSetupContinue() {
        showTab(TAB_PROCS);
    }

    @Override
    public void onSetupChecked() {
        syncSetupNav();
        if (tab == TAB_PROCS || tab == TAB_PERF) {
            maybeWarnSetup();
        }
    }

    @Override
    public void onBackendChanged() {
        warnedFor = "";
        sampler.refreshForced();
        if (tab == TAB_SETTINGS) {
            syncSettings();
        }
    }

    // ---------------- all-processes page host ----------------

    @Override
    public void onAllProcsChanged() {
        sampler.refreshForced();
    }

    @Override
    public void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    // ---------------- banner ----------------

    private LinearLayout buildBanner() {
        LinearLayout box = row();
        box.setBackground(Ui.round(t.accentSoft, dp(8)));
        box.setPadding(dp(14), dp(10), dp(10), dp(10));
        banner = text(13, t.text, false);
        box.addView(banner, new LinearLayout.LayoutParams(0, -2, 1.0f));
        bannerBtn = chip("", null);
        bannerBtn.setBackground(Ui.pressable(t.accent, t.chipOn, dp(8)));
        bannerBtn.setTextColor(-1);
        box.addView(bannerBtn, chipLp());
        box.setVisibility(View.GONE);
        return box;
    }

    private void updateBanner(Shell.State state, String error) {
        if (tab == TAB_SETUP) {
            bannerBox.setVisibility(View.GONE);
            return;
        }
        String msg = null;
        String btn = null;
        View.OnClickListener action = null;
        if (state == Shell.State.FALLBACK) {
            msg = Shell.backend(this) == Shell.Backend.SHIZUKU
                    ? "Shizuku not available — showing limited data. Start Shizuku and grant permission, or switch to Root in Setup."
                    : "Root not granted — showing limited data. Grant root for full process, GPU and temperature data.";
            btn = "Open Setup";
            action = v -> showTab(TAB_SETUP);
        } else if (state == Shell.State.NONE) {
            msg = "No shell available — showing basic CPU, memory and network data only.";
            btn = "Open Setup";
            action = v -> showTab(TAB_SETUP);
        } else if (error != null && !error.isEmpty()) {
            msg = error;
            btn = "Retry";
            action = v -> sampler.refreshForced();
        }
        if (msg == null) {
            bannerBox.setVisibility(View.GONE);
        } else {
            banner.setText(msg);
            bannerBtn.setText(btn);
            bannerBtn.setOnClickListener(action);
            bannerBox.setVisibility(View.VISIBLE);
        }
        updateEmpty();
    }

    // ---------------- processes page ----------------

    private View buildProcesses() {
        allMode = App.procAllMode(this);
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setPadding(dp(10), dp(6), dp(10), 0);

        // Segmented toggle: grouped-by-app list vs raw all-processes list.
        LinearLayout segRow = row();
        String[] segNames = {"Apps", "All processes"};
        for (int i = 0; i < 2; i++) {
            final boolean all = i == 1;
            segChips[i] = chip(segNames[i], v -> setAllMode(all));
            LinearLayout.LayoutParams slp = chipLp();
            slp.width = 0;
            slp.weight = 1.0f;
            if (i == 0) {
                slp.leftMargin = 0;
            }
            segRow.addView(segChips[i], slp);
        }
        outer.addView(segRow, lp());

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);

        LinearLayout topRow = row();
        search = new EditText(this);
        search.setHint(compact ? "Search app / PID" : "Search name, package, or PID");
        search.setTextSize(14);
        search.setTextColor(t.text);
        search.setHintTextColor(t.text2);
        search.setSingleLine();
        search.setBackground(Ui.round(t.card, dp(8)));
        search.setPadding(dp(12), dp(8), dp(12), dp(8));
        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(Editable e) {
                query = e.toString().trim().toLowerCase(Locale.US);
                render();
            }
        });
        topRow.addView(search, new LinearLayout.LayoutParams(0, -2, 1.0f));
        cleanBtn = chip("Clean", v -> confirmClean());
        cleanBtn.setTextColor(t.ok);
        topRow.addView(cleanBtn, chipLp());
        col.addView(topRow, lp());

        LinearLayout chipsRow = row();
        String[] names = {"Apps", "System", "All"};
        for (int i = 0; i < 3; i++) {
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
        LinearLayout nameCol = new LinearLayout(this);
        nameCol.setOrientation(LinearLayout.VERTICAL);
        countView = text(12, t.text2, false);
        TextView nameLabel = text(12, t.text2, true);
        nameLabel.setText("Name");
        nameCol.addView(countView);
        nameCol.addView(nameLabel);
        head.addView(nameCol, new LinearLayout.LayoutParams(0, -2, 1.0f));
        TextView[] memCell = headCell(head, compact ? 74 : 92, "Memory", Sort.MEM);
        hMem = memCell[0];
        lMem = memCell[1];
        TextView[] gpuCell = headCell(head, 84, "GPU", Sort.GPU);
        hGpu = gpuCell[0];
        lGpu = gpuCell[1];
        if (compact) {
            ((View) hGpu.getParent()).setVisibility(View.GONE);
        }
        TextView[] netCell = headCell(head, 84, "Network", Sort.NET);
        hNet = netCell[0];
        lNet = netCell[1];
        colNetBox = (View) hNet.getParent();
        colNetBox.setVisibility(View.GONE);
        TextView[] cpuCell = headCell(head, compact ? 56 : 64, "CPU", Sort.CPU);
        hCpu = cpuCell[0];
        lCpu = cpuCell[1];
        LinearLayout.LayoutParams headLp = lp();
        headLp.topMargin = dp(4);
        col.addView(head, headLp);
        View divider = new View(this);
        divider.setBackgroundColor(t.track);
        col.addView(divider, new LinearLayout.LayoutParams(-1, 1));
        syncSort();

        ListView list = new ListView(this);
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setSelector(android.R.color.transparent);
        adapter = new ProcAdapter(this, apps, t, compact);
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, pos, id) -> {
            ProcAdapter.Row item = adapter.getItem(pos);
            if (item.g != null) {
                if (!expanded.remove(item.g.pkg)) {
                    expanded.add(item.g.pkg);
                }
                render();
            } else {
                showDetail(item.p);
            }
        });
        list.setOnItemLongClickListener((parent, view, pos, id) -> {
            ProcAdapter.Row item = adapter.getItem(pos);
            if (item.g != null) {
                showGroupDetail(item.g);
            } else {
                showDetail(item.p);
            }
            return true;
        });
        FrameLayout frame = new FrameLayout(this);
        frame.addView(list, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout empty = new LinearLayout(this);
        empty.setOrientation(LinearLayout.VERTICAL);
        empty.setGravity(Gravity.CENTER_HORIZONTAL);
        empty.setPadding(dp(24), dp(48), dp(24), dp(24));
        emptySpin = new ProgressBar(this);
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
        updateEmpty();
        col.addView(frame, new LinearLayout.LayoutParams(-1, 0, 1.0f));
        groupedCol = col;
        FrameLayout holder = new FrameLayout(this);
        holder.addView(groupedCol, new FrameLayout.LayoutParams(-1, -1));
        holder.addView(allPage.root, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout.LayoutParams holderLp = new LinearLayout.LayoutParams(-1, 0, 1.0f);
        holderLp.topMargin = dp(8);
        outer.addView(holder, holderLp);
        syncSeg();
        return outer;
    }

    private void setAllMode(boolean all) {
        if (allMode == all) {
            return;
        }
        allMode = all;
        App.setProcAllMode(this, all);
        syncSeg();
        if (all) {
            allPage.onShown();
        } else {
            render();
        }
    }

    private void syncSeg() {
        for (int i = 0; i < 2; i++) {
            boolean sel = (i == 1) == allMode;
            segChips[i].setBackground(Ui.pressable(sel ? t.chipOn : t.chip, t.cardPressed, dp(8)));
            segChips[i].setTextColor(sel ? -1 : t.text);
        }
        if (groupedCol != null) {
            groupedCol.setVisibility(allMode ? View.GONE : View.VISIBLE);
        }
        if (allPage != null) {
            allPage.root.setVisibility(allMode ? View.VISIBLE : View.GONE);
        }
    }

    private TextView[] headCell(LinearLayout parent, int widthDp, String label, Sort s) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.END);
        cell.setBackground(Ui.pressable(0, t.cardPressed, dp(6)));
        cell.setPadding(dp(4), dp(2), 0, dp(2));
        TextView total = text(16, t.text, false);
        total.setGravity(Gravity.END);
        TextView name = text(12, t.text2, true);
        name.setGravity(Gravity.END);
        name.setText(label);
        cell.addView(total, lp());
        cell.addView(name, lp());
        cell.setOnClickListener(v -> {
            sort = s;
            syncSort();
            render();
        });
        parent.addView(cell, new LinearLayout.LayoutParams(dp(widthDp), -2));
        return new TextView[]{total, name};
    }

    private void syncChips() {
        for (int i = 0; i < 3; i++) {
            boolean sel = Filter.values()[i] == filter;
            chips[i].setBackground(Ui.pressable(sel ? t.chipOn : t.chip, t.cardPressed, dp(8)));
            chips[i].setTextColor(sel ? -1 : t.text);
        }
    }

    private void syncSort() {
        lMem.setText(sort == Sort.MEM ? "Memory ▾" : "Memory");
        lGpu.setText(sort == Sort.GPU ? "GPU ▾" : "GPU");
        lNet.setText(sort == Sort.NET ? "Network ▾" : "Network");
        lCpu.setText(sort == Sort.CPU ? "CPU ▾" : "CPU");
        int on = t.accent;
        int off = t.text2;
        lMem.setTextColor(sort == Sort.MEM ? on : off);
        lGpu.setTextColor(sort == Sort.GPU ? on : off);
        lNet.setTextColor(sort == Sort.NET ? on : off);
        lCpu.setTextColor(sort == Sort.CPU ? on : off);
    }

    private void updateEmpty() {
        if (emptyBox == null) {
            return;
        }
        if (last == null) {
            emptySpin.setVisibility(View.VISIBLE);
            emptyText.setText("Loading…");
            return;
        }
        emptySpin.setVisibility(View.GONE);
        if (last.shell == Shell.State.NONE) {
            emptyText.setText("No shell available.\nOpen Setup for help.");
        } else if (last.shell == Shell.State.FALLBACK) {
            emptyText.setText("Privileged access not granted — only limited data.\nOpen Setup to grant Root or Shizuku.");
        } else if (!query.isEmpty()) {
            emptyText.setText("No processes match your search.");
        } else {
            emptyText.setText("No processes to show.");
        }
    }

    // ---------------- sampling ----------------

    @Override
    public void onSample(Sampler.Snapshot snap) {
        last = snap;
        if (snap.procs != null) {
            for (ProcInfo p : snap.procs) {
                if (p.pkg == null) {
                    p.pkg = apps.packageFor(p.uid, p.name);
                }
            }
            all = snap.procs;
        }
        perf.update(snap);
        // Header totals
        long usedKb = snap.memTotalKb - snap.memAvailKb;
        float memPct = snap.memTotalKb > 0 ? (usedKb * 100.0f) / snap.memTotalKb : 0;
        hMem.setText(String.format(Ui.US, "%.0f%%", memPct));
        hCpu.setText(snap.cpuValid ? Ui.pct(snap.cpuTotal) : "–");
        hGpu.setText(snap.gpuMemKb >= 0 ? Ui.mem(snap.gpuMemKb) : "–");
        hNet.setText(snap.netRxBps >= 0 ? Ui.rateFull(snap.netRxBps) : "–");
        colNetBox.setVisibility(snap.netOk && !compact ? View.VISIBLE : View.GONE);
        if (tab == TAB_PROCS) {
            if (allMode) {
                allPage.update(snap, all);
            } else {
                render();
            }
        }
        updateBanner(snap.shell, snap.error);
        if (Cleaner.phase == Cleaner.Phase.MEASURING && Cleaner.availBeforeKb >= 0) {
            Cleaner.finish(snap.memAvailKb - Cleaner.availBeforeKb);
        }
        if (tab == TAB_SETTINGS) {
            syncSettings();
        }
    }

    private void render() {
        if (adapter == null) {
            return;
        }
        List<ProcInfo> filtered = new ArrayList<>();
        for (ProcInfo p : all) {
            boolean launchable = p.pkg != null && apps.isLaunchable(p.pkg);
            if (filter == Filter.APPS && !launchable) {
                continue;
            }
            if (filter == Filter.SYSTEM && launchable) {
                continue;
            }
            if (!query.isEmpty()) {
                String hay = p.name + " " + p.pid + " " + (p.pkg == null ? "" : p.pkg + " " + apps.label(p.pkg));
                if (!hay.toLowerCase(Locale.US).contains(query)) {
                    continue;
                }
            }
            filtered.add(p);
        }
        LinkedHashMap<String, ProcAdapter.Group> groups = new LinkedHashMap<>();
        List<ProcInfo> singles = new ArrayList<>();
        for (ProcInfo p : filtered) {
            if (p.pkg == null) {
                singles.add(p);
            } else {
                ProcAdapter.Group g = groups.get(p.pkg);
                if (g == null) {
                    g = new ProcAdapter.Group();
                    g.pkg = p.pkg;
                    g.uid = p.uid;
                    groups.put(p.pkg, g);
                }
                g.add(p);
            }
        }
        List<ProcAdapter.Row> rows = new ArrayList<>();
        for (ProcInfo p : singles) {
            rows.add(new ProcAdapter.Row(p, null, false));
        }
        for (ProcAdapter.Group g : groups.values()) {
            if (g.procs.size() == 1) {
                rows.add(new ProcAdapter.Row(g.procs.get(0), null, false));
            } else {
                rows.add(new ProcAdapter.Row(null, g, false));
            }
        }
        Collections.sort(rows, this::compareRows);
        List<ProcAdapter.Row> out = new ArrayList<>();
        long totalKb = 0;
        int procCount = 0;
        for (ProcAdapter.Row row : rows) {
            out.add(row);
            totalKb += row.memKb();
            if (row.g == null) {
                procCount++;
            } else {
                procCount += row.g.procs.size();
                if (expanded.contains(row.g.pkg)) {
                    row.expanded = true;
                    List<ProcAdapter.Row> children = new ArrayList<>();
                    for (ProcInfo p : row.g.procs) {
                        children.add(new ProcAdapter.Row(p, null, true));
                    }
                    Collections.sort(children, this::compareRows);
                    out.addAll(children);
                }
            }
        }
        countView.setText(rows.size() + " apps · " + procCount + " processes · " + Ui.mem(totalKb));
        adapter.set(out, last != null && last.netOk);
        updateEmpty();
    }

    private int compareRows(ProcAdapter.Row a, ProcAdapter.Row b) {
        switch (sort) {
            case GPU:
                return Long.compare(b.gpuKb(), a.gpuKb());
            case NET:
                return Long.compare(b.netBytes(), a.netBytes());
            case CPU:
                return Float.compare(b.cpu(), a.cpu());
            default:
                return Long.compare(b.memKb(), a.memKb());
        }
    }

    // ---------------- clean ----------------

    private void confirmClean() {
        if (last == null || last.procs == null) {
            Toast.makeText(this, "No data yet — wait for the first sample.", Toast.LENGTH_SHORT).show();
            return;
        }
        if (Cleaner.phase != Cleaner.Phase.IDLE) {
            Toast.makeText(this, Cleaner.step, Toast.LENGTH_SHORT).show();
            return;
        }
        final List<ProcInfo> snapshotProcs = new ArrayList<>(all);
        final long availBefore = last.memAvailKb;
        Toast.makeText(this, "Preparing…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            Cleaner.Plan plan = Cleaner.prepare(this, snapshotProcs);
            runOnUiThread(() -> showCleanDialog(plan, availBefore));
        }, "clean-prepare").start();
    }

    private void showCleanDialog(Cleaner.Plan plan, long availBefore) {
        ScrollView scroll = new ScrollView(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(4), dp(4), dp(4), dp(4));
        TextView summary = text(14, t.text, false);
        StringBuilder sb = new StringBuilder();
        sb.append(plan.procs.size()).append(" cached processes (").append(Ui.mem(plan.procKb)).append(") will be stopped.");
        if (plan.recentsKnown) {
            sb.append("\n").append(plan.tasks.size()).append(" Recents apps can also be closed.");
        }
        appendSkipped(sb, "Skipped — service running", plan.skippedService);
        appendSkipped(sb, "Skipped — locked", plan.skippedLocked);
        appendSkipped(sb, "Skipped — media playing", plan.skippedMedia);
        summary.setText(sb.toString());
        col.addView(summary, lp());
        CheckBox recentsBox = new CheckBox(this);
        recentsBox.setText("Also close Recents apps");
        recentsBox.setChecked(App.closeRecents(this));
        recentsBox.setEnabled(plan.recentsKnown && !plan.tasks.isEmpty());
        LinearLayout.LayoutParams cbLp = lp();
        cbLp.topMargin = dp(10);
        col.addView(recentsBox, cbLp);
        scroll.addView(col);
        new AlertDialog.Builder(this)
                .setTitle("Clean background apps?")
                .setView(scroll)
                .setPositiveButton("Clean", (d, w) -> {
                    boolean closeRecents = recentsBox.isChecked();
                    App.setCloseRecents(this, closeRecents);
                    Cleaner.start(plan, closeRecents, availBefore);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void appendSkipped(StringBuilder sb, String title, Set<String> pkgs) {
        if (pkgs.isEmpty()) {
            return;
        }
        sb.append("\n\n").append(title).append(" (").append(pkgs.size()).append("):\n");
        int shown = 0;
        for (String p : pkgs) {
            sb.append("  • ").append(apps.label(p)).append('\n');
            if (++shown >= 8) {
                sb.append("  • …\n");
                break;
            }
        }
    }

    @Override
    public void onCleanChanged() {
        runOnUiThread(() -> {
            if (Cleaner.phase != Cleaner.Phase.IDLE) {
                cleanBtn.setText(Cleaner.step.isEmpty() ? "Cleaning…" : Cleaner.step);
                cleanBtn.setEnabled(false);
            } else {
                cleanBtn.setText("Clean");
                cleanBtn.setEnabled(true);
                String res = Cleaner.takeResult();
                if (res != null) {
                    Toast.makeText(this, res, Toast.LENGTH_LONG).show();
                    sampler.refreshForced();
                }
            }
        });
    }

    // ---------------- details / actions ----------------

    private void showDetail(ProcInfo p) {
        String label = p.pkg != null ? apps.label(p.pkg) : p.name;
        StringBuilder sb = new StringBuilder();
        sb.append("Process: ").append(p.name).append('\n');
        if (p.pkg != null) {
            sb.append("Package: ").append(p.pkg).append('\n');
        }
        sb.append("PID: ").append(p.pid).append("   UID: ").append(p.uid)
                .append("   Threads: ").append(p.threads).append('\n');
        if (p.oom != null) {
            sb.append("Category: ").append(ProcInfo.oomLabel(p.oom)).append('\n');
        }
        sb.append("Started: ").append(since(p.startMs));
        sb.append("\nPSS: ").append(Ui.mem(p.pssKb)).append("   RSS: ").append(Ui.mem(p.rssKb));
        sb.append("\nGPU memory: ").append(p.gpuKb > 0 ? Ui.mem(p.gpuKb) : "–");
        sb.append("\nCPU: ").append(Ui.pct(p.cpu));
        if (p.isApp() && p.rxBytes >= 0) {
            sb.append("\nNetwork since boot (uid): ↓").append(Ui.bytesFull(p.rxBytes))
                    .append("  ↑").append(Ui.bytesFull(p.txBytes));
        }
        boolean dangerous = !p.isApp() || "pers".equals(p.oom) || "sys".equals(p.oom);
        if (dangerous) {
            sb.append("\n\nThis is a system process. Stopping it can make the device unstable or restart it.");
        }
        List<Object[]> actions = new ArrayList<>();
        if (p.pkg != null && apps.packageCertain(p.uid, p.name, p.pkg)) {
            final String pkg = p.pkg;
            if (apps.isLaunchable(pkg)) {
                actions.add(new Object[]{"Open", (Runnable) () -> openApp(pkg)});
            }
            actions.add(new Object[]{"App info", (Runnable) () -> openAppInfo(pkg)});
            actions.add(new Object[]{"Force stop", (Runnable) () -> confirmThen(dangerous, label, () -> {
                new Thread(() -> {
                    boolean ok = Shell.forceStop(pkg);
                    toastResult(ok ? "Force-stopped: " + label : "Failed to force-stop " + label);
                }, "exec").start();
            })});
        } else {
            actions.add(new Object[]{"Kill process", (Runnable) () -> confirmThen(true, label, () -> {
                new Thread(() -> {
                    boolean ok = killGuarded(p);
                    toastResult(ok ? "Killed: " + label : "Process already stopped; nothing killed.");
                }, "exec").start();
            })});
        }
        if (p.pkg != null) {
            actions.add(new Object[]{"Copy package", (Runnable) () -> copyText(p.pkg)});
        }
        actions.add(new Object[]{"Copy PID", (Runnable) () -> copyText(String.valueOf(p.pid))});
        showActions(label, sb.toString(), actions);
    }

    private void showGroupDetail(ProcAdapter.Group g) {
        String label = apps.label(g.pkg);
        StringBuilder sb = new StringBuilder();
        sb.append("Package: ").append(g.pkg).append("   UID: ").append(g.uid);
        sb.append("\nTotal PSS: ").append(Ui.mem(g.memKb()))
                .append("   GPU: ").append(g.gpuKb() > 0 ? Ui.mem(g.gpuKb()) : "–")
                .append("   CPU: ").append(Ui.pct(g.cpu())).append('\n');
        long net = g.netBytes();
        if (net >= 0) {
            sb.append("Network since boot: ").append(Ui.bytesFull(net)).append('\n');
        }
        sb.append('\n').append(g.procs.size()).append(" processes:\n");
        for (ProcInfo p : g.procs) {
            sb.append("  • ").append(p.name).append("  pid ").append(p.pid)
                    .append("  ").append(Ui.mem(p.memKb()));
            String ol = ProcInfo.oomLabel(p.oom);
            if (!ol.isEmpty()) {
                sb.append("  ").append(ol);
            }
            sb.append('\n');
        }
        boolean dangerous = "pers".equals(g.oom) || "sys".equals(g.oom);
        List<Object[]> actions = new ArrayList<>();
        final String pkg = g.pkg;
        if (apps.isLaunchable(pkg)) {
            actions.add(new Object[]{"Open", (Runnable) () -> openApp(pkg)});
        }
        actions.add(new Object[]{"App info", (Runnable) () -> openAppInfo(pkg)});
        boolean certain = false;
        for (ProcInfo p : g.procs) {
            certain |= apps.packageCertain(p.uid, p.name, pkg);
        }
        if (certain) {
            actions.add(new Object[]{"Force stop", (Runnable) () -> confirmThen(dangerous, label, () -> {
                new Thread(() -> {
                    boolean ok = Shell.forceStop(pkg);
                    toastResult(ok ? "Force-stopped: " + label : "Failed to force-stop " + label);
                }, "exec").start();
            })});
        }
        actions.add(new Object[]{"Copy package", (Runnable) () -> copyText(pkg)});
        showActions(label, sb.toString(), actions);
    }

    /** Kill only if the pid still belongs to the same process (starttime guard). */
    private boolean killGuarded(ProcInfo p) {
        return Safety.killGuarded(p);
    }

    private void showActions(String title, String message, List<Object[]> actions) {
        ScrollView scroll = new ScrollView(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(20), dp(12), dp(20), dp(8));
        TextView msg = text(14, t.text, false);
        msg.setText(message);
        col.addView(msg, lp());
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(title).setView(scroll).create();
        for (Object[] a : actions) {
            TextView btn = chip((String) a[0], v -> {
                dialog.dismiss();
                ((Runnable) a[1]).run();
            });
            LinearLayout.LayoutParams blp = lp();
            blp.topMargin = dp(8);
            col.addView(btn, blp);
        }
        scroll.addView(col);
        dialog.show();
    }

    private void confirmThen(boolean dangerous, String label, Runnable action) {
        if (!dangerous) {
            action.run();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Stop " + label + "?")
                .setMessage("This can make the device unstable or restart it. Continue?")
                .setPositiveButton("Stop", (d, w) -> action.run())
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void toastResult(String msg) {
        runOnUiThread(() -> {
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
            sampler.refreshForced();
        });
    }

    private void openApp(String pkg) {
        try {
            Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
            if (i != null) {
                startActivity(i);
            }
        } catch (Exception ignored) {
        }
    }

    private void openAppInfo(String pkg) {
        try {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + pkg)));
        } catch (Exception ignored) {
        }
    }

    private void copyText(String s) {
        ClipboardManager cm = getSystemService(ClipboardManager.class);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("SystemMonitor", s));
            Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show();
        }
    }

    private static String since(long startMs) {
        if (startMs <= 0) {
            return "–";
        }
        long sec = Math.max(0L, System.currentTimeMillis() - startMs) / 1000;
        String rel;
        if (sec < 60) {
            rel = sec + "s ago";
        } else if (sec < 3600) {
            rel = (sec / 60) + "m ago";
        } else if (sec < 86400) {
            rel = (sec / 3600) + "h " + ((sec % 3600) / 60) + "m ago";
        } else {
            rel = (sec / 86400) + "d ago";
        }
        return new SimpleDateFormat("HH:mm", Locale.US).format(new Date(startMs)) + " (" + rel + ")";
    }

    // ---------------- settings page ----------------

    private View buildSettings() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(14), dp(8), dp(14), dp(16));
        col.addView(sectionTitle("Refresh speed"));
        TextView speedDesc = text(13, t.text2, false);
        speedDesc.setText("How often data is sampled. Faster = smoother graphs, slightly more CPU and battery use.");
        col.addView(speedDesc, lp());
        LinearLayout speedRow = row();
        LinearLayout.LayoutParams srLp = lp();
        srLp.topMargin = dp(8);
        for (int i = 0; i < SPEEDS.length; i++) {
            final int ms = SPEEDS[i];
            speedChips[i] = chip(compact ? SPEED_NAMES[i].replace(" (", "\n").replace(")", "") : SPEED_NAMES[i], v -> {
                App.setSpeed(this, ms);
                sampler.setInterval(ms == 0 ? 2000 : ms);
                sampler.setPaused(ms == 0);
                perf.setInterval(ms == 0 ? 2000 : ms);
                syncSettings();
                sampler.refreshForced();
            });
            LinearLayout.LayoutParams clp = chipLp();
            clp.width = 0;
            clp.weight = 1.0f;
            if (i == 0) {
                clp.leftMargin = 0;
            }
            speedRow.addView(speedChips[i], clp);
        }
        col.addView(speedRow, srLp);

        col.addView(sectionTitle("Security"));
        wdStatus = text(13, t.text2, false);
        col.addView(wdStatus, lp());
        LinearLayout wdRow = row();
        wdAutoBtn = chip("", v -> {
            App.setAutoWdOff(this, !App.autoWdOff(this));
            syncSettings();
        });
        wdRow.addView(wdAutoBtn, chipLp());
        TextView wdNow = chip("Turn off now", v -> new Thread(() -> {
            boolean ok = Shell.setWirelessDebuggingOff();
            runOnUiThread(() -> {
                Toast.makeText(this, ok ? "Wireless debugging turned off" : "Failed (root required)", Toast.LENGTH_SHORT).show();
                syncSettings();
            });
        }, "wd-now").start());
        wdRow.addView(wdNow, chipLp());
        LinearLayout.LayoutParams wdLp = lp();
        wdLp.topMargin = dp(8);
        col.addView(wdRow, wdLp);

        col.addView(sectionTitle("System access"));
        rootStatus = text(13, t.text2, false);
        col.addView(rootStatus, lp());
        TextView guide = chip("Open setup guide", v -> showTab(TAB_SETUP));
        LinearLayout.LayoutParams gLp = lp();
        gLp.topMargin = dp(8);
        LinearLayout guideRow = row();
        guideRow.addView(guide, chipLp());
        col.addView(guideRow, gLp);

        col.addView(sectionTitle("Tools"));
        LinearLayout toolsRow = row();
        TextView exportBtn = chip("Export process list", v -> exportProcesses());
        toolsRow.addView(exportBtn, chipLp());
        TextView copyBtn = chip("Copy process list", v -> copyText(processListText()));
        toolsRow.addView(copyBtn, chipLp());
        col.addView(toolsRow, lp());

        col.addView(sectionTitle("About"));
        TextView about = text(13, t.text2, false);
        about.setText("SystemMonitor 3.0\n"
                + "All system data is read and shown on this device only; no internet is used.\n"
                + "System access through root (su) or Shizuku — your choice in Setup.");
        col.addView(about, lp());
        scroll.addView(col);
        return scroll;
    }

    private TextView sectionTitle(String s) {
        TextView tv = text(16, t.text, true);
        tv.setText(s);
        LinearLayout.LayoutParams lp = lp();
        lp.topMargin = dp(16);
        lp.bottomMargin = dp(4);
        tv.setLayoutParams(lp);
        return tv;
    }

    private void syncSettings() {
        int speed = App.speed(this);
        for (int i = 0; i < SPEEDS.length; i++) {
            boolean sel = SPEEDS[i] == speed;
            speedChips[i].setBackground(Ui.pressable(sel ? t.chipOn : t.chip, t.cardPressed, dp(8)));
            speedChips[i].setTextColor(sel ? -1 : t.text);
        }
        boolean wdOn = App.wirelessDebuggingOn(this);
        wdStatus.setText(wdOn ? "Wireless debugging is ON." : "Wireless debugging is off.");
        wdAutoBtn.setText("Auto-off: " + (App.autoWdOff(this) ? "On" : "Off"));
        Shell.State st = last != null ? last.shell : null;
        Shell.Backend backend = Shell.backend(this);
        String backendName = backend == Shell.Backend.SHIZUKU ? "Shizuku" : "Root";
        rootStatus.setText(st == Shell.State.ROOT ? "Backend: Root — granted (uid 0)."
                : st == Shell.State.SHIZUKU ? "Backend: Shizuku — ready (uid " + Math.max(0, Shell.shizukuUid()) + ")."
                : st == Shell.State.FALLBACK ? "Backend: " + backendName + " — not available, limited data mode."
                : st == Shell.State.NONE ? "No shell available."
                : "Checking…");
    }

    private String processListText() {
        StringBuilder sb = new StringBuilder();
        sb.append("SystemMonitor process list — ")
                .append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date()))
                .append('\n');
        for (ProcInfo p : all) {
            sb.append(p.name).append("  pid ").append(p.pid)
                    .append("  uid ").append(p.uid)
                    .append("  ").append(Ui.mem(p.memKb()))
                    .append("  CPU ").append(Ui.pct(p.cpu));
            if (p.pkg != null) {
                sb.append("  ").append(p.pkg);
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    private void exportProcesses() {
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(Intent.EXTRA_SUBJECT, "SystemMonitor process list");
        send.putExtra(Intent.EXTRA_TEXT, processListText());
        try {
            startActivity(Intent.createChooser(send, "Export process list"));
        } catch (Exception ignored) {
        }
    }

    // ---------------- small helpers ----------------

    private int dp(float v) {
        return Ui.dp(this, v);
    }

    private LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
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
        TextView tv = new TextView(this);
        tv.setTextSize(sizeSp);
        tv.setTextColor(color);
        if (bold) {
            tv.setTypeface(Typeface.DEFAULT_BOLD);
        }
        return tv;
    }

    private TextView chip(String label, View.OnClickListener listener) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(13);
        tv.setTextColor(t.text);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(12), dp(8), dp(12), dp(8));
        tv.setBackground(Ui.pressable(t.chip, t.chipOn, dp(8)));
        tv.setOnClickListener(listener);
        return tv;
    }
}
