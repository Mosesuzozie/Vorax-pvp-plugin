package net.vorax;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.title.Title;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

final class Flow {
    private static final String CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

    static void challenge(Player p) {
        Vorax pl = Vorax.I;
        State s = pl.st.get(p.getUniqueId());

        if (s == null || s.stage != State.Stage.VERIFY) return;

        long now = System.currentTimeMillis();

        if (now < s.cooldownUntil) {
            Vorax.say(p, "Too many failed attempts. Try again in "
                    + ((s.cooldownUntil - now) / 1000 + 1) + "s.", NamedTextColor.RED);
            return;
        }

        ThreadLocalRandom r = ThreadLocalRandom.current();
        int a = 3 + r.nextInt(17), b = 2 + r.nextInt(12);
        boolean plus = r.nextBoolean();
        int ans = plus ? a + b : a - b;

        LinkedHashSet<Integer> opts = new LinkedHashSet<>();
        opts.add(ans);

        while (opts.size() < 4) {
            int o = ans + r.nextInt(-6, 7);
            if (o != ans) opts.add(o);
        }

        List<Integer> list = new ArrayList<>(opts);
        Collections.shuffle(list);

        StringBuilder code = new StringBuilder();
        for (int i = 0; i < 5; i++)
            code.append(CHARS.charAt(r.nextInt(CHARS.length())));

        s.answer = String.valueOf(ans);
        s.code = code.toString();
        s.shownAt = now;

        String spaced = String.join(" ", s.code.split(""));
        List<String[]> choices = new ArrayList<>();

        for (int o : list)
            choices.add(new String[]{String.valueOf(o), String.valueOf(o)});

        String q = a + (plus ? " + " : " - ") + b + " = ?";

        boolean shown = Ui.show(
                p,
                "Verification",
                List.of("Complete this check to continue.",
                        "1) Solve: " + q,
                        "2) Type this code exactly: " + spaced),
                List.of(Ui.choice("pick", "Answer", choices),
                        Ui.text("code", "Code", 5)),
                List.of(new Ui.Btn("Submit",
                        (v, player) -> submit(player, Ui.t(v, "pick"), Ui.t(v, "code")))),
                false
        );

        if (!shown)
            Vorax.say(p, "Dialogs unavailable. Solve " + q
                    + " then run /verify <answer> " + s.code, NamedTextColor.YELLOW);
    }

    static void submit(Player p, String pick, String code) {
        Vorax pl = Vorax.I;
        State s = pl.st.get(p.getUniqueId());

        if (s == null || s.stage != State.Stage.VERIFY || s.answer == null) return;

        long now = System.currentTimeMillis();
        long dwellMs = now - s.shownAt;

        boolean ok = dwellMs >= pl.verifyInt("min_dwell_s", 3) * 1000L
                && s.answer.equals(pick.trim())
                && s.code.equalsIgnoreCase(code.trim());

        s.answer = null;
        s.code = null;

        if (ok) {
            s.stage = State.Stage.HUMAN;
            s.attempts = 0;
            Vorax.say(p, "Verified.", NamedTextColor.GREEN);
            prompt(p);
            return;
        }

        s.attempts++;
        int max = pl.verifyInt("max_attempts", 3);

        if (s.attempts >= max) {
            s.attempts = 0;
            s.strikes++;

            if (s.strikes >= 2) {
                p.kick(Component.text("Too many failed verification attempts."));
                return;
            }

            int cd = pl.verifyInt("cooldown_s", 60);
            s.cooldownUntil = now + cd * 1000L;
            Vorax.say(p, "Too many failed attempts. Wait " + cd + "s.", NamedTextColor.RED);

            Bukkit.getScheduler().runTaskLater(pl,
                    () -> { if (p.isOnline()) challenge(p); }, 20L * cd);
        } else {
            Vorax.say(p, "Incorrect. Attempts left: " + (max - s.attempts), NamedTextColor.RED);
            challenge(p);
        }
    }

