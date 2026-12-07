package net.vorax;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.dialog.DialogResponseView;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.input.SingleOptionDialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BiConsumer;

final class Ui {
    record Btn(String label, BiConsumer<DialogResponseView, Player> fn) {}

    // ---- input helpers ----

    static DialogInput text(String key, String label, int max) {
        return DialogInput.text(key, Component.text(label))
                .width(260).maxLength(max).build();
    }

    static DialogInput bool(String key, String label, boolean init) {
        return DialogInput.bool(key, Component.text(label))
                .initial(init).build();
    }

    static DialogInput choice(String key, String label, List<String[]> idDisplay) {
        List<SingleOptionDialogInput.OptionEntry> es = new ArrayList<>();
        boolean first = true;

        for (String[] e : idDisplay) {
            es.add(SingleOptionDialogInput.OptionEntry.create(
                    e[0], Component.text(e[1]), first
            ));
            first = false;
        }

        return DialogInput.singleOption(key, Component.text(label), es).build();
    }

    static boolean show(
            Player p,
            String title,
            List<String> body,
            List<DialogInput> inputs,
            List<Btn> btns,
            boolean closable
    ) {
        try {
            List<DialogBody> bodies = new ArrayList<>();

            for (String l : body)
                bodies.add(DialogBody.plainMessage(Component.text(l)));

            List<ActionButton> acts = new ArrayList<>();

            for (Btn b : btns) {
                acts.add(ActionButton.builder(Component.text(b.label()))
                        .width(170)
                        .action(DialogAction.customClick(
                                (view, aud) -> b.fn().accept(view, p),
                                ClickCallback.Options.builder().build()
                        ))
                        .build());
            }

            Dialog d = Dialog.create(f -> f.empty()
                    .base(DialogBase.builder(Component.text(title))
                            .canCloseWithEscape(closable)
                            .body(bodies)
                            .inputs(inputs)
                            .build())
                    .type(DialogType.multiAction(acts, null, 1)));

            p.showDialog(d);
            return true;

        } catch (Throwable t) {
            Vorax.I.getLogger().warning(
                    "Dialog failed (" + t.getClass().getSimpleName() + "): " + t.getMessage()
            );

            p.sendMessage(Component.text("== " + title + " ==", NamedTextColor.RED));

            for (String l : body)
                p.sendMessage(Component.text(l, NamedTextColor.GRAY));

            return false;
        }
    }

    static void info(Player p, String title, List<String> body) {
        show(p, title, body, List.of(),
                List.of(new Btn("Close", (v, pl) -> {})), true);
    }

    static String t(DialogResponseView v, String key) {
        String s = v.getText(key);
        return s == null ? "" : s;
    }

    // ---- menus ----

    static void mainMenu(Player p) {
        List<Btn> b = new ArrayList<>();

        b.add(new Btn("Ranked", (v, pl) -> kitMenu(pl, true)));
        b.add(new Btn("Unranked", (v, pl) -> kitMenu(pl, false)));
        b.add(new Btn("Friends", (v, pl) -> friends(pl)));
        b.add(new Btn("Cosmetics", (v, pl) -> cosmetics(pl)));
        b.add(new Btn("Profile", (v, pl) -> profile(pl, pl.getName())));
        b.add(new Btn("Settings", (v, pl) -> settings(pl)));
        b.add(new Btn("Report player", (v, pl) -> report(pl, "")));

        if (p.hasPermission("vorax.staff"))
            b.add(new Btn("Reports (staff)", (v, pl) -> Cmds.reports(pl)));

        if (p.hasPermission("vorax.admin"))
            b.add(new Btn("Administration", (v, pl) -> admin(pl)));

        b.add(new Btn("Close", (v, pl) -> {}));

        State s = Vorax.I.st.get(p.getUniqueId());
        List<String> body = new ArrayList<>();

        if (s != null && s.profile != null)
            body.add("Coins: " + s.profile.get("coins").getAsLong()
                    + "   Level: " + s.profile.get("level").getAsInt());

        if (s != null && s.queueKey != null) {
            body.add("In queue: " + s.queueKey);
            b.add(0, new Btn("Leave queue", (v, pl) -> Vorax.I.match.leave(pl)));
        }

        show(p, "Menu", body, List.of(), b, true);
    }

