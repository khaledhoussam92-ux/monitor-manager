package com.systemmonitor.root;

/** One process, as sampled from ps + /proc/<pid>/stat (+ PSS/GPU/oom when known). */
final class ProcInfo {
    float cpu;
    String oom;
    int pid;
    String pkg;
    long rssKb;
    long startMs;
    int threads;
    long ticks;
    int uid;
    String name = "";
    long pssKb = -1;
    long gpuKb = -1;
    long startTicks = -1;
    long rxBytes = -1;
    long txBytes = -1;

    boolean isApp() {
        return uid >= 10000;
    }

    long memKb() {
        return pssKb >= 0 ? pssKb : rssKb;
    }

    long netBytes() {
        if (rxBytes < 0) {
            return -1L;
        }
        return rxBytes + Math.max(0L, txBytes);
    }

    static String oomLabel(String oom) {
        if (oom == null) {
            return "";
        }
        switch (oom) {
            case "backup":
                return "Backup";
            case "cached":
                return "Cache";
            case "native":
                return "Native";
            case "persvc":
                return "Persistent service";
            case "percept":
                return "Perceptible";
            case "sys":
                return "System";
            case "vis":
                return "Visible";
            case "fore":
                return "Foreground";
            case "home":
                return "Home";
            case "pers":
                return "Persistent";
            case "prev":
                return "Previous";
            case "heavy":
                return "Heavy";
            case "perceptl":
                return "Perceptible (low)";
            case "perceptm":
                return "Perceptible (medium)";
            case "servicea":
                return "Service A";
            case "serviceb":
                return "Service B";
            default:
                return oom;
        }
    }

    static int oomRank(String oom) {
        if (oom == null) {
            return 99;
        }
        switch (oom) {
            case "persvc":
            case "sys":
            case "pers":
                return 0;
            case "fore":
                return 1;
            case "percept":
            case "vis":
            case "perceptl":
            case "perceptm":
                return 2;
            case "backup":
            case "home":
            case "heavy":
            case "servicea":
            case "serviceb":
                return 3;
            case "prev":
                return 4;
            case "cached":
                return 5;
            case "native":
                return 7;
            default:
                return 6;
        }
    }
}
