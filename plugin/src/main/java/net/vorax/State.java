package net.vorax;

import com.google.gson.JsonObject;
import java.util.*;

final class State {
    enum Stage { VERIFY, HUMAN, PLAYING }

    final UUID id;
    Stage stage = Stage.VERIFY;

    int attempts, strikes;
    long cooldownUntil, shownAt;
    String answer, code;

    String token;
    JsonObject profile;
    JsonObject mute;

    long joinedAt = System.currentTimeMillis();

    final Set<String> blocked = new HashSet<>();
    final Set<UUID> friends = new HashSet<>();

    UUID lastMsg;
    final Deque<String> recentChat = new ArrayDeque<>();

    long lastChatAt;
    String lastChat = "";

    String queueKey;
    long lastActivity = System.currentTimeMillis();

    int vl;
    long cpsWindow;
    int clicks;

    State(UUID id) {
        this.id = id;
    }

    boolean playing() {
        return stage == Stage.PLAYING;
    }

    boolean setting(String key) {
        if (profile == null || !profile.has("settings")) return true;

        JsonObject s = profile.getAsJsonObject("settings");

        if (!s.has(key)) return true;

        String v = s.get(key).getAsString();

        return !v.equals("false");
    }
}
