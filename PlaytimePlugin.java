package id.playtime;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.stream.Collectors;

public class PlaytimePlugin extends JavaPlugin implements Listener, TabExecutor {

    /** Semua statistik yang dicatat. */
    enum Stat {
        PLAYTIME("playtime", "Waktu Main", "time"),
        DEATHS("deaths", "Kematian", "death"),
        MOB_KILLS("mob_kills", "Mob Dibunuh", "mobkills", "mobs", "mob"),
        PLAYER_KILLS("player_kills", "Pemain Dibunuh", "playerkills", "pvp", "kills"),
        BLOCKS_BROKEN("blocks_broken", "Blok Dihancurkan", "blocksbroken", "broken", "break"),
        BLOCKS_PLACED("blocks_placed", "Blok Dipasang", "blocksplaced", "placed", "place");

        final String key;
        final String label;
        final String[] aliases;

        Stat(String key, String label, String... aliases) {
            this.key = key;
            this.label = label;
            this.aliases = aliases;
        }

        /** Nama pendek tanpa underscore, dipakai di command & tab-complete. */
        String shortName() { return name().toLowerCase().replace("_", ""); }

        static Stat parse(String in) {
            String s = in.toLowerCase();
            for (Stat st : values()) {
                if (st.shortName().equals(s) || st.key.equals(s)) return st;
                for (String al : st.aliases) if (al.equals(s)) return st;
            }
            return null;
        }
    }

    private final Map<UUID, Map<Stat, Long>> data = new HashMap<>();
    private final Map<UUID, Long> joinTime = new HashMap<>();  // ms saat join
    private final Map<UUID, String> names = new HashMap<>();
    private File dataFile;

    // ---------- Lifecycle ----------

    @Override
    public void onEnable() {
        saveDefaultConfig();
        dataFile = new File(getDataFolder(), "data.yml");
        load();

        for (Player p : Bukkit.getOnlinePlayers()) {
            names.put(p.getUniqueId(), p.getName());
            joinTime.put(p.getUniqueId(), System.currentTimeMillis());
        }

        Bukkit.getPluginManager().registerEvents(this, this);
        Objects.requireNonNull(getCommand("playtime")).setExecutor(this);

        long ticks = Math.max(1, getConfig().getInt("autosave-minutes", 5)) * 60L * 20L;
        Bukkit.getScheduler().runTaskTimer(this, this::save, ticks, ticks);
    }

    @Override
    public void onDisable() {
        for (UUID id : new ArrayList<>(joinTime.keySet())) commit(id);
        save();
    }

    // ---------- Data ----------

    private Map<Stat, Long> stats(UUID id) {
        return data.computeIfAbsent(id, k -> new EnumMap<>(Stat.class));
    }

    private void add(UUID id, Stat stat, long amount) {
        stats(id).merge(stat, amount, Long::sum);
    }

    private long get(UUID id, Stat stat, long now) {
        long base = stats(id).getOrDefault(stat, 0L);
        if (stat == Stat.PLAYTIME) {
            Long j = joinTime.get(id);
            if (j != null) base += (now - j) / 1000;
        }
        return base;
    }

    private void load() {
        if (!dataFile.exists()) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(dataFile);
        ConfigurationSection sec = y.getConfigurationSection("players");
        if (sec == null) return;
        for (String key : sec.getKeys(false)) {
            try {
                UUID id = UUID.fromString(key);
                names.put(id, sec.getString(key + ".name", "?"));
                Map<Stat, Long> m = stats(id);
                // kompatibel dengan data versi 1.0.0 (hanya "seconds")
                if (sec.contains(key + ".seconds")) m.put(Stat.PLAYTIME, sec.getLong(key + ".seconds"));
                for (Stat st : Stat.values()) {
                    String path = key + ".stats." + st.key;
                    if (sec.contains(path)) m.put(st, sec.getLong(path));
                }
            } catch (IllegalArgumentException ignored) { }
        }
    }

