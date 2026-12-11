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
import org.bukkit.event.player.PlayerRespawnEvent;
import com.earth2me.essentials.Essentials;
import com.earth2me.essentials.User;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.util.Random;
import java.util.UUID;

public final class WorldEntryPlugin extends JavaPlugin implements Listener {
    private final Random random = new Random();
    private final java.util.Map<UUID, Location> lastLocations = new java.util.HashMap<>();
    // Only players who have entered through /survivaljoin may have their
    // survival position saved. This prevents the world's ordinary spawn
    // from being mistaken for a player's first-entry location.
    private final java.util.Set<UUID> initializedPlayers = new java.util.HashSet<>();
    private File locationsFile;
    private YamlConfiguration locations;
    private World survivalWorld;
    private Essentials essentials;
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
        org.bukkit.plugin.Plugin essentialsPlugin = Bukkit.getPluginManager().getPlugin("Essentials");
        if (essentialsPlugin instanceof Essentials) {
            essentials = (Essentials) essentialsPlugin;
            getLogger().info("EssentialsX integration enabled.");
        } else {
            getLogger().warning("EssentialsX was not found. Death-home handling will be unavailable.");
        }
        if (survivalWorld == null) {
            getLogger().severe("World '" + worldName + "' is not loaded. Plugin will remain enabled, but portal joins will fail until it is loaded.");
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

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        Location from = event.getFrom();
        Location to = event.getTo();
        if (initializedPlayers.contains(event.getPlayer().getUniqueId())
                && from.getWorld() != null && from.getWorld().equals(survivalWorld)
                && (to == null || to.getWorld() == null || !to.getWorld().equals(survivalWorld))) {
            lastLocations.put(event.getPlayer().getUniqueId(), from.clone());
            saveLocations();
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onRespawn(PlayerRespawnEvent event) {
        Player player = event.getPlayer();
        if (survivalWorld == null || !player.getWorld().equals(survivalWorld)) return;

        UUID playerId = player.getUniqueId();
        Location home = null;
        if (essentials != null) {
            try {
                User user = essentials.getUser(player);
                if (user != null && user.hasHome("home")) {
                    home = user.getHome("home");
                }
            } catch (Exception exception) {
                getLogger().warning("Could not read default home for " + player.getName() + ": " + exception.getMessage());
            }
        }

        if (home != null && home.getWorld() != null) {
            event.setRespawnLocation(home);
            if (home.getWorld().equals(survivalWorld)) {
                lastLocations.put(playerId, home.clone());
                initializedPlayers.add(playerId);
                saveLocations();
            } else {
                clearSavedLocation(playerId);
            }
            player.sendMessage("§aПосле смерти ты возродишься у своего основного дома.");
            return;
        }

        World lobby = Bukkit.getWorld("lobby");
        if (lobby != null) {
            event.setRespawnLocation(lobby.getSpawnLocation());
            clearSavedLocation(playerId);
            player.sendMessage("§eУ тебя нет основного дома. Ты возродился в лобби.");
        } else {
            getLogger().warning("Lobby world is not loaded; cannot send " + player.getName() + " there after death.");
            clearSavedLocation(playerId);
        }
    }

    private void clearSavedLocation(UUID playerId) {
        lastLocations.remove(playerId);
        initializedPlayers.remove(playerId);
        if (locations != null) {
            locations.set("players." + playerId, null);
            saveLocations();
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        if (initializedPlayers.contains(player.getUniqueId())
                && player.getWorld().equals(survivalWorld)) {
            lastLocations.put(player.getUniqueId(), player.getLocation().clone());
            saveLocations();
        }
    }

    private void saveOnlinePlayers() {
        if (survivalWorld == null) return;
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (initializedPlayers.contains(player.getUniqueId())
                    && player.getWorld().equals(survivalWorld)) {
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
        if (!type.isSolid() || type == Material.MAGMA_BLOCK || type == Material.CACTUS
                || type == Material.CAMPFIRE || type == Material.SOUL_CAMPFIRE
                || type == Material.FIRE || type == Material.SOUL_FIRE
                || type == Material.LAVA || type == Material.WATER
                || type == Material.SWEET_BERRY_BUSH) return false;
        return true;
    }

    private void loadLocations() {
        ConfigurationSection section = locations.getConfigurationSection("players");
        if (section == null) return;
        for (String key : section.getKeys(false)) {
            try {
                UUID uuid = UUID.fromString(key);
                String path = "players." + key + ".";
                World world = Bukkit.getWorld(locations.getString(path + "world", worldName));
                if (world == null || !world.getName().equals(worldName)) continue;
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
        for (java.util.Map.Entry<UUID, Location> entry : lastLocations.entrySet()) {
            Location loc = entry.getValue();
            if (loc == null || loc.getWorld() == null || !loc.getWorld().getName().equals(worldName)) continue;
            String path = "players." + entry.getKey() + ".";
            locations.set(path + "world", worldName);
            locations.set(path + "x", loc.getX());
            locations.set(path + "y", loc.getY());
            locations.set(path + "z", loc.getZ());
            locations.set(path + "yaw", loc.getYaw());
            locations.set(path + "pitch", loc.getPitch());
        }
        try {
            locations.save(locationsFile);
        } catch (IOException e) {
            getLogger().severe("Could not save locations.yml: " + e.getMessage());
        }
    }
}
