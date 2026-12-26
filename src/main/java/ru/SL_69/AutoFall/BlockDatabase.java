package ru.SL_69.AutoFall;

import java.io.File;
import java.sql.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

import org.bukkit.*;
import org.bukkit.plugin.java.JavaPlugin;
import ru.SL_69.Util.BukkitCompat;

public class BlockDatabase {

    public enum BlockState { ACTIVE, WAITING, IN_FLIGHT }

    public static final class SavedBlock {
        private final int blockX;
        private final int blockY;
        private final int blockZ;
        private final Material material;
        private final String blockData;
        private final Material markerMaterial;
        private final BlockState state;
        private final UUID entityId;

        public SavedBlock(int blockX, int blockY, int blockZ, Material material, BlockState state, UUID entityId) {
            this(blockX, blockY, blockZ, material, null, null, state, entityId);
        }

        public SavedBlock(int blockX, int blockY, int blockZ, Material material, String blockData,
                          BlockState state, UUID entityId) {
            this(blockX, blockY, blockZ, material, blockData, null, state, entityId);
        }

        public SavedBlock(int blockX, int blockY, int blockZ, Material material, String blockData,
                          Material markerMaterial, BlockState state, UUID entityId) {
            this.blockX = blockX;
            this.blockY = blockY;
            this.blockZ = blockZ;
            this.material = material;
            this.blockData = blockData;
            this.markerMaterial = markerMaterial;
            this.state = state;
            this.entityId = entityId;
        }

        public Location getLocation(World world) {
            return new Location(world, blockX, blockY, blockZ);
        }

        public Material getMaterial() { return material; }
        public String getBlockData() { return blockData; }
        public Material getMarkerMaterial() { return markerMaterial; }
        public BlockState getState()   { return state; }
        public UUID getEntityId() { return entityId; }
    }

    public static final class BlockMove {
        private final Location oldLocation;
        private final Location newLocation;
        private final Material material;
        private final String blockData;
        private final Material markerMaterial;
        private final BlockState state;

        public BlockMove(Location oldLocation, Location newLocation, Material material,
                         String blockData, BlockState state) {
            this(oldLocation, newLocation, material, blockData, state, null);
        }

        public BlockMove(Location oldLocation, Location newLocation, Material material,
                         String blockData, BlockState state, Material markerMaterial) {
            this.oldLocation = oldLocation;
            this.newLocation = newLocation;
            this.material = material;
            this.blockData = blockData;
            this.state = state;
            this.markerMaterial = markerMaterial;
        }

        public Location getOldLocation() { return oldLocation; }
        public Location getNewLocation() { return newLocation; }
        public Material getMaterial() { return material; }
        public String getBlockData() { return blockData; }
        public Material getMarkerMaterial() { return markerMaterial; }
        public BlockState getState() { return state; }
    }

    public static final class ChunkKey {
        private final String worldName;
        private final int chunkX;
        private final int chunkZ;

        private ChunkKey(String worldName, int chunkX, int chunkZ) {
            this.worldName = worldName;
            this.chunkX = chunkX;
            this.chunkZ = chunkZ;
        }

        public String getWorldName() { return worldName; }
        public int getChunkX() { return chunkX; }
        public int getChunkZ() { return chunkZ; }
    }

    private final JavaPlugin plugin;
    private final String dbPath;
    private Connection connection;

    /** Создаёт менеджер БД и определяет путь к файлу SQLite */
    public BlockDatabase(JavaPlugin plugin) {
        this.plugin = plugin;
        this.dbPath = plugin.getDataFolder().getAbsolutePath() + File.separator + "blocks.db";
    }

