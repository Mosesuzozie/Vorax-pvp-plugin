package net.vorax;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.papermc.paper.chat.ChatRenderer;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.*;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.*;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

final class Gate implements Listener {
    private final Vorax pl;
    private final Map<String, Deque<Long>> joins = new ConcurrentHashMap<>();

    private static final Set<String> ALLOWED = Set.of(
            "login", "register", "verify", "link", "recover"
    );

    private static final Pattern URLISH = Pattern.compile(
            "(?i)(https?://|www\\.|\\b[a-z0-9-]+\\.(com|net|gg|org|io)\\b)"
    );

    Gate(Vorax pl) {
        this.pl = pl;
    }

    State s(Player p) {
        return pl.st.get(p.getUniqueId());
    }

    boolean locked(Player p) {
        State s = s(p);
        return s == null || !s.playing();
    }

    // ---------------- connection ----------------

    @EventHandler
    public void preLogin(AsyncPlayerPreLoginEvent e) {
        String ip = e.getAddress().getHostAddress();
        long now = System.currentTimeMillis();

        Deque<Long> d = joins.computeIfAbsent(ip, k -> new ArrayDeque<>());

        synchronized (d) {
            while (!d.isEmpty() && now - d.peekFirst() > 60_000)
                d.pollFirst();

            if (d.size() >= pl.getConfig().getInt("join-throttle-per-minute")) {
                e.disallow(
                        AsyncPlayerPreLoginEvent.Result.KICK_OTHER,
                        Component.text("Too many connections. Slow down.")
                );
                return;
            }

            d.addLast(now);
        }
    }

    @EventHandler
    public void login(PlayerLoginEvent e) {
        if (pl.getConfig().getBoolean("maintenance")
                && !e.getPlayer().hasPermission("vorax.maintenance.bypass")) {
            e.disallow(
                    PlayerLoginEvent.Result.KICK_OTHER,
                    Component.text("The network is under maintenance. Please check back soon.")
            );
        }
    }

    @EventHandler
    public void join(PlayerJoinEvent e) {
        e.joinMessage(null);
        begin(e.getPlayer());
    }

    void begin(Player p) {
        pl.st.put(p.getUniqueId(), new State(p.getUniqueId()));
        p.setGameMode(GameMode.ADVENTURE);
        p.getInventory().clear();
        p.teleport(pl.verifySpawn);

        Bukkit.getScheduler().runTaskLater(pl, () -> {
            if (p.isOnline()) Flow.challenge(p);
        }, 20L);
    }

    void authTimeouts() {
        long lim = pl.getConfig().getLong("auth-timeout-seconds") * 1000L;
        long now = System.currentTimeMillis();

        for (Player p : Bukkit.getOnlinePlayers()) {
            State s = s(p);

            if (s != null && !s.playing() && now - s.joinedAt > lim)
                p.kick(Component.text("Verification/login timed out."));
        }
    }

    @EventHandler
    public void quit(PlayerQuitEvent e) {
        e.quitMessage(null);

        Player p = e.getPlayer();
        State s = s(p);

        if (s != null && s.playing()) {
            pl.match.onQuit(p);
            Cmds.partyLeave(p);
            flushPlaytime(p);

            for (UUID u : s.friends) {
                Player f = Bukkit.getPlayer(u);
                State fs = f == null ? null : s(f);

                if (fs != null && fs.playing()
                        && fs.setting("notify_friends")
                        && s.setting("online_status")) {
                    Vorax.say(f, "Your friend " + p.getName() + " went offline.", NamedTextColor.GRAY);
                }
            }
        }

        pl.st.remove(p.getUniqueId());
    }

    static void flushPlaytime(Player p) {
        State s = Vorax.I.st.get(p.getUniqueId());

        if (s == null || !s.playing()) return;

        long secs = (System.currentTimeMillis() - s.joinedAt) / 1000;
        s.joinedAt = System.currentTimeMillis();

        JsonObject b = new JsonObject();
        b.addProperty("uuid", p.getUniqueId().toString());
        b.addProperty("seconds", Math.min(secs, 86400));

        Vorax.I.api.post("/server/playtime", b, null);
    }

    // ---------------- hard lock ----------------

