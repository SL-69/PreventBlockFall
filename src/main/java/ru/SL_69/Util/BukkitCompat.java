package ru.SL_69.Util;

import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.FallingBlock;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.Properties;
import java.util.Collection;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Изолирует вызовы Bukkit API, различающиеся между версиями сервера. */
public final class BukkitCompat {

    private static boolean legacyMetadataWarningLogged;
    private static boolean legacyTickWarningLogged;
    private static boolean viewDistanceWarningLogged;
    private static boolean blockDataWarningLogged;
    private static boolean legacyGravityWarningLogged;
    private static final Pattern BUKKIT_VERSION_PATTERN = Pattern.compile("^(\\d+)\\.(\\d+)");

    private BukkitCompat() {
    }

    /** Проверяет паутину под именами материалов до и после 1.13. */
    public static boolean isCobweb(Material material) {
        String name = material.name();
        return "COBWEB".equals(name) || "WEB".equals(name);
    }

    /** Разрешает COBWEB/WEB независимо от версии Bukkit. */
    public static Material matchMaterial(String name) {
        if (name == null) return null;

        String normalized = name.toUpperCase(Locale.ROOT);
        try {
            return Material.valueOf(normalized);
        } catch (IllegalArgumentException ignored) {
            String alias = "COBWEB".equals(normalized) ? "WEB"
                    : "WEB".equals(normalized) ? "COBWEB" : null;
            if (alias == null) return null;
            try {
                return Material.valueOf(alias);
            } catch (IllegalArgumentException unavailableAlias) {
                return null;
            }

        }
    }

    /** Returns the server's configured chunk view distance, including legacy server.properties. */
    public static int getServerViewDistance(Plugin plugin) {
        try {
            Method method = Bukkit.getServer().getClass().getMethod("getViewDistance");
            Object value = invoke(method, Bukkit.getServer());
            if (value instanceof Number && ((Number) value).intValue() > 0) {
                return ((Number) value).intValue();
            }
        } catch (NoSuchMethodException ignored) {
            // Legacy Bukkit API exposes the value only through server.properties.
        }

        Properties properties = new Properties();
        File serverProperties = new File("server.properties");
        try (FileInputStream input = new FileInputStream(serverProperties)) {
            properties.load(input);
            int configuredDistance = Integer.parseInt(properties.getProperty("view-distance", "10"));
            if (configuredDistance > 0) return configuredDistance;
        } catch (IOException | NumberFormatException e) {
            if (!viewDistanceWarningLogged) {
                plugin.getLogger().warning("Could not read the server view distance; using 10 chunks: "
                        + e.getMessage());
                viewDistanceWarningLogged = true;
            }
        }
        return 10;
    }

    /** Returns only currently loaded chunks inside at least one online player's view distance. */
    public static Set<Chunk> getLoadedChunksInViewDistance(int viewDistance) {
        Map<World, Set<Long>> visibleChunks = new IdentityHashMap<>();
        for (Player player : Bukkit.getOnlinePlayers()) {
            Location location = player.getLocation();
            World world = location.getWorld();
            if (world == null) continue;

            Set<Long> chunkKeys = visibleChunks.computeIfAbsent(world, ignored -> new HashSet<>());
            int playerChunkX = location.getBlockX() >> 4;
            int playerChunkZ = location.getBlockZ() >> 4;
            for (int x = playerChunkX - viewDistance; x <= playerChunkX + viewDistance; x++) {
                for (int z = playerChunkZ - viewDistance; z <= playerChunkZ + viewDistance; z++) {
                    if (world.isChunkLoaded(x, z)) {
                        chunkKeys.add((((long) x) << 32) | (z & 0xffffffffL));
                    }
                }
            }
        }

        Set<Chunk> visibleChunksSet = new LinkedHashSet<>();
        for (Map.Entry<World, Set<Long>> entry : visibleChunks.entrySet()) {
            World world = entry.getKey();
            for (long chunkKey : entry.getValue()) {
                int chunkX = (int) (chunkKey >> 32);
                int chunkZ = (int) chunkKey;
                if (world.isChunkLoaded(chunkX, chunkZ)) {
                    visibleChunksSet.add(world.getChunkAt(chunkX, chunkZ));
                }
            }
        }
        return visibleChunksSet;
    }