    static void prompt(Player p) {
        Vorax pl = Vorax.I;

        pl.api.get("/server/lookup/" + p.getUniqueId(), null).thenAccept(r -> Vorax.sync(() -> {
            if (!p.isOnline()) return;

            if (r.down() || !r.ok()) {
                Vorax.say(p, r.msg(), NamedTextColor.RED);
                Ui.show(p, "Service unavailable", List.of(r.msg()), List.of(),
                        List.of(new Ui.Btn("Retry", (v, pp) -> prompt(pp))), false);
                return;
            }

            JsonElement ban = r.json().get("ban");

            if (ban != null && !ban.isJsonNull()) {
                p.kick(Component.text("You are banned: "
                        + ban.getAsJsonObject().get("reason").getAsString()
                        + "\nAppeal on the website."));
                return;
            }

            if (r.json().get("registered").getAsBoolean())
                loginDialog(p, r.json().get("username").getAsString());
            else
                registerDialog(p);
        }));
    }

    static void loginDialog(Player p, String name) {
        boolean shown = Ui.show(
                p,
                "Login",
                List.of("Welcome back. Enter your password.",
                        "Note: Minecraft dialogs cannot mask text; make sure nobody is watching your screen."),
                List.of(Ui.text("username", "Username", 16),
                        Ui.text("password", "Password", 128)),
                List.of(
                        new Ui.Btn("Log in",
                                (v, pp) -> login(pp, Ui.t(v, "username"), Ui.t(v, "password"))),
                        new Ui.Btn("Link website account", (v, pp) -> linkDialog(pp)),
                        new Ui.Btn("Forgot password",
                                (v, pp) -> Ui.show(pp, "Recover",
                                        List.of("Run /recover <new password>. Your Minecraft UUID proves ownership."),
                                        List.of(),
                                        List.of(new Ui.Btn("Back", (vv, p3) -> loginDialog(p3, name))),
                                        false))
                ),
                false
        );

        if (!shown)
            Vorax.say(p, "Use /login <username> <password>", NamedTextColor.YELLOW);
    }

    static void registerDialog(Player p) {
        boolean shown = Ui.show(
                p,
                "Register",
                List.of("Create your network account (also works on the website).",
                        "Username 3-16 chars, password 8+ chars."),
                List.of(Ui.text("username", "Username", 16),
                        Ui.text("password", "Password", 128),
                        Ui.text("confirm", "Confirm password", 128)),
                List.of(
                        new Ui.Btn("Register",
                                (v, pp) -> register(pp, Ui.t(v, "username"),
                                        Ui.t(v, "password"), Ui.t(v, "confirm"))),
                        new Ui.Btn("I have a website account", (v, pp) -> linkDialog(pp)),
                        new Ui.Btn("I already registered (log in)",
                                (v, pp) -> loginDialog(pp, ""))
                ),
                false
        );

        if (!shown)
            Vorax.say(p, "Use /register <username> <password> <password>", NamedTextColor.YELLOW);
    }

    static void linkDialog(Player p) {
        Ui.show(p, "Link website account",
                List.of("Generate a code on the website (Account → Link), then enter it here."),
                List.of(Ui.text("code", "Code", 8)),
                List.of(
                        new Ui.Btn("Link", (v, pp) -> link(pp, Ui.t(v, "code"))),
                        new Ui.Btn("Back", (v, pp) -> prompt(pp))
                ),
                false
        );
    }

    private static JsonObject base(Player p) {
        JsonObject b = new JsonObject();
        b.addProperty("uuid", p.getUniqueId().toString());
        b.addProperty("name", p.getName());
        return b;
    }

    private static boolean gate(Player p) {
        State s = Vorax.I.st.get(p.getUniqueId());
        return s != null && s.stage == State.Stage.HUMAN;
    }

    static void register(Player p, String user, String pw, String confirm) {
        if (!gate(p)) return;

        if (!pw.equals(confirm)) {
            Vorax.say(p, "Passwords do not match.", NamedTextColor.RED);
            registerDialog(p);
            return;
        }

        JsonObject b = base(p);
        b.addProperty("username", user);
        b.addProperty("password", pw);
        finish(p, "/server/register", b, () -> registerDialog(p));
    }

    static void login(Player p, String user, String pw) {
        if (!gate(p)) return;

        JsonObject b = base(p);
        b.addProperty("username", user);
        b.addProperty("password", pw);
        finish(p, "/server/login", b, () -> loginDialog(p, user));
    }

    static void link(Player p, String code) {
        if (!gate(p)) return;

        JsonObject b = base(p);
        b.addProperty("code", code.trim());
        finish(p, "/server/link", b, () -> linkDialog(p));
    }

