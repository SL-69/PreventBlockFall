package ru.SL_69.Events;

import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.entity.Entity;
import org.bukkit.entity.FallingBlock;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntitySpawnEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.ScoreboardManager;
import org.bukkit.scoreboard.Team;
import org.bukkit.scheduler.BukkitTask;
import ru.SL_69.PreventBlockFall;
import ru.SL_69.Util.BukkitCompat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public class GlowEntity implements Listener {

    private final PreventBlockFall plugin;
    private final String teamPrefix = "PBF" + UUID.randomUUID().toString().replace("-", "").substring(0, 6);
    private final Map<Scoreboard, ScoreboardTeam> scoreboardTeams = new IdentityHashMap<>();
    private final Map<UUID, Entity> trackedEntities = new HashMap<>();
    private final Map<UUID, Boolean> previousGlowStates = new HashMap<>();
    private final BukkitTask cleanupTask;
    private boolean scoreboardUnavailableLogged;
    private int viewDistance;
    private int viewDistanceRefreshTicks;

    /** Создаёт обработчик и запускает очистку, а команды scoreboard инициализирует после включения плагина */
    public GlowEntity(PreventBlockFall plugin) {
        this.plugin = plugin;
        this.viewDistance = BukkitCompat.getServerViewDistance(plugin);

        cleanupTask = Bukkit.getScheduler().runTaskTimer(plugin, this::cleanupInvalidEntities, 20L, 20L);
        Bukkit.getScheduler().runTask(plugin, this::updateOnlineScoreboards);
    }

    /** Включает свечение для новых падающих блоков, появившихся в мире */
    @EventHandler
    public void onFallingBlockSpawn(EntitySpawnEvent event) {
        if (!(event.getEntity() instanceof FallingBlock)) return;
        apply(event.getEntity());
    }

    /** Выключает свечение до того, как сервер удалит приземлившуюся сущность из команды. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFallingBlockLanding(EntityChangeBlockEvent event) {
        Entity entity = event.getEntity();
        if (!(entity instanceof FallingBlock) || !trackedEntities.containsKey(entity.getUniqueId())) return;
        entity.setGlowing(false);
        BukkitCompat.sendEntityMetadataNow(entity, plugin);
    }

    @EventHandler
    public void onPlayerChangedWorld(PlayerChangedWorldEvent event) {
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!plugin.isEnabled()) return;
            Player player = event.getPlayer();
            synchronizeScoreboard(player.getScoreboard());

            int centerX = player.getLocation().getBlockX() >> 4;
            int centerZ = player.getLocation().getBlockZ() >> 4;
            List<Entity> fallingBlocks = new ArrayList<>();
            for (int x = centerX - viewDistance; x <= centerX + viewDistance; x++) {
                for (int z = centerZ - viewDistance; z <= centerZ + viewDistance; z++) {
                    if (player.getWorld().isChunkLoaded(x, z)) {
                        collectFallingBlocks(player.getWorld().getChunkAt(x, z), fallingBlocks);
                    }
                }
            }
            applyFallingBlocks(fallingBlocks);
        });
    }

    @EventHandler
    public void onChunkLoad(ChunkLoadEvent event) {
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (plugin.isEnabled() && event.getChunk().isLoaded()) {
                applyFallingBlocks(event.getChunk());
            }
        });
    }

    private void applyFallingBlocks(Chunk chunk) {
        List<Entity> fallingBlocks = new ArrayList<>();
        collectFallingBlocks(chunk, fallingBlocks);
        applyFallingBlocks(fallingBlocks);
    }

    private void collectFallingBlocks(Chunk chunk, List<Entity> fallingBlocks) {
        for (Entity entity : chunk.getEntities()) {
            if (entity instanceof FallingBlock) fallingBlocks.add(entity);
        }
    }

    private void applyFallingBlocks(Iterable<Entity> entities) {
        List<Entity> fallingBlocks = new ArrayList<>();
        for (Entity entity : entities) {
            if (!(entity instanceof FallingBlock)) continue;
            trackEntity(entity);
            fallingBlocks.add(entity);
        }
        if (fallingBlocks.isEmpty()) return;

        updateOnlineScoreboards();
        for (Entity entity : fallingBlocks) applyGlowToScoreboards(entity);
    }

    /** Назначает падающему блоку цветную команду до включения свечения */
    public void apply(Entity entity) {
        if (!plugin.Glow || !(entity instanceof FallingBlock)) return;

        trackEntity(entity);
        updateOnlineScoreboards();
        applyGlowToScoreboards(entity);
    }

    private void trackEntity(Entity entity) {
        UUID entityId = entity.getUniqueId();
        Entity previousEntity = trackedEntities.put(entityId, entity);
        if (previousEntity == null) previousGlowStates.put(entityId, entity.isGlowing());
    }

    private void applyGlowToScoreboards(Entity entity) {
        for (ScoreboardTeam scoreboardTeam : scoreboardTeams.values()) {
            refreshEntry(scoreboardTeam, entity);
        }
        entity.setGlowing(true);
    }

    /** Удаляет исчезнувшие сущности и их записи из принадлежащих плагину команд. */
    private void cleanupInvalidEntities() {
        if (viewDistanceRefreshTicks-- <= 0) {
            viewDistance = BukkitCompat.getServerViewDistance(plugin);
            viewDistanceRefreshTicks = 4;
        }

        List<Entity> fallingBlocks = new ArrayList<>();
        for (Chunk chunk : BukkitCompat.getLoadedChunksInViewDistance(viewDistance)) {
            for (Entity entity : chunk.getEntities()) {
                if (entity instanceof FallingBlock
                        && trackedEntities.get(entity.getUniqueId()) != entity) {
                    fallingBlocks.add(entity);
                }
            }
        }
        applyFallingBlocks(fallingBlocks);

        updateOnlineScoreboards();
        Iterator<Map.Entry<UUID, Entity>> iterator = trackedEntities.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<UUID, Entity> entry = iterator.next();
            if (!entry.getValue().isValid()) {
                removeEntryFromTeams(entry.getKey());
                previousGlowStates.remove(entry.getKey());
                iterator.remove();
            }
        }
    }

    /** Проверяет основной scoreboard и scoreboards всех игроков, добавляя недостающие команды */
    private void updateOnlineScoreboards() {
        ScoreboardManager manager = Bukkit.getScoreboardManager();
        if (manager == null) {
            if (!scoreboardUnavailableLogged) {
                plugin.getLogger().warning("Scoreboard manager is not available yet; glow setup will retry");
                scoreboardUnavailableLogged = true;
            }
            return;
        }
        scoreboardUnavailableLogged = false;
        ensureTeam(manager.getMainScoreboard());
        for (Player player : Bukkit.getOnlinePlayers()) {
            ensureTeam(player.getScoreboard());
        }
    }

    /** Находит или создаёт команду на scoreboard и применяет к ней цвет и записи сущностей */
    private void ensureTeam(Scoreboard scoreboard) {
        ScoreboardTeam existing = scoreboardTeams.get(scoreboard);
        if (existing != null && existing.isRegistered()) return;
        if (existing != null) scoreboardTeams.remove(scoreboard);

        Team selectedTeam = null;
        String selectedName = null;
        for (int suffix = 0; suffix < 100; suffix++) {
            String name = suffix == 0 ? teamPrefix : teamPrefix + suffix;
            if (scoreboard.getTeam(name) == null) {
                selectedName = name;
                selectedTeam = scoreboard.registerNewTeam(name);
                break;
            }
        }
        if (selectedTeam == null) throw new IllegalStateException("No free scoreboard team for glow color");

        // Свежие версии использую цвет тимы; 1.12 и ниже получают цвет из префикса.
        selectedTeam.setColor(plugin.GlowColor);
        selectedTeam.setPrefix(plugin.GlowColor.toString());
        ScoreboardTeam registeredTeam = new ScoreboardTeam(scoreboard, selectedName, selectedTeam);
        scoreboardTeams.put(scoreboard, registeredTeam);
        for (Map.Entry<UUID, Entity> entry : trackedEntities.entrySet()) {
            if (entry.getValue().isValid()) addEntry(registeredTeam, entry.getValue());
        }
    }

    /** Resends team membership so the client reapplies glow colors after changing worlds. */
    private void synchronizeScoreboard(Scoreboard scoreboard) {
        ensureTeam(scoreboard);
        ScoreboardTeam scoreboardTeam = scoreboardTeams.get(scoreboard);
        if (scoreboardTeam == null || !scoreboardTeam.isRegistered()) return;

        scoreboardTeam.team.setColor(plugin.GlowColor);
        scoreboardTeam.team.setPrefix(plugin.GlowColor.toString());
        for (Entity entity : trackedEntities.values()) {
            if (!entity.isValid()) continue;
            refreshEntry(scoreboardTeam, entity);
        }
    }

    private void refreshEntry(ScoreboardTeam scoreboardTeam, Entity entity) {
        String entry = entity.getUniqueId().toString();
        Team currentTeam = scoreboardTeam.scoreboard.getEntryTeam(entry);
        if (currentTeam != null && scoreboardTeam.name.equals(currentTeam.getName())) {
            scoreboardTeam.team.removeEntry(entry);
            scoreboardTeam.team.addEntry(entry);
        } else {
            addEntry(scoreboardTeam, entity);
        }
    }

    /** Добавляет сущность только в принадлежащую этому экземпляру плагина команду. */
    private void addEntry(ScoreboardTeam scoreboardTeam, Entity entity) {
        String entry = entity.getUniqueId().toString();
        Team currentTeam = scoreboardTeam.scoreboard.getEntryTeam(entry);
        if (currentTeam == null) {
            scoreboardTeam.team.addEntry(entry);
        } else if (!scoreboardTeam.name.equals(currentTeam.getName())) {
            if (isPluginTeam(currentTeam.getName())) {
                currentTeam.removeEntry(entry);
                scoreboardTeam.team.addEntry(entry);
            } else {
                plugin.getLogger().warning(plugin.prefix + " Cannot apply GlowColor to FallingBlock "
                        + entity.getUniqueId() + " on scoreboard: it already belongs to team "
                        + currentTeam.getName());
            }
        }
    }

    /** Проверяет, принадлежит ли имя команды пространству имён команд этого плагина */
    private boolean isPluginTeam(String name) {
        if (!name.startsWith(teamPrefix)) return false;
        for (int i = teamPrefix.length(); i < name.length(); i++) {
            if (!Character.isDigit(name.charAt(i))) return false;
        }
        return true;
    }

    private void removeEntryFromTeams(UUID entityId) {
        String entry = entityId.toString();
        for (ScoreboardTeam scoreboardTeam : scoreboardTeams.values()) {
            if (scoreboardTeam.isRegistered()
                    && scoreboardTeam.team.getEntries().contains(entry)) {
                scoreboardTeam.team.removeEntry(entry);
            }
        }
    }

    /** Отменяет задачу очистки, восстанавливает состояние свечения и удаляет временные команды */
    public void shutdown() {
        cleanupTask.cancel();
        for (Map.Entry<UUID, Entity> entry : trackedEntities.entrySet()) {
            Entity entity = entry.getValue();
            if (entity.isValid()) entity.setGlowing(previousGlowStates.get(entry.getKey()));
            removeEntryFromTeams(entry.getKey());
        }
        trackedEntities.clear();
        previousGlowStates.clear();
        for (ScoreboardTeam scoreboardTeam : scoreboardTeams.values()) {
            if (scoreboardTeam.isRegistered()) {
                if (scoreboardTeam.team.getEntries().isEmpty()) {
                    scoreboardTeam.team.unregister();
                } else {
                    plugin.getLogger().warning("Leaving glow scoreboard team "
                            + scoreboardTeam.name + " registered because it contains unowned entries");
                }
            }
        }
        scoreboardTeams.clear();
    }

    /** Хранит scoreboard, имя и объект команды, чтобы распознавать удалённые или заменённые команды */
    private static final class ScoreboardTeam {
        private final Scoreboard scoreboard;
        private final String name;
        private final Team team;

        /** Создаёт ссылку на команду, зарегистрированную в указанном scoreboard */
        private ScoreboardTeam(Scoreboard scoreboard, String name, Team team) {
            this.scoreboard = scoreboard;
            this.name = name;
            this.team = team;
        }

        /** Возвращает true, если scoreboard всё ещё содержит именно эту команду */
        private boolean isRegistered() {
            Team current = scoreboard.getTeam(name);
            return current != null && name.equals(current.getName());
        }
    }
}