    /** Получает материал FallingBlock через старый или новый API. */
    public static Material getFallingBlockMaterial(FallingBlock fallingBlock) {
        try {
            Class<?> blockDataType = Class.forName("org.bukkit.block.data.BlockData");
            Object blockData = invoke(FallingBlock.class.getMethod("getBlockData"), fallingBlock);
            return (Material) invoke(blockDataType.getMethod("getMaterial"), blockData);
        } catch (ClassNotFoundException | NoSuchMethodException e) {
            try {
                return (Material) invoke(FallingBlock.class.getMethod("getMaterial"), fallingBlock);
            } catch (NoSuchMethodException legacyApiMissing) {
                throw new IllegalStateException("Server has no compatible FallingBlock material API", legacyApiMissing);
            }
        }
    }

    /** Creates the matching item stack for legacy block variants when that API is available. */
    public static ItemStack createFallingBlockDrop(FallingBlock fallingBlock, Material material) {
        return createBlockDrop(material, getFallingBlockData(fallingBlock));
    }

    /** Creates an item stack while retaining legacy material data when supported. */
    public static ItemStack createBlockDrop(Material material, String blockData) {
        if (blockData != null && blockData.startsWith("legacy:")) {
            try {
                Constructor<ItemStack> constructor = ItemStack.class.getConstructor(
                        Material.class, int.class, short.class, Byte.class);
                return constructor.newInstance(
                        material, 1, (short) 0, Byte.valueOf(parseLegacyData(blockData)));
            } catch (ReflectiveOperationException e) {
                warnBlockDataFallback("Could not preserve legacy FallingBlock item data: " + e.getMessage());
            }
        }
        return new ItemStack(material);
    }

    /** Serializes block state using BlockData when available and legacy data on 1.12. */
    public static String getBlockData(Block block) {
        return getBlockData(block, false);
    }

    /** Serializes FallingBlock state without linking against post-1.12 API classes. */
    public static String getFallingBlockData(FallingBlock fallingBlock) {
        return getBlockData(fallingBlock, true);
    }

    private static String getBlockData(Object block, boolean fallingBlock) {
        try {
            Class<?> blockDataType = Class.forName("org.bukkit.block.data.BlockData");
            Class<?> owner = fallingBlock ? FallingBlock.class : Block.class;
            Object blockData = invoke(owner.getMethod("getBlockData"), block);
            return (String) invoke(blockDataType.getMethod("getAsString"), blockData);
        } catch (ClassNotFoundException | NoSuchMethodException e) {
            try {
                Class<?> owner = fallingBlock ? FallingBlock.class : Block.class;
                Method dataMethod;
                try {
                    dataMethod = owner.getMethod(fallingBlock ? "getBlockData" : "getData");
                } catch (NoSuchMethodException ignored) {
                    dataMethod = owner.getMethod("getData");
                }
                Object rawData = invoke(dataMethod, block);
                return "legacy:" + ((Number) rawData).intValue();
            } catch (NoSuchMethodException legacyApiMissing) {
                throw new IllegalStateException("Server has no compatible block data API", legacyApiMissing);
            }
        }
    }

    /** Создаёт FallingBlock через BlockData на новых серверах или старые Material/data на 1.12. */
    public static FallingBlock spawnFallingBlock(World world, Location location, Material material) {
        return spawnFallingBlock(world, location, material, null);
    }

