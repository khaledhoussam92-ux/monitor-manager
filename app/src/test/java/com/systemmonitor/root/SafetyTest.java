package com.systemmonitor.root;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;

/** JVM tests for the All-processes safety classifier and guarded kill script. */
public class SafetyTest {

    private static ProcInfo proc(int uid, String pkg, String oom) {
        ProcInfo p = new ProcInfo();
        p.pid = 4242;
        p.uid = uid;
        p.pkg = pkg;
        p.name = pkg != null ? pkg : "proc";
        p.oom = oom;
        p.startTicks = 987654321L;
        return p;
    }

    private static Safety.Ctx ctx() {
        Safety.Ctx c = new Safety.Ctx();
        c.ownPkg = "com.systemmonitor.root";
        return c;
    }

    // ---------- PROTECTED ----------

    @Test
    public void systemUidIsProtected() {
        assertEquals(Safety.Level.PROTECTED, Safety.classify(proc(0, null, "cached"), ctx()));
        assertEquals(Safety.Level.PROTECTED, Safety.classify(proc(1000, null, "cached"), ctx()));
        assertEquals(Safety.Level.PROTECTED, Safety.classify(proc(2000, null, null), ctx()));
        assertEquals(Safety.Level.PROTECTED, Safety.classify(proc(9999, "com.sys", "cached"), ctx()));
    }

    @Test
    public void ownPackageIsProtected() {
        assertEquals(Safety.Level.PROTECTED,
                Safety.classify(proc(10123, "com.systemmonitor.root", "cached"), ctx()));
    }

    @Test
    public void foregroundAndPersistentAreProtected() {
        for (String oom : new String[]{"fore", "home", "pers", "persvc", "sys", "native"}) {
            assertEquals(oom, Safety.Level.PROTECTED,
                    Safety.classify(proc(10123, "com.example.app", oom), ctx()));
        }
    }

    @Test
    public void homePackageIsProtected() {
        Safety.Ctx c = ctx();
        c.protectedPkgs = new HashSet<>(Collections.singletonList("com.launcher"));
        assertEquals(Safety.Level.PROTECTED,
                Safety.classify(proc(10123, "com.launcher", "cached"), c));
    }

    @Test
    public void nullProcessIsProtected() {
        assertEquals(Safety.Level.PROTECTED, Safety.classify(null, ctx()));
    }

    // ---------- SAFE ----------

    @Test
    public void cachedUserAppIsSafe() {
        assertEquals(Safety.Level.SAFE,
                Safety.classify(proc(10123, "com.example.app", "cached"), ctx()));
        assertEquals(Safety.Level.SAFE,
                Safety.classify(proc(10234, "com.other.app", "cached"), ctx()));
    }

    // ---------- CAUTION ----------

    @Test
    public void cachedWithServiceSiblingIsCaution() {
        Safety.Ctx c = ctx();
        c.servicePkgs = new HashSet<>(Collections.singletonList("com.example.app"));
        assertEquals(Safety.Level.CAUTION,
                Safety.classify(proc(10123, "com.example.app", "cached"), c));
    }

    @Test
    public void cachedWithActiveSiblingIsCaution() {
        Safety.Ctx c = ctx();
        c.activePkgs = new HashSet<>(Collections.singletonList("com.example.app"));
        assertEquals(Safety.Level.CAUTION,
                Safety.classify(proc(10123, "com.example.app", "cached"), c));
    }

    @Test
    public void cachedLockedOrMediaIsCaution() {
        Safety.Ctx locked = ctx();
        locked.lockedPkgs = new HashSet<>(Collections.singletonList("com.example.app"));
        assertEquals(Safety.Level.CAUTION,
                Safety.classify(proc(10123, "com.example.app", "cached"), locked));
        Safety.Ctx media = ctx();
        media.mediaPkgs = new HashSet<>(Collections.singletonList("com.example.app"));
        assertEquals(Safety.Level.CAUTION,
                Safety.classify(proc(10123, "com.example.app", "cached"), media));
    }

    @Test
    public void nonCachedUserStatesAreCaution() {
        for (String oom : new String[]{"vis", "percept", "perceptl", "perceptm",
                "servicea", "serviceb", "heavy", "backup", "prev"}) {
            assertEquals(oom, Safety.Level.CAUTION,
                    Safety.classify(proc(10123, "com.example.app", oom), ctx()));
        }
    }

    @Test
    public void unknownStateIsCautionNeverSafe() {
        assertEquals(Safety.Level.CAUTION,
                Safety.classify(proc(10123, "com.example.app", null), ctx()));
        assertEquals(Safety.Level.CAUTION,
                Safety.classify(proc(10123, "com.example.app", "weird"), ctx()));
        // No resolved package → cannot verify → caution even when cached.
        assertEquals(Safety.Level.CAUTION,
                Safety.classify(proc(10123, null, "cached"), ctx()));
    }

    // ---------- package-set builders ----------

    @Test
    public void serviceAndActivePackages() {
        List<ProcInfo> procs = Arrays.asList(
                proc(10123, "com.a", "serviceb"),
                proc(10123, "com.a", "cached"),
                proc(10124, "com.b", "fore"),
                proc(10125, "com.c", "cached"),
                proc(1000, null, "sys"));
        assertEquals(new HashSet<>(Collections.singletonList("com.a")),
                Safety.servicePackages(procs));
        assertEquals(new HashSet<>(Collections.singletonList("com.b")),
                Safety.activePackages(procs));
    }

    // ---------- kill script ----------

    @Test
    public void killScriptGuardsByStarttime() {
        ProcInfo a = proc(10123, "com.a", "cached");
        a.pid = 111;
        a.startTicks = 555;
        ProcInfo b = proc(10124, "com.b", "cached");
        b.pid = 222;
        b.startTicks = 666;
        String script = Safety.killScript(Arrays.asList(a, b));
        assertTrue(script.contains("/proc/111/stat"));
        assertTrue(script.contains("[ \"$s\" = \"555\" ] && kill -9 111;"));
        assertTrue(script.contains("/proc/222/stat"));
        assertTrue(script.contains("[ \"$s\" = \"666\" ] && kill -9 222;"));
    }

    @Test
    public void killScriptSkipsUnguardable() {
        ProcInfo noTicks = proc(10123, "com.a", "cached");
        noTicks.pid = 333;
        noTicks.startTicks = -1;
        ProcInfo init = proc(0, null, "sys");
        init.pid = 1;
        init.startTicks = 10;
        assertEquals("", Safety.killScript(Arrays.asList(noTicks, init)));
        assertEquals("", Safety.killScript(Collections.emptyList()));
    }

    @Test
    public void isSystemBoundary() {
        assertTrue(Safety.isSystem(proc(9999, null, null)));
        assertFalse(Safety.isSystem(proc(10000, null, null)));
    }
}
