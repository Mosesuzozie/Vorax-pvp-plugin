package net.vorax;

import com.google.gson.*;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.*;

final class Cmds implements CommandExecutor {
    private final Vorax pl;
    Cmds(Vorax pl) { this.pl = pl; }

    static final class Party {
        UUID leader;
        final Set<UUID> members = new LinkedHashSet<>();
        final Set<UUID> invites = new HashSet<>();
    }

    private static final Map<UUID, Party> parties = new HashMap<>();
    private static final Map<UUID, Party> invitedTo = new HashMap<>();
    private static final Map<UUID, String[]> duels = new HashMap<>();

    static boolean mayQueue(Player p) {
        Party x = parties.get(p.getUniqueId());
        return x == null || x.leader.equals(p.getUniqueId());
    }

    static void partyLeave(Player p) {
        Party x = parties.remove(p.getUniqueId());
        if (x == null) return;

        x.members.remove(p.getUniqueId());

        for (UUID u : x.members) {
            Player m = Bukkit.getPlayer(u);
            if (m != null)
                Vorax.say(m, p.getName() + " left the party.", NamedTextColor.YELLOW);
        }

        if (x.members.size() <= 1) {
            for (UUID u : x.members) parties.remove(u);
        } else if (x.leader.equals(p.getUniqueId())) {
            x.leader = x.members.iterator().next();
            Player l = Bukkit.getPlayer(x.leader);
            if (l != null)
                Vorax.say(l, "You are now the party leader.", NamedTextColor.GOLD);
        }
    }

    private static void partyMsg(Party x, String msg) {
        for (UUID u : x.members) {
            Player m = Bukkit.getPlayer(u);
            if (m != null) Vorax.say(m, msg, NamedTextColor.LIGHT_PURPLE);
        }
    }

    private static JsonObject obj(String... kv) {
        JsonObject o = new JsonObject();
        for (int i = 0; i + 1 < kv.length; i += 2)
            o.addProperty(kv[i], kv[i + 1]);
        return o;
    }