    @EventHandler(priority = EventPriority.LOWEST)
    public void cmd(PlayerCommandPreprocessEvent e) {
        if (!locked(e.getPlayer())) return;

        String c = e.getMessage().substring(1).split(" ")[0].toLowerCase();

        if (!ALLOWED.contains(c)) {
            e.setCancelled(true);
            Vorax.say(e.getPlayer(), "Complete verification and login first.", NamedTextColor.RED);
        }
    }

    @EventHandler
    public void move(PlayerMoveEvent e) {
        Player p = e.getPlayer();
        State s = s(p);

        if (s == null) return;

        if (e.hasChangedPosition())
            s.lastActivity = System.currentTimeMillis();

        if (!s.playing()) {
            if (!p.getWorld().equals(pl.verifyWorld)
                    || e.getTo().distanceSquared(pl.verifySpawn) > 36) {
                e.setTo(pl.verifySpawn);
            }
        } else if (pl.match.frozen(p) && e.hasChangedPosition()) {
            e.setTo(e.getFrom().setDirection(e.getTo().getDirection()));
        }
    }

    @EventHandler
    public void tp(PlayerTeleportEvent e) {
        if (locked(e.getPlayer())
                && !e.getTo().getWorld().equals(pl.verifyWorld)) {
            e.setCancelled(true);
        }
    }

