package com.mythicaldev.nml;

import java.util.Collection;
import java.util.stream.Collectors;

final class Messages {
    static final String PATTERN = "{0}";

    private static final int MAX_LISTED = 8;

    private Messages() {}

    static String restartRequired(Collection<String> files) {
        return "Nested Mods Loader: some mods were moved or postponed for this launch (" + list(files)
                + "). Please restart the game to load them properly.";
    }

    static String moveFailed(Collection<String> files) {
        return "Nested Mods Loader: could not move mods automatically (" + list(files)
                + "). Please move them to the top-level mods folder manually and restart the game.";
    }

    static String brokenJars(Collection<String> files) {
        return "Nested Mods Loader: skipped broken mods whose metadata still contains raw ${...} placeholders ("
                + list(files) + "). Please delete them from the mods folder.";
    }

    static String unexpectedError(String details) {
        return "Nested Mods Loader: unexpected error while searching nested mods, they were skipped (" + details + ").";
    }

    private static String list(Collection<String> files) {
        String shown = files.stream().limit(MAX_LISTED).collect(Collectors.joining(", "));
        int more = files.size() - MAX_LISTED;
        return more > 0 ? shown + " and " + more + " more" : shown;
    }
}
