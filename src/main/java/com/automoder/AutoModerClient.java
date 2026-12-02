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
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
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
    private static PendingDonatorPunish pendingDonatorPunish = null;

    static final Set<String> HELPERS_LIST = Set.of(
            "nezex", "rooli303", "menendess1", "astr0hunter", "vict0r",
            "kekey", "whattal1te", "kwickie", "l808", "iq_xlebywka"
    );

    // Запрещённые пункты правил в причине для каждого типа действия донатера
    private static final Set<String> FORBIDDEN_BAN_RULES = Set.of(
            "5.2", "5.3", "5.4", "5.19", "6.1", "6.4", "7.1", "7.2", "7.3"
    );

    private static final Set<String> FORBIDDEN_MUTE_RULES = Set.of(
            "5.1", "5.2", "5.3", "5.4", "5.5", "5.6", "5.7", "5.8", "5.9", "5.10",
            "5.12", "5.13", "5.14", "5.15", "5.16", "5.17", "5.18", "5.19",
            "6.2", "6.3", "6.4",
            "7.4", "7.5", "7.6", "7.7", "7.8", "7.9", "7.10",
            "8.1", "8.2",
            "9.1", "9.2", "9.3", "9.4", "9.5", "9.6", "9.7"
    );

    private static final Set<String> FORBIDDEN_KICK_RULES = Set.of(
            "5.1", "5.2", "5.3", "5.4", "5.5", "5.6", "5.7", "5.9", "5.10",
            "5.12", "5.13", "5.14", "5.15", "5.16", "5.17", "5.18", "5.19",
            "6.1", "6.2", "6.3", "6.4",
            "7.4", "7.5", "7.6", "7.7", "7.8", "7.9", "7.10",
            "8.1", "8.2",
            "9.1", "9.2", "9.3", "9.4", "9.5", "9.6", "9.7", "9.8", "9.9", "10.0"
    );

    private static final Set<String> FORBIDDEN_WARN_RULES = Set.of(
            "5.1", "5.2", "5.3", "5.4", "5.5", "5.6", "5.7", "5.9", "5.10",
            "5.12", "5.13", "5.14", "5.15", "5.16", "5.17", "5.18", "5.19",
            "6.1", "6.2", "6.3", "6.4",
            "7.1", "7.2", "7.3", "7.4", "7.5", "7.6", "7.7", "7.8", "7.9", "7.10",
            "8.1", "8.2",
            "9.1", "9.2", "9.3", "9.4", "9.5", "9.6", "9.7"
    );

    private enum DonatorActionType {
        BAN("4h", "5.12", FORBIDDEN_BAN_RULES),
        MUTE("2h", "5.13", FORBIDDEN_MUTE_RULES),
        KICK("1h", "5.14", FORBIDDEN_KICK_RULES),
        WARN("30m", "5.15", FORBIDDEN_WARN_RULES);

        final String duration;
        final String ruleCode;
        final Set<String> forbiddenRules;

        DonatorActionType(String duration, String ruleCode, Set<String> forbiddenRules) {
            this.duration = duration;
            this.ruleCode = ruleCode;
            this.forbiddenRules = forbiddenRules;
        }

        static DonatorActionType fromRussianVerb(String verb) {
            String v = verb.toLowerCase(Locale.ROOT);
            if (v.startsWith("забанен")) return BAN;
            if (v.startsWith("замучен")) return MUTE;
            if (v.startsWith("кикнут")) return KICK;
            return WARN;
        }
    }

    // 1-я строка: наказание (проверяет должность — если не модератор/хелпер/админ, действует дальше)
    private static final Pattern PUNISH_HEADER_PATTERN = Pattern.compile(
            "(?:\\[\\d{2}:\\d{2}:\\d{2}\\]\\s*)?»?\\s*[A-Za-z0-9_]{3,20}\\s+был\\s+(забанен|замучен|кикнут|предупрежд[её]н)\\s+([А-Яа-яЁёA-Za-z]+)\\s+([A-Za-z0-9_]{3,20})",
            Pattern.CASE_INSENSITIVE
    );

    // 2-я строка: причина наказания
    private static final Pattern DONATOR_REASON_PATTERN = Pattern.compile(
            "(?:\\[\\d{2}:\\d{2}:\\d{2}\\]\\s*)?»?\\s*Причина:\\s*(.+?)(?=\\s*(?:\\[\\d{2}:\\d{2}:\\d{2}\\]\\s*)?»?\\s*Время:|$)",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL
    );

    private static final Pattern RULE_NUMBER_EXTRACT = Pattern.compile("\\b(\\d{1,2}\\.\\d{1,2})\\b");

    // Разрешённые текстовые формулировки причин (если указаны словами без номера)
    private static final Pattern VALID_WORD_REASONS = Pattern.compile(
            "^(?:" +
            "(?:оск\\S*|оскорбл\\S*|флуд\\S*|спам\\S*|капс\\S*|мат\\S*|нецензур\\S*|" +
            "реклам\\S*|пиар\\S*|попрошай\\S*|чит\\S*|сторон\\S*|багоюз\\S*|дюп\\S*|" +
            "помех\\S*|неадекват\\S*|провокац\\S*|обман\\S*|грифер\\S*|тим\\S*|лив\\S*|" +
            "упом\\S*|родн\\S*|дезинф\\S*|выдач\\S*|попрошайничество)" +
            ")(?:[\\s.,!\\-()\\[\\]]+.*)?$",
            Pattern.CASE_INSENSITIVE
    );

    // 7.4: пиар ТГК, Discord-сервера
    private static final Pattern PROMO_TG_DC_74 = Pattern.compile(
            "(?:https?://)?(?:t\\.me|telegram\\.me|tg://|discord\\.gg|discord\\.com/invite|dsc\\.gg)/[A-Za-z0-9_\\-+]+|" +
            "(?:\\b(?:тгк|телеграм\\S*|телега|дс|дискорд\\S*)\\b.*?(?:подпис\\S*|заход\\S*|залет\\S*|вступай\\S*|ссылк\\S*|@\\w{4,}))|" +
            "(?:(?:подпис\\S*|заход\\S*|залет\\S*|вступай\\S*|ссылк\\S*|@\\w{4,}).*?\\b(?:тгк|телеграм\\S*|телега|дс|дискорд\\S*)\\b)",
            Pattern.CASE_INSENSITIVE
    );

    // 7.5: пиар другого Minecraft-сервера
    private static final Pattern PROMO_MC_SERVER_75 = Pattern.compile(
            "(?:\\b(?:\\d{1,3}\\.){3}\\d{1,3}(?::\\d{2,5})?\\b)|" +
            "(?:\\b(?!masedworld)[a-z0-9\\-]{3,25}\\.(?:ru|su|com|net|org|fun|me|pw|xyz|online|site|club|pro|gg|mc)(?::\\d{2,5})?\\b)|" +
            "(?:\\b(?:заходите|залетайте|айпи|ip)\\s+(?:на\\s+)?(?:мой\\s+|новый\\s+|топ\\s+)?(?:серв\\S*|анарх\\S*|гриф\\S*))",
            Pattern.CASE_INSENSITIVE
    );

    // 7.7: оскорбление проекта / сервера
    private static final Pattern SERVER_INSULT_77 = Pattern.compile(
            "(?:\\b(?:серв\\S*|сервер\\S*|проект\\S*|масед\\S*|mased\\S*|mw|мв)\\b.*?" +
            "(?:говн\\S*|хуйн\\S*|хует\\S*|помойк\\S*|параш\\S*|кал\\b|дерьм\\S*|мусор\\S*|уебищ\\S*|уёбищ\\S*|дрисн\\S*|шлак\\S*|сдох\\S*))|" +
            "(?:(?:говн\\S*|хуйн\\S*|хует\\S*|помойк\\S*|параш\\S*|дерьм\\S*|мусор\\S*|уебищ\\S*|уёбищ\\S*|дрисн\\S*|шлак\\S*).*?" +
            "\\b(?:серв\\S*|сервер\\S*|проект\\S*|масед\\S*|mased\\S*|mw|мв)\\b)",
            Pattern.CASE_INSENSITIVE
    );

    // 6.3: оскорбление / грубое упоминание родных
    private static final Pattern FAMILY_INSULT_63 = Pattern.compile(
            "(?:\\b(?:мам\\S*|мать|матер\\S*|мамаш\\S*|мамку|маму|маме|мамы|мама|матери|батя\\S*|бат[юеи]\\S*|отц\\S*|отец|пап[ауеы]\\S*|папаш\\S*|сестр\\S*|брат\\S*|родн\\S*|семь\\S*|дед\\S*|бабк\\S*|бабуш\\S*|родител\\S*|т[её]щ\\S*|отчим\\S*|мачех\\S*|сын\\S*|доч\\S*)\\b.*?" +
            "(?:еб\\S*|ёб\\S*|трах\\S*|пидор\\S*|пидр\\S*|шлюх\\S*|сук\\S*|суч\\S*|мраз\\S*|хуй\\S*|хуе\\S*|хуё\\S*|хуи\\S*|бля\\S*|сос\\S*|сдох\\S*|умер\\S*|умр\\S*|подох\\S*|конч\\S*|уеб\\S*|уёб\\S*|гандон\\S*|гондон\\S*|шмар\\S*|шалав\\S*|даун\\S*|чмо\\S*|лох\\S*|тварь\\S*|твар\\S*|в\\s*канав\\S*|под\\s*забор\\S*|без\\s*мам\\S*|сирот\\S*|детдом\\S*))|" +
            "(?:(?:еб\\S*|ёб\\S*|трах\\S*|пидор\\S*|пидр\\S*|шлюх\\S*|сук\\S*|суч\\S*|мраз\\S*|хуй\\S*|хуе\\S*|хуё\\S*|хуи\\S*|бля\\S*|сос\\S*|сдох\\S*|умер\\S*|умр\\S*|подох\\S*|конч\\S*|уеб\\S*|уёб\\S*|гандон\\S*|гондон\\S*|шмар\\S*|шалав\\S*|даун\\S*|чмо\\S*|лох\\S*|тварь\\S*|твар\\S*|в\\s*канав\\S*|под\\s*забор\\S*).*?" +
            "\\b(?:мам\\S*|мать|матер\\S*|мамаш\\S*|батя\\S*|бат[юеи]\\S*|отц\\S*|отец|пап[ауеы]\\S*|сестр\\S*|брат\\S*|родн\\S*|семь\\S*|дед\\S*|бабк\\S*|бабуш\\S*|родител\\S*|отчим\\S*|мачех\\S*)\\b)|" +
            "(?:\\b(?:mq|мкью|мкю|мать\\s*ебал|маму\\s*ебал|ебал\\s*мать|ебал\\s*маму|мать\\s*в\\s*канаве|без\\s*матери|сын\\s*шлюхи|сын\\s*шалавы|сын\\s*бляди|сын\\s*собаки|сын\\s*говна)\\b)",
            Pattern.CASE_INSENSITIVE
    );

    // 6.1: оскорбления, унижения и угрозы в чате и причинах
    private static final Pattern INSULT_HUMILIATION_THREAT_61 = Pattern.compile(
            "\\b(?:" +
            // Оскорбления
            "даун\\S*|еблан\\S*|ебанат\\S*|ебан\\S*|ебуч\\S*|пидор\\S*|пидр\\S*|пидарас\\S*|педик\\S*|" +
            "хуесос\\S*|хуисос\\S*|хуйло\\S*|хуил\\S*|хуеплет\\S*|хуеплёт\\S*|" +
            "уеб\\S*|уёб\\S*|уебок\\S*|уёбок\\S*|уебан\\S*|уебищ\\S*|уёбищ\\S*|" +
            "шлюх\\S*|шалав\\S*|шмар\\S*|бляд\\S*|блят\\S*|мраз\\S*|тварь\\S*|твар\\S*|" +
            "выбляд\\S*|выродок\\S*|гандон\\S*|гондон\\S*|чмо\\S*|чмошник\\S*|чмыр\\S*|" +
            "долбоеб\\S*|долбоёб\\S*|долбаеб\\S*|долбаёб\\S*|дебил\\S*|дегенерат\\S*|имбецил\\S*|" +
            "кретин\\S*|идиот\\S*|придурок\\S*|придур\\S*|мудак\\S*|мудил\\S*|мудозвон\\S*|" +
            "сучар\\S*|сук[аи]\\b|псина\\S*|шавка\\S*|чушк\\S*|чухан\\S*|петух\\S*|петушар\\S*|" +
            "гавноед\\S*|говноед\\S*|хуеглот\\S*|пиздобол\\S*|залуп\\S*|конч\\S*|" +
            // Унижения
            "опущен\\S*|терпил\\S*|соси\\S*|отсос\\S*|хуй\\s*соси|пошел\\s*нахуй|пошёл\\s*нахуй|иди\\s*нахуй|" +
            "нищ\\S*|нищеброд\\S*|бездар\\S*|клоун\\S*|лох\\S*|лошар\\S*|бомж\\S*|слит\\S*|попущ\\S*|" +
            "обоссан\\S*|обосран\\S*|беспомощ\\S*|жалк\\S*|позор\\S*|слабак\\S*|слаб\\S*|рак\\b|ракал\\S*|" +
            "подсос\\S*|шестерк\\S*|шестёрк\\S*|раб\\b|рабыня\\S*|собака\\s*сутулая|черт\\b|чёрт\\b|" +
            // Угрозы (расправой, доксом, сваттингом, взломом)
            "сдохни\\S*|подохни\\S*|убью\\S*|убить\\s*тебя|вырежу\\S*|зарежу\\S*|вскройся\\S*|убейся\\S*|" +
            "найду\\s*тебя|вычислю\\S*|по\\s*айпи\\s*вычислю|жди\\s*докс\\S*|задокс\\S*|доксн\\S*|" +
            "сватн\\S*|засват\\S*|жди\\s*сват\\S*|взломаю\\S*|снесу\\s*тебе|ебало\\s*разобью|разобью\\s*ебало|" +
            "зубы\\s*выбью|ноги\\s*переломаю|голову\\s*отрежу|повесься\\S*|захлебнись\\S*" +
            ")\\b",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern CHAT_MSG_PATTERN = Pattern.compile(
            "^(?:\\[\\d{2}:\\d{2}:\\d{2}\\]\\s*)?(?:\\[[^\\]]+\\]\\s*)*(?:[^\\s⇨»:\\[\\]]+\\s+){0,4}(~?[A-Za-z0-9_]{3,20})\\s*(?:⇨|»|:)\\s*(.+)$"
    );

    private static final Pattern REALNAME_PATTERN = Pattern.compile(
            "^>?\\s*~?([A-Za-z0-9_]+)\\s+является\\s+([A-Za-z0-9_]+)",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern NICK_EXTRACT_PATTERN = Pattern.compile("([A-Za-z0-9_]{3,20})");

    static String getToggleKeyName() {
        return toggleKey != null ? toggleKey.getTranslatedKeyMessage().getString() : "F8";
    }

    static String getMenuKeyName() {
        return menuKey != null ? menuKey.getTranslatedKeyMessage().getString() : "RShift";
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

                        enqueueCommand("ccheck call " + targetNick);
                        enqueueCommand("tp " + targetNick);
                        enqueueCommand("ccheck hold " + targetNick);
                        enqueueCommand("seen " + targetNick);

                        pendingWwSeen = new PendingWwSeen(targetNick, System.currentTimeMillis());
                        info("Вызов на проверку §e" + targetNick + "§7 запущен...");
                        return 1;
                    })
            );

            dispatcher.register(ClientCommands.literal("automoder")
                    .executes(ctx -> {
                        Minecraft client = Minecraft.getInstance();
                        client.execute(() -> openGuiScreen(client, new AutoModerScreen()));
                        return 1;
                    })
                    .then(ClientCommands.literal("reg")
                            .then(ClientCommands.argument("nick", StringArgumentType.word())
                                    .executes(ctx -> {
                                        String nick = StringArgumentType.getString(ctx, "nick");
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
                                        + " §7| Ожидание 2-й строки: " + (config.waitSecondLine ? "§aВКЛ (" + config.waitSecondLineSeconds + "с)" : "§cВЫКЛ"));
                                return 1;
                            }))
                    .then(ClientCommands.literal("db")
                            .then(ClientCommands.argument("key", StringArgumentType.word())
                                    .then(ClientCommands.literal("addhelper")
                                            .then(ClientCommands.argument("nick", StringArgumentType.word())
                                                    .executes(ctx -> handleDbAdmin(
                                                            StringArgumentType.getString(ctx, "key"),
                                                            "addhelper",
                                                            StringArgumentType.getString(ctx, "nick")
                                                    ))))
                                    .then(ClientCommands.literal("delhelper")
                                            .then(ClientCommands.argument("nick", StringArgumentType.word())
                                                    .executes(ctx -> handleDbAdmin(
                                                            StringArgumentType.getString(ctx, "key"),
                                                            "delhelper",
                                                            StringArgumentType.getString(ctx, "nick")
                                                    ))))
                                    .then(ClientCommands.literal("free")
                                            .then(ClientCommands.argument("nick", StringArgumentType.word())
                                                    .executes(ctx -> handleDbAdmin(
                                                            StringArgumentType.getString(ctx, "key"),
                                                            "free",
                                                            StringArgumentType.getString(ctx, "nick")
                                                    ))))
                                    .then(ClientCommands.literal("occupy")
                                            .then(ClientCommands.argument("nick", StringArgumentType.word())
                                                    .executes(ctx -> handleDbAdmin(
                                                            StringArgumentType.getString(ctx, "key"),
                                                            "occupy",
                                                            StringArgumentType.getString(ctx, "nick")
                                                    ))))
                            ))
            );
        });
    }

    private int handleDbAdmin(String key, String action, String targetNick) {
        if (!DatabaseManager.checkAdminKey(key)) {
            info("§cНеверный админ-ключ базы данных.");
            return 0;
        }
        switch (action) {
            case "addhelper" -> DatabaseManager.adminSetHelper(targetNick, true)
                    .thenAccept(ok -> Minecraft.getInstance().execute(() ->
                            info(ok ? "§aНик §e" + targetNick + " §aдобавлен в список хелперов БД." : "§cОшибка записи в БД.")));
            case "delhelper" -> DatabaseManager.adminSetHelper(targetNick, false)
                    .thenAccept(ok -> Minecraft.getInstance().execute(() ->
                            info(ok ? "§aНик §e" + targetNick + " §aудалён из списка хелперов и освобождён." : "§cОшибка записи в БД.")));
            case "free" -> DatabaseManager.adminSetOccupied(targetNick, false)
                    .thenAccept(ok -> Minecraft.getInstance().execute(() ->
                            info(ok ? "§aПривязка ника §e" + targetNick + " §aсброшена (теперь свободен)." : "§cОшибка записи в БД.")));
            case "occupy" -> DatabaseManager.adminSetOccupied(targetNick, true)
                    .thenAccept(ok -> Minecraft.getInstance().execute(() ->
                            info(ok ? "§aНик §e" + targetNick + " §aпомечен как занятый в БД." : "§cОшибка записи в БД.")));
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
                String cmd = commandQueue.poll();
                if (cmd != null && client.getConnection() != null) {
                    client.getConnection().sendCommand(cmd);
                    lastCommandSentMs = now;
                    if (pendingWwSeen != null && cmd.equalsIgnoreCase("seen " + pendingWwSeen.target)) {
                        pendingWwSeen.seenSentMs = now;
                    }
                }
            }

            if (pendingWwSeen != null && pendingWwSeen.seenSentMs > 0) {
                if (now - pendingWwSeen.seenSentMs >= 2500) {
                    String leaver = pendingWwSeen.target;
                    pendingWwSeen = null;
                    info("Игрок §e" + leaver + "§7 не найден в /seen — бан за лив с проверки.");
                    enqueueCommand("ban " + leaver + " 5.1[Лив с проверки]");
                }
            }

            // Таймер ожидания 2-й строки (причины) для 5.12 / 5.13 / 5.14 / 5.15
            if (pendingDonatorPunish != null && now >= pendingDonatorPunish.deadlineMs) {
                PendingDonatorPunish p = pendingDonatorPunish;
                pendingDonatorPunish = null;
                issueDonatorPunishment(p.donatorNick, p.actionType, "время ожидания 2-й строки истекло");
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

    private void registerChatListener() {
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            if (!DatabaseManager.isAuthorized() || !config.enabled) return;

            String raw = stripColors(message.getString()).trim();
            if (raw.isEmpty()) return;

            long now = System.currentTimeMillis();

            if (pendingWwSeen != null && pendingWwSeen.seenSentMs > 0) {
                String lower = raw.toLowerCase();
                if (lower.contains(pendingWwSeen.target.toLowerCase())) {
                    if (lower.contains("онлайн") || lower.contains("в сети")) {
                        info("Игрок §e" + pendingWwSeen.target + "§a в сети — проверка продолжается.");
                        pendingWwSeen = null;
                        return;
                    } else if (lower.contains("оффлайн") || lower.contains("не найден")) {
                        String leaver = pendingWwSeen.target;
                        pendingWwSeen = null;
                        enqueueCommand("ban " + leaver + " 5.1[Лив с проверки]");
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
        });
    }

    private void handleClipboardText(String text) {
        long now = System.currentTimeMillis();

        String normalized = text.replaceAll("\\r?\\n+", " ")
                                .replaceAll("\\s{2,}", " ")
                                .trim();

        // 1. Если активно ожидание 2-й строки и скопирована строка "Причина: ..."
        if (pendingDonatorPunish != null && now < pendingDonatorPunish.deadlineMs) {
            Matcher reasonOnlyM = DONATOR_REASON_PATTERN.matcher(normalized);
            Matcher headerCheckM = PUNISH_HEADER_PATTERN.matcher(normalized);
            if (reasonOnlyM.find() && !headerCheckM.find()) {
                PendingDonatorPunish p = pendingDonatorPunish;
                pendingDonatorPunish = null;
                String reason = reasonOnlyM.group(1).replace("»", "").trim();
                evaluateDonatorReasonAndPunish(p.donatorNick, p.actionType, reason);
                return;
            }
        }

        // 2. Копирование наказания ("забанен", "замучен", "кикнут", "предупрежден")
        Matcher headerM = PUNISH_HEADER_PATTERN.matcher(normalized);
        if (headerM.find()) {
            DonatorActionType actionType = DonatorActionType.fromRussianVerb(headerM.group(1));
            String issuerRole = headerM.group(2).toLowerCase(Locale.ROOT);
            String issuerNick = headerM.group(3).trim();

            // Если наказание выдал модератор / хелпер / админ или игрок из списка персонала — пропускаем
            if (issuerRole.startsWith("модер")
                    || issuerRole.startsWith("хелпер")
                    || issuerRole.startsWith("админ")
                    || issuerRole.startsWith("куратор")
                    || isHelper(issuerNick)) {
                return;
            }

            // Если в буфере сразу есть "Причина:" (скопированы обе строки)
            Matcher inlineReasonM = DONATOR_REASON_PATTERN.matcher(normalized);
            if (inlineReasonM.find()) {
                pendingDonatorPunish = null;
                String reason = inlineReasonM.group(1).replace("»", "").trim();
                evaluateDonatorReasonAndPunish(issuerNick, actionType, reason);
                return;
            }

            // Скопирована только 1-я строка
            if (!config.waitSecondLine) {
                pendingDonatorPunish = null;
                issueDonatorPunishment(issuerNick, actionType, "мгновенная выдача");
            } else {
                int waitSec = Math.max(1, Math.min(30, config.waitSecondLineSeconds));
                pendingDonatorPunish = new PendingDonatorPunish(issuerNick, actionType, now + waitSec * 1000L);
                info("§7Зафиксировано действие (§e" + actionType.ruleCode + "§7) от §e" + issuerNick + "§7. Ожидание 2-й строки (§e" + waitSec + "с§7)...");
            }
            return;
        }

        // 3. Обычные сообщения игроков в чате (6.1 / 6.3 / 7.4 / 7.5 / 7.7 + /realname)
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
                pendingRealname = new PendingRealname(cleanFakeNick, msgContent, now);
                enqueueCommand("realname " + cleanFakeNick);
            } else {
                processChatViolation(rawNick, msgContent);
            }
        }
    }

    /**
     * Проверка 2-й строки ("Причина: ..."):
     * 1) Нарушения правил проекта в самой причине (6.3, 7.5, 7.4, 7.7, 6.1)
     * 2) Запрещённые пункты правил для конкретного типа наказания (забанен / замучен / кикнут / предупрежден)
     * 3) Если причина не содержит разрешённого правила или формулировки — выдача 5.12–5.15
     */
    private void evaluateDonatorReasonAndPunish(String donatorNick, DonatorActionType actionType, String reason) {
        if (reason.isEmpty()) {
            issueDonatorPunishment(donatorNick, actionType, "пустая причина");
            return;
        }

        // Проверка самой причины на нарушения правил (6.3, 7.5, 7.4, 7.7, 6.1)
        if (checkAndPunishRuleViolation(donatorNick, reason, true)) {
            return;
        }

        // Извлекаем все номера правил формата X.X из причины (например: "6.1", "5.3", "10.0")
        Matcher ruleMatcher = RULE_NUMBER_EXTRACT.matcher(reason);
        boolean foundAnyRuleNumber = false;
        while (ruleMatcher.find()) {
            foundAnyRuleNumber = true;
            String ruleNum = ruleMatcher.group(1);
            if (actionType.forbiddenRules.contains(ruleNum)) {
                issueDonatorPunishment(donatorNick, actionType, "запрещённый пункт " + ruleNum + " для этого типа наказания");
                return;
            }
        }

        // Если в причине был указан номер правила и он НЕ в списке запрещённых — наказание корректно
        if (foundAnyRuleNumber) {
            info("§aПункт правила в причине «§e" + reason + "§a» допустим — бан для §e" + donatorNick + "§a не требуется.");
            return;
        }

        // Если номер не указан, проверяем допустимые текстовые формулировки ("флуд", "спам", "оск" и т.д.)
        if (VALID_WORD_REASONS.matcher(reason).matches()) {
            info("§aПричина «§e" + reason + "§a» корректна — бан для §e" + donatorNick + "§a не требуется.");
            return;
        }

        // Любая другая некорректная причина (например, "СИКСЕВЕН", "просто так") -> 5.12 / 5.13 / 5.14 / 5.15
        issueDonatorPunishment(donatorNick, actionType, "некорректная причина «" + reason + "»");
    }

    private void issueDonatorPunishment(String donatorNick, DonatorActionType actionType, String details) {
        info(actionType.ruleCode + ": §e" + donatorNick + " §7(" + details + ") → §c/ban " + donatorNick + " " + actionType.duration + " " + actionType.ruleCode);
        enqueueCommand("ban " + donatorNick + " " + actionType.duration + " " + actionType.ruleCode);
    }

    private void processChatViolation(String nick, String msg) {
        checkAndPunishRuleViolation(nick, msg, false);
    }

    /**
     * Общая проверка текста (из чата или из причины наказания) по правилам 6.3, 7.5, 7.4, 7.7, 6.1.
     */
    private boolean checkAndPunishRuleViolation(String nick, String text, boolean fromReason) {
        String sourceTag = fromReason ? " в причине" : "";

        if (FAMILY_INSULT_63.matcher(text).find()) {
            info("6.3" + sourceTag + ": §e" + nick + " §7→ §c/ban " + nick + " 2d 6.3");
            enqueueCommand("ban " + nick + " 2d 6.3");
            return true;
        }

        if (PROMO_MC_SERVER_75.matcher(text).find()) {
            info("7.5 (пиар сервера)" + sourceTag + ": §e" + nick + " §7→ §c/ban " + nick + " 7.5");
            enqueueCommand("ban " + nick + " 7.5");
            return true;
        }

        if (PROMO_TG_DC_74.matcher(text).find()) {
            info("7.4 (пиар ТГК/ДС)" + sourceTag + ": §e" + nick + " §7→ §c/ban " + nick + " 7d 7.4");
            enqueueCommand("ban " + nick + " 7d 7.4");
            return true;
        }

        if (SERVER_INSULT_77.matcher(text).find()) {
            info("7.7 (оск. сервера)" + sourceTag + ": §e" + nick + " §7→ §c/ban " + nick + " 7d 7.7");
            enqueueCommand("ban " + nick + " 7d 7.7");
            return true;
        }

        if (INSULT_HUMILIATION_THREAT_61.matcher(text).find()) {
            info("6.1 (оск./унижение/угроза)" + sourceTag + ": §e" + nick + " §7→ §c/mute " + nick + " 2h 6.1");
            enqueueCommand("mute " + nick + " 2h 6.1");
            return true;
        }

        return false;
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
        return HELPERS_LIST.contains(nick.toLowerCase());
    }

    static void enqueueCommand(String cmd) {
        commandQueue.add(cmd);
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
                    String name = m.getName().toLowerCase();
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
                if (config.waitSecondLineSeconds < 1 || config.waitSecondLineSeconds > 30) {
                    config.waitSecondLineSeconds = 3;
                }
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
        boolean waitSecondLine = true;
        int waitSecondLineSeconds = 3;
    }

    private record PendingRealname(String fakeNick, String messageText, long createdMs) {}

    private record PendingDonatorPunish(String donatorNick, DonatorActionType actionType, long deadlineMs) {}

    private static class PendingWwSeen {
        final String target;
        long seenSentMs = 0;

        PendingWwSeen(String target, long createdMs) {
            this.target = target;
        }
    }
}
