package ru.SL_69.Events;

import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import ru.SL_69.AutoFall.ChunkCacheManager;
import ru.SL_69.Commands.mainCommand;
import ru.SL_69.PreventBlockFall;
import ru.SL_69.Scheduler.FallScheduler;
import ru.SL_69.AutoFall.BlockDatabase;
import ru.SL_69.AutoFall.BlockStateManager;
import ru.SL_69.AutoFall.LoadMaterials;
import ru.SL_69.Util.BukkitCompat;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.sql.SQLException;

public class PistoneMove implements Listener {

    private final PreventBlockFall plugin;
    private final BlockStateManager stateManager;
    private final FallScheduler fallScheduler;
    private final LoadMaterials loadMaterials;
    private final BlockDatabase blockDatabase;
    private final ChunkCacheManager chunkCacheManager;

    public PistoneMove(PreventBlockFall plugin, BlockStateManager stateManager, FallScheduler fallScheduler,
                       LoadMaterials loadMaterials, BlockDatabase blockDatabase, ChunkCacheManager chunkCacheManager) {
        this.plugin = plugin;
        this.stateManager = stateManager;
        this.fallScheduler = fallScheduler;
        this.loadMaterials = loadMaterials;
        this.blockDatabase = blockDatabase;
        this.chunkCacheManager = chunkCacheManager;
    }

