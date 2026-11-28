package com.systemmonitor.root;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.system.Os;
import android.system.OsConstants;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Samples system data with batched shell scripts (same commands the original
 * SystemMonitor runs through Shizuku, here through root `su` — or plain `sh`
 * as a partial-data fallback). Parsers are pure static functions so they can
 * be unit-tested on the JVM.
 */
final class Sampler {
    private static final long MEM_FULL_MS = 20000;
    private static final long MEM_LIGHT_MS = 10000;
    private static final Pattern TEMP_RE = Pattern.compile("mValue=([0-9.]+), mType=(\\d+)");

    static final int VIEW_OTHER = 0;
    static final int VIEW_PROCS = 1;
    static final int VIEW_PERF = 2;

    interface Listener {
        void onSample(Snapshot snapshot);
    }

    static final class Snapshot {
        long[] coreFreqKhz;
        long[] coreMaxKhz;
        float[] corePct;
        long cpuFreqKhz;
        float cpuTotal;
        boolean cpuValid;
        String deviceName;
        String error;
        String gpuModel;
        long memAvailKb;
        long memBuffersKb;
        long memCachedKb;
        boolean memPending;
        long memTotalKb;
        int ncpu;
        boolean netOk;
        int procCount;
        List<ProcInfo> procs;
        String socName;
        long swapFreeKb;
        long swapTotalKb;
        int threadCount;
        Shell.State shell = Shell.State.NONE;
        long gpuMemKb = -1;
        float cpuTemp = -1.0f;
        float gpuTemp = -1.0f;
        float battTemp = -1.0f;
        float diskReadBps = -1.0f;
        float diskWriteBps = -1.0f;
        float netRxBps = -1.0f;
        float netTxBps = -1.0f;
        // Battery (BatteryManager, no shell needed)
        int battLevel = -1;
        float battTempC = -1.0f;
        int battVoltageMv = -1;
        String battHealth = "";
        String battStatus = "";
        String battTech = "";
        // Thermal zones: list of [type, tempC-as-string]
        List<String[]> thermalZones;
        // GPU busy % from sysfs (root only), -1 unknown
        float gpuBusyPct = -1.0f;
    }

    private final Context ctx;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Object lock = new Object();
    private final Object sampleLock = new Object();
    private final Object memLock = new Object();
    private final String mark = "@@" + Long.toHexString(new SecureRandom().nextLong() | Long.MIN_VALUE);
    private final long bootMs;
    private final long clkTck;
    private final Net net;

    private volatile Listener listener;
    private volatile boolean running;
    private volatile int generation;
    private volatile int memGeneration;
    private volatile boolean paused;
    private volatile boolean forceOnce;
    private volatile int intervalMs = 2000;
    private volatile int view = VIEW_OTHER;
    private boolean wake;
    private boolean memWake;
    private volatile boolean memReady;
    private volatile long lastFullAt = -1;
    private volatile long lastLightAt = -1;
    private boolean staticLoaded;
    private boolean netGrantTried;

    private long[] coreMaxKhz;
    private String deviceName;
    private String socName;
    private String gpuModel;
    private long gpuTotalKb = -1;
    private float cpuTemp = -1.0f;
    private float gpuTemp = -1.0f;
    private float battTemp = -1.0f;
    private float gpuBusyPct = -1.0f;
    private List<String[]> thermalZones;

    private Map<Integer, long[]> prevStat = new HashMap<>();
    private final Map<Integer, long[]> pssByPid = new HashMap<>();
    private final Map<Integer, String> oomByPid = new HashMap<>();
    private final Map<Integer, Long> gpuByPid = new HashMap<>();
    private long prevTotal;
    private long prevIdle;
    private long[] prevCoreTotal = new long[0];
    private long[] prevCoreIdle = new long[0];
    private long prevPgIn = -1;
    private long prevPgOut = -1;
    private long prevVmAt;

    Sampler(Context context, Listener listener) {
        this.ctx = context.getApplicationContext();
        this.listener = listener;
        this.bootMs = System.currentTimeMillis() - SystemClock.elapsedRealtime();
        this.clkTck = clkTck();
        this.net = new Net(context, bootMs);
    }

    private static long clkTck() {
        try {
            long v = Os.sysconf(OsConstants._SC_CLK_TCK);
            return v > 0 ? v : 100L;
        } catch (Throwable t) {
            return 100L;
        }
    }

