package com.server.worldentry;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.WorldBorder;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

public final class WorldEntryPlugin extends JavaPlugin implements Listener {
    private final Random random = new Random();
    private final Map<UUID, Location> lastLocations = new HashMap<>();
    // Only players initialized through /survivaljoin have a saved survival return point.
    private final Set<UUID> initializedPlayers = new HashSet<>();

    private File locationsFile;
    private YamlConfiguration locations;
    private World survivalWorld;
    private String worldName;
    private int attempts;
    private int borderMargin;
    private BukkitTask saveTask;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        worldName = getConfig().getString("world", "world");
        attempts = Math.max(1, getConfig().getInt("spawn.attempts", 100));
        borderMargin = Math.max(0, getConfig().getInt("spawn.border-margin", 32));
        survivalWorld = Bukkit.getWorld(worldName);
        if (survivalWorld == null) {
            getLogger().severe("World '" + worldName + "' is not loaded. Portal joins will fail until it is loaded.");
        }

        locationsFile = new File(getDataFolder(), "locations.yml");
        if (!getDataFolder().exists() && !getDataFolder().mkdirs()) {
            getLogger().severe("Could not create plugin data folder.");
        }
        locations = YamlConfiguration.loadConfiguration(locationsFile);
        loadLocations();

        Bukkit.getPluginManager().registerEvents(this, this);
        long period = Math.max(10, getConfig().getLong("storage.save-interval-seconds", 30)) * 20L;
        saveTask = Bukkit.getScheduler().runTaskTimer(this, this::saveOnlinePlayers, period, period);
        getLogger().info("WorldEntry enabled for world '" + worldName + "'. World border is not modified by this plugin.");
    }

    @Override
    public void onDisable() {
        saveOnlinePlayers();
        saveLocations();
        if (saveTask != null) saveTask.cancel();
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!command.getName().equalsIgnoreCase("survivaljoin")) return false;
        if (!sender.hasPermission("worldentry.join")) {
            sender.sendMessage("§cУ тебя нет прав на эту команду.");
            return true;
        }
        if (args.length != 1) {
            sender.sendMessage("§cИспользование: /survivaljoin <игрок>");
            return true;
        }

        Player target = Bukkit.getPlayerExact(args[0]);
        if (target == null) {
            sender.sendMessage("§cИгрок не найден или не в сети.");
            return true;
        }
        if (survivalWorld == null) survivalWorld = Bukkit.getWorld(worldName);
        if (survivalWorld == null) {
            sender.sendMessage("§cМир " + worldName + " не загружен.");
            return true;
        }

        UUID playerId = target.getUniqueId();
        Location destination = lastLocations.get(playerId);
        if (initializedPlayers.contains(playerId) && destination != null
                && destination.getWorld() != null && destination.getWorld().equals(survivalWorld)) {
            target.teleport(destination);
            sender.sendMessage("§aИгрок " + target.getName() + " возвращён на последнюю позицию.");
            return true;
        }

        Location spawn = findRandomSafeLocation(survivalWorld);
        if (spawn == null) {
            sender.sendMessage("§cНе удалось найти безопасное место. Проверьте границу мира и генерацию территории.");
            return true;
        }
        target.teleport(spawn);
        lastLocations.put(playerId, spawn.clone());
        initializedPlayers.add(playerId);
        saveLocations();
        sender.sendMessage("§aИгрок " + target.getName() + " отправлен на случайную точку.");
        return true;
    }

    /**
     * Death rule for the survival world:
     * - If the player has EssentialsX home named "home", respawn there.
     * - Otherwise respawn at the lobby spawn and erase the saved survival return point.
     * Reflection is used deliberately so EssentialsX is not bundled into this plugin
     * and Maven does not need to resolve the EssentialsX artifact to build WorldEntry.
     */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onRespawn(PlayerRespawnEvent event) {
        Player player = event.getPlayer();
        if (survivalWorld == null || !player.getWorld().equals(survivalWorld)) return;

        Location home = getEssentialsHome(player);
        UUID playerId = player.getUniqueId();

        if (home != null && home.getWorld() != null) {
            event.setRespawnLocation(home.clone());
            if (home.getWorld().equals(survivalWorld)) {
                lastLocations.put(playerId, home.clone());
                initializedPlayers.add(playerId);
            } else {
                // A home in another world is a valid respawn destination, but not a survival return point.
                clearSavedLocation(playerId);
            }
            saveLocations();
            getLogger().info("Player " + player.getName() + " will respawn at their EssentialsX home.");
            return;
        }

        World lobby = Bukkit.getWorld("lobby");
        if (lobby != null) {
            event.setRespawnLocation(lobby.getSpawnLocation());
        } else {
            getLogger().severe("Lobby world is not loaded; cannot send " + player.getName() + " there after death.");
        }
        clearSavedLocation(playerId);
        saveLocations();
    }

    private Location getEssentialsHome(Player player) {
        Plugin essentials = Bukkit.getPluginManager().getPlugin("Essentials");
        if (essentials == null || !essentials.isEnabled()) {
            getLogger().warning("EssentialsX is not enabled; treating " + player.getName() + " as having no home.");
            return null;
        }
        try {
            Method getUser = essentials.getClass().getMethod("getUser", Player.class);
            Object user = getUser.invoke(essentials, player);
            if (user == null) return null;

            Method hasHome = user.getClass().getMethod("hasHome", String.class);
            boolean exists = (Boolean) hasHome.invoke(user, "home");
            if (!exists) return null;

            Method getHome = user.getClass().getMethod("getHome", String.class);
            Object result = getHome.invoke(user, "home");
            return result instanceof Location location ? location : null;
        } catch (ReflectiveOperationException | ClassCastException exception) {
            getLogger().severe("Could not read EssentialsX home for " + player.getName() + ": " + exception.getMessage());
            return null;
        }
    }

    private void clearSavedLocation(UUID playerId) {
        lastLocations.remove(playerId);
        initializedPlayers.remove(playerId);
        if (locations != null) locations.set("players." + playerId, null);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        Location from = event.getFrom();
        Location to = event.getTo();
        UUID playerId = event.getPlayer().getUniqueId();
        if (initializedPlayers.contains(playerId)
                && from.getWorld() != null && from.getWorld().equals(survivalWorld)
                && (to == null || to.getWorld() == null || !to.getWorld().equals(survivalWorld))) {
            lastLocations.put(playerId, from.clone());
            saveLocations();
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        if (initializedPlayers.contains(player.getUniqueId()) && player.getWorld().equals(survivalWorld)) {
            lastLocations.put(player.getUniqueId(), player.getLocation().clone());
            saveLocations();
        }
    }

    private void saveOnlinePlayers() {
        if (survivalWorld == null) return;
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (initializedPlayers.contains(player.getUniqueId()) && player.getWorld().equals(survivalWorld)) {
                lastLocations.put(player.getUniqueId(), player.getLocation().clone());
            }
        }
        saveLocations();
    }

    private Location findRandomSafeLocation(World world) {
        WorldBorder border = world.getWorldBorder();
        double half = border.getSize() / 2.0 - borderMargin;
        if (half <= 0) half = border.getSize() / 2.0 - 1;
        if (half <= 0) return null;

        double centerX = border.getCenter().getX();
        double centerZ = border.getCenter().getZ();
        for (int i = 0; i < attempts; i++) {
            int x = (int) Math.floor(centerX - half + random.nextDouble() * half * 2.0);
            int z = (int) Math.floor(centerZ - half + random.nextDouble() * half * 2.0);
            if (!border.isInside(new Location(world, x + 0.5, world.getMinHeight(), z + 0.5))) continue;

            Block ground = world.getHighestBlockAt(x, z);
            Block feet = ground.getRelative(0, 1, 0);
            Block head = ground.getRelative(0, 2, 0);
            if (!isSafeGround(ground) || !feet.isPassable() || !head.isPassable()) continue;
            return new Location(world, x + 0.5, ground.getY() + 1.0, z + 0.5,
                    random.nextFloat() * 360.0f, 0.0f);
        }
        return null;
    }

    private boolean isSafeGround(Block block) {
        Material type = block.getType();
        return type.isSolid() && type != Material.MAGMA_BLOCK && type != Material.CACTUS
                && type != Material.CAMPFIRE && type != Material.SOUL_CAMPFIRE
                && type != Material.FIRE && type != Material.SOUL_FIRE
                && type != Material.LAVA && type != Material.WATER
                && type != Material.SWEET_BERRY_BUSH;
    }

    private void loadLocations() {
        ConfigurationSection section = locations.getConfigurationSection("players");
        if (section == null) return;
        for (String key : section.getKeys(false)) {
            try {
                UUID uuid = UUID.fromString(key);
                String path = "players." + key + ".";
                String savedWorldName = locations.getString(path + "world", worldName);
                World world = Bukkit.getWorld(savedWorldName);
                if (world == null) continue;
                Location location = new Location(world,
                        locations.getDouble(path + "x"), locations.getDouble(path + "y"), locations.getDouble(path + "z"),
                        (float) locations.getDouble(path + "yaw"), (float) locations.getDouble(path + "pitch"));
                lastLocations.put(uuid, location);
                initializedPlayers.add(uuid);
            } catch (IllegalArgumentException ignored) {
                getLogger().warning("Invalid UUID in locations.yml: " + key);
            }
        }
    }

    private void saveLocations() {
        if (locations == null) return;
        // Rebuild this section from the in-memory map so deleted locations stay deleted after restart.
        locations.set("players", null);
        for (Map.Entry<UUID, Location> entry : lastLocations.entrySet()) {
            Location loc = entry.getValue();
            if (loc == null || loc.getWorld() == null) continue;
            String path = "players." + entry.getKey() + ".";
            locations.set(path + "world", loc.getWorld().getName());
            locations.set(path + "x", loc.getX());
            locations.set(path + "y", loc.getY());
            locations.set(path + "z", loc.getZ());
            locations.set(path + "yaw", loc.getYaw());
            locations.set(path + "pitch", loc.getPitch());
        }
        try {
            locations.save(locationsFile);
        } catch (IOException exception) {
            getLogger().severe("Could not save locations.yml: " + exception.getMessage());
        }
    }
}
