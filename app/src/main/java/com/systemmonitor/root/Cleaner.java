package com.systemmonitor.root;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * "Clean" background apps, faithful to the original 2.8 behavior:
 * only cached processes are stopped; packages with a running service in
 * another process, locked apps, and media-playing apps are skipped and
 * listed. Optionally closes Recents tasks too.
 */
final class Cleaner {
    private static final long MEASURE_TIMEOUT_MS = 12000;
    private static final String SEP = "@@SM_STACK@@";
    private static final String SHIZUKU = "moe.shizuku.privileged.api";

    private static final Pattern PKGS = Pattern.compile("\"pkgs\"\\s*:\\s*\\[([^\\]]*)\\]");
    private static final Pattern QUOTED = Pattern.compile("\"([A-Za-z0-9_.]+)\"");
    private static final Pattern MEDIA_PKG = Pattern.compile("^\\s*package=([A-Za-z0-9_.]+)");
    private static final Pattern MEDIA_STATE = Pattern.compile("state=PlaybackState \\{state=(?:[A-Z_]+\\()?(\\d+)");
    private static final Pattern RECENT = Pattern.compile("\\* Recent #\\d+: Task\\{\\S+ #(\\d+) type=(\\w+)");
    private static final Pattern COMPONENT = Pattern.compile("(?:mActivityComponent=|realActivity=\\{|cmp=)([A-Za-z0-9_.]+)/");
    private static final Pattern USER = Pattern.compile("^\\s*userId=(\\d+)");
    private static final Pattern VISIBLE = Pattern.compile("taskId=(\\d+):.*visible=(true|false)");
    private static final Pattern SHOWN_ID = Pattern.compile("^\\s+id=(\\d+) userId=");

    interface Listener {
        void onCleanChanged();
    }

    enum Phase {
        IDLE, WORKING, MEASURING
    }

    static final class RecentTask {
        final int id;
        final String pkg;

        RecentTask(int id, String pkg) {
            this.id = id;
            this.pkg = pkg;
        }
    }

    static final class Plan {
        boolean lockedKnown;
        boolean recentsKnown;
        long procKb;
        final List<ProcInfo> procs = new ArrayList<>();
        final Set<String> procPkgs = new HashSet<>();
        final List<RecentTask> tasks = new ArrayList<>();
        final Set<String> taskPkgs = new HashSet<>();
        final Set<String> skippedLocked = new TreeSet<>();
        final Set<String> skippedMedia = new TreeSet<>();
        final Set<String> skippedService = new TreeSet<>();
    }

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final List<Listener> listeners = new CopyOnWriteArrayList<>();
    static volatile Phase phase = Phase.IDLE;
    static volatile String step = "";
    static volatile long availBeforeKb = -1;
    static volatile long doneAt;
    private static volatile int closed;
    private static volatile int killed;
    private static int generation;
    private static String result;

    private Cleaner() {
    }

    static void addListener(Listener l) {
        listeners.add(l);
    }

    static void removeListener(Listener l) {
        listeners.remove(l);
    }

    private static void changed() {
        main.post(() -> {
            for (Listener l : listeners) {
                l.onCleanChanged();
            }
        });
    }

    private static void setStep(String s) {
        step = s;
        changed();
    }

    static Plan prepare(Context context, List<ProcInfo> procs) {
        String own = context.getPackageName();
        Set<String> protectedPkgs = new HashSet<>();
        String home = homePackage(context);
        if (home != null) {
            protectedPkgs.add(home);
        }
        String lockedOut = read("settings get system locked_apps");
        Set<String> locked = parseLocked(lockedOut);
        Set<String> media = parseMediaPlaying(read("dumpsys media_session"));
        Plan plan = new Plan();
        plan.lockedKnown = lockedOut != null;
        String recentsOut = read("dumpsys activity recents; echo @@SM_STACK@@; am stack list");
        List<RecentTask> recents = recentsOut != null
                ? parseRecents(recentsOut, Process.myUid() / 100000, protectedPkgs) : null;
        plan.recentsKnown = recents != null && plan.lockedKnown;

        Set<String> servicePkgs = new HashSet<>();
        for (ProcInfo p : procs) {
            if (p.pkg != null && isServiceState(p.oom)) {
                servicePkgs.add(p.pkg);
            }
        }
        for (ProcInfo p : procs) {
            if (!"cached".equals(p.oom) || p.pkg == null) {
                continue;
            }
            if (p.pkg.equals(own) || p.pkg.equals(SHIZUKU) || protectedPkgs.contains(p.pkg)) {
                continue;
            }
            if (locked.contains(p.pkg)) {
                plan.skippedLocked.add(p.pkg);
            } else if (media.contains(p.pkg)) {
                plan.skippedMedia.add(p.pkg);
            } else if (servicePkgs.contains(p.pkg)) {
                plan.skippedService.add(p.pkg);
            } else {
                plan.procPkgs.add(p.pkg);
                plan.procs.add(p);
                plan.procKb += p.memKb();
            }
        }
        if (plan.recentsKnown) {
            for (RecentTask t : recents) {
                if (t.pkg.equals(own) || t.pkg.equals(SHIZUKU) || protectedPkgs.contains(t.pkg)) {
                    continue;
                }
                if (locked.contains(t.pkg)) {
                    plan.skippedLocked.add(t.pkg);
                } else if (media.contains(t.pkg)) {
                    plan.skippedMedia.add(t.pkg);
                } else {
                    plan.tasks.add(t);
                    plan.taskPkgs.add(t.pkg);
                }
            }
        }
        return plan;
    }

