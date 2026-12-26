package ru.SL_69.Commands;

import org.bukkit.*;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.FallingBlock;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;
import ru.SL_69.AutoFall.BlockStateManager;
import ru.SL_69.AutoFall.LoadMaterials;
import ru.SL_69.PreventBlockFall;
import ru.SL_69.Util.*;

import javax.annotation.Nonnull;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

public class mainCommand implements CommandExecutor {
    private final ColorizeText text = new ColorizeText();
    private final PreventBlockFall plugin;
    private final configLoad plug;
    private final BlockStateManager stateManager;
    private final LoadMaterials loadMaterials;
    private final RegListeners regListeners;


    // cstats state
    private final Map<UUID, BukkitTask> cstatsTasks = new ConcurrentHashMap<>();

    public mainCommand(PreventBlockFall plugin, configLoad plug, BlockStateManager stateManager, LoadMaterials loadMaterials, RegListeners regListeners) {
        this.plugin = plugin;
        this.plug = plug;
        this.stateManager = stateManager;
        this.loadMaterials = loadMaterials;
        this.regListeners = regListeners;
    }

    /** Дефолтное соо. для вызова /pbf или если нет аргументов **/
    private void defaultMessage (@Nonnull CommandSender sender) {
        sendMessage(sender, text.colorizeText("\n\n\n" + plugin.prefix + "\n" +
                "&f&l/reload &7- plugin reload \n" +
                "&f&l/debug &f[stats/cstats] &7- developer mode"));
    }

    private void sendMessage(CommandSender sender, String message) {
        if (!(sender instanceof Player)) message = text.removeConsoleBold(message);
        sender.sendMessage(message);
    }

    @Override
    public boolean onCommand(@Nonnull CommandSender sender, @Nonnull Command command,
                             @Nonnull String s, @Nonnull String[] args) {

        // permission — с return
        if (!sender.hasPermission("pbf.admin")) {
            sendMessage(sender, text.colorizeText(plugin.prefix + " " + plugin.noPerm));
            return true;
        }

        // reload
        if (args.length == 1 && args[0].equalsIgnoreCase("reload")) {
            plug.checkConfig();
            loadMaterials.loadMaterials();
            regListeners.reg();
            cstatsTasks.clear();

            sendMessage(sender, text.colorizeText(plugin.prefix + " " + plugin.cfgReloaded));
            return true;
        }

        // debug-команды
        if (args.length == 2 && args[0].equalsIgnoreCase("debug")) {

            if (!plugin.debug) {
                sendMessage(sender, text.colorizeText(plugin.prefix + " &cDebug disabled. Enable 'debug' in config.yml"));
                return true;
            }

            String mode = args[1].toLowerCase(Locale.ROOT);
                switch (mode) {

                    // stats — world | chunk | Fall | Next | Wait
                    case "stats": {
                        if (plugin.AutoFall) {
                            try {
                                Map<String, int[]> perChunk = new TreeMap<>(); // [next, wait, fall]

                                for (Location l : stateManager.blockMap.keySet())
                                    perChunk.computeIfAbsent(chunkKey(l), x -> new int[3])[0]++;
                                for (Location l : stateManager.WaitblockMap.keySet())
                                    perChunk.computeIfAbsent(chunkKey(l), x -> new int[3])[1]++;

                                for (Map.Entry<Chunk, Set<FallingBlock>> e : stateManager.allEntitiesInRadius.entrySet()) {
                                    Chunk c = e.getKey();
                                    if (c == null || e.getValue() == null) continue;

                                    int f = 0;
                                    for (FallingBlock fb : e.getValue()) {
                                        if (fb.isValid() && !fb.isOnGround()) f++;
                                    }
                                    if (f == 0) continue;
                                    perChunk.computeIfAbsent(chunkKey(c), x -> new int[3])[2] += f;
                                }

                                sendMessage(sender, text.colorizeText("\n\n\n" + plugin.prefix + "&7> &nstats"));
                                //соо. stats
                                sendMessage(sender, text.colorizeText("&7Count: &f" + plugin.getLimit()
                                        + " &7| NextFallTime: &f" + plugin.NextFallTime + " ticks"
                                        + " &7| AutoFall: &f" + plugin.AutoFall + "\n" +
                                        " \n" +
                                        "&7- - - - - - - - - - - - - - - - - - - \n" +
                                        "&f&lWorld &7| &lChunk &8| &a&lFall &8| &e&lNext &8| &c&lWait &7|\n" +
                                        "&7- - - - - - - - - - - - - - - - - - -"));

                                if (perChunk.isEmpty()) {
                                    sendMessage(sender, text.colorizeText("&7  (empty)"));
                                } else { //соо. stats
                                    perChunk.forEach((k, v) -> sendMessage(sender, text.colorizeText(
                                            "&f" + k + " &8| &a" + v[2] + " &8| &e" + v[0] + " &8| &c" + v[1])));
                                }
                            } catch (RuntimeException e) {
                                plugin.getLogger().log(Level.SEVERE, plugin.prefix + " [Stats] Error", e);
                                sendMessage(sender, text.colorizeText(plugin.prefix + " &cStats error: " + e.getMessage()
                                        + " (see console for details)"));
                            }
                        } else {
                            sendMessage(sender, text.colorizeText(plugin.prefix + " &cStats disabled. Enable 'AutoFall' in config.yml"));
                        }
                        break;
                    }

                    // тот же stats, только в текущем чанке и actionbar
                    case "cstats": {
                        if (plugin.AutoFall) {
                            if (!(sender instanceof Player)) {
                                sendMessage(sender, text.colorizeText(plugin.prefix + " &cOnly for players"));
                                return true;
                            }
                            Player p = (Player) sender;
                            UUID id = p.getUniqueId();

                            if (cstatsTasks.containsKey(id)) {
                                // ─────────── ВЫКЛЮЧЕНИЕ ───────────
                                BukkitTask t = cstatsTasks.remove(id);
                                if (t != null) t.cancel();
                                BukkitCompat.sendActionBar(p, "");
                                sendMessage(p, text.colorizeText(plugin.prefix + "&7 CStats &cdisabled"));

                            } else {
                                // ─────────── ВКЛЮЧЕНИЕ ───────────
                                // 0L — старт сразу, 10L — каждые 10 тиков (0.5 сек)
                                BukkitTask task = Bukkit.getScheduler().runTaskTimer(plugin,
                                        () -> updateCStats(p), 0L, 10L);
                                cstatsTasks.put(id, task);
                                sendMessage(p, text.colorizeText(plugin.prefix + "&7 CStats &aenabled"));
                            }
                        } else {
                            sendMessage(sender, text.colorizeText(plugin.prefix + " &cCStats disabled. Enable 'AutoFall' in config.yml"));
                        }
                        return true;
                    }

                    default: {
                        defaultMessage(sender);
                        }
                    }
                return true;
            }
            //в любом случае (/pbf)
            defaultMessage(sender);
            return true;
    }