    /** Creates a FallingBlock while retaining the serialized block state when supported. */
    public static FallingBlock spawnFallingBlock(World world, Location location, Material material,
                                                 String serializedData) {
        try {
            Class<?> blockDataType = Class.forName("org.bukkit.block.data.BlockData");
            Object blockData;
            if (serializedData != null && !serializedData.startsWith("legacy:")) {
                try {
                    blockData = invoke(
                            Bukkit.class.getMethod("createBlockData", String.class), null, serializedData);
                } catch (IllegalArgumentException | IllegalStateException e) {
                    warnBlockDataFallback("Could not parse saved block data '" + serializedData
                            + "'; using default data: " + e.getMessage());
                    blockData = invoke(Material.class.getMethod("createBlockData"), material);
                }
            } else {
                blockData = invoke(Material.class.getMethod("createBlockData"), material);
            }
            Method spawnMethod = World.class.getMethod("spawnFallingBlock", Location.class, blockDataType);
            return (FallingBlock) invoke(spawnMethod, world, location, blockData);
        } catch (ClassNotFoundException | NoSuchMethodException e) {
            try {
                Method spawnMethod = World.class.getMethod(
                        "spawnFallingBlock", Location.class, Material.class, byte.class);
                byte data;
                try {
                    data = parseLegacyData(serializedData);
                    if (serializedData != null && !serializedData.startsWith("legacy:")) {
                        warnBlockDataFallback("Saved modern block data cannot be mapped to legacy data; "
                                + "using default data");
                    }
                } catch (IllegalArgumentException invalidData) {
                    warnBlockDataFallback(invalidData.getMessage());
                    data = 0;
                }
                return (FallingBlock) invoke(spawnMethod, world, location, material, data);
            } catch (NoSuchMethodException legacyApiMissing) {
                throw new IllegalStateException("Server has no compatible spawnFallingBlock API", legacyApiMissing);
            }
        }
    }

    public static void applyBlockData(Block block, String serializedData, boolean applyPhysics, Plugin plugin) {
        if (serializedData == null) return;

        try {
            if (serializedData.startsWith("legacy:")) {
                Method setData = Block.class.getMethod("setData", byte.class, boolean.class);
                invoke(setData, block, parseLegacyData(serializedData), false);
                return;
            }
            Class<?> blockDataType = Class.forName("org.bukkit.block.data.BlockData");
            Object blockData = invoke(Bukkit.class.getMethod("createBlockData", String.class),
                    null, serializedData);
            invoke(Block.class.getMethod("setBlockData", blockDataType, boolean.class),
                    block, blockData, applyPhysics);
        } catch (ClassNotFoundException | NoSuchMethodException | IllegalArgumentException | IllegalStateException e) {
            if (!blockDataWarningLogged) {
                plugin.getLogger().warning("Could not apply saved block data '" + serializedData
                        + "'; restored the material with default data: " + e.getMessage());
                blockDataWarningLogged = true;
            }
        }
    }

    private static void warnBlockDataFallback(String message) {
        if (blockDataWarningLogged) return;
        Bukkit.getLogger().warning(message);
        blockDataWarningLogged = true;
    }

    private static byte parseLegacyData(String serializedData) {
        if (serializedData == null || !serializedData.startsWith("legacy:")) return 0;
        try {
            return (byte) Integer.parseInt(serializedData.substring("legacy:".length()));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid legacy block data: " + serializedData, e);
        }
    }

    /** Ищет сущность по UUID через Bukkit API без перебора всех загруженных чанков. */
    public static Entity getEntity(UUID id) {
        try {
            return (Entity) invoke(Bukkit.class.getMethod("getEntity", UUID.class), null, id);
        } catch (NoSuchMethodException e) {
            return null;
        }
    }

