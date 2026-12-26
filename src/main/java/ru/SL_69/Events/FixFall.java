package ru.SL_69.Events;

import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.FallingBlock;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import ru.SL_69.AutoFall.BlockDatabase;
import ru.SL_69.PreventBlockFall;
import ru.SL_69.AutoFall.BlockStateManager;
import ru.SL_69.AutoFall.LoadMaterials;
import ru.SL_69.Scheduler.FallScheduler;
import ru.SL_69.Util.BukkitCompat;

public class FixFall implements Listener {

    private final PreventBlockFall plugin;
    private final BlockStateManager stateManager;
    private final LoadMaterials loadMaterials;
    private final FallScheduler fallScheduler;
    private final BlockDatabase blockDatabase;

    public FixFall(PreventBlockFall plugin, BlockStateManager stateManager, LoadMaterials loadMaterials, FallScheduler fallScheduler, BlockDatabase blockDatabase) {
        this.plugin = plugin;
        this.stateManager = stateManager;
        this.loadMaterials = loadMaterials;
        this.fallScheduler = fallScheduler;
        this.blockDatabase = blockDatabase;
    }

    /** AutoFall обработчик с учётом лимитирования отменяет падение "лишних" FallingBlock */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void fixFall(EntityChangeBlockEvent event) {
        if (!(event.getEntity() instanceof FallingBlock)) return;

        // Это наш released блок приземлился - удаляем IN_FLIGHT из БД
        if (stateManager.releasedFallingBlockIds
                .containsKey(event.getEntity().getUniqueId())) {
            Location origLoc = stateManager.releasedFallingBlockIds.remove(event.getEntity().getUniqueId());
            if (origLoc != null) {
                blockDatabase.removeBlock(origLoc);
            }
            return;
        }

        if (!plugin.AutoFall) return;

        Chunk chunk = event.getEntity().getChunk();
        if (!chunk.isLoaded()) return;

        FallingBlock fb = (FallingBlock) event.getEntity();
        Block block = event.getBlock();
        Location loc = block.getLocation();

        Material material = BukkitCompat.getFallingBlockMaterial(fb);
        if (material == loadMaterials.nextBlockMaterial || material == loadMaterials.blockWaitingMaterial) return;

        int activeInChunk = stateManager.getActiveCountInChunk(chunk);

        event.setCancelled(true);

        if (activeInChunk < plugin.getLimit()
                && !stateManager.hasWaitingInChunk(chunk)) {
                stateManager.registerActive(loc, material, BukkitCompat.getFallingBlockData(fb), chunk);
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                if (chunk.isLoaded()) {
                    fallScheduler.scheduleActiveRelease(loc, chunk);
                }
            }, 1L);
        } else {
            stateManager.registerWaiting(loc, material, BukkitCompat.getFallingBlockData(fb), chunk);
        }
    }
}