    // ---------------- shell scripts (identical to the original) ----------------

    private String tickCmd() {
        return "cat /proc/stat; echo; echo " + mark + "PS; ps -A -o PID,UID,RSS,NAME; echo; echo " + mark
                + "FQ; cat /sys/devices/system/cpu/cpu[0-9]*/cpufreq/scaling_cur_freq 2>/dev/null; echo; echo " + mark
                + "VM; grep -E '^pgpg(in|out) ' /proc/vmstat; echo; echo " + mark
                + "ST; cat /proc/[0-9]*/stat 2>/dev/null";
    }

    private String staticCmd() {
        return "cat /sys/devices/system/cpu/cpu[0-9]*/cpufreq/cpuinfo_max_freq 2>/dev/null; echo; echo " + mark
                + "DV; getprop ro.product.marketname; echo; echo " + mark
                + "SC; getprop ro.soc.manufacturer; getprop ro.soc.model";
    }

    private String memCmd(boolean full) {
        StringBuilder sb = new StringBuilder();
        sb.append(full ? "timeout 12 dumpsys meminfo -c; " : "");
        sb.append("echo; echo ").append(mark).append("GPU; timeout 3 dumpsys gpu --gpumem; echo; echo ");
        sb.append(mark).append("TH; timeout 3 dumpsys thermalservice; echo; echo ");
        sb.append(mark).append("GM; cat /sys/class/kgsl/kgsl-3d0/gpu_model /sys/kernel/gpu/gpu_model 2>/dev/null; echo; echo ");
        sb.append(mark).append("TZ; for d in /sys/class/thermal/thermal_zone*; do t=$(cat $d/type 2>/dev/null); v=$(cat $d/temp 2>/dev/null); [ -n \"$t\" ] && echo \"$t $v\"; done; echo; echo ");
        sb.append(mark).append("GB; cat /sys/class/kgsl/kgsl-3d0/gpu_busy_percentage /sys/kernel/gpu/gpu_busy 2>/dev/null | head -1");
        return sb.toString();
    }

    private String[] sections(String out, int expect, String... tags) {
        StringBuilder sb = new StringBuilder("\n");
        sb.append(Pattern.quote(mark)).append("(?:");
        for (int i = 0; i < tags.length; i++) {
            sb.append(i == 0 ? "" : "|").append(tags[i]);
        }
        sb.append(")\n");
        String[] parts = out.split(sb.toString(), -1);
        return parts.length == expect ? parts : null;
    }

    // ---------------- lifecycle ----------------

    void start() {
        if (running) {
            return;
        }
        running = true;
        synchronized (lock) {
            wake = false;
        }
        final int gen = ++generation;
        Thread t = new Thread(() -> loop(gen), "sampler-" + gen);
        t.setPriority(4);
        t.start();
    }

    void stop() {
        running = false;
        synchronized (lock) {
            lock.notifyAll();
        }
        synchronized (memLock) {
            memLock.notifyAll();
        }
    }

    void release() {
        stop();
        listener = null;
    }

    void setView(int v) {
        if (view == v) {
            return;
        }
        view = v;
        wakeMem();
    }

    private void wakeMem() {
        synchronized (memLock) {
            memWake = true;
            memLock.notifyAll();
        }
    }

    private boolean alive(int gen) {
        return running && gen == generation;
    }

    void setPaused(boolean p) {
        paused = p;
        if (!p) {
            refreshNow();
            wakeMem();
        }
    }

    boolean isPaused() {
        return paused;
    }

    void setInterval(int ms) {
        intervalMs = ms;
    }

    int interval() {
        return intervalMs;
    }

    void refreshForced() {
        forceOnce = true;
        refreshNow();
    }

    void refreshNow() {
        synchronized (lock) {
            wake = true;
            lock.notifyAll();
        }
    }

