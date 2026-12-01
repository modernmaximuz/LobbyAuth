package dev.lobbyauth;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.mindrot.jbcrypt.BCrypt;

import java.io.File;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public class LobbyAuth extends JavaPlugin implements CommandExecutor {
    private final MiniMessage mm = MiniMessage.miniMessage();
    private final long serverStart = System.currentTimeMillis();
    private Database db;

    /** Players that are logged in right now. Everyone else is frozen/restricted. */
    final Set<UUID> authed = ConcurrentHashMap.newKeySet();
    final Map<UUID, Long> joinedAt = new ConcurrentHashMap<>();
    final Map<UUID, Integer> attempts = new ConcurrentHashMap<>();
    final Map<UUID, Boolean> registered = new ConcurrentHashMap<>();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        getDataFolder().mkdirs();
        try {
            db = new Database(new File(getDataFolder(), "data.db"));
        } catch (Exception e) {
            getLogger().severe("Could not open database: " + e.getMessage());
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        getServer().getPluginManager().registerEvents(new AuthListener(this), this);
        for (String name : List.of("lobby", "back", "register", "login", "lobbyauth")) {
            PluginCommand pc = getCommand(name);
            if (pc != null) pc.setExecutor(this);
        }
        getServer().getScheduler().runTaskTimer(this, this::tickUnauthed, 20L, 20L);
        for (Player p : Bukkit.getOnlinePlayers()) handleJoin(p); // plugin loaded while players online
    }

    @Override
    public void onDisable() {
        if (db != null) db.close();
    }

    // ------------------------------------------------------------ helpers

    boolean cfgBool(String path, boolean def) { return getConfig().getBoolean(path, def); }

    Component component(String key, String... kv) {
        String m = getConfig().getString("messages." + key, key);
        for (int i = 0; i + 1 < kv.length; i += 2) m = m.replace(kv[i], kv[i + 1]);
        return mm.deserialize(getConfig().getString("messages.prefix", "") + m);
    }

    void send(CommandSender to, String key, String... kv) { to.sendMessage(component(key, kv)); }

    private void async(Runnable r) {
        Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
            try { r.run(); } catch (Throwable t) { getLogger().severe("DB error: " + t); }
        });
    }

    private void sync(Runnable r) { Bukkit.getScheduler().runTask(this, r); }

    private static String ip(Player p) {
        return p.getAddress() == null ? "unknown" : p.getAddress().getAddress().getHostAddress();
    }

    boolean isLobbyWorld(World w) {
        return w != null && w.getName().equalsIgnoreCase(getConfig().getString("lobby.world", "lobby"));
    }

    Location lobbyLocation() {
        String name = getConfig().getString("lobby.world", "lobby");
        World w = Bukkit.getWorld(name);
        if (w == null) return null;
        if (cfgBool("lobby.use-multiverse-spawn", true)) {
            Location l = multiverseSpawn(name);
            if (l != null) return l;
        }
        return w.getSpawnLocation();
    }

    /** Multiverse-Core 5.x via reflection so the plugin compiles without it. Returns null if unavailable. */
    private Location multiverseSpawn(String worldName) {
        try {
            if (!Bukkit.getPluginManager().isPluginEnabled("Multiverse-Core")) return null;
            Class<?> api = Class.forName("org.mvplugins.multiverse.core.MultiverseCoreApi");
            Object inst = api.getMethod("get").invoke(null);
            Object wm = api.getMethod("getWorldManager").invoke(inst);
            Class<?> wmClass = Class.forName("org.mvplugins.multiverse.core.world.WorldManager");
            Object opt = wmClass.getMethod("getLoadedWorld", String.class).invoke(wm, worldName);
            Object mvWorld = opt.getClass().getMethod("getOrNull").invoke(opt);
            if (mvWorld == null) return null;
            Object loc = mvWorld.getClass().getMethod("getSpawnLocation").invoke(mvWorld);
            return loc instanceof Location l ? l : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private boolean isBedrock(UUID id) {
        try {
            Class<?> c = Class.forName("org.geysermc.floodgate.api.FloodgateApi");
            Object api = c.getMethod("getInstance").invoke(null);
            return (boolean) c.getMethod("isFloodgatePlayer", UUID.class).invoke(api, id);
        } catch (Throwable t) {
            return false;
        }
    }

    // ------------------------------------------------------------ join / quit

    void handleJoin(Player p) {
        UUID id = p.getUniqueId();
        authed.remove(id);
        attempts.remove(id);

        if (cfgBool("bedrock.skip-login", true) && isBedrock(id)) {
            authed.add(id);
            return;
        }
        joinedAt.put(id, System.currentTimeMillis());

        String ip = ip(p);
        Database.SavedLoc from = Database.SavedLoc.of(p.getLocation());
        boolean inLobby = isLobbyWorld(p.getWorld());
        boolean sessions = cfgBool("session.enabled", true);
        long timeoutMs = getConfig().getLong("session.timeout-minutes", 30) * 60_000L;
        boolean persist = cfgBool("session.persist-across-restart", false);

        async(() -> {
            Database.Account acc = db.getAccount(id);
            long now = System.currentTimeMillis();
            boolean session = sessions && acc != null && ip.equals(acc.lastIp())
                    && now - acc.lastLogin() < timeoutMs
                    && (persist || acc.lastLogin() >= serverStart);
            // Remember where they were (unless they already logged out inside the lobby)
            if (!session && !inLobby) db.saveLocation(id, from);

            sync(() -> {
                if (!p.isOnline()) return;
                registered.put(id, acc != null);
                if (session) {
                    authed.add(id);
                    joinedAt.remove(id);
                    send(p, "session-resumed");
                    return;
                }
                Location lobby = lobbyLocation();
                if (lobby != null) p.teleportAsync(lobby);
                else getLogger().warning("Lobby world '" + getConfig().getString("lobby.world") + "' is not loaded.");
                promptAuth(p);
            });
        });
    }

    void handleQuit(Player p) {
        UUID id = p.getUniqueId();
        if (authed.remove(id)) {
            try { db.updateSession(id, ip(p), System.currentTimeMillis()); }
            catch (Throwable t) { getLogger().warning("Could not update session: " + t); }
        }
        joinedAt.remove(id);
        attempts.remove(id);
        registered.remove(id);
    }

    void promptAuth(Player p) {
        send(p, registered.getOrDefault(p.getUniqueId(), false) ? "prompt-login" : "prompt-register");
    }

    private void tickUnauthed() {
        int timeout = getConfig().getInt("auth.timeout-seconds", 120);
        int remind = Math.max(1, getConfig().getInt("auth.reminder-seconds", 10));
        long now = System.currentTimeMillis();
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (authed.contains(p.getUniqueId())) continue;
            Long j = joinedAt.get(p.getUniqueId());
            if (j == null) continue;
            long secs = (now - j) / 1000;
            if (timeout > 0 && secs >= timeout) { p.kick(component("kick-timeout")); continue; }
            if (secs > 0 && secs % remind == 0) promptAuth(p);
        }
    }

    private void finishAuth(Player p, String successKey) {
        UUID id = p.getUniqueId();
        authed.add(id);
        joinedAt.remove(id);
        attempts.remove(id);
        registered.put(id, true);
        send(p, successKey);
        if (cfgBool("auth.return-after-login", true)) returnToSaved(p, "returned", false);
    }

    private void returnToSaved(Player p, String okKey, boolean notifyIfMissing) {
        UUID id = p.getUniqueId();
        async(() -> {
            Database.SavedLoc s = db.loadLocation(id);
            if (s != null) db.deleteLocation(id);
            sync(() -> {
                if (!p.isOnline()) return;
                Location l = s == null ? null : s.toLocation();
                if (l == null) {
                    if (notifyIfMissing) send(p, "no-back-location");
                    return;
                }
                p.teleportAsync(l);
                send(p, okKey);
            });
        });
    }

    // ------------------------------------------------------------ commands

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        String name = cmd.getName().toLowerCase();
        if (name.equals("lobbyauth")) return admin(sender, args);
        if (!(sender instanceof Player p)) {
            sender.sendMessage("Players only.");
            return true;
        }
        switch (name) {
            case "register" -> register(p, args);
            case "login" -> login(p, args);
            case "lobby" -> lobby(p);
            case "back" -> back(p);
        }
        return true;
    }

    private void register(Player p, String[] a) {
        UUID id = p.getUniqueId();
        if (authed.contains(id)) { send(p, "already-logged-in"); return; }
        if (a.length != 2) { send(p, "usage-register"); return; }
        if (!a[0].equals(a[1])) { send(p, "password-mismatch"); return; }
        int min = getConfig().getInt("auth.min-password-length", 6);
        int max = getConfig().getInt("auth.max-password-length", 32);
        if (a[0].length() < min || a[0].length() > max) {
            send(p, "password-length", "%min%", String.valueOf(min), "%max%", String.valueOf(max));
            return;
        }
        String pass = a[0];
        String ip = ip(p);
        int maxPerIp = getConfig().getInt("auth.max-accounts-per-ip", 3);
        int rounds = Math.max(4, Math.min(16, getConfig().getInt("auth.bcrypt-rounds", 10)));

        async(() -> {
            if (db.getAccount(id) != null) { sync(() -> send(p, "already-registered")); return; }
            if (maxPerIp > 0 && db.countByIp(ip) >= maxPerIp) { sync(() -> send(p, "ip-limit")); return; }
            String hash = BCrypt.hashpw(pass, BCrypt.gensalt(rounds));
            db.createAccount(id, p.getName(), hash, ip);
            sync(() -> { if (p.isOnline()) finishAuth(p, "register-success"); });
        });
    }

    private void login(Player p, String[] a) {
        UUID id = p.getUniqueId();
        if (authed.contains(id)) { send(p, "already-logged-in"); return; }
        if (a.length != 1) { send(p, "usage-login"); return; }
        String pass = a[0];
        String ip = ip(p);
        int maxTries = getConfig().getInt("auth.max-login-attempts", 5);

        async(() -> {
            Database.Account acc = db.getAccount(id);
            if (acc == null) { sync(() -> send(p, "not-registered")); return; }
            boolean ok;
            try { ok = BCrypt.checkpw(pass, acc.hash()); } catch (Exception e) { ok = false; }
            if (!ok) {
                sync(() -> {
                    int n = attempts.merge(id, 1, Integer::sum);
                    if (maxTries > 0 && n >= maxTries) p.kick(component("kick-attempts"));
                    else send(p, "wrong-password", "%left%", maxTries > 0 ? String.valueOf(maxTries - n) : "∞");
                });
                return;
            }
            db.updateSession(id, ip, System.currentTimeMillis());
            sync(() -> { if (p.isOnline()) finishAuth(p, "login-success"); });
        });
    }

    private void lobby(Player p) {
        UUID id = p.getUniqueId();
        if (!authed.contains(id)) { send(p, "not-logged-in"); return; }
        Location lobby = lobbyLocation();
        if (lobby == null) { send(p, "lobby-missing", "%world%", getConfig().getString("lobby.world", "lobby")); return; }
        if (isLobbyWorld(p.getWorld())) { send(p, "already-in-lobby"); return; }
        Database.SavedLoc from = Database.SavedLoc.of(p.getLocation());
        async(() -> {
            db.saveLocation(id, from);
            sync(() -> {
                if (!p.isOnline()) return;
                p.teleportAsync(lobby);
                send(p, "lobby-teleported");
            });
        });
    }

    private void back(Player p) {
        if (!authed.contains(p.getUniqueId())) { send(p, "not-logged-in"); return; }
        returnToSaved(p, "returned", true);
    }

    private boolean admin(CommandSender s, String[] a) {
        if (!s.hasPermission("lobbyauth.admin")) { send(s, "no-permission"); return true; }
        if (a.length == 1 && a[0].equalsIgnoreCase("reload")) {
            reloadConfig();
            send(s, "reloaded");
            return true;
        }
        if (a.length == 2 && a[0].equalsIgnoreCase("unregister")) {
            String target = a[1];
            async(() -> {
                int n = db.deleteAccountByName(target);
                sync(() -> {
                    send(s, n > 0 ? "unregistered" : "account-not-found", "%player%", target);
                    Player t = Bukkit.getPlayerExact(target);
                    if (n > 0 && t != null) t.kick(component("kick-unregistered"));
                });
            });
            return true;
        }
        send(s, "usage-admin");
        return true;
    }
}
