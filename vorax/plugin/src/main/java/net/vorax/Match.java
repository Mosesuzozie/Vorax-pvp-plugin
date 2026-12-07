package net.vorax;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.title.Title;
import org.bukkit.*;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.util.*;

final class Match implements Listener {
    record Q(UUID id, long since, int rating) {}

    static final class M {
        final UUID id = UUID.randomUUID();
        String kit, kitDisplay, arena;
        boolean ranked, live, ended;
        UUID a, b;
        long start;
        final Map<UUID, Integer> kills = new HashMap<>();
    }

    private final Vorax pl;
    private final Map<String, List<Q>> queues = new HashMap<>();
    private final Map<UUID, M> inMatch = new HashMap<>();
    private final Set<String> busy = new HashSet<>();
    private final Set<UUID> spectators = new HashSet<>();
    private final Map<UUID, Long> lastLeave = new HashMap<>();
    private final Map<UUID, UUID> lastOpponent = new HashMap<>();

    Match(Vorax pl) {
        this.pl = pl;
    }

    boolean inMatch(Player p) {
        return inMatch.containsKey(p.getUniqueId());
    }

    boolean sameMatch(Player a, Player b) {
        M m = inMatch.get(a.getUniqueId());
        return m != null && m == inMatch.get(b.getUniqueId()) && m.live;
    }

    boolean frozen(Player p) {
        M m = inMatch.get(p.getUniqueId());
        return m != null && !m.live;
    }

    int queuedCount() {
        int n = 0;
        for (List<Q> l : queues.values()) n += l.size();
        return n;
    }

    // ---------------- queue ----------------

    void join(Player p, String kit, boolean ranked) {
        State s = pl.st.get(p.getUniqueId());

        if (s == null || !s.playing()) return;

        if (inMatch(p)) {
            Vorax.say(p, "You are already in a match.", NamedTextColor.RED);
            return;
        }

        if (s.queueKey != null) {
            Vorax.say(p, "Already queued. Use /leavequeue.", NamedTextColor.RED);
            return;
        }

        if (!Cmds.mayQueue(p)) {
            Vorax.say(p, "Only the party leader can queue for a party.", NamedTextColor.RED);
            return;
        }

        if (System.currentTimeMillis() - lastLeave.getOrDefault(p.getUniqueId(), 0L) < 3000) {
            Vorax.say(p, "Wait a moment before re-queueing.", NamedTextColor.RED);
            return;
        }

        int rating = 1000;

        try {
            for (JsonElement e : s.profile.getAsJsonArray("ratings")) {
                if (e.getAsJsonObject().get("kit").getAsString().equals(kit))
                    rating = e.getAsJsonObject().get("rating").getAsInt();
            }
        } catch (Exception ignored) {}

        String key = kit + (ranked ? ":ranked" : ":unranked");

        queues.computeIfAbsent(key, k -> new ArrayList<>())
                .add(new Q(p.getUniqueId(), System.currentTimeMillis(), rating));

        s.queueKey = key;

        Vorax.say(p,
                "Queued for " + kit + (ranked ? " (ranked)" : " (unranked)")
                        + ". /leavequeue to cancel.",
                NamedTextColor.GREEN);
    }

    void leave(Player p) {
        State s = pl.st.get(p.getUniqueId());

        if (s == null || s.queueKey == null) {
            Vorax.say(p, "You are not queued.", NamedTextColor.GRAY);
            return;
        }

        List<Q> l = queues.get(s.queueKey);

        if (l != null)
            l.removeIf(q -> q.id().equals(p.getUniqueId()));

        s.queueKey = null;
        lastLeave.put(p.getUniqueId(), System.currentTimeMillis());

        Vorax.say(p, "Left the queue.", NamedTextColor.GRAY);
    }

    private int range(long waitMs) {
        try {
            JsonObject m = pl.remoteCfg.getAsJsonObject("matchmaking");

            return Math.min(
                    m.get("base_range").getAsInt()
                            + m.get("expand_per_10s").getAsInt() * (int) (waitMs / 10000),
                    m.get("max_range").getAsInt()
            );
        } catch (Exception e) {
            return 150 + 50 * (int) (waitMs / 10000);
        }
    }

