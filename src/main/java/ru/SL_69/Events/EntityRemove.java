package ru.SL_69.Events;

import com.destroystokyo.paper.event.entity.EntityRemoveFromWorldEvent;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.FallingBlock;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import ru.SL_69.PreventBlockFall;
import ru.SL_69.Scheduler.FallScheduler;

public class EntityRemove implements Listener {

    private final PreventBlockFall plugin;
    private final FallScheduler fallScheduler;

    public EntityRemove(PreventBlockFall plugin, FallScheduler fallScheduler) {
        this.plugin = plugin;
        this.fallScheduler = fallScheduler;
    }

    /** Обновляет учёт сущностей и очередь после удаления FallingBlock из мира. */
    @EventHandler
    public void onEntityRemove(EntityRemoveFromWorldEvent event) {
        if (plugin.AutoFall) {
            Entity e = event.getEntity();
            if (!(e instanceof FallingBlock)) return;

            Location loc = e.getLocation();
            World w = loc.getWorld();
            if (w == null) return;

            int cx = loc.getBlockX() >> 4;
            int cz = loc.getBlockZ() >> 4;
            if (!w.isChunkLoaded(cx, cz)) return;

            Chunk chunk = w.getChunkAt(cx, cz);

            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                if (chunk.isLoaded()) {
                    fallScheduler.updateEntities();
                    fallScheduler.promoteFromChunk(chunk);
                }
            }, 1L);
        }
    }
}
