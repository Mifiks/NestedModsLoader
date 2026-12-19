package com.mythicaldev.nml;

import com.mojang.logging.LogUtils;
import net.neoforged.fml.common.Mod;
import org.slf4j.Logger;

// evil™
// 👋 hi someone who read this code!
/** most of the magic happens {@link RecursiveModLocator}, {@link ModsToml} aaand {@link JarInfo} :3 */

@Mod(NestedModsLoader.MODID)
public class NestedModsLoader {
    public static final String MODID = "nestedmodsloader";
    private static final Logger LOGGER = LogUtils.getLogger();

    public NestedModsLoader() {}
}
