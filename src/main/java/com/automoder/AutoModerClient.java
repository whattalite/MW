package com.automoder;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.ChatScreen;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class AutoModerClient implements ClientModInitializer {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path CONFIG_PATH = FabricLoader.getInstance().getConfigDir().resolve("automoder.json");

    static ModConfig config = new ModConfig();
    private static KeyBinding toggleKey;
    private static KeyBinding menuKey;

    private static String lastClipboard = "";
    private static boolean clipboardInitialized = false;

    // Очередь команд для защиты от антиспама сервера
    private static final Queue<String> commandQueue = new ArrayDeque<>();
    private static long lastCommandSentMs = 0;

    // Ожидание второй строки причины наказания
    private static PendingBroadcast pendingBroadcast = null;

    // Ожидание ответа от /realname
    private static PendingRealname pendingRealname = null;

    // Ожидание ответа от /doninfo (правило 5.10)
    private static PendingDoninfo pendingDoninfo = null;

    // Ожидание постраничного ответа от /hist (правило 9.8)
    private static PendingHist pendingHist = null;

    // Список хелперов/модеров проекта
    private static final Set<String> HELPERS_LIST = Set.of(
            "nezex", "rooli303", "menendess1", "astr0hunter", "vict0r",
            "kekey", "whattal1te", "kwickie", "l808", "iq_xlebywka"
    );

    // Разрешенные сервера для 5.9 (остальные surv-1, surv-4, surv-5, surv-7 -> бан 5.12)
    private static final Set<String> ALLOWED_59_SERVERS = Set.of(
            "surv-2", "surv-3", "surv-6", "surv-8"
    );

    // Донаты-исключения для 5.10
    private static final List<String> EXEMPT_DONATES = List.of(
            "креатив", "гл. админ", "гл.админ", "лорд", "элита", "модер",
            "легенда", "король", "спонсор", "оператор", "владелец",
            "антигрифер", "властелин", "админ"
    );

    // Обычные донаты для 5.10 (снимаем наказание + бан 5.12)
    private static final List<String> PUNISH_DONATES = List.of(
            "игрок", "премиум", "вип"
    );

    // Регулярные выражения под форматы LiteBans
    private static final Pattern LIST_PATTERN = Pattern.compile(
            "(?:\\[\\d{2}:\\d{2}:\\d{2}\\]\\s*)?-\\s*(\\S+)\\s+(забанен|замучен|кикнут|предупрежден)\\s+(донатером|модератором)\\s+(\\S+)\\s+в\\s+\\d{2}\\.\\d{2}\\.\\d{4}\\s+\\d{2}:\\d{2}(?:\\s+на\\s+.*?)?\\s+по причине:\\s*'(.*?)'\\s*\\(#(surv-\\d+)\\)(?:\\s*\\[(активен|истек)\\])?",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL
    );

    private static final Pattern LIVE_LINE1_PATTERN = Pattern.compile(
            "»\\s*(\\S+)\\s+был\\s+(забанен|замучен|кикнут|предупрежден)\\s+(донатером|модератором)\\s+(\\S+)",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern LIVE_LINE2_PATTERN = Pattern.compile(
            "»\\s*Причина:\\s*(.+)",
            Pattern.CASE_INSENSITIVE
    );

    // Сканирование /alts: [00:39:56] ** Сканируем игрока possible9, 1 адресов [Онлайн]
    private static final Pattern ALTS_SCAN_PATTERN = Pattern.compile(
            "(?:\\[\\d{2}:\\d{2}:\\d{2}\\]\\s*)?(?:\\*\\*\\s*)?Сканируем игрока\\s+([A-Za-z0-9_]{3,20})",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern CHAT_MSG_PATTERN = Pattern.compile(
            "^(?:\\[\\d{2}:\\d{2}:\\d{2}\\]\\s*)?(?:\\[[^\\]]+\\]\\s*)*(?:[^\\s⇨»:\\[\\]]+\\s+){0,3}(~?[A-Za-z0-9_]{3,20})\\s*(?:⇨|»|:)\\s*(.+)$"
    );

    private static final Pattern REALNAME_PATTERN = Pattern.compile(
            "^>?\\s*~?([A-Za-z0-9_]+)\\s+является\\s+([A-Za-z0-9_]+)",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern HIST_HEADER_PATTERN = Pattern.compile(
            "Список наказаний, полученных игроком\\s+(\\S+)\\s*\\(страница\\s+(\\d+)\\s+из\\s+(\\d+)\\)",
            Pattern.CASE_INSENSITIVE
    );

    // Паттерны нарушений
    private static final Pattern FAMILY_INSULT = Pattern.compile(
            "(?:\\b(?:мам[уеыа]|мать|матер[иь]|мамаш[уеа]|батя|бат[юеи]|отц[ауе]|отец|сестр[уеа]|брат[ауе]|родн[ыу]|семь[юеи]|дед[ау]?|бабк[уеа])\\b.*?(?:ебал|ебу|трах|пидор|шлюх|сук|мраз|хуй|хуе|бля|сос|сдох|умер|конч|уеб|гандон))|(?:(?:ебал|ебу|трах|пидор|шлюх|сук|мраз|хуй|хуе|бля|сос|сдох|умер|конч|уеб|гандон).*?\\b(?:мам[уеыа]|мать|матер[иь]|мамаш[уеа]|батя|бат[юеи]|отц[ауе]|отец|сестр[уеа]|брат[ауе]|родн[ыу]|семь[юеи]|дед[ау]?|бабк[уеа])\\b)",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern STAFF_INSULT = Pattern.compile(
            "(?:\\b(?:модер\\S*|админ\\S*|хелпер\\S*|состав\\S*)\\b.*?(?:даун|еблан|пидор|хуесос|уеб|сук|мраз|шлюх|лох|чмо|гандон|туп|бездар|клоун))|(?:(?:даун|еблан|пидор|хуесос|уеб|сук|мраз|шлюх|лох|чмо|гандон|туп|бездар|клоун).*?\\b(?:модер\\S*|админ\\S*|хелпер\\S*|состав\\S*)\\b)",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern TG_DS_SITE_AD = Pattern.compile(
            "(?:t\\.me/|telegram\\.me/|tg://|discord\\.gg/|discord\\.com/invite/|https?://|www\\.|\\b(?:тгк|телеграм\\S*|телега|дс|дискорд)\\b.*?(?:заходите|подпис|ссылк|канал|сервер|переход|вступ|@\\w+))",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern MC_SERVER_AD = Pattern.compile(
            "(?:\\b(?:mc|play|hub|lobby|go|join)\\.[a-z0-9-]+\\.[a-z]{2,6}\\b|[a-z0-9-]+\\.aternos(?:\\.me|\\s+me)|\\b(?:айпи|ip)\\b\\s*[:=-]?\\s*[a-z0-9.-]+\\.[a-z]{2,6}|заходите на сервер\\s+[a-z0-9.-]+)",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern SERVER_INSULT = Pattern.compile(
            "(?:\\b(?:masedworld|mased|маседворлд|масед|сервер|сервак)\\b.*?(?:говно|параш|хуйн|хуе|помойк|кал|дрисн|убог|отстой|залуп))|(?:(?:говно|параш|хуйн|хуе|помойк|кал|дрисн|убог|отстой|залуп).*?\\b(?:masedworld|mased|маседворлд|масед|сервер|сервак)\\b)",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern CHEAT_CONFESSION = Pattern.compile(
            "(?:\\bя\\s+(?:с\\s+)?(?:чит\\S*|софт\\S*|киллаур\\S*|акб|killaura|xray|иксре\\S*|вх|wh|celestial|целестиал\\S*|nursultan|нурсултан\\S*|akrien|акриен\\S*|wurst|impact|aristois|baritone|баритон\\S*)|\\b(?:у\\s+меня|юзаю|использую|играю\\s+с)\\s+(?:чит\\S*|софт\\S*|киллаур\\S*|акб|иксре\\S*|вх))",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern STRONG_INSULT_61 = Pattern.compile(
            "\\b(?:даун\\S*|еблан\\S*|пидор\\S*|пидр\\S*|хуесос\\S*|уеб\\S*|шлюх\\S*|мраз\\S*|выбляд\\S*|гандон\\S*|чмошник\\S*|долбоеб\\S*|долбаеб\\S*|хуил\\S*|сучар\\S*|сдохни\\S*|убью\\S*|вырежу\\S*)\\b",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern BEGGING_73 = Pattern.compile(
            "(?:\\b(?:дайте|дай|скиньте|скинь|подайте|подарите|подари|выдайте)\\b.*?(?:рес\\S*|денег|бабла|монет\\S*|донат\\S*|кит\\S*|брон\\S*|меч\\S*|алмаз\\S*|незер\\S*|вещ\\S*|шмот\\S*|рубл\\S*))",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern WARP_OR_CLAN_98 = Pattern.compile(
            "(?:/c\\s+join|/warp\\b)",
            Pattern.CASE_INSENSITIVE
    );

    @Override
    public void onInitializeClient() {
        loadConfig();

        KeyBinding.Category modCategory = KeyBinding.Category.create(Identifier.of("automoder", "general"));

        toggleKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.automoder.toggle",
                InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_F8,
                modCategory
        ));

        menuKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.automoder.menu",
                InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_RIGHT_SHIFT,
                modCategory
        ));

        registerCommands();
        registerChatListener();
        registerTickListener();
    }

    private void registerCommands() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) ->
                dispatcher.register(ClientCommandManager.literal("automoder")
                        .executes(ctx -> {
                            MinecraftClient client = MinecraftClient.getInstance();
                            client.send(() -> client.setScreen(new AutoModerScreen()));
                            return 1;
                        })
                        .then(ClientCommandManager.literal("reg")
                                .then(ClientCommandManager.argument("nick", StringArgumentType.word())
                                        .executes(ctx -> {
                                            config.myNick = StringArgumentType.getString(ctx, "nick");
                                            saveConfig();
                                            info("Ник модератора зарегистрирован: §a" + config.myNick);
                                            return 1;
                                        })))
                        .then(ClientCommandManager.literal("toggle")
                                .executes(ctx -> {
                                    config.enabled = !config.enabled;
                                    saveConfig();
                                    info("Статус мода: " + (config.enabled ? "§aВКЛ" : "§cВЫКЛ"));
                                    return 1;
                                }))
                        .then(ClientCommandManager.literal("wait")
                                .then(ClientCommandManager.argument("state", StringArgumentType.word())
                                        .executes(ctx -> {
                                            String st = StringArgumentType.getString(ctx, "state").toLowerCase();
                                            config.waitForReason = st.equals("on") || st.equals("true") || st.equals("вкл");
                                            saveConfig();
                                            info("Ожидание копирования причины: " + (config.waitForReason ? "§aВКЛ" : "§cВЫКЛ"));
                                            return 1;
                                        })))
                        .then(ClientCommandManager.literal("delay")
                                .then(ClientCommandManager.argument("seconds", IntegerArgumentType.integer(1, 6))
                                        .executes(ctx -> {
                                            config.waitSeconds = IntegerArgumentType.getInteger(ctx, "seconds");
                                            saveConfig();
                                            info("Время ожидания причины: §e" + config.waitSeconds + " сек.");
                                            return 1;
                                        })))
                        .then(ClientCommandManager.literal("status")
                                .executes(ctx -> {
                                    info("Мод: " + (config.enabled ? "§aВКЛ" : "§cВЫКЛ")
                                            + " §7| Ник: §f" + (config.myNick.isEmpty() ? "§cНЕ УКАЗАН" : config.myNick)
                                            + " §7| Ожидание причины: " + (config.waitForReason ? "§aВКЛ (" + config.waitSeconds + "с)" : "§cВЫКЛ"));
                                    return 1;
                                }))
                )
        );
    }

    private void registerTickListener() {
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (client.player == null) return;

            while (menuKey.wasPressed()) {
                client.setScreen(new AutoModerScreen());
            }

            while (toggleKey.wasPressed()) {
                config.enabled = !config.enabled;
                saveConfig();
                info("AutoModer: " + (config.enabled ? "§aВКЛЮЧЕН" : "§cВЫКЛЮЧЕН"));
            }

            long now = System.currentTimeMillis();

            // Отправка очереди команд с интервалом 150 мс
            if (!commandQueue.isEmpty() && now - lastCommandSentMs >= 150) {
                String cmd = commandQueue.poll();
                if (cmd != null && client.getNetworkHandler() != null) {
                    client.getNetworkHandler().sendChatCommand(cmd);
                    lastCommandSentMs = now;
                }
            }

            // Проверка таймаута ожидания второй строки причины
            if (pendingBroadcast != null && now - pendingBroadcast.createdMs > config.waitSeconds * 1000L) {
                pendingBroadcast = null;
            }

            // Обработка постраничного /hist после получения всех строк текущей страницы
            if (pendingHist != null) {
                if (now - pendingHist.startedMs > 15000) {
                    pendingHist = null;
                } else if (pendingHist.waitingNextTick && now - pendingHist.lastLineMs >= 350) {
                    pendingHist.waitingNextTick = false;
                    if (!pendingHist.pagesToCheck.isEmpty()) {
                        int nextPage = pendingHist.pagesToCheck.poll();
                        pendingHist.currentPage = nextPage;
                        enqueueCommand("hist " + pendingHist.target + " " + nextPage);
                    } else {
                        finalizeHistCheck(pendingHist);
                        pendingHist = null;
                    }
                }
            }

            if (!config.enabled) return;

            // Мониторинг буфера обмена
            String clip = client.keyboard.getClipboard();
            if (clip == null) clip = "";

            if (!clipboardInitialized) {
                lastClipboard = clip;
                clipboardInitialized = true;
                return;
            }

            if (!clip.equals(lastClipboard)) {
                lastClipboard = clip;
                String cleanClip = stripColors(clip).trim();
                if (!cleanClip.isEmpty()) {
                    handleClipboardText(cleanClip);
                }
            }
        });
    }

    private void registerChatListener() {
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            if (!config.enabled) return;
            String raw = stripColors(message.getString()).trim();
            if (raw.isEmpty()) return;

            long now = System.currentTimeMillis();

            // 1. Обработка ответа от /realname
            if (pendingRealname != null) {
                if (now - pendingRealname.createdMs > 5000) {
                    pendingRealname = null;
                } else {
                    Matcher m = REALNAME_PATTERN.matcher(raw);
                    if (m.find()) {
                        String fake = m.group(1);
                        String real = m.group(2);
                        if (fake.equalsIgnoreCase(pendingRealname.fakeNick)) {
                            String msgToProcess = pendingRealname.messageText;
                            pendingRealname = null;
                            processChatViolation(real, msgToProcess);
                            return;
                        }
                    }
                }
            }

            // 2. Обработка ответа от /doninfo (Правило 5.10)
            if (pendingDoninfo != null) {
                if (now - pendingDoninfo.createdMs > 5000) {
                    pendingDoninfo = null;
                } else {
                    String lower = raw.toLowerCase();
                    if (lower.contains(pendingDoninfo.target.toLowerCase()) || lower.contains("донат") || lower.contains("привилег")) {
                        for (String exempt : EXEMPT_DONATES) {
                            if (lower.contains(exempt)) {
                                info("5.10: у §e" + pendingDoninfo.target + "§7 донат §a" + exempt + "§7 — игнорируем.");
                                pendingDoninfo = null;
                                return;
                            }
                        }
                        for (String punishRank : PUNISH_DONATES) {
                            if (lower.contains(punishRank)) {
                                info("5.10: у §e" + pendingDoninfo.target + "§7 донат §c" + punishRank + "§7 — снимаем бан и наказываем выдавшего.");
                                enqueueCommand("unban " + pendingDoninfo.target + " server:" + pendingDoninfo.server);
                                enqueueCommand("ban " + pendingDoninfo.issuer + " 4h 5.12 server:" + pendingDoninfo.server);
                                pendingDoninfo = null;
                                return;
                            }
                        }
                    }
                }
            }

            // 3. Обработка вывода /hist (Правило 9.8)
            if (pendingHist != null) {
                Matcher hm = HIST_HEADER_PATTERN.matcher(raw);
                if (hm.find()) {
                    String player = hm.group(1);
                    int page = Integer.parseInt(hm.group(2));
                    int total = Integer.parseInt(hm.group(3));
                    if (player.equalsIgnoreCase(pendingHist.target)) {
                        pendingHist.currentPage = page;
                        pendingHist.lastLineMs = now;
                        pendingHist.waitingNextTick = true;
                        if (!pendingHist.pagesInitialized) {
                            pendingHist.pagesInitialized = true;
                            for (int p = total; p >= 2; p--) {
                                pendingHist.pagesToCheck.add(p);
                            }
                        }
                        return;
                    }
                }

                if (pendingHist.pagesInitialized) {
                    pendingHist.lastLineMs = now;
                    pendingHist.waitingNextTick = true;

                    String lower = raw.toLowerCase();
                    if (!config.myNick.isEmpty() && lower.contains(config.myNick.toLowerCase()) && lower.contains("9.8")) {
                        if (lower.contains("замучен")) {
                            pendingHist.last98Type = "MUTE";
                        } else if (lower.contains("забанен")) {
                            pendingHist.last98Type = "BAN";
                        }
                    }
                }
            }
        });
    }

    private void handleClipboardText(String text) {
        // Проверка 0: Строка сканирования /alts ("** Сканируем игрока nick, ...") -> /ban nick 5.3 server:surv
        Matcher altsMatcher = ALTS_SCAN_PATTERN.matcher(text);
        if (altsMatcher.find()) {
            String targetNick = altsMatcher.group(1);
            if (!isModeratorOrHelper("игрок", targetNick)) {
                enqueueCommand("ban " + targetNick + " 5.3 server:surv");
            }
            return;
        }

        // Проверка 1: Строка из /banlist, /mutelist, /kicklist, /warnlist
        Matcher listMatcher = LIST_PATTERN.matcher(text);
        if (listMatcher.find()) {
            String target = listMatcher.group(1);
            String action = listMatcher.group(2).toLowerCase();
            String role = listMatcher.group(3).toLowerCase();
            String issuer = listMatcher.group(4);
            String reason = listMatcher.group(5).trim();
            String server = listMatcher.group(6).toLowerCase();

            handlePunishmentListEntry(target, action, role, issuer, reason, server);
            return;
        }

        // Проверка 2: Уведомление о наказании из живого чата
        String[] lines = text.split("\\r?\\n");
        Matcher line1Matcher = LIVE_LINE1_PATTERN.matcher(lines[0].trim());
        if (line1Matcher.find()) {
            String target = line1Matcher.group(1);
            String action = line1Matcher.group(2).toLowerCase();
            String role = line1Matcher.group(3).toLowerCase();
            String issuer = line1Matcher.group(4);

            if (isModeratorOrHelper(role, issuer)) {
                return;
            }

            if (lines.length >= 2) {
                for (int i = 1; i < lines.length; i++) {
                    Matcher l2 = LIVE_LINE2_PATTERN.matcher(lines[i].trim());
                    if (l2.find()) {
                        evaluatePunishmentReason(target, action, issuer, l2.group(1).trim(), "surv");
                        return;
                    }
                }
            }

            if (config.waitForReason) {
                pendingBroadcast = new PendingBroadcast(target, action, issuer, System.currentTimeMillis());
                info("Ожидаю копирование причины наказания (" + config.waitSeconds + " сек.)...");
            }
            return;
        }

        // Вторая строка ("» Причина: ...") в течение окна ожидания
        Matcher line2Matcher = LIVE_LINE2_PATTERN.matcher(text.trim());
        if (line2Matcher.find() && pendingBroadcast != null) {
            if (System.currentTimeMillis() - pendingBroadcast.createdMs <= config.waitSeconds * 1000L) {
                PendingBroadcast pb = pendingBroadcast;
                pendingBroadcast = null;
                evaluatePunishmentReason(pb.target, pb.action, pb.issuer, line2Matcher.group(1).trim(), "surv");
            }
            return;
        }

        // Проверка 3: Обычное сообщение игрока из чата
        Matcher chatMatcher = CHAT_MSG_PATTERN.matcher(lines[0].trim());
        if (chatMatcher.find()) {
            String rawNick = chatMatcher.group(1);
            String msgContent = chatMatcher.group(2).trim();

            if (isModeratorOrHelper("игрок", rawNick.replace("~", ""))) {
                return;
            }

            if (rawNick.startsWith("~")) {
                String cleanNick = rawNick.substring(1);
                pendingRealname = new PendingRealname(cleanNick, msgContent, System.currentTimeMillis());
                enqueueCommand("realname " + cleanNick);
            } else {
                processChatViolation(rawNick, msgContent);
            }
        }
    }

    private void handlePunishmentListEntry(String target, String action, String role, String issuer, String reason, String server) {
        if (isModeratorOrHelper(role, issuer)) {
            info("Наказание выдано модератором/хелпером §e" + issuer + "§7 — проигнорировано.");
            return;
        }

        if (evaluatePunishmentReason(target, action, issuer, reason, server)) {
            return;
        }

        if (action.equals("забанен") && reason.contains("5.9")) {
            if (!ALLOWED_59_SERVERS.contains(server)) {
                unpunish(target, action, server);
                enqueueCommand("ban " + issuer + " 4h 5.12 server:" + server);
            } else {
                info("5.9 на разрешенном сервере §e" + server + "§7 — проигнорировано.");
            }
            return;
        }

        if (action.equals("забанен") && reason.contains("5.10")) {
            pendingDoninfo = new PendingDoninfo(target, issuer, server, System.currentTimeMillis());
            enqueueCommand("doninfo " + target);
            return;
        }

        if (action.equals("забанен")) {
            unpunish(target, action, server);
            enqueueCommand("ban " + issuer + " 4h 5.12 server:" + server);
        }
    }

    private boolean evaluatePunishmentReason(String target, String action, String issuer, String reason, String server) {
        String serverArg = " server:" + server;

        if (FAMILY_INSULT.matcher(reason).find()) {
            unpunish(target, action, server);
            String punCmd = switch (action) {
                case "забанен" -> "ban " + issuer + " 4h 5.12" + serverArg;
                case "замучен" -> "ban " + issuer + " 2h 5.13" + serverArg;
                case "кикнут" -> "ban " + issuer + " 1h 5.14" + serverArg;
                case "предупрежден" -> "ban " + issuer + " 30m 5.15" + serverArg;
                default -> "ban " + issuer + " 4h 5.12" + serverArg;
            };
            enqueueCommand(punCmd);
            return true;
        }

        if (STAFF_INSULT.matcher(reason).find() || containsHelperInsult(reason)) {
            unpunish(target, action, server);
            enqueueCommand("ban " + issuer + " 5h 6.2" + serverArg);
            return true;
        }

        if (TG_DS_SITE_AD.matcher(reason).find()) {
            unpunish(target, action, server);
            enqueueCommand("ban " + issuer + " 2d 7.4" + serverArg);
            return true;
        }

        if (MC_SERVER_AD.matcher(reason).find()) {
            unpunish(target, action, server);
            enqueueCommand("ban " + issuer + " 7.5" + serverArg);
            return true;
        }

        if (SERVER_INSULT.matcher(reason).find()) {
            unpunish(target, action, server);
            enqueueCommand("ban " + issuer + " 7.7" + serverArg);
            return true;
        }

        return false;
    }

    private void processChatViolation(String nick, String msg) {
        if (CHEAT_CONFESSION.matcher(msg).find()) {
            enqueueCommand("ban " + nick + " 30d 5.1[признание] server:surv");
            return;
        }

        if (FAMILY_INSULT.matcher(msg).find()) {
            enqueueCommand("ban " + nick + " 4h 5.12 server:surv");
            return;
        }

        if (STAFF_INSULT.matcher(msg).find() || containsHelperInsult(msg)) {
            enqueueCommand("ban " + nick + " 5h 6.2");
            return;
        }

        if (TG_DS_SITE_AD.matcher(msg).find()) {
            enqueueCommand("ban " + nick + " 2d 7.4 server:surv");
            return;
        }

        if (MC_SERVER_AD.matcher(msg).find()) {
            enqueueCommand("ban " + nick + " 7.5 server:surv");
            return;
        }

        if (SERVER_INSULT.matcher(msg).find()) {
            enqueueCommand("ban " + nick + " 7.7 server:surv");
            return;
        }

        if (STRONG_INSULT_61.matcher(msg).find()) {
            MinecraftClient client = MinecraftClient.getInstance();
            client.execute(() -> client.setScreen(new ChatScreen("/mute " + nick + " 1h 6.1")));
            return;
        }

        if (BEGGING_73.matcher(msg).find()) {
            enqueueCommand("mute " + nick + " 30m 7.3");
            return;
        }

        if (WARP_OR_CLAN_98.matcher(msg).find()) {
            if (config.myNick == null || config.myNick.isBlank()) {
                info("§cСначала укажи свой ник в меню (Right Shift) или через §e/automoder reg <ник>");
                return;
            }
            pendingHist = new PendingHist(nick, System.currentTimeMillis());
            enqueueCommand("hist " + nick);
        }
    }

    private void finalizeHistCheck(PendingHist hist) {
        if ("MUTE".equals(hist.last98Type)) {
            enqueueCommand("ban " + hist.target + " 1h 9.8[2/2]");
        } else {
            enqueueCommand("mute " + hist.target + " 30m 9.8[1/2]");
        }
    }

    private void unpunish(String target, String action, String server) {
        String serverArg = server.equals("surv") ? "" : " server:" + server;
        switch (action) {
            case "забанен" -> enqueueCommand("unban " + target + serverArg);
            case "замучен" -> enqueueCommand("unmute " + target + serverArg);
            case "предупрежден" -> enqueueCommand("unwarn " + target + serverArg);
        }
    }

    private boolean isModeratorOrHelper(String role, String nick) {
        if (role.contains("модератор")) return true;
        return HELPERS_LIST.contains(nick.toLowerCase());
    }

    private boolean containsHelperInsult(String text) {
        String lower = text.toLowerCase();
        boolean hasHelper = HELPERS_LIST.stream().anyMatch(lower::contains);
        if (!hasHelper) return false;
        return STRONG_INSULT_61.matcher(lower).find() || lower.contains("лох") || lower.contains("чмо") || lower.contains("туп");
    }

    private static void enqueueCommand(String cmd) {
        commandQueue.add(cmd);
    }

    private static String stripColors(String input) {
        return input.replaceAll("§.", "");
    }

    private static void info(String msg) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player != null) {
            client.player.sendMessage(Text.literal("§8[§6AutoModer§8] §7" + msg), false);
        }
    }

    static void loadConfig() {
        try {
            if (Files.exists(CONFIG_PATH)) {
                config = GSON.fromJson(Files.readString(CONFIG_PATH), ModConfig.class);
                if (config == null) config = new ModConfig();
            } else {
                saveConfig();
            }
        } catch (IOException e) {
            config = new ModConfig();
        }
    }

    static void saveConfig() {
        try {
            Files.createDirectories(CONFIG_PATH.getParent());
            Files.writeString(CONFIG_PATH, GSON.toJson(config));
        } catch (IOException ignored) {
        }
    }

    static class ModConfig {
        boolean enabled = true;
        String myNick = "";
        boolean waitForReason = true;
        int waitSeconds = 4;
    }

    private record PendingBroadcast(String target, String action, String issuer, long createdMs) {}
    private record PendingRealname(String fakeNick, String messageText, long createdMs) {}
    private record PendingDoninfo(String target, String issuer, String server, long createdMs) {}

    private static class PendingHist {
        final String target;
        final long startedMs;
        long lastLineMs;
        int currentPage = 1;
        boolean pagesInitialized = false;
        boolean waitingNextTick = false;
        final Deque<Integer> pagesToCheck = new ArrayDeque<>();
        String last98Type = "NONE";

        PendingHist(String target, long startedMs) {
            this.target = target;
            this.startedMs = startedMs;
            this.lastLineMs = startedMs;
        }
    }
}/ban possible9 5.3 server:survpackage com.automoder;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.ChatScreen;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class AutoModerClient implements ClientModInitializer {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path CONFIG_PATH = FabricLoader.getInstance().getConfigDir().resolve("automoder.json");

    static ModConfig config = new ModConfig();
    private static KeyBinding toggleKey;
    private static KeyBinding menuKey;

    private static String lastClipboard = "";
    private static boolean clipboardInitialized = false;

    // Очередь команд для защиты от антиспама сервера
    private static final Queue<String> commandQueue = new ArrayDeque<>();
    private static long lastCommandSentMs = 0;

    // Ожидание второй строки причины наказания
    private static PendingBroadcast pendingBroadcast = null;

    // Ожидание ответа от /realname
    private static PendingRealname pendingRealname = null;

    // Ожидание ответа от /doninfo (правило 5.10)
    private static PendingDoninfo pendingDoninfo = null;

    // Ожидание постраничного ответа от /hist (правило 9.8)
    private static PendingHist pendingHist = null;

    // Список хелперов/модеров проекта
    private static final Set<String> HELPERS_LIST = Set.of(
            "nezex", "rooli303", "menendess1", "astr0hunter", "vict0r",
            "kekey", "whattal1te", "kwickie", "l808", "iq_xlebywka"
    );

    // Разрешенные сервера для 5.9 (остальные surv-1, surv-4, surv-5, surv-7 -> бан 5.12)
    private static final Set<String> ALLOWED_59_SERVERS = Set.of(
            "surv-2", "surv-3", "surv-6", "surv-8"
    );

    // Донаты-исключения для 5.10
    private static final List<String> EXEMPT_DONATES = List.of(
            "креатив", "гл. админ", "гл.админ", "лорд", "элита", "модер",
            "легенда", "король", "спонсор", "оператор", "владелец",
            "антигрифер", "властелин", "админ"
    );

    // Обычные донаты для 5.10 (снимаем наказание + бан 5.12)
    private static final List<String> PUNISH_DONATES = List.of(
            "игрок", "премиум", "вип"
    );

    // Регулярные выражения под форматы LiteBans
    private static final Pattern LIST_PATTERN = Pattern.compile(
            "(?:\\[\\d{2}:\\d{2}:\\d{2}\\]\\s*)?-\\s*(\\S+)\\s+(забанен|замучен|кикнут|предупрежден)\\s+(донатером|модератором)\\s+(\\S+)\\s+в\\s+\\d{2}\\.\\d{2}\\.\\d{4}\\s+\\d{2}:\\d{2}(?:\\s+на\\s+.*?)?\\s+по причине:\\s*'(.*?)'\\s*\\(#(surv-\\d+)\\)(?:\\s*\\[(активен|истек)\\])?",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL
    );

    private static final Pattern LIVE_LINE1_PATTERN = Pattern.compile(
            "»\\s*(\\S+)\\s+был\\s+(забанен|замучен|кикнут|предупрежден)\\s+(донатером|модератором)\\s+(\\S+)",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern LIVE_LINE2_PATTERN = Pattern.compile(
            "»\\s*Причина:\\s*(.+)",
            Pattern.CASE_INSENSITIVE
    );

    // Сканирование /alts: [00:39:56] ** Сканируем игрока possible9, 1 адресов [Онлайн]
    private static final Pattern ALTS_SCAN_PATTERN = Pattern.compile(
            "(?:\\[\\d{2}:\\d{2}:\\d{2}\\]\\s*)?(?:\\*\\*\\s*)?Сканируем игрока\\s+([A-Za-z0-9_]{3,20})",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern CHAT_MSG_PATTERN = Pattern.compile(
            "^(?:\\[\\d{2}:\\d{2}:\\d{2}\\]\\s*)?(?:\\[[^\\]]+\\]\\s*)*(?:[^\\s⇨»:\\[\\]]+\\s+){0,3}(~?[A-Za-z0-9_]{3,20})\\s*(?:⇨|»|:)\\s*(.+)$"
    );

    private static final Pattern REALNAME_PATTERN = Pattern.compile(
            "^>?\\s*~?([A-Za-z0-9_]+)\\s+является\\s+([A-Za-z0-9_]+)",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern HIST_HEADER_PATTERN = Pattern.compile(
            "Список наказаний, полученных игроком\\s+(\\S+)\\s*\\(страница\\s+(\\d+)\\s+из\\s+(\\d+)\\)",
            Pattern.CASE_INSENSITIVE
    );

    // Паттерны нарушений
    private static final Pattern FAMILY_INSULT = Pattern.compile(
            "(?:\\b(?:мам[уеыа]|мать|матер[иь]|мамаш[уеа]|батя|бат[юеи]|отц[ауе]|отец|сестр[уеа]|брат[ауе]|родн[ыу]|семь[юеи]|дед[ау]?|бабк[уеа])\\b.*?(?:ебал|ебу|трах|пидор|шлюх|сук|мраз|хуй|хуе|бля|сос|сдох|умер|конч|уеб|гандон))|(?:(?:ебал|ебу|трах|пидор|шлюх|сук|мраз|хуй|хуе|бля|сос|сдох|умер|конч|уеб|гандон).*?\\b(?:мам[уеыа]|мать|матер[иь]|мамаш[уеа]|батя|бат[юеи]|отц[ауе]|отец|сестр[уеа]|брат[ауе]|родн[ыу]|семь[юеи]|дед[ау]?|бабк[уеа])\\b)",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern STAFF_INSULT = Pattern.compile(
            "(?:\\b(?:модер\\S*|админ\\S*|хелпер\\S*|состав\\S*)\\b.*?(?:даун|еблан|пидор|хуесос|уеб|сук|мраз|шлюх|лох|чмо|гандон|туп|бездар|клоун))|(?:(?:даун|еблан|пидор|хуесос|уеб|сук|мраз|шлюх|лох|чмо|гандон|туп|бездар|клоун).*?\\b(?:модер\\S*|админ\\S*|хелпер\\S*|состав\\S*)\\b)",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern TG_DS_SITE_AD = Pattern.compile(
            "(?:t\\.me/|telegram\\.me/|tg://|discord\\.gg/|discord\\.com/invite/|https?://|www\\.|\\b(?:тгк|телеграм\\S*|телега|дс|дискорд)\\b.*?(?:заходите|подпис|ссылк|канал|сервер|переход|вступ|@\\w+))",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern MC_SERVER_AD = Pattern.compile(
            "(?:\\b(?:mc|play|hub|lobby|go|join)\\.[a-z0-9-]+\\.[a-z]{2,6}\\b|[a-z0-9-]+\\.aternos(?:\\.me|\\s+me)|\\b(?:айпи|ip)\\b\\s*[:=-]?\\s*[a-z0-9.-]+\\.[a-z]{2,6}|заходите на сервер\\s+[a-z0-9.-]+)",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern SERVER_INSULT = Pattern.compile(
            "(?:\\b(?:masedworld|mased|маседворлд|масед|сервер|сервак)\\b.*?(?:говно|параш|хуйн|хуе|помойк|кал|дрисн|убог|отстой|залуп))|(?:(?:говно|параш|хуйн|хуе|помойк|кал|дрисн|убог|отстой|залуп).*?\\b(?:masedworld|mased|маседворлд|масед|сервер|сервак)\\b)",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern CHEAT_CONFESSION = Pattern.compile(
            "(?:\\bя\\s+(?:с\\s+)?(?:чит\\S*|софт\\S*|киллаур\\S*|акб|killaura|xray|иксре\\S*|вх|wh|celestial|целестиал\\S*|nursultan|нурсултан\\S*|akrien|акриен\\S*|wurst|impact|aristois|baritone|баритон\\S*)|\\b(?:у\\s+меня|юзаю|использую|играю\\s+с)\\s+(?:чит\\S*|софт\\S*|киллаур\\S*|акб|иксре\\S*|вх))",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern STRONG_INSULT_61 = Pattern.compile(
            "\\b(?:даун\\S*|еблан\\S*|пидор\\S*|пидр\\S*|хуесос\\S*|уеб\\S*|шлюх\\S*|мраз\\S*|выбляд\\S*|гандон\\S*|чмошник\\S*|долбоеб\\S*|долбаеб\\S*|хуил\\S*|сучар\\S*|сдохни\\S*|убью\\S*|вырежу\\S*)\\b",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern BEGGING_73 = Pattern.compile(
            "(?:\\b(?:дайте|дай|скиньте|скинь|подайте|подарите|подари|выдайте)\\b.*?(?:рес\\S*|денег|бабла|монет\\S*|донат\\S*|кит\\S*|брон\\S*|меч\\S*|алмаз\\S*|незер\\S*|вещ\\S*|шмот\\S*|рубл\\S*))",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern WARP_OR_CLAN_98 = Pattern.compile(
            "(?:/c\\s+join|/warp\\b)",
            Pattern.CASE_INSENSITIVE
    );

    @Override
    public void onInitializeClient() {
        loadConfig();

        KeyBinding.Category modCategory = KeyBinding.Category.create(Identifier.of("automoder", "general"));

        toggleKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.automoder.toggle",
                InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_F8,
                modCategory
        ));

        menuKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.automoder.menu",
                InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_RIGHT_SHIFT,
                modCategory
        ));

        registerCommands();
        registerChatListener();
        registerTickListener();
    }

    private void registerCommands() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) ->
                dispatcher.register(ClientCommandManager.literal("automoder")
                        .executes(ctx -> {
                            MinecraftClient client = MinecraftClient.getInstance();
                            client.send(() -> client.setScreen(new AutoModerScreen()));
                            return 1;
                        })
                        .then(ClientCommandManager.literal("reg")
                                .then(ClientCommandManager.argument("nick", StringArgumentType.word())
                                        .executes(ctx -> {
                                            config.myNick = StringArgumentType.getString(ctx, "nick");
                                            saveConfig();
                                            info("Ник модератора зарегистрирован: §a" + config.myNick);
                                            return 1;
                                        })))
                        .then(ClientCommandManager.literal("toggle")
                                .executes(ctx -> {
                                    config.enabled = !config.enabled;
                                    saveConfig();
                                    info("Статус мода: " + (config.enabled ? "§aВКЛ" : "§cВЫКЛ"));
                                    return 1;
                                }))
                        .then(ClientCommandManager.literal("wait")
                                .then(ClientCommandManager.argument("state", StringArgumentType.word())
                                        .executes(ctx -> {
                                            String st = StringArgumentType.getString(ctx, "state").toLowerCase();
                                            config.waitForReason = st.equals("on") || st.equals("true") || st.equals("вкл");
                                            saveConfig();
                                            info("Ожидание копирования причины: " + (config.waitForReason ? "§aВКЛ" : "§cВЫКЛ"));
                                            return 1;
                                        })))
                        .then(ClientCommandManager.literal("delay")
                                .then(ClientCommandManager.argument("seconds", IntegerArgumentType.integer(1, 6))
                                        .executes(ctx -> {
                                            config.waitSeconds = IntegerArgumentType.getInteger(ctx, "seconds");
                                            saveConfig();
                                            info("Время ожидания причины: §e" + config.waitSeconds + " сек.");
                                            return 1;
                                        })))
                        .then(ClientCommandManager.literal("status")
                                .executes(ctx -> {
                                    info("Мод: " + (config.enabled ? "§aВКЛ" : "§cВЫКЛ")
                                            + " §7| Ник: §f" + (config.myNick.isEmpty() ? "§cНЕ УКАЗАН" : config.myNick)
                                            + " §7| Ожидание причины: " + (config.waitForReason ? "§aВКЛ (" + config.waitSeconds + "с)" : "§cВЫКЛ"));
                                    return 1;
                                }))
                )
        );
    }

    private void registerTickListener() {
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (client.player == null) return;

            while (menuKey.wasPressed()) {
                client.setScreen(new AutoModerScreen());
            }

            while (toggleKey.wasPressed()) {
                config.enabled = !config.enabled;
                saveConfig();
                info("AutoModer: " + (config.enabled ? "§aВКЛЮЧЕН" : "§cВЫКЛЮЧЕН"));
            }

            long now = System.currentTimeMillis();

            // Отправка очереди команд с интервалом 150 мс
            if (!commandQueue.isEmpty() && now - lastCommandSentMs >= 150) {
                String cmd = commandQueue.poll();
                if (cmd != null && client.getNetworkHandler() != null) {
                    client.getNetworkHandler().sendChatCommand(cmd);
                    lastCommandSentMs = now;
                }
            }

            // Проверка таймаута ожидания второй строки причины
            if (pendingBroadcast != null && now - pendingBroadcast.createdMs > config.waitSeconds * 1000L) {
                pendingBroadcast = null;
            }

            // Обработка постраничного /hist после получения всех строк текущей страницы
            if (pendingHist != null) {
                if (now - pendingHist.startedMs > 15000) {
                    pendingHist = null;
                } else if (pendingHist.waitingNextTick && now - pendingHist.lastLineMs >= 350) {
                    pendingHist.waitingNextTick = false;
                    if (!pendingHist.pagesToCheck.isEmpty()) {
                        int nextPage = pendingHist.pagesToCheck.poll();
                        pendingHist.currentPage = nextPage;
                        enqueueCommand("hist " + pendingHist.target + " " + nextPage);
                    } else {
                        finalizeHistCheck(pendingHist);
                        pendingHist = null;
                    }
                }
            }

            if (!config.enabled) return;

            // Мониторинг буфера обмена
            String clip = client.keyboard.getClipboard();
            if (clip == null) clip = "";

            if (!clipboardInitialized) {
                lastClipboard = clip;
                clipboardInitialized = true;
                return;
            }

            if (!clip.equals(lastClipboard)) {
                lastClipboard = clip;
                String cleanClip = stripColors(clip).trim();
                if (!cleanClip.isEmpty()) {
                    handleClipboardText(cleanClip);
                }
            }
        });
    }

    private void registerChatListener() {
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            if (!config.enabled) return;
            String raw = stripColors(message.getString()).trim();
            if (raw.isEmpty()) return;

            long now = System.currentTimeMillis();

            // 1. Обработка ответа от /realname
            if (pendingRealname != null) {
                if (now - pendingRealname.createdMs > 5000) {
                    pendingRealname = null;
                } else {
                    Matcher m = REALNAME_PATTERN.matcher(raw);
                    if (m.find()) {
                        String fake = m.group(1);
                        String real = m.group(2);
                        if (fake.equalsIgnoreCase(pendingRealname.fakeNick)) {
                            String msgToProcess = pendingRealname.messageText;
                            pendingRealname = null;
                            processChatViolation(real, msgToProcess);
                            return;
                        }
                    }
                }
            }

            // 2. Обработка ответа от /doninfo (Правило 5.10)
            if (pendingDoninfo != null) {
                if (now - pendingDoninfo.createdMs > 5000) {
                    pendingDoninfo = null;
                } else {
                    String lower = raw.toLowerCase();
                    if (lower.contains(pendingDoninfo.target.toLowerCase()) || lower.contains("донат") || lower.contains("привилег")) {
                        for (String exempt : EXEMPT_DONATES) {
                            if (lower.contains(exempt)) {
                                info("5.10: у §e" + pendingDoninfo.target + "§7 донат §a" + exempt + "§7 — игнорируем.");
                                pendingDoninfo = null;
                                return;
                            }
                        }
                        for (String punishRank : PUNISH_DONATES) {
                            if (lower.contains(punishRank)) {
                                info("5.10: у §e" + pendingDoninfo.target + "§7 донат §c" + punishRank + "§7 — снимаем бан и наказываем выдавшего.");
                                enqueueCommand("unban " + pendingDoninfo.target + " server:" + pendingDoninfo.server);
                                enqueueCommand("ban " + pendingDoninfo.issuer + " 4h 5.12 server:" + pendingDoninfo.server);
                                pendingDoninfo = null;
                                return;
                            }
                        }
                    }
                }
            }

            // 3. Обработка вывода /hist (Правило 9.8)
            if (pendingHist != null) {
                Matcher hm = HIST_HEADER_PATTERN.matcher(raw);
                if (hm.find()) {
                    String player = hm.group(1);
                    int page = Integer.parseInt(hm.group(2));
                    int total = Integer.parseInt(hm.group(3));
                    if (player.equalsIgnoreCase(pendingHist.target)) {
                        pendingHist.currentPage = page;
                        pendingHist.lastLineMs = now;
                        pendingHist.waitingNextTick = true;
                        if (!pendingHist.pagesInitialized) {
                            pendingHist.pagesInitialized = true;
                            for (int p = total; p >= 2; p--) {
                                pendingHist.pagesToCheck.add(p);
                            }
                        }
                        return;
                    }
                }

                if (pendingHist.pagesInitialized) {
                    pendingHist.lastLineMs = now;
                    pendingHist.waitingNextTick = true;

                    String lower = raw.toLowerCase();
                    if (!config.myNick.isEmpty() && lower.contains(config.myNick.toLowerCase()) && lower.contains("9.8")) {
                        if (lower.contains("замучен")) {
                            pendingHist.last98Type = "MUTE";
                        } else if (lower.contains("забанен")) {
                            pendingHist.last98Type = "BAN";
                        }
                    }
                }
            }
        });
    }

    private void handleClipboardText(String text) {
        // Проверка 0: Строка сканирования /alts ("** Сканируем игрока nick, ...") -> /ban nick 5.3 server:surv
        Matcher altsMatcher = ALTS_SCAN_PATTERN.matcher(text);
        if (altsMatcher.find()) {
            String targetNick = altsMatcher.group(1);
            if (!isModeratorOrHelper("игрок", targetNick)) {
                enqueueCommand("ban " + targetNick + " 5.3 server:surv");
            }
            return;
        }

        // Проверка 1: Строка из /banlist, /mutelist, /kicklist, /warnlist
        Matcher listMatcher = LIST_PATTERN.matcher(text);
        if (listMatcher.find()) {
            String target = listMatcher.group(1);
            String action = listMatcher.group(2).toLowerCase();
            String role = listMatcher.group(3).toLowerCase();
            String issuer = listMatcher.group(4);
            String reason = listMatcher.group(5).trim();
            String server = listMatcher.group(6).toLowerCase();

            handlePunishmentListEntry(target, action, role, issuer, reason, server);
            return;
        }

        // Проверка 2: Уведомление о наказании из живого чата
        String[] lines = text.split("\\r?\\n");
        Matcher line1Matcher = LIVE_LINE1_PATTERN.matcher(lines[0].trim());
        if (line1Matcher.find()) {
            String target = line1Matcher.group(1);
            String action = line1Matcher.group(2).toLowerCase();
            String role = line1Matcher.group(3).toLowerCase();
            String issuer = line1Matcher.group(4);

            if (isModeratorOrHelper(role, issuer)) {
                return;
            }

            if (lines.length >= 2) {
                for (int i = 1; i < lines.length; i++) {
                    Matcher l2 = LIVE_LINE2_PATTERN.matcher(lines[i].trim());
                    if (l2.find()) {
                        evaluatePunishmentReason(target, action, issuer, l2.group(1).trim(), "surv");
                        return;
                    }
                }
            }

            if (config.waitForReason) {
                pendingBroadcast = new PendingBroadcast(target, action, issuer, System.currentTimeMillis());
                info("Ожидаю копирование причины наказания (" + config.waitSeconds + " сек.)...");
            }
            return;
        }

        // Вторая строка ("» Причина: ...") в течение окна ожидания
        Matcher line2Matcher = LIVE_LINE2_PATTERN.matcher(text.trim());
        if (line2Matcher.find() && pendingBroadcast != null) {
            if (System.currentTimeMillis() - pendingBroadcast.createdMs <= config.waitSeconds * 1000L) {
                PendingBroadcast pb = pendingBroadcast;
                pendingBroadcast = null;
                evaluatePunishmentReason(pb.target, pb.action, pb.issuer, line2Matcher.group(1).trim(), "surv");
            }
            return;
        }

        // Проверка 3: Обычное сообщение игрока из чата
        Matcher chatMatcher = CHAT_MSG_PATTERN.matcher(lines[0].trim());
        if (chatMatcher.find()) {
            String rawNick = chatMatcher.group(1);
            String msgContent = chatMatcher.group(2).trim();

            if (isModeratorOrHelper("игрок", rawNick.replace("~", ""))) {
                return;
            }

            if (rawNick.startsWith("~")) {
                String cleanNick = rawNick.substring(1);
                pendingRealname = new PendingRealname(cleanNick, msgContent, System.currentTimeMillis());
                enqueueCommand("realname " + cleanNick);
            } else {
                processChatViolation(rawNick, msgContent);
            }
        }
    }

    private void handlePunishmentListEntry(String target, String action, String role, String issuer, String reason, String server) {
        if (isModeratorOrHelper(role, issuer)) {
            info("Наказание выдано модератором/хелпером §e" + issuer + "§7 — проигнорировано.");
            return;
        }

        if (evaluatePunishmentReason(target, action, issuer, reason, server)) {
            return;
        }

        if (action.equals("забанен") && reason.contains("5.9")) {
            if (!ALLOWED_59_SERVERS.contains(server)) {
                unpunish(target, action, server);
                enqueueCommand("ban " + issuer + " 4h 5.12 server:" + server);
            } else {
                info("5.9 на разрешенном сервере §e" + server + "§7 — проигнорировано.");
            }
            return;
        }

        if (action.equals("забанен") && reason.contains("5.10")) {
            pendingDoninfo = new PendingDoninfo(target, issuer, server, System.currentTimeMillis());
            enqueueCommand("doninfo " + target);
            return;
        }

        if (action.equals("забанен")) {
            unpunish(target, action, server);
            enqueueCommand("ban " + issuer + " 4h 5.12 server:" + server);
        }
    }

    private boolean evaluatePunishmentReason(String target, String action, String issuer, String reason, String server) {
        String serverArg = " server:" + server;

        if (FAMILY_INSULT.matcher(reason).find()) {
            unpunish(target, action, server);
            String punCmd = switch (action) {
                case "забанен" -> "ban " + issuer + " 4h 5.12" + serverArg;
                case "замучен" -> "ban " + issuer + " 2h 5.13" + serverArg;
                case "кикнут" -> "ban " + issuer + " 1h 5.14" + serverArg;
                case "предупрежден" -> "ban " + issuer + " 30m 5.15" + serverArg;
                default -> "ban " + issuer + " 4h 5.12" + serverArg;
            };
            enqueueCommand(punCmd);
            return true;
        }

        if (STAFF_INSULT.matcher(reason).find() || containsHelperInsult(reason)) {
            unpunish(target, action, server);
            enqueueCommand("ban " + issuer + " 5h 6.2" + serverArg);
            return true;
        }

        if (TG_DS_SITE_AD.matcher(reason).find()) {
            unpunish(target, action, server);
            enqueueCommand("ban " + issuer + " 2d 7.4" + serverArg);
            return true;
        }

        if (MC_SERVER_AD.matcher(reason).find()) {
            unpunish(target, action, server);
            enqueueCommand("ban " + issuer + " 7.5" + serverArg);
            return true;
        }

        if (SERVER_INSULT.matcher(reason).find()) {
            unpunish(target, action, server);
            enqueueCommand("ban " + issuer + " 7.7" + serverArg);
            return true;
        }

        return false;
    }

    private void processChatViolation(String nick, String msg) {
        if (CHEAT_CONFESSION.matcher(msg).find()) {
            enqueueCommand("ban " + nick + " 30d 5.1[признание] server:surv");
            return;
        }

        if (FAMILY_INSULT.matcher(msg).find()) {
            enqueueCommand("ban " + nick + " 4h 5.12 server:surv");
            return;
        }

        if (STAFF_INSULT.matcher(msg).find() || containsHelperInsult(msg)) {
            enqueueCommand("ban " + nick + " 5h 6.2");
            return;
        }

        if (TG_DS_SITE_AD.matcher(msg).find()) {
            enqueueCommand("ban " + nick + " 2d 7.4 server:surv");
            return;
        }

        if (MC_SERVER_AD.matcher(msg).find()) {
            enqueueCommand("ban " + nick + " 7.5 server:surv");
            return;
        }

        if (SERVER_INSULT.matcher(msg).find()) {
            enqueueCommand("ban " + nick + " 7.7 server:surv");
            return;
        }

        if (STRONG_INSULT_61.matcher(msg).find()) {
            MinecraftClient client = MinecraftClient.getInstance();
            client.execute(() -> client.setScreen(new ChatScreen("/mute " + nick + " 1h 6.1")));
            return;
        }

        if (BEGGING_73.matcher(msg).find()) {
            enqueueCommand("mute " + nick + " 30m 7.3");
            return;
        }

        if (WARP_OR_CLAN_98.matcher(msg).find()) {
            if (config.myNick == null || config.myNick.isBlank()) {
                info("§cСначала укажи свой ник в меню (Right Shift) или через §e/automoder reg <ник>");
                return;
            }
            pendingHist = new PendingHist(nick, System.currentTimeMillis());
            enqueueCommand("hist " + nick);
        }
    }

    private void finalizeHistCheck(PendingHist hist) {
        if ("MUTE".equals(hist.last98Type)) {
            enqueueCommand("ban " + hist.target + " 1h 9.8[2/2]");
        } else {
            enqueueCommand("mute " + hist.target + " 30m 9.8[1/2]");
        }
    }

    private void unpunish(String target, String action, String server) {
        String serverArg = server.equals("surv") ? "" : " server:" + server;
        switch (action) {
            case "забанен" -> enqueueCommand("unban " + target + serverArg);
            case "замучен" -> enqueueCommand("unmute " + target + serverArg);
            case "предупрежден" -> enqueueCommand("unwarn " + target + serverArg);
        }
    }

    private boolean isModeratorOrHelper(String role, String nick) {
        if (role.contains("модератор")) return true;
        return HELPERS_LIST.contains(nick.toLowerCase());
    }

    private boolean containsHelperInsult(String text) {
        String lower = text.toLowerCase();
        boolean hasHelper = HELPERS_LIST.stream().anyMatch(lower::contains);
        if (!hasHelper) return false;
        return STRONG_INSULT_61.matcher(lower).find() || lower.contains("лох") || lower.contains("чмо") || lower.contains("туп");
    }

    private static void enqueueCommand(String cmd) {
        commandQueue.add(cmd);
    }

    private static String stripColors(String input) {
        return input.replaceAll("§.", "");
    }

    private static void info(String msg) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player != null) {
            client.player.sendMessage(Text.literal("§8[§6AutoModer§8] §7" + msg), false);
        }
    }

    static void loadConfig() {
        try {
            if (Files.exists(CONFIG_PATH)) {
                config = GSON.fromJson(Files.readString(CONFIG_PATH), ModConfig.class);
                if (config == null) config = new ModConfig();
            } else {
                saveConfig();
            }
        } catch (IOException e) {
            config = new ModConfig();
        }
    }

    static void saveConfig() {
        try {
            Files.createDirectories(CONFIG_PATH.getParent());
            Files.writeString(CONFIG_PATH, GSON.toJson(config));
        } catch (IOException ignored) {
        }
    }

    static class ModConfig {
        boolean enabled = true;
        String myNick = "";
        boolean waitForReason = true;
        int waitSeconds = 4;
    }

    private record PendingBroadcast(String target, String action, String issuer, long createdMs) {}
    private record PendingRealname(String fakeNick, String messageText, long createdMs) {}
    private record PendingDoninfo(String target, String issuer, String server, long createdMs) {}

    private static class PendingHist {
        final String target;
        final long startedMs;
        long lastLineMs;
        int currentPage = 1;
        boolean pagesInitialized = false;
        boolean waitingNextTick = false;
        final Deque<Integer> pagesToCheck = new ArrayDeque<>();
        String last98Type = "NONE";

        PendingHist(String target, long startedMs) {
            this.target = target;
            this.startedMs = startedMs;
            this.lastLineMs = startedMs;
        }
    }
}