    private void loop(int gen) {
        long nextAt = SystemClock.elapsedRealtime();
        boolean first = true;
        while (alive(gen)) {
            int step = intervalMs;
            if (first) {
                step = Math.min(step, 1000);
            }
            nextAt += step;
            boolean force = forceOnce;
            forceOnce = false;
            if (!paused || force) {
                Snapshot snap = new Snapshot();
                synchronized (sampleLock) {
                    if (!alive(gen)) {
                        return;
                    }
                    if (first) {
                        prevStat = new HashMap<>();
                        prevIdle = 0;
                        prevTotal = 0;
                        prevCoreTotal = new long[0];
                        prevCoreIdle = new long[0];
                        prevPgIn = -1;
                        prevPgOut = -1;
                        net.resetRate();
                        first = false;
                    }
                    readMeminfo(snap);
                    readBattery(snap);
                    snap.shell = Shell.state(ctx);
                    if (snap.shell != Shell.State.NONE) {
                        try {
                            if (!staticLoaded) {
                                loadStatic();
                            }
                            tick(snap);
                            startMemLoop(gen);
                            snap.coreMaxKhz = coreMaxKhz;
                            snap.deviceName = deviceName;
                            snap.socName = socName;
                            applyPss(snap);
                            applyNet(snap);
                        } catch (Exception e) {
                            snap.error = e.getMessage();
                            tickDirect(snap);
                        }
                    } else {
                        tickDirect(snap);
                    }
                    if (!alive(gen)) {
                        return;
                    }
                    post(snap, gen);
                }
            }
            synchronized (lock) {
                try {
                    long now = SystemClock.elapsedRealtime();
                    if (paused || nextAt < now) {
                        nextAt = now;
                    }
                    while (alive(gen) && !wake) {
                        long left = nextAt - SystemClock.elapsedRealtime();
                        if (left <= 0 && !paused) {
                            break;
                        }
                        lock.wait(paused ? 1000L : Math.max(1L, left));
                    }
                    if (wake || paused) {
                        nextAt = SystemClock.elapsedRealtime();
                    }
                    wake = false;
                } catch (InterruptedException ignored) {
                }
            }
        }
    }

    private void post(Snapshot snap, int gen) {
        main.post(() -> {
            Listener l = listener;
            if (l != null && alive(gen)) {
                l.onSample(snap);
            }
        });
    }

    private void startMemLoop(int gen) {
        if (memGeneration == gen) {
            return;
        }
        memGeneration = gen;
        Thread t = new Thread(() -> memLoop(gen), "sampler-mem-" + gen);
        t.setPriority(4);
        t.start();
    }

    private void memLoop(int gen) {
        while (alive(gen)) {
            int v = view;
            if (!paused && v != VIEW_OTHER && Shell.state(ctx) != Shell.State.NONE) {
                boolean full = v == VIEW_PROCS;
                long last = full ? lastFullAt : lastLightAt;
                long period = Math.max(full ? MEM_FULL_MS : MEM_LIGHT_MS, intervalMs);
                long now = SystemClock.elapsedRealtime();
                if (last < 0 || now - last >= period) {
                    lastLightAt = now;
                    if (full) {
                        lastFullAt = now;
                    }
                    try {
                        runMeminfo(full);
                    } catch (Exception ignored) {
                    }
                    boolean becameReady = full ? !memReady : last < 0;
                    if (full) {
                        memReady = true;
                    }
                    if (becameReady && alive(gen)) {
                        refreshNow();
                    }
                    continue;
                }
                waitMem((last + period) - now);
            } else {
                waitMem(paused || v == VIEW_OTHER ? 5000L : 2000L);
            }
        }
    }

    private void waitMem(long ms) {
        long until = SystemClock.elapsedRealtime() + ms;
        synchronized (memLock) {
            while (running && !memWake) {
                long left = until - SystemClock.elapsedRealtime();
                if (left <= 0) {
                    break;
                }
                try {
                    memLock.wait(left);
                } catch (InterruptedException e) {
                    return;
                }
            }
            memWake = false;
        }
    }

    // ---------------- direct (no-shell) reads ----------------

    private void readMeminfo(Snapshot snap) {
        try (BufferedReader br = new BufferedReader(new FileReader("/proc/meminfo"))) {
            String line;
            while ((line = br.readLine()) != null) {
                long kb = kbOf(line);
                if (line.startsWith("MemTotal:")) {
                    snap.memTotalKb = kb;
                } else if (line.startsWith("MemAvailable:")) {
                    snap.memAvailKb = kb;
                } else if (line.startsWith("SwapTotal:")) {
                    snap.swapTotalKb = kb;
                } else if (line.startsWith("SwapFree:")) {
                    snap.swapFreeKb = kb;
                } else if (line.startsWith("Cached:")) {
                    snap.memCachedKb = kb;
                } else if (line.startsWith("Buffers:")) {
                    snap.memBuffersKb = kb;
                }
            }
        } catch (IOException ignored) {
        }
    }

