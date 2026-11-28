package com.systemmonitor.root;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * JVM tests for the pure parsers, using the exact command-output formats
 * the original SystemMonitor 2.8 consumes (from the RE report).
 */
public class ParserTest {

    // ---------- Sampler: /proc/stat, ps, /proc/<pid>/stat ----------

    @Test
    public void kbOf() {
        assertEquals(16384000L, Sampler.kbOf("MemTotal:       16384000 kB"));
        assertEquals(0L, Sampler.kbOf("MemTotal:"));
        assertEquals(0L, Sampler.kbOf("garbage line here"));
    }

    @Test
    public void cpuLineTotals() {
        long[] t = Sampler.cpuLineTotals("cpu  100 0 50 800 10 0 0 0 0 0");
        assertEquals(960L, t[0]);
        assertEquals(810L, t[1]); // idle + iowait
        assertNull(Sampler.cpuLineTotals("intr 123 456"));
        assertNull(Sampler.cpuLineTotals("cpu  x y z"));
    }

    @Test
    public void cpuPct() {
        assertEquals(0.0f, Sampler.cpuPct(new long[]{100, 50}, new long[]{200, 150}), 0.001f);
        assertEquals(50.0f, Sampler.cpuPct(new long[]{100, 50}, new long[]{200, 100}), 0.001f);
        assertEquals(100.0f, Sampler.cpuPct(new long[]{0, 0}, new long[]{100, 0}), 0.001f);
        assertEquals(0.0f, Sampler.cpuPct(new long[]{100, 50}, new long[]{100, 50}), 0.001f);
    }

    @Test
    public void parsePsLine() {
        ProcInfo p = Sampler.parsePsLine(" 12345 10123  204800 com.example.app");
        assertEquals(12345, p.pid);
        assertEquals(10123, p.uid);
        assertEquals(204800L, p.rssKb);
        assertEquals("com.example.app", p.name);
        // kernel threads and garbage are dropped
        assertNull(Sampler.parsePsLine("  2 0 0 [kthreadd]"));
        assertNull(Sampler.parsePsLine("PID UID RSS NAME"));
        assertNull(Sampler.parsePsLine(""));
    }

    @Test
    public void scanPidStat() {
        long[] out = new long[20];
        // pid (comm) state ppid ... utime stime ... num_threads itrealvalue starttime
        String line = "12345 (com.example.app) S 1 12345 12345 0 -1 4194304 100 0 0 0 1000 500 0 0 20 0 7 0 987654321 1000000 0";
        assertEquals(12345, Sampler.scanPidStat(line, out));
        assertEquals(1L, out[1]);        // ppid
        assertEquals(1000L, out[11]);    // utime
        assertEquals(500L, out[12]);     // stime
        assertEquals(7L, out[17]);       // num_threads
        assertEquals(987654321L, out[19]); // starttime
        assertEquals(-1, Sampler.scanPidStat("garbage", new long[20]));
        // comm containing ')' and spaces
        String tricky = "999 (weird ) name) S 2 3 4 0 -1 0 0 0 0 0 10 20 0 0 20 0 3 0 555 0";
        assertEquals(999, Sampler.scanPidStat(tricky, out));
        assertEquals(10L, out[11]);
        assertEquals(555L, out[19]);
    }

    // ---------- Sampler: dumpsys meminfo -c / gpu / thermalservice ----------

    @Test
    public void parseMeminfoCsv() {
        String section = "proc,cached,10234,12345,204800,1,2,3\n"
                + "proc,fore,10123,999,102400,1,2,3\n"
                + "proc,percept,1000,badpid,1\n"
                + "system,whatever\n";
        Map<Integer, long[]> pss = new HashMap<>();
        Map<Integer, String> oom = new HashMap<>();
        Sampler.parseMeminfoCsv(section, pss, oom);
        assertEquals(204800L, pss.get(12345)[0]);
        assertEquals("cached", oom.get(12345));
        assertEquals(102400L, pss.get(999)[0]);
        assertEquals("fore", oom.get(999));
        assertEquals(2, pss.size());
    }

    @Test
    public void parseGpuMem() {
        String section = "Global total: 1073741824\n"
                + "Proc 12345 total: 2097152\n"
                + "Proc 999 total: 1048576\n"
                + "Proc garbage total: 1\n";
        long[] total = new long[1];
        Map<Integer, Long> map = Sampler.parseGpuMem(section, total);
        assertEquals(1048576L, total[0]);      // bytes → KB
        assertEquals(2048L, (long) map.get(12345));
        assertEquals(1024L, (long) map.get(999));
        assertEquals(2, map.size());
    }

    @Test
    public void parseThermals() {
        String section = "Current temperatures from HAL:\n"
                + "Temperature{mValue=55.2, mType=0, mName=CPU, mStatus=0}\n"
                + "Temperature{mValue=60.0, mType=0, mName=CPU2, mStatus=0}\n"
                + "Temperature{mValue=48.5, mType=1, mName=GPU, mStatus=0}\n"
                + "Temperature{mValue=31.0, mType=2, mName=BATTERY, mStatus=0}\n"
                + "Current cooling devices from HAL:\n"
                + "Temperature{mValue=99.0, mType=0, mName=CPU, mStatus=0}\n";
        float[] t = Sampler.parseThermals(section);
        assertEquals(60.0f, t[0], 0.01f); // max CPU, cooling section ignored
        assertEquals(48.5f, t[1], 0.01f);
        assertEquals(31.0f, t[2], 0.01f);
        float[] none = Sampler.parseThermals("nothing here");
        assertEquals(-1.0f, none[0], 0.01f);
    }

