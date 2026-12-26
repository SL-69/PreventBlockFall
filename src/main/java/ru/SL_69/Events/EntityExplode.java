package ru.SL_69.Events;

import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import ru.SL_69.PreventBlockFall;
import ru.SL_69.AutoFall.BlockStateManager;
import ru.SL_69.Util.BukkitCompat;

import java.util.Iterator;
import java.util.List;

public class EntityExplode implements Listener {

    private final PreventBlockFall plugin;
    private final BlockStateManager stateManager;

    /** Создаёт обработчики взрывов с доступом к данным отслеживаемых блоков. */
    public EntityExplode(PreventBlockFall plugin, BlockStateManager stateManager) {
        this.plugin = plugin;
        this.stateManager = stateManager;
    }

    /** Фикс бага на получение индикаторного блока **/
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        handleExplosion(event.blockList(), event.getYield(), "BlockExplode");
    }

    /** Обрабатывает взрыв, вызванный сущностью, сохраняя исходный дроп блоков */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        handleExplosion(event.blockList(), event.getYield(), "EntityExplode");
    }

    /** Удаляет управляемые плагином блоки из листа и дропает исходный материал */
    private void handleExplosion(List<Block> blocks, float dropChance, String reason) {
        Iterator<Block> it = blocks.iterator();
        while (it.hasNext()) {
            Block b = it.next();
            Location loc = b.getLocation();
            Chunk chunk = loc.getChunk();

            Material original = stateManager.getOurBlockMaterial(loc, chunk);
            if (original == null) continue; // Обычные блоки обрабатываются ванилью.

            it.remove();
            String originalData = stateManager.originalBlockData.get(loc);
            b.setType(Material.AIR, false);
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (Math.random() <= dropChance) {
                    b.getWorld().dropItemNaturally(
                            loc.clone().add(0.5, 0.5, 0.5),
                            BukkitCompat.createBlockDrop(original, originalData));
                }
            });

            stateManager.removeOurBlock(loc, reason);
        }
    }
}