    private static String read(String cmd) {
        try {
            Shell.Result r = Shell.runOut(cmd);
            return r.ok() ? r.out : null;
        } catch (Exception e) {
            return null;
        }
    }

    static boolean isServiceState(String oom) {
        return "servicea".equals(oom) || "serviceb".equals(oom)
                || "heavy".equals(oom) || "backup".equals(oom);
    }

    static String homePackage(Context context) {
        try {
            ResolveInfo ri = context.getPackageManager().resolveActivity(
                    new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 65536);
            if (ri != null && ri.activityInfo != null) {
                String p = ri.activityInfo.packageName;
                return "android".equals(p) ? null : p;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    static Set<String> parseLocked(String out) {
        Set<String> set = new HashSet<>();
        if (out == null) {
            return set;
        }
        Matcher m = PKGS.matcher(out);
        while (m.find()) {
            Matcher q = QUOTED.matcher(m.group(1));
            while (q.find()) {
                set.add(q.group(1));
            }
        }
        return set;
    }

    static Set<String> parseMediaPlaying(String out) {
        Set<String> set = new HashSet<>();
        if (out == null) {
            return set;
        }
        String pkg = null;
        for (String line : out.split("\n")) {
            Matcher mp = MEDIA_PKG.matcher(line);
            if (mp.find()) {
                pkg = mp.group(1);
                continue;
            }
            Matcher ms = MEDIA_STATE.matcher(line);
            if (ms.find() && pkg != null) {
                int s = Integer.parseInt(ms.group(1));
                if (s == 3 || s == 4 || s == 5 || s == 6 || s == 8) {
                    set.add(pkg);
                }
            }
        }
        return set;
    }

    static List<RecentTask> parseRecents(String out, int userId, Set<String> protectedOut) {
        String recentsPart;
        String stackPart;
        int sep = out.indexOf(SEP);
        if (sep < 0) {
            recentsPart = out;
            stackPart = "";
        } else {
            recentsPart = out.substring(0, sep);
            stackPart = out.substring(sep + SEP.length());
        }
        Set<Integer> visibleNow = new HashSet<>();
        int stackLines = 0;
        Matcher vm = VISIBLE.matcher(stackPart);
        while (vm.find()) {
            stackLines++;
            if ("true".equals(vm.group(2))) {
                visibleNow.add(Integer.parseInt(vm.group(1)));
            }
        }
        Set<Integer> shownIds = new HashSet<>();
        int visIdx = recentsPart.indexOf("Visible recent tasks");
        if (visIdx >= 0) {
            for (String line : recentsPart.substring(visIdx).split("\n")) {
                Matcher sm = SHOWN_ID.matcher(line);
                if (sm.find()) {
                    shownIds.add(Integer.parseInt(sm.group(1)));
                }
            }
            recentsPart = recentsPart.substring(0, visIdx);
        }
        if (stackLines == 0 || shownIds.isEmpty()) {
            return null;
        }
        List<RecentTask> tasks = new ArrayList<>();
        Set<Integer> seen = new HashSet<>();
        String[] lines = recentsPart.split("\n");
        int curId = -1;
        int curUser = -1;
        String curPkg = null;
        boolean curStandard = false;
        boolean curHome = false;
        boolean curExcluded = false;
        for (int i = 0; i <= lines.length; i++) {
            String line = i < lines.length ? lines[i] : null;
            Matcher rm = line != null ? RECENT.matcher(line) : null;
            boolean isRecent = rm != null && rm.find();
            boolean boundary = line == null || isRecent
                    || (!line.trim().isEmpty() && (indent(line) == 0 || indent(line) == 2));
            if (boundary && curId >= 0) {
                if (curHome && curPkg != null) {
                    protectedOut.add(curPkg);
                }
                if (curStandard && !curExcluded && curPkg != null
                        && curUser == userId && shownIds.contains(curId)
                        && !visibleNow.contains(curId) && seen.add(curId)) {
                    tasks.add(new RecentTask(curId, curPkg));
                }
                curId = -1;
            }
            if (isRecent) {
                curId = Integer.parseInt(rm.group(1));
                curStandard = "standard".equals(rm.group(2));
                curHome = "home".equals(rm.group(2));
                curUser = -1;
                curPkg = null;
                curExcluded = false;
            } else if (curId >= 0 && line != null) {
                if (curPkg == null) {
                    Matcher cm = COMPONENT.matcher(line);
                    if (cm.find()) {
                        curPkg = cm.group(1);
                    }
                }
                if (curUser < 0) {
                    Matcher um = USER.matcher(line);
                    if (um.find()) {
                        curUser = Integer.parseInt(um.group(1));
                    }
                }
                if (line.contains("isForceExcludedFromRecents=true")) {
                    curExcluded = true;
                }
            }
        }
        return tasks;
    }

    private static int indent(String s) {
        int i = 0;
        while (i < s.length() && s.charAt(i) == ' ') {
            i++;
        }
        return i;
    }

    static synchronized boolean start(Plan plan, boolean closeRecents, long availBefore) {
        if (phase != Phase.IDLE) {
            return false;
        }
        final int gen = ++generation;
        phase = Phase.WORKING;
        availBeforeKb = availBefore;
        closed = 0;
        killed = 0;
        result = null;
        step = "Preparing…";
        changed();
        new Thread(() -> runClean(plan, closeRecents, gen), "clean").start();
        return true;
    }

    private static void runClean(Plan plan, boolean closeRecents, int gen) {
        try {
            if (closeRecents) {
                int total = plan.tasks.size();
                for (int i = 0; i < total; i++) {
                    setStep("Closing Recents apps (" + (i + 1) + " of " + total + ")…");
                    if (Shell.removeTask(plan.tasks.get(i).id)) {
                        closed++;
                    }
                }
            }
            if (!plan.procs.isEmpty()) {
                setStep("Stopping " + plan.procs.size() + " cached processes…");
                Shell.killBackground(plan.procPkgs, Process.myUid() / 100000);
                killed = countGone(plan.procs);
            }
        } catch (RuntimeException e) {
            Log.w("Cleaner", "clean stopped: " + e);
        } finally {
            synchronized (Cleaner.class) {
                doneAt = SystemClock.uptimeMillis();
                phase = Phase.MEASURING;
                step = "Measuring freed RAM…";
            }
            changed();
            main.postDelayed(() -> finish(gen, -1L), MEASURE_TIMEOUT_MS);
        }
    }

    static int countGone(List<ProcInfo> procs) {
        StringBuilder sb = new StringBuilder("n=0; ");
        int n = 0;
        for (ProcInfo p : procs) {
            if (p.pid > 1 && p.startTicks >= 0) {
                n++;
                sb.append("s=$(sed 's/.*) //' /proc/").append(p.pid)
                        .append("/stat 2>/dev/null | cut -d' ' -f20); [ \"$s\" = \"")
                        .append(p.startTicks).append("\" ] || n=$((n+1)); ");
            }
        }
        if (n == 0) {
            return 0;
        }
        sb.append("echo $n");
        try {
            String[] parts = Shell.runOut(sb.toString()).out.trim().split("\n");
            return Integer.parseInt(parts[parts.length - 1].trim());
        } catch (Exception e) {
            return 0;
        }
    }

    static synchronized void finish(long freedKb) {
        finish(generation, freedKb);
    }

    private static synchronized void finish(int gen, long freedKb) {
        if (phase != Phase.MEASURING || gen != generation) {
            return;
        }
        List<String> parts = new ArrayList<>();
        if (closed > 0) {
            parts.add(closed + " apps closed");
        }
        if (killed > 0) {
            parts.add(killed + " processes stopped");
        }
        if (freedKb > 0) {
            parts.add("RAM +" + Ui.mem(freedKb));
        }
        result = parts.isEmpty() ? "Nothing to clean" : String.join(" · ", parts);
        phase = Phase.IDLE;
        availBeforeKb = -1L;
        changed();
    }

    static synchronized String takeResult() {
        String r = result;
        result = null;
        return r;
    }
}
