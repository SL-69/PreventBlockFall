package ru.SL_69.AutoFall;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import ru.SL_69.PreventBlockFall;
import ru.SL_69.Util.BukkitCompat;

import java.sql.SQLException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class IndicatorDisable {

    private final BlockStateManager stateManager;
    private final LoadMaterials loadMaterials;
    private final PreventBlockFall plugin;

    public IndicatorDisable(PreventBlockFall plugin, BlockStateManager stateManager, LoadMaterials loadMaterials) {
        this.plugin = plugin;
        this.stateManager = stateManager;
        this.loadMaterials = loadMaterials;
    }

    public void finishPendingPistonMoves() {
        for (BlockStateManager.PendingPistonMoveBatch batch :
                stateManager.getPendingPistonMoveBatches()) {
            Map<String, BlockDatabase.BlockMove> trackedMoves = new HashMap<>();
            Set<String> sourceLocations = new HashSet<>();
            for (BlockDatabase.BlockMove move : batch.getDatabaseMoves()) {
                trackedMoves.put(locationKey(move.getOldLocation()), move);
            }
            for (BlockStateManager.PistonBlockMove move : batch.getPistonMoves()) {
                sourceLocations.add(locationKey(move.getOldLocation()));
                for (Location location : new Location[] { move.getOldLocation(), move.getNewLocation() }) {
                    World world = location.getWorld();
                    if (world == null || !world.isChunkLoaded(
                            location.getBlockX() >> 4, location.getBlockZ() >> 4)) {
                        return;
                    }
                }
            }

            for (BlockStateManager.PistonBlockMove move : batch.getPistonMoves()) {
                Location oldLocation = move.getOldLocation();
                if (isMovingPiston(oldLocation.getBlock().getType())) {
                    oldLocation.getBlock().setType(Material.AIR, false);
                }
            }

            for (BlockStateManager.PistonBlockMove move : batch.getPistonMoves()) {
                Location newLocation = move.getNewLocation();
                if (isMovingPiston(newLocation.getBlock().getType())
                        && !sourceLocations.contains(locationKey(newLocation))) {
                    newLocation.getBlock().setType(Material.AIR, false);
                }

                BlockDatabase.BlockMove tracked = trackedMoves.get(locationKey(move.getOldLocation()));
                Material material = tracked == null ? move.getMaterial()
                        : tracked.getMarkerMaterial() == null
                        ? tracked.getMaterial() : tracked.getMarkerMaterial();
                String blockData = tracked == null ? move.getBlockData()
                        : tracked.getBlockData();
                Block block = newLocation.getBlock();
                block.setType(material, false);
                if (tracked == null || material == tracked.getMaterial()) {
                    BukkitCompat.applyBlockData(block, blockData, false, plugin);
                }
            }
        }
    }

    private boolean isMovingPiston(Material material) {
        String name = material.name();
        return "MOVING_PISTON".equals(name)
                || "PISTON_MOVING".equals(name)
                || "PISTON_MOVING_PIECE".equals(name);
    }

    /**
     * Заменяет маркеры (GOLD/IRON) в мире на исходный материал или на origOnDisable.
     * Вызывается при onDisable.
     */
    public void restoreMarkersOnDisable() {
        stateManager.persistPendingPistonMoves();
        stateManager.persistTrackedBlocks();
        RestoreResult result = restorePersistedBlocks(true, false);

        if (!result.complete) {
            plugin.getLogger().warning("Some OrigOnDisable materials could not be saved to the block database; "
                    + "their queue state may not survive the next restart.");
        }
        if (plugin.debug) {
            plugin.getLogger().info("[PreventBlockFall] restoreMarkersOnDisable: "
                    + result.restored + "/" + result.total + " restored"
                    + (result.skipped > 0 ? " (" + result.skipped + " skipped)" : "")
                    + (loadMaterials.origOnDisableMaterial != null
                    ? " -> " + loadMaterials.origOnDisableMaterial : " -> original"));
        }
    }

    public boolean restoreMarkersForAutoFallDisabled() {
        stateManager.persistPendingPistonMoves();
        stateManager.persistTrackedBlocks();
        RestoreResult result = restorePersistedBlocks(false, true);
        if (stateManager.getBlockDatabase() != null || result.complete) {
            stateManager.clearTrackedState();
        }

        if (plugin.debug) {
            plugin.getLogger().info("[PreventBlockFall] AutoFall disabled: restored "
                    + result.restored + "/" + result.total + " blocks to original"
                    + (result.skipped > 0 ? " (" + result.skipped + " skipped)" : ""));
        }
        return result.complete;
    }

    private RestoreResult restorePersistedBlocks(boolean useConfiguredTarget, boolean removeRecords) {
        BlockDatabase database = stateManager.getBlockDatabase();
        if (database == null) return restoreTrackedMaps(useConfiguredTarget);

        List<BlockDatabase.ChunkKey> chunks;
        try {
            chunks = database.loadChunkKeys();
        } catch (SQLException e) {
            plugin.getLogger().severe("Could not enumerate saved block chunks during shutdown: "
                    + e.getMessage());
            RestoreResult fallback = restoreTrackedMaps(useConfiguredTarget);
            fallback.complete = false;
            return fallback;
        }

        RestoreResult result = new RestoreResult();
        Set<String> processedLocations = new HashSet<>();
        for (BlockDatabase.ChunkKey key : chunks) {
            World world = Bukkit.getWorld(key.getWorldName());
            if (world == null) {
                plugin.getLogger().warning("Cannot restore saved blocks: world is not loaded: "
                        + key.getWorldName());
                result.complete = false;
                result.skipped++;
                continue;
            }

            int chunkX = key.getChunkX();
            int chunkZ = key.getChunkZ();
            boolean wasLoaded = world.isChunkLoaded(chunkX, chunkZ);
            if (!wasLoaded) {
                try {
                    if (!world.loadChunk(chunkX, chunkZ, false)) {
                        plugin.getLogger().warning("Cannot load chunk for saved blocks: "
                                + key.getWorldName() + " " + chunkX + "," + chunkZ);
                        result.complete = false;
                        result.skipped++;
                        continue;
                    }
                } catch (RuntimeException e) {
                    plugin.getLogger().warning("Cannot load chunk for saved blocks: "
                            + key.getWorldName() + " " + chunkX + "," + chunkZ + ": "
                            + e.getMessage());
                    result.complete = false;
                    result.skipped++;
                    continue;
                }
            }

            try {
                List<BlockDatabase.SavedBlock> saved =
                        database.loadChunkBlocks(key.getWorldName(), chunkX, chunkZ);
                boolean chunkRestored = true;
                for (BlockDatabase.SavedBlock block : saved) {
                    if (block.getState() == BlockDatabase.BlockState.IN_FLIGHT) continue;
                    result.total++;
                    Location location = block.getLocation(world);
                    processedLocations.add(locationKey(location));
                    if (restoreBlockOnDisable(location, block.getMaterial(),
                            block.getBlockData(), block.getMarkerMaterial(), block.getState(),
                            useConfiguredTarget, useConfiguredTarget && !removeRecords, result)) {
                        result.restored++;
                    } else {
                        result.skipped++;
                        chunkRestored = false;
                    }
                }
                if (removeRecords) {
                    if (chunkRestored) {
                        if (!database.removeChunk(world.getChunkAt(chunkX, chunkZ))) {
                            result.complete = false;
                        }
                    } else {
                        result.complete = false;
                        plugin.getLogger().warning("Keeping saved block records for "
                                + key.getWorldName() + " " + chunkX + "," + chunkZ
                                + " because not all blocks could be restored.");
                    }
                }
            } catch (SQLException e) {
                plugin.getLogger().severe("Could not restore saved blocks in "
                        + key.getWorldName() + " " + chunkX + "," + chunkZ + ": " + e.getMessage());
                result.complete = false;
                result.skipped++;
            } finally {
                if (!wasLoaded && !world.unloadChunk(chunkX, chunkZ, true)) {
                    plugin.getLogger().warning("Could not unload chunk after restoring saved blocks: "
                            + key.getWorldName() + " " + chunkX + "," + chunkZ);
                }
            }
        }
        restoreUnpersistedTrackedBlocks(result, processedLocations, useConfiguredTarget);
        return result;
    }

    private void restoreUnpersistedTrackedBlocks(RestoreResult result, Set<String> processedLocations,
                                                 boolean useConfiguredTarget) {
        restoreUnpersistedTrackedBlocks(stateManager.blockMap, BlockDatabase.BlockState.ACTIVE,
                result, processedLocations, useConfiguredTarget);
        restoreUnpersistedTrackedBlocks(stateManager.WaitblockMap, BlockDatabase.BlockState.WAITING,
                result, processedLocations, useConfiguredTarget);
    }

    private void restoreUnpersistedTrackedBlocks(Map<Location, Material> tracked,
                                                 BlockDatabase.BlockState state,
                                                 RestoreResult result, Set<String> processedLocations,
                                                 boolean useConfiguredTarget) {
        for (Map.Entry<Location, Material> entry : tracked.entrySet()) {
            if (!processedLocations.add(locationKey(entry.getKey()))) continue;
            result.total++;
            if (restoreBlockOnDisable(entry.getKey(), entry.getValue(),
                    stateManager.originalBlockData.get(entry.getKey()), null, state,
                    useConfiguredTarget, useConfiguredTarget, result)) {
                result.restored++;
            } else {
                result.skipped++;
            }
        }
    }

    private String locationKey(Location location) {
        return location.getWorld().getUID() + ":" + location.getBlockX() + ":"
                + location.getBlockY() + ":" + location.getBlockZ();
    }

    private RestoreResult restoreTrackedMaps(boolean useConfiguredTarget) {
        RestoreResult result = new RestoreResult();
        restoreUnpersistedTrackedBlocks(stateManager.blockMap, BlockDatabase.BlockState.ACTIVE,
                result, new HashSet<>(), useConfiguredTarget);
        restoreUnpersistedTrackedBlocks(stateManager.WaitblockMap, BlockDatabase.BlockState.WAITING,
                result, new HashSet<>(), useConfiguredTarget);
        return result;
    }

    private boolean restoreBlockOnDisable(Location loc, Material original, String originalData,
                                          Material previousDisabledMaterial, BlockDatabase.BlockState state,
                                          boolean useConfiguredTarget,
                                          boolean persistDisabledMaterial, RestoreResult result) {
        World w = loc.getWorld();
        if (w == null) return false;

        int cx = loc.getBlockX() >> 4;
        int cz = loc.getBlockZ() >> 4;

        // Загружаем чанк синхронно — disable бывает редко, можно позволить лаг
        if (!w.isChunkLoaded(cx, cz)) {
            try {
                if (!w.loadChunk(cx, cz, false)) {
                    plugin.getLogger().warning("Could not load chunk to restore block at "
                            + w.getName() + ":" + loc.getBlockX() + "," + loc.getBlockY()
                            + "," + loc.getBlockZ());
                    return false;
                }
            } catch (RuntimeException e) {
                plugin.getLogger().warning("Could not load chunk to restore block at "
                        + w.getName() + ":" + loc.getBlockX() + "," + loc.getBlockY()
                        + "," + loc.getBlockZ() + ": " + e.getMessage());
                return false;
            }
        }

        Material current = loc.getBlock().getType();
        if (current != original
                && current != loadMaterials.nextBlockMaterial
                && current != loadMaterials.blockWaitingMaterial
                && current != loadMaterials.origOnDisableMaterial
                && current != previousDisabledMaterial) {
            return false;
        }

        Material target = useConfiguredTarget && loadMaterials.origOnDisableMaterial != null
                ? loadMaterials.origOnDisableMaterial : original;
        if (target == null) return false;

        if (BukkitCompat.isBefore113() && BukkitCompat.hasGravity(target, plugin)) {
            placeGravityBlockSafely(loc, target);
        } else {
            loc.getBlock().setType(target, false);
        }
        if (target == original) {
            BukkitCompat.applyBlockData(loc.getBlock(), originalData, false, plugin);
        }
        if (persistDisabledMaterial && stateManager.getBlockDatabase() != null
                && !stateManager.getBlockDatabase().setMarkerMaterial(
                loc, target)) {
            result.complete = false;
        }
        return true;
    }

    private static final class RestoreResult {
        private int total;
        private int restored;
        private int skipped;
        private boolean complete = true;
    }

    private void placeGravityBlockSafely(Location location, Material target) {
        Block block = location.getBlock();
        Block support = block.getRelative(0, -1, 0);
        Material doublePlant = BukkitCompat.matchMaterial("DOUBLE_PLANT");

        if (doublePlant != null && support.getY() >= 0 && !support.getType().isSolid()) {
            BlockState previousSupport = support.getState();
            support.setType(doublePlant, false);
            support.setData((byte) 8, false);
            block.setType(target, false);
            if (!previousSupport.update(true, false)) {
                plugin.getLogger().warning("Could not restore temporary support at "
                        + location.getWorld().getName() + ":" + location.getBlockX() + ","
                        + (location.getBlockY() - 1) + "," + location.getBlockZ());
            }
        } else {
            block.setType(target, false);
        }

        BukkitCompat.clearPendingBlockTicks(location, plugin);
    }

}