    static void kitMenu(Player p, boolean ranked) {
        List<Btn> b = new ArrayList<>();

        for (JsonElement e : Vorax.I.kits) {
            JsonObject k = e.getAsJsonObject();
            String name = k.get("name").getAsString();

            b.add(new Btn(
                    k.get("display").getAsString(),
                    (v, pl) -> Vorax.I.match.join(pl, name, ranked)
            ));
        }

        b.add(new Btn("Back", (v, pl) -> mainMenu(pl)));

        show(
                p,
                ranked ? "Ranked queues" : "Unranked queues",
                List.of("Kits are loaded live from the network database."),
                List.of(),
                b,
                true
        );
    }

    static void profile(Player p, String name) {
        Vorax.I.api.get(
                "/players/" + java.net.URLEncoder.encode(
                        name, java.nio.charset.StandardCharsets.UTF_8
                ),
                null
        ).thenAccept(r -> Vorax.sync(() -> {
            if (!r.ok()) {
                p.sendMessage(Component.text(r.msg(), NamedTextColor.RED));
                return;
            }

            List<String> body = new ArrayList<>();

            body.add("Level " + r.json().get("level").getAsInt()
                    + "   Friends: " + r.json().get("friends").getAsInt());

            for (JsonElement e : r.json().getAsJsonArray("ratings")) {
                JsonObject x = e.getAsJsonObject();

                body.add(
                        x.get("display").getAsString() + ": "
                                + x.get("rank").getAsString() + " ("
                                + x.get("rating").getAsInt() + ")  "
                                + x.get("wins").getAsInt() + "W/"
                                + x.get("losses").getAsInt() + "L  "
                                + x.get("win_rate").getAsDouble() + "%  streak "
                                + x.get("streak").getAsInt()
                );
            }

            if (r.json().getAsJsonArray("ratings").isEmpty())
                body.add("No matches yet.");

            show(
                    p,
                    r.json().has("mc_name") && !r.json().get("mc_name").isJsonNull()
                            ? r.json().get("mc_name").getAsString() : name,
                    body,
                    List.of(),
                    List.of(
                            new Btn("Report", (v, pl) -> report(pl, name)),
                            new Btn("Back", (v, pl) -> mainMenu(pl))
                    ),
                    true
            );
        }));
    }

    static void friends(Player p) {
        Vorax.I.api.get(
                "/server/player/" + p.getUniqueId() + "/friends",
                null
        ).thenAccept(r -> Vorax.sync(() -> {
            if (!r.ok()) {
                p.sendMessage(Component.text(r.msg(), NamedTextColor.RED));
                return;
            }

            List<Btn> b = new ArrayList<>();
            List<String> body = new ArrayList<>();

            JsonArray fs = r.json().getAsJsonArray("friends");
            body.add("Friends: " + fs.size());

            for (JsonElement e : fs) {
                String n = e.getAsJsonObject().get("name").getAsString();
                boolean on = org.bukkit.Bukkit.getPlayerExact(n) != null;

                b.add(new Btn(
                        (on ? "● " : "○ ") + n,
                        (v, pl) -> friendActions(pl, n)
                ));
            }

            for (JsonElement e : r.json().getAsJsonArray("incoming")) {
                String n = e.getAsJsonObject().get("name").getAsString();

                b.add(new Btn(
                        "Request: " + n + " (accept)",
                        (v, pl) -> Cmds.friendAct(pl, "accept", n)
                ));
            }

            b.add(new Btn("Add friend", (v, pl) ->
                    show(
                            pl,
                            "Add friend",
                            List.of(),
                            List.of(text("name", "Username", 16)),
                            List.of(
                                    new Btn("Send request",
                                            (vv, pp) -> Cmds.friendAct(pp, "add", t(vv, "name"))),
                                    new Btn("Back", (vv, pp) -> friends(pp))
                            ),
                            true
                    )
            ));

            b.add(new Btn("Back", (v, pl) -> mainMenu(pl)));

            show(p, "Friends", body, List.of(), b, true);
        }));
    }

    static void friendActions(Player p, String name) {
        List<Btn> b = new ArrayList<>();

        b.add(new Btn("View profile", (v, pl) -> profile(pl, name)));
        b.add(new Btn("Invite to party", (v, pl) -> pl.performCommand("party invite " + name)));

        b.add(new Btn("Duel (first kit, unranked)", (v, pl) -> {
            if (Vorax.I.kits.size() > 0)
                pl.performCommand(
                        "duel " + name + " "
                                + Vorax.I.kits.get(0).getAsJsonObject().get("name").getAsString()
                );
        }));

        b.add(new Btn("Join their server", (v, pl) -> {
            org.bukkit.entity.Player t = org.bukkit.Bukkit.getPlayerExact(name);

            if (t == null)
                pl.sendMessage(Component.text("They are not on this server.", NamedTextColor.RED));
            else
                pl.teleport(Vorax.I.lobby);
        }));

        b.add(new Btn("Remove friend", (v, pl) -> Cmds.friendAct(pl, "remove", name)));
        b.add(new Btn("Block player", (v, pl) -> pl.performCommand("ignore " + name)));
        b.add(new Btn("Back", (v, pl) -> friends(pl)));

        show(p, name, List.of(), List.of(), b, true);
    }