    /** Удаляет отложенные физические тики позиции на Paper/Spigot 1.12.2. */
    public static int clearPendingBlockTicks(Location location, Plugin plugin) {
        String version = serverVersion();
        if (!"v1_12_R1".equals(version)) return 0;

        try {
            Object worldHandle = invoke(location.getWorld().getClass().getMethod("getHandle"), location.getWorld());
            int removed = 0;
            boolean foundTickSet = false;
            for (Class<?> type = worldHandle.getClass(); type != null; type = type.getSuperclass()) {
                for (Field field : type.getDeclaredFields()) {
                    String fieldName = field.getName();
                    String genericType = field.getGenericType().getTypeName();
                    if (!fieldName.contains("pendingTickListEntries")
                            && !genericType.contains("NextTickListEntry")) continue;
                    field.setAccessible(true);
                    Object value = field.get(worldHandle);
                    if (!(value instanceof Collection<?>)) continue;
                    foundTickSet = true;

                    Iterator<?> iterator = ((Collection<?>) value).iterator();
                    while (iterator.hasNext()) {
                        if (isTickAtLocation(iterator.next(), location)) {
                            iterator.remove();
                            removed++;
                        }
                    }
                }
            }
            if (!foundTickSet) throw new NoSuchFieldException("pending block tick collections");
            return removed;
        } catch (ReflectiveOperationException | RuntimeException e) {
            if (!legacyTickWarningLogged) {
                plugin.getLogger().warning("Could not clear pending block ticks on 1.12.2: "
                        + e.getMessage());
                legacyTickWarningLogged = true;
            }
            return -1;
        }
    }

