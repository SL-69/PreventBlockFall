package ru.SL_69.AutoFall;

import org.bukkit.Material;
import ru.SL_69.PreventBlockFall;
import ru.SL_69.Util.BukkitCompat;

public class LoadMaterials {

    private final PreventBlockFall plugin;
    public LoadMaterials(PreventBlockFall plugin) {
        this.plugin = plugin;
    }

    public Material nextBlockMaterial;
    public Material blockWaitingMaterial;
    public Material origOnDisableMaterial;

    /** Подгрузка материалов для BlockHighlight  **/
    public void loadMaterials() {
        if (plugin.sectionSettings == null) return;
        try {
            nextBlockMaterial = requireMaterial(plugin.sectionSettings.getString("NextBlock"));
        } catch (IllegalArgumentException | NullPointerException e) {
            plugin.getLogger().severe("Invalid 'NextBlock' in config, using GOLD_BLOCK");
            nextBlockMaterial = Material.GOLD_BLOCK;
        }
        try {
            blockWaitingMaterial = requireMaterial(plugin.sectionSettings.getString("BlockWaiting"));
        } catch (IllegalArgumentException | NullPointerException e) {
            plugin.getLogger().severe("Invalid 'BlockWaiting' in config, using IRON_BLOCK");
            blockWaitingMaterial = Material.IRON_BLOCK;
        }
        String origStr = plugin.sectionSettings.getString("OrigOnDisable", "original");
        if (origStr == null || origStr.trim().isEmpty() || origStr.trim().equalsIgnoreCase("original")) {
            plugin.OrigOnDisable = "original";
            origOnDisableMaterial = null;
        } else if (origStr.trim().equalsIgnoreCase("BEDROCK")) {
            plugin.OrigOnDisable = "BEDROCK";
            origOnDisableMaterial = Material.BEDROCK;
        } else {
            plugin.getLogger().warning("Invalid 'OrigOnDisable' in config (" + origStr
                    + "); only 'original' or 'BEDROCK' are supported. Using 'original'.");
            plugin.sectionSettings.set("OrigOnDisable", "original");
            plugin.OrigOnDisable = "original";
            origOnDisableMaterial = null;
        }

    }

    private Material requireMaterial(String name) {
        Material material = BukkitCompat.matchMaterial(name);
        if (material == null) throw new IllegalArgumentException("Unknown material: " + name);
        return material;
    }
}