    /** Открывает базу SQLite и создаёт таблицу с индексом, если их ещё нет */
    public synchronized void connect() throws SQLException, ClassNotFoundException {
        if (connection != null && !connection.isClosed()) return;
        Class.forName("org.sqlite.JDBC");
        connection = DriverManager.getConnection("jdbc:sqlite:" + dbPath);

        try (Statement stmt = connection.createStatement()) {
            stmt.execute("PRAGMA journal_mode=WAL;");
            stmt.execute("PRAGMA synchronous=NORMAL;");

            stmt.execute(
                    "CREATE TABLE IF NOT EXISTS saved_blocks (" +
                            "  id          INTEGER PRIMARY KEY AUTOINCREMENT," +
                            "  world_name  TEXT    NOT NULL," +
                            "  chunk_x     INTEGER NOT NULL," +
                            "  chunk_z     INTEGER NOT NULL," +
                            "  block_x     INTEGER NOT NULL," +
                            "  block_y     INTEGER NOT NULL," +
                            "  block_z     INTEGER NOT NULL," +
                            "  material    TEXT    NOT NULL," +
                            "  block_data  TEXT," +
                            "  state       TEXT    NOT NULL DEFAULT 'WAITING'," +
                            "  marker_material TEXT," +
                            "  entity_uuid TEXT," +
                            "  UNIQUE(world_name, block_x, block_y, block_z)" +
                            ");"
            );
            boolean hasEntityUuid = false;
            boolean hasBlockData = false;
            boolean hasMarkerMaterial = false;
            boolean hasLegacyDisabledMaterial = false;
            try (ResultSet columns = stmt.executeQuery("PRAGMA table_info(saved_blocks)")) {
                while (columns.next()) {
                    if ("entity_uuid".equalsIgnoreCase(columns.getString("name"))) {
                        hasEntityUuid = true;
                    }
                    if ("block_data".equalsIgnoreCase(columns.getString("name"))) hasBlockData = true;
                    if ("marker_material".equalsIgnoreCase(columns.getString("name"))) hasMarkerMaterial = true;
                    if ("disabled_material".equalsIgnoreCase(columns.getString("name"))) {
                        hasLegacyDisabledMaterial = true;
                    }
                }
            }
            if (!hasEntityUuid) {
                stmt.execute("ALTER TABLE saved_blocks ADD COLUMN entity_uuid TEXT");
            }
            if (!hasBlockData) {
                stmt.execute("ALTER TABLE saved_blocks ADD COLUMN block_data TEXT");
            }
            if (!hasMarkerMaterial) {
                stmt.execute("ALTER TABLE saved_blocks ADD COLUMN marker_material TEXT");
                if (hasLegacyDisabledMaterial) {
                    stmt.execute("UPDATE saved_blocks SET marker_material = disabled_material "
                            + "WHERE marker_material IS NULL");
                }
            }
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_chunk ON saved_blocks(world_name, chunk_x, chunk_z);");
        }
    }

    private final Map<String, Integer> errorCounts = new ConcurrentHashMap<>();

    /** Один раз сообщает об ошибке SQL и периодически пишет о её повторениях. */
    private void logErrorOnce(String context, SQLException e) {
        String key = context + ":" + e.getMessage();
        int n = errorCounts.merge(key, 1, Integer::sum);
        if (n == 1) {
            plugin.getLogger().warning(context + ": " + e.getMessage());
        } else if (n % 100 == 0) {
            plugin.getLogger().warning(context + ": same error occurred " + n + " times");
        }
    }

    /** Сохраняет или заменяет материал и состояние блока в БД */
    public synchronized void saveBlock(Location loc, Material material, BlockState state) {
        saveBlock(loc, material, null, state, null);
    }

    public synchronized void saveBlock(Location loc, Material material, String blockData, BlockState state) {
        saveBlock(loc, material, blockData, state, null, null);
    }

    public synchronized void saveBlock(Location loc, Material material, String blockData,
                                       BlockState state, Material markerMaterial) {
        saveBlock(loc, material, blockData, state, markerMaterial, null);
    }

    /** Сохраняет UUID сущности для восстановления уже выпущенного блока. */
    public synchronized void saveInFlightBlock(Location loc, Material material, UUID entityId) {
        saveInFlightBlock(loc, material, null, entityId);
    }

    public synchronized void saveInFlightBlock(Location loc, Material material, String blockData, UUID entityId) {
        saveBlock(loc, material, blockData, BlockState.IN_FLIGHT, null, entityId);
    }