    private static boolean isTickAtLocation(Object tick, Location location)
            throws ReflectiveOperationException {
        for (Class<?> type = tick.getClass(); type != null; type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (!field.getType().getSimpleName().contains("BlockPosition")) continue;
                field.setAccessible(true);
                Object position = field.get(tick);
                if (position == null) continue;

                int x = readBlockPositionCoordinate(position, "getX", "u");
                int y = readBlockPositionCoordinate(position, "getY", "v");
                int z = readBlockPositionCoordinate(position, "getZ", "w");
                return x == location.getBlockX() && y == location.getBlockY()
                        && z == location.getBlockZ();
            }
        }
        return false;
    }

    private static int readBlockPositionCoordinate(Object position, String getter, String legacyGetter)
            throws ReflectiveOperationException {
        Method method;
        try {
            method = position.getClass().getMethod(getter);
        } catch (NoSuchMethodException ignored) {
            method = position.getClass().getMethod(legacyGetter);
        }
        return ((Number) invoke(method, position)).intValue();
    }

    private static String serverVersion() {
        String packageName = Bukkit.getServer().getClass().getPackage().getName();
        int separator = packageName.lastIndexOf('.');
        return separator < 0 ? "" : packageName.substring(separator + 1);
    }

    public static boolean isBefore113() {
        Matcher matcher = BUKKIT_VERSION_PATTERN.matcher(Bukkit.getBukkitVersion());
        if (!matcher.find()) return false;

        int major = Integer.parseInt(matcher.group(1));
        int minor = Integer.parseInt(matcher.group(2));
        return major < 1 || (major == 1 && minor < 13);
    }

    /** Detects gravity behavior through Bukkit where available and the legacy NMS block class otherwise. */
    public static boolean hasGravity(Material material, Plugin plugin) {
        try {
            Method method = Material.class.getMethod("hasGravity");
            return Boolean.TRUE.equals(invoke(method, material));
        } catch (NoSuchMethodException legacyApi) {
            return hasLegacyGravity(material, plugin);
        }
    }

    private static boolean hasLegacyGravity(Material material, Plugin plugin) {
        String version = serverVersion();
        try {
            Class<?> craftMagicNumbers = Class.forName(
                    "org.bukkit.craftbukkit." + version + ".util.CraftMagicNumbers");
            Method getBlock = craftMagicNumbers.getMethod("getBlock", Material.class);
            Object target = null;
            if (!Modifier.isStatic(getBlock.getModifiers())) {
                Constructor<?> constructor = craftMagicNumbers.getDeclaredConstructor();
                constructor.setAccessible(true);
                target = constructor.newInstance();
            }
            Object block = invoke(getBlock, target, material);
            Class<?> fallingBlock = Class.forName("net.minecraft.server." + version + ".BlockFalling");
            return block != null && fallingBlock.isAssignableFrom(block.getClass());
        } catch (ReflectiveOperationException | RuntimeException e) {
            if (!legacyGravityWarningLogged) {
                plugin.getLogger().warning("Could not detect gravity behavior for material "
                        + material + " on legacy server: " + e.getMessage());
                legacyGravityWarningLogged = true;
            }
            return false;
        }
    }

    /** Отправляет action bar через доступный на сервере Bukkit/Bungee API. */
    public static void sendActionBar(Player player, String message) {
        try {
            invoke(player.getClass().getMethod("sendActionBar", String.class), player, message);
            return;
        } catch (NoSuchMethodException ignored) {
            sendLegacyActionBar(player, message);
        }
    }

    /** Немедленно отправляет обновлённые метаданные сущности клиентам на Paper 1.12.2. */
    public static void sendEntityMetadataNow(Entity entity, Plugin plugin) {
        String packageName = Bukkit.getServer().getClass().getPackage().getName();
        int separator = packageName.lastIndexOf('.');
        String version = separator < 0 ? "" : packageName.substring(separator + 1);
        if (!"v1_12_R1".equals(version)) return;

        try {
            Object handle = entity.getClass().getMethod("getHandle").invoke(entity);
            Object watcher = handle.getClass().getMethod("getDataWatcher").invoke(handle);
            String nmsPackage = "net.minecraft.server." + version + ".";
            Class<?> packetType = Class.forName(nmsPackage + "PacketPlayOutEntityMetadata");
            Class<?> watcherType = Class.forName(nmsPackage + "DataWatcher");
            Constructor<?> packetConstructor = packetType.getConstructor(
                    int.class, watcherType, boolean.class);
            Object packet = packetConstructor.newInstance(entity.getEntityId(), watcher, true);

            for (Player viewer : entity.getWorld().getPlayers()) {
                Object viewerHandle = viewer.getClass().getMethod("getHandle").invoke(viewer);
                Field connectionField = findField(viewerHandle.getClass(), "playerConnection");
                connectionField.setAccessible(true);
                Object connection = connectionField.get(viewerHandle);
                Method sendPacket = null;
                for (Method method : connection.getClass().getMethods()) {
                    if (method.getName().equals("sendPacket")
                            && method.getParameterTypes().length == 1
                            && method.getParameterTypes()[0].isInstance(packet)) {
                        sendPacket = method;
                        break;
                    }
                }
                if (sendPacket == null) throw new NoSuchMethodException("PlayerConnection.sendPacket");
                sendPacket.invoke(connection, packet);
            }
        } catch (ReflectiveOperationException e) {
            if (!legacyMetadataWarningLogged) {
                plugin.getLogger().warning("Could not immediately sync entity metadata on 1.12.2: "
                        + e.getMessage());
                legacyMetadataWarningLogged = true;
            }
        }
    }

    private static Field findField(Class<?> type, String name) throws NoSuchFieldException {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            try {
                return current.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
                // Continue through the inheritance chain.
            }
        }
        throw new NoSuchFieldException(name);
    }

    private static void sendLegacyActionBar(Player player, String message) {
        try {
            Object spigot = invoke(player.getClass().getMethod("spigot"), player);
            Class<?> messageType = Class.forName("net.md_5.bungee.api.ChatMessageType");
            Class<?> baseComponentType = Class.forName("net.md_5.bungee.api.chat.BaseComponent");
            Class<?> textComponentType = Class.forName("net.md_5.bungee.api.chat.TextComponent");
            Object actionBar = messageType.getField("ACTION_BAR").get(null);
            Object components = invoke(textComponentType.getMethod("fromLegacyText", String.class), null, message);
            Class<?> componentArrayType = java.lang.reflect.Array.newInstance(baseComponentType, 0).getClass();
            Method sendMessage = spigot.getClass().getMethod("sendMessage", messageType, componentArrayType);
            invoke(sendMessage, spigot, actionBar, components);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Server has no compatible action bar API", e);
        }
    }

    private static Object invoke(Method method, Object target, Object... args) {
        try {
            return method.invoke(target, args);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("Cannot access server API method " + method.getName(), e);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException) throw (RuntimeException) cause;
            if (cause instanceof Error) throw (Error) cause;
            throw new IllegalStateException("Server API method failed: " + method.getName(), cause);
        }
    }
}
