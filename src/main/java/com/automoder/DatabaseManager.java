package com.automoder;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.loader.api.FabricLoader;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

public class DatabaseManager {

    // Укажите URL вашей Firebase Realtime Database (без завершающего слэша) и админ-ключ
    private static final String FIREBASE_DB_URL = "https://automoder-masedworld-default-rtdb.europe-west1.firebasedatabase.app";
    private static final String ADMIN_SECRET_KEY = "fish_N_ships01";

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path LOCAL_CACHE_PATH = FabricLoader.getInstance().getConfigDir().resolve("automoder_db_cache.json");
    private static final DateTimeFormatter NOTE_TIME_FMT = DateTimeFormatter.ofPattern("dd.MM HH:mm");

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(6))
            .build();

    public enum AuthState {
        CHECKING("Проверка доступа..."),
        UNAUTHORIZED("Не зарегистрирован (/automoder reg <ник>)"),
        NOT_A_HELPER("Ник отсутствует в списке хелперов"),
        NICK_OCCUPIED("Ник привязан к другому ПК"),
        NETWORK_ERROR("Ошибка сети (используется кэш)"),
        AUTHORIZED("Авторизован");

        final String description;

        AuthState(String description) {
            this.description = description;
        }
    }

    public record PlayerNote(String nick, String text, String author, String updatedAt) {}

    private static volatile AuthState authState = AuthState.CHECKING;
    private static final Set<String> helpersCache = ConcurrentHashMap.newKeySet();
    private static final Map<String, PlayerNote> notesCache = new ConcurrentHashMap<>();

    static {
        loadLocalCache();
    }

    public static boolean isAuthorized() {
        return authState == AuthState.AUTHORIZED;
    }

    public static String getDetailedStatus() {
        return authState.description;
    }

    public static boolean isHelper(String nick) {
        if (nick == null || nick.isBlank()) return false;
        return helpersCache.contains(nick.trim().toLowerCase(Locale.ROOT));
    }

    public static Set<String> getHelpersSnapshot() {
        return Set.copyOf(helpersCache);
    }

    public static PlayerNote getNote(String nick) {
        if (nick == null || nick.isBlank()) return null;
        return notesCache.get(nick.trim().toLowerCase(Locale.ROOT));
    }

    public static Collection<PlayerNote> getAllNotesSnapshot() {
        return List.copyOf(notesCache.values());
    }

    public static boolean checkAdminKey(String key) {
        return key != null && key.equals(ADMIN_SECRET_KEY);
    }

    public static void verifySavedNickAsync() {
        String savedNick = AutoModerClient.config.myNick;
        if (savedNick == null || savedNick.isBlank()) {
            authState = AuthState.UNAUTHORIZED;
            syncAllAsync();
            return;
        }

        syncAllAsync().thenCompose(v -> verifyNickBinding(savedNick.trim()))
                .thenAccept(state -> authState = state);
    }

    public static CompletableFuture<AuthState> registerNickAsync(String rawNick) {
        String nick = rawNick.trim();
        String lower = nick.toLowerCase(Locale.ROOT);
        String hwid = getHardwareId();

        return syncAllAsync().thenCompose(v -> {
            if (!helpersCache.isEmpty() && !helpersCache.contains(lower)) {
                authState = AuthState.NOT_A_HELPER;
                return CompletableFuture.completedFuture(authState);
            }

            return httpGet("/bindings/" + encodeKey(lower) + ".json").thenCompose(body -> {
                if (body != null && !body.equals("null") && !body.isBlank()) {
                    try {
                        JsonObject obj = JsonParser.parseString(body).getAsJsonObject();
                        boolean occupied = obj.has("occupied") && obj.get("occupied").getAsBoolean();
                        String boundHwid = obj.has("hwid") ? obj.get("hwid").getAsString() : "";

                        if (occupied && !boundHwid.isEmpty() && !boundHwid.equals(hwid)) {
                            authState = AuthState.NICK_OCCUPIED;
                            return CompletableFuture.completedFuture(authState);
                        }
                    } catch (Exception ignored) {
                    }
                }

                JsonObject payload = new JsonObject();
                payload.addProperty("nick", nick);
                payload.addProperty("hwid", hwid);
                payload.addProperty("occupied", true);
                payload.addProperty("updatedAt", LocalDateTime.now().format(NOTE_TIME_FMT));

                return httpPut("/bindings/" + encodeKey(lower) + ".json", GSON.toJson(payload))
                        .thenApply(ok -> {
                            if (ok) {
                                AutoModerClient.config.myNick = nick;
                                AutoModerClient.saveConfig();
                                authState = AuthState.AUTHORIZED;
                            } else {
                                authState = AuthState.NETWORK_ERROR;
                            }
                            return authState;
                        });
            });
        });
    }

    private static CompletableFuture<AuthState> verifyNickBinding(String nick) {
        String lower = nick.toLowerCase(Locale.ROOT);
        String hwid = getHardwareId();

        if (!helpersCache.isEmpty() && !helpersCache.contains(lower)) {
            return CompletableFuture.completedFuture(AuthState.NOT_A_HELPER);
        }

        return httpGet("/bindings/" + encodeKey(lower) + ".json").thenApply(body -> {
            if (body == null) {
                // При отсутствии сети разрешаем работу, если ник есть в локальном кэше хелперов
                return helpersCache.contains(lower) ? AuthState.AUTHORIZED : AuthState.NETWORK_ERROR;
            }
            if (body.equals("null") || body.isBlank()) {
                return AuthState.UNAUTHORIZED;
            }
            try {
                JsonObject obj = JsonParser.parseString(body).getAsJsonObject();
                boolean occupied = obj.has("occupied") && obj.get("occupied").getAsBoolean();
                String boundHwid = obj.has("hwid") ? obj.get("hwid").getAsString() : "";
                if (!occupied) {
                    return AuthState.UNAUTHORIZED;
                }
                if (!boundHwid.equals(hwid)) {
                    return AuthState.NICK_OCCUPIED;
                }
                return AuthState.AUTHORIZED;
            } catch (Exception e) {
                return AuthState.NETWORK_ERROR;
            }
        });
    }

    public static CompletableFuture<Void> syncAllAsync() {
        CompletableFuture<Void> helpersFut = httpGet("/helpers.json").thenAccept(body -> {
            if (body == null || body.equals("null") || body.isBlank()) return;
            try {
                JsonElement el = JsonParser.parseString(body);
                Set<String> fresh = new HashSet<>();
                if (el.isJsonObject()) {
                    for (Map.Entry<String, JsonElement> entry : el.getAsJsonObject().entrySet()) {
                        JsonElement val = entry.getValue();
                        boolean active = val.isJsonPrimitive() && val.getAsJsonPrimitive().isBoolean()
                                ? val.getAsBoolean()
                                : true;
                        if (active) {
                            fresh.add(entry.getKey().trim().toLowerCase(Locale.ROOT));
                        }
                    }
                } else if (el.isJsonArray()) {
                    for (JsonElement item : el.getAsJsonArray()) {
                        if (item != null && !item.isJsonNull()) {
                            fresh.add(item.getAsString().trim().toLowerCase(Locale.ROOT));
                        }
                    }
                }
                if (!fresh.isEmpty()) {
                    helpersCache.clear();
                    helpersCache.addAll(fresh);
                }
            } catch (Exception ignored) {
            }
        });

        CompletableFuture<Void> notesFut = httpGet("/notes.json").thenAccept(body -> {
            if (body == null) return;
            if (body.equals("null") || body.isBlank()) {
                notesCache.clear();
                return;
            }
            try {
                JsonElement el = JsonParser.parseString(body);
                if (el.isJsonObject()) {
                    Map<String, PlayerNote> freshNotes = new ConcurrentHashMap<>();
                    for (Map.Entry<String, JsonElement> entry : el.getAsJsonObject().entrySet()) {
                        if (!entry.getValue().isJsonObject()) continue;
                        JsonObject obj = entry.getValue().getAsJsonObject();
                        String nick = obj.has("nick") ? obj.get("nick").getAsString() : entry.getKey();
                        String text = obj.has("text") ? obj.get("text").getAsString() : "";
                        String author = obj.has("author") ? obj.get("author").getAsString() : "Staff";
                        String updatedAt = obj.has("updatedAt") ? obj.get("updatedAt").getAsString() : "";
                        if (!text.isBlank()) {
                            freshNotes.put(nick.toLowerCase(Locale.ROOT), new PlayerNote(nick, text, author, updatedAt));
                        }
                    }
                    notesCache.clear();
                    notesCache.putAll(freshNotes);
                }
            } catch (Exception ignored) {
            }
        });

        return CompletableFuture.allOf(helpersFut, notesFut).thenRun(DatabaseManager::saveLocalCache);
    }

    public static CompletableFuture<Boolean> saveSharedNoteAsync(String nick, String text, String author) {
        String cleanNick = nick.trim();
        String lower = cleanNick.toLowerCase(Locale.ROOT);
        String timeStr = LocalDateTime.now().format(NOTE_TIME_FMT);

        PlayerNote note = new PlayerNote(cleanNick, text.trim(), author, timeStr);
        notesCache.put(lower, note);
        saveLocalCache();

        JsonObject payload = new JsonObject();
        payload.addProperty("nick", note.nick());
        payload.addProperty("text", note.text());
        payload.addProperty("author", note.author());
        payload.addProperty("updatedAt", note.updatedAt());

        return httpPut("/notes/" + encodeKey(lower) + ".json", GSON.toJson(payload));
    }

    public static CompletableFuture<Boolean> deleteSharedNoteAsync(String nick) {
        String lower = nick.trim().toLowerCase(Locale.ROOT);
        notesCache.remove(lower);
        saveLocalCache();
        return httpDelete("/notes/" + encodeKey(lower) + ".json");
    }

    public static CompletableFuture<Boolean> adminSetHelper(String targetNick, boolean isHelper) {
        String lower = targetNick.trim().toLowerCase(Locale.ROOT);
        if (isHelper) {
            helpersCache.add(lower);
            saveLocalCache();
            return httpPut("/helpers/" + encodeKey(lower) + ".json", "true");
        } else {
            helpersCache.remove(lower);
            saveLocalCache();
            return httpDelete("/helpers/" + encodeKey(lower) + ".json")
                    .thenCompose(ok -> httpDelete("/bindings/" + encodeKey(lower) + ".json"));
        }
    }

    public static CompletableFuture<Boolean> adminSetOccupied(String targetNick, boolean occupied) {
        String lower = targetNick.trim().toLowerCase(Locale.ROOT);
        if (!occupied) {
            return httpDelete("/bindings/" + encodeKey(lower) + ".json");
        }
        JsonObject payload = new JsonObject();
        payload.addProperty("nick", targetNick.trim());
        payload.addProperty("hwid", "MANUAL_LOCK");
        payload.addProperty("occupied", true);
        payload.addProperty("updatedAt", LocalDateTime.now().format(NOTE_TIME_FMT));
        return httpPut("/bindings/" + encodeKey(lower) + ".json", GSON.toJson(payload));
    }

    private static CompletableFuture<String> httpGet(String path) {
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(FIREBASE_DB_URL + path))
                    .timeout(Duration.ofSeconds(6))
                    .GET()
                    .build();
            return HTTP.sendAsync(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
                    .thenApply(res -> res.statusCode() >= 200 && res.statusCode() < 300 ? res.body() : null)
                    .exceptionally(ex -> null);
        } catch (Exception e) {
            return CompletableFuture.completedFuture(null);
        }
    }

    private static CompletableFuture<Boolean> httpPut(String path, String jsonBody) {
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(FIREBASE_DB_URL + path))
                    .timeout(Duration.ofSeconds(6))
                    .header("Content-Type", "application/json; charset=UTF-8")
                    .PUT(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8))
                    .build();
            return HTTP.sendAsync(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
                    .thenApply(res -> res.statusCode() >= 200 && res.statusCode() < 300)
                    .exceptionally(ex -> false);
        } catch (Exception e) {
            return CompletableFuture.completedFuture(false);
        }
    }

    private static CompletableFuture<Boolean> httpDelete(String path) {
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(FIREBASE_DB_URL + path))
                    .timeout(Duration.ofSeconds(6))
                    .DELETE()
                    .build();
            return HTTP.sendAsync(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
                    .thenApply(res -> res.statusCode() >= 200 && res.statusCode() < 300)
                    .exceptionally(ex -> false);
        } catch (Exception e) {
            return CompletableFuture.completedFuture(false);
        }
    }

    private static String encodeKey(String key) {
        return URLEncoder.encode(key, StandardCharsets.UTF_8);
    }

    private static String getHardwareId() {
        try {
            String raw = System.getProperty("os.name", "") + "|"
                    + System.getProperty("os.arch", "") + "|"
                    + System.getProperty("user.name", "") + "|"
                    + System.getenv("COMPUTERNAME") + "|"
                    + System.getenv("PROCESSOR_IDENTIFIER");
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(raw.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 12; i++) {
                sb.append(String.format("%02x", hash[i]));
            }
            return sb.toString();
        } catch (Exception e) {
            return "FALLBACK_HWID";
        }
    }

    private static void saveLocalCache() {
        try {
            LocalCacheData data = new LocalCacheData();
            data.helpers = new ArrayList<>(helpersCache);
            data.notes = new ArrayList<>(notesCache.values());
            Files.createDirectories(LOCAL_CACHE_PATH.getParent());
            Files.writeString(LOCAL_CACHE_PATH, GSON.toJson(data), StandardCharsets.UTF_8);
        } catch (Exception ignored) {
        }
    }

    private static void loadLocalCache() {
        try {
            if (!Files.exists(LOCAL_CACHE_PATH)) return;
            LocalCacheData data = GSON.fromJson(Files.readString(LOCAL_CACHE_PATH, StandardCharsets.UTF_8), LocalCacheData.class);
            if (data == null) return;
            if (data.helpers != null) {
                helpersCache.clear();
                for (String h : data.helpers) {
                    if (h != null && !h.isBlank()) {
                        helpersCache.add(h.trim().toLowerCase(Locale.ROOT));
                    }
                }
            }
            if (data.notes != null) {
                notesCache.clear();
                for (PlayerNote n : data.notes) {
                    if (n != null && n.nick() != null && !n.nick().isBlank()) {
                        notesCache.put(n.nick().toLowerCase(Locale.ROOT), n);
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    private static class LocalCacheData {
        List<String> helpers = new ArrayList<>();
        List<PlayerNote> notes = new ArrayList<>();
    }
}
