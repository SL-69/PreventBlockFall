package ru.SL_69.Events;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.Chunk;
import org.bukkit.entity.Entity;
import org.bukkit.entity.FallingBlock;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import ru.SL_69.AutoFall.BlockDatabase;
import ru.SL_69.PreventBlockFall;
import ru.SL_69.AutoFall.BlockStateManager;
import ru.SL_69.AutoFall.LoadMaterials;
import ru.SL_69.Util.BukkitCompat;

import java.util.UUID;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public class Lite implements Listener {

    private final PreventBlockFall plugin;
    private final BlockStateManager stateManager;
    private final Set<UUID> processed = ConcurrentHashMap.newKeySet();
    private int viewDistance;
    private int viewDistanceRefreshTicks;
    private final LoadMaterials loadMaterials;
    private final BlockDatabase blockDatabase;


    /** Создаёт обработчик паутины и запускает резервное сканирование падающих блоков. */
    public Lite(PreventBlockFall plugin, BlockStateManager stateManager, LoadMaterials loadMaterials, BlockDatabase blockDatabase) {
        this.plugin = plugin;
        this.stateManager = stateManager;
        this.loadMaterials = loadMaterials;
        this.blockDatabase = blockDatabase;
        this.viewDistance = BukkitCompat.getServerViewDistance(plugin);

        Bukkit.getScheduler().runTaskTimer(plugin, this::checkFallingBlocks, 1L, 5L);
    }

    /** Дропает FallingBlock если внутри паутины. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEntityChangeBlock(EntityChangeBlockEvent event) {
        if (!plugin.Lite || !(event.getEntity() instanceof FallingBlock)) return;

        FallingBlock fallingBlock = (FallingBlock) event.getEntity();
        if (BukkitCompat.isCobweb(event.getBlock().getType())) {
            dropAndRemove(fallingBlock, event.getBlock());
            event.setCancelled(true);
        }
    }

    /** Ищет FallingBlock в паутине */
    private void checkFallingBlocks() {
        if (!plugin.Lite) return;

        if (viewDistanceRefreshTicks-- <= 0) {
            viewDistance = BukkitCompat.getServerViewDistance(plugin);
            viewDistanceRefreshTicks = 50;
        }
        for (Chunk chunk : BukkitCompat.getLoadedChunksInViewDistance(viewDistance)) {
            for (Entity entity : chunk.getEntities()) {
                if (!(entity instanceof FallingBlock)) continue;
                FallingBlock fallingBlock = (FallingBlock) entity;
                Block block = fallingBlock.getLocation().getBlock();
                if (!BukkitCompat.isCobweb(block.getType())) {
                    block = block.getRelative(0, -1, 0);
                }
                if (BukkitCompat.isCobweb(block.getType())) {
                    dropAndRemove(fallingBlock, block);
                }
            }
        }
    }

    /** Дропает FallingBlock и удаляет его */
    private void dropAndRemove(FallingBlock fallingBlock, Block cobweb) {
        UUID uuid = fallingBlock.getUniqueId();
        if (!fallingBlock.isValid() || !processed.add(uuid)) return;

        Material material = BukkitCompat.getFallingBlockMaterial(fallingBlock);
        if (material != Material.AIR
                && material != loadMaterials.nextBlockMaterial
                && material != loadMaterials.blockWaitingMaterial) {
            Location dropLocation = cobweb.getLocation().clone().add(0.5, 0.5, 0.5);
            cobweb.getWorld().dropItemNaturally(
                    dropLocation, BukkitCompat.createFallingBlockDrop(fallingBlock, material));
        }

        Location originalLocation = stateManager.releasedFallingBlockIds.remove(uuid);
        if (originalLocation != null && blockDatabase != null) {
            blockDatabase.removeBlock(originalLocation);
        }

        fallingBlock.remove();
        Bukkit.getScheduler().runTaskLater(plugin, () -> processed.remove(uuid), 100L);
    }
}