    void tick() {
        long now = System.currentTimeMillis();

        for (Map.Entry<String, List<Q>> en : queues.entrySet()) {
            List<Q> l = en.getValue();
            boolean ranked = en.getKey().endsWith(":ranked");
            String kit = en.getKey().substring(0, en.getKey().indexOf(':'));

            l.sort(Comparator.comparingLong(Q::since));

            for (int i = 0; i < l.size(); i++) {
                Q a = l.get(i);
                Q best = null;

                for (int j = i + 1; j < l.size(); j++) {
                    Q b = l.get(j);

                    if (ranked) {
                        int d = Math.abs(a.rating() - b.rating());

                        if (d > range(now - a.since()) || d > range(now - b.since()))
                            continue;
                    }

                    if (best == null
                            || Math.abs(a.rating() - b.rating())
                            < Math.abs(a.rating() - best.rating())) {
                        best = b;
                    }
                }

                if (best == null) continue;

                String arena = freeArena();
                if (arena == null) return;

                Player pa = Bukkit.getPlayer(a.id());
                Player pb = Bukkit.getPlayer(best.id());

                l.remove(best);
                l.remove(a);
                i--;

                if (pa == null || pb == null) continue;

                start(pa, pb, kit, ranked, arena);
            }
        }

        long lim = pl.getConfig().getLong("afk-forfeit-seconds") * 1000L;

        for (M m : new ArrayList<>(new HashSet<>(inMatch.values()))) {
            if (!m.live || m.ended) continue;

            for (UUID u : new UUID[]{m.a, m.b}) {
                State s = pl.st.get(u);

                if (s != null && now - s.lastActivity > lim) {
                    finish(m, u.equals(m.a) ? m.b : m.a, "afk");
                    break;
                }
            }
        }
    }

    private String freeArena() {
        ConfigurationSection c = pl.getConfig().getConfigurationSection("arenas");
        if (c == null) return null;

        for (String k : c.getKeys(false))
            if (!busy.contains(k)) return k;

        return null;
    }

    private Location loc(String arena, String spawn) {
        ConfigurationSection c = pl.getConfig().getConfigurationSection("arenas." + arena);
        World w = Bukkit.getWorld(c.getString("world", "world"));
        ConfigurationSection s = c.getConfigurationSection(spawn);

        return new Location(
                w,
                s.getDouble("x"),
                s.getDouble("y"),
                s.getDouble("z"),
                (float) s.getDouble("yaw"),
                0f
        );
    }

    // ---------------- match lifecycle ----------------

    void start(Player a, Player b, String kit, boolean ranked, String arena) {
        M m = new M();

        m.kit = kit;
        m.ranked = ranked;
        m.a = a.getUniqueId();
        m.b = b.getUniqueId();
        m.arena = arena;

        busy.add(arena);
        m.kitDisplay = kit;

        JsonObject cfg = null;

        for (JsonElement e : pl.kits) {
            if (e.getAsJsonObject().get("name").getAsString().equals(kit)) {
                cfg = e.getAsJsonObject().getAsJsonObject("config");
                m.kitDisplay = e.getAsJsonObject().get("display").getAsString();
            }
        }

        int i = 0;

        for (Player p : new Player[]{a, b}) {
            State s = pl.st.get(p.getUniqueId());

            s.queueKey = null;
            s.lastActivity = System.currentTimeMillis();

            inMatch.put(p.getUniqueId(), m);
            m.kills.put(p.getUniqueId(), 0);

            spectators.remove(p.getUniqueId());

            p.setGameMode(GameMode.SURVIVAL);
            applyKit(p, cfg);
            p.teleport(loc(arena, i++ == 0 ? "spawn1" : "spawn2"));

            Vorax.say(p,
                    "Match found vs " + (p == a ? b : a).getName() + " — " + m.kitDisplay,
                    NamedTextColor.GREEN);
        }

        new org.bukkit.scheduler.BukkitRunnable() {
            int t = pl.getConfig().getInt("countdown-seconds");

            @Override
            public void run() {
                if (m.ended) {
                    cancel();
                    return;
                }

                if (t <= 0) {
                    m.live = true;
                    m.start = System.currentTimeMillis();

                    for (UUID u : new UUID[]{m.a, m.b}) {
                        Player p = Bukkit.getPlayer(u);

                        if (p != null)
                            p.showTitle(Title.title(
                                    Component.text("FIGHT", NamedTextColor.RED),
                                    Component.empty()
                            ));
                    }

                    cancel();
                    return;
                }

                for (UUID u : new UUID[]{m.a, m.b}) {
                    Player p = Bukkit.getPlayer(u);

                    if (p != null)
                        p.showTitle(Title.title(
                                Component.text(String.valueOf(t), NamedTextColor.WHITE),
                                Component.empty()
                        ));
                }

                t--;
            }
        }.runTaskTimer(pl, 0L, 20L);
    }