    static void cosmetics(Player p) {
        State s = Vorax.I.st.get(p.getUniqueId());

        if (s == null || s.profile == null) return;

        List<String> owned = new ArrayList<>();

        for (JsonElement e : s.profile.getAsJsonArray("owned"))
            owned.add(e.getAsString());

        List<Btn> b = new ArrayList<>();

        for (JsonObject c : Vorax.I.cosmetics.values()) {
            String slug = c.get("slug").getAsString();
            String nm = c.get("name").getAsString();

            if (owned.contains(slug)) {
                boolean eq = s.profile.getAsJsonObject("equipped")
                        .has(c.get("type").getAsString())
                        && s.profile.getAsJsonObject("equipped")
                        .get(c.get("type").getAsString()).getAsString().equals(slug);

                b.add(new Btn(
                        (eq ? "[Equipped] " : "Equip ") + nm,
                        (v, pl) -> Cmds.cosmetic(
                                pl,
                                eq ? "unequip" : "equip",
                                eq ? c.get("type").getAsString() : slug
                        )
                ));
            } else {
                b.add(new Btn(
                        nm + " — " + c.get("price").getAsInt()
                                + " coins (" + c.get("rarity").getAsString() + ")",
                        (v, pl) -> Cmds.cosmetic(pl, "buy", slug)
                ));
            }
        }

        b.add(new Btn("Back", (v, pl) -> mainMenu(pl)));

        show(
                p,
                "Cosmetics",
                List.of(
                        "Coins: " + s.profile.get("coins").getAsLong(),
                        "Previews: effects show on your next lobby spawn; tags/colors show in chat."
                ),
                List.of(),
                b,
                true
        );
    }

    static void settings(Player p) {
        State s = Vorax.I.st.get(p.getUniqueId());

        if (s == null) return;

        String[][] keys = {
                {"friend_requests", "Accept friend requests"},
                {"private_messages", "Allow private messages"},
                {"online_status", "Show online status"},
                {"party_invites", "Party invitations"},
                {"duel_invites", "Duel invitations"},
                {"scoreboard", "Show scoreboard"},
                {"sounds", "Sounds"},
                {"effects", "Visual effects"},
                {"notify_friends", "Friend notifications"},
                {"notify_matches", "Match notifications"}
        };

        List<DialogInput> in = new ArrayList<>();

        for (String[] k : keys)
            in.add(bool(k[0], k[1], s.setting(k[0])));

        show(
                p,
                "Settings",
                List.of(),
                in,
                List.of(
                        new Btn("Save", (v, pl) -> {
                            JsonObject body = new JsonObject();

                            for (String[] k : keys) {
                                Boolean x = v.getBoolean(k[0]);
                                body.addProperty(k[0], x != null && x);
                            }

                            Vorax.I.api.post(
                                    "/server/player/" + pl.getUniqueId() + "/settings",
                                    body,
                                    null
                            ).thenAccept(r -> Vorax.sync(() -> {
                                pl.sendMessage(Component.text(
                                        r.ok() ? "Settings saved." : r.msg(),
                                        r.ok() ? NamedTextColor.GREEN : NamedTextColor.RED
                                ));

                                if (r.ok())
                                    s.profile.add("settings", r.json());
                            }));
                        }),
                        new Btn("Back", (v, pl) -> mainMenu(pl))
                ),
                true
        );
    }

