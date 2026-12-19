package com.mythicaldev.nml;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

final class Versions {
    private static final int RANK_RELEASE = 5;

    private Versions() {}

    static int compare(String a, String b) {
        List<Object> left = parse(a);
        List<Object> right = parse(b);
        int size = Math.max(left.size(), right.size());
        for (int i = 0; i < size; i++) {
            Object x = i < left.size() ? left.get(i) : null;
            Object y = i < right.size() ? right.get(i) : null;
            int result = compareItems(x, y);
            if (result != 0) {
                return result;
            }
        }
        return 0;
    }

    private static List<Object> parse(String version) {
        String s = version == null ? "" : version.toLowerCase(Locale.ROOT).strip();
        List<Object> items = new ArrayList<>();
        int i = 0;
        int n = s.length();
        while (i < n) {
            char c = s.charAt(i);
            if (isDigit(c)) {
                int j = i;
                while (j < n && isDigit(s.charAt(j))) {
                    j++;
                }
                items.add(new BigInteger(s.substring(i, j)));
                i = j;
            } else if (isLetter(c)) {
                int j = i;
                while (j < n && isLetter(s.charAt(j))) {
                    j++;
                }
                boolean followedByDigit = j < n && isDigit(s.charAt(j));
                items.add(normalizeQualifier(s.substring(i, j), followedByDigit));
                i = j;
            } else {
                i++;
            }
        }
        while (!items.isEmpty() && isNullItem(items.get(items.size() - 1))) {
            items.remove(items.size() - 1);
        }
        return items;
    }

    private static String normalizeQualifier(String q, boolean followedByDigit) {
        if (followedByDigit && q.length() == 1) {
            switch (q.charAt(0)) {
                case 'a':
                    return "alpha";
                case 'b':
                    return "beta";
                case 'm':
                    return "milestone";
                default:
                    break;
            }
        }
        return switch (q) {
            case "cr" -> "rc";
            case "ga", "final", "release" -> "";
            default -> q;
        };
    }

    private static boolean isNullItem(Object item) {
        if (item instanceof BigInteger number) {
            return number.signum() == 0;
        }
        return "".equals(item);
    }

    private static int compareItems(Object x, Object y) {
        if (x == null && y == null) {
            return 0;
        }
        if (x == null) {
            return -compareToNull(y);
        }
        if (y == null) {
            return compareToNull(x);
        }
        if (x instanceof BigInteger a) {
            return y instanceof BigInteger b ? a.compareTo(b) : 1;
        }
        if (y instanceof BigInteger) {
            return -1;
        }
        String p = (String) x;
        String q = (String) y;
        int rankP = rank(p);
        int rankQ = rank(q);
        if (rankP != rankQ) {
            return Integer.compare(rankP, rankQ);
        }
        return rankP > 6 ? p.compareTo(q) : 0;
    }

    private static int compareToNull(Object item) {
        if (item instanceof BigInteger number) {
            return number.signum();
        }
        return Integer.compare(rank((String) item), RANK_RELEASE);
    }

    private static int rank(String qualifier) {
        return switch (qualifier) {
            case "alpha" -> 0;
            case "beta" -> 1;
            case "milestone" -> 2;
            case "rc" -> 3;
            case "snapshot" -> 4;
            case "" -> RANK_RELEASE;
            case "sp" -> 6;
            default -> 7;
        };
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static boolean isLetter(char c) {
        return c >= 'a' && c <= 'z';
    }
}
