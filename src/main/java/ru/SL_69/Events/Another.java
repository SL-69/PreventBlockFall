package ru.SL_69.Events;

import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import ru.SL_69.AutoFall.BlockStateManager;

public class Another implements Listener {

    private final BlockStateManager stateManager;
    public Another(BlockStateManager stateManager) {
        this.stateManager = stateManager;
    }

    /**Удаление из ДБ блока когда:
    Устанавливается **/
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        stateManager.removeOurBlock(event.getBlock().getLocation(), "BlockPlace");
    }
    /** Сгорает (хз зачем, но пусть будет) **/
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockBurn(BlockBurnEvent event) {
        stateManager.removeOurBlock(event.getBlock().getLocation(), "BlockBurn");
    }

    /** Исчезает **/
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockFade(BlockFadeEvent event) {
        stateManager.removeOurBlock(event.getBlock().getLocation(), "BlockFade");
    }
}