    static void recover(Player p, String newPw) {
        if (!gate(p)) {
            Vorax.say(p, "Complete the human check first.", NamedTextColor.RED);
            return;
        }

        JsonObject b = new JsonObject();
        b.addProperty("uuid", p.getUniqueId().toString());
        b.addProperty("new_password", newPw);

        Vorax.I.api.post("/server/reset-password", b, null).thenAccept(r -> Vorax.sync(() -> {
            Vorax.say(p, r.ok() ? "Password reset. Log in with your new password." : r.msg(),
                    r.ok() ? NamedTextColor.GREEN : NamedTextColor.RED);
            if (p.isOnline()) prompt(p);
        }));
    }

    private static void finish(Player p, String path, JsonObject body, Runnable retry) {
        Vorax.I.api.post(path, body, null).thenAccept(r -> Vorax.sync(() -> {
            if (!p.isOnline()) return;

            if (!r.ok()) {
                Vorax.say(p, r.msg(), NamedTextColor.RED);
                retry.run();
                return;
            }

            State s = Vorax.I.st.get(p.getUniqueId());
            if (s == null) return;

            s.token = r.json().get("token").getAsString();
            s.profile = r.json().getAsJsonObject("profile");

            JsonElement ban = s.profile.get("ban");

            if (ban != null && !ban.isJsonNull()) {
                p.kick(Component.text("You are banned: "
                        + ban.getAsJsonObject().get("reason").getAsString()));
                return;
            }

            JsonElement mute = s.profile.get("mute");
            s.mute = mute == null || mute.isJsonNull() ? null : mute.getAsJsonObject();

            enterLobby(p, s);
        }));
    }

    static void enterLobby(Player p, State s) {
        s.stage = State.Stage.PLAYING;
        s.joinedAt = System.currentTimeMillis();

        toLobby(p);

        p.showTitle(Title.title(
                Component.text("Welcome", NamedTextColor.RED),
                Component.text(s.profile.get("username").getAsString(), NamedTextColor.GRAY)
        ));

        Vorax.I.api.get("/server/player/" + p.getUniqueId() + "/friends", null)
                .thenAccept(r -> Vorax.sync(() -> {
                    if (!r.ok()) return;

                    for (JsonElement e : r.json().getAsJsonArray("friends")) {
                        JsonObject f = e.getAsJsonObject();
                        if (f.get("uuid").isJsonNull()) continue;

                        UUID u = UUID.fromString(f.get("uuid").getAsString());
                        s.friends.add(u);

                        Player fp = Bukkit.getPlayer(u);
                        State fs = Vorax.I.st.get(u);

                        if (fp != null && fs != null && fs.playing()
                                && fs.setting("notify_friends") && s.setting("online_status")) {
                            Vorax.say(fp, "Your friend " + p.getName() + " came online.", NamedTextColor.GREEN);
                        }
                    }

                    for (JsonElement e : r.json().getAsJsonArray("incoming"))
                        Vorax.say(p, e.getAsJsonObject().get("name").getAsString()
                                + " sent you a friend request (/friend accept <name>).", NamedTextColor.AQUA);
                }));

        Vorax.I.api.get("/server/player/" + p.getUniqueId() + "/blocks", null)
                .thenAccept(r -> Vorax.sync(() -> {
                    if (r.ok())
                        for (JsonElement e : r.json().getAsJsonArray("items"))
                            s.blocked.add(e.getAsJsonObject().get("name").getAsString().toLowerCase());
                }));
    }

    static void toLobby(Player p) {
        p.setGameMode(GameMode.ADVENTURE);
        p.getInventory().clear();
        p.getInventory().setArmorContents(new ItemStack[4]);
        p.setHealth(p.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH).getValue());
        p.setFoodLevel(20);
        p.getActivePotionEffects().forEach(e -> p.removePotionEffect(e.getType()));
        p.teleport(Vorax.I.lobby);

        ItemStack menu = new ItemStack(Material.COMPASS);
        ItemMeta m = menu.getItemMeta();
        m.displayName(Component.text("Menu", NamedTextColor.RED));
        menu.setItemMeta(m);
        p.getInventory().setItem(4, menu);
    }

    static void refreshProfile(Player p) {
        State s = Vorax.I.st.get(p.getUniqueId());
        if (s == null) return;

        Vorax.I.api.get("/server/player/" + p.getUniqueId() + "/profile", null)
                .thenAccept(r -> {
                    if (r.ok()) s.profile = r.json();
                });
    }
}