    @EventHandler
    public void portal(PlayerPortalEvent e) {
        if (locked(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler
    public void interact(PlayerInteractEvent e) {
        Player p = e.getPlayer();

        if (locked(p)) {
            e.setCancelled(true);
            return;
        }

        if (e.getItem() != null
                && e.getItem().getType() == Material.COMPASS
                && !pl.match.inMatch(p)
                && e.getAction().isRightClick()) {
            e.setCancelled(true);
            Ui.mainMenu(p);
        }
    }

    @EventHandler
    public void drop(PlayerDropItemEvent e) {
        if (locked(e.getPlayer()) || !pl.match.inMatch(e.getPlayer()))
            e.setCancelled(true);
    }

    @EventHandler
    public void pickup(EntityPickupItemEvent e) {
        if (e.getEntity() instanceof Player p
                && (locked(p) || !pl.match.inMatch(p))) {
            e.setCancelled(true);
        }
    }

    @EventHandler
    public void swap(PlayerSwapHandItemsEvent e) {
        if (locked(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler
    public void inv(InventoryClickEvent e) {
        if (e.getWhoClicked() instanceof Player p
                && (locked(p) || !pl.match.inMatch(p))
                && p.getGameMode() != GameMode.CREATIVE) {
            e.setCancelled(true);
        }
    }

    @EventHandler
    public void breakB(BlockBreakEvent e) {
        if (e.getPlayer().getGameMode() != GameMode.CREATIVE)
            e.setCancelled(true);
    }

    @EventHandler
    public void place(BlockPlaceEvent e) {
        if (e.getPlayer().getGameMode() != GameMode.CREATIVE)
            e.setCancelled(true);
    }

    @EventHandler
    public void hunger(FoodLevelChangeEvent e) {
        if (e.getEntity() instanceof Player p && !pl.match.inMatch(p)) {
            e.setCancelled(true);
            p.setFoodLevel(20);
        }
    }

    @EventHandler
    public void dmg(EntityDamageEvent e) {
        if (e.getEntity() instanceof Player p && !pl.match.inMatch(p))
            e.setCancelled(true);
    }

    // ---------------- chat ----------------

    @EventHandler(priority = EventPriority.HIGH)
    public void chat(AsyncChatEvent e) {
        Player p = e.getPlayer();
        State s = s(p);

        if (s == null || !s.playing()) {
            e.setCancelled(true);
            return;
        }

        String raw = PlainTextComponentSerializer.plainText().serialize(e.message());
        long now = System.currentTimeMillis();

        if (s.mute != null) {
            e.setCancelled(true);
            Vorax.say(p, "You are muted: " + s.mute.get("reason").getAsString(), NamedTextColor.RED);
            return;
        }

        if (now - s.lastChatAt < 1200 || raw.equalsIgnoreCase(s.lastChat)) {
            e.setCancelled(true);
            Vorax.say(p, "Slow down / don't repeat messages.", NamedTextColor.RED);
            return;
        }

        if (URLISH.matcher(raw).find() && !p.hasPermission("vorax.staff")) {
            e.setCancelled(true);
            Vorax.say(p, "Links are not allowed in chat.", NamedTextColor.RED);
            return;
        }

        s.lastChatAt = now;
        s.lastChat = raw;

        synchronized (s.recentChat) {
            s.recentChat.addLast(raw);
            while (s.recentChat.size() > 8) s.recentChat.pollFirst();
        }

        final String myName = p.getName().toLowerCase();

        e.viewers().removeIf(a -> {
            if (!(a instanceof Player v) || v.equals(p)) return false;

            State vs = s(v);

            return vs == null || !vs.playing()
                    || vs.blocked.contains(myName)
                    || s.blocked.contains(v.getName().toLowerCase());
        });

        Component prefix = Component.empty();
        TextColor nameColor = NamedTextColor.GRAY;

        try {
            JsonObject eq = s.profile.getAsJsonObject("equipped");

            if (eq.has("chat_tag")) {
                prefix = Component.text(
                        pl.cosmetics.get(eq.get("chat_tag").getAsString())
                                .getAsJsonObject("data").get("text").getAsString() + " ",
                        NamedTextColor.RED
                );
            }

            if (eq.has("name_color")) {
                TextColor c = TextColor.fromHexString(
                        pl.cosmetics.get(eq.get("name_color").getAsString())
                                .getAsJsonObject("data").get("color").getAsString()
                );

                if (c != null) nameColor = c;
            }
        } catch (Exception ignored) {}

        String rank = bestRank(s.profile);
        final Component pre = prefix;
        final TextColor nc = nameColor;

        e.renderer(ChatRenderer.viewerUnaware((src, name, msg) ->
                Component.text("[" + rank + "] ", NamedTextColor.DARK_GRAY)
                        .append(pre)
                        .append(Component.text(src.getName(), nc))
                        .append(Component.text(": ", NamedTextColor.DARK_GRAY))
                        .append(msg.color(NamedTextColor.WHITE))
        ));
    }

    static String bestRank(JsonObject profile) {
        List<String> order = List.of(
                "HT1", "LT1", "HT2", "LT2", "HT3",
                "LT3", "HT4", "LT4", "HT5", "LT5"
        );

        int best = 99;

        try {
            for (JsonElement e : profile.getAsJsonArray("ratings")) {
                best = Math.min(best,
                        order.indexOf(e.getAsJsonObject().get("rank").getAsString()) < 0
                                ? 99
                                : order.indexOf(e.getAsJsonObject().get("rank").getAsString()));
            }
        } catch (Exception ignored) {}

        return best == 99 ? "Unranked" : order.get(best);
    }

    // ---------------- anti-cheat ----------------

    @EventHandler
    public void animation(PlayerAnimationEvent e) {
        State s = s(e.getPlayer());

        if (s == null || !s.playing()) return;

        long now = System.currentTimeMillis();

        if (now - s.cpsWindow > 1000) {
            s.cpsWindow = now;
            s.clicks = 0;
        }

        if (++s.clicks > pl.getConfig().getInt("anticheat.max-cps"))
            flag(e.getPlayer(), s, "cps", s.clicks);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void hit(EntityDamageByEntityEvent e) {
        if (!(e.getDamager() instanceof Player a)
                || !(e.getEntity() instanceof Player v)) return;

        State s = s(a);

        if (s == null || !pl.match.inMatch(a) || !pl.match.sameMatch(a, v)) {
            e.setCancelled(true);
            return;
        }

        double reach = a.getEyeLocation().distance(
                v.getLocation().add(0, v.getHeight() / 2, 0)
        );

        if (reach > pl.getConfig().getDouble("anticheat.max-reach")) {
            e.setCancelled(true);
            flag(a, s, "reach", Math.round(reach * 100) / 100.0);
        }
    }

    private void flag(Player p, State s, String check, double value) {
        s.vl++;

        if (s.vl % pl.getConfig().getInt("anticheat.alert-vl") != 0)
            return;

        for (Player st : Bukkit.getOnlinePlayers()) {
            if (st.hasPermission("vorax.staff")) {
                Vorax.say(st,
                        "[AC] " + p.getName() + " flagged " + check
                                + " (" + value + ") vl=" + s.vl,
                        NamedTextColor.GOLD);
            }
        }

        JsonObject b = new JsonObject();
        b.addProperty("uuid", p.getUniqueId().toString());
        b.addProperty("check", check);
        b.addProperty("vl", s.vl);

        JsonObject ev = new JsonObject();
        ev.addProperty("value", value);
        b.add("evidence", ev);

        pl.api.post("/server/anticheat", b, null);
    }
}
