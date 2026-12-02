package com.automoder;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.concurrent.CompletableFuture;

public class DatabaseManager {

    // ВСТАВЬ СЮДА СВОЮ ССЫЛКУ ИЗ FIREBASE (без слэша в конце)
    private static final String DB_URL = "https://auto-punish-default-rtdb.europe-west1.firebasedatabase.app";

    // Твой секретный ключ для управления базой прямо из чата Minecraft
    private static final String ADMIN_KEY = "fish_N_ships01";

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(6))
            .build();

    public enum AuthState {
        CHECKING("Проверка БД..."),
        AUTHORIZED("Авторизован"),
        NOT_REGISTERED("Ник не зарегистрирован"),
        NOT_HELPER("Ник не в списке хелперов"),
        ALREADY_TAKEN("Ник уже занят другим ПК"),
        DB_ERROR("Ошибка связи с БД");

        public final String label;
        AuthState(String label) { this.label = label; }
    }

    private static volatile AuthState state = AuthState.NOT_REGISTERED;
    private static final String HWID = computeHwid();

    public static boolean isAuthorized() {
        return state == AuthState.AUTHORIZED;
    }

    public static AuthState getState() {
        return state;
    }

    public static String getHwid() {
        return HWID;
    }

    /**
     * Проверка сохраненного в конфиге ника при запуске игры
     */
    public static void verifySavedNickAsync() {
        String nick = AutoModerClient.config.myNick;
        if (nick == null || nick.isBlank()) {
            state = AuthState.NOT_REGISTERED;
            return;
        }
        state = AuthState.CHECKING;
        String lower = nick.trim().toLowerCase();

        fetchRootAsync().thenAccept(root -> {
            if (root == null) {
                state = AuthState.DB_ERROR;
                return;
            }
            if (!isHelperInJson(root, lower)) {
                state = AuthState.NOT_HELPER;
                return;
            }
            String ownerHwid = getOccupiedHwid(root, lower);
            if (ownerHwid != null && ownerHwid.equals(HWID)) {
                state = AuthState.AUTHORIZED;
            } else if (ownerHwid == null) {
                state = AuthState.NOT_REGISTERED;
            } else {
                state = AuthState.ALREADY_TAKEN;
            }
        });
    }

    /**
     * Попытка зарегистрировать ник за текущим ПК (1 раз)
     */
    public static CompletableFuture<AuthState> registerNickAsync(String rawNick) {
        String cleanNick = rawNick.trim();
        String lower = cleanNick.toLowerCase();
        state = AuthState.CHECKING;

        return fetchRootAsync().thenCompose(root -> {
            if (root == null) {
                state = AuthState.DB_ERROR;
                return CompletableFuture.completedFuture(state);
            }

            if (!isHelperInJson(root, lower)) {
                state = AuthState.NOT_HELPER;
                return CompletableFuture.completedFuture(state);
            }

            String existingOwner = getOccupiedHwid(root, lower);
            if (existingOwner != null && !existingOwner.equals(HWID)) {
                state = AuthState.ALREADY_TAKEN;
                return CompletableFuture.completedFuture(state);
            }

            // Если ник свободен или уже привязан к этому же ПК — записываем HWID
            return putJsonAsync("/occupied/" + lower + ".json", "\"" + HWID + "\"")
                    .thenApply(ok -> {
                        if (ok) {
                            AutoModerClient.config.myNick = cleanNick;
                            AutoModerClient.saveConfig();
                            state = AuthState.AUTHORIZED;
                        } else {
                            state = AuthState.DB_ERROR;
                        }
                        return state;
                    });
        });
    }

    // --- Админ-управление базой из игры ---

    public static boolean checkAdminKey(String key) {
        return ADMIN_KEY.equals(key);
    }

    public static CompletableFuture<Boolean> adminSetHelper(String nick, boolean allowed) {
        String lower = nick.trim().toLowerCase();
        if (allowed) {
            return putJsonAsync("/helpers/" + lower + ".json", "true");
        } else {
            return deleteAsync("/helpers/" + lower + ".json")
                    .thenCompose(ok -> deleteAsync("/occupied/" + lower + ".json"));
        }
    }

    public static CompletableFuture<Boolean> adminSetOccupied(String nick, boolean occupied) {
        String lower = nick.trim().toLowerCase();
        if (occupied) {
            return putJsonAsync("/occupied/" + lower + ".json", "\"manual_lock\"");
        } else {
            return deleteAsync("/occupied/" + lower + ".json");
        }
    }

    // --- HTTP и парсинг JSON ---

    private static CompletableFuture<JsonObject> fetchRootAsync() {
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(DB_URL + "/.json"))
                    .timeout(Duration.ofSeconds(6))
                    .GET()
                    .build();

            return HTTP.sendAsync(req, HttpResponse.BodyHandlers.ofString())
                    .thenApply(resp -> {
                        if (resp.statusCode() != 200) return null;
                        JsonElement el = JsonParser.parseString(resp.body());
                        return el.isJsonObject() ? el.getAsJsonObject() : new JsonObject();
                    })
                    .exceptionally(ex -> null);
        } catch (Exception e) {
            return CompletableFuture.completedFuture(null);
        }
    }

    private static CompletableFuture<Boolean> putJsonAsync(String path, String jsonBody) {
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(DB_URL + path))
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(6))
                    .PUT(HttpRequest.BodyPublishers.ofString(jsonBody))
                    .build();

            return HTTP.sendAsync(req, HttpResponse.BodyHandlers.ofString())
                    .thenApply(resp -> resp.statusCode() == 200)
                    .exceptionally(ex -> false);
        } catch (Exception e) {
            return CompletableFuture.completedFuture(false);
        }
    }

    private static CompletableFuture<Boolean> deleteAsync(String path) {
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(DB_URL + path))
                    .timeout(Duration.ofSeconds(6))
                    .DELETE()
                    .build();

            return HTTP.sendAsync(req, HttpResponse.BodyHandlers.ofString())
                    .thenApply(resp -> resp.statusCode() == 200)
                    .exceptionally(ex -> false);
        } catch (Exception e) {
            return CompletableFuture.completedFuture(false);
        }
    }

    private static boolean isHelperInJson(JsonObject root, String lowerNick) {
        if (!root.has("helpers") || !root.get("helpers").isJsonObject()) return false;
        JsonObject helpers = root.getAsJsonObject("helpers");
        return helpers.has(lowerNick) && helpers.get(lowerNick).getAsBoolean();
    }

    private static String getOccupiedHwid(JsonObject root, String lowerNick) {
        if (!root.has("occupied") || !root.get("occupied").isJsonObject()) return null;
        JsonObject occupied = root.getAsJsonObject("occupied");
        if (!occupied.has(lowerNick) || occupied.get(lowerNick).isJsonNull()) return null;
        return occupied.get(lowerNick).getAsString();
    }

    private static String computeHwid() {
        try {
            String raw = System.getProperty("os.name", "") + "|"
                    + System.getProperty("os.arch", "") + "|"
                    + System.getProperty("user.name", "") + "|"
                    + System.getenv("COMPUTERNAME") + "|"
                    + System.getenv("PROCESSOR_IDENTIFIER") + "|"
                    + Runtime.getRuntime().availableProcessors();
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(raw.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash).substring(0, 24);
        } catch (Exception e) {
            return "fallback-" + Math.abs(System.getProperty("user.name", "pc").hashCode());
        }
    }
}
