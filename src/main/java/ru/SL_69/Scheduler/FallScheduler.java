package ru.SL_69.Scheduler;

import org.bukkit.*;
import org.bukkit.entity.FallingBlock;
import ru.SL_69.Commands.mainCommand;
import ru.SL_69.PreventBlockFall;
import ru.SL_69.AutoFall.BlockDatabase;
import ru.SL_69.AutoFall.BlockStateManager;
import ru.SL_69.AutoFall.LoadMaterials;
import ru.SL_69.Util.BukkitCompat;

import java.util.*;

import static org.bukkit.Material.AIR;

public class FallScheduler {

    private final PreventBlockFall plugin;
    private final BlockStateManager stateManager;
    private final LoadMaterials loadMaterials;
    private final BlockDatabase blockDatabase;
    private final Set<Location> scheduledReleases = new HashSet<>();

    /** Создаёт планировщик падения активных блоков и продвижения очереди. */
    public FallScheduler(PreventBlockFall plugin, BlockStateManager stateManager, LoadMaterials loadMaterials, BlockDatabase blockDatabase) {
        this.plugin = plugin;
        this.stateManager = stateManager;
        this.loadMaterials = loadMaterials;
        this.blockDatabase = blockDatabase;
    }

    /** Планирует выпуск активного блока после заданной задержки. */
    public void scheduleActiveRelease(Location loc, Chunk chunk) {
        Location releaseLocation = loc.clone();
        if (!scheduledReleases.add(releaseLocation)) return;

        long ticks = plugin.NextFallTime <= 0 ? 100L : plugin.NextFallTime; // 100 тиков = 5 сек
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            scheduledReleases.remove(releaseLocation);
            releaseActiveBlock(releaseLocation, chunk);
        }, ticks);
    }

    /** Удаляет невалидные сущности и продвигает ожидающие блоки */
    public void updateEntities() {
        Iterator<Map.Entry<Chunk, Set<FallingBlock>>> it = stateManager.allEntitiesInRadius.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Chunk, Set<FallingBlock>> entry = it.next();
            Chunk chunk = entry.getKey();
            Set<FallingBlock> entities = entry.getValue();

            if (chunk != null && entities != null && chunk.isLoaded()) {
                int before = entities.size();
                entities.removeIf(fb -> !fb.isValid() || fb.isOnGround());
                int after = entities.size();

                if (entities.isEmpty()) {
                    it.remove();
                    plugin.removePreviousEntityCount(chunk);
                    if (before > 0) promoteFromChunk(chunk);  //  кто-то ушёл — проверяем слоты
                    continue;
                }

                if (before != after) {
                    promoteFromChunk(chunk);                   //  частичное приземление
                }

                if (plugin.debug) {
                    Integer prev = plugin.getPreviousEntityCount(chunk);
                    if (prev == null || prev != after) {
                        plugin.getLogger().info("[Debug] Chunk " + chunk.getX() + "," + chunk.getZ()
                                + ": " + after + " falling entities");
                        plugin.setPreviousEntityCount(chunk, after);
                    }
                }
            }
        }
    }

    /** Выпускает активный блок или переводит его в очередь при заполненном чанке */
    private void releaseActiveBlock(Location loc, Chunk chunk) {
        if (chunk == null || !plugin.AutoFall) return;
        if (!chunk.isLoaded()) return;

        Material original = stateManager.blockMap.get(loc);
        if (original == null) return;
        String originalData = stateManager.originalBlockData.get(loc);

        int limit = plugin.getLimit();
        Set<FallingBlock> falling = stateManager.allEntitiesInRadius.get(chunk);
        int inFlight = 0;
        if (falling != null) {
            for (FallingBlock fb : falling) {
                if (fb.isValid() && !fb.isOnGround()) inFlight++;
            }
        }

        //  1. Лимит исчерпан — переводим в WAITING (не DEFERRED!)
        if (inFlight >= limit) {
            //  Вместо DEFERRED — переводим ACTIVE → WAITING
            stateManager.blockMap.remove(loc);
            Map<Location, Material> activeMap = stateManager.cbBlock.get(chunk);
            if (activeMap != null) {
                activeMap.remove(loc);
                if (activeMap.isEmpty()) stateManager.cbBlock.remove(chunk);
            }

            stateManager.WaitblockMap.put(loc, original);
            stateManager.WaitCBBlock.computeIfAbsent(chunk, k -> new LinkedHashMap<>()).put(loc, original);

            // Визуал: GOLD → IRON
                if (chunk.isLoaded()) {
                    Material marker = plugin.BlocksHighlight
                            ? loadMaterials.blockWaitingMaterial : original;
                    loc.getBlock().setType(marker, false);
                    blockDatabase.updateState(loc, BlockDatabase.BlockState.WAITING, marker);
                }
            return;
        }

        //  2. Проверяем, что блок ещё наш маркер (не AIR после /set или взрыва)
        Material current = loc.getBlock().getType();
        boolean isKnownMarker = current == loadMaterials.nextBlockMaterial
                || current == loadMaterials.blockWaitingMaterial;
        boolean isOriginalWithoutHighlight = !plugin.BlocksHighlight && current == original;
        if (!isKnownMarker && !isOriginalWithoutHighlight) {
            // Блок уже не наш — чистим кэши и БД, выходим
            blockMapClear(loc, chunk);
            return;
        }

        //  3. Спавним FallingBlock — ДО удаления из кэша и БД
        World world = loc.getWorld();
        if (world == null || !world.isChunkLoaded(loc.getBlockX() >> 4, loc.getBlockZ() >> 4)) {
            // Чанк выгрузился (race) — перепланируем
            scheduleActiveRelease(loc, chunk);
            return;
        }

        loc.getBlock().setType(AIR, true);
        FallingBlock fb = BukkitCompat.spawnFallingBlock(
                world, loc.clone().add(0.5, 0, 0.5), original, originalData);

        if (fb.isDead()) {
            // Не смогли создать сущность — ВОЗВРАЩАЕМ
            loc.getBlock().setType(
                    plugin.BlocksHighlight ? loadMaterials.nextBlockMaterial : original, false);
            Material marker = plugin.BlocksHighlight
                    ? loadMaterials.nextBlockMaterial : original;
            blockDatabase.saveBlock(loc, original, originalData,
                    BlockDatabase.BlockState.ACTIVE, marker);
            return;
        }

        plugin.applyGlow(fb);
        blockDatabase.saveInFlightBlock(loc, original, originalData, fb.getUniqueId());
        removeActiveFromCache(loc, chunk);
        stateManager.originalBlockData.remove(loc);

        stateManager.releasedFallingBlockIds.put(fb.getUniqueId(), loc.clone());
        stateManager.allEntitiesInRadius.computeIfAbsent(chunk, k -> new HashSet<>()).add(fb);
    }

    /** Удаляет невалидный активный блок из кэшей и базы данных */
    private void blockMapClear(Location loc, Chunk chunk) {
        removeActiveFromCache(loc, chunk);
        stateManager.originalBlockData.remove(loc);
        Bukkit.getScheduler().runTask(plugin, () -> blockDatabase.removeBlock(loc));
    }

    /** Удаляет активный блок из карт в памяти, не меняя запись в БД. */
    private void removeActiveFromCache(Location loc, Chunk chunk) {
        stateManager.blockMap.remove(loc);
        Map<Location, Material> activeMap = stateManager.cbBlock.get(chunk);
        if (activeMap != null) {
            activeMap.remove(loc);
            if (activeMap.isEmpty()) stateManager.cbBlock.remove(chunk);
        }
    }

    /** Переводит один ожидающий блок в активное состояние и планирует его падение */
    public boolean promoteWaitingToActive(Chunk chunk) {
        if (chunk != null && chunk.isLoaded() && plugin.AutoFall) {
            Map<Location, Material> wait = stateManager.WaitCBBlock.get(chunk);
            if (wait == null || wait.isEmpty()) {
                stateManager.WaitCBBlock.remove(chunk);
                return false;
            }

            Iterator<Map.Entry<Location, Material>> it = wait.entrySet().iterator();
            if (!it.hasNext()) {
                stateManager.WaitCBBlock.remove(chunk);
                return false;
            }

            Map.Entry<Location, Material> entry = it.next();
            Location wloc = entry.getKey();
            Material wmat = entry.getValue();
            it.remove();
            if (wait.isEmpty()) stateManager.WaitCBBlock.remove(chunk);

            stateManager.WaitblockMap.remove(wloc);
            stateManager.blockMap.put(wloc, wmat);
            stateManager.cbBlock.computeIfAbsent(chunk, k -> new LinkedHashMap<>()).put(wloc, wmat);

                if (chunk.isLoaded()) {
                    Material marker = plugin.BlocksHighlight ? loadMaterials.nextBlockMaterial : wmat;
                    wloc.getBlock().setType(marker);
                    blockDatabase.updateState(wloc, BlockDatabase.BlockState.ACTIVE, marker);
                    if (!plugin.BlocksHighlight) {
                        BukkitCompat.applyBlockData(
                                wloc.getBlock(), stateManager.originalBlockData.get(wloc), false, plugin);
                    }
                    scheduleActiveRelease(wloc, chunk);
                }
        }
            return true;
    }

    /** Продвигает ожидающие блоки в пределах свободной ёмкости чанка */
    public void promoteFromChunk(Chunk chunk) {
        if (chunk != null && chunk.isLoaded() && plugin.AutoFall) {

            Map<Location, Material> waiting = stateManager.WaitCBBlock.get(chunk);
            if (waiting == null || waiting.isEmpty()) return;

            int limit = plugin.getLimit();
            int activeInChunk = stateManager.getActiveCountInChunk(chunk);

            int inFlight = mainCommand.fallEntityChunk(chunk, stateManager);

            int room = limit - (activeInChunk + inFlight);
            if (room <= 0) return;

            for (int i = 0; i < room; i++) {
                if (!promoteWaitingToActive(chunk)) break;
            }
        }
    }
}
