package com.systemmonitor.root;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.provider.Settings;
import android.util.Log;

import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Application: prefs, visibility flag, crash handler, wireless-debugging auto-off. */
public class App extends Application {
    private static final String PREFS = "sysmon";
    private static final String SPEED = "speed_ms";
    private static final String AUTO_WD_OFF = "auto_wd_off";
    private static final String BACKEND = "backend";
    private static final String PROC_ALL_MODE = "proc_all_mode";
    private static final long GRACE_MS = 3000;
    static volatile boolean visible;

    @Override
    public void onCreate() {
        super.onCreate();
        installCrashHandler();
        Shell.init(this);
    }

    private void installCrashHandler() {
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, e) -> {
            try {
                File dir = getExternalFilesDir(null);
                if (dir != null) {
                    StringWriter sw = new StringWriter();
                    e.printStackTrace(new PrintWriter(sw));
                    String stamp = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
                    try (FileWriter fw = new FileWriter(new File(dir, "crash.txt"), true)) {
                        fw.write("=== " + stamp + " thread=" + thread.getName() + " ===\n");
                        fw.write(sw.toString());
                        fw.write("\n");
                    }
                }
            } catch (Throwable ignored) {
            }
            if (prev != null) {
                prev.uncaughtException(thread, e);
            }
        });
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, 0);
    }

    static int speed(Context c) {
        return prefs(c).getInt(SPEED, 2000);
    }

    static void setSpeed(Context c, int ms) {
        prefs(c).edit().putInt(SPEED, ms).apply();
    }

    static boolean closeRecents(Context c) {
        return prefs(c).getBoolean("close_recents", false);
    }

    static void setCloseRecents(Context c, boolean v) {
        prefs(c).edit().putBoolean("close_recents", v).apply();
    }

    /** Selected privileged backend: "root" (default) or "shizuku". */
    static String backendPref(Context c) {
        return prefs(c).getString(BACKEND, "root");
    }

    static void setBackendPref(Context c, String v) {
        prefs(c).edit().putString(BACKEND, v).apply();
    }

    /** Processes tab mode: false = grouped by app, true = raw all-processes list. */
    static boolean procAllMode(Context c) {
        return prefs(c).getBoolean(PROC_ALL_MODE, false);
    }

    static void setProcAllMode(Context c, boolean v) {
        prefs(c).edit().putBoolean(PROC_ALL_MODE, v).apply();
    }

    static boolean railExpanded(Context c, boolean def) {
        return prefs(c).getBoolean("rail_expanded", def);
    }

    static void setRailExpanded(Context c, boolean v) {
        prefs(c).edit().putBoolean("rail_expanded", v).apply();
    }

    static boolean autoWdOff(Context c) {
        return prefs(c).getBoolean(AUTO_WD_OFF, true);
    }

    static void setAutoWdOff(Context c, boolean v) {
        prefs(c).edit().putBoolean(AUTO_WD_OFF, v).apply();
        if (v) {
            maybeDisableWirelessDebugging(c);
        }
    }

    static boolean wirelessDebuggingOn(Context c) {
        return Settings.Global.getInt(c.getContentResolver(), "adb_wifi_enabled", 0) == 1;
    }

    static void maybeDisableWirelessDebugging(Context c) {
        final Context app = c.getApplicationContext();
        if (!autoWdOff(app) || !wirelessDebuggingOn(app)) {
            return;
        }
        new Thread(() -> {
            try {
                Thread.sleep(GRACE_MS);
            } catch (InterruptedException ignored) {
            }
            if (autoWdOff(app) && wirelessDebuggingOn(app)
                    && Shell.privileged(Shell.state(app))) {
                boolean ok = Shell.setWirelessDebuggingOff();
                Log.i("SystemMonitor", "Wireless debugging auto-off: " + ok);
            }
        }, "wd-off").start();
    }
}
