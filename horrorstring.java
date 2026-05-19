package com.slibertius.horrorstring;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Monster;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.world.TimeSkipEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.metadata.FixedMetadataValue;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Vector;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public class HorrorString extends JavaPlugin implements Listener, TabExecutor {

    // Core flags
    private boolean horrorActive = false;
    private int nightCounter = 0;

    // Managers
    private final CooldownManager cooldownManager = new CooldownManager();
    private final CorruptionManager corruptionManager = new CorruptionManager();
    private final MinionTracker minionTracker = new MinionTracker();
    private final AdminManager adminManager = new AdminManager();

    // Horror entity
    private HorrorEntity horrorEntity;

    @Override
    public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);

        // Register commands with this as executor
        Objects.requireNonNull(getCommand("string")).setExecutor(this);
        Objects.requireNonNull(getCommand("horrorstart")).setExecutor(this);
        Objects.requireNonNull(getCommand("horrorstop")).setExecutor(this);
        Objects.requireNonNull(getCommand("horror")).setExecutor(this);

        // Also tab complete
        Objects.requireNonNull(getCommand("horror")).setTabCompleter(this);

        // Periodic corruption tick
        new BukkitRunnable() {
            @Override
            public void run() {
                if (!horrorActive || horrorEntity == null || !horrorEntity.isValid()) return;
                horrorEntity.tickCorruption();
            }
        }.runTaskTimer(this, 20L * 5, 20L * 5); // every 5 seconds

        getLogger().info("HorrorString enabled.");
    }

    @Override
    public void onDisable() {
        if (horrorEntity != null) {
            horrorEntity.remove();
        }
        corruptionManager.restoreAll();
        getLogger().info("HorrorString disabled.");
    }

    // ------------------------------------------------------------
    // Commands
    // ------------------------------------------------------------

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String cmd = command.getName().toLowerCase(Locale.ROOT);

        switch (cmd) {
            case "string":
                return handleStringCommand(sender);
            case "horrorstart":
                return handleHorrorStart(sender);
            case "horrorstop":
                return handleHorrorStop(sender);
            case "horror":
                return handleHorrorAdmin(sender, args);
            default:
                return false;
        }
    }

    private boolean handleStringCommand(CommandSender sender) {
        if (!(sender instanceof Player)) {
            sender.sendMessage(ChatColor.RED + "Players only.");
            return true;
        }
        Player player = (Player) sender;

        if (!player.hasPermission("horrorstring.string")) {
            player.sendMessage(ChatColor.RED + "You lack permission.");
            return true;
        }

        long cooldownMillis = 3L * 60L * 1000L; // 3 minutes
        if (!cooldownManager.canUse(player.getUniqueId(), cooldownMillis)) {
            long remaining = cooldownManager.getRemaining(player.getUniqueId(), cooldownMillis) / 1000L;
            player.sendMessage(ChatColor.RED + "You must wait " + remaining + "s before using /string again.");
            return true;
        }

        int filled = 0;
        ItemStack stack = new ItemStack(Material.STRING, 64);
        for (int i = 0; i < player.getInventory().getSize(); i++) {
            ItemStack current = player.getInventory().getItem(i);
            if (current == null || current.getType() == Material.AIR) {
                player.getInventory().setItem(i, stack.clone());
                filled++;
            }
        }

        if (filled == 0) {
            player.sendMessage(ChatColor.YELLOW + "No empty slots to fill.");
        } else {
            cooldownManager.markUsed(player.getUniqueId());
            player.sendMessage(ChatColor.GREEN + "Filled " + filled + " slots with string.");
            player.playSound(player.getLocation(), Sound.BLOCK_WOOL_PLACE, 1f, 0.8f);
        }
        return true;
    }

    private boolean handleHorrorStart(CommandSender sender) {
        if (!sender.hasPermission("horrorstring.horror.start")) {
            sender.sendMessage(ChatColor.RED + "You lack permission.");
            return true;
        }

        if (horrorActive) {
            sender.sendMessage(ChatColor.YELLOW + "Horror event is already active.");
            return true;
        }

        horrorActive = true;
        sender.sendMessage(ChatColor.DARK_PURPLE + "Horror event will start at the next night...");
        scheduleSpawnAtNextNight();
        return true;
    }

    private boolean handleHorrorStop(CommandSender sender) {
        if (!sender.hasPermission("horrorstring.horror.stop")) {
            sender.sendMessage(ChatColor.RED + "You lack permission.");
            return true;
        }

        if (!horrorActive) {
            sender.sendMessage(ChatColor.YELLOW + "Horror event is not active.");
            return true;
        }

        horrorActive = false;
        if (horrorEntity != null) {
            horrorEntity.remove();
            horrorEntity = null;
        }
        corruptionManager.restoreAll();
        sender.sendMessage(ChatColor.GREEN + "Horror event stopped and corruption reverted.");
        return true;
    }

    private boolean handleHorrorAdmin(CommandSender sender, String[] args) {
        if (!sender.hasPermission("horrorstring.horror.admin")) {
            sender.sendMessage(ChatColor.RED + "You lack permission.");
            return true;
        }

        if (args.length != 2) {
            sender.sendMessage(ChatColor.YELLOW + "Usage: /horror <add|remove> <player>");
            return true;
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        String targetName = args[1];

        Player target = Bukkit.getPlayerExact(targetName);
        UUID uuid;
        if (target != null) {
            uuid = target.getUniqueId();
        } else {
            // Offline support: use name as key in this simple version
            uuid = UUID.nameUUIDFromBytes(("OfflinePlayer:" + targetName).getBytes());
        }

        if (sub.equals("add")) {
            adminManager.addAdmin(uuid);
            sender.sendMessage(ChatColor.GREEN + "Added " + targetName + " as horror admin.");
        } else if (sub.equals("remove")) {
            adminManager.removeAdmin(uuid);
            sender.sendMessage(ChatColor.GREEN + "Removed " + targetName + " from horror admins.");
        } else {
            sender.sendMessage(ChatColor.YELLOW + "Usage: /horror <add|remove> <player>");
        }
        return true;
    }

    // ------------------------------------------------------------
    // Tab completion for /horror
    // ------------------------------------------------------------

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!command.getName().equalsIgnoreCase("horror")) return Collections.emptyList();

        if (args.length == 1) {
            return Arrays.asList("add", "remove");
        }
        if (args.length == 2) {
            List<String> names = new ArrayList<>();
            for (Player p : Bukkit.getOnlinePlayers()) {
                names.add(p.getName());
            }
            return names;
        }
        return Collections.emptyList();
    }

    // ------------------------------------------------------------
    // Event listeners
    // ------------------------------------------------------------

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        minionTracker.initPlayer(player.getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerMove(PlayerMoveEvent event) {
        if (!horrorActive || horrorEntity == null || !horrorEntity.isValid()) return;

        Player player = event.getPlayer();
        if (player.getGameMode() == GameMode.SPECTATOR) return;

        if (isLookingAt(player, horrorEntity.getLocation(), 0.98)) {
            World world = player.getWorld();
            long time = world.getTime();
            boolean isDay = time < 12000L;

            if (isDay) {
                horrorEntity.jumpscare(player);
            } else {
                horrorEntity.teleportAway();
            }
        }
    }

    @EventHandler
    public void onTimeSkip(TimeSkipEvent event) {
        if (event.getSkipReason() != TimeSkipEvent.SkipReason.NIGHT_SKIP
                && event.getSkipReason() != TimeSkipEvent.SkipReason.CUSTOM) {
            return;
        }

        World world = event.getWorld();
        long newTime = world.getTime() + event.getSkipAmount();

        // Detect entering night (simple heuristic)
        if (world.getTime() < 13000L && newTime >= 13000L) {
            nightCounter++;
            if (horrorActive) {
                spawnOrRelocateHorror(world);
                if (nightCounter % 10 == 0 && horrorEntity != null) {
                    horrorEntity.spawnMinions();
                }
            }
        }
    }

    @EventHandler
    public void onEntityDeath(EntityDeathEvent event) {
        Entity entity = event.getEntity();
        if (entity.hasMetadata("horror_minion")) {
            UUID killerId = null;
            if (entity instanceof LivingEntity living) {
                Player killer = living.getKiller();
            }

            if (killerId != null) {
                minionTracker.incrementKills(killerId);
            }
        }
    }

    // ------------------------------------------------------------
    // Horror entity lifecycle
    // ------------------------------------------------------------

    private void scheduleSpawnAtNextNight() {
        new BukkitRunnable() {
            @Override
            public void run() {
                if (!horrorActive) {
                    cancel();
                    return;
                }
                for (World world : Bukkit.getWorlds()) {
                    long time = world.getTime();
                    if (time >= 13000L && time <= 23000L) {
                        spawnOrRelocateHorror(world);
                        cancel();
                        return;
                    }
                }
            }
        }.runTaskTimer(this, 20L, 20L * 30);
    }

    private void spawnOrRelocateHorror(World world) {
        if (!horrorActive) return;

        Location spawnLoc = findSpawnLocation(world);
        if (spawnLoc == null) return;

        if (horrorEntity == null || !horrorEntity.isValid()) {
            horrorEntity = new HorrorEntity(this, spawnLoc, corruptionManager);
        } else {
            horrorEntity.teleport(spawnLoc);
        }

        broadcastToAll(ChatColor.DARK_PURPLE + "" + ChatColor.BOLD +
                "You feel something watching you in the dark...");
    }

    private Location findSpawnLocation(World world) {
        List<Player> players = world.getPlayers();
        if (players.isEmpty()) return null;

        Player base = players.get(new Random().nextInt(players.size()));
        Location baseLoc = base.getLocation();

        Random random = new Random();
        for (int i = 0; i < 20; i++) {
            double dx = (random.nextDouble() - 0.5) * 60;
            double dz = (random.nextDouble() - 0.5) * 60;
            Location candidate = baseLoc.clone().add(dx, 0, dz);
            int y = world.getHighestBlockYAt(candidate);
            candidate.setY(y + 1);
            if (candidate.getBlock().getType().isAir()) {
                return candidate;
            }
        }
        return baseLoc.clone().add(0, 5, 0);
    }

    // ------------------------------------------------------------
    // Utility methods
    // ------------------------------------------------------------

    private boolean isLookingAt(Player player, Location target, double thresholdDot) {
        Location eye = player.getEyeLocation();
        Vector toTarget = target.toVector().subtract(eye.toVector()).normalize();
        Vector direction = eye.getDirection().normalize();
        double dot = direction.dot(toTarget);
        return dot >= thresholdDot;
    }

    private void broadcastToAll(String msg) {
        for (Player p : Bukkit.getOnlinePlayers()) {
            p.sendMessage(msg);
        }
    }

    // ------------------------------------------------------------
    // Inner classes: Cooldowns, corruption, entity, minions, admins
    // ------------------------------------------------------------

    private static class CooldownManager {
        private final Map<UUID, Long> lastUse = new ConcurrentHashMap<>();

        public boolean canUse(UUID uuid, long cooldownMillis) {
            Long last = lastUse.get(uuid);
            if (last == null) return true;
            return System.currentTimeMillis() - last >= cooldownMillis;
        }

        public long getRemaining(UUID uuid, long cooldownMillis) {
            Long last = lastUse.get(uuid);
            if (last == null) return 0L;
            long elapsed = System.currentTimeMillis() - last;
            return Math.max(0L, cooldownMillis - elapsed);
        }

        public void markUsed(UUID uuid) {
            lastUse.put(uuid, System.currentTimeMillis());
        }
    }

    private static class CorruptionManager {
        private final Map<Location, Material> corrupted = new HashMap<>();

        public void corruptArea(Location center, int radius, int count) {
            World world = center.getWorld();
            if (world == null) return;

            Random random = new Random();
            for (int i = 0; i < count; i++) {
                int dx = random.nextInt(radius * 2 + 1) - radius;
                int dz = random.nextInt(radius * 2 + 1) - radius;
                Location loc = center.clone().add(dx, 0, dz);
                int y = world.getHighestBlockYAt(loc);
                loc.setY(y);

                Material type = loc.getBlock().getType();
                if (type == Material.AIR || type == Material.BEDROCK) continue;

                if (!corrupted.containsKey(loc)) {
                    corrupted.put(loc.clone(), type);
                }

                Material newType;
                switch (random.nextInt(4)) {
                    case 0:
                        newType = Material.CRACKED_STONE_BRICKS;
                        break;
                    case 1:
                        newType = Material.COBWEB;
                        break;
                    case 2:
                        newType = Material.BLACK_CONCRETE;
                        break;
                    default:
                        newType = Material.SOUL_SAND;
                        break;
                }
                loc.getBlock().setType(newType);
                world.spawnParticle(Particle.LARGE_SMOKE, loc.clone().add(0.5, 0.5, 0.5), 5, 0.2, 0.2, 0.2, 0.01);
            }
        }

        public void restoreAll() {
            for (Map.Entry<Location, Material> entry : corrupted.entrySet()) {
                Location loc = entry.getKey();
                Material original = entry.getValue();
                if (loc.getWorld() != null) {
                    loc.getBlock().setType(original);
                }
            }
            corrupted.clear();
        }
    }

    private static class HorrorEntity {
        private final HorrorString plugin;
        private final CorruptionManager corruptionManager;
        private ArmorStand stand;

        public HorrorEntity(HorrorString plugin, Location spawn, CorruptionManager corruptionManager) {
            this.plugin = plugin;
            this.corruptionManager = corruptionManager;
            spawn(spawn);
        }

        private void spawn(Location loc) {
            World world = loc.getWorld();
            if (world == null) return;

            stand = world.spawn(loc, ArmorStand.class, as -> {
                as.setInvisible(true);
                as.setMarker(true);
                as.setGravity(false);
                as.setCustomNameVisible(false);
                as.setMetadata("horror_entity", new FixedMetadataValue(plugin, true));
            });

            world.playSound(loc, Sound.ENTITY_ENDERMAN_STARE, 1f, 0.3f);
            world.spawnParticle(Particle.PORTAL, loc, 50, 0.5, 1, 0.5, 0.1);
        }

        public boolean isValid() {
            return stand != null && !stand.isDead();
        }

        public Location getLocation() {
            return stand != null ? stand.getLocation() : null;
        }

        public void teleport(Location loc) {
            if (!isValid()) return;
            stand.teleport(loc);
            World world = loc.getWorld();
            if (world != null) {
                world.playSound(loc, Sound.ENTITY_ENDERMAN_TELEPORT, 1f, 0.4f);
                world.spawnParticle(Particle.PORTAL, loc, 40, 0.5, 1, 0.5, 0.1);
            }
        }

        public void teleportAway() {
            if (!isValid()) return;
            Location current = stand.getLocation();
            World world = current.getWorld();
            if (world == null) return;

            Random random = new Random();
            double dx = (random.nextDouble() - 0.5) * 60;
            double dz = (random.nextDouble() - 0.5) * 60;
            Location target = current.clone().add(dx, 0, dz);
            int y = world.getHighestBlockYAt(target);
            target.setY(y + 1);

            teleport(target);
        }

        public void jumpscare(Player player) {
            if (!isValid()) return;
            Location loc = player.getLocation();

            player.addPotionEffect(new PotionEffect(PotionEffectType.BLINDNESS, 20, 1, false, false, false));
            player.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 40, 4, false, false, false));

            player.playSound(loc, Sound.ENTITY_ELDER_GUARDIAN_CURSE, 1f, 0.5f);
            player.playSound(loc, Sound.ENTITY_ENDERMAN_SCREAM, 1f, 0.2f);

            loc.getWorld().spawnParticle(Particle.LARGE_SMOKE, loc, 40, 0.5, 1, 0.5, 0.01);
            loc.getWorld().spawnParticle(Particle.WITCH, loc, 60, 0.5, 1, 0.5, 0.01);

            // Fake entity behind player
            Location behind = loc.clone().add(player.getLocation().getDirection().multiply(-1)).add(0, 0.5, 0);
            ArmorStand fake = loc.getWorld().spawn(behind, ArmorStand.class, as -> {
                as.setInvisible(false);
                as.setMarker(true);
                as.setGravity(false);
                as.setCustomName(ChatColor.DARK_PURPLE + "" + ChatColor.BOLD + "???");
                as.setCustomNameVisible(true);
                as.setMetadata("horror_fake", new FixedMetadataValue(plugin, true));
            });

            new BukkitRunnable() {
                @Override
                public void run() {
                    fake.remove();
                }
            }.runTaskLater(plugin, 10L);
        }

        public void tickCorruption() {
            if (!isValid()) return;
            Location loc = stand.getLocation();
            corruptionManager.corruptArea(loc, 6, 4);
        }

        public void spawnMinions() {
            if (!isValid()) return;
            Location center = stand.getLocation();
            World world = center.getWorld();
            if (world == null) return;

            Random random = new Random();
            int count = 3 + random.nextInt(4); // 3–6

            for (int i = 0; i < count; i++) {
                double angle = 2 * Math.PI * i / count;
                double dx = Math.cos(angle) * 4;
                double dz = Math.sin(angle) * 4;
                Location spawn = center.clone().add(dx, 0, dz);
                int y = world.getHighestBlockYAt(spawn);
                spawn.setY(y + 1);

                LivingEntity minion = (LivingEntity) world.spawnEntity(spawn, EntityType.ZOMBIE);
                minion.setCustomName(ChatColor.DARK_PURPLE + "Glitched Minion");
                minion.setCustomNameVisible(true);
                minion.setMetadata("horror_minion", new FixedMetadataValue(plugin, true));
                minion.getAttribute(Attribute.GENERIC_MAX_HEALTH).setBaseValue(40.0);
                minion.setHealth(40.0);
                minion.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, 20 * 60 * 5, 1));
                minion.addPotionEffect(new PotionEffect(PotionEffectType.STRENGTH, 20 * 60 * 5, 0));
                world.spawnParticle(Particle.PORTAL, spawn, 30, 0.5, 1, 0.5, 0.1);
                world.playSound(spawn, Sound.ENTITY_ZOMBIE_VILLAGER_CONVERTED, 1f, 0.5f);
            }
        }

        public void remove() {
            if (stand != null && !stand.isDead()) {
                stand.remove();
            }
        }
    }

    private static class MinionTracker {
        private final Map<UUID, Integer> kills = new HashMap<>();

        public void initPlayer(UUID uuid) {
            kills.putIfAbsent(uuid, 0);
        }

        public void incrementKills(UUID uuid) {
            kills.put(uuid, kills.getOrDefault(uuid, 0) + 1);
        }

        public int getKills(UUID uuid) {
            return kills.getOrDefault(uuid, 0);
        }
    }

    private static class AdminManager {
        private final Set<UUID> admins = new HashSet<>();

        public void addAdmin(UUID uuid) {
            admins.add(uuid);
        }

        public void removeAdmin(UUID uuid) {
            admins.remove(uuid);
        }

        public boolean isAdmin(UUID uuid) {
            return admins.contains(uuid);
        }
    }
}
