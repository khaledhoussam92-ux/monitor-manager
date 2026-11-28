package com.systemmonitor.root;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Safety classification for the "All processes" page: can this process be
 * stopped without harm? Rules mirror Cleaner's logic (only cached processes
 * whose package has no running service, is not locked and not playing media
 * are safe), extended with an explicit PROTECTED class that must never be
 * offered a stop button. Pure static functions — unit-tested on the JVM.
 */
final class Safety {
    enum Level {
        /** Cached user-app process, nothing else going on — safe to stop. */
        SAFE,
        /** Stoppable, but the app may restart or lose background work. */
        CAUTION,
        /** Never offer to stop: system, foreground, launcher, ourselves. */
        PROTECTED
    }

    /** Everything classify() needs besides the process itself. */
    static final class Ctx {
        String ownPkg;
        /** Packages with a process in a service state (Cleaner's 2.8 rule). */
        Set<String> servicePkgs = Collections.emptySet();
        /** Packages with a process in an in-use state (fore/vis/percept/…). */
        Set<String> activePkgs = Collections.emptySet();
        /** Packages from `settings get system locked_apps`. */
        Set<String> lockedPkgs = Collections.emptySet();
        /** Packages currently playing media (dumpsys media_session). */
        Set<String> mediaPkgs = Collections.emptySet();
        /** Extra protected packages (home/launcher). */
        Set<String> protectedPkgs = Collections.emptySet();
    }

    private Safety() {
    }

    static boolean isSystem(ProcInfo p) {
        return p.uid < 10000;
    }

    static Level classify(ProcInfo p, Ctx ctx) {
        if (p == null || isSystem(p)) {
            return Level.PROTECTED;
        }
        if (p.pkg != null && (p.pkg.equals(ctx.ownPkg) || ctx.protectedPkgs.contains(p.pkg))) {
            return Level.PROTECTED;
        }
        String oom = p.oom;
        if ("fore".equals(oom) || "home".equals(oom) || "pers".equals(oom)
                || "persvc".equals(oom) || "sys".equals(oom) || "native".equals(oom)) {
            return Level.PROTECTED;
        }
        if ("cached".equals(oom) && p.pkg != null
                && !ctx.servicePkgs.contains(p.pkg)
                && !ctx.activePkgs.contains(p.pkg)
                && !ctx.lockedPkgs.contains(p.pkg)
                && !ctx.mediaPkgs.contains(p.pkg)) {
            return Level.SAFE;
        }
        return Level.CAUTION;
    }

    /** Packages that have at least one process in a service state. */
    static Set<String> servicePackages(List<ProcInfo> procs) {
        Set<String> out = new HashSet<>();
        for (ProcInfo p : procs) {
            if (p.pkg != null && Cleaner.isServiceState(p.oom)) {
                out.add(p.pkg);
            }
        }
        return out;
    }

    /** Packages that have at least one process in an in-use (non-cached) state. */
    static Set<String> activePackages(List<ProcInfo> procs) {
        Set<String> out = new HashSet<>();
        for (ProcInfo p : procs) {
            if (p.pkg != null && isActiveState(p.oom)) {
                out.add(p.pkg);
            }
        }
        return out;
    }

    static boolean isActiveState(String oom) {
        return "fore".equals(oom) || "vis".equals(oom)
                || "percept".equals(oom) || "perceptl".equals(oom) || "perceptm".equals(oom)
                || "home".equals(oom) || "pers".equals(oom) || "persvc".equals(oom)
                || "sys".equals(oom);
    }

    /** Short human reason a CAUTION process may restart / lose work. */
    static String cautionReason(ProcInfo p, Ctx ctx) {
        if (p.pkg != null && ctx.mediaPkgs.contains(p.pkg)) {
            return "This app is playing media. Stopping it will interrupt playback.";
        }
        if (p.pkg != null && ctx.lockedPkgs.contains(p.pkg)) {
            return "This app is locked in Recents. Stopping it may lose its state.";
        }
        if (p.pkg != null && ctx.servicePkgs.contains(p.pkg)) {
            return "This app has a service running in another process. Stopping may restart it or lose background work.";
        }
        if (p.pkg != null && ctx.activePkgs.contains(p.pkg)) {
            return "This app is currently in use. Stopping it may lose unsaved state.";
        }
        return "This process may restart or lose background work if stopped.";
    }

    // ---------------- guarded kill (PID-reuse safe) ----------------

    /**
     * One batched shell script that kills each process only if its
     * /proc/<pid>/stat starttime still matches the sampled one (same guard
     * as Cleaner's countGone). Processes without a known starttime are
     * skipped — they cannot be guarded.
     */
    static String killScript(List<ProcInfo> procs) {
        StringBuilder sb = new StringBuilder();
        for (ProcInfo p : procs) {
            if (p.pid > 1 && p.startTicks >= 0) {
                sb.append("s=$(sed 's/.*) //' /proc/").append(p.pid)
                        .append("/stat 2>/dev/null | cut -d' ' -f20); [ \"$s\" = \"")
                        .append(p.startTicks).append("\" ] && kill -9 ").append(p.pid).append("; ");
            }
        }
        return sb.toString();
    }

    /** Kill one process, guarded by starttime when known. */
    static boolean killGuarded(ProcInfo p) {
        if (p.startTicks < 0) {
            return Shell.killPid(p.pid);
        }
        String cmd = "s=$(sed 's/.*) //' /proc/" + p.pid + "/stat 2>/dev/null | cut -d' ' -f20); "
                + "[ \"$s\" = \"" + p.startTicks + "\" ] && kill -9 " + p.pid + " || exit 3";
        try {
            return Shell.run(cmd).ok();
        } catch (Exception e) {
            return false;
        }
    }
}
