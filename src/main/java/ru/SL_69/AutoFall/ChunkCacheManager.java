package ru.SL_69.AutoFall;

import org.bukkit.*;
import org.bukkit.entity.FallingBlock;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import com.destroystokyo.paper.event.entity.EntityRemoveFromWorldEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import ru.SL_69.PreventBlockFall;
import ru.SL_69.Util.BukkitCompat;
import ru.SL_69.Scheduler.FallScheduler;

import java.sql.SQLException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public class ChunkCacheManager implements Listener {

    private final PreventBlockFall plugin;
    private final BlockStateManager stateManager;
    private final Map<String, UUID> loadingChunks = new ConcurrentHashMap<>();
    private final Map<UUID, Location> pendingInFlight = new ConcurrentHashMap<>();
    private final Set<String> pendingPistonMoves = ConcurrentHashMap.newKeySet();
    private final Set<UUID> unloadingInFlight = ConcurrentHashMap.newKeySet();
    private final LoadMaterials loadMaterials;
    private final FallScheduler fallScheduler;
    private final BlockDatabase blockDatabase;
    private volatile boolean active = true;

    /** Обработчик чанков, связанный с BlockStateManager */
    public ChunkCacheManager(PreventBlockFall plugin, BlockStateManager stateManager, LoadMaterials loadMaterials, FallScheduler fallScheduler, BlockDatabase blockDatabase) {
        this.plugin = plugin;
        this.stateManager = stateManager;
        this.loadMaterials = loadMaterials;
        this.fallScheduler = fallScheduler;
        this.blockDatabase = blockDatabase;
    }

    /** Загружает сохранённое состояние блоков в память при загрузке чанка */
    @EventHandler
    public void onChunkLoad(ChunkLoadEvent event) {
        onChunkVisible(event.getChunk());
    }

    public void onChunkVisible(Chunk chunk) {
        if (!active) return;
        registerPendingInFlight(chunk);
        ensureChunkCache(chunk);
    }

    /** Удаляет из памяти записи чанка перед его выгрузкой */
    @EventHandler
    public void onChunkUnload(ChunkUnloadEvent event) {
        if (!active) return;
        Chunk chunk = event.getChunk();
        World world = chunk.getWorld();
        int cx = chunk.getX();
        int cz = chunk.getZ();

        for (org.bukkit.entity.Entity entity : chunk.getEntities()) {
            Location originalLocation = stateManager.releasedFallingBlockIds.get(entity.getUniqueId());
            if (entity instanceof FallingBlock && originalLocation != null) {
                UUID entityId = entity.getUniqueId();
                pendingInFlight.put(entityId, originalLocation);
                unloadingInFlight.add(entityId);
                Bukkit.getScheduler().runTaskLater(plugin, () -> unloadingInFlight.remove(entityId), 2L);
            }
        }

        //  Чистим глобальные карты ПО КООРДИНАТАМ
        removeChunkLocations(stateManager.blockMap, world, cx, cz);
        removeChunkLocations(stateManager.WaitblockMap, world, cx, cz);
        removeChunkLocations(stateManager.originalBlockData, world, cx, cz);

        // Чистим allEntitiesInRadius по координатам (та же проблема с Chunk-ключом)
        Iterator<Map.Entry<Chunk, Set<FallingBlock>>> it3 = stateManager.allEntitiesInRadius.entrySet().iterator();
        while (it3.hasNext()) {
            Map.Entry<Chunk, Set<FallingBlock>> e = it3.next();
            Chunk c = e.getKey();
            if (c != null && c.getWorld() == world
                    && c.getX() == cx && c.getZ() == cz) {
                it3.remove();
            }
        }

        // И per-chunk карты — по-старому
        stateManager.WaitCBBlock.remove(chunk);
        stateManager.cbBlock.remove(chunk);

        String key = world.getName() + ":" + cx + ":" + cz;
        loadedChunks.remove(key);
        loadingChunks.remove(key);
        plugin.removePreviousEntityCount(chunk);

    }

    @EventHandler
    public void onTrackedFallingBlockRemoved(EntityRemoveFromWorldEvent event) {
        if (!(event.getEntity() instanceof FallingBlock)) return;
        UUID entityId = event.getEntity().getUniqueId();
        if (unloadingInFlight.contains(entityId)) return;

        Location originalLocation = stateManager.releasedFallingBlockIds.remove(entityId);
        if (originalLocation == null) originalLocation = pendingInFlight.remove(entityId);
        if (originalLocation != null) blockDatabase.removeBlock(originalLocation);
    }

    /** Удаляет из глобальной карты координаты, принадлежащие выгружаемому чанку. */
    private <T> void removeChunkLocations(Map<Location, T> locations,
                                          World world,
                                          int chunkX,
                                          int chunkZ) {
        locations.keySet().removeIf(location -> location.getWorld() == world
                && (location.getBlockX() >> 4) == chunkX
                && (location.getBlockZ() >> 4) == chunkZ);
    }

    private final Set<String> loadedChunks = ConcurrentHashMap.newKeySet();

    /** Возвращает стабильный ключ загруженного чанка или null, если он недоступен */
    public String chunkKey(Chunk chunk) {
        if (chunk != null && chunk.isLoaded()) {
            return chunk.getWorld().getName() + ":" + chunk.getX() + ":" + chunk.getZ();
        }
        return null;
    }

    /** Проверяет, завершена ли загрузка записей состояния для указанного чанка. */
    public boolean isChunkCacheReady(Chunk chunk) {
        String key = chunkKey(chunk);
        return key != null && loadedChunks.contains(key);
    }

    public void reservePistonMove(Location location) {
        pendingPistonMoves.add(blockKey(location));
    }

    public void completePistonMove(Location location) {
        pendingPistonMoves.remove(blockKey(location));
    }

    /** Загружает сохранённые активные, ожидающие и падающие блоки в кэш чанка */
    public void ensureChunkCache(Chunk chunk) {
        if (!active || chunk == null || !chunk.isLoaded()) return;
        final String key = chunkKey(chunk);
        if (key == null || loadedChunks.contains(key)) return;

        final World world = chunk.getWorld();
        final String worldName = world.getName();
        final int chunkX = chunk.getX();
        final int chunkZ = chunk.getZ();
        final UUID loadToken = UUID.randomUUID();
        if (loadingChunks.putIfAbsent(key, loadToken) != null) return;

        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            final List<BlockDatabase.SavedBlock> saved;
            try {
                saved = blockDatabase.loadChunkBlocks(worldName, chunkX, chunkZ);
            } catch (SQLException e) {
                plugin.getLogger().severe("Не удалось загрузить блоки чанка " + key + ": " + e.getMessage());
                loadingChunks.remove(key, loadToken);
                if (active && plugin.isEnabled()) {
                    Bukkit.getScheduler().runTaskLater(plugin, () -> ensureChunkCache(chunk), 100L);
                }
                return;
            }

            if (!active || !plugin.isEnabled()) {
                loadingChunks.remove(key, loadToken);
                return;
            }

            Bukkit.getScheduler().runTask(plugin, () -> {
                if (!active || !chunk.isLoaded() || !loadToken.equals(loadingChunks.get(key))) {
                    loadingChunks.remove(key, loadToken);
                    return;
                }

                int limit = plugin.getLimit();
                Map<Material, int[]> restoredCounts = new LinkedHashMap<>();
                int staleCount = 0;
                int staleNotRemovedCount = 0;
                int inFlightCount = 0;
                int skippedCount = 0;

                try {
                    for (BlockDatabase.SavedBlock b : saved) {
                        Location loc = b.getLocation(world);
                        if (pendingPistonMoves.contains(blockKey(loc))) {
                            skippedCount++;
                            continue;
                        }

                        if (b.getState() == BlockDatabase.BlockState.IN_FLIGHT) {
                            InFlightRestoreResult result = restoreInFlightBlock(b, loc);
                            if (result == InFlightRestoreResult.RESTORED
                                    || result == InFlightRestoreResult.PENDING) {
                                inFlightCount++;
                            } else if (result == InFlightRestoreResult.STALE_REMOVED) {
                                staleCount++;
                            } else {
                                staleNotRemovedCount++;
                            }
                            continue;
                        }

                        if (stateManager.blockMap.containsKey(loc)
                                || stateManager.WaitblockMap.containsKey(loc)) {
                            skippedCount++;
                            continue;
                        }
                        if (isSavedBlockStale(b, loc)) {
                            if (blockDatabase.removeBlock(loc)) staleCount++;
                            else staleNotRemovedCount++;
                            continue;
                        }

                        boolean restoredActive = false;
                        if (b.getState() == BlockDatabase.BlockState.ACTIVE) {
                            int activeInChunk = stateManager.getActiveCountInChunk(chunk);
                            boolean hasWaiting = stateManager.hasWaitingInChunk(chunk);
                            if (activeInChunk < limit && !hasWaiting) {
                                stateManager.blockMap.put(loc, b.getMaterial());
                                if (b.getBlockData() != null) {
                                    stateManager.originalBlockData.put(loc, b.getBlockData());
                                }
                                stateManager.cbBlock.computeIfAbsent(chunk,
                                        k -> new LinkedHashMap<>()).put(loc, b.getMaterial());
                                loc.getBlock().setType(
                                        plugin.BlocksHighlight ? loadMaterials.nextBlockMaterial : b.getMaterial());
                                if (!plugin.BlocksHighlight) {
                                    BukkitCompat.applyBlockData(loc.getBlock(), b.getBlockData(), false, plugin);
                                }
                                fallScheduler.scheduleActiveRelease(loc, chunk);
                                blockDatabase.saveBlock(loc, b.getMaterial(), b.getBlockData(),
                                        BlockDatabase.BlockState.ACTIVE,
                                        plugin.BlocksHighlight ? loadMaterials.nextBlockMaterial : b.getMaterial());
                                countRestoredBlock(restoredCounts, b.getMaterial(), true);
                                restoredActive = true;
                            }
                        }
                        if (!restoredActive) {
                            WaitMaps(chunk, b, loc);
                            blockDatabase.saveBlock(loc, b.getMaterial(), b.getBlockData(),
                                    BlockDatabase.BlockState.WAITING,
                                    plugin.BlocksHighlight
                                            ? loadMaterials.blockWaitingMaterial : b.getMaterial());
                            countRestoredBlock(restoredCounts, b.getMaterial(), false);
                        }
                    }

                    logChunkRestoreSummary(key, saved.size(), restoredCounts,
                            staleCount, staleNotRemovedCount, inFlightCount, skippedCount);
                    loadedChunks.add(key);
                } finally {
                    loadingChunks.remove(key, loadToken);
                }
            });
        });
    }

    /** Отключает обработчик и делает незавершённые ответы БД устаревшими. */
    public void shutdown() {
        active = false;
        loadingChunks.clear();
        pendingInFlight.clear();
        pendingPistonMoves.clear();
    }

    /** Добавляет восстановленный ожидающий блок в кэши и восстанавливает его тип в мире */
    private void WaitMaps(Chunk chunk, BlockDatabase.SavedBlock b, Location loc) {
        stateManager.WaitblockMap.put(loc, b.getMaterial());
        stateManager.WaitCBBlock.computeIfAbsent(chunk,
                k -> new LinkedHashMap<>()).put(loc, b.getMaterial());
        if (b.getBlockData() != null) {
            stateManager.originalBlockData.put(loc, b.getBlockData());
        }
        loc.getBlock().setType(
                plugin.BlocksHighlight ? loadMaterials.blockWaitingMaterial : b.getMaterial());
        if (!plugin.BlocksHighlight) {
            BukkitCompat.applyBlockData(loc.getBlock(), b.getBlockData(), false, plugin);
        }
    }

    /** Проверяет, что в сохранённой точке ещё находится исходный блок или его маркер. */
    private boolean isSavedBlockStale(BlockDatabase.SavedBlock savedBlock, Location location) {
        Material current = location.getBlock().getType();
        return current != savedBlock.getMaterial()
                && current != loadMaterials.nextBlockMaterial
                && current != loadMaterials.blockWaitingMaterial
                && current != loadMaterials.origOnDisableMaterial
                && current != savedBlock.getMarkerMaterial();
    }

    private String blockKey(Location location) {
        return location.getWorld().getUID() + ":" + location.getBlockX() + ":"
                + location.getBlockY() + ":" + location.getBlockZ();
    }

    private void countRestoredBlock(Map<Material, int[]> counts, Material material, boolean active) {
        int[] stateCounts = counts.computeIfAbsent(material, ignored -> new int[2]);
        stateCounts[active ? 0 : 1]++;
    }

    private void logChunkRestoreSummary(String chunkKey, int readCount,
                                        Map<Material, int[]> restoredCounts,
                                        int staleCount, int staleNotRemovedCount,
                                        int inFlightCount, int skippedCount) {
        if (!plugin.debug || readCount == 0) return;

        int restoredTotal = 0;
        StringJoiner materials = new StringJoiner(", ");
        for (Map.Entry<Material, int[]> entry : restoredCounts.entrySet()) {
            int active = entry.getValue()[0];
            int waiting = entry.getValue()[1];
            restoredTotal += active + waiting;
            materials.add(entry.getKey() + "=" + (active + waiting)
                    + "(ACTIVE=" + active + ",WAITING=" + waiting + ")");
        }

        plugin.getLogger().info("[Debug] DB chunk " + chunkKey
                + ": read=" + readCount
                + ", restored=" + restoredTotal + (restoredTotal == 0 ? "" : " [" + materials + "]")
                + ", stale removed=" + staleCount
                + ", stale not removed=" + staleNotRemovedCount
                + ", in-flight=" + inFlightCount
                + ", already tracked=" + skippedCount);
    }

    /** Восстанавливает падающую сущность только если для этой точки ещё нет такой сущности. */
    private enum InFlightRestoreResult {
        RESTORED, PENDING, STALE_REMOVED, STALE_NOT_REMOVED
    }

    private InFlightRestoreResult restoreInFlightBlock(BlockDatabase.SavedBlock savedBlock, Location loc) {
        UUID entityId = savedBlock.getEntityId();
        if (entityId != null) {
            org.bukkit.entity.Entity entity = BukkitCompat.getEntity(entityId);
            if (entity instanceof FallingBlock && entity.isValid()) {
                registerReleasedEntity((FallingBlock) entity, loc);
                return InFlightRestoreResult.RESTORED;
            } else if (pendingInFlight.containsKey(entityId)) {
                return InFlightRestoreResult.PENDING;
            } else {
                pendingInFlight.putIfAbsent(entityId, loc.clone());
                return InFlightRestoreResult.PENDING;
            }
        }

        if (hasReleasedEntityAt(loc)) return InFlightRestoreResult.RESTORED;

        World world = loc.getWorld();
        if (world == null) return InFlightRestoreResult.PENDING;

        Material current = loc.getBlock().getType();
        if (current != Material.AIR) {
            return blockDatabase.removeBlock(loc)
                    ? InFlightRestoreResult.STALE_REMOVED
                    : InFlightRestoreResult.STALE_NOT_REMOVED;
        }

        FallingBlock fallingBlock = BukkitCompat.spawnFallingBlock(
                world, loc.clone().add(0.5, 0, 0.5), savedBlock.getMaterial(),
                savedBlock.getBlockData());
        if (fallingBlock.isDead()) return InFlightRestoreResult.PENDING;

        fallingBlock.setDropItem(false);
        registerReleasedEntity(fallingBlock, loc);
        return InFlightRestoreResult.RESTORED;
    }

    /** Привязывает уже загруженную падающую сущность к сохранённой исходной позиции. */
    private void registerReleasedEntity(FallingBlock fallingBlock, Location originalLocation) {
        plugin.applyGlow(fallingBlock);
        UUID entityId = fallingBlock.getUniqueId();
        stateManager.releasedFallingBlockIds.put(entityId, originalLocation.clone());
        Chunk entityChunk = fallingBlock.getLocation().getChunk();
        stateManager.allEntitiesInRadius.computeIfAbsent(entityChunk, k -> new HashSet<>()).add(fallingBlock);
        pendingInFlight.remove(entityId);
    }

    /** Находит сущности, для которых позиция восстановления была загружена ранее. */
    private void registerPendingInFlight(Chunk chunk) {
        if (pendingInFlight.isEmpty()) return;
        for (org.bukkit.entity.Entity entity : chunk.getEntities()) {
            if (!(entity instanceof FallingBlock)) continue;
            Location originalLocation = pendingInFlight.remove(entity.getUniqueId());
            if (originalLocation != null) {
                registerReleasedEntity((FallingBlock) entity, originalLocation);
            }
        }
    }

    /** Проверяет, отслеживается ли уже падающая сущность, выпущенная из этой позиции. */
    private boolean hasReleasedEntityAt(Location loc) {
        for (Location trackedLocation : stateManager.releasedFallingBlockIds.values()) {
            if (trackedLocation.getWorld() == loc.getWorld()
                    && trackedLocation.getBlockX() == loc.getBlockX()
                    && trackedLocation.getBlockY() == loc.getBlockY()
                    && trackedLocation.getBlockZ() == loc.getBlockZ()) {
                return true;
            }
        }
        return false;
    }
}