    private void save() {
        YamlConfiguration y = new YamlConfiguration();
        long now = System.currentTimeMillis();
        for (UUID id : names.keySet()) {
            y.set("players." + id + ".name", names.get(id));
            for (Stat st : Stat.values()) {
                y.set("players." + id + ".stats." + st.key, get(id, st, now));
            }
        }
        try {
            getDataFolder().mkdirs();
            y.save(dataFile);
        } catch (IOException e) {
            getLogger().warning("Gagal menyimpan data: " + e.getMessage());
        }
    }

    /** Pindahkan waktu sesi berjalan ke total tersimpan. */
    private void commit(UUID id) {
        Long j = joinTime.remove(id);
        if (j != null) add(id, Stat.PLAYTIME, (System.currentTimeMillis() - j) / 1000);
    }

    // ---------- Events ----------

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        names.put(id, e.getPlayer().getName());
        stats(id); // pastikan terdaftar
        joinTime.put(id, System.currentTimeMillis());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        commit(e.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerDeath(PlayerDeathEvent e) {
        Player victim = e.getEntity();
        names.put(victim.getUniqueId(), victim.getName());
        add(victim.getUniqueId(), Stat.DEATHS, 1);

        Player killer = victim.getKiller();
        if (killer != null && !killer.equals(victim)) {
            names.put(killer.getUniqueId(), killer.getName());
            add(killer.getUniqueId(), Stat.PLAYER_KILLS, 1);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntityDeath(EntityDeathEvent e) {
        LivingEntity ent = e.getEntity();
        if (ent instanceof Player || ent instanceof ArmorStand) return;
        Player killer = ent.getKiller();
        if (killer == null) return;
        names.put(killer.getUniqueId(), killer.getName());
        add(killer.getUniqueId(), Stat.MOB_KILLS, 1);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        names.put(id, e.getPlayer().getName());
        add(id, Stat.BLOCKS_BROKEN, 1);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        names.put(id, e.getPlayer().getName());
        add(id, Stat.BLOCKS_PLACED, 1);
    }

    // ---------- Commands ----------

    @Override
    public boolean onCommand(CommandSender s, Command cmd, String label, String[] a) {
        // /playtime top [stat] [halaman]
        if (a.length >= 1 && a[0].equalsIgnoreCase("top")) {
            if (!s.hasPermission("playtime.top")) return deny(s);
            Stat stat = Stat.PLAYTIME;
            int page = 1;
            int i = 1;
            if (a.length > i) {
                Stat parsed = Stat.parse(a[i]);
                if (parsed != null) {
                    stat = parsed;
                    i++;
                } else if (!isNumber(a[i])) {
                    msg(s, "&cStatistik tidak dikenal. Pilihan: &f" + statNames());
                    return true;
                }
            }
            if (a.length > i && isNumber(a[i])) page = Math.max(1, Integer.parseInt(a[i]));
            showTop(s, stat, page);
            return true;
        }

        // /playtime reset <pemain>
        if (a.length >= 1 && a[0].equalsIgnoreCase("reset")) {
            if (!s.hasPermission("playtime.reset")) return deny(s);
            if (a.length < 2) { msg(s, "&cGunakan: /playtime reset <pemain>"); return true; }
            UUID id = find(a[1]);
            if (id == null) { msg(s, "&cPemain tidak ditemukan."); return true; }
            data.put(id, new EnumMap<>(Stat.class));
            if (joinTime.containsKey(id)) joinTime.put(id, System.currentTimeMillis());
            save();
            msg(s, "&aSemua statistik &f" + names.get(id) + " &adireset.");
            return true;
        }

        // /playtime
        if (a.length == 0) {
            if (!(s instanceof Player p)) { msg(s, "&cGunakan: /playtime <pemain>"); return true; }
            if (!s.hasPermission("playtime.use")) return deny(s);
            showStats(s, p.getUniqueId());
            return true;
        }

        // /playtime <pemain>
        if (!s.hasPermission("playtime.others")) return deny(s);
        UUID id = find(a[0]);
        if (id == null) { msg(s, "&cPemain tidak ditemukan."); return true; }
        showStats(s, id);
        return true;
    }

    private void showStats(CommandSender s, UUID id) {
        long now = System.currentTimeMillis();
        s.sendMessage(color("&6&l=== Statistik &f" + names.get(id) + " &6&l==="));
        for (Stat st : Stat.values()) {
            s.sendMessage(color("&7" + st.label + ": &e" + fmtValue(st, get(id, st, now))));
        }
    }

    private void showTop(CommandSender s, Stat stat, int page) {
        int size = Math.max(1, getConfig().getInt("page-size", 10));
        long now = System.currentTimeMillis();
        List<Map.Entry<UUID, Long>> list = names.keySet().stream()
                .map(id -> Map.entry(id, get(id, stat, now)))
                .filter(en -> en.getValue() > 0)
                .sorted((x, y) -> Long.compare(y.getValue(), x.getValue()))
                .collect(Collectors.toList());

        int pages = Math.max(1, (int) Math.ceil(list.size() / (double) size));
        page = Math.min(page, pages);
        s.sendMessage(color("&6&l=== Leaderboard " + stat.label + " &7(" + page + "/" + pages + ") &6&l==="));
        if (list.isEmpty()) { s.sendMessage(color("&7Belum ada data.")); return; }

        for (int i = (page - 1) * size; i < Math.min(list.size(), page * size); i++) {
            var en = list.get(i);
            String rankColor = i == 0 ? "&6" : i == 1 ? "&f" : i == 2 ? "&c" : "&7";
            s.sendMessage(color(rankColor + "#" + (i + 1) + " &f" + names.get(en.getKey())
                    + " &8- &e" + fmtValue(stat, en.getValue())));
        }
        if (s instanceof Player p) {
            for (int i = 0; i < list.size(); i++) {
                if (list.get(i).getKey().equals(p.getUniqueId())) {
                    s.sendMessage(color("&7Peringkatmu: &a#" + (i + 1)));
                    break;
                }
            }
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command c, String l, String[] a) {
        if (a.length == 1) {
            List<String> opts = new ArrayList<>(List.of("top", "reset"));
            opts.addAll(names.values());
            return filter(opts, a[0]);
        }
        if (a.length == 2 && a[0].equalsIgnoreCase("top")) {
            return filter(Arrays.stream(Stat.values()).map(Stat::shortName).collect(Collectors.toList()), a[1]);
        }
        if (a.length == 2 && a[0].equalsIgnoreCase("reset")) {
            return filter(new ArrayList<>(names.values()), a[1]);
        }
        return Collections.emptyList();
    }

    // ---------- Helpers ----------

    private static List<String> filter(List<String> opts, String prefix) {
        return opts.stream()
                .filter(o -> o.toLowerCase().startsWith(prefix.toLowerCase()))
                .collect(Collectors.toList());
    }

    private static boolean isNumber(String s) {
        try { Integer.parseInt(s); return true; } catch (NumberFormatException e) { return false; }
    }

    private static String statNames() {
        return Arrays.stream(Stat.values()).map(Stat::shortName).collect(Collectors.joining(", "));
    }

    private UUID find(String name) {
        for (Map.Entry<UUID, String> en : names.entrySet())
            if (en.getValue().equalsIgnoreCase(name)) return en.getKey();
        return null;
    }

    private boolean deny(CommandSender s) { msg(s, "&cKamu tidak punya izin."); return true; }

    private void msg(CommandSender s, String m) {
        s.sendMessage(color(getConfig().getString("prefix", "&8[&bPlaytime&8] ") + m));
    }

    private static String color(String t) { return ChatColor.translateAlternateColorCodes('&', t); }

    private static String fmtValue(Stat st, long v) {
        return st == Stat.PLAYTIME ? fmtTime(v) : String.format("%,d", v);
    }

    private static String fmtTime(long sec) {
        long d = sec / 86400, h = (sec % 86400) / 3600, m = (sec % 3600) / 60, s = sec % 60;
        StringBuilder sb = new StringBuilder();
        if (d > 0) sb.append(d).append("h ");
        if (h > 0 || d > 0) sb.append(h).append("j ");
        sb.append(m).append("m ");
        if (d == 0 && h == 0) sb.append(s).append("d");
        return sb.toString().trim();
    }
}
