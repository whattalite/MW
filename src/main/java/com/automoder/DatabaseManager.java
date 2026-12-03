package com.automoder;

import com.google.gson.Gson;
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
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

public class DatabaseManager {

    private static final String DB_URL = "https://auto-punish-default-rtdb.europe-west1.firebasedatabase.app";
    private static final String ADMIN_KEY = "fish_N_ships01";

    private static final Gson GSON = new Gson();
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .build();

    public enum AuthState {
        CHECKING("Проверка доступа..."),
        AUTHORIZED("Авторизован"),
        NOT_REGISTERED("Ник не привязан (/automoder reg <ник>)"),
        NOT_HELPER("Ник отсутствует в списке хелперов"),
        OCCUPIED_BY_OTHER("Ник уже привязан к другому ПК"),
        ERROR("Ошибка соединения с БД");

        final String description;

        AuthState(String description) {
            this.description = description;
        }
    }

    private static volatile AuthState currentState = AuthState.CHECKING;
    private static volatile String statusDetail = "Проверка доступа...";
    private static final Set<String> cachedHelpers = ConcurrentHashMap.newKeySet();

    private static final String LOCAL_HWID = computeHardwareId();

    public static boolean isAuthorized() {
        return currentState == AuthState.AUTHORIZED;
    }

    public static String getDetailedStatus() {
        return statusDetail;
    }

    public static boolean isHelper(String nick) {
        if (nick == null || nick.isBlank()) return false;
        return cachedHelpers.contains(nick.trim().toLowerCase(Locale.ROOT));
    }

    public static Set<String> getHelpersSnapshot() {
        return Set.copyOf(cachedHelpers);
    }

    public static boolean checkAdminKey(String key) {
        return key != null && ADMIN_KEY.equals(key.trim());
    }

    public static void verifySavedNickAsync() {
        CompletableFuture.runAsync(() -> {
            refreshHelpersListSync();
            String savedNick = AutoModerClient.config.myNick;
            if (savedNick == null || savedNick.isBlank()) {
                currentState = AuthState.NOT_REGISTERED;
                statusDetail = AuthState.NOT_REGISTERED.description;
                return;
            }
            verifyOrBindNickSync(savedNick.trim(), false);
        });
    }

    public static CompletableFuture<AuthState> registerNickAsync(String nick) {
        return CompletableFuture.supplyAsync(() -> {
            if (nick == null || nick.isBlank()) {
                currentState = AuthState.NOT_REGISTERED;
                statusDetail = "Укажите корректный ник";
                return currentState;
            }
            refreshHelpersListSync();
            return verifyOrBindNickSync(nick.trim(), true);
        });
    }

    public static CompletableFuture<Boolean> adminSetHelper(String nick, boolean allowed) {
        return CompletableFuture.supplyAsync(() -> {
            if (nick == null || nick.isBlank()) return false;
            String cleanNick = nick.trim();
            String lower = cleanNick.toLowerCase(Locale.ROOT);
            try {
                if (allowed) {
                    JsonObject obj = new JsonObject();
                    obj.addProperty("nick", cleanNick);
                    obj.addProperty("allowed", true);
                    putJson("/helpers/" + lower + ".json", obj.toString());
                    cachedHelpers.add(lower);
                } else {
                    deletePath("/helpers/" + lower + ".json");
                    deletePath("/bindings/" + lower + ".json");
                    cachedHelpers.remove(lower);
                }
                return true;
            } catch (Exception e) {
                return false;
            }
        });
    }

    public static CompletableFuture<Boolean> adminSetOccupied(String nick, boolean occupied) {
        return CompletableFuture.supplyAsync(() -> {
            if (nick == null || nick.isBlank()) return false;
            String lower = nick.trim().toLowerCase(Locale.ROOT);
            try {
                if (occupied) {
                    JsonObject obj = new JsonObject();
                    obj.addProperty("hwid", "MANUAL_LOCKED");
                    obj.addProperty("updatedAt", System.currentTimeMillis());
                    putJson("/bindings/" + lower + ".json", obj.toString());
                } else {
                    deletePath("/bindings/" + lower + ".json");
                }
                return true;
            } catch (Exception e) {
                return false;
            }
        });
    }