    /** Loads one persisted block by exact coordinates. */
    public synchronized SavedBlock getSavedBlock(Location location) throws SQLException {
        World world = location.getWorld();
        if (world == null) return null;
        String sql = "SELECT material, block_data, marker_material, state, entity_uuid FROM saved_blocks " +
                "WHERE world_name = ? AND block_x = ? AND block_y = ? AND block_z = ?";
        try (PreparedStatement ps = getConnection().prepareStatement(sql)) {
            ps.setString(1, world.getName());
            ps.setInt(2, location.getBlockX());
            ps.setInt(3, location.getBlockY());
            ps.setInt(4, location.getBlockZ());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                try {
                    Material material = BukkitCompat.matchMaterial(rs.getString("material"));
                    if (material == null) throw new IllegalArgumentException("Unknown material");
                    String rawMarkerMaterial = rs.getString("marker_material");
                    Material markerMaterial = rawMarkerMaterial == null
                            ? null : BukkitCompat.matchMaterial(rawMarkerMaterial);
                    if (rawMarkerMaterial != null && markerMaterial == null) {
                        throw new IllegalArgumentException("Unknown marker material");
                    }
                    BlockState state = BlockState.valueOf(rs.getString("state"));
                    String rawEntityId = rs.getString("entity_uuid");
                    UUID entityId = rawEntityId == null ? null : UUID.fromString(rawEntityId);
                    return new SavedBlock(location.getBlockX(), location.getBlockY(), location.getBlockZ(),
                            material, rs.getString("block_data"), markerMaterial, state, entityId);
                } catch (IllegalArgumentException | NullPointerException e) {
                    removeBlock(location);
                    plugin.getLogger().warning("Removed invalid saved block record at "
                            + world.getName() + ":" + location.getBlockX() + ","
                            + location.getBlockY() + "," + location.getBlockZ());
                    return null;
                }
            }
        }
    }

    /** Moves all records in a piston operation atomically, including chains of adjacent blocks. */
    public synchronized boolean moveBlocks(List<BlockMove> moves) {
        String deleteSql = "DELETE FROM saved_blocks WHERE world_name = ? AND block_x = ? AND block_y = ? AND block_z = ?";
        String insertSql = "INSERT OR REPLACE INTO saved_blocks " +
                "(world_name, chunk_x, chunk_z, block_x, block_y, block_z, material, block_data, state, marker_material, entity_uuid) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NULL)";

        if (moves.isEmpty()) return true;
        try {
            Connection db = getConnection();
            boolean previousAutoCommit = db.getAutoCommit();
            db.setAutoCommit(false);
            try (PreparedStatement delete = db.prepareStatement(deleteSql);
                 PreparedStatement insert = db.prepareStatement(insertSql)) {
                for (BlockMove move : moves) {
                    delete.setString(1, move.oldLocation.getWorld().getName());
                    delete.setInt(2, move.oldLocation.getBlockX());
                    delete.setInt(3, move.oldLocation.getBlockY());
                    delete.setInt(4, move.oldLocation.getBlockZ());
                    delete.addBatch();
                }
                delete.executeBatch();

                for (BlockMove move : moves) {
                    insert.setString(1, move.newLocation.getWorld().getName());
                    insert.setInt(2, move.newLocation.getBlockX() >> 4);
                    insert.setInt(3, move.newLocation.getBlockZ() >> 4);
                    insert.setInt(4, move.newLocation.getBlockX());
                    insert.setInt(5, move.newLocation.getBlockY());
                    insert.setInt(6, move.newLocation.getBlockZ());
                    insert.setString(7, move.material.name());
                    insert.setString(8, move.blockData);
                    insert.setString(9, move.state.name());
                    insert.setString(10, move.markerMaterial == null ? null : move.markerMaterial.name());
                    insert.addBatch();
                }
                insert.executeBatch();
                db.commit();
            } catch (SQLException e) {
                db.rollback();
                throw e;
            } finally {
                db.setAutoCommit(previousAutoCommit);
            }
            return true;
        } catch (SQLException e) {
            logErrorOnce("moveBlock: ", e);
            return false;
        }
    }

    private void saveBlock(Location loc, Material material, String blockData, BlockState state,
                           Material markerMaterial, UUID entityId) {
        String sql = "INSERT OR REPLACE INTO saved_blocks " +
                "(world_name, chunk_x, chunk_z, block_x, block_y, block_z, material, block_data, state, marker_material, entity_uuid) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

        try (PreparedStatement ps = getConnection().prepareStatement(sql)) {
            ps.setString(1, loc.getWorld().getName());
            ps.setInt(2, loc.getBlockX() >> 4);
            ps.setInt(3, loc.getBlockZ() >> 4);
            ps.setInt(4, loc.getBlockX());
            ps.setInt(5, loc.getBlockY());
            ps.setInt(6, loc.getBlockZ());
            ps.setString(7, material.name());
            ps.setString(8, blockData);
            ps.setString(9, state.name());
            ps.setString(10, markerMaterial == null ? null : markerMaterial.name());
            ps.setString(11, entityId == null ? null : entityId.toString());
            ps.executeUpdate();
        } catch (SQLException e) {
            logErrorOnce("saveBlock", e);   // <- вот эта замена
        }
    }

    /** Обновляет сохранённое состояние блока по его координатам. */
    public synchronized void updateState(Location loc, BlockState state) {
        String sql = "UPDATE saved_blocks SET state = ? " +
                "WHERE world_name = ? AND block_x = ? AND block_y = ? AND block_z = ?";
        try (PreparedStatement ps = getConnection().prepareStatement(sql)) {
            ps.setString(1, state.name());
            ps.setString(2, loc.getWorld().getName());
            ps.setInt(3, loc.getBlockX());
            ps.setInt(4, loc.getBlockY());
            ps.setInt(5, loc.getBlockZ());
            ps.executeUpdate();
        } catch (SQLException e) {
            logErrorOnce("updateState: ", e);
        }
    }

    public synchronized void updateState(Location loc, BlockState state, Material markerMaterial) {
        String sql = "UPDATE saved_blocks SET state = ?, marker_material = ? " +
                "WHERE world_name = ? AND block_x = ? AND block_y = ? AND block_z = ?";
        try (PreparedStatement ps = getConnection().prepareStatement(sql)) {
            ps.setString(1, state.name());
            ps.setString(2, markerMaterial == null ? null : markerMaterial.name());
            ps.setString(3, loc.getWorld().getName());
            ps.setInt(4, loc.getBlockX());
            ps.setInt(5, loc.getBlockY());
            ps.setInt(6, loc.getBlockZ());
            ps.executeUpdate();
        } catch (SQLException e) {
            logErrorOnce("updateState: ", e);
        }
    }

    /** Stores the most recent material used to mark a tracked block. */
    public synchronized boolean setMarkerMaterial(Location loc, Material material) {
        String sql = "UPDATE saved_blocks SET marker_material = ? " +
                "WHERE world_name = ? AND block_x = ? AND block_y = ? AND block_z = ?";
        try (PreparedStatement ps = getConnection().prepareStatement(sql)) {
            if (material == null) ps.setNull(1, Types.VARCHAR);
            else ps.setString(1, material.name());
            ps.setString(2, loc.getWorld().getName());
            ps.setInt(3, loc.getBlockX());
            ps.setInt(4, loc.getBlockY());
            ps.setInt(5, loc.getBlockZ());
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            logErrorOnce("setMarkerMaterial: ", e);
            return false;
        }
    }


    /** Удаляет запись о блоке по его кордам */
    public synchronized boolean removeBlock(Location loc) {
        String sql = "DELETE FROM saved_blocks " +
                "WHERE world_name = ? AND block_x = ? AND block_y = ? AND block_z = ?";
        try (PreparedStatement ps = getConnection().prepareStatement(sql)) {
            ps.setString(1, loc.getWorld().getName());
            ps.setInt(2, loc.getBlockX());
            ps.setInt(3, loc.getBlockY());
            ps.setInt(4, loc.getBlockZ());
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            logErrorOnce("removeBlock: ", e);
            return false;
        }
    }

    /** Загружает из БД все записи о блоках указанного чанка */
    public synchronized List<SavedBlock> loadChunkBlocks(String worldName, int chunkX, int chunkZ)
            throws SQLException {
        List<SavedBlock> result = new ArrayList<>();
        List<Long> invalidRowIds = new ArrayList<>();

        String sql = "SELECT id, block_x, block_y, block_z, material, block_data, marker_material, state, entity_uuid FROM saved_blocks " +
                "WHERE world_name = ? AND chunk_x = ? AND chunk_z = ? ORDER BY id ASC";

        try (PreparedStatement ps = getConnection().prepareStatement(sql)) {
            ps.setString(1, worldName);
            ps.setInt(2, chunkX);
            ps.setInt(3, chunkZ);

            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    try {
                        Material material = BukkitCompat.matchMaterial(rs.getString("material"));
                        if (material == null) {
                            throw new IllegalArgumentException("Unknown material in database");
                        }
                        String rawMarkerMaterial = rs.getString("marker_material");
                        Material markerMaterial = rawMarkerMaterial == null
                                ? null : BukkitCompat.matchMaterial(rawMarkerMaterial);
                        if (rawMarkerMaterial != null && markerMaterial == null) {
                            throw new IllegalArgumentException("Unknown marker material in database");
                        }
                        BlockState state = BlockState.valueOf(rs.getString("state"));
                        String rawEntityId = rs.getString("entity_uuid");
                        UUID entityId = rawEntityId == null ? null : UUID.fromString(rawEntityId);
                        result.add(new SavedBlock(
                                rs.getInt("block_x"),
                                rs.getInt("block_y"),
                                rs.getInt("block_z"),
                                material,
                                rs.getString("block_data"),
                                markerMaterial,
                                state,
                                entityId));
                    } catch (IllegalArgumentException | NullPointerException e) {
                        invalidRowIds.add(rs.getLong("id"));
                    }
                }
            }
        } catch (SQLException e) {
            logErrorOnce("loadChunkBlocks: ", e);
            throw e;
        }

        if (!invalidRowIds.isEmpty()) {
            String deleteSql = "DELETE FROM saved_blocks WHERE id = ?";
            try (PreparedStatement ps = getConnection().prepareStatement(deleteSql)) {
                for (Long rowId : invalidRowIds) {
                    ps.setLong(1, rowId);
                    ps.addBatch();
                }
                ps.executeBatch();
            } catch (SQLException e) {
                logErrorOnce("removeInvalidBlocks: ", e);
                throw e;
            }
            plugin.getLogger().warning("Removed " + invalidRowIds.size()
                    + " invalid saved block record(s) for " + worldName + " " + chunkX + "," + chunkZ);
        }
        return result;
    }

    /** Returns the chunks with persisted records, without loading those chunks. */
    public synchronized List<ChunkKey> loadChunkKeys() throws SQLException {
        List<ChunkKey> result = new ArrayList<>();
        String sql = "SELECT DISTINCT world_name, chunk_x, chunk_z FROM saved_blocks";
        try (PreparedStatement ps = getConnection().prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                result.add(new ChunkKey(rs.getString("world_name"),
                        rs.getInt("chunk_x"), rs.getInt("chunk_z")));
            }
        } catch (SQLException e) {
            logErrorOnce("loadChunkKeys: ", e);
            throw e;
        }
        return result;
    }

    /** Удаляет из БД все записи о блоках указанного чанка */
    public synchronized boolean removeChunk(Chunk chunk) {
        String sql = "DELETE FROM saved_blocks WHERE world_name = ? AND chunk_x = ? AND chunk_z = ?";
        try (PreparedStatement ps = getConnection().prepareStatement(sql)) {
            ps.setString(1, chunk.getWorld().getName());
            ps.setInt(2, chunk.getX());
            ps.setInt(3, chunk.getZ());
            ps.executeUpdate();
            return true;
        } catch (SQLException e) {
            logErrorOnce("removeChunk: ", e);
            return false;
        }
    }

    /** Закрывает соединение с SQLite, если оно открыто */
    public synchronized void disconnect() {
        try {
            if (connection != null && !connection.isClosed()) connection.close();
        } catch (SQLException e) {
            logErrorOnce("disconnect: ", e);
        }
    }

    private Connection getConnection() throws SQLException {
        if (connection == null || connection.isClosed()) {
            throw new SQLException("Database is not connected");
        }
        return connection;
    }
}