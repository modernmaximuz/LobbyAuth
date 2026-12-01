package dev.lobbyauth;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;

import java.io.File;
import java.sql.*;
import java.util.UUID;

/** SQLite storage (the sqlite driver is bundled with Paper). All methods are thread-safe. */
public class Database {
    public record Account(String hash, String lastIp, long lastLogin) {}

    public record SavedLoc(String world, double x, double y, double z, float yaw, float pitch) {
        public static SavedLoc of(Location l) {
            return new SavedLoc(l.getWorld().getName(), l.getX(), l.getY(), l.getZ(), l.getYaw(), l.getPitch());
        }
        public Location toLocation() {
            World w = Bukkit.getWorld(world);
            return w == null ? null : new Location(w, x, y, z, yaw, pitch);
        }
    }

    private final Connection conn;

    public Database(File file) throws SQLException {
        conn = DriverManager.getConnection("jdbc:sqlite:" + file.getAbsolutePath());
        try (Statement st = conn.createStatement()) {
            st.executeUpdate("CREATE TABLE IF NOT EXISTS accounts (uuid TEXT PRIMARY KEY, name TEXT, password TEXT NOT NULL, reg_ip TEXT, last_ip TEXT, last_login INTEGER, reg_date INTEGER)");
            st.executeUpdate("CREATE TABLE IF NOT EXISTS return_locations (uuid TEXT PRIMARY KEY, world TEXT, x REAL, y REAL, z REAL, yaw REAL, pitch REAL)");
        }
    }

    public synchronized Account getAccount(UUID id) {
        try (PreparedStatement ps = conn.prepareStatement("SELECT password, last_ip, last_login FROM accounts WHERE uuid=?")) {
            ps.setString(1, id.toString());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                return new Account(rs.getString(1), rs.getString(2), rs.getLong(3));
            }
        } catch (SQLException e) { throw new RuntimeException(e); }
    }

    public synchronized int countByIp(String ip) {
        try (PreparedStatement ps = conn.prepareStatement("SELECT COUNT(*) FROM accounts WHERE reg_ip=?")) {
            ps.setString(1, ip);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getInt(1) : 0; }
        } catch (SQLException e) { throw new RuntimeException(e); }
    }

    public synchronized void createAccount(UUID id, String name, String hash, String ip) {
        long now = System.currentTimeMillis();
        try (PreparedStatement ps = conn.prepareStatement("INSERT INTO accounts (uuid,name,password,reg_ip,last_ip,last_login,reg_date) VALUES (?,?,?,?,?,?,?)")) {
            ps.setString(1, id.toString()); ps.setString(2, name); ps.setString(3, hash);
            ps.setString(4, ip); ps.setString(5, ip); ps.setLong(6, now); ps.setLong(7, now);
            ps.executeUpdate();
        } catch (SQLException e) { throw new RuntimeException(e); }
    }

    public synchronized void updateSession(UUID id, String ip, long time) {
        try (PreparedStatement ps = conn.prepareStatement("UPDATE accounts SET last_ip=?, last_login=? WHERE uuid=?")) {
            ps.setString(1, ip); ps.setLong(2, time); ps.setString(3, id.toString());
            ps.executeUpdate();
        } catch (SQLException e) { throw new RuntimeException(e); }
    }

    /** Returns number of accounts removed. */
    public synchronized int deleteAccountByName(String name) {
        try {
            String uuid = null;
            try (PreparedStatement ps = conn.prepareStatement("SELECT uuid FROM accounts WHERE lower(name)=lower(?)")) {
                ps.setString(1, name);
                try (ResultSet rs = ps.executeQuery()) { if (rs.next()) uuid = rs.getString(1); }
            }
            if (uuid == null) return 0;
            try (PreparedStatement ps = conn.prepareStatement("DELETE FROM accounts WHERE uuid=?")) { ps.setString(1, uuid); ps.executeUpdate(); }
            try (PreparedStatement ps = conn.prepareStatement("DELETE FROM return_locations WHERE uuid=?")) { ps.setString(1, uuid); ps.executeUpdate(); }
            return 1;
        } catch (SQLException e) { throw new RuntimeException(e); }
    }

    public synchronized void saveLocation(UUID id, SavedLoc l) {
        try (PreparedStatement ps = conn.prepareStatement("INSERT OR REPLACE INTO return_locations (uuid,world,x,y,z,yaw,pitch) VALUES (?,?,?,?,?,?,?)")) {
            ps.setString(1, id.toString()); ps.setString(2, l.world());
            ps.setDouble(3, l.x()); ps.setDouble(4, l.y()); ps.setDouble(5, l.z());
            ps.setFloat(6, l.yaw()); ps.setFloat(7, l.pitch());
            ps.executeUpdate();
        } catch (SQLException e) { throw new RuntimeException(e); }
    }

    public synchronized SavedLoc loadLocation(UUID id) {
        try (PreparedStatement ps = conn.prepareStatement("SELECT world,x,y,z,yaw,pitch FROM return_locations WHERE uuid=?")) {
            ps.setString(1, id.toString());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                return new SavedLoc(rs.getString(1), rs.getDouble(2), rs.getDouble(3), rs.getDouble(4), rs.getFloat(5), rs.getFloat(6));
            }
        } catch (SQLException e) { throw new RuntimeException(e); }
    }

    public synchronized void deleteLocation(UUID id) {
        try (PreparedStatement ps = conn.prepareStatement("DELETE FROM return_locations WHERE uuid=?")) {
            ps.setString(1, id.toString());
            ps.executeUpdate();
        } catch (SQLException e) { throw new RuntimeException(e); }
    }

    public synchronized void close() {
        try { conn.close(); } catch (SQLException ignored) {}
    }
}