    private static String join(String[] a, int from) {
        return String.join(" ", Arrays.copyOfRange(a, from, a.length));
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] a) {
        if (!(sender instanceof Player p)) {
            sender.sendMessage("Players only (use the website dashboard for console administration).");
            return true;
        }

        State s = pl.st.get(p.getUniqueId());
        if (s == null) return true;

        String c = cmd.getName();

        switch (c) {
            case "verify" -> {
                if (a.length >= 2) Flow.submit(p, a[0], a[1]);
                else Vorax.say(p, "/verify <answer> <code>", NamedTextColor.RED);
                return true;
            }
            case "register" -> {
                if (a.length == 3) Flow.register(p, a[0], a[1], a[2]);
                else Vorax.say(p, "/register <username> <password> <password>", NamedTextColor.RED);
                return true;
            }
            case "login" -> {
                if (a.length == 2) Flow.login(p, a[0], a[1]);
                else Vorax.say(p, "/login <username> <password>", NamedTextColor.RED);
                return true;
            }
            case "link" -> {
                if (a.length == 1) Flow.link(p, a[0]);
                else Vorax.say(p, "/link <code>", NamedTextColor.RED);
                return true;
            }
            case "recover" -> {
                if (a.length == 1) Flow.recover(p, a[0]);
                else Vorax.say(p, "/recover <new password>", NamedTextColor.RED);
                return true;
            }
            default -> { }
        }

        if (!s.playing()) {
            Vorax.say(p, "Complete verification and login first.", NamedTextColor.RED);
            return true;
        }

        switch (c) {
            case "menu" -> Ui.mainMenu(p);
            case "leavequeue" -> pl.match.leave(p);
            case "spectate" -> {
                if (a.length == 1 && a[0].equalsIgnoreCase("leave"))
                    pl.match.stopSpectating(p);
                else if (a.length == 1) {
                    Player t = Bukkit.getPlayerExact(a[0]);
                    if (t != null) pl.match.spectate(p, t);
                    else Vorax.say(p, "Player not found.", NamedTextColor.RED);
                }
            }
            case "party" -> party(p, s, a);
            case "pc" -> {
                Party x = parties.get(p.getUniqueId());
                if (x == null)
                    Vorax.say(p, "You are not in a party.", NamedTextColor.RED);
                else
                    partyMsg(x, "[Party] " + p.getName() + ": " + join(a, 0));
            }
            case "friend" -> friend(p, a);
            case "msg" -> msg(p, s, a);
            case "reply" -> {
                if (s.lastMsg == null || Bukkit.getPlayer(s.lastMsg) == null)
                    Vorax.say(p, "Nobody to reply to.", NamedTextColor.RED);
                else
                    msg(p, s, concat(Bukkit.getPlayer(s.lastMsg).getName(), a));
            }
            case "ignore" -> {
                if (a.length != 1) return false;
                blockAct(p, s, "block", a[0]);
            }
            case "unblock" -> {
                if (a.length != 1) return false;
                blockAct(p, s, "unblock", a[0]);
            }
            case "report" -> Ui.report(p, a.length > 0 ? a[0] : "");
            case "reports" -> reports(p);
            case "punish" -> punish(p, a);
            case "sc" -> {
                for (Player t : Bukkit.getOnlinePlayers())
                    if (t.hasPermission("vorax.staff"))
                        Vorax.say(t, "[Staff] " + p.getName() + ": " + join(a, 0), NamedTextColor.AQUA);
            }
            case "duel" -> duel(p, s, a);
            case "vorax" -> admin(p, a);
            default -> { return false; }
        }

        return true;
    }

    private static String[] concat(String first, String[] rest) {
        String[] r = new String[rest.length + 1];
        r[0] = first;
        System.arraycopy(rest, 0, r, 1, rest.length);
        return r;
    }

    private void party(Player p, State s, String[] a) {
        String sub = a.length > 0 ? a[0].toLowerCase() : "list";
        UUID me = p.getUniqueId();
        Party x = parties.get(me);

        switch (sub) {
            case "create" -> {
                if (x != null) {
                    Vorax.say(p, "Already in a party.", NamedTextColor.RED);
                    return;
                }
                x = new Party();
                x.leader = me;
                x.members.add(me);
                parties.put(me, x);
                Vorax.say(p, "Party created.", NamedTextColor.GREEN);
            }
            case "invite" -> {
                if (a.length < 2) return;
                Player t = Bukkit.getPlayerExact(a[1]);
                State ts = t == null ? null : pl.st.get(t.getUniqueId());

                if (t == null || ts == null || !ts.playing()) {
                    Vorax.say(p, "Player not online.", NamedTextColor.RED);
                    return;
                }

                if (ts.blocked.contains(p.getName().toLowerCase())
                        || s.blocked.contains(t.getName().toLowerCase())
                        || !ts.setting("party_invites")) {
                    Vorax.say(p, "That player is not accepting invites.", NamedTextColor.RED);
                    return;
                }

                if (x == null) {
                    x = new Party();
                    x.leader = me;
                    x.members.add(me);
                    parties.put(me, x);
                }

                if (!x.leader.equals(me)) {
                    Vorax.say(p, "Only the leader can invite.", NamedTextColor.RED);
                    return;
                }

                if (parties.containsKey(t.getUniqueId())) {
                    Vorax.say(p, "They are already in a party.", NamedTextColor.RED);
                    return;
                }

                x.invites.add(t.getUniqueId());
                invitedTo.put(t.getUniqueId(), x);

                Vorax.say(t, p.getName() + " invited you to a party. /party accept", NamedTextColor.LIGHT_PURPLE);
                Vorax.say(p, "Invited " + t.getName(), NamedTextColor.GREEN);
            }
            case "accept" -> {
                Party inv = invitedTo.remove(me);
                if (inv == null || !inv.invites.remove(me) || parties.containsKey(me)) {
                    Vorax.say(p, "No invitation.", NamedTextColor.RED);
                    return;
                }
                inv.members.add(me);
                parties.put(me, inv);
                partyMsg(inv, p.getName() + " joined the party.");
            }
            case "decline" -> {
                Party inv = invitedTo.remove(me);
                if (inv != null) inv.invites.remove(me);
            }
            case "leave" -> {
                if (x == null)
                    Vorax.say(p, "Not in a party.", NamedTextColor.RED);
                else {
                    partyLeave(p);
                    Vorax.say(p, "Left the party.", NamedTextColor.GRAY);
                }
            }
            case "kick" -> {
                if (x == null || !x.leader.equals(me) || a.length < 2) return;
                Player t = Bukkit.getPlayerExact(a[1]);
                if (t == null || !x.members.contains(t.getUniqueId()) || t.equals(p)) return;
                partyLeave(t);
                Vorax.say(t, "You were kicked from the party.", NamedTextColor.RED);
            }
            case "transfer" -> {
                if (x == null || !x.leader.equals(me) || a.length < 2) return;
                Player t = Bukkit.getPlayerExact(a[1]);
                if (t == null || !x.members.contains(t.getUniqueId())) return;
                x.leader = t.getUniqueId();
                partyMsg(x, t.getName() + " is now the party leader.");
            }
            default -> {
                if (x == null)
                    Vorax.say(p, "You are not in a party. /party create", NamedTextColor.GRAY);
                else {
                    StringBuilder sb = new StringBuilder();
                    for (UUID u : x.members) {
                        Player m = Bukkit.getPlayer(u);
                        sb.append(m == null ? "?" : m.getName())
                                .append(u.equals(x.leader) ? "★ " : " ");
                    }
                    Vorax.say(p, "Party: " + sb, NamedTextColor.LIGHT_PURPLE);
                }
            }
        }
    }

    private void friend(Player p, String[] a) {
        String sub = a.length > 0 ? a[0].toLowerCase() : "list";
        if (sub.equals("list")) {
            Ui.friends(p);
            return;
        }
        if (a.length < 2) {
            Vorax.say(p, "/friend <add|accept|decline|remove|block> <player>", NamedTextColor.RED);
            return;
        }
        friendAct(p, sub, a[1]);
    }

    static void friendAct(Player p, String act, String name) {
        String path = switch (act) {
            case "add" -> "request";
            case "accept", "decline", "remove" -> act;
            case "block" -> "block";
            default -> null;
        };

        if (path == null || name.isBlank()) return;

        Vorax.I.api.post(
                "/server/player/" + p.getUniqueId() + "/friends/" + path,
                obj("name", name.trim()), null
        ).thenAccept(r -> Vorax.sync(() -> {
            if (!r.ok()) {
                Vorax.say(p, r.msg(), NamedTextColor.RED);
                return;
            }

            Player t = Bukkit.getPlayerExact(name.trim());
            State ts = t == null ? null : Vorax.I.st.get(t.getUniqueId());

            String st = r.json() != null && r.json().has("status")
                    ? r.json().get("status").getAsString() : "";

            Vorax.say(p, switch (act) {
                case "add" -> st.equals("friends")
                        ? "You are now friends with " + name
                        : "Friend request sent to " + name;
                case "accept" -> "You are now friends with " + name;
                case "remove" -> "Removed " + name;
                default -> "Done";
            }, NamedTextColor.GREEN);

            if (t != null && ts != null && ts.playing() && ts.setting("notify_friends")) {
                if (act.equals("add") && st.equals("pending"))
                    Vorax.say(t, p.getName() + " sent you a friend request. /friend accept " + p.getName(), NamedTextColor.AQUA);

                if (act.equals("accept") || st.equals("friends")) {
                    Vorax.say(t, p.getName() + " accepted your friend request.", NamedTextColor.GREEN);
                    ts.friends.add(p.getUniqueId());
                    Vorax.I.st.get(p.getUniqueId()).friends.add(t.getUniqueId());
                }
            }
        }));
    }

    private void msg(Player p, State s, String[] a) {
        if (a.length < 2) {
            Vorax.say(p, "/msg <player> <message>", NamedTextColor.RED);
            return;
        }

        Player t = Bukkit.getPlayerExact(a[0]);
        State ts = t == null ? null : pl.st.get(t.getUniqueId());

        if (t == null || ts == null || !ts.playing()) {
            Vorax.say(p, "Player not online.", NamedTextColor.RED);
            return;
        }

        if (s.mute != null) {
            Vorax.say(p, "You are muted.", NamedTextColor.RED);
            return;
        }

        if (ts.blocked.contains(p.getName().toLowerCase())
                || s.blocked.contains(t.getName().toLowerCase())
                || !ts.setting("private_messages")) {
            Vorax.say(p, "That player is not accepting messages.", NamedTextColor.RED);
            return;
        }

        String m = join(a, 1);
        t.sendMessage(Component.text("[" + p.getName() + " → you] " + m, NamedTextColor.LIGHT_PURPLE));
        p.sendMessage(Component.text("[you → " + t.getName() + "] " + m, NamedTextColor.LIGHT_PURPLE));

        ts.lastMsg = p.getUniqueId();
        s.lastMsg = t.getUniqueId();
    }

    private void blockAct(Player p, State s, String act, String name) {
        pl.api.post("/server/player/" + p.getUniqueId() + "/" + act, obj("name", name), null)
                .thenAccept(r -> Vorax.sync(() -> {
                    if (!r.ok()) {
                        Vorax.say(p, r.msg(), NamedTextColor.RED);
                        return;
                    }

                    if (act.equals("block")) {
                        s.blocked.add(name.toLowerCase());
                        Vorax.say(p, "Blocked " + name, NamedTextColor.GREEN);
                    } else {
                        s.blocked.remove(name.toLowerCase());
                        Vorax.say(p, "Unblocked " + name, NamedTextColor.GREEN);
                    }
                }));
    }

    static void cosmetic(Player p, String act, String arg) {
        JsonObject body = act.equals("unequip") ? obj("type", arg) : obj("slug", arg);

        Vorax.I.api.post("/server/player/" + p.getUniqueId() + "/cosmetics/" + act, body, null)
                .thenAccept(r -> Vorax.sync(() -> {
                    Vorax.say(p, r.ok() ? "Done." : r.msg(),
                            r.ok() ? NamedTextColor.GREEN : NamedTextColor.RED);

                    if (r.ok()) {
                        Flow.refreshProfile(p);
                        Bukkit.getScheduler().runTaskLater(Vorax.I, () -> {
                            if (p.isOnline()) Ui.cosmetics(p);
                        }, 15L);
                    }
                }));
    }

    static void submitReport(Player p, String target, String reason, String details) {
        JsonObject b = obj("target", target, "reason", reason, "description", details);
        Player t = Bukkit.getPlayerExact(target);
        State ts = t == null ? null : Vorax.I.st.get(t.getUniqueId());

        if (ts != null) {
            JsonArray ev = new JsonArray();
            synchronized (ts.recentChat) {
                for (String l : ts.recentChat) {
                    JsonObject o = obj("type", "chat", "text", l);
                    ev.add(o);
                }
            }
            b.add("evidence", ev);
        }

        Vorax.I.api.post("/server/player/" + p.getUniqueId() + "/report", b, null)
                .thenAccept(r -> Vorax.sync(() -> {
                    Vorax.say(p, r.ok() ? "Report submitted. Staff will review it." : r.msg(),
                            r.ok() ? NamedTextColor.GREEN : NamedTextColor.RED);

                    if (r.ok())
                        for (Player st : Bukkit.getOnlinePlayers())
                            if (st.hasPermission("vorax.staff"))
                                Vorax.say(st, "New report: " + target + " (" + reason + ")  /reports", NamedTextColor.GOLD);
                }));
    }

    static void reports(Player p) {
        if (!p.hasPermission("vorax.staff")) return;

        Vorax.I.api.get("/staff/reports?status=pending", p.getUniqueId())
                .thenAccept(r -> Vorax.sync(() -> {
                    if (!r.ok()) {
                        Vorax.say(p, r.msg(), NamedTextColor.RED);
                        return;
                    }

                    List<Ui.Btn> b = new ArrayList<>();
                    int n = 0;

                    for (JsonElement e : r.json().getAsJsonArray("items")) {
                        if (n++ >= 10) break;
                        JsonObject o = e.getAsJsonObject();
                        b.add(new Ui.Btn("#" + o.get("id").getAsInt() + " "
                                + o.get("target").getAsString() + " — "
                                + o.get("reason").getAsString(),
                                (v, pp) -> reportDetail(pp, o)));
                    }

                    b.add(new Ui.Btn("Close", (v, pp) -> {}));
                    Ui.show(p, "Pending reports", List.of(n + " pending"), List.of(), b, true);
                }));
    }

    private static void reportDetail(Player p, JsonObject o) {
        List<String> body = new ArrayList<>(List.of(
                "Reported: " + o.get("target").getAsString(),
                "By: " + o.get("reporter").getAsString(),
                "Reason: " + o.get("reason").getAsString(),
                "Details: " + o.get("description").getAsString(),
                "Evidence items: " + o.getAsJsonArray("evidence").size()
        ));

        for (JsonElement ev : o.getAsJsonArray("evidence"))
            body.add(" • " + ev.getAsJsonObject().get("text").getAsString());

        List<Ui.Btn> b = new ArrayList<>();

        for (String act : new String[]{"investigate", "accept", "reject", "close"}) {
            b.add(new Ui.Btn(act.substring(0, 1).toUpperCase() + act.substring(1), (v, pp) -> {
                JsonObject body2 = obj("action", act);
                String note = Ui.t(v, "note").trim();
                if (!note.isEmpty()) body2.addProperty("note", note);

                Vorax.I.api.post("/staff/reports/" + o.get("id").getAsInt(), body2, pp.getUniqueId())
                        .thenAccept(r -> Vorax.sync(() ->
                                Vorax.say(pp,
                                        r.ok() ? "Report updated (no automatic punishment is applied)." : r.msg(),
                                        r.ok() ? NamedTextColor.GREEN : NamedTextColor.RED)));
            }));
        }

        b.add(new Ui.Btn("Back", (v, pp) -> reports(pp)));

        Ui.show(p, "Report #" + o.get("id").getAsInt(), body,
                List.of(Ui.text("note", "Investigation note (optional)", 300)), b, true);
    }

    private void punish(Player p, String[] a) {
        if (a.length < 4) {
            Vorax.say(p, "/punish <player> <ban|mute|warn|kick> <1h|7d|perm> <reason...>", NamedTextColor.RED);
            return;
        }

        String type = a[1].toLowerCase();
        Long dur = parseDur(a[2]);
        JsonObject b = obj("target", a[0], "type", type, "reason", join(a, 3));

        if (dur != null) b.addProperty("duration_s", dur);
        else if (!a[2].equalsIgnoreCase("perm") && !type.equals("warn") && !type.equals("kick")) {
            Vorax.say(p, "Duration like 30m, 12h, 7d or perm.", NamedTextColor.RED);
            return;
        }

        if (type.equals("warn") || type.equals("kick")) b.remove("duration_s");

        pl.api.post("/staff/punish", b, p.getUniqueId()).thenAccept(r -> Vorax.sync(() -> {
            if (!r.ok()) {
                Vorax.say(p, r.msg(), NamedTextColor.RED);
                return;
            }

            Vorax.say(p, "Punishment #" + r.json().get("id").getAsInt() + " issued.", NamedTextColor.GREEN);

            Player t = Bukkit.getPlayerExact(a[0]);
            if (t == null) return;

            State ts = pl.st.get(t.getUniqueId());
            String reason = join(a, 3);

            switch (type) {
                case "ban", "kick" ->
                        t.kick(Component.text((type.equals("ban") ? "You have been banned: " : "You were kicked: ") + reason));
                case "mute" -> {
                    if (ts != null) ts.mute = obj("reason", reason);
                    Vorax.say(t, "You have been muted: " + reason, NamedTextColor.RED);
                }
                default -> Vorax.say(t, "Warning: " + reason, NamedTextColor.RED);
            }
        }));
    }

    private static Long parseDur(String s) {
        try {
            char u = s.charAt(s.length() - 1);
            long n = Long.parseLong(s.substring(0, s.length() - 1));
            return switch (u) {
                case 'm' -> n * 60;
                case 'h' -> n * 3600;
                case 'd' -> n * 86400;
                default -> null;
            };
        } catch (Exception e) {
            return null;
        }
    }

    private void duel(Player p, State s, String[] a) {
        if (a.length == 1 && a[0].equalsIgnoreCase("accept")) {
            String[] d = duels.remove(p.getUniqueId());
            if (d == null || Long.parseLong(d[2]) < System.currentTimeMillis()) {
                Vorax.say(p, "No pending duel.", NamedTextColor.RED);
                return;
            }

            Player f = Bukkit.getPlayer(UUID.fromString(d[0]));
            if (f == null || pl.match.inMatch(f) || pl.match.inMatch(p)) {
                Vorax.say(p, "Duel unavailable.", NamedTextColor.RED);
                return;
            }

            Vorax.I.match.start(f, p, d[1], false, firstFreeArena());
            return;
        }

        if (a.length != 2) {
            Vorax.say(p, "/duel <player> <kit>  |  /duel accept", NamedTextColor.RED);
            return;
        }

        Player t = Bukkit.getPlayerExact(a[0]);
        State ts = t == null ? null : pl.st.get(t.getUniqueId());

        if (t == null || ts == null || !ts.playing() || t.equals(p)) {
            Vorax.say(p, "Player not available.", NamedTextColor.RED);
            return;
        }

        if (ts.blocked.contains(p.getName().toLowerCase())
                || s.blocked.contains(t.getName().toLowerCase())
                || !ts.setting("duel_invites")) {
            Vorax.say(p, "That player is not accepting duels.", NamedTextColor.RED);
            return;
        }

        boolean kitOk = false;
        for (JsonElement e : pl.kits)
            if (e.getAsJsonObject().get("name").getAsString().equals(a[1])) kitOk = true;

        if (!kitOk) {
            Vorax.say(p, "Unknown kit.", NamedTextColor.RED);
            return;
        }

        duels.put(t.getUniqueId(), new String[]{
                p.getUniqueId().toString(),
                a[1],
                String.valueOf(System.currentTimeMillis() + 60_000)
        });

        Vorax.say(t, p.getName() + " challenged you to " + a[1] + ". /duel accept (60s)", NamedTextColor.GOLD);
        Vorax.say(p, "Duel request sent.", NamedTextColor.GREEN);
    }

    private String firstFreeArena() {
        var c = pl.getConfig().getConfigurationSection("arenas");
        return c.getKeys(false).iterator().next();
    }

    static void createKit(Player p, String name, String display) {
        JsonObject cfg = new JsonObject();
        JsonArray items = new JsonArray();
        var inv = p.getInventory();

        for (int i = 0; i < 36; i++) {
            ItemStack it = inv.getItem(i);
            if (it == null) continue;
            items.add(itemJson(it, i));
        }

        cfg.add("items", items);
        JsonObject armor = new JsonObject();

        if (inv.getHelmet() != null) armor.addProperty("helmet", inv.getHelmet().getType().name());
        if (inv.getChestplate() != null) armor.addProperty("chestplate", inv.getChestplate().getType().name());
        if (inv.getLeggings() != null) armor.addProperty("leggings", inv.getLeggings().getType().name());
        if (inv.getBoots() != null) armor.addProperty("boots", inv.getBoots().getType().name());

        cfg.add("armor", armor);
        cfg.add("effects", new JsonArray());

        JsonObject b = obj("name", name, "display", display.isBlank() ? name : display);
        b.add("config", cfg);

        Vorax.I.api.post("/admin/kits", b, p.getUniqueId()).thenAccept(r -> Vorax.sync(() -> {
            Vorax.say(p,
                    r.ok() ? "Kit created. Queues, ratings, ranks, stats and leaderboard exist automatically." : r.msg(),
                    r.ok() ? NamedTextColor.GREEN : NamedTextColor.RED);
            if (r.ok()) Vorax.I.refreshRemote();
        }));
    }

    private static JsonObject itemJson(ItemStack it, int slot) {
        JsonObject o = obj("material", it.getType().name());
        o.addProperty("slot", slot);
        o.addProperty("amount", it.getAmount());

        if (!it.getEnchantments().isEmpty()) {
            JsonObject en = new JsonObject();
            for (var e : it.getEnchantments().entrySet())
                en.addProperty(e.getKey().getKey().getKey(), e.getValue());
            o.add("enchants", en);
        }

        return o;
    }

    static void deleteKit(Player p, String name) {
        Vorax.I.api.call("DELETE", "/admin/kits/" + name, null, p.getUniqueId())
                .thenAccept(r -> Vorax.sync(() -> {
                    Vorax.say(p, r.ok() ? "Kit removed/disabled." : r.msg(),
                            r.ok() ? NamedTextColor.GREEN : NamedTextColor.RED);
                    if (r.ok()) Vorax.I.refreshRemote();
                }));
    }

    private void admin(Player p, String[] a) {
        String sub = a.length > 0 ? a[0].toLowerCase() : "";

        switch (sub) {
            case "reload" -> {
                pl.reloadConfig();
                pl.loadLobby();
                pl.refreshRemote();
                Vorax.say(p, "Reloaded.", NamedTextColor.GREEN);
            }
            case "maintenance" -> {
                boolean on = !pl.getConfig().getBoolean("maintenance");
                pl.getConfig().set("maintenance", on);
                pl.saveConfig();
                Vorax.say(p, "Maintenance " + (on ? "ON" : "OFF"), NamedTextColor.GOLD);
            }
            case "setlobby" -> {
                Location l = p.getLocation();
                var c = pl.getConfig();
                c.set("lobby.world", l.getWorld().getName());
                c.set("lobby.x", l.getX());
                c.set("lobby.y", l.getY());
                c.set("lobby.z", l.getZ());
                c.set("lobby.yaw", l.getYaw());
                c.set("lobby.pitch", l.getPitch());
                pl.saveConfig();
                pl.loadLobby();
                Vorax.say(p, "Lobby set.", NamedTextColor.GREEN);
            }
            case "kits" -> {
                for (JsonElement e : pl.kits)
                    Vorax.say(p, e.getAsJsonObject().get("name").getAsString(), NamedTextColor.GRAY);
            }
            case "restart" -> {
                pl.getConfig().set("maintenance", true);
                Bukkit.broadcast(Component.text("Server restarting in 15 seconds.", NamedTextColor.RED));
                Bukkit.getScheduler().runTaskLater(pl, () -> {
                    for (Player t : Bukkit.getOnlinePlayers())
                        t.kick(Component.text("Server restarting. Rejoin in a minute."));
                    pl.savePending();
                    Bukkit.shutdown();
                }, 20L * 15);
            }
            default -> Vorax.say(p, "/vorax <reload|maintenance|setlobby|kits|restart>", NamedTextColor.GRAY);
        }
    }
}
