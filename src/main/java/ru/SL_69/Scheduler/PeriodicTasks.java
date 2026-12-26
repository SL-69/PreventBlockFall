package ru.SL_69.Scheduler;

import org.bukkit.*;
import ru.SL_69.AutoFall.BlockDatabase;
import ru.SL_69.PreventBlockFall;
import ru.SL_69.AutoFall.BlockStateManager;
import ru.SL_69.AutoFall.ChunkCacheManager;
import ru.SL_69.AutoFall.LoadMaterials;
import ru.SL_69.Util.BukkitCompat;

import java.util.*;

public class PeriodicTasks {

    private final PreventBlockFall plugin;
    private final BlockStateManager stateManager;
    private final FallScheduler fallScheduler;
    private final LoadMaterials loadMaterials;
    private final ChunkCacheManager chunkCacheManager;
    private final BlockDatabase blockDatabase;
    private int serverViewDistance;
    private int viewDistanceRefreshTicks;

    /** Создаёт набор периодических задач для AutoFall */
    public PeriodicTasks(PreventBlockFall plugin, BlockStateManager stateManager, FallScheduler fallScheduler, LoadMaterials loadMaterials, ChunkCacheManager chunkCacheManager, BlockDatabase blockDatabase) {
        this.plugin = plugin;
        this.stateManager = stateManager;
        this.fallScheduler = fallScheduler;
        this.loadMaterials = loadMaterials;
        this.chunkCacheManager = chunkCacheManager;
        this.blockDatabase = blockDatabase;
        this.serverViewDistance = BukkitCompat.getServerViewDistance(plugin);
    }

    /** Страховка: каждые 20 тиков переотправляет scheduleActiveRelease для ACTIVE-блоков */
    private void retryActiveReleases() {
        if (!plugin.AutoFall) return;
        if (stateManager.blockMap.isEmpty()) return;

        for (Map.Entry<Chunk, Map<Location, Material>> entry : stateManager.cbBlock.entrySet()) {
            Chunk chunk = entry.getKey();
            if (chunk != null && chunk.isLoaded()) {
                for (Location loc : entry.getValue().keySet()) {
                    fallScheduler.scheduleActiveRelease(loc, chunk);
                }
            }
        }
    }

    /** Повторяет попытку продвижения ожидающих блоков в загруженных чанках, если те зависли */
    private void retryWaitPromotion() {
        if (!plugin.AutoFall) return;
        if (stateManager.WaitCBBlock.isEmpty()) return;

        Set<Chunk> chunks = new HashSet<>(stateManager.WaitCBBlock.keySet());
        for (Chunk chunk : chunks) {
            if (chunk != null && chunk.isLoaded()) {
                fallScheduler.promoteFromChunk(chunk);
            }
        }
    }

    /** Обновляет учёт падающих сущностей и очередей чанков */
    private void tickPromotion() {
        fallScheduler.updateEntities();
    }

    private void ensureVisibleChunkCaches() {
        if (viewDistanceRefreshTicks-- <= 0) {
            serverViewDistance = BukkitCompat.getServerViewDistance(plugin);
            viewDistanceRefreshTicks = 5;
        }
        for (Chunk chunk : BukkitCompat.getLoadedChunksInViewDistance(serverViewDistance)) {
            chunkCacheManager.onChunkVisible(chunk);
        }
    }

    /** Удаляет записи блоков, чей материал в мире больше не соответствует сохранённому */
    private void checkBrokenBlocks() {
        if (plugin.sectionSettings == null) return;

        checkBrokenBlockMap("ACTIVE", stateManager.blockMap, stateManager.cbBlock);
        checkBrokenBlockMap("WAITING", stateManager.WaitblockMap, stateManager.WaitCBBlock);
    }

    /** Удаляет устаревшие записи одной категории блоков из глобального и чанкового кэшей */
    private void checkBrokenBlockMap(String state,
                                     Map<Location, Material> trackedBlocks,
                                     Map<Chunk, Map<Location, Material>> blocksByChunk) {
        Iterator<Map.Entry<Location, Material>> it = trackedBlocks.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Location, Material> e = it.next();
            Location loc = e.getKey();
            Material original = e.getValue();

            World w = loc.getWorld();
            if (w == null || !w.isChunkLoaded(loc.getBlockX() >> 4, loc.getBlockZ() >> 4)) continue;

            Material current = loc.getBlock().getType();
            boolean isTrackedMaterial = current == loadMaterials.nextBlockMaterial
                    || current == loadMaterials.blockWaitingMaterial
                    || current == original;
            if (!isTrackedMaterial) {
                it.remove();
                Chunk chunk = w.getChunkAt(loc.getBlockX() >> 4, loc.getBlockZ() >> 4);
                Map<Location, Material> chunkBlocks = blocksByChunk.get(chunk);
                if (chunkBlocks != null) {
                    chunkBlocks.remove(loc);
                    if (chunkBlocks.isEmpty()) blocksByChunk.remove(chunk);
                }
                stateManager.originalBlockData.remove(loc);
                blockDatabase.removeBlock(loc);
                if (plugin.debug) {
                    plugin.getLogger().info("[Debug] REMOVED (broken/replaced): "
                            + state + " " + stateManager.formatLoc(loc));
                }
            }
        }
    }

    public void startPeriodicTasks() {
        // Раз в секунду сверяет зарегистрированные блоки с блоками в мире и удаляет устаревшие записи
        Bukkit.getScheduler().runTaskTimer(plugin,
                this::checkBrokenBlocks,
                20L, 20L);

        // Каждые 10 тиков обновляет список падающих сущностей и продвигает очередь блоков
        Bukkit.getScheduler().runTaskTimer(plugin,
                this::tickPromotion,
                10L, 10L);

        // Перепроверяет только видимые загруженные чанки; остальные восстановятся при входе в их область.
        Bukkit.getScheduler().runTaskTimer(plugin,
                this::ensureVisibleChunkCaches,
                20L, 20L);

        // Повторно планирует выпуск активных блоков на случай пропущенного или сорванного запуска
        Bukkit.getScheduler().runTaskTimer(plugin,
                this::retryActiveReleases,
                20L, 20L);

        // Периодически проверяет, можно ли перевести ожидающие блоки в активное состояние
        Bukkit.getScheduler().runTaskTimer(plugin,
                this::retryWaitPromotion,
                20L, 20L);

    }
}
