package com.systemmonitor.root;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Prettifies `ro.soc.manufacturer + ro.soc.model` into a marketing name. */
final class Soc {
    private static final Map<String, String> NAMES = new HashMap<>();

    static {
        String[] pairs = {
                "SM8750", "Snapdragon 8 Elite", "SM8650", "Snapdragon 8 Gen 3",
                "SM8635", "Snapdragon 8s Gen 3", "SM8550", "Snapdragon 8 Gen 2",
                "SM8475", "Snapdragon 8+ Gen 1", "SM8450", "Snapdragon 8 Gen 1",
                "SM8350", "Snapdragon 888", "SM8150", "Snapdragon 855",
                "SDM845", "Snapdragon 845", "SM7675", "Snapdragon 7+ Gen 3",
                "SM7635", "Snapdragon 7s Gen 3", "SM7550", "Snapdragon 7 Gen 3",
                "SM7475", "Snapdragon 7+ Gen 2", "SM7435", "Snapdragon 7s Gen 2",
                "SM7450", "Snapdragon 7 Gen 1", "SM7325", "Snapdragon 778G",
                "SM7350", "Snapdragon 780G", "SM7250", "Snapdragon 765G",
                "SM7225", "Snapdragon 750G", "SM7150", "Snapdragon 730",
                "SM7125", "Snapdragon 720G", "SM6450", "Snapdragon 6 Gen 1",
                "SM6375", "Snapdragon 695 5G", "SM6350", "Snapdragon 690 5G",
                "SM6225", "Snapdragon 680", "SM6125", "Snapdragon 665",
                "SM6115", "Snapdragon 662", "SM6150", "Snapdragon 675",
                "SDM660", "Snapdragon 660", "SDM636", "Snapdragon 636",
                "SM4450", "Snapdragon 4 Gen 2", "SM4375", "Snapdragon 4 Gen 1",
                "SM4350", "Snapdragon 480 5G", "SDM450", "Snapdragon 450",
                "SDM439", "Snapdragon 439", "MT6989", "Dimensity 9300",
                "MT6985", "Dimensity 9200", "MT6983", "Dimensity 9000",
                "MT6895", "Dimensity 8100", "MT6893", "Dimensity 1200",
                "MT6886", "Dimensity 7200", "MT6833", "Dimensity 700",
                "MT6835", "Dimensity 6100+", "MT6789", "Helio G99",
                "MT6781", "Helio G96", "MT6762", "Helio P22"
        };
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            NAMES.put(pairs[i], pairs[i + 1]);
        }
    }

    private Soc() {
    }

    static String pretty(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim();
        if (s.isEmpty()) {
            return s;
        }
        String[] parts = s.split(" ");
        String model = parts[parts.length - 1].toUpperCase(Locale.ROOT);
        String vendor = parts.length > 1 ? parts[0].toUpperCase(Locale.ROOT) : "";
        String name = NAMES.get(model);
        if (name != null) {
            return name + " (" + model + ")";
        }
        if (vendor.equals("QTI") || vendor.equals("QUALCOMM")) {
            return "Qualcomm " + model;
        }
        if (vendor.startsWith("MEDIATEK") || vendor.equals("MTK")) {
            return "MediaTek " + model;
        }
        return s;
    }
}