    private void readBattery(Snapshot snap) {
        try {
            Intent i = ctx.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (i == null) {
                return;
            }
            int level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
            if (level >= 0 && scale > 0) {
                snap.battLevel = level * 100 / scale;
            }
            int temp = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1);
            if (temp >= 0) {
                snap.battTempC = temp / 10.0f;
            }
            snap.battVoltageMv = i.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1);
            snap.battTech = i.getStringExtra(BatteryManager.EXTRA_TECHNOLOGY);
            if (snap.battTech == null) {
                snap.battTech = "";
            }
            switch (i.getIntExtra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_UNKNOWN)) {
                case BatteryManager.BATTERY_HEALTH_GOOD:
                    snap.battHealth = "Good";
                    break;
                case BatteryManager.BATTERY_HEALTH_OVERHEAT:
                    snap.battHealth = "Overheat";
                    break;
                case BatteryManager.BATTERY_HEALTH_DEAD:
                    snap.battHealth = "Dead";
                    break;
                case BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE:
                    snap.battHealth = "Over voltage";
                    break;
                case BatteryManager.BATTERY_HEALTH_COLD:
                    snap.battHealth = "Cold";
                    break;
                default:
                    snap.battHealth = "Unknown";
                    break;
            }
            switch (i.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)) {
                case BatteryManager.BATTERY_STATUS_CHARGING:
                    snap.battStatus = "Charging";
                    break;
                case BatteryManager.BATTERY_STATUS_DISCHARGING:
                    snap.battStatus = "Discharging";
                    break;
                case BatteryManager.BATTERY_STATUS_FULL:
                    snap.battStatus = "Full";
                    break;
                case BatteryManager.BATTERY_STATUS_NOT_CHARGING:
                    snap.battStatus = "Not charging";
                    break;
                default:
                    snap.battStatus = "Unknown";
                    break;
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Fallback when no shell is available: CPU from /proc/stat read directly,
     * network rate from TrafficStats, and our own process only. The UI is
     * never empty.
     */
    private void tickDirect(Snapshot snap) {
        try {
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new FileReader("/proc/stat"))) {
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line).append('\n');
                }
            }
            applyCpuStat(snap, sb.toString());
        } catch (IOException ignored) {
        }
        net.sampleRate();
        snap.netRxBps = net.rxBps();
        snap.netTxBps = net.txBps();
        if (snap.procs == null) {
            List<ProcInfo> own = new ArrayList<>();
            try {
                String stat = readFile("/proc/self/stat");
                long[] f = new long[20];
                if (stat != null && scanPidStat(stat, f) >= 0) {
                    ProcInfo p = new ProcInfo();
                    p.pid = android.os.Process.myPid();
                    p.uid = android.os.Process.myUid();
                    p.name = ctx.getPackageName();
                    p.pkg = ctx.getPackageName();
                    p.ticks = f[11] + f[12];
                    p.threads = (int) f[17];
                    p.startTicks = f[19];
                    p.startMs = bootMs + (f[19] * 1000) / clkTck;
                    own.add(p);
                }
            } catch (Throwable ignored) {
            }
            snap.procs = own;
            snap.procCount = own.size();
            snap.threadCount = own.isEmpty() ? 0 : own.get(0).threads;
        }
        snap.coreMaxKhz = coreMaxKhz;
        snap.deviceName = deviceName;
        snap.socName = socName;
        applyPss(snap);
    }

    private static String readFile(String path) {
        try (BufferedReader br = new BufferedReader(new FileReader(path))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append('\n');
            }
            return sb.toString();
        } catch (IOException e) {
            return null;
        }
    }

    // ---------------- tick ----------------

    private void tick(Snapshot snap) throws IOException {
        Shell.Result r = Shell.runOut(tickCmd());
        if (!r.ok() && r.out.isEmpty()) {
            throw new IOException("shell: " + (r.err.isEmpty() ? "exit code " + r.code : r.err.trim()));
        }
        String[] sec = sections(r.out, 5, "PS", "FQ", "VM", "ST");
        if (sec == null) {
            throw new IOException("unexpected shell output");
        }

        applyCpuStat(snap, sec[0]);

        // FQ: per-core current freq (kHz)
        long[] freqs = parseFreqs(sec[2]);
        if (freqs.length > 0) {
            snap.coreFreqKhz = freqs;
            long sum = 0;
            for (long f : freqs) {
                sum += f;
            }
            snap.cpuFreqKhz = sum / freqs.length;
        }

        // VM: disk read/write rate from pgpgin/pgpgout (KB)
        long[] vm = parseVmstat(sec[3]);
        long now = SystemClock.elapsedRealtime();
        if (vm[0] >= 0 && prevPgIn >= 0 && now > prevVmAt) {
            float dt = (now - prevVmAt) / 1000.0f;
            snap.diskReadBps = (Math.max(0L, vm[0] - prevPgIn) * 1024.0f) / dt;
            snap.diskWriteBps = (Math.max(0L, vm[1] - prevPgOut) * 1024.0f) / dt;
        }
        if (vm[0] >= 0) {
            prevPgIn = vm[0];
            prevPgOut = vm[1];
            prevVmAt = now;
        }

        // ST: /proc/[0-9]*/stat lines
        Map<Integer, long[]> statMap = new HashMap<>(prevStat.size() + 16);
        long[] f = new long[20];
        int procCount = 0;
        int threadCount = 0;
        for (String line : sec[4].split("\n")) {
            if (line.isEmpty()) {
                continue;
            }
            int pid = scanPidStat(line, f);
            if (pid < 0) {
                continue;
            }
            procCount++;
            threadCount += (int) f[17];
            if (pid != 2 && f[1] != 2) {
                statMap.put(pid, new long[]{f[11] + f[12], f[17], f[19]});
            }
        }

        // PS: ps -A -o PID,UID,RSS,NAME
        List<ProcInfo> procs = new ArrayList<>();
        String[] psLines = sec[1].split("\n");
        for (int i = 1; i < psLines.length; i++) { // skip header
            ProcInfo p = parsePsLine(psLines[i]);
            if (p == null) {
                continue;
            }
            long[] st = statMap.get(p.pid);
            p.ticks = st == null ? 0L : st[0];
            if (st != null) {
                p.threads = (int) st[1];
                p.startTicks = st[2];
                p.startMs = bootMs + (st[2] * 1000) / clkTck;
            }
            long[] prev = prevStat.get(p.pid);
            if (snap.cpuValid && prev != null && p.ticks >= prev[0] && prevTotalDelta > 0) {
                p.cpu = ((p.ticks - prev[0]) * 100.0f * snap.ncpu) / prevTotalDelta;
            }
            procs.add(p);
        }
        prevStat = statMap;
        snap.procs = procs;
        snap.procCount = procCount;
        snap.threadCount = threadCount;
    }

    private long prevTotalDelta;

    private void applyCpuStat(Snapshot snap, String statSection) {
        List<long[]> cores = new ArrayList<>();
        long total = 0;
        long idle = 0;
        for (String line : statSection.split("\n")) {
            if (!line.startsWith("cpu")) {
                continue;
            }
            long[] ti = cpuLineTotals(line);
            if (ti == null) {
                continue;
            }
            if (line.startsWith("cpu ")) {
                total = ti[0];
                idle = ti[1];
            } else {
                cores.add(ti);
            }
        }
        snap.ncpu = cores.isEmpty() ? Runtime.getRuntime().availableProcessors() : cores.size();
        if (prevCoreTotal.length == cores.size() && !cores.isEmpty()) {
            snap.corePct = new float[cores.size()];
            for (int i = 0; i < cores.size(); i++) {
                long dTotal = cores.get(i)[0] - prevCoreTotal[i];
                long dIdle = cores.get(i)[1] - prevCoreIdle[i];
                snap.corePct[i] = dTotal > 0
                        ? Math.max(0.0f, Math.min(100.0f, ((dTotal - dIdle) * 100.0f) / dTotal))
                        : 0.0f;
            }
        }
        prevCoreTotal = new long[cores.size()];
        prevCoreIdle = new long[cores.size()];
        for (int i = 0; i < cores.size(); i++) {
            prevCoreTotal[i] = cores.get(i)[0];
            prevCoreIdle[i] = cores.get(i)[1];
        }
        long dTotal = total - prevTotal;
        long dIdle = idle - prevIdle;
        prevTotalDelta = dTotal;
        boolean valid = prevTotal > 0 && dTotal > 0;
        snap.cpuTotal = valid ? ((dTotal - dIdle) * 100.0f) / dTotal : 0.0f;
        snap.cpuValid = valid;
        prevTotal = total;
        prevIdle = idle;
    }

    private void loadStatic() {
        staticLoaded = true;
        try {
            String[] sec = sections(Shell.runOut(staticCmd()).out, 3, "DV", "SC");
            if (sec == null) {
                throw new IOException("unexpected shell output");
            }
            long[] max = parseFreqs(sec[0]);
            if (max.length > 0) {
                coreMaxKhz = max;
            }
            if (sec.length > 1 && !sec[1].trim().isEmpty()) {
                deviceName = sec[1].trim();
            }
            if (sec.length > 2) {
                String soc = sec[2].trim().replace('\n', ' ').replaceAll("\\s+", " ");
                if (!soc.isEmpty()) {
                    socName = Soc.pretty(soc);
                }
            }
        } catch (Exception e) {
            staticLoaded = false;
        }
    }

    private void runMeminfo(boolean full) throws IOException {
        String[] sec = sections(Shell.runOut(memCmd(full)).out, 6, "GPU", "TH", "GM", "TZ", "GB");
        if (sec == null) {
            return;
        }
        Map<Integer, long[]> pss = new HashMap<>();
        Map<Integer, String> oom = new HashMap<>();
        if (!full || sec[0].contains("\ntuning,")) {
            parseMeminfoCsv(sec[0], pss, oom);
        }
        long[] gpuTotal = new long[1];
        Map<Integer, Long> gpu = parseGpuMem(sec[1], gpuTotal);
        float[] temps = parseThermals(sec[2]);
        String gm = sec[3].trim();
        int nl = gm.indexOf('\n');
        if (nl > 0) {
            gm = gm.substring(0, nl).trim();
        }
        List<String[]> zones = parseThermalZones(sec[4]);
        float busy = parseGpuBusy(sec[5]);
        synchronized (pssByPid) {
            if (full) {
                pssByPid.clear();
                pssByPid.putAll(pss);
                oomByPid.clear();
                oomByPid.putAll(oom);
            }
            gpuByPid.clear();
            gpuByPid.putAll(gpu);
            gpuTotalKb = gpuTotal[0];
            cpuTemp = temps[0];
            gpuTemp = temps[1];
            battTemp = temps[2];
            if (!gm.isEmpty()) {
                gpuModel = gm;
            }
            if (!zones.isEmpty()) {
                thermalZones = zones;
            }
            gpuBusyPct = busy;
        }
    }

    private void applyPss(Snapshot snap) {
        snap.memPending = !memReady;
        synchronized (pssByPid) {
            snap.gpuModel = gpuModel;
            snap.gpuMemKb = gpuTotalKb;
            snap.cpuTemp = cpuTemp;
            snap.gpuTemp = gpuTemp;
            snap.battTemp = battTemp;
            snap.thermalZones = thermalZones;
            snap.gpuBusyPct = gpuBusyPct;
            if (snap.procs == null) {
                return;
            }
            for (ProcInfo p : snap.procs) {
                long[] v = pssByPid.get(p.pid);
                if (v != null) {
                    p.pssKb = v[0];
                }
                p.oom = oomByPid.get(p.pid);
                Long g = gpuByPid.get(p.pid);
                if (g != null) {
                    p.gpuKb = g;
                }
            }
        }
    }

    private void applyNet(Snapshot snap) {
        net.sampleRate();
        snap.netRxBps = net.rxBps();
        snap.netTxBps = net.txBps();
        if (!net.checkPermission()) {
            if (netGrantTried) {
                return;
            }
            netGrantTried = true;
            Shell.grantUsageStats(ctx.getPackageName());
            if (!net.checkPermission()) {
                return;
            }
        }
        Map<Integer, long[]> map = net.totals(view == VIEW_PROCS);
        if (map == null) {
            return;
        }
        snap.netOk = true;
        if (snap.procs == null) {
            return;
        }
        for (ProcInfo p : snap.procs) {
            long[] v = map.get(p.uid);
            p.rxBytes = v == null ? 0L : v[0];
            p.txBytes = v == null ? 0L : v[1];
        }
    }

    // ---------------- pure parsers (unit-tested) ----------------

    /** /proc/meminfo value in KB from a "Key: 1234 kB" line. */
    static long kbOf(String line) {
        String[] f = line.trim().split("\\s+");
        try {
            return f.length >= 2 ? Long.parseLong(f[1]) : 0L;
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    /** One /proc/stat cpu line → {total, idle+iowait}, or null. */
    static long[] cpuLineTotals(String line) {
        String[] f = line.trim().split("\\s+");
        if (f.length < 5 || !f[0].startsWith("cpu")) {
            return null;
        }
        try {
            long total = 0;
            for (int i = 1; i < f.length; i++) {
                total += Long.parseLong(f[i]);
            }
            long idle = Long.parseLong(f[4]) + (f.length > 5 ? Long.parseLong(f[5]) : 0L);
            return new long[]{total, idle};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** CPU% from two {total,idle} samples. */
    static float cpuPct(long[] prev, long[] cur) {
        long dTotal = cur[0] - prev[0];
        long dIdle = cur[1] - prev[1];
        if (dTotal <= 0) {
            return 0.0f;
        }
        return Math.max(0.0f, Math.min(100.0f, ((dTotal - dIdle) * 100.0f) / dTotal));
    }

    /** Parse one `ps -A -o PID,UID,RSS,NAME` line; null for kernel threads/garbage. */
    static ProcInfo parsePsLine(String line) {
        int end = line.length();
        int s1 = skipSpace(line, 0, end);
        int w1 = skipWord(line, s1, end);
        long pid = parseLong(line, s1, w1);
        int s2 = skipSpace(line, w1, end);
        int w2 = skipWord(line, s2, end);
        long uid = parseLong(line, s2, w2);
        int s3 = skipSpace(line, w2, end);
        int w3 = skipWord(line, s3, end);
        long rss = parseLong(line, s3, w3);
        int s4 = skipSpace(line, w3, end);
        int e4 = end;
        while (e4 > s4 && line.charAt(e4 - 1) <= ' ') {
            e4--;
        }
        if (s4 >= e4 || line.charAt(s4) == '[') {
            return null;
        }
        if (pid < 0 || uid < 0 || rss < 0 || pid > Integer.MAX_VALUE || uid > Integer.MAX_VALUE) {
            return null;
        }
        ProcInfo p = new ProcInfo();
        p.pid = (int) pid;
        p.uid = (int) uid;
        p.rssKb = rss;
        p.name = line.substring(s4, e4);
        return p;
    }

    /**
     * Parse one /proc/<pid>/stat line. Fills out[0..19] with fields after comm
     * (out[1]=ppid, out[11]=utime, out[12]=stime, out[17]=num_threads,
     * out[19]=starttime). Returns pid or -1.
     */
    static int scanPidStat(String line, long[] out) {
        int len = line.length();
        int firstSpace = line.indexOf(' ');
        int lastParen = line.lastIndexOf(')');
        if (firstSpace < 0 || lastParen < firstSpace || lastParen + 2 >= len) {
            return -1;
        }
        long pid = parseLong(line, 0, firstSpace);
        if (pid < 0 || pid > Integer.MAX_VALUE) {
            return -1;
        }
        int i = lastParen + 2;
        for (int f = 0; f < out.length; f++) {
            if (i > len) {
                return -1;
            }
            int sp = line.indexOf(' ', i);
            if (sp < 0 || sp > len) {
                sp = len;
            }
            if (f == 1 || f == 11 || f == 12 || f == 17 || f == 19) {
                long v = parseLong(line, i, sp);
                if (v < 0) {
                    return -1;
                }
                out[f] = v;
            }
            i = sp + 1;
        }
        return (int) pid;
    }

    /** dumpsys meminfo -c CSV: fills pss (pid→{pssKb}) and oom (pid→adj string). */
    static void parseMeminfoCsv(String section, Map<Integer, long[]> pss, Map<Integer, String> oom) {
        for (String line : section.split("\n")) {
            if (!line.startsWith("proc,")) {
                continue;
            }
            String[] f = line.split(",");
            if (f.length < 5) {
                continue;
            }
            try {
                int pid = Integer.parseInt(f[3]);
                pss.put(pid, new long[]{Long.parseLong(f[4])});
                oom.put(pid, f[1]);
            } catch (NumberFormatException ignored) {
            }
        }
    }

    /** dumpsys gpu --gpumem: returns pid→gpuKb, totalOut[0] = global total KB (or -1). */
    static Map<Integer, Long> parseGpuMem(String section, long[] totalOut) {
        Map<Integer, Long> map = new HashMap<>();
        totalOut[0] = -1;
        for (String raw : section.split("\n")) {
            String line = raw.trim();
            try {
                if (line.startsWith("Global total:")) {
                    totalOut[0] = Long.parseLong(line.substring(13).trim()) / 1024;
                } else if (line.startsWith("Proc ")) {
                    int idx = line.indexOf(" total:");
                    if (idx >= 0) {
                        int pid = Integer.parseInt(line.substring(5, idx).trim());
                        map.put(pid, Long.parseLong(line.substring(idx + 7).trim()) / 1024);
                    }
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return map;
    }

    /** dumpsys thermalservice → {cpu, gpu, battery} max temps (°C), -1 unknown. */
    static float[] parseThermals(String section) {
        float[] out = {-1.0f, -1.0f, -1.0f};
        int start = section.indexOf("Current temperatures from HAL:");
        if (start < 0) {
            return out;
        }
        int end = section.indexOf("Current cooling devices", start);
        String body = end > start ? section.substring(start, end) : section.substring(start);
        Matcher m = TEMP_RE.matcher(body);
        while (m.find()) {
            try {
                float v = Float.parseFloat(m.group(1));
                int type = Integer.parseInt(m.group(2));
                if (type >= 0 && type <= 2) {
                    out[type] = Math.max(out[type], v);
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return out;
    }

    /** Thermal zone lines "type rawTemp" → list of [type, tempC string]. */
    static List<String[]> parseThermalZones(String section) {
        List<String[]> zones = new ArrayList<>();
        for (String raw : section.split("\n")) {
            String line = raw.trim();
            if (line.isEmpty()) {
                continue;
            }
            String[] f = line.split("\\s+");
            if (f.length < 2) {
                continue;
            }
            try {
                long v = Long.parseLong(f[1]);
                float c = v > 1000 ? v / 1000.0f : (float) v;
                zones.add(new String[]{f[0], String.valueOf(Math.round(c))});
            } catch (NumberFormatException ignored) {
            }
        }
        return zones;
    }

    /**
     * GPU busy from sysfs: either a plain percentage ("37" or "37%") or a
     * "busy total" pair. Returns 0..100 or -1 when unreadable.
     */
    static float parseGpuBusy(String section) {
        for (String raw : section.split("\n")) {
            String line = raw.trim().replace("%", "");
            if (line.isEmpty()) {
                continue;
            }
            String[] f = line.split("\\s+");
            try {
                if (f.length >= 2) {
                    long busy = Long.parseLong(f[0]);
                    long total = Long.parseLong(f[1]);
                    if (total > 0) {
                        return Math.max(0.0f, Math.min(100.0f, (busy * 100.0f) / total));
                    }
                } else {
                    float v = Float.parseFloat(f[0]);
                    if (v >= 0 && v <= 100) {
                        return v;
                    }
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return -1.0f;
    }

    /** vmstat section → {pgpgin, pgpgout} in KB, -1 when missing. */
    static long[] parseVmstat(String section) {
        long in = -1;
        long out = -1;
        for (String raw : section.split("\n")) {
            String[] f = raw.trim().split("\\s+");
            if (f.length < 2) {
                continue;
            }
            try {
                if (f[0].equals("pgpgin")) {
                    in = Long.parseLong(f[1]);
                } else if (f[0].equals("pgpgout")) {
                    out = Long.parseLong(f[1]);
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return new long[]{in, out};
    }

    /** Lines of plain numbers (freq files) → long[]. */
    static long[] parseFreqs(String section) {
        List<Long> vals = new ArrayList<>();
        for (String raw : section.split("\n")) {
            String s = raw.trim();
            if (s.isEmpty()) {
                continue;
            }
            try {
                vals.add(Long.parseLong(s));
            } catch (NumberFormatException ignored) {
            }
        }
        long[] out = new long[vals.size()];
        for (int i = 0; i < vals.size(); i++) {
            out[i] = vals.get(i);
        }
        return out;
    }

    static long parseLong(String s, int from, int to) {
        if (from >= to || to - from > 18) {
            return -1L;
        }
        long v = 0;
        for (int i = from; i < to; i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                return -1L;
            }
            v = v * 10 + (c - '0');
        }
        return v;
    }

    static int skipSpace(String s, int i, int end) {
        while (i < end && s.charAt(i) <= ' ') {
            i++;
        }
        return i;
    }

    static int skipWord(String s, int i, int end) {
        while (i < end && s.charAt(i) > ' ') {
            i++;
        }
        return i;
    }
}
