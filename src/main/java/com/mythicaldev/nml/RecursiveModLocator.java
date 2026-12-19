package com.mythicaldev.nml;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import net.neoforged.fml.ModLoadingIssue;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforgespi.ILaunchContext;
import net.neoforged.neoforgespi.locating.IDiscoveryPipeline;
import net.neoforged.neoforgespi.locating.IModFileCandidateLocator;
import net.neoforged.neoforgespi.locating.IncompatibleFileReporting;
import net.neoforged.neoforgespi.locating.ModFileDiscoveryAttributes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class RecursiveModLocator implements IModFileCandidateLocator {
    private static final Logger LOGGER = LoggerFactory.getLogger("NestedModsLoader");
    private static final String QUARANTINE_DIR = ".nml-duplicates";
    private static final int MAX_DEPTH = 32;

    @Override
    public int getPriority() {
        return HIGHEST_SYSTEM_PRIORITY + 100;
    }

    @Override
    public void findCandidates(ILaunchContext context, IDiscoveryPipeline pipeline) {
        try {
            new Scan(context, pipeline).run();
        } catch (Exception e) {
            LOGGER.error("Nested Mods Loader failed unexpectedly; nested mods are skipped for this launch", e);
            String message = Messages.unexpectedError(String.valueOf(e));
            LOGGER.error(message);
            pipeline.addIssue(ModLoadingIssue.warning(Messages.PATTERN, message));
        }
    }

    @Override
    public String toString() {
        return "{nested mods locator}";
    }

    private static final Comparator<JarInfo> PREFERENCE = Comparator
            .<JarInfo, String>comparing(JarInfo::version, Versions::compare).reversed()
            .thenComparing(info -> !info.topLevel())
            .thenComparing(info -> info.path().toString());

    private static final class Scan {
        private final ILaunchContext context;
        private final IDiscoveryPipeline pipeline;
        private final Path rawModsDir;
        private final Path modsDir;

        private final Set<String> restartNeeded = new LinkedHashSet<>();
        private final Set<String> moveFailed = new LinkedHashSet<>();

        Scan(ILaunchContext context, IDiscoveryPipeline pipeline) {
            this.context = context;
            this.pipeline = pipeline;
            this.rawModsDir = FMLPaths.MODSDIR.get();
            this.modsDir = rawModsDir.toAbsolutePath().normalize();
        }

        private void report(String message) {
            LOGGER.warn(message);
            pipeline.addIssue(ModLoadingIssue.warning(Messages.PATTERN, message));
        }

        void run() {
            if (!Files.isDirectory(modsDir)) {
                return;
            }

            List<JarInfo> topLevel = inspectAll(listTopLevelJars(), true);
            List<JarInfo> nested = inspectAll(listNestedJars(), false);

            Set<String> brokenJars = new LinkedHashSet<>();
            for (JarInfo info : concat(topLevel, nested)) {
                if (info.hasUnexpandedPlaceholders()) {
                    brokenJars.add(info.fileName());
                    LOGGER.warn("Ignoring {}: its neoforge.mods.toml contains unexpanded placeholders ({}); the jar was built incorrectly.",
                            info.path(), info.problem());
                    if (info.topLevel()) {
                        markLocated(info.path());
                    }
                }
            }

            Map<Path, JarInfo> winnerOfLoser = resolveDuplicates(topLevel, nested);

            List<JarInfo> survivors = nested.stream()
                    .filter(JarInfo::readable)
                    .filter(info -> !winnerOfLoser.containsKey(info.path()))
                    .toList();

            Set<Path> postponed = new HashSet<>();
            Set<String> unavailable = new HashSet<>();

            for (JarInfo info : survivors) {
                if (info.providesServices()) {
                    postponed.add(info.path());
                    unavailable.addAll(info.modIds());
                    relocateServiceJar(info, topLevel, winnerOfLoser);
                }
            }

            Set<String> topLevelIds = new HashSet<>();
            for (JarInfo info : topLevel) {
                if (info.readable() && !winnerOfLoser.containsKey(info.path())) {
                    topLevelIds.addAll(info.modIds());
                }
            }
            postponeDependents(survivors, postponed, unavailable, topLevelIds);

            for (JarInfo loser : topLevel) {
                JarInfo winner = winnerOfLoser.get(loser.path());
                if (winner != null && (winner.topLevel() || !postponed.contains(winner.path()))) {
                    markLocated(loser.path());
                }
            }

            for (JarInfo info : survivors) {
                if (!postponed.contains(info.path())) {
                    register(info);
                }
            }

            if (!brokenJars.isEmpty()) {
                report(Messages.brokenJars(brokenJars));
            }
            if (!restartNeeded.isEmpty()) {
                report(Messages.restartRequired(restartNeeded));
            }
            if (!moveFailed.isEmpty()) {
                report(Messages.moveFailed(moveFailed));
            }
        }

        private List<Path> listTopLevelJars() {
            try (Stream<Path> files = Files.list(rawModsDir)) {
                return files.filter(Scan::isJar).filter(Files::isRegularFile).sorted().toList();
            } catch (IOException | RuntimeException e) {
                LOGGER.warn("Could not list {}: {}", rawModsDir, e.toString());
                return List.of();
            }
        }

        private List<Path> listNestedJars() {
            List<Path> found = new ArrayList<>();
            try {
                Files.walkFileTree(modsDir, EnumSet.noneOf(FileVisitOption.class), MAX_DEPTH, new SimpleFileVisitor<>() {
                    @Override
                    public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                        boolean hidden = !dir.equals(modsDir) && dir.getFileName().toString().startsWith(".");
                        return hidden ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                        boolean hidden = file.getFileName().toString().startsWith(".");
                        if (attrs.isRegularFile() && !hidden && !modsDir.equals(file.getParent()) && isJar(file)) {
                            found.add(file.toAbsolutePath().normalize());
                        }
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFileFailed(Path file, IOException exc) {
                        LOGGER.debug("Skipping unreadable path {}: {}", file, exc.toString());
                        return FileVisitResult.CONTINUE;
                    }
                });
            } catch (IOException | RuntimeException e) {
                LOGGER.warn("Error while scanning {} for nested mods: {}", modsDir, e.toString());
            }
            found.sort(Comparator.comparing(Path::toString));
            return found;
        }

        private static List<JarInfo> concat(List<JarInfo> a, List<JarInfo> b) {
            List<JarInfo> all = new ArrayList<>(a);
            all.addAll(b);
            return all;
        }

        private static boolean isJar(Path path) {
            return path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar");
        }

        private static List<JarInfo> inspectAll(List<Path> jars, boolean topLevel) {
            List<JarInfo> infos = new ArrayList<>(jars.size());
            for (Path jar : jars) {
                JarInfo info = JarInfo.inspect(jar, topLevel);
                if (info.readable()) {
                    LOGGER.debug("Inspected {}: mods={}, version={}, requires={}, services={}",
                            info.fileName(), info.modIds(), info.version(), info.requiredDeps(), info.providesServices());
                } else if (!topLevel) {
                    LOGGER.warn("Ignoring unreadable nested jar {}: {}", jar, info.problem());
                }
                infos.add(info);
            }
            return infos;
        }

        private Map<Path, JarInfo> resolveDuplicates(List<JarInfo> topLevel, List<JarInfo> nested) {
            List<JarInfo> candidates = new ArrayList<>();
            for (JarInfo info : topLevel) {
                if (info.readable() && !info.modIds().isEmpty()) {
                    candidates.add(info);
                }
            }
            for (JarInfo info : nested) {
                if (info.readable() && !info.modIds().isEmpty()) {
                    candidates.add(info);
                }
            }

            int[] parent = new int[candidates.size()];
            for (int i = 0; i < parent.length; i++) {
                parent[i] = i;
            }
            Map<String, Integer> firstOwner = new HashMap<>();
            for (int i = 0; i < candidates.size(); i++) {
                for (String id : candidates.get(i).modIds()) {
                    Integer owner = firstOwner.putIfAbsent(id, i);
                    if (owner != null) {
                        parent[find(parent, i)] = find(parent, owner);
                    }
                }
            }
            Map<Integer, List<JarInfo>> groups = new LinkedHashMap<>();
            for (int i = 0; i < candidates.size(); i++) {
                groups.computeIfAbsent(find(parent, i), k -> new ArrayList<>()).add(candidates.get(i));
            }

            Map<Path, JarInfo> winnerOfLoser = new HashMap<>();
            for (List<JarInfo> group : groups.values()) {
                if (group.size() < 2) {
                    continue;
                }
                List<JarInfo> sorted = new ArrayList<>(group);
                sorted.sort(PREFERENCE);
                JarInfo winner = sorted.get(0);
                for (JarInfo loser : sorted.subList(1, sorted.size())) {
                    winnerOfLoser.put(loser.path(), winner);
                    LOGGER.warn("Mod {} is present more than once. Using {} (version {}) and ignoring {} (version {}).",
                            winner.modIds().get(0), winner.path(), winner.version(), loser.path(), loser.version());
                }
            }
            return winnerOfLoser;
        }

        private static int find(int[] parent, int i) {
            while (parent[i] != i) {
                parent[i] = parent[parent[i]];
                i = parent[i];
            }
            return i;
        }

        private void relocateServiceJar(JarInfo info, List<JarInfo> topLevel, Map<Path, JarInfo> winnerOfLoser) {
            String name = info.fileName();

            List<Path[]> parked = new ArrayList<>();
            for (JarInfo loser : topLevel) {
                JarInfo winner = winnerOfLoser.get(loser.path());
                if (winner != null && winner.path().equals(info.path()) && loser.providesServices()) {
                    Path target = park(loser);
                    if (target == null) {
                        for (Path[] move : parked) {
                            movePath(move[1], move[0]);
                        }
                        moveFailed.add(name);
                        return;
                    }
                    parked.add(new Path[] {loser.path(), target});
                }
            }

            Path target = uniqueTarget(rawModsDir, name);
            if (movePath(info.path(), target)) {
                markLocated(target);
                restartNeeded.add(name);
                LOGGER.warn("{} provides loader services, so it was moved from {} to the top-level mods folder. "
                        + "RESTART the game for it to take effect.", name, info.path().getParent());
            } else {
                for (Path[] move : parked) {
                    movePath(move[1], move[0]);
                }
                moveFailed.add(name);
                LOGGER.error("Could not move {} to the top-level mods folder. Please move it manually.", info.path());
            }
        }

        private Path park(JarInfo loser) {
            try {
                Path dir = modsDir.resolve(QUARANTINE_DIR);
                Files.createDirectories(dir);
                Path target = uniqueTarget(dir, loser.fileName());
                if (movePath(loser.path(), target)) {
                    LOGGER.warn("Moved the older copy {} to {} so that only the newest version stays active.",
                            loser.path(), target);
                    return target;
                }
            } catch (IOException | RuntimeException e) {
                LOGGER.error("Could not park older copy {}", loser.path(), e);
            }
            return null;
        }

        private static Path uniqueTarget(Path dir, String fileName) {
            Path target = dir.resolve(fileName);
            if (!Files.exists(target)) {
                return target;
            }
            String base = fileName.substring(0, fileName.length() - ".jar".length());
            for (int i = 1; i < 1000; i++) {
                target = dir.resolve(base + "-" + i + ".jar");
                if (!Files.exists(target)) {
                    return target;
                }
            }
            return dir.resolve(base + "-" + System.nanoTime() + ".jar");
        }

        private static boolean movePath(Path from, Path to) {
            try {
                try {
                    Files.move(from, to, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(from, to);
                }
                return true;
            } catch (IOException | RuntimeException e) {
                LOGGER.debug("Move {} -> {} failed", from, to, e);
                return false;
            }
        }

        private void postponeDependents(List<JarInfo> survivors, Set<Path> postponed, Set<String> unavailable,
                Set<String> topLevelIds) {
            boolean changed;
            do {
                changed = false;
                Set<String> available = new HashSet<>(topLevelIds);
                for (JarInfo info : survivors) {
                    if (!postponed.contains(info.path())) {
                        available.addAll(info.modIds());
                    }
                }
                for (JarInfo info : survivors) {
                    if (postponed.contains(info.path())) {
                        continue;
                    }
                    String missing = info.requiredDeps().stream()
                            .filter(dep -> unavailable.contains(dep) && !available.contains(dep))
                            .findFirst().orElse(null);
                    if (missing != null) {
                        postponed.add(info.path());
                        unavailable.addAll(info.modIds());
                        restartNeeded.add(info.fileName());
                        changed = true;
                        LOGGER.warn("{} requires '{}', which only becomes available after a restart. Postponing it until then.",
                                info.fileName(), missing);
                    }
                }
            } while (changed);
        }

        private void register(JarInfo info) {
            IncompatibleFileReporting reporting = info.hasModMetadata()
                    ? IncompatibleFileReporting.WARN_ALWAYS
                    : IncompatibleFileReporting.WARN_ON_KNOWN_INCOMPATIBILITY;
            try {
                boolean added = pipeline.addPath(info.path(), ModFileDiscoveryAttributes.DEFAULT, reporting).isPresent();
                if (added) {
                    LOGGER.info("Registered nested mod candidate: {}", info.path());
                }
            } catch (Exception e) {
                LOGGER.error("Failed to load nested jar {}", info.path(), e);
            }
        }

        private void markLocated(Path path) {
            context.addLocated(path);
            context.addLocated(rawModsDir.resolve(path.getFileName().toString()));
            context.addLocated(modsDir.resolve(path.getFileName().toString()));
        }
    }
}
