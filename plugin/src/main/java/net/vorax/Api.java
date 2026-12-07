package net.vorax;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

final class Api {
    record Res(int status, JsonObject json) {
        boolean ok() { return status >= 200 && status < 300; }
        boolean down() { return status == 0 || status >= 500; }

        String code() {
            return json != null && json.has("error")
                    ? json.get("error").getAsString() : "";
        }

        String msg() {
            if (status == 0)
                return "The account service is temporarily unavailable. Please try again shortly.";

            return json != null && json.has("message")
                    ? json.get("message").getAsString()
                    : "Error " + status;
        }
    }

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    private final String base, key;

    Api(String base, String key) {
        this.base = base.endsWith("/")
                ? base.substring(0, base.length() - 1)
                : base;
        this.key = key;
    }

    CompletableFuture<Res> call(
            String method, String path, JsonObject body, UUID acting) {

        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path))
                .timeout(Duration.ofSeconds(8))
                .header("x-server-key", key)
                .header("content-type", "application/json");

        if (acting != null)
            b.header("x-acting-uuid", acting.toString());

        b.method(
                method,
                body == null
                        ? BodyPublishers.noBody()
                        : BodyPublishers.ofString(body.toString())
        );

        return http.sendAsync(b.build(), BodyHandlers.ofString()).handle((r, t) -> {
            if (t != null) return new Res(0, null);

            JsonObject j = null;

            try {
                JsonElement e = JsonParser.parseString(r.body());

                if (e.isJsonObject())
                    j = e.getAsJsonObject();
                else if (e.isJsonArray()) {
                    j = new JsonObject();
                    j.add("items", e);
                }
            } catch (Exception ignored) {}

            return new Res(r.statusCode(), j);
        });
    }

    CompletableFuture<Res> get(String path, UUID acting) {
        return call("GET", path, null, acting);
    }

    CompletableFuture<Res> post(String path, JsonObject body, UUID acting) {
        return call("POST", path, body, acting);
    }
}
