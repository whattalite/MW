package com.automoder;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.ChatScreen;
import net.minecraft.client.network.PlayerListEntry;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.ClickEvent;
import net.minecraft.text.MutableText;
import net.minecraft.text.Style;
import net.minecraft.text.Text;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class AutoModerClient implements ClientModInitializer {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path CONFIG_PATH = FabricLoader.getInstance().getConfigDir().resolve("automoder.json");
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss");

    static ModConfig config = new ModConfig();
    static KeyBinding toggleKey;
    static KeyBinding menuKey;

    private static String lastClipboard = "";
    private static boolean clipboardInitialized = false;

    private static final Queue<QueuedAction> actionQueue = new ArrayDeque<>();
    private static long nextActionAllowedMs = 0;

    private static PendingRealname pendingRealname = null;
    private static PendingDonatorPunish pendingDonatorPunish = null;
    private static PendingHist98 pendingHist98 = null;

    static ActiveCheckSession activeCheck = null;
    private static String screenAlertBanner = null;
    private static long screenAlertUntilMs = 0;

    static final List<ActionLogEntry> actionLogs = new ArrayList<>();
    static final List<ChatViolationEntry> chatViolationLogs = new ArrayList<>();

    private record TimedText(String normalizedText, long timestampMs) {}
    private record Promo98Record(String normalizedText, long timestampMs, boolean wasViolation) {}

    private static final Map<String, Deque<TimedText>> recentChatMessages = new HashMap<>();
    private static final Map<String, Long> triggered71WindowMs = new HashMap<>();
    private static final Map<String, Promo98Record> lastWarpClanPromo98 = new HashMap<>();

    private static final Set<String> SYSTEM_ANNOUNCERS = Set.of(
            "автошахта", "шахта", "сервер", "система", "объявление", "информация"
    );

    private static String lastScannedAltsTarget = "";
    private static final List<String> lastScannedBannedNicks = new ArrayList<>();
    private static long lastScannedAltsMs = 0;
    private static boolean altsBatchEvaluated = false;
    private static Auto53Pipeline active53Pipeline = null;
    private static final Map<String, Long> recentlyBanned53 = new HashMap<>();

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
        BAN("4h", "5.12", "unban", FORBIDDEN_BAN_RULES),
        MUTE("2h", "5.13", "unmute", FORBIDDEN_MUTE_RULES),
        KICK("1h", "5.14", null, FORBIDDEN_KICK_RULES),
        WARN("30m", "5.15", "unwarn", FORBIDDEN_WARN_RULES);

        final String duration;
        final String ruleCode;
        final String revokeCmd;
        final Set<String> forbiddenRules;

        DonatorActionType(String duration, String ruleCode, String revokeCmd, Set<String> forbiddenRules) {
            this.duration = duration;
            this.ruleCode = ruleCode;
            this.revokeCmd = revokeCmd;
            this.forbiddenRules = forbiddenRules;
        }

        static DonatorActionType fromRussianVerb(String verb) {
            String v = verb.toLowerCase(Locale.ROOT);
            if (v.startsWith("забанен") || v.startsWith("забанил")) return BAN;
            if (v.startsWith("замучен") || v.startsWith("замутил")) return MUTE;
            if (v.startsWith("кикнут") || v.startsWith("кикнул")) return KICK;
            return WARN;
        }
    }

    private enum Pipeline53Stage {
        TARGET_IPHIST,
        BANNED_IPHIST,
        BANNED_HIST
    }

    private static class Auto53Pipeline {
        final String targetNick;
        final List<String> allBannedCandidates;

        final List<String> targetIps = new ArrayList<>();
        final Map<String, List<String>> ipToMatchedBanned = new LinkedHashMap<>();
        final Set<String> rejectedFor53Hist = new HashSet<>();

        String selectedCommonIp = null;
        final List<String> histCheckQueue = new ArrayList<>();
        final Set<String> confirmed53Accounts = new HashSet<>();

        Pipeline53Stage stage = Pipeline53Stage.TARGET_IPHIST;
        int candidateIndex = 0;
        int histIndex = 0;
        boolean receivedDataForCurrent = false;
        long stepDeadlineMs = 0;

        Auto53Pipeline(String targetNick, List<String> allBanned) {
            this.targetNick = targetNick;
            this.allBannedCandidates = List.copyOf(allBanned);
        }

        String currentNick() {
            return switch (stage) {
                case TARGET_IPHIST -> targetNick;
                case BANNED_IPHIST -> candidateIndex < allBannedCandidates.size() ? allBannedCandidates.get(candidateIndex) : null;
                case BANNED_HIST -> histIndex < histCheckQueue.size() ? histCheckQueue.get(histIndex) : null;
            };
        }
    }

    static class ActiveCheckSession {
        final String targetNick;
        final long startedMs;
        final long deadlineMs;
        boolean playerOffline = false;
        long offlineDetectedMs = 0;
        long nextSeenCheckMs = 0;
        boolean twoMinPromptTriggered = false;

        ActiveCheckSession(String targetNick, long now) {
            this.targetNick = targetNick;
            this.startedMs = now;
            this.deadlineMs = now + 300_000L;
        }
    }

    record ActionLogEntry(String time, String nick, String rule, String command) {}

    record ChatViolationEntry(String time, String nick, String rule, String snippet, String suggestedCmd) {}

    private static final String NICK_CHARS = "A-Za-zА-Яа-яЁё0-9_";

    private static final Pattern ALTS_SCAN_PATTERN = Pattern.compile(
            "Сканируем\\s+игрока\\s+([" + NICK_CHARS + "]{3,20})",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern IPHIST_HEADER_PATTERN = Pattern.compile(
            "История\\s+входов\\s+для\\s+игрока\\s+([" + NICK_CHARS + "]{3,20})",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern IPHIST_ENTRY_PATTERN = Pattern.compile(
            "(?<![A-Za-zА-Яа-яЁё0-9_])([" + NICK_CHARS + "]{3,20})[:\\s]+((?:\\d{1,3}\\.){3}\\d{1,3})\\b",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern RULE_53_PATTERN = Pattern.compile("(?<![\\d.])5\\.3(?![\\d.])");
    private static final Pattern RULE_98_PATTERN = Pattern.compile("(?<![\\d.])9\\.8(?![\\d.])");
    private static final Pattern COMPACT_CHAT_SPAM_COUNT = Pattern.compile("\\(x([2-9]|\\d{2,})\\)\\s*$");

    private static final Pattern SEEN_MINUTES_PATTERN = Pattern.compile(
            "(?:(\\d+)\\s*(?:ч|час\\S*|h)\\s*)?(\\d+)\\s*(?:мин\\S*|m)\\b",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern SERVER_PORT_PATTERN = Pattern.compile(
            "(?:Сервер:\\s*|server:\\s*|\\b)(surv-\\d+)\\b",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern PUNISH_HEADER_PATTERN = Pattern.compile(
            "(?:\\[\\d{2}:\\d{2}:\\d{2}\\]\\s*)?»?\\s*([" + NICK_CHARS + "]{3,20})\\s+(?:был\\s+)?(забанен|замучен|кикнут|предупрежд[её]н)\\s+([А-Яа-яЁёA-Za-z]+)\\s+([" + NICK_CHARS + "]{3,20})",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern LIST_PASSIVE_PATTERN = Pattern.compile(
            "(?:\\[\\d{2}:\\d{2}:\\d{2}\\]\\s*)?(?:#\\d+\\s*)?(?:Игрок\\s+)?([" + NICK_CHARS + "]{3,20})\\s+(?:был\\s+)?(забанен|замучен|кикнут|предупрежд[её]н)\\s+(?:([А-Яа-яЁёA-Za-z]+)\\s+)?([" + NICK_CHARS + "]{3,20})",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern LIST_ACTIVE_PATTERN = Pattern.compile(
            "(?:\\[\\d{2}:\\d{2}:\\d{2}\\]\\s*)?(?:#\\d+\\s*)?(?:\\[[^\\]]+\\]\\s*)?(?:([А-Яа-яЁёA-Za-z]+)\\s+)?([" + NICK_CHARS + "]{3,20})\\s+(забанил|замутил|кикнул|предупредил)\\s+(?:игрока\\s+)?([" + NICK_CHARS + "]{3,20})",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern DONATOR_REASON_PATTERN = Pattern.compile(
            "(?:\\[\\d{2}:\\d{2}:\\d{2}\\]\\s*)?»?\\s*Причина:\\s*(.+?)(?=\\s*(?:\\[\\d{2}:\\d{2}:\\d{2}\\]\\s*)?»?\\s*(?:Время|Дата|Истекает|Сервер):|\\)|\\]|$)",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL
    );

    private static final Pattern RULE_NUMBER_EXTRACT = Pattern.compile("\\b(\\d{1,2}\\.\\d{1,2})\\b");

    private static final Pattern VALID_WORD_REASONS = Pattern.compile(
            "^(?:" +
            "(?:оск\\S*|оскорбл\\S*|флуд\\S*|спам\\S*|капс\\S*|мат\\S*|нецензур\\S*|" +
            "реклам\\S*|пиар\\S*|попрошай\\S*|чит\\S*|сторон\\S*|багоюз\\S*|дюп\\S*|" +
            "помех\\S*|неадекват\\S*|провокац\\S*|обман\\S*|грифер\\S*|тим\\S*|лив\\S*|" +
            "упом\\S*|родн\\S*|дезинф\\S*|выдач\\S*|попрошайничество)" +
            ")(?:[\\s.,!\\-()\\[\\]]+.*)?$",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern CHEAT_CONFESSION_51 = Pattern.compile(
            "(?:\\b(?:я|у\\s*меня)\\s+(?:с\\s+)?(?:читами|софтом|чит|софт|киллаур\\S*|акб|флай\\S*|иксрей\\S*|xray|целест\\S*|нурсултан\\S*|акриен\\S*|дельта\\S*|экспенсив\\S*|expensive|impact|wurst|baritone|баритон\\S*)\\b)|" +
            "(?:\\b(?:юзаю|использую|включил|скачал|играю\\s+с)\\s+(?:читы|чит|софт|киллаур\\S*|акб|иксрей\\S*|xray|флай\\S*)\\b)",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern STAFF_INSULT_62 = Pattern.compile(
            "(?:\\b(?:модер\\S*|хелпер\\S*|админ\\S*|куратор\\S*|персонал\\S*|стафф\\S*)\\b.*?" +
            "(?:даун\\S*|еблан\\S*|пидор\\S*|пидр\\S*|шлюх\\S*|сук\\S*|мраз\\S*|хуй\\S*|хуе\\S*|бля\\S*|конч\\S*|уеб\\S*|уёб\\S*|гандон\\S*|гондон\\S*|чмо\\S*|лох\\S*|тварь\\S*|дебил\\S*|идиот\\S*|мудак\\S*|клоун\\S*|бездар\\S*|сос\\S*|туп\\S*))|" +
            "(?:(?:даун\\S*|еблан\\S*|пидор\\S*|пидр\\S*|шлюх\\S*|сук\\S*|мраз\\S*|хуй\\S*|хуе\\S*|бля\\S*|конч\\S*|уеб\\S*|уёб\\S*|гандон\\S*|гондон\\S*|чмо\\S*|лох\\S*|тварь\\S*|дебил\\S*|идиот\\S*|мудак\\S*|клоун\\S*|бездар\\S*|сос\\S*|туп\\S*).*?" +
            "\\b(?:модер\\S*|хелпер\\S*|админ\\S*|куратор\\S*|персонал\\S*|стафф\\S*)\\b)",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern BEGGING_73 = Pattern.compile(
            "(?:\\b(?:дайте|скиньте|подарите|выдайте|купите|киньте|проспонсируйте)\\s+(?:пж\\s+|пожалуйста\\s+)?(?:донат\\S*|привилег\\S*|кейс\\S*|рубл\\S*|монет\\S*|денег|деньги|баланс\\S*|балик\\S*|ресов|ресурс\\S*|шмот\\S*|брон\\S*|меч\\S*|тотем\\S*|шар\\S*|элитр\\S*))|" +
            "(?:\\bкто\\s+(?:даст|скинет|подарит|купит)\\s+(?:донат\\S*|кейс\\S*|монет\\S*|денег|деньги|балик\\S*|ресов|шмот\\S*))",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern WARP_CLAN_PROMO_98 = Pattern.compile(
            "(?:/warp\\s+[A-Za-z0-9_\\-]+)|(?:/c\\s+join\\s+[A-Za-z0-9_\\-]+)|" +
            "(?:\\b(?:все|заходите|залетайте|тп)\\s+(?:на\\s+)?(?:мой\\s+|топ\\s+)?варп\\b)",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern PROMO_TG_DC_74 = Pattern.compile(
            "(?:https?://)?(?:t\\.me|telegram\\.me|tg://|discord\\.gg|discord\\.com/invite|dsc\\.gg)/[A-Za-z0-9_\\-+]+|" +
            "(?:\\b(?:тгк|телеграм\\S*|телега|дс|дискорд\\S*)\\b.*?(?:подпис\\S*|заход\\S*|залет\\S*|вступай\\S*|ссылк\\S*|@\\w{4,}))|" +
            "(?:(?:подпис\\S*|заход\\S*|залет\\S*|вступай\\S*|ссылк\\S*|@\\w{4,}).*?\\b(?:тгк|телеграм\\S*|телега|дс|дискорд\\S*)\\b)",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern PROMO_MC_SERVER_75 = Pattern.compile(
            "(?:\\b(?:\\d{1,3}\\.){3}\\d{1,3}(?::\\d{2,5})?\\b)|" +
            "(?:\\b(?!masedworld)[a-z0-9\\-]{3,25}\\.(?:ru|su|com|net|org|fun|me|pw|xyz|online|site|club|pro|gg|mc)(?::\\d{2,5})?\\b)|" +
            "(?:\\b(?:заходите|залетайте|айпи|ip)\\s+(?:на\\s+)?(?:мой\\s+|новый\\s+|топ\\s+)?(?:серв\\S*|анарх\\S*|гриф\\S*))",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern SERVER_INSULT_77 = Pattern.compile(
            "(?:\\b(?:серв\\S*|сервер\\S*|проект\\S*|масед\\S*|mased\\S*|mw|мв)\\b.*?" +
            "(?:говн\\S*|хуйн\\S*|хует\\S*|помойк\\S*|параш\\S*|кал\\b|дерьм\\S*|мусор\\S*|уебищ\\S*|уёбищ\\S*|дрисн\\S*|шлак\\S*|сдох\\S*))|" +
            "(?:(?:говн\\S*|хуйн\\S*|хует\\S*|помойк\\S*|параш\\S*|дерьм\\S*|мусор\\S*|уебищ\\S*|уёбищ\\S*|дрисн\\S*|шлак\\S*).*?" +
            "\\b(?:серв\\S*|сервер\\S*|проект\\S*|масед\\S*|mased\\S*|mw|мв)\\b)",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern FAMILY_INSULT_63 = Pattern.compile(
            "(?:\\b(?:мам\\S*|мать|матер\\S*|мамаш\\S*|мамку|маму|маме|мамы|мама|матери|батя\\S*|бат[юеи]\\S*|отц\\S*|отец|пап[ауеы]\\S*|папаш\\S*|сестр\\S*|брат\\S*|родн\\S*|семь\\S*|дед\\S*|бабк\\S*|бабуш\\S*|родител\\S*|т[её]щ\\S*|отчим\\S*|мачех\\S*|сын\\S*|доч\\S*)\\b.*?" +
            "(?:еб\\S*|ёб\\S*|трах\\S*|пидор\\S*|пидр\\S*|шлюх\\S*|сук\\S*|суч\\S*|мраз\\S*|хуй\\S*|хуе\\S*|хуё\\S*|хуи\\S*|бля\\S*|сос\\S*|сдох\\S*|умер\\S*|умр\\S*|подох\\S*|конч\\S*|уеб\\S*|уёб\\S*|гандон\\S*|гондон\\S*|шмар\\S*|шалав\\S*|даун\\S*|чмо\\S*|лох\\S*|тварь\\S*|твар\\S*|в\\s*канав\\S*|под\\s*забор\\S*|без\\s*мам\\S*|сирот\\S*|детдом\\S*))|" +
            "(?:(?:еб\\S*|ёб\\S*|трах\\S*|пидор\\S*|пидр\\S*|шлюх\\S*|сук\\S*|суч\\S*|мраз\\S*|хуй\\S*|хуе\\S*|хуё\\S*|хуи\\S*|бля\\S*|сос\\S*|сдох\\S*|умер\\S*|умр\\S*|подох\\S*|конч\\S*|уеб\\S*|уёб\\S*|гандон\\S*|гондон\\S*|шмар\\S*|шалав\\S*|даун\\S*|чмо\\S*|лох\\S*|тварь\\S*|твар\\S*|в\\s*канав\\S*|под\\s*забор\\S*).*?" +
            "\\b(?:мам\\S*|мать|матер\\S*|мамаш\\S*|батя\\S*|бат[юеи]\\S*|отц\\S*|отец|пап[ауеы]\\S*|сестр\\S*|брат\\S*|родн\\S*|семь\\S*|дед\\S*|бабк\\S*|бабуш\\S*|родител\\S*|отчим\\S*|мачех\\S*)\\b)|" +
            "(?:\\b(?:mq|мкью|мкю|мать\\s*ебал|маму\\s*ебал|ебал\\s*мать|ебал\\s*маму|мать\\s*в\\s*канаве|без\\s*матери|сын\\s*шлюхи|сын\\s*шалавы|сын\\s*бляди|сын\\s*собаки|сын\\s*говна)\\b)",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern INSULT_HUMILIATION_THREAT_61 = Pattern.compile(
            "\\b(?:" +
            "даун\\S*|еблан\\S*|ебанат\\S*|ебан\\S*|ебуч\\S*|пидор\\S*|пидр\\S*|пидарас\\S*|педик\\S*|" +
            "хуесос\\S*|хуисос\\S*|хуйло\\S*|хуил\\S*|хуеплет\\S*|хуеплёт\\S*|" +
            "уеб\\S*|уёб\\S*|уебок\\S*|уёбок\\S*|уебан\\S*|уебищ\\S*|уёбищ\\S*|" +
            "шлюх\\S*|шалав\\S*|шмар\\S*|бляд\\S*|блят\\S*|мраз\\S*|тварь\\S*|твар\\S*|" +
            "выбляд\\S*|выродок\\S*|гандон\\S*|гондон\\S*|чмо\\S*|чмошник\\S*|чмыр\\S*|" +
            "долбоеб\\S*|долбоёб\\S*|долбаеб\\S*|долбаёб\\S*|дебил\\S*|дегенерат\\S*|имбецил\\S*|" +
            "кретин\\S*|идиот\\S*|придурок\\S*|придур\\S*|мудак\\S*|мудил\\S*|мудозвон\\S*|" +
            "сучар\\S*|сук[аи]\\b|псина\\S*|шавка\\S*|чушк\\S*|чухан\\S*|петух\\S*|петушар\\S*|" +
            "гавноед\\S*|говноед\\S*|хуеглот\\S*|пиздобол\\S*|залуп\\S*|конч\\S*|" +
            "опущен\\S*|терпил\\S*|соси\\S*|отсос\\S*|хуй\\s*соси|пошел\\s*нахуй|пошёл\\s*нахуй|иди\\s*нахуй|" +
            "нищ\\S*|нищеброд\\S*|бездар\\S*|клоун\\S*|лох\\S*|лошар\\S*|бомж\\S*|слит\\S*|попущ\\S*|" +
            "обоссан\\S*|обосран\\S*|беспомощ\\S*|жалк\\S*|позор\\S*|слабак\\S*|слаб\\S*|рак\\b|ракал\\S*|" +
            "подсос\\S*|шестерк\\S*|шестёрк\\S*|раб\\b|рабыня\\S*|собака\\s*сутулая|черт\\b|чёрт\\b|" +
            "сдохни\\S*|подохни\\S*|убью\\S*|убить\\s*тебя|вырежу\\S*|зарежу\\S*|вскройся\\S*|убейся\\S*|" +
            "найду\\s*тебя|вычислю\\S*|по\\s*айпи\\s*вычислю|жди\\s*докс\\S*|задокс\\S*|доксн\\S*|" +
            "сватн\\S*|засват\\S*|жди\\s*сват\\S*|взломаю\\S*|снесу\\s*тебе|ебало\\s*разобью|разобью\\s*ебало|" +
            "зубы\\s*выбью|ноги\\s*переломаю|голову\\s*отрежу|повесься\\S*|захлебнись\\S*" +
            ")\\b",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern CHAT_MSG_PATTERN = Pattern.compile(
            "^(?:\\[\\d{2}:\\d{2}:\\d{2}\\]\\s*)?(?:\\[[^\\]]+\\]\\s*)*(?:[^\\s⇨»:\\[\\]]+\\s+){0,4}(~?[" + NICK_CHARS + "]{3,20})(?:\\s+#[^\\s⇨»:\\[\\]]+)?\\s*(?:⇨|»|:)\\s*(.+)$"
    );

    private static final Pattern REALNAME_PATTERN = Pattern.compile(
            "^>?\\s*~?([" + NICK_CHARS + "]+)\\s+является\\s+([" + NICK_CHARS + "]+)",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern NICK_EXTRACT_PATTERN = Pattern.compile("([" + NICK_CHARS + "]{3,20})");

    static String getToggleKeyName() {
        return toggleKey != null ? toggleKey.getBoundKeyLocalizedText().getString() : "F8";
    }

    static String getMenuKeyName() {
        return menuKey != null ? menuKey.getBoundKeyLocalizedText().getString() : "RShift";
    }

    static String getDiscordNick() {
        if (config.discordNick == null || config.discordNick.isBlank()) {
            return "yostaaa";
        }
        return config.discordNick.trim();
    }

    @Override
    public void onInitializeClient() {
        loadConfig();
        DatabaseManager.verifySavedNickAsync();

        toggleKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.automoder.toggle",
                InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_F8,
                KeyBinding.Category.MISC
        ));

        menuKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.automoder.menu",
                InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_RIGHT_SHIFT,
                KeyBinding.Category.MISC
        ));

        registerCommands();
        registerChatListener();
        registerTickListener();
        registerHudRenderer();
    }

    private void registerCommands() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
            dispatcher.register(ClientCommandManager.literal("ww")
                    .executes(ctx -> executeWwCheck(null))
                    .then(ClientCommandManager.literal("stop")
                            .executes(ctx -> {
                                if (activeCheck != null) {
                                    info("Таймер проверки для §e" + activeCheck.targetNick + " §7остановлен.");
                                    activeCheck = null;
                                } else {
                                    info("Активной проверки сейчас нет.");
                                }
                                return 1;
                            }))
                    .then(ClientCommandManager.argument("nick", StringArgumentType.word())
                            .executes(ctx -> executeWwCheck(StringArgumentType.getString(ctx, "nick"))))
            );

            dispatcher.register(ClientCommandManager.literal("qq")
                    .executes(ctx -> {
                        if (!DatabaseManager.isAuthorized()) {
                            info("§cДоступ запрещён: §e" + DatabaseManager.getDetailedStatus());
                            return 0;
                        }
                        if (chatViolationLogs.isEmpty()) {
                            info("Журнал нарушений чата пуст.");
                            return 1;
                        }
                        info("§6Последние нарушения в чате (" + chatViolationLogs.size() + ") §8[клик по строке вставит команду]§7:");
                        int start = Math.max(0, chatViolationLogs.size() - 12);
                        for (int i = start; i < chatViolationLogs.size(); i++) {
                            ChatViolationEntry e = chatViolationLogs.get(i);
                            MutableText line = Text.literal("§8[" + e.time() + "] §c[" + e.rule() + "] §e" + e.nick() + "§7: §f" + e.snippet() + " §a[/" + e.suggestedCmd() + "]");
                            line = withSuggestCommand(line, "/" + e.suggestedCmd());
                            MinecraftClient.getInstance().player.sendMessage(line, false);
                        }
                        return 1;
                    })
                    .then(ClientCommandManager.literal("clear")
                            .executes(ctx -> {
                                chatViolationLogs.clear();
                                info("§aЖурнал нарушений чата очищен.");
                                return 1;
                            }))
            );

            dispatcher.register(ClientCommandManager.literal("automoder")
                    .executes(ctx -> {
                        MinecraftClient client = MinecraftClient.getInstance();
                        client.send(() -> client.setScreen(new AutoModerScreen()));
                        return 1;
                    })
                    .then(ClientCommandManager.literal("reg")
                            .then(ClientCommandManager.argument("nick", StringArgumentType.word())
                                    .executes(ctx -> {
                                        String nick = StringArgumentType.getString(ctx, "nick");
                                        info("Проверка и привязка ника §e" + nick + "§7 в базе данных...");
                                        DatabaseManager.registerNickAsync(nick).thenAccept(st -> {
                                            MinecraftClient.getInstance().execute(() -> {
                                                if (st == DatabaseManager.AuthState.AUTHORIZED) {
                                                    info("§aУспешно! Ник §e" + nick + " §aзакреплён за этим ПК. Мод активен.");
                                                } else {
                                                    info("§cОшибка регистрации: §e" + DatabaseManager.getDetailedStatus());
                                                }
                                            });
                                        });
                                        return 1;
                                    })))
                    .then(ClientCommandManager.literal("ds")
                            .then(ClientCommandManager.argument("discord", StringArgumentType.greedyString())
                                    .executes(ctx -> {
                                        String ds = StringArgumentType.getString(ctx, "discord").trim();
                                        if (ds.isEmpty()) return 0;
                                        config.discordNick = ds;
                                        saveConfig();
                                        info("§aДискорд для /ww обновлён: §b" + ds);
                                        return 1;
                                    })))
                    .then(ClientCommandManager.literal("toggle")
                            .executes(ctx -> {
                                if (!DatabaseManager.isAuthorized()) {
                                    info("§cМод заблокирован: §e" + DatabaseManager.getDetailedStatus());
                                    return 0;
                                }
                                config.enabled = !config.enabled;
                                saveConfig();
                                info("Статус мода: " + (config.enabled ? "§aВКЛ" : "§cВЫКЛ"));
                                return 1;
                            }))
                    .then(ClientCommandManager.literal("status")
                            .executes(ctx -> {
                                info("Доступ: §e" + DatabaseManager.getDetailedStatus()
                                        + " §7| Работа: " + (config.enabled ? "§aВКЛ" : "§cВЫКЛ")
                                        + " §7| Авто-5.3: " + (config.autoCheck53 ? "§aВКЛ" : "§cВЫКЛ")
                                        + " §7| ДС: §b" + getDiscordNick());
                                return 1;
                            }))
                    .then(ClientCommandManager.literal("db")
                            .then(ClientCommandManager.argument("key", StringArgumentType.word())
                                    .then(ClientCommandManager.literal("addhelper")
                                            .then(ClientCommandManager.argument("nick", StringArgumentType.word())
                                                    .executes(ctx -> handleDbAdmin(
                                                            StringArgumentType.getString(ctx, "key"),
                                                            "addhelper",
                                                            StringArgumentType.getString(ctx, "nick")
                                                    ))))
                                    .then(ClientCommandManager.literal("delhelper")
                                            .then(ClientCommandManager.argument("nick", StringArgumentType.word())
                                                    .executes(ctx -> handleDbAdmin(
                                                            StringArgumentType.getString(ctx, "key"),
                                                            "delhelper",
                                                            StringArgumentType.getString(ctx, "nick")
                                                    ))))
                                    .then(ClientCommandManager.literal("free")
                                            .then(ClientCommandManager.argument("nick", StringArgumentType.word())
                                                    .executes(ctx -> handleDbAdmin(
                                                            StringArgumentType.getString(ctx, "key"),
                                                            "free",
                                                            StringArgumentType.getString(ctx, "nick")
                                                    ))))
                                    .then(ClientCommandManager.literal("occupy")
                                            .then(ClientCommandManager.argument("nick", StringArgumentType.word())
                                                    .executes(ctx -> handleDbAdmin(
                                                            StringArgumentType.getString(ctx, "key"),
                                                            "occupy",
                                                            StringArgumentType.getString(ctx, "nick")
                                                    ))))
                            ))
            );
        });
    }

    private int executeWwCheck(String explicitNick) {
        if (!DatabaseManager.isAuthorized()) {
            info("§cДоступ запрещён: §e" + DatabaseManager.getDetailedStatus() + "§7. Зарегистрируйтесь через §e/automoder reg <ник>");
            return 0;
        }

        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null || client.getNetworkHandler() == null) return 0;

        String targetNick = explicitNick;
        if (targetNick == null || targetNick.isBlank()) {
            String rawClip = client.keyboard.getClipboard();
            if (rawClip == null) rawClip = "";
            String cleanClip = stripColors(rawClip).trim();
            targetNick = extractNickFromClipboard(cleanClip);
        }

        if (targetNick == null || targetNick.isBlank()) {
            info("§cВ буфере обмена не найден ник игрока для /ww.");
            return 0;
        }

        String ds = getDiscordNick();
        enqueueCommandWithDelay("tpohere " + targetNick, 650);
        enqueueCommandWithDelay("freezetroll " + targetNick, 650);
        enqueueCommandWithDelay("effect clear " + targetNick, 900);
        enqueueChatMessage(
                targetNick + " Приветствую, необходимо добавиться в дискорд для проведения проверки на запрещённые модификаторы, юз: " + ds + " | У вас есть 5 минут чтобы оставить заявку | В Случае ОТКАЗА/ИГНОРИРОВАНИЯ просьбы пройти на проверку = моментальная блокировка"
        );

        activeCheck = new ActiveCheckSession(targetNick, System.currentTimeMillis());
        recordActionLog(targetNick, "/ww", "/tpohere + /freezetroll + /effect clear");
        info("Вызов на проверку §e" + targetNick + "§7 отправлен (таймер 5:00 запущен, ДС: §b" + ds + "§7).");
        return 1;
    }

    private int handleDbAdmin(String key, String action, String targetNick) {
        if (!DatabaseManager.checkAdminKey(key)) {
            info("§cНеверный админ-ключ базы данных.");
            return 0;
        }
        switch (action) {
            case "addhelper" -> DatabaseManager.adminSetHelper(targetNick, true)
                    .thenAccept(ok -> MinecraftClient.getInstance().execute(() ->
                            info(ok ? "§aНик §e" + targetNick + " §aдобавлен в список хелперов БД." : "§cОшибка записи в БД.")));
            case "delhelper" -> DatabaseManager.adminSetHelper(targetNick, false)
                    .thenAccept(ok -> MinecraftClient.getInstance().execute(() ->
                            info(ok ? "§aНик §e" + targetNick + " §aудалён из списка хелперов и освобождён." : "§cОшибка записи в БД.")));
            case "free" -> DatabaseManager.adminSetOccupied(targetNick, false)
                    .thenAccept(ok -> MinecraftClient.getInstance().execute(() ->
                            info(ok ? "§aПривязка ника §e" + targetNick + " §aсброшена (теперь свободен)." : "§cОшибка записи в БД.")));
            case "occupy" -> DatabaseManager.adminSetOccupied(targetNick, true)
                    .thenAccept(ok -> MinecraftClient.getInstance().execute(() ->
                            info(ok ? "§aНик §e" + targetNick + " §aпомечен как занятый в БД." : "§cОшибка записи в БД.")));
        }
        return 1;
    }

    private void registerTickListener() {
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (client.player == null) return;

            while (menuKey.wasPressed()) {
                client.setScreen(new AutoModerScreen());
            }

            while (toggleKey.wasPressed()) {
                if (!DatabaseManager.isAuthorized()) {
                    info("§cМод не активирован: §e" + DatabaseManager.getDetailedStatus());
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

            if (!actionQueue.isEmpty() && now >= nextActionAllowedMs) {
                QueuedAction action = actionQueue.poll();
                if (action != null && client.getNetworkHandler() != null) {
                    if (action.isCommand) {
                        client.getNetworkHandler().sendChatCommand(action.payload);
                    } else {
                        client.getNetworkHandler().sendChatMessage(action.payload);
                    }
                    nextActionAllowedMs = now + action.delayAfterMs;
                }
            }

            tickActiveCheck(client, now);
            checkCompactChatHudSpam(client, now);

            if (pendingHist98 != null && now >= pendingHist98.deadlineMs) {
                PendingHist98 p = pendingHist98;
                pendingHist98 = null;
                String muteCmd = "mute " + p.nick + " 30m 9.8" + (p.targetPort != null ? " server:" + p.targetPort : "");
                info("9.8 (первичное нарушение): §e" + p.nick + " §7→ §c/" + muteCmd);
                recordActionLog(p.nick, "9.8", "/" + muteCmd);
                enqueueCommand(muteCmd);
            }

            if (pendingDonatorPunish != null && now >= pendingDonatorPunish.deadlineMs) {
                PendingDonatorPunish p = pendingDonatorPunish;
                pendingDonatorPunish = null;
                issueDonatorPunishment(p.donatorNick, p.victimNick, p.actionType, "время ожидания 2-й строки истекло", p.targetPort);
            }

            if (config.enabled && config.autoCheck53
                    && !altsBatchEvaluated
                    && !lastScannedAltsTarget.isEmpty()
                    && now - lastScannedAltsMs >= 1500L) {
                altsBatchEvaluated = true;
                evaluateIncomingAltsFor53();
            }

            if (active53Pipeline != null && now >= active53Pipeline.stepDeadlineMs) {
                handle53PipelineStepFinished();
            }

            if (!config.enabled) return;

            String clip = client.keyboard.getClipboard();
            if (clip == null || clip.isBlank()) {
                return;
            }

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

    private void tickActiveCheck(MinecraftClient client, long now) {
        ActiveCheckSession session = activeCheck;
        if (session == null) return;

        if (now >= session.deadlineMs && !session.playerOffline) {
            info("§e[Проверка] §75 минут для §e" + session.targetNick + " §7истекли.");
            activeCheck = null;
            return;
        }

        boolean onlineNow = isPlayerOnline(session.targetNick);

        if (!onlineNow && !session.playerOffline) {
            session.playerOffline = true;
            session.offlineDetectedMs = now;
            session.nextSeenCheckMs = now + 2000L;
            info("§c[Проверка] §7Игрок §e" + session.targetNick + " §7вышел с сервера! Запускаю проверку §b/seen§7 каждые 30 сек.");
        } else if (onlineNow && session.playerOffline) {
            session.playerOffline = false;
            session.twoMinPromptTriggered = false;
            info("§a[Проверка] §7Игрок §e" + session.targetNick + " §7перезашёл на сервер.");
        }

        if (session.playerOffline && !session.twoMinPromptTriggered && now >= session.nextSeenCheckMs) {
            session.nextSeenCheckMs = now + 30_000L;
            enqueueCommand("seen " + session.targetNick);
        }
    }

    private static java.lang.reflect.Field cachedChatMessagesField = null;
    private static boolean chatFieldSearched = false;

    private void checkCompactChatHudSpam(MinecraftClient client, long now) {
        if (!config.enabled || client.inGameHud == null || client.inGameHud.getChatHud() == null) {
            return;
        }
        var chatHud = client.inGameHud.getChatHud();

        try {
            if (!chatFieldSearched) {
                chatFieldSearched = true;
                for (java.lang.reflect.Field f : chatHud.getClass().getDeclaredFields()) {
                    if (List.class.isAssignableFrom(f.getType())) {
                        f.setAccessible(true);
                        Object val = f.get(chatHud);
                        if (val instanceof List<?> list && !list.isEmpty()) {
                            Object first = list.get(0);
                            if (first instanceof net.minecraft.client.gui.hud.ChatHudLine.Visible
                                    || first instanceof net.minecraft.client.gui.hud.ChatHudLine) {
                                cachedChatMessagesField = f;
                                break;
                            }
                        } else if (cachedChatMessagesField == null) {
                            // Берём последний List<?> в ChatHud (в 1.21 это visibleMessages)
                            cachedChatMessagesField = f;
                        }
                    }
                }
            }

            if (cachedChatMessagesField == null) return;
            Object rawList = cachedChatMessagesField.get(chatHud);
            if (!(rawList instanceof List<?> visible) || visible.isEmpty()) return;

            int linesToScan = Math.min(5, visible.size());
            for (int i = 0; i < linesToScan; i++) {
                Object entry = visible.get(i);
                String rawLineText = null;

                if (entry instanceof net.minecraft.client.gui.hud.ChatHudLine.Visible vis) {
                    StringBuilder sb = new StringBuilder();
                    vis.content().accept((index, style, codePoint) -> {
                        sb.appendCodePoint(codePoint);
                        return true;
                    });
                    rawLineText = sb.toString();
                } else if (entry instanceof net.minecraft.client.gui.hud.ChatHudLine lineObj) {
                    rawLineText = lineObj.content().getString();
                }

                if (rawLineText == null) continue;
                String line = stripColors(rawLineText).trim();
                if (!COMPACT_CHAT_SPAM_COUNT.matcher(line).find()) {
                    continue;
                }

                Matcher chatM = CHAT_MSG_PATTERN.matcher(line);
                if (chatM.find()) {
                    String sender = chatM.group(1).replace("~", "");
                    String rawContent = chatM.group(2).trim();
                    String cleanContent = rawContent.replaceAll("\\s*\\(x\\d+\\)\\s*$", "").trim();

                    if (SYSTEM_ANNOUNCERS.contains(sender.toLowerCase(Locale.ROOT))
                            || DatabaseManager.isHelper(sender)
                            || sender.equalsIgnoreCase(config.myNick)) {
                        continue;
                    }

                    if (isSpam71Violation(sender, cleanContent, now, true)) {
                        String snippet = cleanContent.length() > 42 ? cleanContent.substring(0, 41) + "…" : cleanContent;
                        chatViolationLogs.add(new ChatViolationEntry(
                                LocalTime.now().format(TIME_FMT),
                                sender,
                                "7.1",
                                snippet,
                                "mute " + sender + " 30m 7.1"
                        ));
                        if (chatViolationLogs.size() > 100) {
                            chatViolationLogs.remove(0);
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void registerChatListener() {
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            if (!DatabaseManager.isAuthorized()) return;

            String raw = stripColors(message.getString()).trim();
            if (raw.isEmpty()) return;

            if (raw.startsWith("[AutoModer]") || raw.contains("[/mute ") || raw.contains("[/ban ")) {
                return;
            }

            long now = System.currentTimeMillis();

            if (activeCheck != null && activeCheck.playerOffline && !activeCheck.twoMinPromptTriggered) {
                if (handleSeenResponseForCheck(raw, now)) {
                    return;
                }
            }

            if (!config.enabled) return;

            if (pendingHist98 != null) {
                if (handleHist98ChatLine(raw)) {
                    return;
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

            if (active53Pipeline != null) {
                if (handle53PipelineChatLine(raw, now)) {
                    return;
                }
            }

            Matcher altsChatM = ALTS_SCAN_PATTERN.matcher(raw);
            if (altsChatM.find()) {
                lastScannedAltsTarget = altsChatM.group(1);
                lastScannedBannedNicks.clear();
                lastScannedAltsMs = now;
                altsBatchEvaluated = false;
                return;
            }

            if (!lastScannedAltsTarget.isEmpty() && now - lastScannedAltsMs <= 2000L) {
                List<String> redNicks = extractRedNicksInMessage(message);
                for (String redNick : redNicks) {
                    if (!redNick.equalsIgnoreCase(lastScannedAltsTarget)
                            && !containsIgnoreCase(lastScannedBannedNicks, redNick)) {
                        lastScannedBannedNicks.add(redNick);
                    }
                }
            }

            Matcher chatM = CHAT_MSG_PATTERN.matcher(raw);
            if (chatM.find()) {
                String rawSender = chatM.group(1);
                String sender = rawSender.replace("~", "");
                String content = chatM.group(2).trim();

                if (SYSTEM_ANNOUNCERS.contains(sender.toLowerCase(Locale.ROOT))) {
                    return;
                }

                boolean hasChatArrow = raw.contains("⇨") || raw.contains("»");
                boolean online = isPlayerOnline(sender);

                if (!online && !hasChatArrow) {
                    return;
                }

                if (!DatabaseManager.isHelper(sender) && !sender.equalsIgnoreCase(config.myNick)) {
                    scanChatForLogOnly(sender, content, now);
                }
            }
        });
    }

    private static boolean isPlayerOnline(String nick) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.getNetworkHandler() == null || nick == null || nick.isEmpty()) {
            return false;
        }
        for (PlayerListEntry entry : client.getNetworkHandler().getPlayerList()) {
            if (entry.getProfile() != null
                    && entry.getProfile().name() != null
                    && entry.getProfile().name().equalsIgnoreCase(nick)) {
                return true;
            }
        }
        return false;
    }

    private boolean handleSeenResponseForCheck(String raw, long now) {
        ActiveCheckSession session = activeCheck;
        if (session == null) return false;

        String lower = raw.toLowerCase(Locale.ROOT);
        if (!lower.contains(session.targetNick.toLowerCase(Locale.ROOT))) {
            return false;
        }
        if (!lower.contains("оффлайн") && !lower.contains("offline") && !lower.contains("вышел") && !lower.contains("назад")) {
            return false;
        }

        Matcher minM = SEEN_MINUTES_PATTERN.matcher(lower);
        if (minM.find()) {
            int hours = minM.group(1) != null ? Integer.parseInt(minM.group(1)) : 0;
            int mins = Integer.parseInt(minM.group(2));
            int totalMinutes = hours * 60 + mins;

            if (totalMinutes >= 2) {
                session.twoMinPromptTriggered = true;
                String banCmd = "/ban " + session.targetNick + " 5.1[Лив с проверки] server:surv";

                screenAlertBanner = "Время ожидания 2 мин. с момента лива " + session.targetNick + " прошло!";
                screenAlertUntilMs = now + 12_000L;

                info("§c§l[ПРОВЕРКА] §eВремя ожидания 2 минуты с момента лива §c" + session.targetNick + " §eпрошло! Команда вставлена в чат.");

                MinecraftClient client = MinecraftClient.getInstance();
                client.execute(() -> {
                    if (client.player != null) {
                        client.player.playSound(SoundEvents.ENTITY_EXPERIENCE_ORB_PICKUP, 1.0f, 0.8f);
                    }
                    openChatWithPrefill(client, banCmd);
                });
                return true;
            }
        }
        return false;
    }

    private boolean handleHist98ChatLine(String raw) {
        PendingHist98 p = pendingHist98;
        if (p == null) return false;

        String lower = raw.toLowerCase(Locale.ROOT);
        String myNickLower = config.myNick != null ? config.myNick.trim().toLowerCase(Locale.ROOT) : "";

        if (RULE_98_PATTERN.matcher(raw).find()
                && !myNickLower.isEmpty()
                && lower.contains(myNickLower)) {
            pendingHist98 = null;
            String banCmd = "ban " + p.nick + " 1h 9.8" + (p.targetPort != null ? " server:" + p.targetPort : "");
            info("9.8 (повторно после выдачи от §e" + config.myNick + "§7): §e" + p.nick + " §7→ §c/" + banCmd);
            recordActionLog(p.nick, "9.8 (повтор)", "/" + banCmd);
            enqueueCommand(banCmd);
            return true;
        }
        return false;
    }

    private void evaluateIncomingAltsFor53() {
        String target = lastScannedAltsTarget;
        if (target.isEmpty() || DatabaseManager.isHelper(target) || isRecentlyBanned53(target)) {
            return;
        }
        if (lastScannedBannedNicks.size() < 3) {
            return;
        }
        if (active53Pipeline != null) {
            return;
        }

        active53Pipeline = new Auto53Pipeline(target, lastScannedBannedNicks);
        info("§e[Авто 5.3] §7У §e" + target + " §7найдено §c" + lastScannedBannedNicks.size()
                + " §7забан. твинков. Проверяю IP онлайн-аккаунта §b/iphist " + target + "§7...");
        startCurrent53Step();
    }

    private void startCurrent53Step() {
        Auto53Pipeline pipe = active53Pipeline;
        if (pipe == null) return;

        String nick = pipe.currentNick();
        if (nick == null) {
            active53Pipeline = null;
            return;
        }

        pipe.receivedDataForCurrent = false;
        pipe.stepDeadlineMs = System.currentTimeMillis() + 2600L;

        if (pipe.stage == Pipeline53Stage.TARGET_IPHIST || pipe.stage == Pipeline53Stage.BANNED_IPHIST) {
            enqueueCommand("iphist " + nick);
        } else {
            enqueueCommand("hist " + nick);
        }
    }

    private boolean handle53PipelineChatLine(String raw, long now) {
        Auto53Pipeline pipe = active53Pipeline;
        if (pipe == null) return false;

        String expectedNick = pipe.currentNick();
        if (expectedNick == null) return false;

        if (pipe.stage == Pipeline53Stage.TARGET_IPHIST || pipe.stage == Pipeline53Stage.BANNED_IPHIST) {
            Matcher headerM = IPHIST_HEADER_PATTERN.matcher(raw);
            if (headerM.find()) {
                if (headerM.group(1).equalsIgnoreCase(expectedNick)) {
                    pipe.receivedDataForCurrent = true;
                    pipe.stepDeadlineMs = now + 650L;
                }
                return true;
            }

            Matcher entryM = IPHIST_ENTRY_PATTERN.matcher(raw);
            if (entryM.find()) {
                String entryNick = entryM.group(1);
                String ip = entryM.group(2);
                if (!entryNick.equalsIgnoreCase(expectedNick)) {
                    return true;
                }

                pipe.receivedDataForCurrent = true;
                pipe.stepDeadlineMs = now + 650L;

                if (pipe.stage == Pipeline53Stage.TARGET_IPHIST) {
                    if (!pipe.targetIps.contains(ip)) {
                        pipe.targetIps.add(ip);
                        pipe.ipToMatchedBanned.putIfAbsent(ip, new ArrayList<>());
                    }
                } else {
                    if (pipe.targetIps.contains(ip)) {
                        List<String> matchedList = pipe.ipToMatchedBanned.computeIfAbsent(ip, k -> new ArrayList<>());
                        if (!containsIgnoreCase(matchedList, expectedNick)) {
                            matchedList.add(expectedNick);
                        }

                        if (matchedList.size() >= 3) {
                            pipe.selectedCommonIp = ip;
                            pipe.histCheckQueue.clear();
                            pipe.histCheckQueue.addAll(matchedList.subList(0, 3));
                            pipe.confirmed53Accounts.clear();
                            pipe.stage = Pipeline53Stage.BANNED_HIST;
                            pipe.histIndex = 0;
                            info("§a[Авто 5.3] §7IP §b" + ip + " §7онлайн-игрока совпал с 3 твинками (§e"
                                    + String.join(", ", pipe.histCheckQueue) + "§7). Проверяю §b/hist§7...");
                            startCurrent53Step();
                        }
                    }
                }
                return true;
            }
        } else if (pipe.stage == Pipeline53Stage.BANNED_HIST) {
            String lower = raw.toLowerCase(Locale.ROOT);
            if (lower.contains("история наказаний") || lower.contains("наказания игрока")) {
                if (lower.contains(expectedNick.toLowerCase(Locale.ROOT))) {
                    pipe.receivedDataForCurrent = true;
                    pipe.stepDeadlineMs = now + 650L;
                }
                return true;
            }

            boolean isOtherPunishment = lower.contains("замучен") || lower.contains("мутил")
                    || lower.contains("кикнут") || lower.contains("предупрежд");
            if (!isOtherPunishment && RULE_53_PATTERN.matcher(raw).find()) {
                if (lower.contains(expectedNick.toLowerCase(Locale.ROOT)) || pipe.receivedDataForCurrent) {
                    pipe.confirmed53Accounts.add(expectedNick);
                    pipe.histIndex++;
                    if (pipe.histIndex < pipe.histCheckQueue.size()) {
                        startCurrent53Step();
                    } else {
                        finalize53Check(pipe);
                    }
                    return true;
                }
            }
        }
        return false;
    }

    private void handle53PipelineStepFinished() {
        Auto53Pipeline pipe = active53Pipeline;
        if (pipe == null) return;

        if (pipe.stage == Pipeline53Stage.TARGET_IPHIST) {
            if (pipe.targetIps.isEmpty()) {
                info("§7[Авто 5.3] Не удалось получить IP онлайн-игрока §e" + pipe.targetNick + " §7— проверка отменена.");
                active53Pipeline = null;
                return;
            }
            String primaryIp = pipe.targetIps.get(0);
            info("§7[Авто 5.3] Основной IP §e" + pipe.targetNick + "§7: §b" + primaryIp
                    + " §7(всего IP: " + pipe.targetIps.size() + "). Сверяю с забаненными аккаунтами...");
            pipe.stage = Pipeline53Stage.BANNED_IPHIST;
            pipe.candidateIndex = 0;
            startCurrent53Step();
            return;
        }

        if (pipe.stage == Pipeline53Stage.BANNED_IPHIST) {
            pipe.candidateIndex++;
            if (pipe.candidateIndex < pipe.allBannedCandidates.size()) {
                startCurrent53Step();
            } else {
                info("§7[Авто 5.3] Проверены все твинки §e" + pipe.targetNick + " §7— не набралось 3 забаненных с тем же IP.");
                active53Pipeline = null;
            }
            return;
        }

        if (pipe.stage == Pipeline53Stage.BANNED_HIST) {
            String failedNick = pipe.currentNick();
            if (failedNick != null) {
                pipe.rejectedFor53Hist.add(failedNick.toLowerCase(Locale.ROOT));
                if (pipe.selectedCommonIp != null && pipe.ipToMatchedBanned.containsKey(pipe.selectedCommonIp)) {
                    pipe.ipToMatchedBanned.get(pipe.selectedCommonIp)
                            .removeIf(n -> n.equalsIgnoreCase(failedNick));
                }
            }

            if (pipe.candidateIndex + 1 < pipe.allBannedCandidates.size()) {
                info("§7[Авто 5.3] У §e" + failedNick + " §7нет 5.3 в /hist — ищу следующий твинк с тем же IP...");
                pipe.stage = Pipeline53Stage.BANNED_IPHIST;
                pipe.candidateIndex++;
                startCurrent53Step();
            } else {
                info("§7[Авто 5.3] У §e" + failedNick + " §7не найден бан по §c5.3 §7— выдача отменена.");
                active53Pipeline = null;
            }
        }
    }

    private void finalize53Check(Auto53Pipeline pipe) {
        active53Pipeline = null;
        if (pipe.confirmed53Accounts.size() < 3) {
            return;
        }

        String target = pipe.targetNick;
        if (isRecentlyBanned53(target)) {
            return;
        }

        markBanned53(target);
        String banCmd = "ban " + target + " 5.3 server:surv";
        info("§a[Авто 5.3] §e" + target + " §7(IP §b" + pipe.selectedCommonIp + "§7 совпал с 3 твинками по 5.3) → §c/" + banCmd);
        recordActionLog(target, "5.3 (Авто)", "/" + banCmd);
        enqueueCommand(banCmd);
    }

    private void handleClipboardText(String text) {
        String lowerTrimmed = text.trim().toLowerCase(Locale.ROOT);
        if (lowerTrimmed.startsWith("http://")
                || lowerTrimmed.startsWith("https://")
                || lowerTrimmed.startsWith("www.")) {
            return;
        }

        long now = System.currentTimeMillis();

        Matcher altsMatcher = ALTS_SCAN_PATTERN.matcher(text);
        if (altsMatcher.find()) {
            String targetNick = altsMatcher.group(1);
            if (DatabaseManager.isHelper(targetNick)) {
                return;
            }
            if (!targetNick.equalsIgnoreCase(lastScannedAltsTarget) || now - lastScannedAltsMs > 300_000L) {
                return;
            }
            if (isRecentlyBanned53(targetNick)) {
                info("§e" + targetNick + " §7уже есть в списке забаненных по §c5.3§7.");
                return;
            }

            markBanned53(targetNick);
            int bannedCnt = lastScannedBannedNicks.size();
            String bannedInfo = bannedCnt > 0 ? " (забаненных твинков: §c" + bannedCnt + "§7)" : "";
            String banCmd = "ban " + targetNick + " 5.3 server:surv";
            info("5.3 (/alts): §e" + targetNick + "§7" + bannedInfo + " → §c/" + banCmd);
            recordActionLog(targetNick, "5.3 (Буфер)", "/" + banCmd);
            enqueueCommand(banCmd);
            return;
        }

        String normalized = text.replaceAll("\\r?\\n+", " ")
                                .replaceAll("\\s{2,}", " ")
                                .trim();

        String detectedPort = extractServerPort(normalized);

        if (pendingDonatorPunish != null && now < pendingDonatorPunish.deadlineMs) {
            Matcher reasonOnlyM = DONATOR_REASON_PATTERN.matcher(normalized);
            Matcher headerCheckM = PUNISH_HEADER_PATTERN.matcher(normalized);
            if (reasonOnlyM.find() && !headerCheckM.find()) {
                PendingDonatorPunish p = pendingDonatorPunish;
                pendingDonatorPunish = null;
                String port = detectedPort != null ? detectedPort : p.targetPort;
                String reason = cleanReasonText(reasonOnlyM.group(1));
                evaluateDonatorReasonAndPunish(p.donatorNick, p.victimNick, p.actionType, reason, port);
                return;
            }
        }

        Matcher headerM = PUNISH_HEADER_PATTERN.matcher(normalized);
        if (headerM.find()) {
            String victimNick = headerM.group(1).trim();
            DonatorActionType actionType = DonatorActionType.fromRussianVerb(headerM.group(2));
            String issuerRole = headerM.group(3).toLowerCase(Locale.ROOT);
            String issuerNick = headerM.group(4).trim();

            if (isStaffRole(issuerRole) || DatabaseManager.isHelper(issuerNick)) {
                return;
            }

            Matcher inlineReasonM = DONATOR_REASON_PATTERN.matcher(normalized);
            if (inlineReasonM.find()) {
                pendingDonatorPunish = null;
                String reason = cleanReasonText(inlineReasonM.group(1));
                evaluateDonatorReasonAndPunish(issuerNick, victimNick, actionType, reason, detectedPort);
                return;
            }

            if (!config.waitForReason) {
                pendingDonatorPunish = null;
                issueDonatorPunishment(issuerNick, victimNick, actionType, "мгновенная выдача", detectedPort);
            } else {
                int waitSec = Math.max(1, Math.min(30, config.waitSeconds));
                pendingDonatorPunish = new PendingDonatorPunish(issuerNick, victimNick, actionType, now + waitSec * 1000L, detectedPort);
                info("§7Зафиксировано действие (§e" + actionType.ruleCode + "§7) от §e" + issuerNick + "§7 по §e" + victimNick + "§7. Ожидание 2-й строки (§e" + waitSec + "с§7)...");
            }
            return;
        }

        if (tryHandlePunishListLine(normalized, detectedPort)) {
            return;
        }

        String firstLine = text.split("\\r?\\n")[0].trim();
        Matcher chatMatcher = CHAT_MSG_PATTERN.matcher(firstLine);
        if (chatMatcher.find()) {
            String rawNick = chatMatcher.group(1);
            String msgContent = chatMatcher.group(2).trim();
            String cleanSender = rawNick.replace("~", "");

            if (SYSTEM_ANNOUNCERS.contains(cleanSender.toLowerCase(Locale.ROOT))
                    || DatabaseManager.isHelper(cleanSender)
                    || cleanSender.equalsIgnoreCase(config.myNick)) {
                return;
            }

            if (rawNick.startsWith("~")) {
                pendingRealname = new PendingRealname(cleanSender, msgContent, now);
                enqueueCommand("realname " + cleanSender);
            } else {
                processChatViolation(rawNick, msgContent);
            }
        }
    }

    private boolean tryHandlePunishListLine(String normalized, String targetPort) {
        String lower = normalized.toLowerCase(Locale.ROOT);
        if (!lower.contains("забанен") && !lower.contains("забанил")
                && !lower.contains("замучен") && !lower.contains("замутил")
                && !lower.contains("кикнут") && !lower.contains("кикнул")
                && !lower.contains("предупрежд") && !lower.contains("предупредил")) {
            return false;
        }

        DonatorActionType actionType = null;
        String issuerRole = "";
        String issuerNick = null;
        String victimNick = null;
        int matchEnd = 0;

        Matcher passiveM = LIST_PASSIVE_PATTERN.matcher(normalized);
        if (passiveM.find()) {
            victimNick = passiveM.group(1).trim();
            actionType = DonatorActionType.fromRussianVerb(passiveM.group(2));
            issuerRole = passiveM.group(3) != null ? passiveM.group(3).toLowerCase(Locale.ROOT) : "";
            issuerNick = passiveM.group(4).trim();
            matchEnd = passiveM.end();
        } else {
            Matcher activeM = LIST_ACTIVE_PATTERN.matcher(normalized);
            if (activeM.find()) {
                issuerRole = activeM.group(1) != null ? activeM.group(1).toLowerCase(Locale.ROOT) : "";
                issuerNick = activeM.group(2).trim();
                actionType = DonatorActionType.fromRussianVerb(activeM.group(3));
                victimNick = activeM.group(4).trim();
                matchEnd = activeM.end();
            }
        }

        if (actionType == null || issuerNick == null || issuerNick.isEmpty()) {
            return false;
        }

        if (isStaffRole(issuerRole) || DatabaseManager.isHelper(issuerNick)) {
            return true;
        }

        pendingDonatorPunish = null;

        Matcher reasonM = DONATOR_REASON_PATTERN.matcher(normalized);
        if (reasonM.find()) {
            String reason = cleanReasonText(reasonM.group(1));
            evaluateDonatorReasonAndPunish(issuerNick, victimNick, actionType, reason, targetPort);
            return true;
        }

        String tail = normalized.substring(matchEnd)
                .replaceFirst("^[\\s|\\-–—:()\\[\\]]+", "")
                .replaceFirst("[)\\]]+$", "")
                .trim();

        if (!tail.isEmpty()
                && !tail.toLowerCase(Locale.ROOT).startsWith("время")
                && !tail.toLowerCase(Locale.ROOT).startsWith("дата")
                && !tail.toLowerCase(Locale.ROOT).startsWith("сервер")) {
            evaluateDonatorReasonAndPunish(issuerNick, victimNick, actionType, cleanReasonText(tail), targetPort);
        } else {
            issueDonatorPunishment(issuerNick, victimNick, actionType, "из листа (без причины)", targetPort);
        }
        return true;
    }

    private static String extractServerPort(String text) {
        Matcher m = SERVER_PORT_PATTERN.matcher(text);
        if (m.find()) {
            return m.group(1).toLowerCase(Locale.ROOT);
        }
        return null;
    }

    private static String cleanReasonText(String rawReason) {
        return rawReason
                .replace("»", "")
                .replaceFirst("^[\\s:()\\[\\]]+", "")
                .replaceFirst("[)\\]]+$", "")
                .trim();
    }

    private static boolean isStaffRole(String roleLower) {
        return roleLower.startsWith("модер")
                || roleLower.startsWith("хелпер")
                || roleLower.startsWith("админ")
                || roleLower.startsWith("куратор");
    }

    private void evaluateDonatorReasonAndPunish(String donatorNick, String victimNick, DonatorActionType actionType, String reason, String targetPort) {
        if (reason.isEmpty()) {
            issueDonatorPunishment(donatorNick, victimNick, actionType, "пустая причина", targetPort);
            return;
        }

        if (checkAndPunishRuleViolation(donatorNick, reason, true, targetPort)) {
            enqueueRevokePunishment(victimNick, actionType, targetPort);
            return;
        }

        Matcher ruleMatcher = RULE_NUMBER_EXTRACT.matcher(reason);
        boolean foundAnyRuleNumber = false;
        while (ruleMatcher.find()) {
            foundAnyRuleNumber = true;
            String ruleNum = ruleMatcher.group(1);
            if (actionType.forbiddenRules.contains(ruleNum)) {
                issueDonatorPunishment(donatorNick, victimNick, actionType, "запрещённый пункт " + ruleNum + " для этого типа наказания", targetPort);
                return;
            }
        }

        if (foundAnyRuleNumber) {
            info("§aПункт правила в причине «§e" + reason + "§a» допустим — бан для §e" + donatorNick + "§a не требуется.");
            return;
        }

        if (VALID_WORD_REASONS.matcher(reason).matches()) {
            info("§aПричина «§e" + reason + "§a» корректна — бан для §e" + donatorNick + "§a не требуется.");
            return;
        }

        issueDonatorPunishment(donatorNick, victimNick, actionType, "некорректная причина «" + reason + "»", targetPort);
    }

    private void issueDonatorPunishment(String donatorNick, String victimNick, DonatorActionType actionType, String details, String targetPort) {
        String portSuffix = (targetPort != null && !targetPort.isEmpty()) ? " server:" + targetPort : "";
        String banCmd = "ban " + donatorNick + " " + actionType.duration + " " + actionType.ruleCode + portSuffix;
        info(actionType.ruleCode + ": §e" + donatorNick + " §7(" + details + ") → §c/" + banCmd);
        recordActionLog(donatorNick, actionType.ruleCode, "/" + banCmd);
        enqueueCommand(banCmd);
        enqueueRevokePunishment(victimNick, actionType, targetPort);
    }

    private void enqueueRevokePunishment(String victimNick, DonatorActionType actionType, String targetPort) {
        if (actionType.revokeCmd == null || victimNick == null || victimNick.isEmpty()) {
            return;
        }
        String portSuffix = (targetPort != null && !targetPort.isEmpty()) ? " server:" + targetPort : "";
        String revokeFullCmd = actionType.revokeCmd + " " + victimNick + portSuffix;
        info("Снятие наказания: §e" + victimNick + " §7→ §a/" + revokeFullCmd);
        recordActionLog(victimNick, "Снятие", "/" + revokeFullCmd);
        enqueueCommand(revokeFullCmd);
    }

    private void processChatViolation(String nick, String msg) {
        checkAndPunishRuleViolation(nick, msg, false, null);
    }

    private boolean checkAndPunishRuleViolation(String nick, String text, boolean fromReason, String targetPort) {
        String sourceTag = fromReason ? " в причине" : "";

        if (CHEAT_CONFESSION_51.matcher(text).find()) {
            String cmd = "ban " + nick + " 30d 5.1[Признание] server:surv";
            info("5.1 (признание)" + sourceTag + ": §e" + nick + " §7→ §c/" + cmd);
            recordActionLog(nick, "5.1[Признание]", "/" + cmd);
            enqueueCommand(cmd);
            return true;
        }

        if (FAMILY_INSULT_63.matcher(text).find()) {
            enqueueWithOptionalPort("6.3", "6.3" + sourceTag, nick, "ban " + nick + " 2d 6.3", targetPort);
            return true;
        }

        if (isStaffInsult(text)) {
            enqueueWithOptionalPort("6.2", "6.2 (оск. администрации)" + sourceTag, nick, "ban " + nick + " 5h 6.2", targetPort);
            return true;
        }

        if (PROMO_MC_SERVER_75.matcher(text).find()) {
            String cmd = "ban " + nick + " 7.5 server:surv";
            info("7.5 (пиар сервера)" + sourceTag + ": §e" + nick + " §7→ §c/" + cmd);
            recordActionLog(nick, "7.5", "/" + cmd);
            enqueueCommand(cmd);
            return true;
        }

        if (PROMO_TG_DC_74.matcher(text).find()) {
            String cmd = "ban " + nick + " 2d 7.4 server:surv";
            info("7.4 (пиар ТГК/ДС)" + sourceTag + ": §e" + nick + " §7→ §c/" + cmd);
            recordActionLog(nick, "7.4", "/" + cmd);
            enqueueCommand(cmd);
            return true;
        }

        if (SERVER_INSULT_77.matcher(text).find()) {
            String cmd = "ban " + nick + " 7.7 server:surv";
            info("7.7 (оск. сервера)" + sourceTag + ": §e" + nick + " §7→ §c/" + cmd);
            recordActionLog(nick, "7.7", "/" + cmd);
            enqueueCommand(cmd);
            return true;
        }

        if (!fromReason && WARP_CLAN_PROMO_98.matcher(text).find()) {
            if (!isPromo98CooldownViolation(nick, text, System.currentTimeMillis(), true)) {
                info("§79.8: реклама от §e" + nick + " §7в пределах нормы (1 раз в 2 мин).");
                return false;
            }
            pendingHist98 = new PendingHist98(nick, targetPort, System.currentTimeMillis() + 2500L);
            info("9.8 (чаще 1 раза в 2 мин): §e" + nick + " §7→ проверяю §b/hist " + nick + "§7...");
            enqueueCommand("hist " + nick);
            return true;
        }

        if (!fromReason && BEGGING_73.matcher(text).find()) {
            enqueueWithOptionalPort("7.3", "7.3 (попрошайничество)", nick, "mute " + nick + " 30m 7.3", targetPort);
            return true;
        }

        if (INSULT_HUMILIATION_THREAT_61.matcher(text).find()) {
            enqueueWithOptionalPort("6.1", "6.1 (оск./унижение/угроза)" + sourceTag, nick, "mute " + nick + " 2h 6.1", targetPort);
            return true;
        }

        return false;
    }

    private static boolean isStaffInsult(String text) {
        if (STAFF_INSULT_62.matcher(text).find()) {
            return true;
        }
        if (INSULT_HUMILIATION_THREAT_61.matcher(text).find()) {
            String lower = text.toLowerCase(Locale.ROOT);
            for (String helper : DatabaseManager.getHelpersSnapshot()) {
                if (lower.contains(helper)) {
                    return true;
                }
            }
        }
        return false;
    }

    private void enqueueWithOptionalPort(String ruleCode, String label, String nick, String cmd, String targetPort) {
        String fullCmd = (targetPort != null && !targetPort.isEmpty()) ? cmd + " server:" + targetPort : cmd;
        info(label + ": §e" + nick + " §7→ §c/" + fullCmd);
        recordActionLog(nick, ruleCode, "/" + fullCmd);
        enqueueCommand(fullCmd);
    }

    private void scanChatForLogOnly(String nick, String msg, long now) {
        String rule = null;
        String suggestedCmd = null;

        boolean hasCompactSpamSuffix = COMPACT_CHAT_SPAM_COUNT.matcher(msg).find();
        String cleanMsg = msg.replaceAll("\\s*\\(x\\d+\\)\\s*$", "").trim();

        if (CHEAT_CONFESSION_51.matcher(cleanMsg).find()) {
            rule = "5.1";
            suggestedCmd = "ban " + nick + " 30d 5.1[Признание] server:surv";
        } else if (FAMILY_INSULT_63.matcher(cleanMsg).find()) {
            rule = "6.3";
            suggestedCmd = "ban " + nick + " 2d 6.3";
        } else if (isStaffInsult(cleanMsg)) {
            rule = "6.2";
            suggestedCmd = "ban " + nick + " 5h 6.2";
        } else if (PROMO_MC_SERVER_75.matcher(cleanMsg).find()) {
            rule = "7.5";
            suggestedCmd = "ban " + nick + " 7.5 server:surv";
        } else if (PROMO_TG_DC_74.matcher(cleanMsg).find()) {
            rule = "7.4";
            suggestedCmd = "ban " + nick + " 2d 7.4 server:surv";
        } else if (SERVER_INSULT_77.matcher(cleanMsg).find()) {
            rule = "7.7";
            suggestedCmd = "ban " + nick + " 7.7 server:surv";
        } else if (WARP_CLAN_PROMO_98.matcher(cleanMsg).find()) {
            if (isPromo98CooldownViolation(nick, cleanMsg, now, true)) {
                rule = "9.8";
                suggestedCmd = "mute " + nick + " 30m 9.8";
            }
        } else if (BEGGING_73.matcher(cleanMsg).find()) {
            rule = "7.3";
            suggestedCmd = "mute " + nick + " 30m 7.3";
        } else if (INSULT_HUMILIATION_THREAT_61.matcher(cleanMsg).find()) {
            rule = "6.1";
            suggestedCmd = "mute " + nick + " 2h 6.1";
        } else if (isSpam71Violation(nick, cleanMsg, now, hasCompactSpamSuffix)) {
            rule = "7.1";
            suggestedCmd = "mute " + nick + " 30m 7.1";
        }

        if (rule != null) {
            String snippet = cleanMsg.length() > 42 ? cleanMsg.substring(0, 41) + "…" : cleanMsg;
            chatViolationLogs.add(new ChatViolationEntry(LocalTime.now().format(TIME_FMT), nick, rule, snippet, suggestedCmd));
            if (chatViolationLogs.size() > 100) {
                chatViolationLogs.remove(0);
            }
        }
    }

    private static boolean isPromo98CooldownViolation(String nick, String msg, long now, boolean updateRecord) {
        String key = nick.toLowerCase(Locale.ROOT);
        String normMsg = msg.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").trim();
        Promo98Record prev = lastWarpClanPromo98.get(key);

        if (prev != null && prev.normalizedText().equals(normMsg) && (now - prev.timestampMs()) < 10_000L) {
            return prev.wasViolation();
        }

        boolean violation = prev != null && (now - prev.timestampMs()) < 120_000L;
        if (updateRecord) {
            lastWarpClanPromo98.put(key, new Promo98Record(normMsg, now, violation));
        }
        return violation;
    }

    private static boolean isSpam71Violation(String nick, String msg, long now, boolean compactFolded) {
        String key = nick.toLowerCase(Locale.ROOT);
        String normMsg = msg.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").trim();
        if (normMsg.isEmpty()) return false;

        Deque<TimedText> history = recentChatMessages.computeIfAbsent(key, k -> new ArrayDeque<>());
        while (!history.isEmpty() && (now - history.peekFirst().timestampMs()) > 60_000L) {
            history.pollFirst();
        }
        history.addLast(new TimedText(normMsg, now));

        int sameCount = 0;
        long earliestMatchMs = now;
        for (TimedText item : history) {
            if (item.normalizedText().equals(normMsg)) {
                sameCount++;
                if (item.timestampMs() < earliestMatchMs) {
                    earliestMatchMs = item.timestampMs();
                }
            }
        }

        boolean withinOneMinute = (now - earliestMatchMs) <= 60_000L;
        if (!withinOneMinute || (!compactFolded && sameCount < 2)) {
            return false;
        }

        String dedupKey = key + "|" + normMsg;
        Long lastTriggered = triggered71WindowMs.get(dedupKey);
        if (lastTriggered != null && (now - lastTriggered) < 60_000L) {
            return false;
        }

        triggered71WindowMs.put(dedupKey, now);
        return true;
    }

    private void registerHudRenderer() {
        HudRenderCallback.EVENT.register((drawContext, tickCounter) -> {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client.player == null || client.textRenderer == null) return;

            long now = System.currentTimeMillis();
            int sw = drawContext.getScaledWindowWidth();

            if (screenAlertBanner != null && now < screenAlertUntilMs) {
                int bw = client.textRenderer.getWidth(screenAlertBanner) + 24;
                int bx = (sw - bw) / 2;
                int by = 42;
                drawContext.fill(bx, by, bx + bw, by + 22, 0xE67F1D1D);
                drawHudBorder(drawContext, bx, by, bw, 22, 0xFFEF4444);
                drawContext.drawText(client.textRenderer, screenAlertBanner, bx + 12, by + 7, 0xFFFFFFFF, true);
            }

            ActiveCheckSession session = activeCheck;
            if (session != null) {
                long remMs = Math.max(0, session.deadlineMs - now);
                long totalSec = remMs / 1000L;
                String timerStr = String.format("%02d:%02d", totalSec / 60, totalSec % 60);

                String line1 = "Проверка: " + session.targetNick + " [" + timerStr + "]";
                String line2;
                int accentCol;

                if (session.playerOffline) {
                    long offSec = (now - session.offlineDetectedMs) / 1000L;
                    line2 = "ОФФЛАЙН (" + offSec + "с) • /seen каждые 30с";
                    accentCol = 0xFFEF4444;
                } else {
                    line2 = "Статус: На сервере (заморожен)";
                    accentCol = 0xFF22C55E;
                }

                int boxW = Math.max(client.textRenderer.getWidth(line1), client.textRenderer.getWidth(line2)) + 20;
                int boxX = sw - boxW - 10;
                int boxY = 10;

                drawContext.fill(boxX, boxY, boxX + boxW, boxY + 32, 0xE0111318);
                drawHudBorder(drawContext, boxX, boxY, boxW, 32, accentCol);
                drawContext.fill(boxX, boxY, boxX + 3, boxY + 32, accentCol);

                drawContext.drawText(client.textRenderer, line1, boxX + 9, boxY + 6, 0xFFF3F4F6, false);
                drawContext.drawText(client.textRenderer, line2, boxX + 9, boxY + 18, accentCol, false);
            }
        });
    }

    private static void drawHudBorder(DrawContext ctx, int x, int y, int w, int h, int col) {
        ctx.fill(x, y, x + w, y + 1, col);
        ctx.fill(x, y + h - 1, x + w, y + h, col);
        ctx.fill(x, y, x + 1, y + h, col);
        ctx.fill(x + w - 1, y, x + w, y + h, col);
    }

    static void recordActionLog(String nick, String rule, String command) {
        actionLogs.add(0, new ActionLogEntry(LocalTime.now().format(TIME_FMT), nick, rule, command));
        if (actionLogs.size() > 60) {
            actionLogs.remove(actionLogs.size() - 1);
        }
    }

    private static void openChatWithPrefill(MinecraftClient client, String text) {
        try {
            Constructor<ChatScreen> c2 = ChatScreen.class.getConstructor(String.class, boolean.class);
            client.setScreen(c2.newInstance(text, false));
            return;
        } catch (Exception ignored) {
        }
        try {
            Constructor<ChatScreen> c1 = ChatScreen.class.getConstructor(String.class);
            client.setScreen(c1.newInstance(text));
        } catch (Exception ignored) {
        }
    }

    private static MutableText withSuggestCommand(MutableText text, String command) {
        try {
            Class<?> suggestCls = Class.forName("net.minecraft.text.ClickEvent$SuggestCommand");
            Constructor<?> ctor = suggestCls.getConstructor(String.class);
            ClickEvent ev = (ClickEvent) ctor.newInstance(command);
            return text.styled(s -> s.withClickEvent(ev));
        } catch (Exception ignored) {
        }
        return text;
    }

    static String extractNickFromClipboard(String cleanClip) {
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

    private static List<String> extractRedNicksInMessage(Text message) {
        List<String> result = new ArrayList<>();
        message.visit((style, part) -> {
            if (style.getColor() != null) {
                int rgb = style.getColor().getRgb();
                int r = (rgb >> 16) & 0xFF;
                int g = (rgb >> 8) & 0xFF;
                int b = rgb & 0xFF;
                if (r >= 170 && g <= 95 && b <= 95) {
                    Matcher m = NICK_EXTRACT_PATTERN.matcher(part);
                    while (m.find()) {
                        String word = m.group(1);
                        if (!word.equalsIgnoreCase("Забанен")) {
                            result.add(word);
                        }
                    }
                }
            }
            return Optional.empty();
        }, Style.EMPTY);
        return result;
    }

    private static boolean containsIgnoreCase(List<String> list, String value) {
        for (String item : list) {
            if (item.equalsIgnoreCase(value)) return true;
        }
        return false;
    }

    private static boolean isRecentlyBanned53(String nick) {
        String lower = nick.toLowerCase(Locale.ROOT);
        if (config.banned53Nicks != null && config.banned53Nicks.contains(lower)) {
            return true;
        }
        Long ts = recentlyBanned53.get(lower);
        return ts != null && System.currentTimeMillis() - ts <= 86_400_000L;
    }

    private static void markBanned53(String nick) {
        String lower = nick.toLowerCase(Locale.ROOT);
        recentlyBanned53.put(lower, System.currentTimeMillis());
        if (config.banned53Nicks == null) {
            config.banned53Nicks = new ArrayList<>();
        }
        if (!config.banned53Nicks.contains(lower)) {
            config.banned53Nicks.add(lower);
            saveConfig();
        }
    }

    static void enqueueCommand(String cmd) {
        actionQueue.add(new QueuedAction(true, cmd, 500));
    }

    static void enqueueCommandWithDelay(String cmd, long delayAfterMs) {
        actionQueue.add(new QueuedAction(true, cmd, delayAfterMs));
    }

    static void enqueueChatMessage(String message) {
        actionQueue.add(new QueuedAction(false, message, 500));
    }

    private static String stripColors(String input) {
        return input.replaceAll("§.", "");
    }

    static void info(String msg) {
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
                if (config.myNick == null) config.myNick = "";
                if (config.discordNick == null || config.discordNick.isBlank()) config.discordNick = "yostaaa";
                if (config.banned53Nicks == null) config.banned53Nicks = new ArrayList<>();
                if (config.waitSeconds < 1 || config.waitSeconds > 15) {
                    config.waitSeconds = 3;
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
        boolean autoCheck53 = true;
        String myNick = "";
        String discordNick = "yostaaa";
        boolean waitForReason = true;
        int waitSeconds = 3;
        List<String> banned53Nicks = new ArrayList<>();
    }

    private record QueuedAction(boolean isCommand, String payload, long delayAfterMs) {}

    private record PendingRealname(String fakeNick, String messageText, long createdMs) {}

    private record PendingHist98(String nick, String targetPort, long deadlineMs) {}

    private record PendingDonatorPunish(String donatorNick, String victimNick, DonatorActionType actionType, long deadlineMs, String targetPort) {}
}
