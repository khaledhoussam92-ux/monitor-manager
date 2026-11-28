package com.systemmonitor.root;

import android.app.AppOpsManager;
import android.app.usage.NetworkStats;
import android.app.usage.NetworkStatsManager;
import android.content.Context;
import android.net.TrafficStats;
import android.os.Process;

import java.io.BufferedReader;
import java.io.FileReader;
import java.util.HashMap;
import java.util.Map;

/** Network rates (TrafficStats, /proc/net/dev fallback) + per-UID totals. */
final class Net {
    private static final long QUERY_EVERY_MS = 60000;
    private final long bootMs;
    private final Context ctx;
    private long lastQueryT;
    private long prevT;
    private float rxBps;
    private Map<Integer, long[]> totals;
    private float txBps;
    private long prevRx = -1;
    private long prevTx = -1;

    Net(Context context, long bootMs) {
        this.ctx = context.getApplicationContext();
        this.bootMs = bootMs;
    }

    boolean checkPermission() {
        try {
            AppOpsManager aom = ctx.getSystemService(AppOpsManager.class);
            return aom != null
                    && aom.unsafeCheckOpNoThrow("android:get_usage_stats", Process.myUid(), ctx.getPackageName()) == 0;
        } catch (Throwable t) {
            return false;
        }
    }

    void resetRate() {
        prevTx = -1L;
        prevRx = -1L;
        txBps = 0.0f;
        rxBps = 0.0f;
    }

    void sampleRate() {
        long rx = TrafficStats.getTotalRxBytes();
        long tx = TrafficStats.getTotalTxBytes();
        long now = System.currentTimeMillis();
        if (rx == -1) {
            long[] dev = readProcNetDev();
            if (dev != null) {
                rx = dev[0];
                tx = dev[1];
            }
        }
        if (rx != -1 && prevRx >= 0 && now > prevT) {
            float dt = (now - prevT) / 1000.0f;
            rxBps = Math.max(0L, rx - prevRx) / dt;
            txBps = Math.max(0L, tx - prevTx) / dt;
        }
        prevRx = rx;
        prevTx = tx;
        prevT = now;
    }

    private static long[] readProcNetDev() {
        try (BufferedReader br = new BufferedReader(new FileReader("/proc/net/dev"))) {
            long rx = 0;
            long tx = 0;
            String line;
            while ((line = br.readLine()) != null) {
                int colon = line.indexOf(':');
                if (colon < 0) {
                    continue;
                }
                if (line.substring(0, colon).trim().equals("lo")) {
                    continue;
                }
                String[] f = line.substring(colon + 1).trim().split("\\s+");
                if (f.length >= 9) {
                    rx += Long.parseLong(f[0]);
                    tx += Long.parseLong(f[8]);
                }
            }
            return new long[]{rx, tx};
        } catch (Exception e) {
            return null;
        }
    }

    float rxBps() {
        return rxBps;
    }

    float txBps() {
        return txBps;
    }

    /** Per-UID rx/tx since boot; only (re)queried when {@code fresh} and at most every 60 s. */
    Map<Integer, long[]> totals(boolean fresh) {
        long now = System.currentTimeMillis();
        Map<Integer, long[]> cached = totals;
        if (cached != null && (!fresh || now - lastQueryT < QUERY_EVERY_MS)) {
            return cached;
        }
        if (!fresh) {
            return null;
        }
        NetworkStatsManager nsm = ctx.getSystemService(NetworkStatsManager.class);
        if (nsm == null) {
            return null;
        }
        Map<Integer, long[]> map = new HashMap<>();
        if (!addType(nsm, 0, map) && !addType(nsm, 1, map)) {
            return null;
        }
        totals = map;
        lastQueryT = now;
        return map;
    }

    private boolean addType(NetworkStatsManager nsm, int type, Map<Integer, long[]> map) {
        try {
            NetworkStats stats = nsm.querySummary(type, null, bootMs, Long.MAX_VALUE);
            if (stats == null) {
                return false;
            }
            try {
                NetworkStats.Bucket bucket = new NetworkStats.Bucket();
                while (stats.hasNextBucket()) {
                    stats.getNextBucket(bucket);
                    long[] v = map.get(bucket.getUid());
                    if (v == null) {
                        v = new long[2];
                        map.put(bucket.getUid(), v);
                    }
                    v[0] += bucket.getRxBytes();
                    v[1] += bucket.getTxBytes();
                }
            } finally {
                stats.close();
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }
}
