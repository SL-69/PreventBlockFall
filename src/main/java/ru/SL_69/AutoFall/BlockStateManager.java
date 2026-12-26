package ru.SL_69.AutoFall;

import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.FallingBlock;
import ru.SL_69.PreventBlockFall;
import ru.SL_69.Util.BukkitCompat;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public class BlockStateManager {

    private final PreventBlockFall plugin;
    private final LoadMaterials loadMaterials;
    private BlockDatabase blockDatabase;

    /** Менеджер состояния блоков в памяти. */
    public BlockStateManager(PreventBlockFall plugin, LoadMaterials loadMaterials, BlockDatabase blockDatabase) {
        this.plugin = plugin;
        this.loadMaterials = loadMaterials;
        this.blockDatabase = blockDatabase;
    }

    /** Обновляет используемое подключение к базе данных после перезагрузки настроек. */
    public void setBlockDatabase(BlockDatabase blockDatabase) {
        this.blockDatabase = blockDatabase;
    }

    public BlockDatabase getBlockDatabase() {
        return blockDatabase;
    }

    /** Persists in-memory block states before shutdown cancels queued save tasks. */
    public void persistTrackedBlocks() {
        if (blockDatabase == null) return;

        for (Map.Entry<Location, Material> entry : blockMap.entrySet()) {
            Material marker = getMarkerMaterial(entry.getValue(), BlockDatabase.BlockState.ACTIVE);
            blockDatabase.saveBlock(entry.getKey(), entry.getValue(),
                    originalBlockData.get(entry.getKey()), BlockDatabase.BlockState.ACTIVE, marker);
        }
        for (Map.Entry<Location, Material> entry : WaitblockMap.entrySet()) {
            Material marker = getMarkerMaterial(entry.getValue(), BlockDatabase.BlockState.WAITING);
            blockDatabase.saveBlock(entry.getKey(), entry.getValue(),
                    originalBlockData.get(entry.getKey()), BlockDatabase.BlockState.WAITING, marker);
        }
    }

    /** Replaces loaded indicators after configuration materials have changed. */
    public void refreshTrackedMarkers() {
        refreshTrackedMarkers(blockMap, BlockDatabase.BlockState.ACTIVE);
        refreshTrackedMarkers(WaitblockMap, BlockDatabase.BlockState.WAITING);
    }

    private void refreshTrackedMarkers(Map<Location, Material> trackedBlocks,
                                       BlockDatabase.BlockState state) {
        for (Map.Entry<Location, Material> entry : trackedBlocks.entrySet()) {
            Location loc = entry.getKey();
            if (loc.getWorld() == null
                    || !loc.getWorld().isChunkLoaded(loc.getBlockX() >> 4, loc.getBlockZ() >> 4)) {
                continue;
            }

            Material original = entry.getValue();
            Material current = loc.getBlock().getType();
            if (current == Material.AIR || !isTrackedMarker(loc, original, current)) continue;

            Material marker = getMarkerMaterial(original, state);
            if (marker == null) continue;
            loc.getBlock().setType(marker, false);
            if (!plugin.BlocksHighlight) {
                BukkitCompat.applyBlockData(loc.getBlock(), originalBlockData.get(loc), false, plugin);
            }
            if (blockDatabase != null) {
                blockDatabase.saveBlock(loc, original, originalBlockData.get(loc), state, marker);
            }
        }
    }

    private boolean isTrackedMarker(Location loc, Material original, Material current) {
        if (current == original
                || current == loadMaterials.nextBlockMaterial
                || current == loadMaterials.blockWaitingMaterial
                || current == loadMaterials.origOnDisableMaterial) {
            return true;
        }
        if (blockDatabase == null) return false;
        try {
            BlockDatabase.SavedBlock saved = blockDatabase.getSavedBlock(loc);
            return saved != null && saved.getMaterial() == original
                    && saved.getMarkerMaterial() != null
                    && saved.getMarkerMaterial() == current;
        } catch (SQLException e) {
            plugin.getLogger().warning("Could not verify indicator material at "
                    + formatLoc(loc) + ": " + e.getMessage());
            return false;
        }
    }

    private Material getMarkerMaterial(Material original, BlockDatabase.BlockState state) {
        if (!plugin.BlocksHighlight) return original;
        return state == BlockDatabase.BlockState.ACTIVE
                ? loadMaterials.nextBlockMaterial : loadMaterials.blockWaitingMaterial;
    }

    public final Map<Location, Material> blockMap = new LinkedHashMap<>();
    public final Map<Location, Material> WaitblockMap = new LinkedHashMap<>();
    public final Map<Location, String> originalBlockData = new LinkedHashMap<>();
    public final ConcurrentHashMap<Chunk, Map<Location, Material>> cbBlock = new ConcurrentHashMap<>();
    public final ConcurrentHashMap<Chunk, Map<Location, Material>> WaitCBBlock = new ConcurrentHashMap<>();
    public final ConcurrentHashMap<Chunk, Set<FallingBlock>> allEntitiesInRadius = new ConcurrentHashMap<>();
    public final Map<UUID, Location> releasedFallingBlockIds = new ConcurrentHashMap<>();
    public static final class PistonBlockMove {
        private final Location oldLocation;
        private final Location newLocation;
        private final Material material;
        private final String blockData;

        public PistonBlockMove(Location oldLocation, Location newLocation,
                               Material material, String blockData) {
            this.oldLocation = oldLocation.clone();
            this.newLocation = newLocation.clone();
            this.material = material;
            this.blockData = blockData;
        }

        public Location getOldLocation() { return oldLocation; }
        public Location getNewLocation() { return newLocation; }
        public Material getMaterial() { return material; }
        public String getBlockData() { return blockData; }
    }

    public static final class PendingPistonMoveBatch {
        private final List<BlockDatabase.BlockMove> databaseMoves;
        private final List<PistonBlockMove> pistonMoves;

        private PendingPistonMoveBatch(List<BlockDatabase.BlockMove> databaseMoves,
                                       List<PistonBlockMove> pistonMoves) {
            this.databaseMoves = new ArrayList<>(databaseMoves);
            this.pistonMoves = new ArrayList<>(pistonMoves);
        }

        public List<BlockDatabase.BlockMove> getDatabaseMoves() { return databaseMoves; }
        public List<PistonBlockMove> getPistonMoves() { return pistonMoves; }
    }

    private final List<PendingPistonMoveBatch> pendingPistonMoveBatches = new ArrayList<>();

    public synchronized void trackPendingPistonMoveBatch(
            List<BlockDatabase.BlockMove> databaseMoves, List<PistonBlockMove> pistonMoves) {
        pendingPistonMoveBatches.add(new PendingPistonMoveBatch(databaseMoves, pistonMoves));
    }

    public synchronized List<PendingPistonMoveBatch> getPendingPistonMoveBatches() {
        return new ArrayList<>(pendingPistonMoveBatches);
    }

    public synchronized void completePendingPistonMoveBatch(List<BlockDatabase.BlockMove> moves) {
        pendingPistonMoveBatches.removeIf(batch -> batch.databaseMoves.equals(moves));
    }

    /** Persists piston moves before delayed tasks are cancelled on reload or shutdown. */
    public synchronized boolean persistPendingPistonMoves() {
        if (pendingPistonMoveBatches.isEmpty()) return true;
        if (blockDatabase == null) return false;

        boolean complete = true;
        for (PendingPistonMoveBatch batch :
                new ArrayList<>(pendingPistonMoveBatches)) {
            if (blockDatabase.moveBlocks(batch.databaseMoves)) {
                pendingPistonMoveBatches.remove(batch);
            } else {
                complete = false;
            }
        }
        return complete;
    }

    /** Регистрирует блок как ACTIVE (NextBlock) */
    public void registerActive(Location loc, Material original, Chunk chunk) {
        registerActive(loc, original, BukkitCompat.getBlockData(loc.getBlock()), chunk);
    }

    public void registerActive(Location loc, Material original, String blockData, Chunk chunk) {
        if (chunk.isLoaded()) {
            blockMap.put(loc, original);
            cbBlock.computeIfAbsent(chunk, k -> new LinkedHashMap<>()).put(loc, original);
            originalBlockData.put(loc, blockData);

            Material material = getMarkerMaterial(original, BlockDatabase.BlockState.ACTIVE);
            if (material != null) {
                loc.getBlock().setType(material, false);

                blockDatabase.saveBlock(loc, original, blockData,
                        BlockDatabase.BlockState.ACTIVE, material);


                if (plugin.debug)
                    plugin.getLogger().info("[Debug] Next: " + original + " " + formatLoc(loc));
            }
        }
    }

    /** Регистрирует блок как WAITING (BlockWaiting) */
    public void registerWaiting(Location loc, Material original, Chunk chunk) {
        registerWaiting(loc, original, BukkitCompat.getBlockData(loc.getBlock()), chunk);
    }

    public void registerWaiting(Location loc, Material original, String blockData, Chunk chunk) {
        if (chunk.isLoaded()) {
        WaitblockMap.put(loc, original);
        WaitCBBlock.computeIfAbsent(chunk, k -> new LinkedHashMap<>()).put(loc, original);
        originalBlockData.put(loc, blockData);

            Material material = getMarkerMaterial(original, BlockDatabase.BlockState.WAITING);
            loc.getBlock().setType(material, false);

        blockDatabase.saveBlock(loc, original, blockData,
                BlockDatabase.BlockState.WAITING, material);

        if (plugin.debug)
            plugin.getLogger().info("[Debug] WAITING: " + original + " " + formatLoc(loc));
        }
    }

    /** Убирает блок из всех кэшей + БД */
    public void removeOurBlock(Location loc, String reason) {
        removeOurBlock(loc, reason, true);
    }

    public void removeOurBlock(Location loc, String reason, boolean removeFromDatabase) {
        Chunk chunk = loc.getChunk();
        if (chunk.isLoaded()) {
        boolean removed = false;

        Map<Location, Material> active = cbBlock.get(chunk);
        if (active != null && active.remove(loc) != null) {
            if (active.isEmpty()) cbBlock.remove(chunk);
            blockMap.remove(loc);
            removed = true;
        }
        Map<Location, Material> waiting = WaitCBBlock.get(chunk);
        if (waiting != null && waiting.remove(loc) != null) {
            if (waiting.isEmpty()) WaitCBBlock.remove(chunk);
            WaitblockMap.remove(loc);
            removed = true;
        }
        if (removed) {
            originalBlockData.remove(loc);
            if (removeFromDatabase) {
                Bukkit.getScheduler().runTask(plugin,
                        () -> blockDatabase.removeBlock(loc));
            }
            if (plugin.debug)
                plugin.getLogger().info("[Debug] REMOVED (" + reason + "): " + formatLoc(loc));
        }
        }
    }

    /** Возвращает исходный материал активного или ожидающего блока */
    public Material getOurBlockMaterial(Location loc, Chunk chunk) {
        if (chunk.isLoaded()) {
        Map<Location, Material> active = cbBlock.get(chunk);
        if (active != null) {
            Material m = active.get(loc);
            if (m != null) return m;
        }
        Map<Location, Material> waiting = WaitCBBlock.get(chunk);
        if (waiting != null) {
            return waiting.get(loc);
        }
        }
        return null;
    }
    /** Проверяет, есть ли в чанке ожидающие блоки */
    public boolean hasWaitingInChunk(Chunk chunk) {
        if (chunk.isLoaded()) {
            Map<Location, Material> w = WaitCBBlock.get(chunk);
            return w != null && !w.isEmpty();
        }
        return false;
    }

    public int getActiveCountInChunk(Chunk chunk) {
        if (chunk == null || !chunk.isLoaded()) return 0;
        Map<Location, Material> active = cbBlock.get(chunk);
        return active == null ? 0 : active.size();
    }

    public void clearTrackedState() {
        blockMap.clear();
        WaitblockMap.clear();
        originalBlockData.clear();
        cbBlock.clear();
        WaitCBBlock.clear();
        allEntitiesInRadius.clear();
        releasedFallingBlockIds.clear();
    }

    /** Проверяет, принадлежит ли координата указанному загруженному чанку */
    public boolean isInChunk(Location loc, Chunk chunk) {
        if (chunk.isLoaded()) {
            return loc.getWorld() == chunk.getWorld()
                    && (loc.getBlockX() >> 4) == chunk.getX()
                    && (loc.getBlockZ() >> 4) == chunk.getZ();
        }
        return false;
    }
    /** Форматирует координаты блока, если его чанк загружен */
    public String formatLoc(Location loc) {
        if (loc.getChunk().isLoaded()) {
            return "[" + loc.getBlockX() + "," + loc.getBlockY() + "," + loc.getBlockZ() + "]";
        }
        return null;
    }
}
