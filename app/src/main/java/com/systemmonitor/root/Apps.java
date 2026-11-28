package com.systemmonitor.root;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;

import java.util.HashMap;
import java.util.Map;

/** PackageManager caches: uid→packages, labels, icons, launchable flags. */
final class Apps {
    private final PackageManager pm;
    private final Map<String, String> labels = new HashMap<>();
    private final Map<String, Drawable> icons = new HashMap<>();
    private final Map<String, Boolean> launchable = new HashMap<>();
    private final Map<Integer, String[]> uidPkgs = new HashMap<>();

    Apps(Context context) {
        this.pm = context.getPackageManager();
    }

    String packageFor(int uid, String procName) {
        if (uid < 10000) {
            return null;
        }
        String[] pkgs = uidPkgs.get(uid);
        if (pkgs == null) {
            pkgs = pm.getPackagesForUid(uid);
            if (pkgs == null) {
                pkgs = new String[0];
            }
            uidPkgs.put(uid, pkgs);
        }
        if (pkgs.length == 0) {
            return null;
        }
        String base = procName;
        int colon = base.indexOf(':');
        if (colon > 0) {
            base = base.substring(0, colon);
        }
        for (String p : pkgs) {
            if (p.equals(base)) {
                return p;
            }
        }
        for (String p : pkgs) {
            if (base.startsWith(p)) {
                return p;
            }
        }
        return pkgs[0];
    }

    boolean packageCertain(int uid, String procName, String pkg) {
        if (pkg == null || packageFor(uid, procName) == null) {
            return false;
        }
        String[] pkgs = uidPkgs.get(uid);
        if (pkgs != null && pkgs.length == 1) {
            return pkgs[0].equals(pkg);
        }
        String base = procName;
        int colon = base.indexOf(':');
        if (colon > 0) {
            base = base.substring(0, colon);
        }
        return base.equals(pkg);
    }

    String label(String pkg) {
        String v = labels.get(pkg);
        if (v != null) {
            return v;
        }
        try {
            v = String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)));
        } catch (Exception e) {
            v = pkg;
        }
        labels.put(pkg, v);
        return v;
    }

    Drawable icon(String pkg) {
        Drawable d = icons.get(pkg);
        if (d != null) {
            return d;
        }
        try {
            d = pm.getApplicationIcon(pkg);
        } catch (Exception e) {
            d = null;
        }
        if (d != null) {
            icons.put(pkg, d);
        }
        return d;
    }

    boolean isLaunchable(String pkg) {
        Boolean b = launchable.get(pkg);
        if (b != null) {
            return b;
        }
        boolean v;
        try {
            Intent i = pm.getLaunchIntentForPackage(pkg);
            v = i != null;
        } catch (Exception e) {
            v = false;
        }
        launchable.put(pkg, v);
        return v;
    }

    void clear() {
        labels.clear();
        icons.clear();
        launchable.clear();
        uidPkgs.clear();
    }
}