    private static void refreshHelpersListSync() {
        try {
            String body = getJson("/helpers.json");
            if (body == null || body.equals("null") || body.isBlank()) {
                return;
            }
            JsonElement root = JsonParser.parseString(body);
            if (!root.isJsonObject()) return;

            Set<String> fresh = new HashSet<>();
            for (Map.Entry<String, JsonElement> entry : root.getAsJsonObject().entrySet()) {
                String keyLower = entry.getKey().toLowerCase(Locale.ROOT);
                JsonElement val = entry.getValue();
                if (val.isJsonPrimitive() && val.getAsJsonPrimitive().isBoolean() && val.getAsBoolean()) {
                    fresh.add(keyLower);
                } else if (val.isJsonObject()) {
                    JsonObject obj = val.getAsJsonObject();
                    boolean allowed = !obj.has("allowed") || obj.get("allowed").getAsBoolean();
                    if (allowed) {
                        fresh.add(keyLower);
                    }
                }
            }
            cachedHelpers.clear();
            cachedHelpers.addAll(fresh);
        } catch (Exception ignored) {
        }
    }

    private static AuthState verifyOrBindNickSync(String nick, boolean saveToConfig) {
        String lower = nick.toLowerCase(Locale.ROOT);
        try {
            if (!cachedHelpers.contains(lower)) {
                currentState = AuthState.NOT_HELPER;
                statusDetail = "Ник " + nick + " не найден в базе хелперов";
                return currentState;
            }

            String bindingBody = getJson("/bindings/" + lower + ".json");
            if (bindingBody == null || bindingBody.equals("null") || bindingBody.isBlank()) {
                JsonObject bindObj = new JsonObject();
                bindObj.addProperty("nick", nick);
                bindObj.addProperty("hwid", LOCAL_HWID);
                bindObj.addProperty("boundAt", System.currentTimeMillis());
                putJson("/bindings/" + lower + ".json", GSON.toJson(bindObj));

                if (saveToConfig) {
                    AutoModerClient.config.myNick = nick;
                    AutoModerClient.saveConfig();
                }
                currentState = AuthState.AUTHORIZED;
                statusDetail = "Авторизован (" + nick + ")";
                return currentState;
            }

            JsonElement parsed = JsonParser.parseString(bindingBody);
            String boundHwid = "";
            if (parsed.isJsonObject() && parsed.getAsJsonObject().has("hwid")) {
                boundHwid = parsed.getAsJsonObject().get("hwid").getAsString();
            } else if (parsed.isJsonPrimitive()) {
                boundHwid = parsed.getAsString();
            }

            if (LOCAL_HWID.equals(boundHwid)) {
                if (saveToConfig) {
                    AutoModerClient.config.myNick = nick;
                    AutoModerClient.saveConfig();
                }
                currentState = AuthState.AUTHORIZED;
                statusDetail = "Авторизован (" + nick + ")";
            } else {
                currentState = AuthState.OCCUPIED_BY_OTHER;
                statusDetail = "Ник " + nick + " привязан к другому ПК";
            }
            return currentState;

        } catch (Exception e) {
            currentState = AuthState.ERROR;
            statusDetail = "Ошибка БД: " + e.getClass().getSimpleName();
            return currentState;
        }
    }

    private static String getJson(String path) throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(DB_URL + path))
                .timeout(Duration.ofSeconds(8))
                .GET()
                .build();
        HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
            return resp.body();
        }
        throw new IllegalStateException("HTTP " + resp.statusCode());
    }

    private static void putJson(String path, String jsonBody) throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(DB_URL + path))
                .timeout(Duration.ofSeconds(8))
                .header("Content-Type", "application/json; charset=UTF-8")
                .PUT(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new IllegalStateException("HTTP " + resp.statusCode());
        }
    }

    private static void deletePath(String path) throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(DB_URL + path))
                .timeout(Duration.ofSeconds(8))
                .DELETE()
                .build();
        HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new IllegalStateException("HTTP " + resp.statusCode());
        }
    }

    private static String computeHardwareId() {
        try {
            String raw = String.join("|",
                    System.getProperty("os.name", ""),
                    System.getProperty("os.arch", ""),
                    System.getProperty("user.name", ""),
                    System.getProperty("user.home", ""),
                    String.valueOf(Runtime.getRuntime().availableProcessors()),
                    Objects.toString(System.getenv("COMPUTERNAME"), ""),
                    Objects.toString(System.getenv("PROCESSOR_IDENTIFIER"), "")
            );
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(raw.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            return "FALLBACK_HWID_" + System.getProperty("user.name", "unknown");
        }
    }
}
