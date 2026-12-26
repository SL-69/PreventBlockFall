package ru.SL_69.Util;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.ChatColor;
import ru.SL_69.PreventBlockFall;

import java.io.File;
import java.io.IOException;
import java.util.*;

public class configLoad {
    private final PreventBlockFall plugin;

    // {старый ключ (корень), новый путь} — перенос
    private static final String[][] MIGRATIONS = {
            {"Lite",            "settings.Lite"},
            {"Count",           "settings.Count"},
            {"DelayForFall",    "settings.NextFallTime"},
            {"AutoFall",        "settings.AutoFall"},
            {"CB_highlight",    "settings.BlocksHighlight"},
            {"BlocksHighlight", "settings.BlocksHighlight"},
            {"NextBlock",       "settings.NextBlock"},
            {"BlockWaiting",    "settings.BlockWaiting"},
            {"OrigOnDisable",   "settings.OrigOnDisable"},
            {"Glow",            "settings.Glow"},
            {"GlowColor",       "settings.GlowColor"},
            {"CheckUpdates",    "settings.CheckUpdates"},
            {"prefix",          "lang.Prefix"},
            {"config_reloaded", "lang.ConfigReloaded"},
            {"not_permission",  "lang.NoPerm"},
            {"Debug",  "debug"},
    };

    // Whitelist: всё, что не в этом списке, будет удалено
    private static final Set<String> ALLOWED_PATHS = new HashSet<>(Arrays.asList(
            "settings",
            "settings.Lite",
            "settings.Count",
            "settings.NextFallTime",
            "settings.AutoFall",
            "settings.BlocksHighlight",
            "settings.NextBlock",
            "settings.BlockWaiting",
            "settings.OrigOnDisable",
            "settings.Glow",
            "settings.GlowColor",
            "settings.CheckUpdates",
            "lang",
            "lang.Prefix",
            "lang.ConfigReloaded",
            "lang.NoPerm",
            "debug",
            "version"
    ));

    private static final Map<String, Object> DEFAULTS_SETTINGS = new LinkedHashMap<>();
    static {
        DEFAULTS_SETTINGS.put("Lite", true);
        DEFAULTS_SETTINGS.put("Count", 25);
        DEFAULTS_SETTINGS.put("NextFallTime", 5L);
        DEFAULTS_SETTINGS.put("AutoFall", true);
        DEFAULTS_SETTINGS.put("BlocksHighlight", false);
        DEFAULTS_SETTINGS.put("NextBlock", "GOLD_BLOCK");
        DEFAULTS_SETTINGS.put("BlockWaiting", "IRON_BLOCK");
        DEFAULTS_SETTINGS.put("OrigOnDisable", "original");
        DEFAULTS_SETTINGS.put("Glow", false);
        DEFAULTS_SETTINGS.put("GlowColor", "WHITE");
        DEFAULTS_SETTINGS.put("CheckUpdates", true);
    }

    private static final Map<String, Object> DEFAULTS_LANG = new LinkedHashMap<>();
    static {
        DEFAULTS_LANG.put("Prefix", "&8&l-=[&f&lPreventBlockFall&8&l]=-");
        DEFAULTS_LANG.put("ConfigReloaded", "&aConfig successfully reloaded!");
        DEFAULTS_LANG.put("NoPerm", "&cNo permission!");
    }

    public configLoad(PreventBlockFall plugin) {
        this.plugin = plugin;
    }

