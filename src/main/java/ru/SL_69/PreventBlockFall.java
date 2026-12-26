package ru.SL_69;

import org.bstats.bukkit.Metrics;
import org.bukkit.*;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.event.*;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.Bukkit;
import ru.SL_69.AutoFall.*;
import ru.SL_69.Commands.MainTC;
import ru.SL_69.Commands.mainCommand;
import ru.SL_69.Util.*;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public final class PreventBlockFall extends JavaPlugin implements Listener {

    public final ColorizeText text = new ColorizeText();

    /** Отправляет соо. в консоль */
    public void log(String str) {
        Bukkit.getConsoleSender().sendMessage(text.removeConsoleBold(str));
    }

    public YamlConfiguration config;
    public ConfigurationSection sectionSettings, sectionLang;
    public boolean pluginUpdated = false, debug, checkUpd, Glow, BlocksHighlight, AutoFall, Lite;
    public ChatColor GlowColor = ChatColor.WHITE;
    public long NextFallTime;
    public int count;
    public String prefix, cfgReloaded, noPerm, BlockWaiting, NextBlock, OrigOnDisable;

    private BlockStateManager stateManager;
    private IndicatorDisable indicatorDisable;
    private RegListeners regListeners;

    public void applyGlow(Entity entity) {
        if (regListeners != null) regListeners.applyGlow(entity);
    }

    @Override
    public void onEnable() {
        //Загрузка конфига
        configLoad plug = new configLoad(this);
        plug.checkConfig();
        LoadMaterials loadMaterials = new LoadMaterials(this);
        loadMaterials.loadMaterials();
        regListeners = new RegListeners(this, loadMaterials);
        regListeners.reg();
        stateManager = regListeners.getStateManager();
        indicatorDisable = new IndicatorDisable(this, stateManager, loadMaterials);

        //bstats
        new Metrics(this, 23315);

        //проверка обновлений
        if (checkUpd) {
            new updater(this, 116900).getVersion(version -> {
                if (this.getDescription().getVersion().equalsIgnoreCase(version)) {
                    log(text.colorizeText(prefix + " &aYou are using the latest version of the plugin"));
                } else {
                    log(text.colorizeText(prefix + " &eThere is a new update available (" + version + "). \n" +
                    "&ehttps://www.spigotmc.org/resources/preventblockfall.116900/"));
                }
            });
        }

        //Подгрузка конфгиа и команды
        configLoad cLoad = new configLoad(this);
        Objects.requireNonNull(getCommand("PreventBlockFall")).setTabCompleter(new MainTC(this));
        Objects.requireNonNull(getCommand("PreventBlockFall")).setExecutor(new mainCommand(this, cLoad, stateManager, loadMaterials, regListeners));

        //Сообщения о включении
        log(text.colorizeText("\n&7                             ∶ⁱ       &8┆    &f|ⁱ\n" +
                "    &8&l-=[&f&lPreventBlockFall&8&l]=-   &f☐        &8▫    ⁱ᛬\n" +
                "       &a&lPlugin is enabled&f        ∶ⁱ         □\n" +
                "       &7&lDeveloped by &8" + String.join(", ", this.getDescription().getAuthors()) + "       &7□\n" +
                "       &7&lDiscord:&8 https://discord.gg/Jky3zSuSH5\n" +
                "&7       - - - - - - - - - - - - - - - - - - - -\n" +
                " "));

    }

    /** Per-chunk счётчик сущностей для дебага **/
    private final Map<Chunk, Integer> prevEntityCounts = new ConcurrentHashMap<>();

    /** Возвращает число падающих сущностей, сохранённое для чанка. */
    public Integer getPreviousEntityCount(Chunk chunk) {
        return prevEntityCounts.get(chunk);
    }

    /** Сохраняет число падающих сущностей для чанка. */
    public void setPreviousEntityCount(Chunk chunk, int count) {
        prevEntityCounts.put(chunk, count);
    }

    /** Удаляет сохранённое число падающих сущностей для чанка. */
    public void removePreviousEntityCount(Chunk chunk) {
        prevEntityCounts.remove(chunk);
    }

     /** Получение count из кфг **/
    public int getLimit() {
        if (sectionSettings == null) return 1;
        return Math.max(1, sectionSettings.getInt("Count", 25));
    }

    @Override
    public void onDisable() {
        if (indicatorDisable != null) {
            indicatorDisable.finishPendingPistonMoves();
        }

        if (regListeners != null) {
            regListeners.stopListeners();
        } else {
            Bukkit.getScheduler().cancelTasks(this);
        }

        //OrigOnDisable. Возвращаем блок
        if (stateManager != null && indicatorDisable != null) {
            if (AutoFall) {
                indicatorDisable.restoreMarkersOnDisable();
            } else {
                indicatorDisable.restoreMarkersForAutoFallDisabled();
            }
        }

        if (regListeners != null) {
            regListeners.shutdown();
        }
        log(text.colorizeText("&8&l-=[&f&lPreventBlockFall&8&l]=-> &cplugin shutting down"));
    }
}

// |Добавлено:|
// - Автоматическое падение всех блоков (очереди падающих блоков) и бд (sqlite) для них
// - Индикация ожидающих падения блоков посредством их замены
// - Независимые лимиты на каждый чанк
// - Замена ожидающих блоков если плагин будет выключен
// (на оригинал или бедрок). При включении плагина блоки возвращаются
// - Более простой режим работы - lite, дроп блока при
// соприкосновении с паутиной
//
// |Изменено в этой версии:|
// - Логика конфига
// - Логика команд
// - Много мелких изменений