    /** Обновление actionbar для одного игрока **/
    private void updateCStats(Player p) {
        if (!p.isOnline()) {
            BukkitTask t = cstatsTasks.remove(p.getUniqueId());
            if (t != null) t.cancel();
            return;
        }

        Chunk chunk = p.getLocation().getChunk();

        // Fall — сущности в полёте в чанке игрока
        int fall = fallEntityChunk(chunk, stateManager);

        // Next/Wait — по реальному типу блока (устойчиво к FAWE/stale)
        Map<Location, Material> active = stateManager.cbBlock.get(chunk);
        Map<Location, Material> waiting = stateManager.WaitCBBlock.get(chunk);
        int next = getNext(active, loadMaterials.nextBlockMaterial);
        int wait = getNext(waiting, loadMaterials.blockWaitingMaterial);

        String raw = "&a&lFall: &a" + fall
                + " &8| &e&lNext: &e" + next
                + " &8| &c&lWait: &c" + wait;

        // Всегда отправляем — actionbar не затухнет
        BukkitCompat.sendActionBar(p, ChatColor.translateAlternateColorCodes('&', raw));
    }

    /** Считает блоки в карте, только если в мире ещё находится ожидаемый материал. */
    private int getNext(Map<Location, Material> trackedBlocks, Material marker) {
        if (trackedBlocks == null) return 0;

        int count = 0;
        for (Map.Entry<Location, Material> entry : trackedBlocks.entrySet()) {
            Location location = entry.getKey();
            if (!location.isChunkLoaded()) continue;

            Material expected = plugin.BlocksHighlight ? marker : entry.getValue();
            if (location.getBlock().getType() == expected) count++;
        }
        return count;
    }

    /** Считает действующие сущности FallingBlock в указанном чанке. */
    public static int fallEntityChunk(Chunk chunk, BlockStateManager stateManager) {
        int fall = 0;
        Set<FallingBlock> fset = stateManager.allEntitiesInRadius.get(chunk);
        if (fset != null) {
            for (FallingBlock fb : fset) {
                if (fb.isValid() && !fb.isOnGround()) fall++;
            }
        }
        return fall;
    }

    /** Делает ключ мира и чанка по координатам без загрузки чанка */
    private String chunkKey(Location l) {
        World w = l.getWorld();
        String name = w == null ? "?" : w.getName();
        return name + " &8| &7" + (l.getBlockX() >> 4) + "," + (l.getBlockZ() >> 4);
    }

    /** Делает ключ мира и координат загруженного чанка */
    private String chunkKey(Chunk chunk) {
        return chunk.getWorld().getName() + " &8| &7" + chunk.getX() + "," + chunk.getZ();
    }

}