    void applyKit(Player p, JsonObject cfg) {
        p.getInventory().clear();
        p.getInventory().setArmorContents(new ItemStack[4]);
        p.getActivePotionEffects().forEach(e -> p.removePotionEffect(e.getType()));

        if (cfg == null) return;

        try {
            if (cfg.has("items")) {
                for (JsonElement e : cfg.getAsJsonArray("items")) {
                    JsonObject o = e.getAsJsonObject();

                    Material mat = Material.matchMaterial(o.get("material").getAsString());
                    if (mat == null) continue;

                    ItemStack it = new ItemStack(
                            mat,
                            o.has("amount") ? o.get("amount").getAsInt() : 1
                    );

                    if (o.has("enchants")) {
                        for (Map.Entry<String, JsonElement> en :
                                o.getAsJsonObject("enchants").entrySet()) {
                            Enchantment ench = Registry.ENCHANTMENT.get(
                                    NamespacedKey.minecraft(en.getKey().toLowerCase())
                            );

                            if (ench != null)
                                it.addUnsafeEnchantment(ench, en.getValue().getAsInt());
                        }
                    }

                    p.getInventory().setItem(o.get("slot").getAsInt(), it);
                }
            }

            if (cfg.has("armor")) {
                JsonObject a = cfg.getAsJsonObject("armor");

                p.getInventory().setHelmet(armor(a, "helmet"));
                p.getInventory().setChestplate(armor(a, "chestplate"));
                p.getInventory().setLeggings(armor(a, "leggings"));
                p.getInventory().setBoots(armor(a, "boots"));
            }

            if (cfg.has("effects")) {
                for (JsonElement e : cfg.getAsJsonArray("effects")) {
                    JsonObject o = e.getAsJsonObject();

                    PotionEffectType t = Registry.EFFECT.get(
                            NamespacedKey.minecraft(o.get("type").getAsString().toLowerCase())
                    );

                    if (t != null) {
                        p.addPotionEffect(new PotionEffect(
                                t,
                                20 * (o.has("seconds") ? o.get("seconds").getAsInt() : 600),
                                o.has("amplifier") ? o.get("amplifier").getAsInt() : 0
                        ));
                    }
                }
            }
        } catch (Exception ex) {
            pl.getLogger().warning("Bad kit config: " + ex.getMessage());
        }
    }