    static void report(Player p, String target) {
        List<String[]> reasons = List.of(
                new String[]{"cheating", "Cheating or hacking"},
                new String[]{"exploiting", "Exploiting"},
                new String[]{"teaming", "Teaming"},
                new String[]{"harassment", "Harassment"},
                new String[]{"inappropriate", "Inappropriate behavior"},
                new String[]{"other", "Other"}
        );

        List<DialogInput> in = List.of(
                DialogInput.text("target", Component.text("Player"))
                        .width(260).maxLength(16).initial(target).build(),
                choice("reason", "Reason", reasons),
                text("details", "Details (optional)", 300)
        );

        show(
                p,
                "Report player",
                List.of("False or spam reports may be penalized. Reports never auto-punish."),
                in,
                List.of(
                        new Btn("Review & submit", (v, pl) -> {
                            String tg = t(v, "target").trim();
                            String reason = t(v, "reason");
                            String det = t(v, "details");

                            show(
                                    pl,
                                    "Confirm report",
                                    List.of(
                                            "Player: " + tg,
                                            "Reason: " + reason,
                                            "Details: " + (det.isEmpty() ? "-" : det)
                                    ),
                                    List.of(),
                                    List.of(
                                            new Btn("Submit",
                                                    (vv, pp) -> Cmds.submitReport(pp, tg, reason, det)),
                                            new Btn("Cancel", (vv, pp) -> {})
                                    ),
                                    true
                            );
                        }),
                        new Btn("Cancel", (v, pl) -> {})
                ),
                true
        );
    }

    static void admin(Player p) {
        List<Btn> b = new ArrayList<>();

        b.add(new Btn("Create kit from my inventory", (v, pl) ->
                show(
                        pl,
                        "Create kit",
                        List.of("Your current inventory and armor become the kit. Id: a-z, 0-9, _"),
                        List.of(
                                text("name", "Kit id", 24),
                                text("display", "Display name", 40)
                        ),
                        List.of(
                                new Btn("Create",
                                        (vv, pp) -> Cmds.createKit(pp, t(vv, "name"), t(vv, "display"))),
                                new Btn("Back", (vv, pp) -> admin(pp))
                        ),
                        true
                )
        ));

        List<String[]> ks = new ArrayList<>();

        for (JsonElement e : Vorax.I.kits) {
            ks.add(new String[]{
                    e.getAsJsonObject().get("name").getAsString(),
                    e.getAsJsonObject().get("display").getAsString()
            });
        }

        if (!ks.isEmpty()) {
            b.add(new Btn("Delete / disable a kit", (v, pl) ->
                    show(
                            pl,
                            "Delete kit",
                            List.of("Kits with match history are disabled instead of deleted."),
                            List.of(choice("kit", "Kit", ks)),
                            List.of(
                                    new Btn("Delete",
                                            (vv, pp) -> Cmds.deleteKit(pp, t(vv, "kit"))),
                                    new Btn("Back", (vv, pp) -> admin(pp))
                            ),
                            true
                    )
            ));
        }

        b.add(new Btn("Website dashboard has: ranks, economy, cosmetics, config",
                (v, pl) -> {}));
        b.add(new Btn("Back", (v, pl) -> mainMenu(pl)));

        show(p, "Administration", List.of(), List.of(), b, true);
    }

    static void results(
            Player p,
            JsonObject r,
            String kit,
            String opponent,
            boolean ranked,
            int kills,
            int deaths
    ) {
        boolean won = r.get("won").getAsBoolean();

        List<String> body = new ArrayList<>();

        body.add((won ? "VICTORY" : "DEFEAT") + " vs " + opponent
                + "  [" + kit + (ranked ? ", ranked" : ", unranked") + "]");

        body.add("Kills " + kills + " / Deaths " + deaths);

        body.add("Rating "
                + (r.get("rating_delta").getAsInt() >= 0 ? "+" : "")
                + r.get("rating_delta").getAsInt()
                + " → " + r.get("rating").getAsInt());

        body.add("Rank: " + r.get("old_rank").getAsString()
                + " → " + r.get("rank").getAsString());

        body.add("Record "
                + r.get("wins").getAsInt() + "W / "
                + r.get("losses").getAsInt() + "L  ("
                + r.get("win_rate").getAsDouble() + "% )  streak "
                + r.get("streak").getAsInt());

        for (JsonElement e : r.getAsJsonArray("coin_explain")) {
            body.add("Coins: "
                    + e.getAsJsonObject().get("label").getAsString()
                    + "  "
                    + e.getAsJsonObject().get("amount").getAsInt());
        }

        body.add("Net coins "
                + r.get("coins_delta").getAsInt()
                + "   Wallet "
                + r.get("coins").getAsLong());

        show(
                p,
                "Match result",
                body,
                List.of(),
                List.of(
                        new Btn("Requeue menu", (v, pl) -> mainMenu(pl)),
                        new Btn("Close", (v, pl) -> {})
                ),
                true
        );
    }
}
