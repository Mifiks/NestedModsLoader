package com.mythicaldev.nml;

import java.io.IOException;
import java.io.InputStream;
import java.lang.module.ModuleDescriptor;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

record JarInfo(
        Path path,
        boolean topLevel,
        List<String> modIds,
        String version,
        Set<String> requiredDeps,
        boolean providesServices,
        boolean hasModMetadata,
        String problem) {

    static final Set<String> SERVICE_LAYER_SERVICES = Set.of(
            "cpw.mods.modlauncher.api.ITransformationService",
            "net.neoforged.neoforgespi.locating.IModFileCandidateLocator",
            "net.neoforged.neoforgespi.locating.IModFileReader",
            "net.neoforged.neoforgespi.locating.IDependencyLocator",
            "net.neoforged.neoforgespi.earlywindow.GraphicsBootstrapper",
            "net.neoforged.neoforgespi.earlywindow.ImmediateWindowProvider");

    static final Set<String> PLATFORM_IDS = Set.of("minecraft", "neoforge", "forge");

    private static final String SERVICES_PREFIX = "META-INF/services/";
    private static final String MODS_TOML = "META-INF/neoforge.mods.toml";
    private static final int MAX_METADATA_BYTES = 4 * 1024 * 1024;

    static final String UNEXPANDED_PLACEHOLDERS = "unexpanded ${...} placeholders in neoforge.mods.toml";

    boolean readable() {
        return problem == null;
    }

    boolean hasUnexpandedPlaceholders() {
        return UNEXPANDED_PLACEHOLDERS.equals(problem);
    }

    String fileName() {
        return path.getFileName().toString();
    }

    static JarInfo inspect(Path jar, boolean topLevel) {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            boolean services = false;
            boolean hasModuleInfo = false;
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (name.startsWith(SERVICES_PREFIX) && SERVICE_LAYER_SERVICES.contains(name.substring(SERVICES_PREFIX.length()))) {
                    services = true;
                } else if (name.equals("module-info.class")) {
                    hasModuleInfo = true;
                }
            }
            if (!services && hasModuleInfo) {
                services = moduleProvidesServiceLayerService(zip);
            }

            String manifestVersion = null;
            boolean fmlModType = false;
            ZipEntry manifestEntry = zip.getEntry("META-INF/MANIFEST.MF");
            if (manifestEntry != null) {
                try (InputStream in = zip.getInputStream(manifestEntry)) {
                    Attributes attributes = new Manifest(in).getMainAttributes();
                    manifestVersion = attributes.getValue(Attributes.Name.IMPLEMENTATION_VERSION);
                    fmlModType = attributes.getValue("FMLModType") != null;
                } catch (IOException | RuntimeException e) {
                }
            }

            List<String> ids = new ArrayList<>();
            String version = null;
            Set<String> required = new LinkedHashSet<>();
            ZipEntry tomlEntry = zip.getEntry(MODS_TOML);
            if (tomlEntry != null) {
                String text;
                try (InputStream in = zip.getInputStream(tomlEntry)) {
                    text = new String(in.readNBytes(MAX_METADATA_BYTES), StandardCharsets.UTF_8);
                }
                ModsToml toml = ModsToml.parse(text);
                boolean raw = toml.mods().stream().anyMatch(m -> m.modId().contains("${"))
                        || toml.dependencies().stream().anyMatch(d -> d.modId().contains("${") || String.valueOf(d.owner()).contains("${"));
                if (raw) {
                    return new JarInfo(jar, topLevel, List.of(), "0.0NONE", Set.of(), services, true, UNEXPANDED_PLACEHOLDERS);
                }
                for (ModsToml.Mod mod : toml.mods()) {
                    if (!PLATFORM_IDS.contains(mod.modId()) && !ids.contains(mod.modId())) {
                        ids.add(mod.modId());
                    }
                }
                if (!toml.mods().isEmpty()) {
                    version = toml.mods().get(0).version();
                }
                for (ModsToml.Dependency dep : toml.dependencies()) {
                    if (dep.required() && !PLATFORM_IDS.contains(dep.modId()) && !ids.contains(dep.modId())) {
                        required.add(dep.modId());
                    }
                }
            }
            version = resolveVersion(version, manifestVersion);
            return new JarInfo(jar, topLevel, List.copyOf(ids), version, Collections.unmodifiableSet(required),
                    services, tomlEntry != null || fmlModType, null);
        } catch (IOException | RuntimeException e) {
            return new JarInfo(jar, topLevel, List.of(), "0.0NONE", Set.of(), false, false, String.valueOf(e));
        }
    }

    private static String resolveVersion(String tomlVersion, String manifestVersion) {
        String fallback = manifestVersion != null ? manifestVersion : "0.0NONE";
        if (tomlVersion == null || tomlVersion.isBlank()) {
            return fallback;
        }
        return tomlVersion.strip().replace("${file.jarVersion}", fallback);
    }

    private static boolean moduleProvidesServiceLayerService(ZipFile zip) {
        ZipEntry entry = zip.getEntry("module-info.class");
        if (entry == null) {
            return false;
        }
        try (InputStream in = zip.getInputStream(entry)) {
            return ModuleDescriptor.read(in).provides().stream()
                    .anyMatch(p -> SERVICE_LAYER_SERVICES.contains(p.service()));
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }
}