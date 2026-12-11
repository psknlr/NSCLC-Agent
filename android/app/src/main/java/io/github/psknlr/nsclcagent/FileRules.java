package io.github.psknlr.nsclcagent;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** File-name and file-type rules for saving and picking files (pure: JVM-tested). */
final class FileRules {
    static final String FALLBACK_NAME = "nsclc-export.json";
    private static final int MAX_NAME = 120;

    private FileRules() {}

    /** A file name the page suggests, made safe for the system "Save as" dialog. */
    static String safeName(String name) {
        if (name == null) return FALLBACK_NAME;
        String safe = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        while (safe.startsWith(".")) safe = safe.substring(1);
        if (safe.length() > MAX_NAME) safe = safe.substring(safe.length() - MAX_NAME);
        return safe.isEmpty() ? FALLBACK_NAME : safe;
    }

    /**
     * MIME types for the system file picker from an <input accept> list.
     * Images keep their types (the photo picker opens); anything else lists
     * every file, because Android often labels .json as octet-stream and
     * would grey it out. The page validates what it reads.
     */
    static String[] pickerTypes(String[] accept) {
        List<String> types = new ArrayList<>();
        if (accept != null) {
            for (String entry : accept) {
                if (entry == null) continue;
                for (String type : entry.split(",")) {
                    String t = type.trim().toLowerCase(Locale.ROOT);
                    if (t.isEmpty()) continue;
                    if (!t.startsWith("image/")) return new String[] {"*/*"};
                    if (!types.contains(t)) types.add(t);
                }
            }
        }
        return types.isEmpty() ? new String[] {"*/*"} : types.toArray(new String[0]);
    }
}