    private ItemStack armor(JsonObject a, String slot) {
        if (!a.has(slot)) return null;

        Material m = Material.matchMaterial(a.get(slot).getAsString());

        return m == null ? null : new ItemStack(m);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void damage(EntityDamageEvent e) {
        if (!(e.getEntity() instanceof Player v)) return;

        M m = inMatch.get(v.getUniqueId());
        if (m == null) return;

        if (!m.live) {
            e.setCancelled(true);
            return;
        }

        State vs = pl.st.get(v.getUniqueId());
        if (vs != null) vs.lastActivity = System.currentTimeMillis();

        if (e.isCancelled()) return;

        if (v.getHealth() - e.getFinalDamage() <= 0) {
            e.setCancelled(true);

            UUID w = v.getUniqueId().equals(m.a) ? m.b : m.a;
            m.kills.merge(w, 1, Integer::sum);

            finish(m, w, "kill");
        }
    }

    void onQuit(Player p) {
        State s = pl.st.get(p.getUniqueId());

        if (s != null && s.queueKey != null) {
            List<Q> l = queues.get(s.queueKey);

            if (l != null)
                l.removeIf(q -> q.id().equals(p.getUniqueId()));
        }

        M m = inMatch.get(p.getUniqueId());

        if (m != null && !m.ended)
            finish(m, p.getUniqueId().equals(m.a) ? m.b : m.a, "disconnect");

        spectators.remove(p.getUniqueId());
    }

    void finish(M m, UUID winner, String reason) {
        if (m.ended) return;

        m.ended = true;

        UUID loser = winner.equals(m.a) ? m.b : m.a;
        long dur = m.start == 0
                ? 0
                : (System.currentTimeMillis() - m.start) / 1000;

        JsonObject b = new JsonObject();

        b.addProperty("match_id", m.id.toString());
        b.addProperty("kit", m.kit);
        b.addProperty("ranked", m.ranked);
        b.addProperty("winner_uuid", winner.toString());
        b.addProperty("loser_uuid", loser.toString());
        b.addProperty("winner_kills", m.kills.getOrDefault(winner, 0));
        b.addProperty("loser_kills", m.kills.getOrDefault(loser, 0));
        b.addProperty("duration_s", dur);

        Player pw = Bukkit.getPlayer(winner);
        Player pl2 = Bukkit.getPlayer(loser);

        String wn = pw != null ? pw.getName() : "?";
        String ln = pl2 != null ? pl2.getName() : "?";

        lastOpponent.put(winner, loser);
        lastOpponent.put(loser, winner);

        for (Player p : new Player[]{pw, pl2}) {
            if (p != null) {
                p.setHealth(p.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH).getValue());
                p.setFoodLevel(20);
                p.setFireTicks(0);
            }
        }

        pl.api.post("/server/match", b, null).thenAccept(r -> Vorax.sync(() -> {
            if (r.down()) {
                pl.pending.add(b);
                pl.savePending();

                for (Player p : new Player[]{pw, pl2}) {
                    if (p != null)
                        Vorax.say(p,
                                "Account service unavailable: your result is saved and will be applied automatically.",
                                NamedTextColor.YELLOW);
                }
                return;
            }

            if (!r.ok()) {
                pl.getLogger().warning("Match rejected: " + r.msg());
                return;
            }

            if (r.json().get("duplicate") != null
                    && r.json().get("duplicate").getAsBoolean()) return;

            if (pw != null)
                Ui.results(pw,
                        r.json().getAsJsonObject("winner"),
                        m.kitDisplay, ln, m.ranked,
                        m.kills.getOrDefault(winner, 0),
                        m.kills.getOrDefault(loser, 0));

            if (pl2 != null)
                Ui.results(pl2,
                        r.json().getAsJsonObject("loser"),
                        m.kitDisplay, wn, m.ranked,
                        m.kills.getOrDefault(loser, 0),
                        m.kills.getOrDefault(winner, 0));

            for (Player p : new Player[]{pw, pl2}) {
                if (p != null) {
                    Flow.refreshProfile(p);

                    JsonObject res = r.json().getAsJsonObject(p == pw ? "winner" : "loser");

                    if (!res.get("old_rank").getAsString().equals(res.get("rank").getAsString())) {
                        p.showTitle(Title.title(
                                Component.text(res.get("rank").getAsString(), NamedTextColor.GOLD),
                                Component.text(
                                        res.get("old_rank").getAsString()
                                                + " → " + res.get("rank").getAsString(),
                                        NamedTextColor.GRAY
                                )
                        ));
                    }
                }
            }
        }));

        Bukkit.getScheduler().runTaskLater(pl, () -> {
            for (UUID u : new UUID[]{m.a, m.b}) {
                inMatch.remove(u);

                Player p = Bukkit.getPlayer(u);

                if (p != null && pl.st.containsKey(u))
                    Flow.toLobby(p);
            }

            busy.remove(m.arena);
        }, 80L);
    }

    void spectate(Player p, Player target) {
        M m = inMatch.get(target.getUniqueId());

        if (m == null) {
            Vorax.say(p, "That player is not in a match.", NamedTextColor.RED);
            return;
        }

        if (inMatch(p)) return;

        spectators.add(p.getUniqueId());
        p.setGameMode(GameMode.SPECTATOR);
        p.teleport(target);

        Vorax.say(p, "Spectating. Use /spectate leave to return.", NamedTextColor.GRAY);
    }

    void stopSpectating(Player p) {
        if (spectators.remove(p.getUniqueId()))
            Flow.toLobby(p);
    }

    UUID lastOpponent(UUID u) {
        return lastOpponent.get(u);
    }
}
