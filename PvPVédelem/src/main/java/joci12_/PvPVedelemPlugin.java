package joci12_;

import org.bukkit.*;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public class PvPVedelemPlugin extends JavaPlugin implements CommandExecutor, TabCompleter, Listener {

    private final Map<UUID, Long> protectedPlayers = new ConcurrentHashMap<>();
    private final Map<UUID, Long> totalDurationsMs = new ConcurrentHashMap<>();
    private final Map<UUID, BossBar> playerBossBars = new ConcurrentHashMap<>();
    private NamespacedKey minutesKey;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        this.minutesKey = new NamespacedKey(this, "pvp_minutes");

        if (getCommand("pvpvedelem") != null) {
            getCommand("pvpvedelem").setExecutor(this);
            getCommand("pvpvedelem").setTabCompleter(this);
        }
        getServer().getPluginManager().registerEvents(this, this);

        // Másodpercenként frissíti a BossBar-t és ellenőrzi a lejáratot
        new BukkitRunnable() {
            @Override
            public void run() {
                long now = System.currentTimeMillis();
                for (Map.Entry<UUID, Long> entry : protectedPlayers.entrySet()) {
                    UUID uuid = entry.getKey();
                    long remainingMs = entry.getValue() - now;
                    Player player = Bukkit.getPlayer(uuid);

                    if (remainingMs <= 0) {
                        removeProtection(uuid, player, true);
                        continue;
                    }

                    if (player != null && player.isOnline()) {
                        updateBossBar(player, uuid, remainingMs);
                    }
                }
            }
        }.runTaskTimer(this, 20L, 20L);
    }

    @Override
    public void onDisable() {
        for (BossBar bar : playerBossBars.values()) {
            bar.removeAll();
        }
        playerBossBars.clear();
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length >= 1 && args[0].equalsIgnoreCase("reload")) {
            if (!sender.hasPermission("pvpvedelem.reload")) {
                sender.sendMessage(color(getConfig().getString(
                        "default_settings.messages.no_reload_permission",
                        "&cNincs jogosultságod a config újratöltéséhez!"
                )));
                return true;
            }
            saveDefaultConfig();
            reloadConfig();
            refreshAllBossBars();
            sender.sendMessage(color(getConfig().getString(
                    "default_settings.messages.reloaded",
                    "&aA config.yml sikeresen újratöltve!"
            )));
            return true;
        }

        int minutes = getConfig().getInt("default_settings.default_minutes", 10);
        Player target;

        if (args.length == 0) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage("Konzolból add meg a céljátékost: /pvpvedelem book <perc> <játékos>");
                return true;
            }
            target = player;
        } else if (args[0].equalsIgnoreCase("book")) {
            if (args.length >= 2) {
                try {
                    minutes = Integer.parseInt(args[1]);
                    if (minutes <= 0) {
                        throw new NumberFormatException();
                    }
                } catch (NumberFormatException e) {
                    sender.sendMessage(color(getConfig().getString("default_settings.messages.invalid_number", "&cÉrvényes, pozitív percet adj meg!")));
                    return true;
                }
            }

            if (args.length >= 3) {
                target = Bukkit.getPlayerExact(args[2]);
                if (target == null) {
                    target = Bukkit.getPlayer(args[2]);
                }
                if (target == null || !target.isOnline()) {
                    sender.sendMessage(color(getConfig().getString("default_settings.messages.player_not_found", "&cA megadott játékos nem érhető el!")));
                    return true;
                }
            } else {
                if (!(sender instanceof Player player)) {
                    sender.sendMessage("Konzolból add meg a céljátékost: /pvpvedelem book <perc> <játékos>");
                    return true;
                }
                target = player;
            }
        } else {
            sender.sendMessage(color("&cHasználat: /pvpvedelem [book [perc] [játékos] | reload]"));
            return true;
        }

        giveProtectionBook(sender, target, minutes);
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            List<String> options = new ArrayList<>();
            options.add("book");
            if (sender.hasPermission("pvpvedelem.reload")) {
                options.add("reload");
            }
            return filterPrefix(options, args[0]);
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("book")) {
            return filterPrefix(List.of("10", "15", "30", "60"), args[1]);
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("book")) {
            List<String> names = new ArrayList<>();
            for (Player online : Bukkit.getOnlinePlayers()) {
                names.add(online.getName());
            }
            return filterPrefix(names, args[2]);
        }
        return Collections.emptyList();
    }

    private List<String> filterPrefix(List<String> options, String prefix) {
        String lower = prefix.toLowerCase(Locale.ROOT);
        List<String> result = new ArrayList<>();
        for (String opt : options) {
            if (opt.toLowerCase(Locale.ROOT).startsWith(lower)) {
                result.add(opt);
            }
        }
        return result;
    }

    private void giveProtectionBook(CommandSender sender, Player target, int minutes) {
        ItemStack book = new ItemStack(Material.ENCHANTED_BOOK);
        ItemMeta meta = book.getItemMeta();
        if (meta != null) {
            String name = getConfig().getString("default_settings.book_name", "&c&lPvP Védelem Könyv");
            meta.setDisplayName(color(name));

            List<String> rawLore = getConfig().getStringList("default_settings.book_lore");
            List<String> lore = new ArrayList<>();
            for (String line : rawLore) {
                lore.add(color(line.replace("{minutes}", String.valueOf(minutes))));
            }
            meta.setLore(lore);

            meta.getPersistentDataContainer().set(minutesKey, PersistentDataType.INTEGER, minutes);
            book.setItemMeta(meta);
        }

        target.getInventory().addItem(book);

        String givenMsg = getConfig().getString("default_settings.messages.given", "&aKaptál egy &e{minutes} perces &aPvP védelem könyvet!");
        target.sendMessage(color(givenMsg.replace("{minutes}", String.valueOf(minutes))));

        if (!(sender instanceof Player senderPlayer) || !senderPlayer.getUniqueId().equals(target.getUniqueId())) {
            String otherMsg = getConfig().getString(
                    "default_settings.messages.given_other",
                    "&aAdtál &f{player} &ajátékosnak egy &e{minutes} perces &aPvP védelem könyvet!"
            );
            sender.sendMessage(color(
                    otherMsg.replace("{player}", target.getName())
                            .replace("{minutes}", String.valueOf(minutes))
            ));
        }
    }

    @EventHandler
    public void onRightClick(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        if (event.getAction() != Action.RIGHT_CLICK_AIR && event.getAction() != Action.RIGHT_CLICK_BLOCK) {
            return;
        }

        ItemStack item = event.getItem();
        if (item == null || item.getType() != Material.ENCHANTED_BOOK || !item.hasItemMeta()) {
            return;
        }

        ItemMeta meta = item.getItemMeta();
        if (meta == null || !meta.getPersistentDataContainer().has(minutesKey, PersistentDataType.INTEGER)) {
            return;
        }

        event.setCancelled(true);
        Player player = event.getPlayer();

        if (isProtected(player.getUniqueId())) {
            player.sendMessage(color(getConfig().getString("default_settings.messages.already_protected")));
            return;
        }

        Integer minutes = meta.getPersistentDataContainer().get(minutesKey, PersistentDataType.INTEGER);
        if (minutes == null || minutes <= 0) {
            minutes = getConfig().getInt("default_settings.default_minutes", 10);
        }

        long durationMs = minutes * 60_000L;
        long expireTime = System.currentTimeMillis() + durationMs;
        UUID uuid = player.getUniqueId();

        protectedPlayers.put(uuid, expireTime);
        totalDurationsMs.put(uuid, durationMs);
        updateBossBar(player, uuid, durationMs);

        item.setAmount(item.getAmount() - 1);

        String msg = getConfig().getString("default_settings.messages.activated", "&aPvP védelem aktiválva {minutes} percre!");
        player.sendMessage(color(msg.replace("{minutes}", String.valueOf(minutes))));
        player.playSound(player.getLocation(), Sound.BLOCK_ENCHANTMENT_TABLE_USE, 1f, 1f);
    }

    @EventHandler
    public void onEntityDamage(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof Player victim)) {
            return;
        }

        if (!isProtected(victim.getUniqueId())) {
            return;
        }

        Player attacker = null;
        if (event.getDamager() instanceof Player directAttacker) {
            attacker = directAttacker;
        } else if (event.getDamager() instanceof Projectile projectile && projectile.getShooter() instanceof Player shooter) {
            attacker = shooter;
        }

        if (attacker == null || attacker.equals(victim)) {
            return;
        }

        event.setCancelled(true);
        attacker.sendMessage(color(getConfig().getString("default_settings.messages.attacker_blocked")));
        spawnRedParticles(victim.getLocation());
    }

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        UUID uuid = player.getUniqueId();
        if (!isProtected(uuid)) {
            return;
        }
        long remainingMs = protectedPlayers.get(uuid) - System.currentTimeMillis();
        updateBossBar(player, uuid, remainingMs);
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        BossBar bar = playerBossBars.remove(event.getPlayer().getUniqueId());
        if (bar != null) {
            bar.removeAll();
        }
    }

    private void updateBossBar(Player player, UUID uuid, long remainingMs) {
        if (!getConfig().getBoolean("default_settings.bossbar.enabled", true)) {
            BossBar existing = playerBossBars.remove(uuid);
            if (existing != null) {
                existing.removeAll();
            }
            return;
        }

        BarColor barColor = parseBarColor(getConfig().getString("default_settings.bossbar.color", "RED"));
        BarStyle barStyle = parseBarStyle(getConfig().getString("default_settings.bossbar.style", "SOLID"));
        String titleTemplate = getConfig().getString("default_settings.bossbar.title", "&c&lPvP Védelem &8| &f{time}");

        BossBar bar = playerBossBars.computeIfAbsent(uuid, k -> Bukkit.createBossBar(
                color(titleTemplate.replace("{time}", formatDuration(remainingMs))),
                barColor,
                barStyle
        ));

        bar.setColor(barColor);
        bar.setStyle(barStyle);
        bar.setTitle(color(titleTemplate.replace("{time}", formatDuration(remainingMs))));

        long totalMs = totalDurationsMs.getOrDefault(uuid, Math.max(remainingMs, 1L));
        double progress = Math.max(0.0, Math.min(1.0, (double) remainingMs / (double) totalMs));
        bar.setProgress(progress);

        if (!bar.getPlayers().contains(player)) {
            bar.addPlayer(player);
        }
        bar.setVisible(true);
    }

    private void refreshAllBossBars() {
        long now = System.currentTimeMillis();
        for (Map.Entry<UUID, Long> entry : protectedPlayers.entrySet()) {
            UUID uuid = entry.getKey();
            long remainingMs = entry.getValue() - now;
            if (remainingMs <= 0) {
                removeProtection(uuid, Bukkit.getPlayer(uuid), true);
                continue;
            }
            Player player = Bukkit.getPlayer(uuid);
            if (player != null && player.isOnline()) {
                updateBossBar(player, uuid, remainingMs);
            }
        }
    }

    private void removeProtection(UUID uuid, Player player, boolean notifyExpired) {
        protectedPlayers.remove(uuid);
        totalDurationsMs.remove(uuid);
        BossBar bar = playerBossBars.remove(uuid);
        if (bar != null) {
            bar.removeAll();
        }
        if (notifyExpired && player != null && player.isOnline()) {
            player.sendMessage(color(getConfig().getString("default_settings.messages.expired", "&eA PvP védelmed lejárt!")));
        }
    }

    private BarColor parseBarColor(String raw) {
        if (raw == null) {
            return BarColor.RED;
        }
        try {
            return BarColor.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return BarColor.RED;
        }
    }

    private BarStyle parseBarStyle(String raw) {
        if (raw == null) {
            return BarStyle.SOLID;
        }
        try {
            return BarStyle.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return BarStyle.SOLID;
        }
    }

    private String formatDuration(long millis) {
        long totalSeconds = Math.max(0L, millis / 1000L);
        long minutes = totalSeconds / 60L;
        long seconds = totalSeconds % 60L;
        return String.format(Locale.ROOT, "%02d:%02d", minutes, seconds);
    }

    private void spawnRedParticles(Location loc) {
        World world = loc.getWorld();
        if (world == null) {
            return;
        }
        Particle.DustOptions redDust = new Particle.DustOptions(Color.RED, 1.5f);
        world.spawnParticle(
                Particle.DUST,
                loc.clone().add(0, 1.0, 0),
                25,
                0.5, 0.7, 0.5,
                0,
                redDust
        );
    }

    private boolean isProtected(UUID uuid) {
        Long expire = protectedPlayers.get(uuid);
        if (expire == null) {
            return false;
        }
        if (System.currentTimeMillis() >= expire) {
            removeProtection(uuid, Bukkit.getPlayer(uuid), true);
            return false;
        }
        return true;
    }

    private String color(String text) {
        if (text == null) {
            return "";
        }
        return ChatColor.translateAlternateColorCodes('&', text);
    }
}