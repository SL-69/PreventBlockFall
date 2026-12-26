package ru.SL_69.Events;

import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import ru.SL_69.AutoFall.BlockStateManager;
import ru.SL_69.AutoFall.LoadMaterials;
import ru.SL_69.Util.BukkitCompat;

public class BlockBreak implements Listener {

    private final BlockStateManager stateManager;
    private final LoadMaterials loadMaterials;
    public BlockBreak(BlockStateManager stateManager, LoadMaterials loadMaterials) {
        this.stateManager = stateManager;
        this.loadMaterials = loadMaterials;
    }

    //Дроп ориг. блока из режима highlight
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onCancelledBlockBreak(BlockBreakEvent event) {

        Block block = event.getBlock();
        if (!block.isEmpty()) {
            Location loc = block.getLocation();
            if (loc.isChunkLoaded()) {
                Chunk chunk = loc.getChunk();

                // Сначала смотрим, есть ли запись в кэше
                Material original = stateManager.getOurBlockMaterial(loc, chunk);
                if (original == null) return;  // не наш блок

                //  Определяем ожидаемый маркер для этого блока
                Material expectedMarker = stateManager.blockMap.containsKey(loc) ? loadMaterials.nextBlockMaterial : loadMaterials.blockWaitingMaterial;
                Material currentType = block.getType();

                // Валидно если: маркер ИЛИ оригинал (highlight выкл)
                if (currentType != expectedMarker && currentType != original) {
                    // Блок заменён (FAWE, взрыв, /setblock) — запись устарела
                    stateManager.removeOurBlock(loc, "StaleBreak");
                    return;
                }

                // Отменяем ванильный дроп, дропаем оригинал

                event.setCancelled(true);
                String originalData = stateManager.originalBlockData.get(loc);
                block.setType(Material.AIR);

                World world = block.getWorld();
                world.dropItemNaturally(loc.clone().add(0.5, 0.5, 0.5),
                        BukkitCompat.createBlockDrop(original, originalData));

                stateManager.removeOurBlock(loc, "PlayerBreak");
            }
        }
    }
}