    /** Фикс бага с поршнем когда блок не переходит в другой чанк в прежнем виде
     * Выход поршня **/
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        ensurePistonChunksReady(event.getBlocks(), event.getDirection());
        handlePistonMove(event.getBlocks(), event.getDirection());
    }
    /** Втягивание поршня **/
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        ensurePistonChunksReady(event.getBlocks(), event.getDirection());
        handlePistonMove(event.getBlocks(), event.getDirection());
    }

    /** Запускает загрузку кэшей затронутых чанков, не отменяя само движение поршня. */
    private void ensurePistonChunksReady(List<Block> blocks, BlockFace direction) {
        for (Block block : blocks) {
            World world = block.getWorld();
            ensureChunkReady(world, block.getX() >> 4, block.getZ() >> 4);

            int targetX = block.getX() + direction.getModX();
            int targetZ = block.getZ() + direction.getModZ();
            if (world.isChunkLoaded(targetX >> 4, targetZ >> 4)) {
                ensureChunkReady(world, targetX >> 4, targetZ >> 4);
            }
        }
    }

    /** Запускает асинхронную загрузку кэша чанка при необходимости. */
    private void ensureChunkReady(World world, int chunkX, int chunkZ) {
        if (!world.isChunkLoaded(chunkX, chunkZ)) return;

        Chunk chunk = world.getChunkAt(chunkX, chunkZ);
        if (chunkCacheManager.isChunkCacheReady(chunk)) return;

        chunkCacheManager.ensureChunkCache(chunk);
    }

    /** Сохраняет перемещения блоков и восстанавливает их после завершения движения поршня. */
    private void handlePistonMove(List<Block> blocks, BlockFace direction) {
            List<MoveData> moves = new ArrayList<>();
            List<BlockStateManager.PistonBlockMove> pistonMoves = new ArrayList<>();

            for (Block block : blocks) {
                Location oldLoc = block.getLocation();
                Chunk oldChunk = oldLoc.getChunk();
                Material sourceMarker = block.getType();
                Location newLoc = oldLoc.clone().add(
                        direction.getModX(), direction.getModY(), direction.getModZ());
                pistonMoves.add(new BlockStateManager.PistonBlockMove(
                        oldLoc, newLoc, sourceMarker, BukkitCompat.getBlockData(block)));
                Material original = stateManager.getOurBlockMaterial(oldLoc, oldChunk);
                String originalData = stateManager.originalBlockData.get(oldLoc);
                BlockDatabase.BlockState savedState = stateManager.WaitblockMap.containsKey(oldLoc)
                        ? BlockDatabase.BlockState.WAITING : BlockDatabase.BlockState.ACTIVE;

                if (original == null) {
                    try {
                        BlockDatabase.SavedBlock saved = blockDatabase.getSavedBlock(oldLoc);
                        if (saved == null || saved.getState() == BlockDatabase.BlockState.IN_FLIGHT) continue;
                        original = saved.getMaterial();
                        originalData = saved.getBlockData();
                        savedState = saved.getState();
                        chunkCacheManager.reservePistonMove(oldLoc);
                    } catch (SQLException e) {
                        plugin.getLogger().severe("Could not read piston-moved block at "
                                + stateManager.formatLoc(oldLoc) + ": " + e.getMessage());
                        continue;
                    }
                } else {
                    chunkCacheManager.reservePistonMove(oldLoc);
                    stateManager.removeOurBlock(oldLoc, "PistonMove", false);
                }

                chunkCacheManager.reservePistonMove(newLoc);
                moves.add(new MoveData(original, originalData, savedState, sourceMarker, oldLoc, newLoc));
            }

            if (moves.isEmpty()) return;

            MoveBatch batch = new MoveBatch(orderMoves(moves), pistonMoves);
            batch.pendingDatabaseMoves = createDatabaseMoves(batch.moves, true);
            stateManager.trackPendingPistonMoveBatch(batch.pendingDatabaseMoves, batch.pistonMoves);
            blockDatabase.moveBlocks(batch.pendingDatabaseMoves);
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                for (MoveData move : batch.moves) placeMovedBlockWhenReady(move, batch);
            }, 1L);
        }

        private List<MoveData> orderMoves(List<MoveData> moves) {
            List<MoveData> remaining = new ArrayList<>(moves);
            List<MoveData> ordered = new ArrayList<>(moves.size());
            Set<Location> remainingSources = new HashSet<>();
            for (MoveData move : moves) remainingSources.add(move.oldLoc);

            while (!remaining.isEmpty()) {
                MoveData next = null;
                for (MoveData move : remaining) {
                    if (!remainingSources.contains(move.newLoc)) {
                        next = move;
                        break;
                    }
                }
                if (next == null) {
                    ordered.addAll(remaining);
                    break;
                }
                ordered.add(next);
                remaining.remove(next);
                remainingSources.remove(next.oldLoc);
            }
            return ordered;
        }

        private void placeMovedBlockWhenReady(MoveData move, MoveBatch batch) {
            Location newLoc = move.newLoc;
            World world = newLoc.getWorld();
            if (world == null) {
                move.newState = move.sourceState;
                finishMove(move, batch);
                return;
            }
            int chunkX = newLoc.getBlockX() >> 4;
            int chunkZ = newLoc.getBlockZ() >> 4;
            if (!world.isChunkLoaded(chunkX, chunkZ)) {
                move.newState = move.sourceState;
                finishMove(move, batch);
                return;
            }
            Chunk chunk = world.getChunkAt(chunkX, chunkZ);
            if (!chunkCacheManager.isChunkCacheReady(chunk)) {
                chunkCacheManager.ensureChunkCache(chunk);
                Bukkit.getScheduler().runTaskLater(plugin,
                        () -> placeMovedBlockWhenReady(move, batch), 1L);
                return;
            }
            placeMovedBlock(move, chunk, batch);
        }

        /** Восстанавливает перемещённый блок как активный или ожидающий в целевом чанке. */
        private void placeMovedBlock(MoveData m, Chunk newChunk, MoveBatch batch) {
        Location newLoc = m.newLoc;
        World w = newLoc.getWorld();

        // room в НОВОМ чанке
        int limit = plugin.getLimit();
        int activeInChunk = stateManager.getActiveCountInChunk(newChunk);
        int inFlight = mainCommand.fallEntityChunk(newChunk, stateManager);
        boolean hasWaiting = stateManager.hasWaitingInChunk(newChunk);

        Material mat = m.original;
        Block block = newLoc.getBlock();
        BlockDatabase.BlockState newState;
        if (isMovingPiston(m.oldLoc.getBlock().getType())) {
            Bukkit.getScheduler().runTaskLater(plugin,
                    () -> placeMovedBlockWhenReady(m, batch), 1L);
            return;
        }
        Material movedMaterial = block.getType();
        if (movedMaterial != m.sourceMarker && movedMaterial != mat) {
            Bukkit.getScheduler().runTaskLater(plugin,
                    () -> placeMovedBlockWhenReady(m, batch), 1L);
            return;
        }

        if ((activeInChunk + inFlight) < limit && !hasWaiting) {
            // ACTIVE
            block.setType(plugin.BlocksHighlight ? loadMaterials.nextBlockMaterial : mat, false);

            stateManager.blockMap.put(newLoc, mat);
            stateManager.originalBlockData.put(newLoc, m.originalData);
            stateManager.cbBlock.computeIfAbsent(newChunk, k -> new LinkedHashMap<>()).put(newLoc, mat);
            if (!plugin.BlocksHighlight) {
                BukkitCompat.applyBlockData(block, m.originalData, false, plugin);
            }
            newState = BlockDatabase.BlockState.ACTIVE;
            if (plugin.debug) plugin.getLogger().info("[Debug] PISTON->ACTIVE: " + mat + " " + stateManager.formatLoc(newLoc));
        } else {
            // WAITING
            block.setType(plugin.BlocksHighlight ? loadMaterials.blockWaitingMaterial : mat, false);

            stateManager.WaitblockMap.put(newLoc, mat);
            stateManager.originalBlockData.put(newLoc, m.originalData);
            stateManager.WaitCBBlock.computeIfAbsent(newChunk, k -> new LinkedHashMap<>()).put(newLoc, mat);
            if (!plugin.BlocksHighlight) {
                BukkitCompat.applyBlockData(block, m.originalData, false, plugin);
            }
            newState = BlockDatabase.BlockState.WAITING;
            if (plugin.debug) plugin.getLogger().info("[Debug] PISTON->WAITING: " + mat + " " + stateManager.formatLoc(newLoc));
        }
        m.newState = newState;
        finishMove(m, batch);
    }

    private boolean isMovingPiston(Material material) {
        String name = material.name();
        return "MOVING_PISTON".equals(name)
                || "PISTON_MOVING".equals(name)
                || "PISTON_MOVING_PIECE".equals(name);
    }

    private void finishMove(MoveData move, MoveBatch batch) {
        if (move.finished) return;
        move.finished = true;
        batch.completed++;
        if (batch.completed == batch.moves.size()) persistMoveBatch(batch);
    }

    private void persistMoveBatch(MoveBatch batch) {
        List<BlockDatabase.BlockMove> databaseMoves = createDatabaseMoves(batch.moves, false);
        if (!blockDatabase.moveBlocks(databaseMoves)) {
            Bukkit.getScheduler().runTaskLater(plugin, () -> persistMoveBatch(batch), 20L);
            return;
        }
        stateManager.completePendingPistonMoveBatch(batch.pendingDatabaseMoves);

        for (MoveData move : batch.moves) {
            chunkCacheManager.completePistonMove(move.oldLoc);
            chunkCacheManager.completePistonMove(move.newLoc);
            if (move.newState == BlockDatabase.BlockState.ACTIVE) {
                World world = move.newLoc.getWorld();
                if (world != null && world.isChunkLoaded(
                        move.newLoc.getBlockX() >> 4, move.newLoc.getBlockZ() >> 4)) {
                    fallScheduler.scheduleActiveRelease(move.newLoc, world.getChunkAt(
                            move.newLoc.getBlockX() >> 4, move.newLoc.getBlockZ() >> 4));
                }
            }
        }
    }

    private List<BlockDatabase.BlockMove> createDatabaseMoves(List<MoveData> moves,
                                                               boolean useSourceState) {
        List<BlockDatabase.BlockMove> databaseMoves = new ArrayList<>();
        for (MoveData move : moves) {
            BlockDatabase.BlockState state = useSourceState ? move.sourceState : move.newState;
            Material marker = !plugin.BlocksHighlight ? move.original
                    : state == BlockDatabase.BlockState.ACTIVE
                    ? loadMaterials.nextBlockMaterial : loadMaterials.blockWaitingMaterial;
            databaseMoves.add(new BlockDatabase.BlockMove(
                    move.oldLoc, move.newLoc, move.original, move.originalData, state, marker));
        }
        return databaseMoves;
    }

    /** Вспомогательный immutable-контейнер для одного «переноса»:
     Простой DTO, чтобы не таскать три переменные вручную между handlePistonMove и placeMovedBlock **/
    private static class MoveData {
        final Material original;
        final Material sourceMarker;
        final String originalData;
        final BlockDatabase.BlockState sourceState;
        final Location oldLoc;
        final Location newLoc;
        BlockDatabase.BlockState newState;
        boolean finished;

        /** Хранит исходный материал и старую с новой позиции блока при перемещении */
        MoveData(Material o, String data, BlockDatabase.BlockState state, Material marker,
                 Location ol, Location nl) {
            this.original = o;
            this.sourceMarker = marker;
            this.originalData = data;
            this.sourceState = state;
            this.oldLoc = ol;
            this.newLoc = nl;
        }
    }

    private static class MoveBatch {
        final List<MoveData> moves;
        final List<BlockStateManager.PistonBlockMove> pistonMoves;
        List<BlockDatabase.BlockMove> pendingDatabaseMoves;
        int completed;

        MoveBatch(List<MoveData> moves, List<BlockStateManager.PistonBlockMove> pistonMoves) {
            this.moves = moves;
            this.pistonMoves = pistonMoves;
        }
    }
}
