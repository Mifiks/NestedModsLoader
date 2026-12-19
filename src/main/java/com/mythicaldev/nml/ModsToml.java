package com.mythicaldev.nml;

import java.util.ArrayList;
import java.util.List;

final class ModsToml {
    record Mod(String modId, String version) {}

    record Dependency(String owner, String modId, boolean required) {}

    private final List<Mod> mods = new ArrayList<>();
    private final List<Dependency> dependencies = new ArrayList<>();

    private int stringMode;
    private int arrayDepth;

    private enum Table { OTHER, MOD, DEPENDENCY }

    private Table table = Table.OTHER;
    private String curModId;
    private String curVersion;
    private String curOwner;
    private String curType;
    private String curMandatory;

    private ModsToml() {}

    List<Mod> mods() {
        return mods;
    }

    List<Dependency> dependencies() {
        return dependencies;
    }

    static ModsToml parse(String text) {
        ModsToml toml = new ModsToml();
        for (String raw : text.split("\\R", -1)) {
            toml.line(raw);
        }
        toml.finishTable();
        return toml;
    }

    private void line(String raw) {
        if (stringMode != 0 || arrayDepth > 0) {
            scan(raw, 0);
            return;
        }
        String line = raw.strip();
        if (line.isEmpty() || line.startsWith("#")) {
            return;
        }
        if (line.startsWith("[")) {
            int end = scan(line, 0);
            startTable(line.substring(0, end).strip());
            return;
        }
        int eq = line.indexOf('=');
        if (eq < 0) {
            scan(line, 0);
            return;
        }
        String key = unquoteKey(line.substring(0, eq).strip());
        String valueText = line.substring(eq + 1);
        if (table != Table.OTHER) {
            String value = singleLineValue(valueText);
            if (value != null) {
                switch (key) {
                    case "modId" -> curModId = value;
                    case "version" -> curVersion = value;
                    case "type" -> curType = value;
                    case "mandatory" -> curMandatory = value;
                    default -> {}
                }
            }
        }
        scan(valueText, 0);
    }

    private void startTable(String header) {
        finishTable();
        if (header.startsWith("[[") && header.endsWith("]]")) {
            String name = header.substring(2, header.length() - 2).strip();
            if (name.equals("mods")) {
                table = Table.MOD;
                return;
            }
            if (name.startsWith("dependencies.")) {
                table = Table.DEPENDENCY;
                curOwner = unquoteKey(name.substring("dependencies.".length()).strip());
                return;
            }
        }
        table = Table.OTHER;
    }

    private void finishTable() {
        if (table == Table.MOD && curModId != null && !curModId.isBlank()) {
            mods.add(new Mod(curModId.strip(), curVersion));
        } else if (table == Table.DEPENDENCY && curModId != null && !curModId.isBlank()) {
            dependencies.add(new Dependency(curOwner, curModId.strip(), isRequired()));
        }
        table = Table.OTHER;
        curModId = null;
        curVersion = null;
        curOwner = null;
        curType = null;
        curMandatory = null;
    }

    private boolean isRequired() {
        if (curType != null) {
            return curType.strip().equalsIgnoreCase("required");
        }
        if (curMandatory != null) {
            return !curMandatory.strip().equalsIgnoreCase("false");
        }
        return true;
    }

    private static String singleLineValue(String valueText) {
        String v = valueText.strip();
        if (v.isEmpty()) {
            return null;
        }
        if (v.startsWith("\"\"\"") || v.startsWith("'''")) {
            return null;
        }
        char first = v.charAt(0);
        if (first == '"') {
            StringBuilder sb = new StringBuilder();
            for (int i = 1; i < v.length(); i++) {
                char c = v.charAt(i);
                if (c == '\\' && i + 1 < v.length()) {
                    char next = v.charAt(++i);
                    sb.append(switch (next) {
                        case 'n' -> '\n';
                        case 't' -> '\t';
                        default -> next;
                    });
                } else if (c == '"') {
                    return sb.toString();
                } else {
                    sb.append(c);
                }
            }
            return null;
        }
        if (first == '\'') {
            int end = v.indexOf('\'', 1);
            return end < 0 ? null : v.substring(1, end);
        }
        if (first == '[' || first == '{') {
            return null;
        }
        int hash = v.indexOf('#');
        return (hash >= 0 ? v.substring(0, hash) : v).strip();
    }

    private static String unquoteKey(String key) {
        if (key.length() >= 2) {
            char first = key.charAt(0);
            char last = key.charAt(key.length() - 1);
            if ((first == '"' || first == '\'') && last == first) {
                return key.substring(1, key.length() - 1);
            }
        }
        return key;
    }

    private int scan(String s, int from) {
        int i = from;
        int n = s.length();
        while (i < n) {
            if (stringMode != 0) {
                char quote = stringMode == 1 ? '"' : '\'';
                int j = i;
                boolean closed = false;
                while (j < n) {
                    char c = s.charAt(j);
                    if (stringMode == 1 && c == '\\') {
                        j += 2;
                        continue;
                    }
                    if (c == quote && s.startsWith(String.valueOf(quote).repeat(3), j)) {
                        j += 3;
                        while (j < n && s.charAt(j) == quote) {
                            j++;
                        }
                        closed = true;
                        break;
                    }
                    j++;
                }
                if (!closed) {
                    return n;
                }
                stringMode = 0;
                i = j;
                continue;
            }
            char c = s.charAt(i);
            if (c == '#') {
                return i;
            }
            if (s.startsWith("\"\"\"", i)) {
                stringMode = 1;
                i += 3;
            } else if (s.startsWith("'''", i)) {
                stringMode = 2;
                i += 3;
            } else if (c == '"') {
                i++;
                while (i < n && s.charAt(i) != '"') {
                    i += s.charAt(i) == '\\' ? 2 : 1;
                }
                i++;
            } else if (c == '\'') {
                int end = s.indexOf('\'', i + 1);
                i = end < 0 ? n : end + 1;
            } else {
                if (c == '[') {
                    arrayDepth++;
                } else if (c == ']') {
                    arrayDepth = Math.max(0, arrayDepth - 1);
                }
                i++;
            }
        }
        return n;
    }
}