    @Test
    public void parseThermalZones() {
        List<String[]> zones = Sampler.parseThermalZones("cpu-thermal 55200\nbattery 31000\ngarbage\n");
        assertEquals(2, zones.size());
        assertEquals("cpu-thermal", zones.get(0)[0]);
        assertEquals("55", zones.get(0)[1]);
        assertEquals("battery", zones.get(1)[0]);
        assertEquals("31", zones.get(1)[1]);
    }

    @Test
    public void parseGpuBusy() {
        assertEquals(43.0f, Sampler.parseGpuBusy("43%"), 0.01f);
        assertEquals(65.0f, Sampler.parseGpuBusy("65"), 0.01f);
        assertEquals(25.0f, Sampler.parseGpuBusy("250 1000"), 0.01f);
        assertEquals(-1.0f, Sampler.parseGpuBusy(""), 0.01f);
        assertEquals(-1.0f, Sampler.parseGpuBusy("n/a"), 0.01f);
    }

    @Test
    public void parseVmstat() {
        long[] v = Sampler.parseVmstat("nr_free_pages 1\npgpgin 1234\npgpgout 567\n");
        assertEquals(1234L, v[0]);
        assertEquals(567L, v[1]);
        long[] none = Sampler.parseVmstat("");
        assertEquals(-1L, none[0]);
        assertEquals(-1L, none[1]);
    }

    @Test
    public void parseFreqs() {
        long[] f = Sampler.parseFreqs("1400000\n2000000\n\njunk\n");
        assertEquals(2, f.length);
        assertEquals(1400000L, f[0]);
        assertEquals(2000000L, f[1]);
    }

    // ---------- Cleaner parsers ----------

    @Test
    public void parseLocked() {
        Set<String> locked = Cleaner.parseLocked("{\"pkgs\": [\"com.a.app\", \"com.b.app\"]}");
        assertEquals(2, locked.size());
        assertTrue(locked.contains("com.a.app"));
        assertTrue(locked.contains("com.b.app"));
        assertTrue(Cleaner.parseLocked(null).isEmpty());
        assertTrue(Cleaner.parseLocked("null").isEmpty());
    }

    @Test
    public void parseMediaPlaying() {
        String out = "package=com.spotify.music\n"
                + "  state=PlaybackState {state=3, position=100}\n"
                + "package=com.paused.app\n"
                + "  state=PlaybackState {state=2, position=0}\n"
                + "package=com.buffering.app\n"
                + "  state=PlaybackState {state=6, position=0}\n";
        Set<String> playing = Cleaner.parseMediaPlaying(out);
        assertTrue(playing.contains("com.spotify.music"));
        assertTrue(playing.contains("com.buffering.app"));
        assertEquals(2, playing.size());
        assertTrue(Cleaner.parseMediaPlaying(null).isEmpty());
    }

    @Test
    public void isServiceState() {
        assertTrue(Cleaner.isServiceState("servicea"));
        assertTrue(Cleaner.isServiceState("serviceb"));
        assertTrue(Cleaner.isServiceState("heavy"));
        assertTrue(Cleaner.isServiceState("backup"));
        assertTrue(!Cleaner.isServiceState("cached"));
        assertTrue(!Cleaner.isServiceState(null));
    }

    @Test
    public void parseRecents() {
        String recents = "* Recent #0: Task{aaa #12 type=standard}\n"
                + "    userId=0\n"
                + "    mActivityComponent=com.example.app/.MainActivity\n"
                + "* Recent #1: Task{bbb #7 type=standard}\n"
                + "    userId=0\n"
                + "    mActivityComponent=com.visible.app/.Main\n"
                + "* Recent #2: Task{ccc #3 type=home}\n"
                + "    userId=0\n"
                + "    mActivityComponent=com.launcher/.Home\n"
                + "Visible recent tasks (most recent first):\n"
                + "  id=12 userId=0\n"
                + "  id=7 userId=0\n"
                + "  id=3 userId=0\n";
        String stack = "taskId=12: visible=false\n"
                + "taskId=7: visible=true\n"
                + "taskId=3: visible=true\n";
        Set<String> protectedOut = new HashSet<>();
        List<Cleaner.RecentTask> tasks = Cleaner.parseRecents(
                recents + "@@SM_STACK@@" + stack, 0, protectedOut);
        // Only #12: standard, shown, not visible now. #7 is visible, #3 is home.
        assertEquals(1, tasks.size());
        assertEquals(12, tasks.get(0).id);
        assertEquals("com.example.app", tasks.get(0).pkg);
        assertTrue(protectedOut.contains("com.launcher"));
        // Missing stack data → null (unknown, don't close anything)
        assertNull(Cleaner.parseRecents(recents, 0, new HashSet<>()));
    }

    // ---------- Soc / ProcInfo ----------

    @Test
    public void socPretty() {
        assertEquals("Snapdragon 8 Gen 2 (SM8550)", Soc.pretty("QTI SM8550"));
        assertEquals("MediaTek MT6879V_T/ZA", Soc.pretty("MEDIATEK MT6879V_T/ZA"));
        assertEquals("Qualcomm SM9999", Soc.pretty("QTI SM9999"));
        assertEquals("Helio G99 (MT6789)", Soc.pretty("MTK MT6789"));
        assertEquals("Exynos 2200", Soc.pretty("Exynos 2200"));
        assertNull(Soc.pretty(null));
    }

    @Test
    public void oomLabels() {
        assertEquals("Cache", ProcInfo.oomLabel("cached"));
        assertEquals("Foreground", ProcInfo.oomLabel("fore"));
        assertEquals("", ProcInfo.oomLabel(null));
        assertEquals("weird", ProcInfo.oomLabel("weird"));
        assertTrue(ProcInfo.oomRank("cached") > ProcInfo.oomRank("fore"));
        assertEquals(99, ProcInfo.oomRank(null));
    }
}