    public void checkConfig() {
        File configFile = new File(plugin.getDataFolder(), "config.yml");

        // Если файла нет — сохраняем дефолтный из jar
        if (!configFile.exists()) {
            plugin.saveResource("config.yml", false);
        }
        plugin.config = YamlConfiguration.loadConfiguration(configFile);
        plugin.prefix = plugin.config.getString(
                "lang.Prefix", "&8&l-=[&f&lPreventBlockFall&8&l]=-");

        // debug читаем В НАЧАЛЕ — чтобы логи миграции работали
        plugin.debug = plugin.config.getBoolean("debug",
                plugin.config.getBoolean("Debug", false));

        // Header (комментарии в начале файла — сохраняются Bukkit'ом)
        plugin.config.options().header(
                  " - Lite: A simplified version of the plugin. If a block falls into a cobweb = drops. \n" +
                        " Suitable for versions below 1.13.\n" +
                        " - Count: max number of falling entities per chunk\n" +
                        " - NextFallTime: time (ticks) before next blocks fall (after previous blocks drop items)\n" +
                        " - AutoFall: If true, then automatically makes blocks fall that are not in the range (count*)\n" +
                        " when previous blocks disappear.\n" +
                        " - BlocksHighlight: if true all waiting blocks to fall transform to another blocks for indicate\n" +
                        " actions will be. Recommended for low versions because fall blocks is invisible in air\n" +
                        " - NextBlock: next falling block transform into another\n" +
                        " - BlockWaiting: waiting block transform into another\n" +
                        " - OrigOnDisable: waiting blocks become this while the plugin is disabled.\n" +
                        " Allowed values: \"original\" - source block or \"bedrock\" only\n" +
                        " - Glow:  falling blocks will be glowing\n" +
                        " - GlowColor: glowing color outline of a falling block (WHITE, RED, BLUE, etc.)\n" +
                        " - CheckUpdates: check automatically plugin updates?\n" +
                        " Don't delete version! If u delete this - future updates edit config incorrectly"
        );

        // ПЕРЕНОС: старые ключи → новые пути
        migrateLegacyKeys();

        // Гарантируем секции
        if (!plugin.config.isConfigurationSection("settings")) {
            plugin.config.createSection("settings");
        }
        if (!plugin.config.isConfigurationSection("lang")) {
            plugin.config.createSection("lang");
        }
        plugin.sectionSettings = plugin.config.getConfigurationSection("settings");
        plugin.sectionLang = plugin.config.getConfigurationSection("lang");

        // Досоздаём недостающие ключи дефолтами
        fillDefaults(plugin.sectionSettings, DEFAULTS_SETTINGS);
        String origOnDisable = plugin.sectionSettings.getString("OrigOnDisable", "original");
        if (origOnDisable == null || origOnDisable.trim().isEmpty()
                || origOnDisable.trim().equalsIgnoreCase("original")) {
            plugin.sectionSettings.set("OrigOnDisable", "original");
        } else if (origOnDisable.trim().equalsIgnoreCase("BEDROCK")) {
            plugin.sectionSettings.set("OrigOnDisable", "BEDROCK");
        } else {
            plugin.getLogger().warning(" settings.OrigOnDisable accepts only "
                    + "'original' or 'BEDROCK'; using 'original'.");
            plugin.sectionSettings.set("OrigOnDisable", "original");
        }
        fillDefaults(plugin.sectionLang, DEFAULTS_LANG);
        int configuredCount = plugin.sectionSettings.getInt("Count", 25);
        if (configuredCount < 1) {
            plugin.getLogger().warning(plugin.prefix + " settings.Count must be at least 1; using 1");
            plugin.sectionSettings.set("Count", 1);
        }
        if (!plugin.config.isSet("debug")) {
            plugin.config.set("debug", false);
        }

        // УДАЛЕНИЕ: всё, чего нет в whitelist — убираем
        removeUnknownKeys();

        // version
        String currentVersion = plugin.getDescription().getVersion();
        String cfgVersion = plugin.config.getString("version");
        if (!Objects.equals(cfgVersion, currentVersion)) {
            plugin.pluginUpdated = true;
            plugin.config.set("version", currentVersion);
            plugin.log(plugin.text.colorizeText(plugin.prefix + " &aVersion updated to " + currentVersion));
            plugin.log(plugin.text.colorizeText("&7- - - - - - -"));
        } else {
            plugin.pluginUpdated = false;
        }

        // Сохраняем
        try {
            plugin.config.save(configFile);
        } catch (IOException e) {
            plugin.getLogger().severe(plugin.prefix + " Failed to save config.yml: " + e.getMessage());
        }

        // Перечитываем
        try {
            plugin.config.load(configFile);
        } catch (IOException | InvalidConfigurationException e) {
            plugin.getLogger().severe(plugin.prefix + " Failed to reload config.yml: " + e.getMessage());
            return;
        }

        // Применяем к полям
        plugin.sectionSettings = plugin.config.getConfigurationSection("settings");
        plugin.sectionLang = plugin.config.getConfigurationSection("lang");

        if (plugin.sectionSettings == null || plugin.sectionLang == null) {
            plugin.getLogger().severe(plugin.prefix + " Config is broken! Sections 'settings' or 'lang' are missing.");
            return;
        }

        plugin.Lite            = plugin.sectionSettings.getBoolean("Lite", true);
        plugin.count           = plugin.sectionSettings.getInt("Count", 25);
        plugin.NextFallTime    = plugin.sectionSettings.getLong("NextFallTime", 5L);
        plugin.AutoFall        = plugin.sectionSettings.getBoolean("AutoFall", true);
        plugin.BlocksHighlight = plugin.sectionSettings.getBoolean("BlocksHighlight", false);
        plugin.NextBlock       = plugin.sectionSettings.getString("NextBlock", "GOLD_BLOCK");
        plugin.BlockWaiting    = plugin.sectionSettings.getString("BlockWaiting", "IRON_BLOCK");
        plugin.OrigOnDisable   = plugin.sectionSettings.getString("OrigOnDisable", "original");
        plugin.Glow            = plugin.sectionSettings.getBoolean("Glow", false);
        plugin.GlowColor       = loadGlowColor(plugin.sectionSettings.getString("GlowColor", "WHITE"));
        plugin.checkUpd        = plugin.sectionSettings.getBoolean("CheckUpdates", true);

        plugin.prefix          = plugin.sectionLang.getString("Prefix", "&8&l-=[&f&lPreventBlockFall&8&l]=-");
        plugin.cfgReloaded     = plugin.sectionLang.getString("ConfigReloaded", "&aConfig successfully reloaded!");
        plugin.noPerm          = plugin.sectionLang.getString("NoPerm", "&cNo permission!");

        plugin.debug           = plugin.config.getBoolean("debug", false);

        if (plugin.debug) {
            plugin.log(plugin.text.colorizeText(
                    "\n&e-=&lDEBUG ENABLED&e=-\n" +
                            "&e&lLite: &e" + plugin.Lite + "\n" +
                            "&e&lCount: &e" + plugin.count + "\n" +
                            "&e&lNextFallTime: &e" + plugin.NextFallTime + " ticks\n" +
                            "&e&lAutoFall: &e" + plugin.AutoFall + "\n" +
                            "&e&lBlocksHighlight: &e" + plugin.BlocksHighlight + "\n" +
                            "&e&lNextBlock: &e" + plugin.NextBlock + "\n" +
                            "&e&lBlockWaiting: &e" + plugin.BlockWaiting + "\n" +
                            "&e&lOrigOnDisable: &e" + plugin.OrigOnDisable + "\n" +
                            "&e&lGlow: &e" + plugin.Glow + "\n" +
                            "&e&lGlowColor: &e" + plugin.GlowColor + "\n" +
                            "&e&lCheckUpd: &e" + plugin.checkUpd + "\n" +
                            "&e&lVersion: &e" + plugin.config.getString("version")));
        }
    }

