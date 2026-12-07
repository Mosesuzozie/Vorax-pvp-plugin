package net.vorax;

import com.google.gson.*;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.*;
import org.bukkit.entity.Player;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.plugin.java.JavaPlugin;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public final class Vorax extends JavaPlugin {
    static Vorax I;
    Api api;
    World verifyWorld;
    Location verifySpawn;
    Location lobby;
    final Map<UUID, State> st = new ConcurrentHashMap<>();
    volatile JsonArray kits = new JsonArray();
    volatile Map<String, JsonObject> cosmetics = new LinkedHashMap<>();
    JsonObject remoteCfg = new JsonObject();
    Match match;
    final List<JsonObject> pending = Collections.synchronizedList(new ArrayList<>());
    Path pendingFile;

    static void sync(Runnable r) {
        if (Bukkit.isPrimaryThread()) r.run();
        else Bukkit.getScheduler().runTask(I, r);
    }

    static void say(Player p, String m, NamedTextColor c) {
        p.sendMessage(Component.text(m, c));
    }

    @Override
    public void onEnable() {
        I = this;
        saveDefaultConfig();

        if (getConfig().getBoolean("require-online-mode") && !Bukkit.getOnlineMode()) {
            getLogger().severe("Server is in offline mode: Minecraft UUIDs cannot be trusted, so accounts could be impersonated. Enable online-mode or set require-online-mode: false if a trusted proxy handles authentication.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        api = new Api(getConfig().getString("api.url"), getConfig().getString("api.key"));
        pendingFile = getDataFolder().toPath().resolve("pending-matches.json");
        loadPending();
        buildVerifyWorld();
        loadLobby();

        match = new Match(this);
        Gate gate = new Gate(this);

        getServer().getPluginManager().registerEvents(gate, this);
        getServer().getPluginManager().registerEvents(match, this);

        Cmds cmds = new Cmds(this);

        for (String c : getDescription().getCommands().keySet()) {
            var pc = getCommand(c);
            if (pc != null) pc.setExecutor(cmds);
        }

        refreshRemote();

        Bukkit.getScheduler().runTaskTimer(this, this::refreshRemote, 20L * 120, 20L * 120);
        Bukkit.getScheduler().runTaskTimer(this, match::tick, 40L, 40L);
        Bukkit.getScheduler().runTaskTimerAsynchronously(this, this::heartbeat, 20L * 5, 20L * 20);
        Bukkit.getScheduler().runTaskTimer(this, this::sessionSweep, 20L * 60, 20L * 60);
        Bukkit.getScheduler().runTaskTimerAsynchronously(this, this::flushPending, 20L * 30, 20L * 30);
        Bukkit.getScheduler().runTaskTimer(this, this::trails, 10L, 10L);
        Bukkit.getScheduler().runTaskTimer(this, gate::authTimeouts, 100L, 100L);

        for (Player p : Bukkit.getOnlinePlayers()) gate.begin(p);
    }

    @Override
    public void onDisable() {
        for (Player p : Bukkit.getOnlinePlayers()) Gate.flushPlaytime(p);
        savePending();
    }

    private void buildVerifyWorld() {
        World w = Bukkit.getWorld("vorax_verify");

        if (w == null) {
            w = new WorldCreator("vorax_verify")
                    .generator(new ChunkGenerator() {})
                    .environment(World.Environment.NORMAL)
                    .generateStructures(false)
                    .createWorld();
        }

        verifyWorld = w;

        for (int x = -4; x <= 4; x++)
            for (int z = -4; z <= 4; z++)
                w.getBlockAt(x, 64, z).setType(Material.SMOOTH_STONE);

        w.setDifficulty(Difficulty.PEACEFUL);
        w.setTime(6000);

        verifySpawn = new Location(w, 0.5, 65, 0.5);
    }

    void loadLobby() {
        var c = getConfig().getConfigurationSection("lobby");
        World w = Bukkit.getWorld(c.getString("world", "world"));

        if (w == null) w = Bukkit.getWorlds().get(0);

        lobby = new Location(
                w,
                c.getDouble("x"),
                c.getDouble("y"),
                c.getDouble("z"),
                (float) c.getDouble("yaw"),
                (float) c.getDouble("pitch")
        );
    }

    void refreshRemote() {
        api.get("/kits", null).thenAccept(r -> {
            if (r.ok()) kits = r.json().getAsJsonArray("items");
        });

        api.get("/cosmetics", null).thenAccept(r -> {
            if (!r.ok()) return;

            Map<String, JsonObject> m = new LinkedHashMap<>();

            for (JsonElement e : r.json().getAsJsonArray("items")) {
                m.put(
                    e.getAsJsonObject().get("slug").getAsString(),
                    e.getAsJsonObject()
                );
            }

            cosmetics = m;
        });

        api.get("/server/config", null).thenAccept(r -> {
            if (r.ok()) remoteCfg = r.json();
        });
    }

    int verifyInt(String k, int def) {
        try {
            return remoteCfg.getAsJsonObject("verification").get(k).getAsInt();
        } catch (Exception e) {
            return def;
        }
    }

    private void heartbeat() {
        JsonObject b = new JsonObject();

        b.addProperty("players", Bukkit.getOnlinePlayers().size());

        try {
            b.addProperty("tps", Bukkit.getTPS()[0]);
        } catch (Throwable ignored) {}

        b.addProperty("queued", match == null ? 0 : match.queuedCount());

        api.post("/server/heartbeat", b, null);
    }

    private void sessionSweep() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            State s = st.get(p.getUniqueId());

            if (s == null || !s.playing() || s.token == null) continue;

            JsonObject b = new JsonObject();
            b.addProperty("token", s.token);

            api.post("/server/session/check", b, null).thenAccept(r -> sync(() -> {
                if (r.down()) return;

                if (!r.ok() || !r.json().get("valid").getAsBoolean()) {
                    p.kick(Component.text("Your session expired or was revoked. Please rejoin and log in again."));
                    return;
                }

                JsonElement ban = r.json().get("ban");

                if (ban != null && !ban.isJsonNull()) {
                    p.kick(Component.text(
                        "You are banned: " +
                        ban.getAsJsonObject().get("reason").getAsString() +
                        "\nAppeal on the website."
                    ));
                    return;
                }

                JsonElement mute = r.json().get("mute");

                s.mute = mute == null || mute.isJsonNull()
                        ? null
                        : mute.getAsJsonObject();
            }));
        }
    }

    private void trails() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            State s = st.get(p.getUniqueId());

            if (s == null || !s.playing() || !s.setting("effects") || match.inMatch(p))
                continue;

            try {
                JsonObject eq = s.profile.getAsJsonObject("equipped");

                if (!eq.has("lobby_trail")) continue;

                JsonObject c = cosmetics.get(eq.get("lobby_trail").getAsString());

                if (c == null) continue;

                Particle part = Particle.valueOf(
                    c.getAsJsonObject("data").get("particle").getAsString()
                );

                p.getWorld().spawnParticle(
                    part,
                    p.getLocation().add(0, 0.1, 0),
                    3,
                    0.2,
                    0.05,
                    0.2,
                    0.0
                );
            } catch (Exception ignored) {}
        }
    }

    private void loadPending() {
        try {
            if (Files.exists(pendingFile)) {
                for (JsonElement e :
                        JsonParser.parseString(Files.readString(pendingFile)).getAsJsonArray()) {
                    pending.add(e.getAsJsonObject());
                }
            }
        } catch (Exception e) {
            getLogger().warning("Could not read pending matches: " + e.getMessage());
        }
    }

    void savePending() {
        try {
            Files.createDirectories(pendingFile.getParent());

            JsonArray a = new JsonArray();

            synchronized (pending) {
                pending.forEach(a::add);
            }

            Files.writeString(pendingFile, a.toString());
        } catch (Exception e) {
            getLogger().warning("Could not save pending matches: " + e.getMessage());
        }
    }

    private void flushPending() {
        List<JsonObject> copy;

        synchronized (pending) {
            copy = new ArrayList<>(pending);
        }

        for (JsonObject m : copy) {
            Api.Res r = api.post("/server/match", m, null).join();

            if (r.down()) return;

            pending.remove(m);

            if (!r.ok()) {
                getLogger().warning(
                    "Dropped pending match " + m.get("match_id") + ": " + r.msg()
                );
            }
        }

        savePending();
    }
}
