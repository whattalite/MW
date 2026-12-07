package com.automoder;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import net.minecraft.resources.Identifier;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class AutoModerClient implements ClientModInitializer {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path CONFIG_PATH = FabricLoader.getInstance().getConfigDir().resolve("automoder.json");

    static ModConfig config = new ModConfig();
    static KeyMapping toggleKey;
    static KeyMapping menuKey;

    private static String lastClipboard = "";
    private static boolean clipboardInitialized = false;

    private static final Queue<String> commandQueue = new ArrayDeque<>();
    private static long lastCommandSentMs = 0;

    private static PendingRealname pendingRealname = null;
    private static PendingWwSeen pendingWwSeen = null;
    private static ActiveAltsIpScan activeIpScan = null;
    private static PendingDonatorPunish pendingLiveDonator = null;
    private static PendingDonatorHist pendingDonatorHist = null;
    static ActiveCheatCheck activeCheatCheck = null;

    private static final List<String> recentChatLines = Collections.synchronizedList(new ArrayList<>());
    private static final Map<String, Long> recentlyBanned53 = new ConcurrentHashMap<>();
    private static final Map<String, Long> recentlyPunishedDonators = new ConcurrentHashMap<>();

    static final Set<String> HELPERS_LIST = Set.of(
            "nezex", "rooli303", "menendess1", "astr0hunter", "vict0r",
            "kekey", "whattal1te", "kwickie", "l808", "iq_xlebywka"
    );

    private static final String NICK_CHARS = "A-Za-zА-Яа-яЁё0-9_";

    private static final Pattern ALTS_SCAN_PATTERN = Pattern.compile(
            "(?:\\[\\d{2}:\\d{2}:\\d{2}\\]\\s*)?(?:\\*\\*\\s*)?Сканируем игрока\\s+([" + NICK_CHARS + "]{3,20})",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
    );

    private static final Pattern IPHIST_HEADER_PATTERN = Pattern.compile(
            "История входов для игрока\\s+([" + NICK_CHARS + "]{3,20})",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
    );

    private static final Pattern IPHIST_LINE_PATTERN = Pattern.compile(
            "-\\s*\\[\\d{2}\\.\\d{2}\\.\\d{4}\\]\\s*([" + NICK_CHARS + "]{3,20}):?\\s+(\\d{1,3}(?:\\.\\d{1,3}){3})",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
    );

    private static final Pattern CHAT_MSG_PATTERN = Pattern.compile(
            "^(?:\\[\\d{2}:\\d{2}:\\d{2}\\]\\s*)?(?:\\[[^\\]]+\\]\\s*)*(?:[^\\s⇨»:\\[\\]]+\\s+){0,4}(~?[" + NICK_CHARS + "]{3,20})\\s*(?:⇨|»|:)\\s*(.+)$",
            Pattern.UNICODE_CASE
    );

    private static final Pattern REALNAME_PATTERN = Pattern.compile(
            "^>?\\s*~?([" + NICK_CHARS + "]+)\\s+является\\s+([" + NICK_CHARS + "]+)",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
    );

    private static final Pattern NICK_EXTRACT_PATTERN = Pattern.compile(
            "([" + NICK_CHARS + "]{3,20})",
            Pattern.UNICODE_CASE
    );

    // Пассивный формат: "» Muster_nyb13 был забанен донатером cfdjfidufsfnsf"
    private static final Pattern DONATOR_PASSIVE_PATTERN = Pattern.compile(
            "(?:\\[\\d{2}:\\d{2}:\\d{2}\\]\\s*)?(?:[»>*#\\-]+\\s*)?([" + NICK_CHARS + "]{2,24})\\s+был\\s+(забанен|замучен|кикнут|предупрежд[её]н)\\s+([А-Яа-яЁёA-Za-z.\\-]+)\\s+([" + NICK_CHARS + "]{2,24})",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
    );

    // Объектный формат: "** Игрока dwertyve кикнул донатер MaxProgosha"
    private static final Pattern DONATOR_OBJECT_FIRST_PATTERN = Pattern.compile(
            "(?:\\[\\d{2}:\\d{2}:\\d{2}\\]\\s*)?(?:[»>*#\\-]+\\s*)?Игрока\\s+([" + NICK_CHARS + "]{2,24})\\s+(забанил|замутил|кикнул|предупредил)\\s+(?:([А-Яа-яЁёA-Za-z.\\-]+)\\s+)?([" + NICK_CHARS + "]{2,24})",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
    );

    // Активный формат (с защитой от слова "Игрока" перед ником выдавшего)
    private static final Pattern DONATOR_ACTIVE_PATTERN = Pattern.compile(
            "(?:\\[\\d{2}:\\d{2}:\\d{2}\\]\\s*)?(?:[»>*#\\-]+\\s*)?(?!Игрока\\b)(?:([А-Яа-яЁёA-Za-z.\\-]+)\\s+)?([" + NICK_CHARS + "]{2,24})\\s+(забанил|замутил|кикнул|предупредил)\\s+(?:игрока\\s+)?([" + NICK_CHARS + "]{2,24})",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
    );

    private static final Pattern DONATOR_REASON_LINE_PATTERN = Pattern.compile(
            "(?:\\[\\d{2}:\\d{2}:\\d{2}\\]\\s*)?(?:[»>*#\\-]+\\s*)?Причина:\\s*(.+)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
    );

    private static final Pattern INLINE_REASON_PATTERN = Pattern.compile(
            "по\\s+причине:?\\s*['\"]?([^'\"\\r\\n]+)['\"]?",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
    );

    private static final Pattern RULE_NUMBER_EXTRACT = Pattern.compile("\\b(\\d+\\.\\d+(?:\\.\\d+)?)\\b");

    private static final Pattern VALID_WORD_REASONS = Pattern.compile(
            "\\b(?:оск\\S*|мат\\S*|флуд\\S*|спам\\S*|капс\\S*|реклам\\S*|пиар\\S*|попрош\\S*|обман\\S*|грифер\\S*|багоюз\\S*|дюп\\S*|чит\\S*|тим\\S*|помех\\S*|неадекв\\S*|розжиг\\S*|упом\\S*)\\b",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
    );

    private static final Pattern HIST_ACTIVE_RULE_PATTERN = Pattern.compile(
            "\\[активен\\].*?\\b(5\\.1[2-5])\\b",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
    );

    private static final Pattern FAMILY_INSULT = Pattern.compile(
            "(?:\\b(?:мам\\S*|мать|матер\\S*|мамаш\\S*|мамку|маму|маме|мамы|мама|матери|батя\\S*|бат[юеи]\\S*|отц\\S*|отец|пап[ауеы]\\S*|папаш\\S*|сестр\\S*|брат\\S*|родн\\S*|семь\\S*|дед\\S*|бабк\\S*|бабуш\\S*|родител\\S*|т[её]щ\\S*|отчим\\S*|мачех\\S*|сын\\S*|доч\\S*)\\b.*?" +
            "(?:еб\\S*|ёб\\S*|трах\\S*|пидор\\S*|пидр\\S*|шлюх\\S*|сук\\S*|суч\\S*|мраз\\S*|хуй\\S*|хуе\\S*|хуё\\S*|хуи\\S*|бля\\S*|сос\\S*|сдох\\S*|умер\\S*|умр\\S*|подох\\S*|конч\\S*|уеб\\S*|уёб\\S*|гандон\\S*|гондон\\S*|шмар\\S*|шалав\\S*|даун\\S*|чмо\\S*|лох\\S*|тварь\\S*|твар\\S*|в\\s*канав\\S*|под\\s*забор\\S*|без\\s*мам\\S*|сирот\\S*|детдом\\S*))|" +
            "(?:(?:еб\\S*|ёб\\S*|трах\\S*|пидор\\S*|пидр\\S*|шлюх\\S*|сук\\S*|суч\\S*|мраз\\S*|хуй\\S*|хуе\\S*|хуё\\S*|хуи\\S*|бля\\S*|сос\\S*|сдох\\S*|умер\\S*|умр\\S*|подох\\S*|конч\\S*|уеб\\S*|уёб\\S*|гандон\\S*|гондон\\S*|шмар\\S*|шалав\\S*|даун\\S*|чмо\\S*|лох\\S*|тварь\\S*|твар\\S*|в\\s*канав\\S*|под\\s*забор\\S*).*?" +
            "\\b(?:мам\\S*|мать|матер\\S*|мамаш\\S*|батя\\S*|бат[юеи]\\S*|отц\\S*|отец|пап[ауеы]\\S*|сестр\\S*|брат\\S*|родн\\S*|семь\\S*|дед\\S*|бабк\\S*|бабуш\\S*|родител\\S*|отчим\\S*|мачех\\S*)\\b)|" +
            "(?:\\b(?:mq|мкью|мкю|мать\\s*ебал|маму\\s*ебал|ебал\\s*мать|ебал\\s*маму|мать\\s*в\\s*канаве|без\\s*матери|сын\\s*шлюхи|сын\\s*шалавы|сын\\s*бляди|сын\\s*собаки|сын\\s*говна)\\b)",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
    );

    private static final Pattern STRONG_INSULT_61 = Pattern.compile(
            "\\b(?:" +
            "даун\\S*|еблан\\S*|ебанат\\S*|ебан\\S*|ебуч\\S*|пидор\\S*|пидр\\S*|пидарас\\S*|педик\\S*|" +
            "хуесос\\S*|хуисос\\S*|хуйло\\S*|хуил\\S*|хуеплет\\S*|хуеплёт\\S*|" +
            "уеб\\S*|уёб\\S*|уебок\\S*|уёбок\\S*|уебан\\S*|уебищ\\S*|уёбищ\\S*|" +
            "шлюх\\S*|шалав\\S*|шмар\\S*|бляд\\S*|блят\\S*|мраз\\S*|тварь\\S*|твар\\S*|" +
            "выбляд\\S*|выродок\\S*|гандон\\S*|гондон\\S*|чмо\\S*|чмошник\\S*|чмыр\\S*|" +
            "долбоеб\\S*|долбоёб\\S*|долбаеб\\S*|долбаёб\\S*|дебил\\S*|дегенерат\\S*|имбецил\\S*|" +
            "кретин\\S*|идиот\\S*|придурок\\S*|придур\\S*|мудак\\S*|мудил\\S*|мудозвон\\S*|" +
            "сучар\\S*|сук[аи]\\b|псина\\S*|шавка\\S*|чушк\\S*|чухан\\S*|петух\\S*|петушар\\S*|" +
            "опущен\\S*|терпил\\S*|соси\\S*|отсос\\S*|хуй\\s*соси|пошел\\s*нахуй|пошёл\\s*нахуй|иди\\s*нахуй|" +
            "сдохни\\S*|подохни\\S*|убью\\S*|вырежу\\S*|зарежу\\S*|вскройся\\S*|убейся\\S*|" +
            "нищ\\S*|нищеброд\\S*|бездар\\S*|клоун\\S*|лох\\S*|лошар\\S*|бомж\\S*|слит\\S*|попущ\\S*" +
            ")\\b",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
    );

    enum DonatorActionType {
        BAN, MUTE, KICK, WARN;

        static DonatorActionType fromRussianVerb(String verb) {
            if (verb == null) return BAN;
            String v = verb.toLowerCase(Locale.ROOT);
            if (v.startsWith("забан")) return BAN;
            if (v.startsWith("замут")) return MUTE;
            if (v.startsWith("кик")) return KICK;
            if (v.startsWith("предупре")) return WARN;
            return BAN;
        }
    }

    static String getToggleKeyName() {
        return toggleKey != null ? toggleKey.getTranslatedKeyMessage().getString() : "F8";
    }

    static String getMenuKeyName() {
        return menuKey != null ? menuKey.getTranslatedKeyMessage().getString() : "RShift";
    }

    static String getModeratorNick() {
        if (config.moderatorNick != null && !config.moderatorNick.isBlank()) {
            return config.moderatorNick.trim();
        }
        return "astr0hunter";
    }

    @Override
    public void onInitializeClient() {
        loadConfig();
        DatabaseManager.verifySavedNickAsync();

        KeyMapping.Category modCategory = KeyMapping.Category.register(
                Identifier.fromNamespaceAndPath("automoder", "general")
        );

        toggleKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.automoder.toggle",
                InputConstants.KEY_F8,
                modCategory
        ));

        menuKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.automoder.menu",
                InputConstants.KEY_RSHIFT,
                modCategory
        ));

        registerCommands();
        registerChatListener();
        registerTickListener();
        registerHudRenderer();
    }

    private void registerCommands() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
            dispatcher.register(ClientCommands.literal("ww")
                    .executes(ctx -> {
                        if (!DatabaseManager.isAuthorized()) {
                            info("§cДоступ запрещён: §e" + DatabaseManager.getState().label + "§7. Зарегистрируйтесь через §e/automoder reg <ник>");
                            return 0;
                        }

                        Minecraft client = Minecraft.getInstance();
                        if (client.player == null || client.getConnection() == null) return 0;

                        String rawClip = client.keyboardHandler.getClipboard();
                        if (rawClip == null) rawClip = "";
                        String cleanClip = stripColors(rawClip).trim();

                        String targetNick = extractNickFromClipboard(cleanClip);
                        if (targetNick == null) {
                            info("§cВ буфере обмена не найден ник игрока для /ww.");
                            return 0;
                        }

                        startCheatCheck(targetNick);
                        return 1;
                    })
                    .then(ClientCommands.argument("nick", StringArgumentType.word())
                            .executes(ctx -> {
                                if (!DatabaseManager.isAuthorized()) {
                                    info("§cДоступ запрещён: §e" + DatabaseManager.getState().label + "§7. Зарегистрируйтесь через §e/automoder reg <ник>");
                                    return 0;
                                }
                                String targetNick = StringArgumentType.getString(ctx, "nick").trim();
                                startCheatCheck(targetNick);
                                return 1;
                            }))
            );

            dispatcher.register(ClientCommands.literal("automoder")
                    .executes(ctx -> {
                        Minecraft client = Minecraft.getInstance();
                        client.execute(() -> openGuiScreen(client, new AutoModerScreen()));
                        return 1;
                    })
                    .then(ClientCommands.literal("reg")
                            .then(ClientCommands.argument("nick", StringArgumentType.greedyString())
                                    .executes(ctx -> {
                                        String nick = StringArgumentType.getString(ctx, "nick").trim();
                                        info("Проверка и привязка ника §e" + nick + "§7 в базе данных...");
                                        DatabaseManager.registerNickAsync(nick).thenAccept(st -> {
                                            Minecraft.getInstance().execute(() -> {
                                                if (st == DatabaseManager.AuthState.AUTHORIZED) {
                                                    info("§aУспешно! Ник §e" + nick + " §aзакреплён за этим ПК. Мод активен.");
                                                } else {
                                                    info("§cОшибка регистрации: §e" + st.label);
                                                }
                                            });
                                        });
                                        return 1;
                                    })))
                    .then(ClientCommands.literal("toggle")
                            .executes(ctx -> {
                                if (!DatabaseManager.isAuthorized()) {
                                    info("§cМод заблокирован: §e" + DatabaseManager.getState().label);
                                    return 0;
                                }
                                config.enabled = !config.enabled;
                                saveConfig();
                                info("Статус мода: " + (config.enabled ? "§aВКЛ" : "§cВЫКЛ"));
                                return 1;
                            }))
                    .then(ClientCommands.literal("status")
                            .executes(ctx -> {
                                info("Доступ: §e" + DatabaseManager.getState().label
                                        + " §7| Работа: " + (config.enabled ? "§aВКЛ" : "§cВЫКЛ")
                                        + " §7| Ник: §f" + (config.myNick.isEmpty() ? "§cНЕ УКАЗАН" : config.myNick));
                                return 1;
                            }))
                    .then(ClientCommands.literal("db")
                            .then(ClientCommands.argument("key", StringArgumentType.word())
                                    .then(ClientCommands.literal("addhelper")
                                            .then(ClientCommands.argument("nick", StringArgumentType.greedyString())
                                                    .executes(ctx -> handleDbAdmin(
                                                            StringArgumentType.getString(ctx, "key"),
                                                            "addhelper",
                                                            StringArgumentType.getString(ctx, "nick")
                                                    ))))
                                    .then(ClientCommands.literal("delhelper")
                                            .then(ClientCommands.argument("nick", StringArgumentType.greedyString())
                                                    .executes(ctx -> handleDbAdmin(
                                                            StringArgumentType.getString(ctx, "key"),
                                                            "delhelper",
                                                            StringArgumentType.getString(ctx, "nick")
                                                    ))))
                                    .then(ClientCommands.literal("free")
                                            .then(ClientCommands.argument("nick", StringArgumentType.greedyString())
                                                    .executes(ctx -> handleDbAdmin(
                                                            StringArgumentType.getString(ctx, "key"),
                                                            "free",
                                                            StringArgumentType.getString(ctx, "nick")
                                                    ))))
                                    .then(ClientCommands.literal("occupy")
                                            .then(ClientCommands.argument("nick", StringArgumentType.greedyString())
                                                    .executes(ctx -> handleDbAdmin(
                                                            StringArgumentType.getString(ctx, "key"),
                                                            "occupy",
                                                            StringArgumentType.getString(ctx, "nick")
                                                    ))))
                            ))
            );
        });
    }

    static void startCheatCheck(String targetNick) {
        Minecraft client = Minecraft.getInstance();
        if (client.player == null || client.getConnection() == null) return;

        String modNick = getModeratorNick();
        String noticePart1 = targetNick + " Приветствуем, Вам необходимо написать свой дискорд юзернейм Модератору " + modNick + ". "
                + "В случае - лива с игры/игнорирование просьбы модератора до проверки и в процессе - будет моментальная блокировка.";
        String noticePart2 = targetNick + " Признание об использовании запрещённых модификаций в чат - выдаётся первичное смягчение ввиде 30 дней.";

        enqueueCommand("ccheck call " + targetNick);
        enqueueCommand("tp " + targetNick);
        enqueueCommand("ccheck hold " + targetNick);
        enqueueChatMessage(noticePart1);
        enqueueChatMessage(noticePart2);
        enqueueCommand("seen " + targetNick);

        pendingWwSeen = new PendingWwSeen(targetNick, System.currentTimeMillis());
        activeCheatCheck = new ActiveCheatCheck(targetNick, System.currentTimeMillis(), 5 * 60 * 1000L);
        info("Вызов на проверку §e" + targetNick + "§7 запущен (таймер 05:00).");
    }

    static void releaseCheatCheck() {
        if (activeCheatCheck == null) return;
        String target = activeCheatCheck.targetNick;
        activeCheatCheck = null;
        pendingWwSeen = null;
        enqueueCommand("ccheck unhold " + target);
        enqueueCommand("ccheck free " + target);
        info("§aПроверка игрока §e" + target + " §aзавершена (игрок отпущен).");
    }

    private int handleDbAdmin(String key, String action, String targetNick) {
        if (!DatabaseManager.checkAdminKey(key)) {
            info("§cНеверный админ-ключ базы данных.");
            return 0;
        }
        String cleanTarget = targetNick.trim();
        switch (action) {
            case "addhelper" -> DatabaseManager.adminSetHelper(cleanTarget, true)
                    .thenAccept(ok -> Minecraft.getInstance().execute(() ->
                            info(ok ? "§aНик §e" + cleanTarget + " §aдобавлен в список хелперов БД." : "§cОшибка записи в БД.")));
            case "delhelper" -> DatabaseManager.adminSetHelper(cleanTarget, false)
                    .thenAccept(ok -> Minecraft.getInstance().execute(() ->
                            info(ok ? "§aНик §e" + cleanTarget + " §aудалён из списка хелперов и освобождён." : "§cОшибка записи в БД.")));
            case "free" -> DatabaseManager.adminSetOccupied(cleanTarget, false)
                    .thenAccept(ok -> Minecraft.getInstance().execute(() ->
                            info(ok ? "§aПривязка ника §e" + cleanTarget + " §aсброшена (теперь свободен)." : "§cОшибка записи в БД.")));
            case "occupy" -> DatabaseManager.adminSetOccupied(cleanTarget, true)
                    .thenAccept(ok -> Minecraft.getInstance().execute(() ->
                            info(ok ? "§aНик §e" + cleanTarget + " §aпомечен как занятый в БД." : "§cОшибка записи в БД.")));
        }
        return 1;
    }

    private void registerTickListener() {
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (client.player == null) return;

            while (menuKey.consumeClick()) {
                openGuiScreen(client, new AutoModerScreen());
            }

            while (toggleKey.consumeClick()) {
                if (!DatabaseManager.isAuthorized()) {
                    info("§cМод не активирован: §e" + DatabaseManager.getState().label);
                    continue;
                }
                config.enabled = !config.enabled;
                saveConfig();
                info("AutoModer: " + (config.enabled ? "§aВКЛЮЧЕН" : "§cВЫКЛЮЧЕН"));
            }

            if (!DatabaseManager.isAuthorized()) {
                return;
            }

            long now = System.currentTimeMillis();

            if (!commandQueue.isEmpty() && now - lastCommandSentMs >= 450) {
                String entry = commandQueue.poll();
                if (entry != null && client.getConnection() != null) {
                    if (entry.startsWith("CHAT:")) {
                        String chatMsg = entry.substring(5);
                        if (chatMsg.length() > 256) {
                            chatMsg = chatMsg.substring(0, 256);
                        }
                        client.getConnection().sendChat(chatMsg);
                    } else {
                        client.getConnection().sendCommand(entry);
                        if (pendingWwSeen != null && entry.equalsIgnoreCase("seen " + pendingWwSeen.target)) {
                            pendingWwSeen.seenSentMs = now;
                        }
                    }
                    lastCommandSentMs = now;
                }
            }

            if (pendingWwSeen != null && pendingWwSeen.seenSentMs > 0) {
                if (now - pendingWwSeen.seenSentMs >= 2500) {
                    String leaver = pendingWwSeen.target;
                    pendingWwSeen = null;
                    activeCheatCheck = null;
                    info("Игрок §e" + leaver + "§7 не найден в /seen — бан за лив с проверки.");
                    enqueueCommand("ban " + leaver + " 5.1[Лив с проверки] server:anarchy -s");
                }
            }

            if (pendingLiveDonator != null && now - pendingLiveDonator.createdMs >= 400) {
                PendingDonatorPunish ready = pendingLiveDonator;
                pendingLiveDonator = null;
                evaluateAndProcessDonatorPunishment(
                        ready.issuerNick,
                        ready.victimNick,
                        ready.actionType,
                        ready.reason,
                        true
                );
            }

            tickPendingDonatorHist(now);

            if (activeIpScan != null) {
                if (!activeIpScan.iphistSent) {
                    if (now - activeIpScan.lastRedLineMs >= 350) {
                        if (activeIpScan.redNicks.size() < 3) {
                            activeIpScan = null;
                        } else {
                            activeIpScan.iphistSent = true;
                            activeIpScan.iphistSentMs = now;
                            enqueueCommand("iphist " + activeIpScan.targetNick);
                            for (String redNick : activeIpScan.redNicks) {
                                enqueueCommand("iphist " + redNick);
                            }
                        }
                    }
                } else {
                    if (now - activeIpScan.iphistSentMs >= 2200 && now - activeIpScan.lastIpLineMs >= 600) {
                        evaluateAndFinishIpScan(activeIpScan);
                        activeIpScan = null;
                    } else if (now - activeIpScan.startedMs > 15000) {
                        activeIpScan = null;
                    }
                }
            }

            if (!config.enabled) return;

            String clip = client.keyboardHandler.getClipboard();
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

    private void registerHudRenderer() {
        HudElementRegistry.attachElementBefore(
                VanillaHudElements.CHAT,
                Identifier.fromNamespaceAndPath("automoder", "cheat_check_timer"),
                (GuiGraphicsExtractor context, DeltaTracker tickCounter) -> {
                    if (!DatabaseManager.isAuthorized() || activeCheatCheck == null) return;

                    Minecraft client = Minecraft.getInstance();
                    if (client.player == null) return;

                    long remMs = activeCheatCheck.getRemainingMs();
                    long totalSec = remMs / 1000L;
                    long min = totalSec / 60L;
                    long sec = totalSec % 60L;
                    String timerStr = remMs > 0 ? String.format("%02d:%02d", min, sec) : "00:00 (ВРЕМЯ ВЫШЛО)";

                    int boxW = 192;
                    int boxH = 54;
                    int x = 10;
                    int y = 10;

                    int accentCol = remMs > 60_000L ? 0xFF5B8DEF : (remMs > 0 ? 0xFFF59E0B : 0xFFEF4444);

                    context.fill(x, y, x + boxW, y + boxH, 0xEC111318);
                    context.fill(x, y, x + 3, y + boxH, accentCol);
                    context.fill(x, y, x + boxW, y + 1, 0xFF252A36);
                    context.fill(x, y + boxH - 1, x + boxW, y + boxH, 0xFF252A36);
                    context.fill(x + boxW - 1, y, x + boxW, y + boxH, 0xFF252A36);

                    context.text(client.font, "Проверка 5.1 (Анархия)", x + 9, y + 7, 0xFFF3F4F6, false);
                    context.text(client.font, "Игрок: " + activeCheatCheck.targetNick, x + 9, y + 20, 0xFF8A91A4, false);
                    context.text(client.font, "Таймер: " + timerStr, x + 9, y + 32, accentCol, false);
                    context.text(client.font, "Меню [" + getMenuKeyName() + "] -> 5.1", x + 9, y + 43, 0xFF6B7280, false);
                }
        );
    }

    private void evaluateAndFinishIpScan(ActiveAltsIpScan scan) {
        if (scan.redNicks.size() < 3) return;
        if (isRecentlyBanned53(scan.targetNick)) return;

        Set<String> commonSubnets = new HashSet<>(
                scan.subnetsByNick.getOrDefault(scan.targetNick.toLowerCase(Locale.ROOT), Set.of())
        );
        if (commonSubnets.isEmpty()) return;

        for (String redNick : scan.redNicks) {
            Set<String> redSubnets = scan.subnetsByNick.getOrDefault(redNick.toLowerCase(Locale.ROOT), Set.of());
            commonSubnets.retainAll(redSubnets);
            if (commonSubnets.isEmpty()) {
                return;
            }
        }

        String matchedSubnet = commonSubnets.iterator().next();
        markBanned53(scan.targetNick);
        info("5.3: подтверждена единая подсеть §e" + matchedSubnet + "§7 на 3 забаненных аккаунтах (§c"
                + String.join(", ", scan.redNicks) + "§7)! Бан §e" + scan.targetNick);
        enqueueCommand("ban " + scan.targetNick + " 5.3 server:anarchy -s");
    }

    private static String toSubnet24(String ip) {
        String[] parts = ip.trim().split("\\.");
        if (parts.length != 4) return ip.trim();
        return parts[0] + "." + parts[1] + "." + parts[2] + ".0/24";
    }

    private void registerChatListener() {
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            if (!DatabaseManager.isAuthorized()) return;

            String raw = stripColors(message.getString()).trim();
            if (raw.isEmpty()) return;

            synchronized (recentChatLines) {
                recentChatLines.add(raw);
                while (recentChatLines.size() > 40) {
                    recentChatLines.remove(0);
                }
            }

            handleDonatorHistChatLine(raw);

            if (!config.enabled) return;

            long now = System.currentTimeMillis();

            if (pendingWwSeen != null && pendingWwSeen.seenSentMs > 0) {
                String lower = raw.toLowerCase(Locale.ROOT);
                if (lower.contains(pendingWwSeen.target.toLowerCase(Locale.ROOT))) {
                    if (lower.contains("онлайн") || lower.contains("в сети")) {
                        info("Игрок §e" + pendingWwSeen.target + "§a в сети — проверка продолжается.");
                        pendingWwSeen = null;
                        return;
                    } else if (lower.contains("оффлайн") || lower.contains("не найден")) {
                        String leaver = pendingWwSeen.target;
                        pendingWwSeen = null;
                        activeCheatCheck = null;
                        enqueueCommand("ban " + leaver + " 5.1[Лив с проверки] server:anarchy -s");
                        return;
                    }
                }
            }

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

            if (pendingLiveDonator != null && now - pendingLiveDonator.createdMs <= 1200) {
                Matcher reasonLineM = DONATOR_REASON_LINE_PATTERN.matcher(raw);
                if (reasonLineM.find()) {
                    pendingLiveDonator.reason = cleanReasonText(reasonLineM.group(1));
                    PendingDonatorPunish ready = pendingLiveDonator;
                    pendingLiveDonator = null;
                    evaluateAndProcessDonatorPunishment(
                            ready.issuerNick,
                            ready.victimNick,
                            ready.actionType,
                            ready.reason,
                            true
                    );
                    return;
                }
            }

            if (tryCaptureLiveDonatorLine(raw, now)) {
                return;
            }

            Matcher scanStart = ALTS_SCAN_PATTERN.matcher(raw);
            if (scanStart.find()) {
                String joinedNick = scanStart.group(1);
                if (isHelper(joinedNick) || isRecentlyBanned53(joinedNick)) {
                    activeIpScan = null;
                    return;
                }
                List<String> redOnHeader = extractRedNicks(message);
                boolean targetAlreadyBanned = redOnHeader.stream().anyMatch(rn -> rn.equalsIgnoreCase(joinedNick));
                if (targetAlreadyBanned) {
                    activeIpScan = null;
                    return;
                }
                activeIpScan = new ActiveAltsIpScan(joinedNick, now);
                return;
            }

            if (activeIpScan != null) {
                if (!activeIpScan.iphistSent && now - activeIpScan.startedMs <= 2500) {
                    List<String> redInLine = extractRedNicks(message);
                    if (!redInLine.isEmpty()) {
                        activeIpScan.lastRedLineMs = now;
                        for (String rn : redInLine) {
                            if (rn.equalsIgnoreCase(activeIpScan.targetNick)) {
                                activeIpScan = null;
                                return;
                            }
                            if (activeIpScan.redNicks.size() >= 3) continue;
                            boolean alreadyAdded = activeIpScan.redNicks.stream().anyMatch(x -> x.equalsIgnoreCase(rn));
                            if (!alreadyAdded) {
                                activeIpScan.redNicks.add(rn);
                            }
                        }
                    }
                }

                Matcher headerMatcher = IPHIST_HEADER_PATTERN.matcher(raw);
                if (headerMatcher.find()) {
                    activeIpScan.currentHistNick = headerMatcher.group(1).toLowerCase(Locale.ROOT);
                    activeIpScan.lastIpLineMs = now;
                    return;
                }

                Matcher ipMatcher = IPHIST_LINE_PATTERN.matcher(raw);
                if (ipMatcher.find()) {
                    String histNick = ipMatcher.group(1).toLowerCase(Locale.ROOT);
                    if (!activeIpScan.currentHistNick.isEmpty()) {
                        histNick = activeIpScan.currentHistNick;
                    }
                    String subnet24 = toSubnet24(ipMatcher.group(2));
                    activeIpScan.subnetsByNick.computeIfAbsent(histNick, k -> new HashSet<>()).add(subnet24);
                    activeIpScan.lastIpLineMs = now;
                }
            }
        });
    }

    private boolean tryCaptureLiveDonatorLine(String raw, long now) {
        if (raw.startsWith("- ") || raw.contains("[активен]") || raw.contains("[истек]") || raw.contains("[снят]")) {
            return false;
        }

        ParsedDonatorLine parsed = parseDonatorActionLine(raw);
        if (parsed == null) return false;

        if (isSystemOrStaffIssuer(parsed.role, parsed.issuerNick)) {
            return false;
        }

        String inlineReason = extractInlineReason(raw);
        if (!inlineReason.isEmpty()) {
            evaluateAndProcessDonatorPunishment(
                    parsed.issuerNick,
                    parsed.victimNick,
                    parsed.actionType,
                    inlineReason,
                    true
            );
        } else {
            pendingLiveDonator = new PendingDonatorPunish(
                    parsed.issuerNick,
                    parsed.victimNick,
                    parsed.actionType,
                    "",
                    now
            );
        }
        return true;
    }

    private void handleClipboardText(String text) {
        if (tryHandleCopiedPunishmentFromClipboard(text)) {
            return;
        }

        Matcher altsMatcher = ALTS_SCAN_PATTERN.matcher(text);
        if (altsMatcher.find()) {
            String targetNick = altsMatcher.group(1);
            if (!isHelper(targetNick) && !isRecentlyBanned53(targetNick)) {
                markBanned53(targetNick);
                enqueueCommand("ban " + targetNick + " 5.3 server:anarchy -s");
            }
            return;
        }

        String firstLine = text.split("\\r?\\n")[0].trim();
        Matcher chatMatcher = CHAT_MSG_PATTERN.matcher(firstLine);
        if (chatMatcher.find()) {
            String rawNick = chatMatcher.group(1);
            String msgContent = chatMatcher.group(2).trim();

            if (isHelper(rawNick.replace("~", ""))) {
                return;
            }

            if (rawNick.startsWith("~")) {
                String cleanFakeNick = rawNick.substring(1);
                pendingRealname = new PendingRealname(cleanFakeNick, msgContent, System.currentTimeMillis());
                enqueueCommand("realname " + cleanFakeNick);
            } else {
                processChatViolation(rawNick, msgContent);
            }
        }
    }

    private boolean tryHandleCopiedPunishmentFromClipboard(String text) {
        String singleLine = text.replaceAll("\\r?\\n+", " ").trim();
        ParsedDonatorLine parsed = parseDonatorActionLine(singleLine);
        if (parsed == null) return false;

        if (isSystemOrStaffIssuer(parsed.role, parsed.issuerNick)) {
            info("§7[Буфер-Дон] Игрок §e" + parsed.issuerNick + " §7является персоналом — пропуск.");
            return true;
        }

        String reason = extractInlineReason(singleLine);
        if (reason.isEmpty()) {
            Matcher reasonLineM = DONATOR_REASON_LINE_PATTERN.matcher(text);
            if (reasonLineM.find()) {
                reason = cleanReasonText(reasonLineM.group(1));
            }
        }

        if (reason.isEmpty()) {
            synchronized (recentChatLines) {
                for (int i = recentChatLines.size() - 1; i >= 0; i--) {
                    String histLine = recentChatLines.get(i);
                    if (histLine.contains(parsed.victimNick) && histLine.contains(parsed.issuerNick)) {
                        for (int j = i + 1; j <= Math.min(i + 2, recentChatLines.size() - 1); j++) {
                            Matcher nextReasonM = DONATOR_REASON_LINE_PATTERN.matcher(recentChatLines.get(j));
                            if (nextReasonM.find()) {
                                reason = cleanReasonText(nextReasonM.group(1));
                                break;
                            }
                        }
                        break;
                    }
                }
            }
        }

        evaluateAndProcessDonatorPunishment(
                parsed.issuerNick,
                parsed.victimNick,
                parsed.actionType,
                reason,
                false
        );
        return true;
    }

    private static ParsedDonatorLine parseDonatorActionLine(String line) {
        Matcher passiveM = DONATOR_PASSIVE_PATTERN.matcher(line);
        if (passiveM.find()) {
            return new ParsedDonatorLine(
                    passiveM.group(1),
                    DonatorActionType.fromRussianVerb(passiveM.group(2)),
                    passiveM.group(3),
                    passiveM.group(4)
            );
        }

        Matcher objFirstM = DONATOR_OBJECT_FIRST_PATTERN.matcher(line);
        if (objFirstM.find()) {
            return new ParsedDonatorLine(
                    objFirstM.group(1),
                    DonatorActionType.fromRussianVerb(objFirstM.group(2)),
                    objFirstM.group(3),
                    objFirstM.group(4)
            );
        }

        Matcher activeM = DONATOR_ACTIVE_PATTERN.matcher(line);
        if (activeM.find()) {
            return new ParsedDonatorLine(
                    activeM.group(4),
                    DonatorActionType.fromRussianVerb(activeM.group(3)),
                    activeM.group(1),
                    activeM.group(2)
            );
        }

        return null;
    }

    private static String extractInlineReason(String text) {
        Matcher inlineM = INLINE_REASON_PATTERN.matcher(text);
        if (inlineM.find()) {
            return cleanReasonText(inlineM.group(1));
        }
        return "";
    }

    private static String cleanReasonText(String rawReason) {
        if (rawReason == null) return "";
        String cleaned = rawReason.trim();
        if ((cleaned.startsWith("'") && cleaned.endsWith("'")) || (cleaned.startsWith("\"") && cleaned.endsWith("\""))) {
            cleaned = cleaned.substring(1, cleaned.length() - 1).trim();
        }
        cleaned = cleaned.replaceAll("\\s*\\(#[^)]+\\)\\s*$", "").trim();
        return cleaned;
    }

    private static boolean isSystemOrStaffIssuer(String role, String issuerNick) {
        if (issuerNick == null || issuerNick.isBlank()) return true;
        if (isHelperStaticOrDb(issuerNick)) return true;
        String lowerNick = issuerNick.toLowerCase(Locale.ROOT);
        if (lowerNick.equals("console") || lowerNick.equals("server") || lowerNick.equals("anticheat") || lowerNick.equals("система")) {
            return true;
        }
        if (role != null && !role.isBlank()) {
            String r = role.toLowerCase(Locale.ROOT);
            if (!r.contains("донат")) {
                return true;
            }
        }
        return false;
    }

    private static void evaluateAndProcessDonatorPunishment(
            String issuerNick,
            String victimNick,
            DonatorActionType actionType,
            String reason,
            boolean fromLiveChat
    ) {
        if (issuerNick == null || issuerNick.isBlank()) return;
        if (isHelperStaticOrDb(issuerNick)) return;

        String normalizedReason = normalizeRuleTypos(cleanReasonText(reason));
        boolean hasViolation = hasDonatorViolation(actionType, normalizedReason);

        if (!hasViolation) {
            info("§7[Авто-Дон] Причина у §e" + issuerNick + " §7корректна (§f" + normalizedReason + "§7) — наказание не требуется.");
            return;
        }

        if (isRecentlyPunishedDonator(issuerNick)) {
            return;
        }

        String banCmd = buildDonatorMirrorCommand(actionType, issuerNick);

        if (fromLiveChat) {
            markPunishedDonator(issuerNick);
            info("§6[Авто-Дон] §e" + issuerNick + " §7нарушил в чате — мгновенный ответ: §f/" + banCmd);
            enqueueCommand(banCmd);
            return;
        }

        startDonatorHistCheck(actionType, issuerNick, victimNick, banCmd);
    }

    private static String normalizeRuleTypos(String reason) {
        if (reason == null || reason.isBlank()) return "";
        return reason.replaceAll("\\b([5-9])(\\d)\\b", "$1.$2");
    }

    private static boolean hasDonatorViolation(DonatorActionType actionType, String reason) {
        if (reason.isEmpty() || reason.equalsIgnoreCase("Причина не указана") || reason.equalsIgnoreCase("Причина не указана!")) {
            return true;
        }

        if (actionType == DonatorActionType.KICK || actionType == DonatorActionType.WARN) {
            return true;
        }

        Matcher ruleM = RULE_NUMBER_EXTRACT.matcher(reason);
        if (ruleM.find()) {
            String rule = ruleM.group(1);

            if (actionType == DonatorActionType.BAN) {
                return rule.startsWith("6.") || rule.equals("5.1") || rule.equals("5.2") || rule.equals("5.3");
            }

            if (actionType == DonatorActionType.MUTE) {
                return rule.equals("6.2") || rule.equals("6.3") || rule.equals("6.4") || rule.startsWith("5.");
            }

            return false;
        }

        return !VALID_WORD_REASONS.matcher(reason).find();
    }

    private static String buildDonatorMirrorCommand(DonatorActionType actionType, String issuerNick) {
        return switch (actionType) {
            case BAN  -> "ban " + issuerNick + " 4h 5.12";
            case MUTE -> "ban " + issuerNick + " 2h 5.13";
            case KICK -> "ban " + issuerNick + " 1h 5.14";
            case WARN -> "ban " + issuerNick + " 30m 5.15";
        };
    }

    private static void startDonatorHistCheck(
            DonatorActionType actionType,
            String issuerNick,
            String victimNick,
            String banCmd
    ) {
        long now = System.currentTimeMillis();
        pendingDonatorHist = new PendingDonatorHist(actionType, issuerNick, victimNick, banCmd, now);
        info("§7[Авто-Дон] Проверяю §f/hist " + issuerNick + " §7перед выдачей наказания...");
        enqueueCommand("hist " + issuerNick);
    }

    private static void handleDonatorHistChatLine(String raw) {
        if (pendingDonatorHist == null) return;

        String lower = raw.toLowerCase(Locale.ROOT);
        String targetLower = pendingDonatorHist.issuerNick.toLowerCase(Locale.ROOT);

        if (lower.contains(targetLower)) {
            pendingDonatorHist.lastLineMs = System.currentTimeMillis();

            Matcher activeM = HIST_ACTIVE_RULE_PATTERN.matcher(raw);
            if (activeM.find()) {
                pendingDonatorHist.alreadyPunishedInfo = "[активен] " + activeM.group(1);
            }
        }
    }

    private static void tickPendingDonatorHist(long now) {
        if (pendingDonatorHist == null) return;

        if (now - pendingDonatorHist.startedMs >= 1200 && now - pendingDonatorHist.lastLineMs >= 450) {
            PendingDonatorHist finished = pendingDonatorHist;
            pendingDonatorHist = null;

            if (finished.alreadyPunishedInfo != null) {
                info("§7[Авто-Дон] В §f/hist " + finished.issuerNick + " §7уже выдано наказание (§e"
                        + finished.alreadyPunishedInfo + "§7) — повторный бан отменён.");
                return;
            }

            if (isRecentlyPunishedDonator(finished.issuerNick)) {
                return;
            }

            markPunishedDonator(finished.issuerNick);
            info("§6[Авто-Дон] §e" + finished.issuerNick + " §7чист в /hist — выдаю: §f/" + finished.banCmd);
            enqueueCommand(finished.banCmd);
        } else if (now - pendingDonatorHist.startedMs > 7000) {
            pendingDonatorHist = null;
        }
    }

    private void processChatViolation(String nick, String msg) {
        if (FAMILY_INSULT.matcher(msg).find()) {
            enqueueCommand("ban " + nick + " 2d 6.3 -s");
            return;
        }

        if (STRONG_INSULT_61.matcher(msg).find()) {
            enqueueCommand("mute " + nick + " 2h 6.1 -s");
        }
    }

    private static boolean isRecentlyBanned53(String nick) {
        String lower = nick.toLowerCase(Locale.ROOT);
        Long ts = recentlyBanned53.get(lower);
        if (ts == null) return false;
        if (System.currentTimeMillis() - ts > 600_000L) {
            recentlyBanned53.remove(lower);
            return false;
        }
        return true;
    }

    private static void markBanned53(String nick) {
        recentlyBanned53.put(nick.toLowerCase(Locale.ROOT), System.currentTimeMillis());
    }

    private static boolean isRecentlyPunishedDonator(String nick) {
        String lower = nick.toLowerCase(Locale.ROOT);
        Long ts = recentlyPunishedDonators.get(lower);
        if (ts == null) return false;
        if (System.currentTimeMillis() - ts > 15_000L) {
            recentlyPunishedDonators.remove(lower);
            return false;
        }
        return true;
    }

    private static void markPunishedDonator(String nick) {
        recentlyPunishedDonators.put(nick.toLowerCase(Locale.ROOT), System.currentTimeMillis());
    }

    private static List<String> extractRedNicks(Component message) {
        List<String> result = new ArrayList<>();

        message.visit((style, part) -> {
            TextColor color = style.getColor();
            if (color != null) {
                int rgb = color.getValue();
                int r = (rgb >> 16) & 0xFF;
                int g = (rgb >> 8) & 0xFF;
                int b = rgb & 0xFF;
                boolean isRed = (r >= 170 && g <= 95 && b <= 95);

                if (isRed) {
                    Matcher m = NICK_EXTRACT_PATTERN.matcher(part);
                    while (m.find()) {
                        String candidate = m.group(1);
                        if (!candidate.equalsIgnoreCase("Забанен")) {
                            result.add(candidate);
                        }
                    }
                }
            }
            return Optional.empty();
        }, Style.EMPTY);

        return result;
    }

    private static String extractNickFromClipboard(String cleanClip) {
        Matcher chatM = CHAT_MSG_PATTERN.matcher(cleanClip.split("\\r?\\n")[0].trim());
        if (chatM.find()) {
            return chatM.group(1).replace("~", "");
        }
        Matcher nickM = NICK_EXTRACT_PATTERN.matcher(cleanClip);
        if (nickM.find()) {
            return nickM.group(1);
        }
        return null;
    }

    private boolean isHelper(String nick) {
        return isHelperStaticOrDb(nick);
    }

    private static boolean isHelperStaticOrDb(String nick) {
        if (nick == null || nick.isBlank()) return false;
        String lower = nick.toLowerCase(Locale.ROOT);
        return HELPERS_LIST.contains(lower) || DatabaseManager.isHelperCached(lower);
    }

    static void enqueueCommand(String cmd) {
        commandQueue.add(cmd);
    }

    static void enqueueChatMessage(String message) {
        commandQueue.add("CHAT:" + message);
    }

    private static String stripColors(String input) {
        return input.replaceAll("§.", "");
    }

    static void openGuiScreen(Minecraft client, Screen screen) {
        try {
            Method target = null;
            for (Method m : Minecraft.class.getMethods()) {
                if (m.getParameterCount() == 1
                        && m.getParameterTypes()[0] == Screen.class
                        && m.getReturnType() == void.class) {
                    String name = m.getName().toLowerCase(Locale.ROOT);
                    if (name.contains("disconnect") || name.contains("clear")
                            || name.contains("level") || name.contains("world")
                            || name.contains("crash") || name.contains("save")
                            || name.contains("quit") || name.contains("stop")) {
                        continue;
                    }
                    target = m;
                    if (name.contains("screen")) {
                        break;
                    }
                }
            }
            if (target != null) {
                target.invoke(client, screen);
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    static void info(String msg) {
        Minecraft client = Minecraft.getInstance();
        Component text = Component.literal("§8[§6AutoModer§8] §7" + msg);
        try {
            if (client.gui != null) {
                Object chat = null;
                for (Method m : client.gui.getClass().getMethods()) {
                    if (m.getParameterCount() == 0 && m.getReturnType() == ChatComponent.class) {
                        chat = m.invoke(client.gui);
                        break;
                    }
                }
                if (chat == null) {
                    for (Field f : client.gui.getClass().getDeclaredFields()) {
                        if (f.getType() == ChatComponent.class) {
                            f.setAccessible(true);
                            chat = f.get(client.gui);
                            break;
                        }
                    }
                }
                if (chat != null) {
                    for (Method m : chat.getClass().getMethods()) {
                        if (m.getParameterCount() == 1
                                && m.getParameterTypes()[0] == Component.class
                                && m.getReturnType() == void.class) {
                            m.invoke(chat, text);
                            return;
                        }
                    }
                }
            }
        } catch (Exception ignored) {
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
        String moderatorNick = "astr0hunter";
    }

    static class ActiveCheatCheck {
        final String targetNick;
        final long startedAtMs;
        final long durationMs;

        ActiveCheatCheck(String targetNick, long startedAtMs, long durationMs) {
            this.targetNick = targetNick;
            this.startedAtMs = startedAtMs;
            this.durationMs = durationMs;
        }

        long getRemainingMs() {
            return Math.max(0L, (startedAtMs + durationMs) - System.currentTimeMillis());
        }
    }

    private record PendingRealname(String fakeNick, String messageText, long createdMs) {}

    private record ParsedDonatorLine(
            String victimNick,
            DonatorActionType actionType,
            String role,
            String issuerNick
    ) {}

    private static class PendingDonatorPunish {
        final String issuerNick;
        final String victimNick;
        final DonatorActionType actionType;
        String reason;
        final long createdMs;

        PendingDonatorPunish(String issuerNick, String victimNick, DonatorActionType actionType, String reason, long createdMs) {
            this.issuerNick = issuerNick;
            this.victimNick = victimNick;
            this.actionType = actionType;
            this.reason = reason;
            this.createdMs = createdMs;
        }
    }

    private static class PendingDonatorHist {
        final DonatorActionType actionType;
        final String issuerNick;
        final String victimNick;
        final String banCmd;
        final long startedMs;
        long lastLineMs;
        String alreadyPunishedInfo = null;

        PendingDonatorHist(DonatorActionType actionType, String issuerNick, String victimNick, String banCmd, long startedMs) {
            this.actionType = actionType;
            this.issuerNick = issuerNick;
            this.victimNick = victimNick;
            this.banCmd = banCmd;
            this.startedMs = startedMs;
            this.lastLineMs = startedMs;
        }
    }

    private static class PendingWwSeen {
        final String target;
        long seenSentMs = 0;

        PendingWwSeen(String target, long createdMs) {
            this.target = target;
        }
    }

    private static class ActiveAltsIpScan {
        final String targetNick;
        final long startedMs;
        long lastRedLineMs;
        long iphistSentMs = 0;
        long lastIpLineMs = 0;
        boolean iphistSent = false;
        String currentHistNick = "";
        final List<String> redNicks = new ArrayList<>();
        final Map<String, Set<String>> subnetsByNick = new HashMap<>();

        ActiveAltsIpScan(String targetNick, long startedMs) {
            this.targetNick = targetNick;
            this.startedMs = startedMs;
            this.lastRedLineMs = startedMs;
        }
    }
}
