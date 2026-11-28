package com.systemmonitor.root;

import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.util.Log;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import rikka.shizuku.Shizuku;

/**
 * Privileged shell facade with two interchangeable backends, chosen by the
 * user in Setup:
 *
 * <ul>
 *   <li><b>Root</b> — one persistent {@code su} process (uid 0); commands are
 *       framed with a random end-marker carrying the exit code.</li>
 *   <li><b>Shizuku</b> — a Shizuku UserService ({@link ShellService}) running
 *       each command via {@code sh -c} as shell uid 2000 (or uid 0 when
 *       Shizuku itself runs as root), streaming output through pipe FDs.</li>
 * </ul>
 *
 * <p>If the selected backend is unavailable, a plain {@code sh} fallback
 * still provides partial data (own processes, /proc/stat, meminfo) so the
 * UI is never empty. All commands used by the app are self-contained
 * scripts, so both transports behave identically for callers.</p>
 */
final class Shell {
    private static final String TAG = "SystemMonitor";
    private static final long CMD_TIMEOUT_MS = 20000;
    private static final long ROOT_CHECK_TIMEOUT_MS = 25000;
    private static final long BIND_TIMEOUT_SECONDS = 5;
    private static final String SHIZUKU_PKG = "moe.shizuku.privileged.api";
    private static final Pattern PACKAGE = Pattern.compile("[A-Za-z0-9_.]+");

    /** Which privileged transport the user picked (persisted in prefs). */
    enum Backend {
        ROOT,
        SHIZUKU
    }

    /** Effective shell state after probing the selected backend + fallback. */
    enum State {
        /** su works, uid 0 — full data. */
        ROOT,
        /** Shizuku UserService bound — full data (shell uid 2000 or root). */
        SHIZUKU,
        /** No privileged backend: plain sh, partial data (own processes only). */
        FALLBACK,
        /** No shell at all. */
        NONE
    }

    /** Shizuku availability, for the Setup tab. */
    enum ShizukuStatus {
        NOT_INSTALLED,
        NOT_RUNNING,
        NO_PERMISSION,
        READY
    }

    static final class Result {
        final int code;
        final String out;
        final String err;

        Result(int code, String out, String err) {
            this.code = code;
            this.out = out;
            this.err = err;
        }

        boolean ok() {
            return code == 0;
        }
    }

    private static final Object lock = new Object();
    private static final Object ioLock = new Object();
    private static Context appCtx;
    private static Process proc;
    private static BufferedWriter stdin;
    private static volatile State state;
    private static String marker;

    // Shizuku UserService binding (guarded by lock).
    private static IShellService shizukuSvc;
    private static ServiceConnection shizukuConn;
    private static Shizuku.UserServiceArgs shizukuArgs;
    private static CountDownLatch bindLatch;

    // Current-command capture for the persistent local shell, guarded by ioLock.
    private static StringBuilder curOut;
    private static final StringBuilder errBuf = new StringBuilder();
    private static int curRc;
    private static boolean curDone;
    private static boolean streamDead;

    private Shell() {
    }

    static void init(Context context) {
        appCtx = context.getApplicationContext();
        try {
            // If the Shizuku server dies, drop the cached state so the next
            // state()/run() respawns (and falls back to plain sh if needed).
            Shizuku.addBinderDeadListener(() -> {
                synchronized (lock) {
                    if (state == State.SHIZUKU) {
                        shizukuSvc = null;
                        state = null;
                    }
                }
            });
        } catch (Throwable ignored) {
            // Shizuku API present but binder plumbing unavailable; the
            // status checks below still work via pingBinder().
        }
    }

    // ---------------- backend selection (pure logic, unit-tested) ----------------

    static Backend backendFromPref(String value) {
        return "shizuku".equals(value) ? Backend.SHIZUKU : Backend.ROOT;
    }

    static String prefValue(Backend backend) {
        return backend == Backend.SHIZUKU ? "shizuku" : "root";
    }

    /**
     * Effective state from probe results: the selected backend wins when it
     * works; otherwise plain {@code sh} (FALLBACK), else NONE.
     */
    static State decideState(Backend backend, boolean rootOk, boolean shizukuOk, boolean shOk) {
        if (backend == Backend.ROOT && rootOk) {
            return State.ROOT;
        }
        if (backend == Backend.SHIZUKU && shizukuOk) {
            return State.SHIZUKU;
        }
        return shOk ? State.FALLBACK : State.NONE;
    }

    static boolean privileged(State s) {
        return s == State.ROOT || s == State.SHIZUKU;
    }

    static Backend backend(Context context) {
        return backendFromPref(App.backendPref(context));
    }

