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
import net.fabricmc.fabric.api.client.message.v1.ClientSendMessageEvents;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.ChatScreen;
import net.minecraft.client.network.PlayerListEntry;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.render.Camera;
import net.minecraft.client.util.InputUtil;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.ClickEvent;
import net.minecraft.text.MutableText;
import net.minecraft.text.Style;
import net.minecraft.text.Text;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.WeekFields;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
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

    // Состояния экспериментальной авто-проверки наказаний донатеров из чата и листов
    private static PendingChatDonatorHeader pendingChatDonatorHeader = null;
    private static PendingSpecialDonatorCheck pendingSpecialDonatorCheck = null;
    private static PendingShistVerify pendingShistVerify = null;
    
    private static PendingDonatorHistVerify pendingDonatorHistVerify = null;

    private static class PendingShistVerify {
        final String donatorNick;       // кто выдал 5.12-5.15
        final String victimNick;        // кто получил 5.12-5.15 (его /shist проверяем)
        final DonatorActionType actionType;
        final String issuedRule512_515; // какой именно пункт (5.12 / 5.13 / 5.14 / 5.15) выдал донатер
        final String targetPort;
        final String offenseDate;
        final boolean victimAlreadyRevoked;
        long deadlineMs;

        boolean headerSeen = false;
        boolean foundValidAutoCase = false;
        boolean foundWordReasonManual = false;
        String manualWordReasonSnippet = "";
        String mismatchDetails = null;

        PendingShistVerify(
                String donatorNick,
                String victimNick,
                DonatorActionType actionType,
                String issuedRule512_515,
                String targetPort,
                String offenseDate,
                boolean victimAlreadyRevoked,
                long deadlineMs
        ) {
            this.donatorNick = donatorNick;
            this.victimNick = victimNick;
            this.actionType = actionType;
            this.issuedRule512_515 = issuedRule512_515;
            this.targetPort = targetPort;
            this.offenseDate = offenseDate;
            this.victimAlreadyRevoked = victimAlreadyRevoked;
            this.deadlineMs = deadlineMs;
        }
    }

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
    private static final Map<String, Long> noteAlertCooldownMs = new HashMap<>();
    private static final Map<String, Long> recentAutoDonatorHandledMs = new HashMap<>();

    private static long nextAutoDbSyncMs = 0;
    private static long lastPlaytimeTickMs = 0;
    private static long unsavedPlaytimeMs = 0;

    private static String lastBypassedCommand = "";
    private static long lastBypassPromptMs = 0;

    private static final Set<String> SYSTEM_ANNOUNCERS = Set.of(
            "автошахта", "шахта", "сервер", "система", "объявление", "информация"
    );

    private static final Set<String> VALID_SERVER_RULES = Set.of(
            "5.1", "5.2", "5.3", "5.4", "5.5", "5.6", "5.7", "5.8", "5.9", "5.10",
            "5.11", "5.12", "5.13", "5.14", "5.15", "5.16", "5.17", "5.18", "5.19",
            "6.1", "6.2", "6.3", "6.4",
            "7.1", "7.2", "7.3", "7.4", "7.5", "7.6", "7.7", "7.8", "7.9", "7.10",
            "8.1", "8.2",
            "9.1", "9.2", "9.3", "9.4", "9.5", "9.6", "9.7", "9.8", "9.9",
            "10.0"
    );

    private static final Set<String> FORBIDDEN_59_BAN_PORTS = Set.of(
            "surv-1", "surv-4", "surv-5", "surv-7"
    );

    private static final Map<UUID, CheatRadarProfile> radarProfiles = new ConcurrentHashMap<>();

    private static class CheatRadarProfile {
        String name = "";
        float lastYaw = 0f;
        float lastPitch = 0f;
        Vec3d lastPos = null;
        long lastSwingMs = 0;

        int lastHurtTime = 0;
        long lastHurtMs = 0;
        boolean hurtKnockbackEvaluated = true;

        boolean hadOffhandItem = false;
        long offhandLostMs = 0;

        double maxJumpYInAir = 0.0;
        double groundYBeforeJump = 0.0;
        boolean wasOnGround = true;

        int reachSuspicion = 0;
        int hitboxSuspicion = 0;
        int killauraSuspicion = 0;
        int akbSuspicion = 0;
        int criticalsSuspicion = 0;
        int autoTotemSuspicion = 0;
        int noSlowSuspicion = 0;
        int speedSuspicion = 0;
        int scaffoldSuspicion = 0;
        long lastUpdatedMs = 0;

        int getMaxScore() {
            int max = Math.max(Math.max(reachSuspicion, hitboxSuspicion), Math.max(killauraSuspicion, akbSuspicion));
            max = Math.max(max, Math.max(criticalsSuspicion, autoTotemSuspicion));
            max = Math.max(max, Math.max(noSlowSuspicion, Math.max(speedSuspicion, scaffoldSuspicion)));
            return max;
        }
    }

    private static String lastScannedAltsTarget = "";
    private static final List<String> lastScannedBannedNicks = new ArrayList<>();
    private static long lastScannedAltsMs = 0;
    private static boolean altsBatchEvaluated = false;
    private static Auto53Pipeline active53Pipeline = null;
    private static final Map<String, Long> recentlyBanned53 = new HashMap<>();

    private static final Set<String> FORBIDDEN_BAN_RULES = Set.of(
            "5.2", "5.3", "5.4", "5.19", "6.1", "6.4", "7.1", "7.2", "7.3"
    );

    // 5.17 разрешён для мута донатерам, 10.0 запрещён
    private static final Set<String> FORBIDDEN_MUTE_RULES = Set.of(
            "5.1", "5.2", "5.3", "5.4", "5.5", "5.6", "5.7", "5.8", "5.9", "5.10",
            "5.12", "5.13", "5.14", "5.15", "5.16", "5.18", "5.19",
            "6.2", "6.3", "6.4",
            "7.4", "7.5", "7.6", "7.7", "7.8", "7.9", "7.10",
            "8.1", "8.2",
            "9.1", "9.2", "9.3", "9.4", "9.5", "9.6", "9.7",
            "10.0"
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

    private enum SpecialCheckMode {
        HIST_58_INTERFERENCE,
        DONINFO_510_TRAPPER,
        BANLIST_59_PORT
    }

    private static class PendingSpecialDonatorCheck {
        final SpecialCheckMode mode;
        final String donatorNick;
        final String victimNick;
        final String reason;
        final String initialPort;
        long deadlineMs;

        boolean hasWarn = false;
        boolean hasKick = false;
        String detectedPort59 = null;

        PendingSpecialDonatorCheck(SpecialCheckMode mode, String donatorNick, String victimNick, String reason, String initialPort, long deadlineMs) {
            this.mode = mode;
            this.donatorNick = donatorNick;
            this.victimNick = victimNick;
            this.reason = reason;
            this.initialPort = initialPort;
            this.deadlineMs = deadlineMs;
        }
    }

    // Проверка /hist донатера перед выдачей наказания, чтобы не дублировать уже выданное наказание
    private static class PendingDonatorHistVerify {
        final String donatorNick;
        final String victimNick;
        final DonatorActionType actionType;
        final String overrideRuleWithDetails;
        final String details;
        final String targetPort;
        final String offenseDate;
        final boolean victimAlreadyRevoked;
        long deadlineMs;
        boolean headerSeen = false;
        boolean alreadyPunished = false;
        String existingPunishInfo = "";

        PendingDonatorHistVerify(
                String donatorNick,
                String victimNick,
                DonatorActionType actionType,
                String overrideRuleWithDetails,
                String details,
                String targetPort,
                String offenseDate,
                boolean victimAlreadyRevoked,
                long deadlineMs
        ) {
            this.donatorNick = donatorNick;
            this.victimNick = victimNick;
            this.actionType = actionType;
            this.overrideRuleWithDetails = overrideRuleWithDetails;
            this.details = details;
            this.targetPort = targetPort;
            this.offenseDate = offenseDate;
            this.victimAlreadyRevoked = victimAlreadyRevoked;
            this.deadlineMs = deadlineMs;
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

    static class ChatViolationEntry {
        final String time;
        final String nick;
        final String rule;
        final String snippet;
        final String suggestedCmd;
        boolean punished;
        String punishedBy;

        ChatViolationEntry(String time, String nick, String rule, String snippet, String suggestedCmd) {
            this.time = time;
            this.nick = nick;
            this.rule = rule;
            this.snippet = snippet;
            this.suggestedCmd = suggestedCmd;
            this.punished = false;
            this.punishedBy = "";
        }
    }

    private static final String NICK_CHARS = "A-Za-zА-Яа-яЁё0-9_";

    private static final Pattern SHIST_OWNER_HEADER_PATTERN = Pattern.compile(
            "Список\\s+наказаний,\\s+выданных\\s+игроком\\s+([" + NICK_CHARS + "]{2,24})",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
    );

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
    private static final Pattern DONATOR_PUNISH_RULE_PATTERN = Pattern.compile("(?<![\\d.])5\\.(?:12|13|14|15)(?![\\d.])");
    private static final Pattern HIST_OWNER_HEADER_PATTERN = Pattern.compile(
            "Список\\s+наказаний,\\s+полученных\\s+игроком\\s+([" + NICK_CHARS + "]{2,24})",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
    );

    private static String lastListOffenseDate = null;
    private static boolean lastListAlreadyRevoked = false;

    private static String extractPunishDate(String text) {
        Matcher m = PUNISH_DATE_PATTERN.matcher(text);
        return m.find() ? m.group(1) : null;
    }

    private void startDonatorHistVerification(
            String donatorNick,
            String victimNick,
            DonatorActionType actionType,
            String overrideRuleWithDetails,
            String details,
            String targetPort,
            long now
    ) {
        startDonatorHistVerification(
                donatorNick,
                victimNick,
                actionType,
                overrideRuleWithDetails,
                details,
                targetPort,
                lastListOffenseDate,
                lastListAlreadyRevoked,
                now
        );
    }

    private static final Pattern PUNISH_DATE_PATTERN = Pattern.compile(
            "\\b(\\d{2}\\.\\d{2}\\.\\d{4})\\b"
    );

    private static final DateTimeFormatter SERVER_DATE_FMT = DateTimeFormatter.ofPattern("dd.MM.yyyy");
    private static long ignoreListParsingUntilMs = 0;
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
            "(?:\\[\\d{2}:\\d{2}:\\d{2}\\]\\s*)?»?\\s*([" + NICK_CHARS + "]{2,24})\\s+(?:был\\s+)?(забанен|замучен|кикнут|предупрежд[её]н)\\s+(?:по\\s+(?:айпи|ip)\\s+)?([А-Яа-яЁёA-Za-z]+)\\s+([" + NICK_CHARS + "]{2,24})",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern LIST_PASSIVE_PATTERN = Pattern.compile(
            "(?:\\[\\d{2}:\\d{2}:\\d{2}\\]\\s*)?(?:#\\d+\\s*)?(?:Игрок\\s+)?([" + NICK_CHARS + "]{2,24})\\s+(?:был\\s+)?(забанен|замучен|кикнут|предупрежд[её]н)\\s+(?:по\\s+(?:айпи|ip)\\s+)?(?:([А-Яа-яЁёA-Za-z]+)\\s+)?([" + NICK_CHARS + "]{2,24})",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
    );

    private static final Pattern LIST_ACTIVE_PATTERN = Pattern.compile(
            "(?:\\[\\d{2}:\\d{2}:\\d{2}\\]\\s*)?(?:#\\d+\\s*)?(?:\\[[^\\]]+\\]\\s*)?(?:([А-Яа-яЁёA-Za-z]+)\\s+)?([" + NICK_CHARS + "]{3,20})\\s+(забанил|замутил|кикнул|предупредил)\\s+(?:игрока\\s+)?([" + NICK_CHARS + "]{3,20})",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
    );

    private static final Pattern JOIN_MSG_PATTERN = Pattern.compile(
            "Игрок\\s+(?:[А-Яа-яЁёA-Za-z]+\\s+)?([" + NICK_CHARS + "]{3,20})\\s+(?:заш[её]л|присоединился)\\s+на\\s+сервер",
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
            "упом\\S*|родн\\S*|дезинф\\S*|выдач\\S*|попрошайничество|трапер\\S*|трапк\\S*)" +
            ")(?:[\\s.,!\\-()\\[\\]]+.*)?$",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern CHEAT_CONFESSION_51 = Pattern.compile(
            "(?:\\b(?:я|у\\s*меня)\\s+(?:с\\s+)?(?:читами|софтом|чит|софт|киллаур\\S*|акб|флай\\S*|иксрей\\S*|xray|целест\\S*|нурсултан\\S*|акриен\\S*|дельта\\S*|экспенсив\\S*|expensive|impact|wurst|baritone|баритон\\S*)\\b)|" +
            "(?:\\b(?:юзаю|использую|включил|скачал|играю\\s+с)\\s+(?:читы|чит|софт|киллаур\\S*|акб|иксрей\\S*|xray|флай\\S*)\\b)",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
    );

    private static final Pattern STAFF_INSULT_62 = Pattern.compile(
            "(?:\\b(?:модер\\S*|хелпер\\S*|админ\\S*|куратор\\S*|персонал\\S*|стафф\\S*|staff|moder\\S*|helper\\S*|admin\\S*)\\b.*?" +
            "(?:даун\\S*|еблан\\S*|ебан\\S*|пидор\\S*|пидр\\S*|шлюх\\S*|шалав\\S*|сук\\S*|мраз\\S*|хуй\\S*|хуе\\S*|хуи\\S*|бля\\S*|конч\\S*|уеб\\S*|уёб\\S*|гандон\\S*|гондон\\S*|чмо\\S*|лох\\S*|тварь\\S*|дебил\\S*|идиот\\S*|мудак\\S*|клоун\\S*|бездар\\S*|сос\\S*|туп\\S*|позор\\S*|слаб\\S*|нищ\\S*|бомж\\S*|подсос\\S*|шестерк\\S*|шестёрк\\S*|продажн\\S*|гнил\\S*|крыс\\S*|псина\\S*|шавк\\S*))|" +
            "(?:(?:даун\\S*|еблан\\S*|ебан\\S*|пидор\\S*|пидр\\S*|шлюх\\S*|шалав\\S*|сук\\S*|мраз\\S*|хуй\\S*|хуе\\S*|хуи\\S*|бля\\S*|конч\\S*|уеб\\S*|уёб\\S*|гандон\\S*|гондон\\S*|чмо\\S*|лох\\S*|тварь\\S*|дебил\\S*|идиот\\S*|мудак\\S*|клоун\\S*|бездар\\S*|сос\\S*|туп\\S*|позор\\S*|слаб\\S*|нищ\\S*|бомж\\S*|подсос\\S*|шестерк\\S*|шестёрк\\S*|продажн\\S*|гнил\\S*|крыс\\S*|псина\\S*|шавк\\S*).*?" +
            "\\b(?:модер\\S*|хелпер\\S*|админ\\S*|куратор\\S*|персонал\\S*|стафф\\S*|staff|moder\\S*|helper\\S*|admin\\S*)\\b)",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
    );

    private static final Pattern BEGGING_73 = Pattern.compile(
            "(?:\\b(?:дайте|скиньте|подарите|выдайте|купите|киньте|проспонсируйте)\\s+(?:пж\\s+|пожалуйста\\s+)?(?:донат\\S*|привилег\\S*|кейс\\S*|рубл\\S*|монет\\S*|денег|деньги|баланс\\S*|балик\\S*|ресов|ресурс\\S*|шмот\\S*|брон\\S*|меч\\S*|тотем\\S*|шар\\S*|элитр\\S*))|" +
            "(?:\\bкто\\s+(?:даст|скинет|подарит|купит)\\s+(?:донат\\S*|кейс\\S*|монет\\S*|денег|деньги|балик\\S*|ресов|шмот\\S*))",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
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
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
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
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
    );

    private static final Pattern FAMILY_INSULT_63 = Pattern.compile(
            "(?:\\b(?:мам\\S*|мать|матер\\S*|мамаш\\S*|мамку|маму|маме|мамы|мама|матери|маман\\S*|матуш\\S*|" +
            "батя\\S*|бат[юеи]\\S*|отц\\S*|отец|пап[ауеы]\\S*|папаш\\S*|пахан\\S*|" +
            "сестр\\S*|брат\\S*|братиш\\S*|родн\\S*|семь\\S*|дед\\S*|дедуш\\S*|бабк\\S*|бабуш\\S*|" +
            "родител\\S*|т[её]щ\\S*|свекров\\S*|отчим\\S*|мачех\\S*|сын\\S*|доч\\S*|дочер\\S*|предк\\S*)\\b.*?" +
            "(?:еб\\S*|ёб\\S*|трах\\S*|пидор\\S*|пидр\\S*|шлюх\\S*|сук\\S*|суч\\S*|мраз\\S*|хуй\\S*|хуе\\S*|хуё\\S*|хуи\\S*|" +
            "бля\\S*|сос\\S*|сдох\\S*|умер\\S*|умр\\S*|подох\\S*|конч\\S*|уеб\\S*|уёб\\S*|гандон\\S*|гондон\\S*|" +
            "шмар\\S*|шалав\\S*|даун\\S*|чмо\\S*|лох\\S*|тварь\\S*|твар\\S*|в\\s*канав\\S*|под\\s*забор\\S*|" +
            "без\\s*мам\\S*|сирот\\S*|детдом\\S*|привет\\s*переда\\S*|привет\\s*скаж\\S*|на\\s*трасс\\S*|на\\s*панел\\S*|обосса\\S*))|" +
            "(?:(?:еб\\S*|ёб\\S*|трах\\S*|пидор\\S*|пидр\\S*|шлюх\\S*|сук\\S*|суч\\S*|мраз\\S*|хуй\\S*|хуе\\S*|хуё\\S*|хуи\\S*|" +
            "бля\\S*|сос\\S*|сдох\\S*|умер\\S*|умр\\S*|подох\\S*|конч\\S*|уеб\\S*|уёб\\S*|гандон\\S*|гондон\\S*|" +
            "шмар\\S*|шалав\\S*|даун\\S*|чмо\\S*|лох\\S*|тварь\\S*|твар\\S*|в\\s*канав\\S*|под\\s*забор\\S*|на\\s*трасс\\S*).*?" +
            "\\b(?:мам\\S*|мать|матер\\S*|мамаш\\S*|маман\\S*|матуш\\S*|батя\\S*|бат[юеи]\\S*|отц\\S*|отец|пап[ауеы]\\S*|папаш\\S*|пахан\\S*|" +
            "сестр\\S*|брат\\S*|родн\\S*|семь\\S*|дед\\S*|бабк\\S*|бабуш\\S*|родител\\S*|отчим\\S*|мачех\\S*|предк\\S*)\\b)|" +
            "(?:\\b(?:mq|мкью|мкю|эмкью|мать\\s*ебал|маму\\s*ебал|ебал\\s*мать|ебал\\s*маму|мать\\s*в\\s*канаве|без\\s*матери|" +
            "сын\\s*шлюхи|сын\\s*шалавы|сын\\s*бляди|сын\\s*собаки|сын\\s*говна|сын\\s*дерьма|сын\\s*фермера|безмамн\\S*)\\b)",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
    );

    private static final Pattern INSULT_HUMILIATION_THREAT_61 = Pattern.compile(
            "\\b(?:" +
            "даун\\S*|еблан\\S*|ебанат\\S*|ебан\\S*|ебуч\\S*|ебобо\\S*|пидор\\S*|пидр\\S*|пидарас\\S*|педик\\S*|педрил\\S*|" +
            "хуесос\\S*|хуисос\\S*|хуйло\\S*|хуил\\S*|хуеплет\\S*|хуеплёт\\S*|хуемраз\\S*|" +
            "уеб\\S*|уёб\\S*|уебок\\S*|уёбок\\S*|уебан\\S*|уебищ\\S*|уёбищ\\S*|" +
            "шлюх\\S*|шалав\\S*|шмар\\S*|бляд\\S*|блят\\S*|мраз\\S*|тварь\\S*|твар\\S*|" +
            "выбляд\\S*|выродок\\S*|гандон\\S*|гондон\\S*|чмо\\S*|чмошник\\S*|чмыр\\S*|чмоня\\S*|" +
            "долбоеб\\S*|долбоёб\\S*|долбаеб\\S*|долбаёб\\S*|дебил\\S*|дегенерат\\S*|имбецил\\S*|аутист\\S*|шизик\\S*|даунич\\S*|" +
            "кретин\\S*|идиот\\S*|придурок\\S*|придур\\S*|мудак\\S*|мудил\\S*|мудозвон\\S*|мудачь\\S*|" +
            "сучар\\S*|сук[аи]\\b|сучк\\S*|псина\\S*|шавка\\S*|чушк\\S*|чухан\\S*|петух\\S*|петушар\\S*|кукарек\\S*|" +
            "гавноед\\S*|говноед\\S*|хуеглот\\S*|пиздобол\\S*|пиздабол\\S*|залуп\\S*|конч\\S*|кончен\\S*|" +
            "опущен\\S*|терпил\\S*|соси\\S*|отсос\\S*|хуй\\s*соси|пнх\\b|на\\s*хуй\\S*|нахуй\\S*|" +
            "(?:пош[её]л\\S*|пошла|пошли|иди\\S*|вали\\S*|катись\\S*|сходи\\S*|уйди\\S*|съеб\\S*|сьеб\\S*)\\s+(?:ты\\s+|вы\\s+)?(?:на\\s*хуй\\S*|нахуй\\S*|на\\s*хер\\S*|нахер\\S*)|" +
            "(?:на\\s*хуй\\S*|нахуй\\S*|на\\s*хер\\S*|нахер\\S*)\\s+(?:пош[её]л\\S*|пошла|пошли|иди\\S*|вали\\S*|катись\\S*|сходи\\S*)|" +
            "нищ\\S*|нищеброд\\S*|бездар\\S*|клоун\\S*|лох\\S*|лошар\\S*|бомж\\S*|слит\\S*|попущ\\S*|попущен\\S*|" +
            "обоссан\\S*|обосран\\S*|беспомощ\\S*|жалк\\S*|позор\\S*|слабак\\S*|слаб\\S*|рак\\b|ракал\\S*|криворук\\S*|" +
            "подсос\\S*|шестерк\\S*|шестёрк\\S*|раб\\b|рабыня\\S*|собака\\s*сутулая|черт\\b|чёрт\\b|чертил\\S*|чепух\\S*|чепушил\\S*|" +
            "свин\\S*|свинья\\S*|животное\\b|обезьян\\S*|макак\\S*|осел\\b|осёл\\b|баран\\b|тупиц\\S*|тупорыл\\S*|тупоголов\\S*|" +
            "гнид\\S*|падаль\\S*|отброс\\S*|мусор\\b|биомусор\\S*|недоразви\\S*|умственно\\s*отстал\\S*|" +
            "сдохни\\S*|подохни\\S*|убью\\S*|убить\\s*тебя|вырежу\\S*|зарежу\\S*|вскройся\\S*|убейся\\S*|выпили\\S*|" +
            "найду\\s*тебя|вычислю\\S*|по\\s*айпи\\s*вычислю|жди\\s*докс\\S*|задокс\\S*|доксн\\S*|доксом\\S*|" +
            "сватн\\S*|засват\\S*|жди\\s*сват\\S*|сватом\\S*|деанон\\S*|задеанон\\S*|взломаю\\S*|снесу\\s*тебе|" +
            "ебало\\s*разобью|разобью\\s*ебало|зубы\\s*выбью|ноги\\s*переломаю|голову\\s*отрежу|повесься\\S*|захлебнись\\S*" +
            ")\\b",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
    );

    private static final Pattern CHAT_MSG_PATTERN = Pattern.compile(
            "^(?:\\[\\d{2}:\\d{2}:\\d{2}\\]\\s*)?(?:\\[[^\\]]+\\]\\s*)*(?:[^⇨»:\\n]{0,40}?\\s)?(~?[" + NICK_CHARS + "]{2,24})(?:\\s+(?:\\[[^\\]]+\\]|#[^\\s⇨»:\\[\\]]+|[^\\sA-Za-zА-Яа-яЁё0-9_⇨»:]))*\\s*(?:⇨|»|:)\\s*(.+)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
    );

    private static final Pattern REALNAME_PATTERN = Pattern.compile(
            "^>?\\s*~?([" + NICK_CHARS + "]+)\\s+является\\s+([" + NICK_CHARS + "]+)",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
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

    static String formatDurationRussian(long totalMs) {
        long totalMinutes = Math.max(0L, totalMs / 60_000L);
        long hours = totalMinutes / 60L;
        long mins = totalMinutes % 60L;
        return hours + "ч " + mins + "м";
    }

    static void ensureStatsPeriodCurrent() {
        LocalDate today = LocalDate.now();
        String dayStr = today.toString();
        WeekFields wf = WeekFields.ISO;
        int weekYear = today.get(wf.weekBasedYear());
        int weekNum = today.get(wf.weekOfWeekBasedYear());
        String weekStr = weekYear + "-W" + String.format("%02d", weekNum);

        boolean changed = false;
        if (!dayStr.equals(config.statsDayKey)) {
            config.statsDayKey = dayStr;
            config.dailyMutes = 0;
            config.dailyBans = 0;
            config.dailyChecks = 0;
            config.dailyPlaytimeMs = 0L;
            changed = true;
        }
        if (!weekStr.equals(config.statsWeekKey)) {
            config.statsWeekKey = weekStr;
            config.weeklyMutes = 0;
            config.weeklyBans = 0;
            config.weeklyChecks = 0;
            config.weeklyPlaytimeMs = 0L;
            changed = true;
        }
        if (changed) {
            saveConfig();
        }
    }

    @Override
    public void onInitializeClient() {
        loadConfig();
        ensureStatsPeriodCurrent();
        DatabaseManager.verifySavedNickAsync();
        nextAutoDbSyncMs = System.currentTimeMillis() + 300_000L;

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
        registerCommandValidator();
        registerChatListener();
        registerTickListener();
        registerHudRenderer();
    }

    private void registerCommandValidator() {
        ClientSendMessageEvents.ALLOW_COMMAND.register(command -> {
            if (!DatabaseManager.isAuthorized()) return true;

            String trimmed = command.trim();
            if (trimmed.isEmpty()) return true;

            String[] parts = trimmed.split("\\s+");
            String rootCmd = parts[0].toLowerCase(Locale.ROOT);

            boolean isPunishCmd = rootCmd.equals("ban") || rootCmd.equals("tempban")
                    || rootCmd.equals("mute") || rootCmd.equals("tempmute")
                    || rootCmd.equals("kick") || rootCmd.equals("warn");

            if (!isPunishCmd || parts.length < 2) {
                return true;
            }

            long now = System.currentTimeMillis();
            if (trimmed.equalsIgnoreCase(lastBypassedCommand) && (now - lastBypassPromptMs) <= 5000L) {
                lastBypassedCommand = "";
                trackManualCommandStat(rootCmd);
                return true;
            }

            String targetNick = parts[1];
            if (DatabaseManager.isHelper(targetNick)) {
                lastBypassedCommand = trimmed;
                lastBypassPromptMs = now;
                info("§c[Валидатор] §7Игрок §e" + targetNick + " §7числится в базе хелперов! Отправь команду повторно в течение 5 сек., если уверен.");
                return false;
            }

            String reasonPart = String.join(" ", Arrays.copyOfRange(parts, 2, parts.length));
            Matcher ruleM = RULE_NUMBER_EXTRACT.matcher(reasonPart);
            while (ruleM.find()) {
                String ruleNum = ruleM.group(1);
                if (!VALID_SERVER_RULES.contains(ruleNum)) {
                    lastBypassedCommand = trimmed;
                    lastBypassPromptMs = now;
                    info("§c[Валидатор] §7Пункт правил §c" + ruleNum + " §7не найден в регламенте! Исправь или отправь команду повторно в течение 5 сек.");
                    return false;
                }
            }

            trackManualCommandStat(rootCmd);
            return true;
        });
    }

    private static void trackManualCommandStat(String rootCmd) {
        ensureStatsPeriodCurrent();
        if (rootCmd.equals("ban") || rootCmd.equals("tempban")) {
            config.dailyBans++;
            config.weeklyBans++;
            saveConfig();
        } else if (rootCmd.equals("mute") || rootCmd.equals("tempmute")) {
            config.dailyMutes++;
            config.weeklyMutes++;
            saveConfig();
        }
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
                            if (e.punished) {
                                String byStr = e.punishedBy.isEmpty() ? "" : " (" + e.punishedBy + ")";
                                MutableText line = Text.literal("§8[" + e.time + "] §7[" + e.rule + "] " + e.nick + ": " + e.snippet + " §8[Выдано" + byStr + "]");
                                MinecraftClient.getInstance().player.sendMessage(line, false);
                            } else {
                                MutableText line = Text.literal("§8[" + e.time + "] §c[" + e.rule + "] §e" + e.nick + "§7: §f" + e.snippet + " §a[/" + e.suggestedCmd + "]");
                                line = withSuggestCommand(line, "/" + e.suggestedCmd);
                                MinecraftClient.getInstance().player.sendMessage(line, false);
                            }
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

            dispatcher.register(ClientCommandManager.literal("note")
                    .then(ClientCommandManager.literal("add")
                            .then(ClientCommandManager.argument("nick", StringArgumentType.word())
                                    .then(ClientCommandManager.argument("text", StringArgumentType.greedyString())
                                            .executes(ctx -> {
                                                if (!DatabaseManager.isAuthorized()) {
                                                    info("§cДоступ запрещён.");
                                                    return 0;
                                                }
                                                String nick = StringArgumentType.getString(ctx, "nick");
                                                String text = StringArgumentType.getString(ctx, "text");
                                                String author = config.myNick.isBlank() ? "Helper" : config.myNick;
                                                DatabaseManager.saveSharedNoteAsync(nick, text, author).thenAccept(ok ->
                                                        MinecraftClient.getInstance().execute(() ->
                                                                info(ok ? "§aОбщая заметка для §e" + nick + " §aсохранена и видна всем модераторам."
                                                                        : "§eЗаметка сохранена локально (ошибка отправки в общую БД).")));
                                                return 1;
                                            }))))
                    .then(ClientCommandManager.literal("del")
                            .then(ClientCommandManager.argument("nick", StringArgumentType.word())
                                    .executes(ctx -> {
                                        if (!DatabaseManager.isAuthorized()) {
                                            info("§cДоступ запрещён.");
                                            return 0;
                                        }
                                        String nick = StringArgumentType.getString(ctx, "nick");
                                        DatabaseManager.deleteSharedNoteAsync(nick).thenAccept(ok ->
                                                MinecraftClient.getInstance().execute(() ->
                                                        info("§aЗаметка по игроку §e" + nick + " §aудалена.")));
                                        return 1;
                                    })))
                    .then(ClientCommandManager.literal("get")
                            .then(ClientCommandManager.argument("nick", StringArgumentType.word())
                                    .executes(ctx -> {
                                        String nick = StringArgumentType.getString(ctx, "nick");
                                        DatabaseManager.PlayerNote note = DatabaseManager.getNote(nick);
                                        if (note == null) {
                                            info("Заметок по игроку §e" + nick + " §7нет.");
                                        } else {
                                            info("§6[Заметка] §e" + note.nick() + "§7: §f" + note.text() + " §8(от " + note.author() + ", " + note.updatedAt() + ")");
                                        }
                                        return 1;
                                    })))
                    .then(ClientCommandManager.literal("list")
                            .executes(ctx -> {
                                Collection<DatabaseManager.PlayerNote> notes = DatabaseManager.getAllNotesSnapshot();
                                if (notes.isEmpty()) {
                                    info("Общая база заметок пуста.");
                                    return 1;
                                }
                                info("§6Общие заметки по игрокам (" + notes.size() + ")§7:");
                                for (DatabaseManager.PlayerNote n : notes) {
                                    info("§e" + n.nick() + "§7: §f" + n.text() + " §8(" + n.author() + ")");
                                }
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
                    .then(ClientCommandManager.literal("autodon")
                            .executes(ctx -> {
                                config.autoPunishDonators = !config.autoPunishDonators;
                                saveConfig();
                                info("Авто-наказания донатерам (эксп.): " + (config.autoPunishDonators ? "§aВКЛ" : "§cВЫКЛ"));
                                return 1;
                            }))
                    .then(ClientCommandManager.literal("radar")
                            .executes(ctx -> {
                                config.cheatRadarEnabled = !config.cheatRadarEnabled;
                                saveConfig();
                                info("Чит-радар над игроками: " + (config.cheatRadarEnabled ? "§aВКЛ" : "§cВЫКЛ"));
                                return 1;
                            }))
                    .then(ClientCommandManager.literal("refresh")
                            .executes(ctx -> {
                                info("Синхронизация списка хелперов и заметок...");
                                DatabaseManager.syncAllAsync().thenRun(() ->
                                        MinecraftClient.getInstance().execute(() ->
                                                info("§aБаза обновлена! Хелперов: §e" + DatabaseManager.getHelpersSnapshot().size()
                                                        + "§a, заметок: §e" + DatabaseManager.getAllNotesSnapshot().size())));
                                return 1;
                            }))
                    .then(ClientCommandManager.literal("stats")
                            .executes(ctx -> {
                                ensureStatsPeriodCurrent();
                                info("§6Статистика за день: §b" + formatDurationRussian(config.dailyPlaytimeMs)
                                        + " §7| Баны: §c" + config.dailyBans
                                        + " §7| Муты: §e" + config.dailyMutes
                                        + " §7| Проверки: §a" + config.dailyChecks);
                                info("§6Статистика за неделю: §b" + formatDurationRussian(config.weeklyPlaytimeMs)
                                        + " §7| Баны: §c" + config.weeklyBans
                                        + " §7| Муты: §e" + config.weeklyMutes
                                        + " §7| Проверки: §a" + config.weeklyChecks);
                                return 1;
                            }))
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
                                        + " §7| Авто-Дон: " + (config.autoPunishDonators ? "§aВКЛ" : "§cВЫКЛ")
                                        + " §7| Радар: " + (config.cheatRadarEnabled ? "§aВКЛ" : "§cВЫКЛ"));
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
            if (client.player == null || client.world == null) {
                lastPlaytimeTickMs = 0;
                return;
            }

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

            ensureStatsPeriodCurrent();
            if (lastPlaytimeTickMs > 0) {
                long delta = now - lastPlaytimeTickMs;
                if (delta > 0 && delta < 5000L) {
                    config.dailyPlaytimeMs += delta;
                    config.weeklyPlaytimeMs += delta;
                    unsavedPlaytimeMs += delta;
                    if (unsavedPlaytimeMs >= 30_000L) {
                        unsavedPlaytimeMs = 0L;
                        saveConfig();
                    }
                }
            }
            lastPlaytimeTickMs = now;

            if (now >= nextAutoDbSyncMs) {
                nextAutoDbSyncMs = now + 300_000L;
                DatabaseManager.syncAllAsync();
            }

            if (config.cheatRadarEnabled) {
                tickCheatRadar(client, now);
            }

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

            // Таймаут ожидания 2-й строки причины авто-донатора в чате
            if (pendingChatDonatorHeader != null && now >= pendingChatDonatorHeader.deadlineMs) {
                PendingChatDonatorHeader h = pendingChatDonatorHeader;
                pendingChatDonatorHeader = null;
                startDonatorHistVerification(h.donatorNick, h.victimNick, h.actionType, null, "авто-чат: без причины", h.targetPort, now);
            }

            // Завершение специальных проверок (5.8 /hist, 5.10 /doninfo, 5.9 /banlist)
            if (pendingSpecialDonatorCheck != null && now >= pendingSpecialDonatorCheck.deadlineMs) {
                finalizeSpecialDonatorCheck(now);
            }

            // Завершение проверки /hist <донатер> перед выдачей наказания
            if (pendingDonatorHistVerify != null && now >= pendingDonatorHistVerify.deadlineMs) {
                finalizeDonatorHistVerify();
            }

            if (pendingShistVerify != null && now >= pendingShistVerify.deadlineMs) {
                finalizeShistVerify(now);
            }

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

    private void tickCheatRadar(MinecraftClient client, long now) {
        if (client.world == null || client.player == null) return;

        for (PlayerEntity target : client.world.getPlayers()) {
            if (target == client.player || target.isSpectator()) continue;

            UUID id = target.getUuid();
            CheatRadarProfile prof = radarProfiles.computeIfAbsent(id, k -> new CheatRadarProfile());
            prof.name = target.getName().getString();
            prof.lastUpdatedMs = now;

            if (target.age % 20 == 0) {
                prof.reachSuspicion = Math.max(0, prof.reachSuspicion - 2);
                prof.hitboxSuspicion = Math.max(0, prof.hitboxSuspicion - 2);
                prof.killauraSuspicion = Math.max(0, prof.killauraSuspicion - 2);
                prof.akbSuspicion = Math.max(0, prof.akbSuspicion - 2);
                prof.criticalsSuspicion = Math.max(0, prof.criticalsSuspicion - 2);
                prof.autoTotemSuspicion = Math.max(0, prof.autoTotemSuspicion - 2);
                prof.noSlowSuspicion = Math.max(0, prof.noSlowSuspicion - 2);
                prof.speedSuspicion = Math.max(0, prof.speedSuspicion - 2);
                prof.scaffoldSuspicion = Math.max(0, prof.scaffoldSuspicion - 2);
            }

            Vec3d curPos = new Vec3d(target.getX(), target.getY(), target.getZ());
            double horizMove = 0.0;
            if (prof.lastPos != null) {
                horizMove = Math.hypot(curPos.x - prof.lastPos.x, curPos.z - prof.lastPos.z);
            }
            prof.lastPos = curPos;

            float yaw = target.getYaw();
            float pitch = target.getPitch();
            float yawDelta = Math.abs(MathHelper.wrapDegrees(yaw - prof.lastYaw));

            if (target.isOnGround()) {
                prof.groundYBeforeJump = curPos.y;
                prof.maxJumpYInAir = curPos.y;
                prof.wasOnGround = true;
            } else {
                if (prof.wasOnGround) {
                    prof.wasOnGround = false;
                }
                if (curPos.y > prof.maxJumpYInAir) {
                    prof.maxJumpYInAir = curPos.y;
                }
            }

            var offhandStack = target.getOffHandStack();
            boolean hasTotemNow = !offhandStack.isEmpty()
                    && offhandStack.isOf(net.minecraft.item.Items.TOTEM_OF_UNDYING);
            if (prof.hadOffhandItem && offhandStack.isEmpty()) {
                prof.offhandLostMs = now;
            } else if (!prof.hadOffhandItem && hasTotemNow && (now - prof.offhandLostMs) <= 150L) {
                if (target.isSprinting() || target.handSwinging || horizMove > 0.12) {
                    prof.autoTotemSuspicion = Math.min(99, prof.autoTotemSuspicion + 28);
                }
            }
            prof.hadOffhandItem = !offhandStack.isEmpty();

            if (target.isUsingItem() && target.getItemUseTime() > 4 && target.isOnGround() && target.hurtTime == 0) {
                if (horizMove > 0.235) {
                    prof.noSlowSuspicion = Math.min(99, prof.noSlowSuspicion + 8);
                }
            }

            if (target.isOnGround() && !target.isGliding() && target.hurtTime == 0 && horizMove < 1.5) {
                int speedAmp = 0;
                var speedEffect = target.getStatusEffect(net.minecraft.entity.effect.StatusEffects.SPEED);
                if (speedEffect != null) {
                    speedAmp = speedEffect.getAmplifier() + 1;
                }
                double maxLegitGroundSpeed = 0.31 + (speedAmp * 0.065);
                if (horizMove > maxLegitGroundSpeed) {
                    prof.speedSuspicion = Math.min(99, prof.speedSuspicion + 9);
                }
            }

            if (target.handSwinging && target.handSwingTicks == 1) {
                prof.lastSwingMs = now;

                if (pitch > 68.0f && horizMove > 0.21 && !target.isSneaking()) {
                    prof.scaffoldSuspicion = Math.min(99, prof.scaffoldSuspicion + 14);
                }

                PlayerEntity nearestVictim = null;
                double nearestDist = 99.0;
                for (PlayerEntity other : client.world.getPlayers()) {
                    if (other == target || other.isSpectator()) continue;
                    double d = target.distanceTo(other);
                    if (d < nearestDist) {
                        nearestDist = d;
                        nearestVictim = other;
                    }
                }

                if (nearestVictim != null && nearestDist <= 6.2) {
                    Vec3d eyePos = target.getEyePos();
                    Vec3d targetCenter = nearestVictim.getBoundingBox().getCenter();
                    Vec3d toTarget = targetCenter.subtract(eyePos).normalize();
                    Vec3d lookVec = target.getRotationVec(1.0f).normalize();
                    double dot = MathHelper.clamp(lookVec.dotProduct(toTarget), -1.0, 1.0);
                    double angleDeg = Math.toDegrees(Math.acos(dot));

                    if (yawDelta > 65.0f && angleDeg < 18.0) {
                        prof.killauraSuspicion = Math.min(99, prof.killauraSuspicion + 18);
                    }
                    if (angleDeg > 52.0 && nearestDist < 4.5) {
                        prof.killauraSuspicion = Math.min(99, prof.killauraSuspicion + 15);
                        prof.hitboxSuspicion = Math.min(99, prof.hitboxSuspicion + 14);
                    } else if (angleDeg > 28.0 && angleDeg <= 52.0 && nearestDist < 4.2) {
                        prof.hitboxSuspicion = Math.min(99, prof.hitboxSuspicion + 10);
                    }

                    if (nearestDist > 3.35 && nearestDist <= 5.8 && angleDeg < 35.0) {
                        prof.reachSuspicion = Math.min(99, prof.reachSuspicion + (nearestDist > 3.8 ? 18 : 11));
                    }

                    double jumpHeight = prof.maxJumpYInAir - prof.groundYBeforeJump;
                    if (!target.isOnGround() && target.getVelocity().y < 0 && jumpHeight > 0.02 && jumpHeight < 0.28) {
                        prof.criticalsSuspicion = Math.min(99, prof.criticalsSuspicion + 16);
                    }
                }
            }

            if (target.hurtTime == 9 && prof.lastHurtTime < 9) {
                prof.lastHurtMs = now;
                prof.hurtKnockbackEvaluated = false;
            } else if (!prof.hurtKnockbackEvaluated && (now - prof.lastHurtMs) >= 120L) {
                prof.hurtKnockbackEvaluated = true;
                Vec3d curVel = target.getVelocity();
                double horizSpeed = Math.hypot(curVel.x, curVel.z);
                if (target.isOnGround() && horizSpeed < 0.045) {
                    prof.akbSuspicion = Math.min(99, prof.akbSuspicion + 16);
                }
            }

            prof.lastYaw = yaw;
            prof.lastPitch = pitch;
            prof.lastHurtTime = target.hurtTime;
        }

        radarProfiles.entrySet().removeIf(e -> (now - e.getValue().lastUpdatedMs) > 15_000L);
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

    private static Field cachedChatMessagesField = null;
    private static boolean chatFieldSearched = false;

    private void checkCompactChatHudSpam(MinecraftClient client, long now) {
        if (!config.enabled || client.inGameHud == null || client.inGameHud.getChatHud() == null) {
            return;
        }
        var chatHud = client.inGameHud.getChatHud();

        try {
            if (!chatFieldSearched) {
                chatFieldSearched = true;
                for (Field f : chatHud.getClass().getDeclaredFields()) {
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

            markAlreadyPunishedInQq(raw);

            Matcher joinM = JOIN_MSG_PATTERN.matcher(raw);
            if (joinM.find()) {
                notifyNoteIfPresent(joinM.group(1), now);
            }

            if (activeCheck != null && activeCheck.playerOffline && !activeCheck.twoMinPromptTriggered) {
                if (handleSeenResponseForCheck(raw, now)) {
                    return;
                }
            }

            if (!config.enabled) return;

            if (pendingShistVerify != null) {
                if (handleShistVerifyChatLine(raw, now)) {
                    return;
                }
            }

            // 1. Обработка ответа /hist <донатер> перед выдачей наказания
            if (pendingDonatorHistVerify != null) {
                if (handleDonatorHistVerifyChatLine(raw, now)) {
                    return;
                }
            }

            // 2. Обработка ответов на специальные проверки авто-донатора (5.8 /hist, 5.10 /doninfo, 5.9 /banlist)
            if (pendingSpecialDonatorCheck != null) {
                if (handleSpecialDonatorChatResponse(raw, now)) {
                    return;
                }
            }

            // 3. Экспериментальная авто-выдача наказаний донатерам из сообщений чата и листов
            if (config.autoPunishDonators) {
                if (tryHandleIncomingChatOrListDonatorPunish(raw, now)) {
                    return;
                }
            }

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
                notifyNoteIfPresent(lastScannedAltsTarget, now);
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

                notifyNoteIfPresent(sender, now);

                if (!DatabaseManager.isHelper(sender) && !sender.equalsIgnoreCase(config.myNick)) {
                    scanChatForLogOnly(sender, content, now);
                }
            }
        });
    }

    // --- Экспериментальная логика авто-проверки и наказания донатеров (чат + листы + /doninfo + /hist) ---

    private boolean isAutoDonatorAlreadyHandledRecently(String donatorNick, String victimNick, long now) {
        String key = donatorNick.toLowerCase(Locale.ROOT) + "|" + victimNick.toLowerCase(Locale.ROOT);
        Long ts = recentAutoDonatorHandledMs.get(key);
        return ts != null && (now - ts) < 15_000L;
    }

    private void markAutoDonatorHandled(String donatorNick, String victimNick, long now) {
        String key = donatorNick.toLowerCase(Locale.ROOT) + "|" + victimNick.toLowerCase(Locale.ROOT);
        recentAutoDonatorHandledMs.put(key, now);
        recentAutoDonatorHandledMs.entrySet().removeIf(e -> (now - e.getValue()) > 30_000L);
    }

    private boolean tryHandleIncomingChatOrListDonatorPunish(String raw, long now) {
        // --- ЗАЩИТА: не парсим строки чужого /hist как /banlist ---
        if (HIST_OWNER_HEADER_PATTERN.matcher(raw).find()) {
            ignoreListParsingUntilMs = now + 1500L;
            return false;
        }
        if (now < ignoreListParsingUntilMs) {
            return false;
        }

        if (HIST_OWNER_HEADER_PATTERN.matcher(raw).find() || SHIST_OWNER_HEADER_PATTERN.matcher(raw).find()) {
            ignoreListParsingUntilMs = now + 1500L;
            return false;
        }
        if (now < ignoreListParsingUntilMs) {
            return false;
        }

        String port = extractServerPort(raw);

        // 1. Если ждём 2-ю строку с "Причина: ..." для только что пойманного заголовка
        if (pendingChatDonatorHeader != null && now < pendingChatDonatorHeader.deadlineMs) {
            Matcher reasonOnlyM = DONATOR_REASON_PATTERN.matcher(raw);
            Matcher headerCheckM = PUNISH_HEADER_PATTERN.matcher(raw);
            if (reasonOnlyM.find() && !headerCheckM.find()) {
                PendingChatDonatorHeader h = pendingChatDonatorHeader;
                pendingChatDonatorHeader = null;
                String finalPort = port != null ? port : h.targetPort;
                String reason = cleanReasonText(reasonOnlyM.group(1));
                markAutoDonatorHandled(h.donatorNick, h.victimNick, now);
                routeDonatorPunishmentWithSpecialChecks(h.donatorNick, h.victimNick, h.actionType, reason, finalPort, now);
                return true;
            }
        }

        // 2. Поиск стандартного объявления в чате "<victim> был забанен/замучен/кикнут/предупреждён <Роль> <donator>"
        Matcher headerM = PUNISH_HEADER_PATTERN.matcher(raw);
        if (headerM.find()) {
            String victimNick = headerM.group(1).trim();
            DonatorActionType actionType = DonatorActionType.fromRussianVerb(headerM.group(2));
            String issuerRole = headerM.group(3).toLowerCase(Locale.ROOT);
            String issuerNick = headerM.group(4).trim();

            if (isStaffRole(issuerRole)
                    || DatabaseManager.isHelper(issuerNick)
                    || issuerNick.equalsIgnoreCase(config.myNick)) {
                return false;
            }

            if (isAutoDonatorAlreadyHandledRecently(issuerNick, victimNick, now)) {
                return false;
            }

            Matcher inlineReasonM = DONATOR_REASON_PATTERN.matcher(raw);
            if (inlineReasonM.find()) {
                pendingChatDonatorHeader = null;
                String reason = cleanReasonText(inlineReasonM.group(1));
                markAutoDonatorHandled(issuerNick, victimNick, now);
                routeDonatorPunishmentWithSpecialChecks(issuerNick, victimNick, actionType, reason, port, now);
                return true;
            }

            pendingChatDonatorHeader = new PendingChatDonatorHeader(issuerNick, victimNick, actionType, port, now + 1500L);
            return true;
        }

        // 3. Поиск строк из листов наказаний (/banlist, /mutelist, /kicklist, /warnlist)
        String lower = raw.toLowerCase(Locale.ROOT);
        if (lower.contains("забанен") || lower.contains("забанил")
                || lower.contains("замучен") || lower.contains("замутил")
                || lower.contains("кикнут") || lower.contains("кикнул")
                || lower.contains("предупрежд") || lower.contains("предупредил")) {

            DonatorActionType actionType = null;
            String issuerRole = "";
            String issuerNick = null;
            String victimNick = null;
            int matchEnd = 0;

            Matcher passiveM = LIST_PASSIVE_PATTERN.matcher(raw);
            if (passiveM.find()) {
                victimNick = passiveM.group(1).trim();
                actionType = DonatorActionType.fromRussianVerb(passiveM.group(2));
                issuerRole = passiveM.group(3) != null ? passiveM.group(3).toLowerCase(Locale.ROOT) : "";
                issuerNick = passiveM.group(4).trim();
                matchEnd = passiveM.end();
            } else {
                Matcher activeM = LIST_ACTIVE_PATTERN.matcher(raw);
                if (activeM.find()) {
                    issuerRole = activeM.group(1) != null ? activeM.group(1).toLowerCase(Locale.ROOT) : "";
                    issuerNick = activeM.group(2).trim();
                    actionType = DonatorActionType.fromRussianVerb(activeM.group(3));
                    victimNick = activeM.group(4).trim();
                    matchEnd = activeM.end();
                }
            }

            if (actionType != null && issuerNick != null && !issuerNick.isEmpty() && victimNick != null) {
                if (isStaffRole(issuerRole)
                        || DatabaseManager.isHelper(issuerNick)
                        || issuerNick.equalsIgnoreCase(config.myNick)) {
                    return false;
                }

                if (isAutoDonatorAlreadyHandledRecently(issuerNick, victimNick, now)) {
                    return false;
                }

                // Не перехватываем строки, которые являются ответом на нашу же команду /hist
                if (pendingDonatorHistVerify != null || pendingSpecialDonatorCheck != null) {
                    return false;
                }

                String reason = "";
                Matcher reasonM = DONATOR_REASON_PATTERN.matcher(raw);
                if (reasonM.find()) {
                    reason = cleanReasonText(reasonM.group(1));
                } else {
                    String tail = raw.substring(matchEnd)
                            .replaceFirst("^[\\s|\\-–—:()\\[\\]]+", "")
                            .replaceFirst("[)\\]]+$", "")
                            .trim();
                    if (!tail.isEmpty()
                            && !tail.toLowerCase(Locale.ROOT).startsWith("время")
                            && !tail.toLowerCase(Locale.ROOT).startsWith("дата")
                            && !tail.toLowerCase(Locale.ROOT).startsWith("сервер")) {
                        reason = cleanReasonText(tail);
                    }
                }

                markAutoDonatorHandled(issuerNick, victimNick, now);
                String offenseDate = extractPunishDate(raw);
                boolean alreadyRevoked = lower.contains("[отменено]") || lower.contains("[истек]");

                if (reason.isEmpty()) {
                    startDonatorHistVerification(issuerNick, victimNick, actionType, null, "из листа (без причины)", port, offenseDate, alreadyRevoked, now);
                } else {
                    lastListOffenseDate = offenseDate;
                    lastListAlreadyRevoked = alreadyRevoked;
                    routeDonatorPunishmentWithSpecialChecks(issuerNick, victimNick, actionType, reason, port, now);
                    lastListOffenseDate = null;
                    lastListAlreadyRevoked = false;
                }
                return true;
            }
        }

        return false;
    }

    private void routeDonatorPunishmentWithSpecialChecks(String donatorNick, String victimNick, DonatorActionType actionType, String reason, String targetPort, long now) {
        Matcher rule512M = DONATOR_PUNISH_RULE_PATTERN.matcher(reason);
        if (rule512M.find()) {
            String issuedCode = rule512M.group();
            if (pendingShistVerify != null) return;

            String resolvedDate = (lastListOffenseDate != null && !lastListOffenseDate.isEmpty())
                    ? lastListOffenseDate
                    : LocalDate.now().format(SERVER_DATE_FMT);

            pendingShistVerify = new PendingShistVerify(
                    donatorNick,
                    victimNick,
                    actionType,
                    issuedCode,
                    targetPort,
                    resolvedDate,
                    lastListAlreadyRevoked,
                    now + 2600L
            );
            info("§e[Авто-Дон] §7Выдано §e" + issuedCode + " §7от §e" + donatorNick + " §7игроку §e" + victimNick + " §7→ проверяю §b/shist " + victimNick + "§7...");
            enqueueCommand("shist " + victimNick);
            return;
        }
        
        String lowerReason = reason.toLowerCase(Locale.ROOT).trim();

        if (actionType == DonatorActionType.BAN) {
            // 1. Причина: 5.8 / 5.8 ип / помеха / помеха в рг -> проверка /hist пострадавшего
            if (isRule58OrInterferenceReason(lowerReason)) {
                if (pendingSpecialDonatorCheck != null) return;
                pendingSpecialDonatorCheck = new PendingSpecialDonatorCheck(
                        SpecialCheckMode.HIST_58_INTERFERENCE,
                        donatorNick,
                        victimNick,
                        reason,
                        targetPort,
                        now + 2600L
                );
                info("§e[Авто-Дон] §7Бан по §e" + reason + " §7от §e" + donatorNick + "§7 → проверяю §b/hist " + victimNick + " §7(наличие /warn и /kick)...");
                enqueueCommand("hist " + victimNick);
                return;
            }

            // 2. Причина: трапер / трапки / 5.10 -> проверка доната пострадавшего через /doninfo <ник>
            if (isRule510OrTrapperReason(lowerReason)) {
                if (pendingSpecialDonatorCheck != null) return;
                pendingSpecialDonatorCheck = new PendingSpecialDonatorCheck(
                        SpecialCheckMode.DONINFO_510_TRAPPER,
                        donatorNick,
                        victimNick,
                        reason,
                        targetPort,
                        now + 2600L
                );
                info("§e[Авто-Дон] §7Бан по §e" + reason + " §7от §e" + donatorNick + "§7 → проверяю донат через §b/doninfo " + victimNick + "§7...");
                enqueueCommand("doninfo " + victimNick);
                return;
            }

            // 3. Причина: 5.9 -> открываем /banlist и проверяем порт (surv-1, surv-4, surv-5, surv-7 -> 5.12)
            if (isRule59Reason(lowerReason)) {
                if (targetPort != null) {
                    if (FORBIDDEN_59_BAN_PORTS.contains(targetPort)) {
                        startDonatorHistVerification(donatorNick, victimNick, DonatorActionType.BAN, null, "бан по 5.9 на запрещённом порту " + targetPort, targetPort, now);
                    } else {
                        info("§a[Авто-Дон] §7Бан по 5.9 выдан на разрешённом порту §b" + targetPort + "§7.");
                    }
                    return;
                }

                if (pendingSpecialDonatorCheck != null) return;
                pendingSpecialDonatorCheck = new PendingSpecialDonatorCheck(
                        SpecialCheckMode.BANLIST_59_PORT,
                        donatorNick,
                        victimNick,
                        reason,
                        null,
                        now + 2800L
                );
                info("§e[Авто-Дон] §7Бан по §e5.9 §7от §e" + donatorNick + "§7 → проверяю порт в §b/banlist§7...");
                enqueueCommand("banlist");
                return;
            }
        }

        // Стандартная проверка всех остальных причин и запрещённых пунктов правил
        evaluateDonatorReasonForAutoMode(donatorNick, victimNick, actionType, reason, targetPort, now);
    }

    private void evaluateDonatorReasonForAutoMode(String donatorNick, String victimNick, DonatorActionType actionType, String reason, String targetPort, long now) {
        if (reason.isEmpty()) {
            startDonatorHistVerification(donatorNick, victimNick, actionType, null, "пустая причина", targetPort, now);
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
                startDonatorHistVerification(donatorNick, victimNick, actionType, null, "запрещённый пункт " + ruleNum + " для этого типа наказания", targetPort, now);
                return;
            }
        }

        if (foundAnyRuleNumber) {
            info("§a[Авто-Дон] §7Пункт правила в причине «§e" + reason + "§7» допустим — бан для §e" + donatorNick + "§7 не требуется.");
            return;
        }

        if (VALID_WORD_REASONS.matcher(reason).matches()) {
            info("§a[Авто-Дон] §7Причина «§e" + reason + "§7» корректна — бан для §e" + donatorNick + "§7 не требуется.");
            return;
        }

        startDonatorHistVerification(donatorNick, victimNick, actionType, null, "некорректная причина «" + reason + "»", targetPort, now);
    }

    private void startDonatorHistVerification(
            String donatorNick,
            String victimNick,
            DonatorActionType actionType,
            String overrideRuleWithDetails,
            String details,
            String targetPort,
            String offenseDate,
            boolean victimAlreadyRevoked,
            long now
    ) {
        if (pendingDonatorHistVerify != null) {
            return;
        }
        String resolvedDate = (offenseDate != null && !offenseDate.isEmpty())
                ? offenseDate
                : LocalDate.now().format(SERVER_DATE_FMT);

        pendingDonatorHistVerify = new PendingDonatorHistVerify(
                donatorNick,
                victimNick,
                actionType,
                overrideRuleWithDetails,
                details,
                targetPort,
                resolvedDate,
                victimAlreadyRevoked,
                now + 2600L
        );
        info("§e[Авто-Дон] §7Проверяю §b/hist " + donatorNick + " §7(ищу §e" + actionType.ruleCode + "§7 за §e" + resolvedDate + "§7)...");
        enqueueCommand("hist " + donatorNick);
    }

    private boolean handleShistVerifyChatLine(String raw, long now) {
        PendingShistVerify s = pendingShistVerify;
        if (s == null) return false;

        String lower = raw.toLowerCase(Locale.ROOT);
        String victimLower = s.victimNick.toLowerCase(Locale.ROOT);

        Matcher headerM = SHIST_OWNER_HEADER_PATTERN.matcher(raw);
        if (headerM.find()) {
            ignoreListParsingUntilMs = now + 1500L;
            if (headerM.group(1).equalsIgnoreCase(s.victimNick)) {
                s.headerSeen = true;
                s.deadlineMs = now + 850L;
            }
            return true;
        }

        if (s.headerSeen || lower.contains("выданных игроком " + victimLower)) {
            ignoreListParsingUntilMs = now + 1200L;
            s.deadlineMs = now + 750L;

            // Ищем строки наказаний, которые выдал victimNick
            DonatorActionType victimIssuedAction = null;
            Matcher passiveM = LIST_PASSIVE_PATTERN.matcher(raw);
            if (passiveM.find() && passiveM.group(4).equalsIgnoreCase(s.victimNick)) {
                victimIssuedAction = DonatorActionType.fromRussianVerb(passiveM.group(2));
            } else {
                Matcher activeM = LIST_ACTIVE_PATTERN.matcher(raw);
                if (activeM.find() && activeM.group(2).equalsIgnoreCase(s.victimNick)) {
                    victimIssuedAction = DonatorActionType.fromRussianVerb(activeM.group(3));
                }
            }

            if (victimIssuedAction == null) {
                return true;
            }

            // Смотрим только актуальные записи за день нарушения или за сегодня
            String todayStr = LocalDate.now().format(SERVER_DATE_FMT);
            Matcher dateM = PUNISH_DATE_PATTERN.matcher(raw);
            if (dateM.find()) {
                String entryDate = dateM.group(1);
                if (!entryDate.equals(s.offenseDate) && !entryDate.equals(todayStr)) {
                    return true;
                }
            }

            // Извлекаем причину, которую указал victimNick
            String victimReason = "";
            Matcher reasonM = Pattern.compile("по\\s+причине:\\s*'([^']*)'", Pattern.CASE_INSENSITIVE).matcher(raw);
            if (reasonM.find()) {
                victimReason = cleanReasonText(reasonM.group(1));
            } else {
                Matcher altReasonM = DONATOR_REASON_PATTERN.matcher(raw);
                if (altReasonM.find()) {
                    victimReason = cleanReasonText(altReasonM.group(1));
                }
            }

            // Если причина написана словами (например, "оск", "флуд", "помеха", "трапер") — просим проверить вручную
            if (!victimReason.isEmpty()
                    && !RULE_NUMBER_EXTRACT.matcher(victimReason).find()
                    && VALID_WORD_REASONS.matcher(victimReason).matches()) {
                s.foundWordReasonManual = true;
                s.manualWordReasonSnippet = victimReason;
                return true;
            }

            // Проверяем, нарушил ли сам victimNick правила выдачи наказания
            boolean victimViolated = false;
            if (victimReason.isEmpty() || victimReason.equalsIgnoreCase("Причина не указана!")) {
                victimViolated = true;
            } else if (hasRuleViolationTextOnly(victimReason)) {
                victimViolated = true;
            } else {
                Matcher rm = RULE_NUMBER_EXTRACT.matcher(victimReason);
                boolean hasRuleNum = false;
                while (rm.find()) {
                    hasRuleNum = true;
                    if (victimIssuedAction.forbiddenRules.contains(rm.group(1))) {
                        victimViolated = true;
                        break;
                    }
                }
                if (!hasRuleNum) {
                    // Написан бред / не правило и не корректная словесная причина (например "гей", "123")
                    victimViolated = true;
                }
            }

            if (victimViolated) {
                // Сверяем, правильный ли пункт (5.12 / 5.13 / 5.14 / 5.15) выдал донатер за это действие
                if (victimIssuedAction.ruleCode.equals(s.issuedRule512_515)) {
                    s.foundValidAutoCase = true;
                } else {
                    s.mismatchDetails = "игрок выдал " + victimIssuedAction.name() + " (нужно " + victimIssuedAction.ruleCode + ", а выдано " + s.issuedRule512_515 + ")";
                }
            } else {
                s.mismatchDetails = "наказание в /shist " + s.victimNick + " («" + victimReason + "») было корректным";
            }
            return true;
        }

        return false;
    }

    private void finalizeShistVerify(long now) {
        PendingShistVerify s = pendingShistVerify;
        pendingShistVerify = null;
        if (s == null) return;

        if (s.foundWordReasonManual) {
            info("§e[Авто-Дон] §7У §e" + s.victimNick + " §7в /shist причина указана словами («§f" + s.manualWordReasonSnippet + "§7») — проверьте вручную!");
            return;
        }

        if (s.foundValidAutoCase) {
            info("§a[Авто-Дон] §7По /shist §e" + s.victimNick + " §7действительно нарушил — §e" + s.donatorNick + " §7выдал §e" + s.issuedRule512_515 + " §7корректно.");
            return;
        }

        String details = (s.mismatchDetails != null)
                ? s.mismatchDetails
                : "в /shist " + s.victimNick + " не найдено некорректных выдач за " + s.offenseDate;

        startDonatorHistVerification(
                s.donatorNick,
                s.victimNick,
                s.actionType,
                null,
                details,
                s.targetPort,
                s.offenseDate,
                s.victimAlreadyRevoked,
                now
        );
    }

    private static boolean hasRuleViolationTextOnly(String text) {
        return CHEAT_CONFESSION_51.matcher(text).find()
                || FAMILY_INSULT_63.matcher(text).find()
                || isStaffInsult(text)
                || PROMO_MC_SERVER_75.matcher(text).find()
                || PROMO_TG_DC_74.matcher(text).find()
                || SERVER_INSULT_77.matcher(text).find()
                || INSULT_HUMILIATION_THREAT_61.matcher(text).find();
    }

    private boolean handleDonatorHistVerifyChatLine(String raw, long now) {
        PendingDonatorHistVerify v = pendingDonatorHistVerify;
        if (v == null) return false;

        String lower = raw.toLowerCase(Locale.ROOT);
        String donatorLower = v.donatorNick.toLowerCase(Locale.ROOT);

        Matcher histHeaderM = HIST_OWNER_HEADER_PATTERN.matcher(raw);
        if (histHeaderM.find()) {
            ignoreListParsingUntilMs = now + 1500L;
            if (histHeaderM.group(1).equalsIgnoreCase(v.donatorNick)) {
                v.headerSeen = true;
                v.deadlineMs = now + 850L;
            }
            return true;
        }

        if (v.headerSeen || lower.startsWith("- " + donatorLower + " ")) {
            ignoreListParsingUntilMs = now + 1200L;
            v.deadlineMs = now + 750L;

            // Ищем строго соответствующий пункт правила (5.12 для бана, 5.13 для мута, 5.14 для кика, 5.15 для варна)
            Pattern expectedRulePattern = Pattern.compile("(?<![\\d.])" + Pattern.quote(v.actionType.ruleCode) + "(?![\\d.])");
            if (expectedRulePattern.matcher(raw).find()) {
                boolean isActive = lower.contains("[активен]");
                String todayStr = LocalDate.now().format(SERVER_DATE_FMT);

                String entryDate = null;
                Matcher dateM = PUNISH_DATE_PATTERN.matcher(raw);
                if (dateM.find()) {
                    entryDate = dateM.group(1);
                }

                boolean isSameRecentDay = entryDate != null
                        && (entryDate.equals(v.offenseDate) || entryDate.equals(todayStr));

                // Засчитываем только если наказание СЕЙЧАС активно ИЛИ выдано сегодня / в день нарушения
                if (isActive || isSameRecentDay) {
                    v.alreadyPunished = true;
                    v.existingPunishInfo = (isActive ? "[активен] " : "[сегодня " + entryDate + "] ") + v.actionType.ruleCode;
                }
            }
            // Не завершаем проверку на первой строке — дочитываем всю страницу /hist до конца,
            // чтобы ни одна строка из /hist не попала в парсер /banlist
            return true;
        }

        return false;
    }

    private void finalizeDonatorHistVerify() {
        PendingDonatorHistVerify v = pendingDonatorHistVerify;
        pendingDonatorHistVerify = null;
        if (v == null) return;

        if (v.alreadyPunished) {
            info("§a[Авто-Дон] §7В §b/hist " + v.donatorNick + " §7найдено актуальное наказание (§e" + v.existingPunishInfo + "§7) — повторный бан отменён.");
            return;
        }

        if (v.overrideRuleWithDetails != null && !v.overrideRuleWithDetails.isEmpty()) {
            String portSuffix = (v.targetPort != null && !v.targetPort.isEmpty()) ? " server:" + v.targetPort : "";
            String banCmd = "ban " + v.donatorNick + " " + v.actionType.duration + " " + v.overrideRuleWithDetails + portSuffix;
            info("§c[Авто-Дон] §e" + v.donatorNick + " §7(" + v.details + ") → §c/" + banCmd);
            recordActionLog(v.donatorNick, v.overrideRuleWithDetails, "/" + banCmd);
            enqueueCommand(banCmd);
            if (!v.victimAlreadyRevoked) {
                enqueueRevokePunishment(v.victimNick, v.actionType, v.targetPort);
            }
        } else {
            String portSuffix = (v.targetPort != null && !v.targetPort.isEmpty()) ? " server:" + v.targetPort : "";
            String banCmd = "ban " + v.donatorNick + " " + v.actionType.duration + " " + v.actionType.ruleCode + portSuffix;
            info("§c[Авто-Дон] §e" + v.donatorNick + " §7(" + v.details + ") → §c/" + banCmd);
            recordActionLog(v.donatorNick, v.actionType.ruleCode, "/" + banCmd);
            enqueueCommand(banCmd);
            if (!v.victimAlreadyRevoked) {
                enqueueRevokePunishment(v.victimNick, v.actionType, v.targetPort);
            }
        }
    }

    private static boolean isRule58OrInterferenceReason(String lowerReason) {
        return lowerReason.matches(".*(?<![\\d.])5\\.8(?![\\d.]).*")
                || lowerReason.contains("помех");
    }

    private static boolean isRule510OrTrapperReason(String lowerReason) {
        return lowerReason.matches(".*(?<![\\d.])5\\.10(?![\\d.]).*")
                || lowerReason.contains("трапер")
                || lowerReason.contains("трапк");
    }

    private static boolean isRule59Reason(String lowerReason) {
        return lowerReason.matches(".*(?<![\\d.])5\\.9(?![\\d.]).*");
    }

    private static boolean isCreativeOrHigherRank(String rankRaw) {
        String r = rankRaw.toLowerCase(Locale.ROOT).trim();
        if (r.isEmpty() || r.contains("игрок") || r.contains("default")
                || r.contains("вип") || r.equals("vip")
                || r.contains("премиум") || r.equals("premium")
                || r.contains("нет") || r.contains("отсутствует")) {
            return false;
        }
        return true;
    }

    private boolean handleSpecialDonatorChatResponse(String raw, long now) {
        PendingSpecialDonatorCheck check = pendingSpecialDonatorCheck;
        if (check == null) return false;

        String lower = raw.toLowerCase(Locale.ROOT);
        String victimLower = check.victimNick.toLowerCase(Locale.ROOT);
        String donatorLower = check.donatorNick.toLowerCase(Locale.ROOT);

        if (check.mode == SpecialCheckMode.HIST_58_INTERFERENCE) {
            if (lower.contains("история наказаний") || lower.contains("наказания игрока")) {
                if (lower.contains(victimLower)) {
                    check.deadlineMs = now + 750L;
                }
                return true;
            }

            if (lower.contains(donatorLower) || lower.contains("5.8") || lower.contains("помех")) {
                if (lower.contains("предупрежд") || lower.contains("варн") || lower.contains("warn")) {
                    check.hasWarn = true;
                    check.deadlineMs = now + 650L;
                }
                if (lower.contains("кик") || lower.contains("kick")) {
                    check.hasKick = true;
                    check.deadlineMs = now + 650L;
                }
            }
            return false;
        }

        if (check.mode == SpecialCheckMode.DONINFO_510_TRAPPER) {
            // Парсим ответ команды /doninfo <ник>
            Matcher donLabelM = Pattern.compile(
                    "(?:Донат|Привилегия|Группа|Ранг)[:\\s]+([А-Яа-яЁёA-Za-z0-9_\\-]+)",
                    Pattern.CASE_INSENSITIVE
            ).matcher(raw);

            if (donLabelM.find()) {
                String rank = donLabelM.group(1);
                pendingSpecialDonatorCheck = null;
                if (isCreativeOrHigherRank(rank)) {
                    info("§a[Авто-Дон] §7По /doninfo у §e" + check.victimNick + " §7донат §b" + rank + " §7(Креатив и выше) — бан по 5.10/трапер разрешён.");
                } else {
                    info("§c[Авто-Дон] §7По /doninfo у §e" + check.victimNick + " §7статус §e" + rank + " §7(Игрок/Вип/Премиум) — бан запрещён!");
                    startDonatorHistVerification(check.donatorNick, check.victimNick, DonatorActionType.BAN, null, "бан 5.10/трапер (" + rank + ")", check.initialPort, now);
                }
                return true;
            }

            if (lower.contains(victimLower)) {
                if (lower.contains("не найден") || lower.contains("нет доната") || lower.contains("без доната") || lower.contains("отсутствует")) {
                    pendingSpecialDonatorCheck = null;
                    startDonatorHistVerification(check.donatorNick, check.victimNick, DonatorActionType.BAN, null, "бан 5.10/трапер (Игрок)", check.initialPort, now);
                    return true;
                }

                // Формат "<Ник> - <Донат>" или "<Донат> <Ник>"
                String[] tokens = raw.replaceAll("[\\[\\]:,»⇨\\-–—]", " ").trim().split("\\s+");
                for (int i = 0; i < tokens.length; i++) {
                    if (tokens[i].equalsIgnoreCase(check.victimNick)) {
                        String candidate = null;
                        if (i + 1 < tokens.length) {
                            candidate = tokens[i + 1];
                        } else if (i > 0 && !tokens[i - 1].equalsIgnoreCase("Игрок") && !tokens[i - 1].equalsIgnoreCase("Ник")) {
                            candidate = tokens[i - 1];
                        }
                        if (candidate != null && !candidate.isEmpty()) {
                            pendingSpecialDonatorCheck = null;
                            if (isCreativeOrHigherRank(candidate)) {
                                info("§a[Авто-Дон] §7По /doninfo у §e" + check.victimNick + " §7донат §b" + candidate + " §7— бан разрешён.");
                            } else {
                                startDonatorHistVerification(check.donatorNick, check.victimNick, DonatorActionType.BAN, null, "бан 5.10/трапер (" + candidate + ")", check.initialPort, now);
                            }
                            return true;
                        }
                    }
                }
            }
            return false;
        }

        if (check.mode == SpecialCheckMode.BANLIST_59_PORT) {
            if (lower.contains(victimLower) || lower.contains(donatorLower)) {
                String port = extractServerPort(raw);
                if (port != null) {
                    check.detectedPort59 = port;
                    finalizeSpecialDonatorCheck(now);
                    return true;
                }
                check.deadlineMs = now + 700L;
            } else if (check.detectedPort59 == null && raw.contains("surv-")) {
                String port = extractServerPort(raw);
                if (port != null) {
                    check.detectedPort59 = port;
                }
            }
            return false;
        }

        return false;
    }

    private void finalizeSpecialDonatorCheck(long now) {
        PendingSpecialDonatorCheck check = pendingSpecialDonatorCheck;
        pendingSpecialDonatorCheck = null;
        if (check == null) return;

        if (check.mode == SpecialCheckMode.HIST_58_INTERFERENCE) {
            if (check.hasWarn && check.hasKick) {
                info("§a[Авто-Дон] §7У §e" + check.victimNick + " §7в /hist найдены и /warn, и /kick от §e" + check.donatorNick + " §7— бан по §e" + check.reason + " §7корректен.");
                return;
            }

            String suffix;
            if (!check.hasWarn && !check.hasKick) {
                suffix = "5.12[не было /warn /kick]";
            } else if (!check.hasWarn) {
                suffix = "5.12[не было /warn]";
            } else {
                suffix = "5.12[не было /kick]";
            }

            startDonatorHistVerification(
                    check.donatorNick,
                    check.victimNick,
                    DonatorActionType.BAN,
                    suffix,
                    "бан по " + check.reason + " без предупреждений",
                    check.initialPort,
                    now
            );
            return;
        }

        if (check.mode == SpecialCheckMode.DONINFO_510_TRAPPER) {
            startDonatorHistVerification(check.donatorNick, check.victimNick, DonatorActionType.BAN, null, "бан 5.10/трапер (Игрок)", check.initialPort, now);
            return;
        }

        if (check.mode == SpecialCheckMode.BANLIST_59_PORT) {
            String port = check.detectedPort59;
            if (port != null && FORBIDDEN_59_BAN_PORTS.contains(port)) {
                startDonatorHistVerification(check.donatorNick, check.victimNick, DonatorActionType.BAN, null, "бан по 5.9 на запрещённом порту " + port, port, now);
            } else if (port != null) {
                info("§a[Авто-Дон] §7В /banlist бан по 5.9 выдан на разрешённом порту §b" + port + "§7.");
            } else {
                info("§7[Авто-Дон] Не удалось определить порт бана по 5.9 для §e" + check.victimNick + " §7в /banlist.");
            }
        }
    }

    private void notifyNoteIfPresent(String nick, long now) {
        if (nick == null || nick.isBlank()) return;
        DatabaseManager.PlayerNote note = DatabaseManager.getNote(nick);
        if (note == null) return;

        String key = nick.toLowerCase(Locale.ROOT);
        Long lastAlert = noteAlertCooldownMs.get(key);
        if (lastAlert != null && (now - lastAlert) < 180_000L) {
            return;
        }
        noteAlertCooldownMs.put(key, now);
        info("§6[Заметка] §e" + note.nick() + "§7: §f" + note.text() + " §8(от " + note.author() + ")");
    }

    private void markAlreadyPunishedInQq(String raw) {
        if (chatViolationLogs.isEmpty()) return;

        String victim = null;
        String staff = "";

        Matcher passiveM = LIST_PASSIVE_PATTERN.matcher(raw);
        if (passiveM.find()) {
            victim = passiveM.group(1);
            staff = passiveM.group(4) != null ? passiveM.group(4) : "";
        } else {
            Matcher activeM = LIST_ACTIVE_PATTERN.matcher(raw);
            if (activeM.find()) {
                staff = activeM.group(2) != null ? activeM.group(2) : "";
                victim = activeM.group(4);
            }
        }

        if (victim == null || victim.isEmpty()) return;

        for (ChatViolationEntry entry : chatViolationLogs) {
            if (!entry.punished && entry.nick.equalsIgnoreCase(victim)) {
                entry.punished = true;
                entry.punishedBy = staff;
            }
        }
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

    private static String normalizeAntiBypassForLogs(String input) {
        String s = input.toLowerCase(Locale.ROOT);
        s = s.replace('@', 'а')
             .replace('0', 'о')
             .replace('3', 'з')
             .replace('6', 'б')
             .replace('4', 'ч')
             .replace('$', 'с')
             .replace('1', 'и')
             .replace('a', 'а')
             .replace('e', 'е')
             .replace('o', 'о')
             .replace('p', 'р')
             .replace('c', 'с')
             .replace('y', 'у')
             .replace('x', 'х')
             .replace('k', 'к')
             .replace('m', 'м')
             .replace('t', 'т')
             .replace('h', 'н')
             .replace('b', 'в');

        s = s.replaceAll("(?<=\\b[а-яё])\\s+(?=[а-яё]\\b)", "");
        s = s.replaceAll("([а-яё])\\1{2,}", "$1$1");
        return s.replaceAll("\\s+", " ").trim();
    }

    private void scanChatForLogOnly(String nick, String msg, long now) {
        String rule = null;
        String suggestedCmd = null;

        boolean hasCompactSpamSuffix = COMPACT_CHAT_SPAM_COUNT.matcher(msg).find();
        String cleanMsg = msg.replaceAll("\\s*\\(x\\d+\\)\\s*$", "").trim();
        String antiBypassMsg = normalizeAntiBypassForLogs(cleanMsg);

        if (CHEAT_CONFESSION_51.matcher(cleanMsg).find() || CHEAT_CONFESSION_51.matcher(antiBypassMsg).find()) {
            rule = "5.1";
            suggestedCmd = "ban " + nick + " 30d 5.1[Признание] server:surv";
        } else if (FAMILY_INSULT_63.matcher(cleanMsg).find() || FAMILY_INSULT_63.matcher(antiBypassMsg).find()) {
            rule = "6.3";
            suggestedCmd = "ban " + nick + " 2d 6.3";
        } else if (isStaffInsult(cleanMsg) || isStaffInsult(antiBypassMsg)) {
            rule = "6.2";
            suggestedCmd = "ban " + nick + " 5h 6.2";
        } else if (PROMO_MC_SERVER_75.matcher(cleanMsg).find()) {
            rule = "7.5";
            suggestedCmd = "ban " + nick + " 7.5 server:surv";
        } else if (PROMO_TG_DC_74.matcher(cleanMsg).find() || PROMO_TG_DC_74.matcher(antiBypassMsg).find()) {
            rule = "7.4";
            suggestedCmd = "ban " + nick + " 2d 7.4 server:surv";
        } else if (SERVER_INSULT_77.matcher(cleanMsg).find() || SERVER_INSULT_77.matcher(antiBypassMsg).find()) {
            rule = "7.7";
            suggestedCmd = "ban " + nick + " 7.7 server:surv";
        } else if (WARP_CLAN_PROMO_98.matcher(cleanMsg).find()) {
            if (isPromo98CooldownViolation(nick, cleanMsg, now, true)) {
                rule = "9.8";
                suggestedCmd = "mute " + nick + " 30m 9.8";
            }
        } else if (BEGGING_73.matcher(cleanMsg).find() || BEGGING_73.matcher(antiBypassMsg).find()) {
            rule = "7.3";
            suggestedCmd = "mute " + nick + " 30m 7.3";
        } else if (INSULT_HUMILIATION_THREAT_61.matcher(cleanMsg).find() || INSULT_HUMILIATION_THREAT_61.matcher(antiBypassMsg).find()) {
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
            if (client.player == null || client.textRenderer == null || client.world == null) return;

            long now = System.currentTimeMillis();
            int sw = drawContext.getScaledWindowWidth();
            int sh = drawContext.getScaledWindowHeight();

            if (config.cheatRadarEnabled) {
                renderCheatRadarPlates(drawContext, client, sw, sh);
            }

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

    private static java.lang.reflect.Method cachedCameraPosMethod = null;
    private static boolean cameraPosMethodSearched = false;
    
    private static Vec3d getCameraPosition(Camera camera) {
        try {
            if (!cameraPosMethodSearched) {
                cameraPosMethodSearched = true;
                for (String name : new String[]{"getCameraPos", "getPos"}) {
                    try {
                        cachedCameraPosMethod = Camera.class.getMethod(name);
                        break;
                    } catch (NoSuchMethodException ignored) {
                    }
                }
            }
            if (cachedCameraPosMethod != null) {
                return (Vec3d) cachedCameraPosMethod.invoke(camera);
            }
        } catch (Exception ignored) {
        }
        return Vec3d.ZERO;
    }

    private void renderCheatRadarPlates(DrawContext ctx, MinecraftClient client, int sw, int sh) {
        Camera camera = client.gameRenderer.getCamera();
        if (camera == null) return;

        Vec3d camPos = getCameraPosition(camera);
        Quaternionf camRot = new Quaternionf(camera.getRotation()).conjugate();
        double fovRad = Math.toRadians(client.options.getFov().getValue());
        double focalLen = (sh / 2.0) / Math.tan(fovRad / 2.0);

        record DetectItem(String label, int score) {}

        for (PlayerEntity target : client.world.getPlayers()) {
            if (target == client.player || target.isSpectator()) continue;
            if (target.squaredDistanceTo(client.player) > 36.0 * 36.0) continue;

            CheatRadarProfile prof = radarProfiles.get(target.getUuid());
            if (prof == null || prof.getMaxScore() < 15) continue;

            Vec3d headWorld = new Vec3d(target.getX(), target.getY() + target.getHeight() + 0.65, target.getZ());
            Vec3d rel = headWorld.subtract(camPos);
            Vector3f v = new Vector3f((float) rel.x, (float) rel.y, (float) rel.z);
            camRot.transform(v);

            if (v.z >= -0.2f) continue;

            double depth = -v.z;
            int screenX = (int) (sw / 2.0 + (v.x / depth) * focalLen);
            int screenY = (int) (sh / 2.0 - (v.y / depth) * focalLen);

            if (screenX < -120 || screenX > sw + 120 || screenY < -50 || screenY > sh + 50) continue;

            List<DetectItem> items = new ArrayList<>();
            if (prof.killauraSuspicion >= 15) items.add(new DetectItem("KA:" + prof.killauraSuspicion + "%", prof.killauraSuspicion));
            if (prof.reachSuspicion >= 15) items.add(new DetectItem("Reach:" + prof.reachSuspicion + "%", prof.reachSuspicion));
            if (prof.hitboxSuspicion >= 15) items.add(new DetectItem("Hitbox:" + prof.hitboxSuspicion + "%", prof.hitboxSuspicion));
            if (prof.akbSuspicion >= 15) items.add(new DetectItem("AKB:" + prof.akbSuspicion + "%", prof.akbSuspicion));
            if (prof.criticalsSuspicion >= 15) items.add(new DetectItem("Crit:" + prof.criticalsSuspicion + "%", prof.criticalsSuspicion));
            if (prof.autoTotemSuspicion >= 15) items.add(new DetectItem("Totem:" + prof.autoTotemSuspicion + "%", prof.autoTotemSuspicion));
            if (prof.noSlowSuspicion >= 15) items.add(new DetectItem("NoSlow:" + prof.noSlowSuspicion + "%", prof.noSlowSuspicion));
            if (prof.speedSuspicion >= 15) items.add(new DetectItem("Speed:" + prof.speedSuspicion + "%", prof.speedSuspicion));
            if (prof.scaffoldSuspicion >= 15) items.add(new DetectItem("Scaffold:" + prof.scaffoldSuspicion + "%", prof.scaffoldSuspicion));

            if (items.isEmpty()) continue;

            items.sort((a, b) -> Integer.compare(b.score(), a.score()));
            List<String> topLabels = new ArrayList<>();
            for (int i = 0; i < Math.min(4, items.size()); i++) {
                topLabels.add(items.get(i).label());
            }

            String label = String.join(" | ", topLabels);
            int maxScore = prof.getMaxScore();
            int borderCol = maxScore >= 60 ? 0xFFEF4444 : (maxScore >= 35 ? 0xFFF59E0B : 0xFF38BDF8);

            int textW = client.textRenderer.getWidth(label);
            int boxW = textW + 8;
            int boxH = 13;
            int bx = screenX - boxW / 2;
            int by = screenY - boxH;

            ctx.fill(bx, by, bx + boxW, by + boxH, 0xCC0F1117);
            drawHudBorder(ctx, bx, by, boxW, boxH, borderCol);
            ctx.drawText(client.textRenderer, label, bx + 4, by + 3, 0xFFFFFFFF, false);
        }
    }

    private static void drawHudBorder(DrawContext ctx, int x, int y, int w, int h, int col) {
        ctx.fill(x, y, x + w, y + 1, col);
        ctx.fill(x, y + h - 1, x + w, y + h, col);
        ctx.fill(x, y, x + 1, y + h, col);
        ctx.fill(x + w - 1, y, x + w, y + h, col);
    }

    static void recordActionLog(String nick, String rule, String command) {
        ensureStatsPeriodCurrent();
        actionLogs.add(0, new ActionLogEntry(LocalTime.now().format(TIME_FMT), nick, rule, command));
        if (actionLogs.size() > 60) {
            actionLogs.remove(actionLogs.size() - 1);
        }

        if (rule.equals("/ww")) {
            config.dailyChecks++;
            config.weeklyChecks++;
            saveConfig();
        } else if (command.startsWith("/ban")) {
            config.dailyBans++;
            config.weeklyBans++;
            saveConfig();
        } else if (command.startsWith("/mute")) {
            config.dailyMutes++;
            config.weeklyMutes++;
            saveConfig();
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
                if (config.statsDayKey == null) config.statsDayKey = "";
                if (config.statsWeekKey == null) config.statsWeekKey = "";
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
        boolean autoPunishDonators = false;
        boolean cheatRadarEnabled = false;
        String myNick = "";
        String discordNick = "yostaaa";
        boolean waitForReason = true;
        int waitSeconds = 3;
        List<String> banned53Nicks = new ArrayList<>();

        String statsDayKey = "";
        String statsWeekKey = "";
        int dailyMutes = 0;
        int dailyBans = 0;
        int dailyChecks = 0;
        long dailyPlaytimeMs = 0L;

        int weeklyMutes = 0;
        int weeklyBans = 0;
        int weeklyChecks = 0;
        long weeklyPlaytimeMs = 0L;
    }

    private record QueuedAction(boolean isCommand, String payload, long delayAfterMs) {}

    private record PendingRealname(String fakeNick, String messageText, long createdMs) {}

    private record PendingHist98(String nick, String targetPort, long deadlineMs) {}

    private record PendingDonatorPunish(String donatorNick, String victimNick, DonatorActionType actionType, long deadlineMs, String targetPort) {}

    private record PendingChatDonatorHeader(String donatorNick, String victimNick, DonatorActionType actionType, String targetPort, long deadlineMs) {}
}
