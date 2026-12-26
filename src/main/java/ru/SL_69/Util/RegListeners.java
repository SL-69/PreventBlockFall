package ru.SL_69.Util;

import org.bukkit.Bukkit;
import org.bukkit.entity.Entity;
import org.bukkit.event.HandlerList;
import org.bukkit.plugin.Plugin;
import ru.SL_69.AutoFall.BlockDatabase;
import ru.SL_69.AutoFall.BlockStateManager;
import ru.SL_69.AutoFall.ChunkCacheManager;
import ru.SL_69.AutoFall.IndicatorDisable;
import ru.SL_69.AutoFall.LoadMaterials;
import ru.SL_69.Events.*;
import ru.SL_69.PreventBlockFall;
import ru.SL_69.Scheduler.FallScheduler;
import ru.SL_69.Scheduler.PeriodicTasks;

import java.sql.SQLException;

public class RegListeners {

    private final PreventBlockFall plugin;
    private final LoadMaterials loadMaterials;
    private BlockStateManager stateManager;
    private BlockDatabase blockDatabase;
    private ChunkCacheManager chunkCacheManager;
    private GlowEntity glowEntity;

    public RegListeners(PreventBlockFall plugin, LoadMaterials loadMaterials) {
        this.plugin = plugin;
        this.loadMaterials = loadMaterials;
    }

    /** Регистрирует/перерегистрирует обработчики и задачи для включённых функций */
    public void reg() {
        stopListeners();

        if (blockDatabase == null) {
            blockDatabase = new BlockDatabase(plugin);
        }
        try {
            blockDatabase.connect();
        } catch (SQLException | ClassNotFoundException e) {
            plugin.getLogger().severe("Не удалось подключиться к базе данных: " + e.getMessage());
            blockDatabase.disconnect();
            blockDatabase = null;
            if (plugin.AutoFall) {
                plugin.AutoFall = false;
            }
        }

        if (stateManager == null) {
            stateManager = new BlockStateManager(plugin, loadMaterials, blockDatabase);
        } else {
            stateManager.setBlockDatabase(blockDatabase);
        }

        if (!plugin.AutoFall && stateManager != null
                && (blockDatabase != null
                || !stateManager.blockMap.isEmpty()
                || !stateManager.WaitblockMap.isEmpty())) {
            IndicatorDisable indicatorDisable = new IndicatorDisable(plugin, stateManager, loadMaterials);
            if (indicatorDisable.restoreMarkersForAutoFallDisabled()) {
                if (blockDatabase != null) {
                    blockDatabase.disconnect();
                    blockDatabase = null;
                }
            } else {
                plugin.getLogger().warning("AutoFall was disabled, but some saved chunks could not be restored; "
                        + "the database connection remains open for recovery.");
            }
        }

        if (stateManager != null) {
            stateManager.setBlockDatabase(blockDatabase);
            if (plugin.AutoFall) {
                stateManager.refreshTrackedMarkers();
            }
        }

        if (plugin.Glow) {
            glowEntity = new GlowEntity(plugin);
            Bukkit.getPluginManager().registerEvents(glowEntity, plugin);
        }

        if (plugin.AutoFall) {
            FallScheduler fallScheduler = new FallScheduler(plugin, stateManager, loadMaterials, blockDatabase);
            chunkCacheManager = new ChunkCacheManager(
                    plugin, stateManager, loadMaterials, fallScheduler, blockDatabase);
            PeriodicTasks periodicTasks = new PeriodicTasks(
                    plugin, stateManager, fallScheduler, loadMaterials, chunkCacheManager, blockDatabase);

            Bukkit.getPluginManager().registerEvents(
                    new PistoneMove(plugin, stateManager, fallScheduler, loadMaterials, blockDatabase, chunkCacheManager),
                    plugin);
            Bukkit.getPluginManager().registerEvents(new EntityExplode(plugin, stateManager), plugin);
            Bukkit.getPluginManager().registerEvents(new Another(stateManager), plugin);
            Bukkit.getPluginManager().registerEvents(chunkCacheManager, plugin);
            Bukkit.getPluginManager().registerEvents(new BlockBreak(stateManager, loadMaterials), plugin);
            Bukkit.getPluginManager().registerEvents(new FixFall(plugin, stateManager, loadMaterials, fallScheduler, blockDatabase), plugin);
            Bukkit.getPluginManager().registerEvents(new EntityRemove(plugin, fallScheduler), plugin);
            periodicTasks.startPeriodicTasks();
        }

        if (plugin.Lite) {
            Bukkit.getPluginManager().registerEvents(new Lite(plugin, stateManager, loadMaterials, blockDatabase), plugin);
        }
    }

    public void stopListeners() {
        if (stateManager != null) {
            stateManager.persistPendingPistonMoves();
        }
        if (glowEntity != null) {
            glowEntity.shutdown();
            glowEntity = null;
        }
        if (chunkCacheManager != null) {
            chunkCacheManager.shutdown();
            chunkCacheManager = null;
        }
        Bukkit.getScheduler().cancelTasks(plugin);
        HandlerList.unregisterAll((Plugin) plugin);
    }

    /** Возвращает общий менеджер состояния блоков. */
    public BlockStateManager getStateManager() {
        return stateManager;
    }

    public void applyGlow(Entity entity) {
        if (glowEntity != null) glowEntity.apply(entity);
    }

    /** Закрывает соединение с базой данных при выключении плагина. */
    public void shutdown() {
        stopListeners();
        if (blockDatabase != null) {
            blockDatabase.disconnect();
            blockDatabase = null;
        }
    }
}