    /** Persist a new backend choice and tear down the current transport. */
    static void setBackend(Context context, Backend backend) {
        App.setBackendPref(context, prefValue(backend));
        synchronized (lock) {
            killLocked();
            unbindShizukuLocked();
            state = null;
        }
    }

    // ---------------- Shizuku status helpers ----------------

    static boolean shizukuInstalled(Context context) {
        try {
            context.getPackageManager().getPackageInfo(SHIZUKU_PKG, 0);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    static ShizukuStatus shizukuStatus(Context context) {
        try {
            if (!shizukuInstalled(context)) {
                return ShizukuStatus.NOT_INSTALLED;
            }
            if (!Shizuku.pingBinder()) {
                return ShizukuStatus.NOT_RUNNING;
            }
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                return ShizukuStatus.NO_PERMISSION;
            }
            return ShizukuStatus.READY;
        } catch (Throwable t) {
            return ShizukuStatus.NOT_RUNNING;
        }
    }

    static int shizukuUid() {
        try {
            return Shizuku.getUid();
        } catch (Throwable t) {
            return -1;
        }
    }

    static int shizukuVersion() {
        try {
            return Shizuku.getVersion();
        } catch (Throwable t) {
            return -1;
        }
    }

    static void requestShizukuPermission(int requestCode) {
        try {
            Shizuku.requestPermission(requestCode);
        } catch (Throwable ignored) {
        }
    }

    // ---------------- lifecycle ----------------

    static State state(Context context) {
        if (appCtx == null) {
            appCtx = context.getApplicationContext();
        }
        State s = state;
        if (s == null) {
            synchronized (lock) {
                s = state;
                if (s == null) {
                    s = spawnLocked();
                }
            }
        }
        return s;
    }

    /** Force a fresh backend check (Setup "Re-check" / backend switch). */
    static State recheck() {
        synchronized (lock) {
            killLocked();
            unbindShizukuLocked();
            state = null;
            return spawnLocked();
        }
    }

    static void release() {
        synchronized (lock) {
            killLocked();
            unbindShizukuLocked();
            state = null;
        }
    }

    private static void killLocked() {
        if (proc != null) {
            try {
                proc.destroy();
            } catch (Throwable ignored) {
            }
            proc = null;
            stdin = null;
        }
        synchronized (ioLock) {
            curOut = null;
            curDone = true;
            ioLock.notifyAll();
        }
    }

    private static State spawnLocked() {
        marker = "@@SM" + Long.toHexString(new SecureRandom().nextLong() & 0x7fffffffffffffffL) + "RC";
        Backend backend = appCtx != null ? backend(appCtx) : Backend.ROOT;
        boolean rootOk = false;
        boolean shizukuOk = false;
        boolean shOk = false;
        if (backend == Backend.SHIZUKU) {
            shizukuOk = tryShizukuLocked();
        } else {
            rootOk = tryRootLocked();
        }
        if (!rootOk && !shizukuOk) {
            shOk = tryShLocked();
        }
        state = decideState(backend, rootOk, shizukuOk, shOk);
        return state;
    }

    private static boolean tryRootLocked() {
        if (!startLocked("su")) {
            return false;
        }
        Result id = execLocked("id", ROOT_CHECK_TIMEOUT_MS);
        if (id != null && id.out.contains("uid=0")) {
            Log.i(TAG, "root shell ready: " + id.out.trim());
            return true;
        }
        Log.w(TAG, "su did not give uid 0, falling back to sh");
        killLocked();
        return false;
    }

    private static boolean tryShizukuLocked() {
        if (!bindShizukuLocked()) {
            return false;
        }
        Result id = execShizukuLocked("id", ROOT_CHECK_TIMEOUT_MS);
        if (id != null && id.out.contains("uid=")) {
            Log.i(TAG, "shizuku shell ready: " + id.out.trim());
            return true;
        }
        Log.w(TAG, "shizuku service did not answer id, falling back to sh");
        unbindShizukuLocked();
        return false;
    }

    private static boolean tryShLocked() {
        if (!startLocked("sh")) {
            return false;
        }
        Result id = execLocked("id", 5000);
        if (id != null) {
            return true;
        }
        killLocked();
        return false;
    }

    // ---------------- local persistent process (su / sh) ----------------

    private static boolean startLocked(String bin) {
        try {
            ProcessBuilder pb = new ProcessBuilder(bin);
            pb.redirectErrorStream(false);
            Process p = pb.start();
            proc = p;
            stdin = new BufferedWriter(new OutputStreamWriter(p.getOutputStream(), StandardCharsets.UTF_8));
            synchronized (ioLock) {
                streamDead = false;
                curDone = true;
                curOut = null;
                errBuf.setLength(0);
            }
            Thread outThread = new Thread(() -> {
                try {
                    BufferedReader br = new BufferedReader(
                            new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8));
                    String line;
                    while ((line = br.readLine()) != null) {
                        synchronized (ioLock) {
                            if (line.startsWith(marker)) {
                                try {
                                    curRc = Integer.parseInt(line.substring(marker.length()).trim());
                                } catch (NumberFormatException e) {
                                    curRc = -1;
                                }
                                curDone = true;
                                ioLock.notifyAll();
                            } else if (curOut != null) {
                                curOut.append(line).append('\n');
                            }
                        }
                    }
                } catch (IOException ignored) {
                }
                synchronized (ioLock) {
                    streamDead = true;
                    curDone = true;
                    ioLock.notifyAll();
                }
            }, "shell-out");
            outThread.setDaemon(true);
            outThread.start();

            Thread errThread = new Thread(() -> {
                try {
                    BufferedReader br = new BufferedReader(
                            new InputStreamReader(p.getErrorStream(), StandardCharsets.UTF_8));
                    String line;
                    while ((line = br.readLine()) != null) {
                        synchronized (ioLock) {
                            if (errBuf.length() < 4096) {
                                errBuf.append(line).append('\n');
                            }
                        }
                    }
                } catch (IOException ignored) {
                }
            }, "shell-err");
            errThread.setDaemon(true);
            errThread.start();
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "cannot start " + bin + ": " + t);
            proc = null;
            stdin = null;
            return false;
        }
    }

    /**
     * Execute one command on the persistent local shell. Returns null on
     * timeout/death. Caller must hold {@link #lock}.
     */
    private static Result execLocked(String cmd, long timeoutMs) {
        if (proc == null || stdin == null) {
            return null;
        }
        StringBuilder out = new StringBuilder();
        synchronized (ioLock) {
            if (streamDead) {
                return null;
            }
            curOut = out;
            curRc = -1;
            curDone = false;
            errBuf.setLength(0);
        }
        try {
            stdin.write(cmd);
            stdin.write("\n");
            stdin.write("echo " + marker + "$?\n");
            stdin.flush();
        } catch (IOException e) {
            return null;
        }
        long deadline = System.currentTimeMillis() + timeoutMs;
        synchronized (ioLock) {
            while (!curDone) {
                long left = deadline - System.currentTimeMillis();
                if (left <= 0) {
                    break;
                }
                try {
                    ioLock.wait(left);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            boolean ok = curDone && !streamDead;
            int rc = curRc;
            curOut = null;
            if (!ok) {
                return null;
            }
            return new Result(rc, out.toString(), errBuf.toString());
        }
    }

    // ---------------- Shizuku UserService transport ----------------

    private static int appVersionCode() {
        try {
            return (int) appCtx.getPackageManager()
                    .getPackageInfo(appCtx.getPackageName(), 0).getLongVersionCode();
        } catch (Exception e) {
            return 1;
        }
    }

    /** Bind the UserService and wait for the connection. Caller holds lock. */
    private static boolean bindShizukuLocked() {
        if (shizukuSvc != null) {
            return true;
        }
        if (appCtx == null || shizukuStatus(appCtx) != ShizukuStatus.READY) {
            return false;
        }
        try {
            ComponentName cn = new ComponentName(appCtx.getPackageName(), ShellService.class.getName());
            shizukuArgs = new Shizuku.UserServiceArgs(cn)
                    .daemon(false)
                    .processNameSuffix("shell")
                    .version(appVersionCode());
            bindLatch = new CountDownLatch(1);
            shizukuConn = new ServiceConnection() {
                @Override
                public void onServiceConnected(ComponentName name, IBinder binder) {
                    shizukuSvc = IShellService.Stub.asInterface(binder);
                    CountDownLatch latch = bindLatch;
                    if (latch != null) {
                        latch.countDown();
                    }
                }

                @Override
                public void onServiceDisconnected(ComponentName name) {
                    shizukuSvc = null;
                }
            };
            Shizuku.bindUserService(shizukuArgs, shizukuConn);
            boolean connected = bindLatch.await(BIND_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            return connected && shizukuSvc != null;
        } catch (Throwable t) {
            Log.w(TAG, "shizuku bind failed: " + t);
            return false;
        }
    }

    private static void unbindShizukuLocked() {
        if (shizukuConn != null) {
            try {
                Shizuku.unbindUserService(shizukuArgs, shizukuConn, true);
            } catch (Throwable ignored) {
            }
            shizukuConn = null;
        }
        shizukuSvc = null;
    }

    /**
     * Run one command through the UserService. The service enforces its own
     * 20 s timeout; returns null only on transport failure (binder dead,
     * service gone). Caller must hold {@link #lock}.
     */
    private static Result execShizukuLocked(String cmd, long timeoutMs) {
        IShellService svc = shizukuSvc;
        if (svc == null) {
            return null;
        }
        ParcelFileDescriptor[] outPipe = null;
        ParcelFileDescriptor[] errPipe = null;
        try {
            outPipe = ParcelFileDescriptor.createPipe();
            errPipe = ParcelFileDescriptor.createPipe();
            ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
            ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
            Thread tOut = drainThread(outPipe[0], outBuf);
            Thread tErr = drainThread(errPipe[0], errBuf);
            tOut.start();
            tErr.start();
            int rc = svc.exec(cmd, outPipe[1], errPipe[1]);
            closePfd(outPipe[1]);
            closePfd(errPipe[1]);
            outPipe[1] = null;
            errPipe[1] = null;
            tOut.join(Math.min(timeoutMs, 10000));
            tErr.join(2000);
            return new Result(rc,
                    outBuf.toString(StandardCharsets.UTF_8.name()),
                    errBuf.toString(StandardCharsets.UTF_8.name()));
        } catch (Throwable t) {
            return null;
        } finally {
            if (outPipe != null) {
                closePfd(outPipe[0]);
                closePfd(outPipe[1]);
            }
            if (errPipe != null) {
                closePfd(errPipe[0]);
                closePfd(errPipe[1]);
            }
        }
    }

    private static Thread drainThread(ParcelFileDescriptor readEnd, ByteArrayOutputStream buf) {
        Thread t = new Thread(() -> {
            try (InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(readEnd)) {
                byte[] b = new byte[8192];
                int n;
                while ((n = in.read(b)) > 0) {
                    synchronized (buf) {
                        buf.write(b, 0, n);
                    }
                }
            } catch (IOException ignored) {
                // Pipe closed (service finished or died); keep what we have.
            }
        }, "shizuku-drain");
        t.setDaemon(true);
        return t;
    }

    private static void closePfd(ParcelFileDescriptor fd) {
        if (fd != null) {
            try {
                fd.close();
            } catch (IOException ignored) {
            }
        }
    }

    // ---------------- command execution ----------------

    /** Run a command and capture its output. */
    static Result run(String cmd) throws IOException {
        synchronized (lock) {
            for (int attempt = 0; attempt < 2; attempt++) {
                if (state == null) {
                    spawnLocked();
                }
                Result r = execOnceLocked(cmd);
                if (r != null) {
                    return r;
                }
                // Transport died or timed out: tear down, respawn, retry once.
                killLocked();
                unbindShizukuLocked();
                state = null;
            }
            throw new IOException("shell unavailable");
        }
    }

    private static Result execOnceLocked(String cmd) {
        if (state == State.SHIZUKU) {
            return execShizukuLocked(cmd, CMD_TIMEOUT_MS);
        }
        if (proc == null) {
            return null;
        }
        return execLocked(cmd, CMD_TIMEOUT_MS);
    }

    static Result runOut(String cmd) throws IOException {
        return run(cmd);
    }

    // ---- Actions (shell equivalents of the original's reflection calls) ----

    static boolean removeTask(int taskId) {
        try {
            return run("am stack remove " + taskId).ok();
        } catch (IOException e) {
            return false;
        }
    }

    static void killBackground(Collection<String> pkgs, int userId) {
        List<String> list = new ArrayList<>();
        for (String p : pkgs) {
            if (p != null && PACKAGE.matcher(p).matches()) {
                list.add(p);
            }
        }
        if (list.isEmpty()) {
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (String p : list) {
            sb.append("am kill --user ").append(userId).append(' ').append(p).append("; ");
        }
        try {
            run(sb.toString());
        } catch (IOException ignored) {
        }
    }

    static boolean forceStop(String pkg) {
        if (pkg == null || !PACKAGE.matcher(pkg).matches()) {
            return false;
        }
        try {
            return run("am force-stop " + pkg).ok();
        } catch (IOException e) {
            return false;
        }
    }

    static boolean killPid(int pid) {
        if (pid <= 1) {
            return false;
        }
        try {
            return run("kill -9 " + pid).ok();
        } catch (IOException e) {
            return false;
        }
    }

    static String readCmdline(int pid) {
        try {
            Result r = run("cat /proc/" + pid + "/cmdline 2>/dev/null | tr '\\0' ' '");
            return r.out.trim();
        } catch (IOException e) {
            return "";
        }
    }

    static boolean setWirelessDebuggingOff() {
        try {
            return run("settings put global adb_wifi_enabled 0").ok();
        } catch (IOException e) {
            return false;
        }
    }

    static boolean grantUsageStats(String pkg) {
        try {
            return run("appops set " + pkg + " GET_USAGE_STATS allow").ok();
        } catch (IOException e) {
            return false;
        }
    }
}