    private ChatColor loadGlowColor(String name) {
        try {
            ChatColor color = ChatColor.valueOf(name.toUpperCase(Locale.ROOT));
            if (!color.isColor()) throw new IllegalArgumentException("GlowColor must be a color");
            return color;
        } catch (IllegalArgumentException | NullPointerException e) {
            plugin.getLogger().warning("Invalid settings.GlowColor '" + name + "', using WHITE");
            return ChatColor.WHITE;
        }
    }

    /**
     * ПЕРЕНОС: старые плоские ключи → новые пути (settings.*, lang.*).
     * Идемпотентно: после первого запуска старые ключи исчезают.
     */
    private void migrateLegacyKeys() {
        for (String[] m : MIGRATIONS) {
            String oldKey = m[0];
            String newPath = m[1];

            if (!plugin.config.isSet(oldKey)) continue;

            Object value = plugin.config.get(oldKey);
            if (!plugin.config.isSet(newPath)) {
                plugin.config.set(newPath, value);
                    plugin.log(plugin.text.colorizeText(plugin.prefix + " &bMigrated: " + oldKey + " → " + newPath));
            }
            plugin.config.set(oldKey, null);
        }
    }

    /**
     * Заполняет секцию дефолтами, если ключа нет.
     */
    private void fillDefaults(ConfigurationSection section, Map<String, Object> defaults) {
        if (section == null) return;
        for (Map.Entry<String, Object> e : defaults.entrySet()) {
            if (!section.isSet(e.getKey())) {
                section.set(e.getKey(), e.getValue());
                plugin.getLogger().warning(plugin.prefix + " Key is null. Default added: " + section.getName() + "." + e.getKey());
            }
        }
    }

    /**
     * УДАЛЕНИЕ: убирает все ключи, которых нет в ALLOWED_PATHS.
     * Комментарии (#) не трогаются
     * Сортировка по глубине (сначала вложенные) — чтобы удаление работало корректно.
     */
    private void removeUnknownKeys() {
        List<String> allKeys = new ArrayList<>(plugin.config.getKeys(true));

        // Сортируем по глубине: сначала самые вложенные
        allKeys.sort((a, b) ->
                Integer.compare(b.split("\\.").length, a.split("\\.").length));

        List<String> removed = new ArrayList<>();

        for (String key : allKeys) {
            if (ALLOWED_PATHS.contains(key)) continue;       // разрешён
            if (isParentOfAllowed(key)) continue;            // родитель разрешённого (не удаляем, вдруг пригодится)

            plugin.config.set(key, null);
            removed.add(key);
        }

        if (!removed.isEmpty()) {
            plugin.getLogger().severe(plugin.prefix + " Removed unknown keys: " + removed);
        }
    }

    /**
     * Проверяет, является ли ключ родителем какого-то разрешённого пути.
     * Например, "settings" — родитель "settings.Count", поэтому его нельзя удалять.
     * Защита от опечаток в ALLOWED_PATHS (если забудешь явно указать секцию).
     */
    private boolean isParentOfAllowed(String key) {
        String prefix = key + ".";
        for (String allowed : ALLOWED_PATHS) {
            if (allowed.startsWith(prefix)) return true;
        }
        return false;
    }
}