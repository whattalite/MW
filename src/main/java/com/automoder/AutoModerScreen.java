package com.automoder;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.option.KeybindsScreen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.Text;

import java.util.ArrayList;
import java.util.List;

public class AutoModerScreen extends Screen {

    private static final int COL_BACKDROP     = 0x8006070A;
    private static final int COL_WINDOW_BG    = 0xF5111318;
    private static final int COL_SIDEBAR_BG   = 0xFA0C0E13;
    private static final int COL_CARD_BG      = 0xFF171A22;
    private static final int COL_CARD_HOVER   = 0xFF1F232E;
    private static final int COL_BORDER       = 0xFF252A36;
    private static final int COL_ACCENT       = 0xFF5B8DEF;
    private static final int COL_ACCENT_SOFT  = 0x265B8DEF;
    private static final int COL_TEXT_PRIMARY = 0xFFF3F4F6;
    private static final int COL_TEXT_MUTED   = 0xFF8A91A4;
    private static final int COL_SUCCESS      = 0xFF22C55E;
    private static final int COL_SUCCESS_SOFT = 0x2422C55E;
    private static final int COL_DANGER       = 0xFFEF4444;
    private static final int COL_DANGER_SOFT  = 0x24EF4444;
    private static final int COL_WARNING      = 0xFFF59E0B;

    private enum Tab {
        OVERVIEW("Главная"),
        CHECK("Проверка 5.1"),
        SETTINGS("Настройки"),
        LOGS("Логи"),
        RULES("Правила");

        final String title;
        Tab(String title) { this.title = title; }
    }

    private record RuleEntry(String code, String title, String action) {}

    private record VisualButton(
            int x, int y, int w, int h,
            String label,
            int bg, int hoverBg,
            int border, int hoverBorder,
            int textColor,
            Tab tabIcon,
            boolean activeTab
    ) {}

    private static final List<RuleEntry> AUTO_RULES = List.of(
            new RuleEntry("5.1", "Признание в читах в чате", "Бан 30д server:surv"),
            new RuleEntry("5.3 (Авто)", "3+ банов /alts → /iphist → /hist", "Бан server:surv"),
            new RuleEntry("5.3 (Буфер)", "Копирование «Сканируем игрока...»", "Бан server:surv"),
            new RuleEntry("5.12–5.15", "Некорректные наказания / листы", "Бан 30м–4ч + снятие"),
            new RuleEntry("6.1", "Оскорбления / унижения / угрозы", "Мут 2ч"),
            new RuleEntry("6.2", "Оскорбление администрации / хелперов", "Бан 5ч"),
            new RuleEntry("6.3", "Оскорбление родных (чат / причины)", "Бан 2д"),
            new RuleEntry("7.3", "Попрошайничество в чате", "Мут 30м"),
            new RuleEntry("7.4", "Пиар ТГК / Дискорда", "Бан 2д server:surv"),
            new RuleEntry("7.5", "Пиар сторонних MC-серверов", "Бан server:surv"),
            new RuleEntry("7.7", "Оскорбление проекта / сервера", "Бан server:surv"),
            new RuleEntry("9.8", "Реклама /warp или /c join (/hist)", "Мут 30м → Бан 1ч"),
            new RuleEntry("/ww", "Вызов + заморозка + /seen 30с", "Таймер 5:00"),
            new RuleEntry("/qq", "Лог зафиксированных нарушений чата", "Вставка команды")
    );

    private final List<VisualButton> visualButtons = new ArrayList<>();
    private Tab currentTab = Tab.OVERVIEW;
    private int rulesOffset = 0;
    private int logsOffset = 0;

    private String checkNickDraft = "";
    private String nickDraft = AutoModerClient.config.myNick != null ? AutoModerClient.config.myNick : "";
    private String discordDraft = AutoModerClient.getDiscordNick();

    private TextFieldWidget checkNickField;
    private TextFieldWidget nickField;
    private TextFieldWidget discordField;

    private int winX, winY, winW, winH;
    private final int sidebarW = 132;

    public AutoModerScreen() {
        super(Text.literal("AutoModer"));
    }

    @Override
    protected void init() {
        winW = Math.min(540, this.width - 24);
        winH = Math.min(364, this.height - 14);
        winX = (this.width - winW) / 2;
        winY = (this.height - winH) / 2;

        if (checkNickDraft.isEmpty() && AutoModerClient.activeCheck != null) {
            checkNickDraft = AutoModerClient.activeCheck.targetNick;
        }

        refreshWidgets();
    }

    private void addFlatButton(int x, int y, int w, int h, String label, boolean isClose, ButtonWidget.PressAction onPress) {
        addFlatButton(
                x, y, w, h, label,
                isClose ? COL_DANGER_SOFT : COL_CARD_BG,
                isClose ? 0x44EF4444 : COL_CARD_HOVER,
                COL_BORDER,
                isClose ? COL_DANGER : COL_ACCENT,
                isClose ? COL_DANGER : COL_TEXT_PRIMARY,
                onPress
        );
    }

    private void addFlatButton(int x, int y, int w, int h, String label, int bg, int textColor, ButtonWidget.PressAction onPress) {
        addFlatButton(x, y, w, h, label, bg, COL_CARD_HOVER, COL_BORDER, COL_ACCENT, textColor, onPress);
    }

    private void addFlatButton(int x, int y, int w, int h, String label, int bg, int hoverBg, int border, int hoverBorder, int textColor, ButtonWidget.PressAction onPress) {
        ButtonWidget widget = ButtonWidget.builder(Text.literal(label), onPress)
                .dimensions(x, y, w, h)
                .build();
        this.addSelectableChild(widget);
        visualButtons.add(new VisualButton(x, y, w, h, label, bg, hoverBg, border, hoverBorder, textColor, null, false));
    }

    private void addTabButton(int x, int y, int w, int h, Tab tab, boolean active, ButtonWidget.PressAction onPress) {
        ButtonWidget widget = ButtonWidget.builder(Text.literal(tab.title), onPress)
                .dimensions(x, y, w, h)
                .build();
        this.addSelectableChild(widget);
        visualButtons.add(new VisualButton(
                x, y, w, h, tab.title,
                active ? COL_CARD_HOVER : 0x00000000,
                active ? COL_CARD_HOVER : 0x18FFFFFF,
                0x00000000, 0x00000000,
                active ? COL_TEXT_PRIMARY : COL_TEXT_MUTED,
                tab, active
        ));
    }

    private void refreshWidgets() {
        this.clearChildren();
        visualButtons.clear();

        int cx = winX + sidebarW + 16;
        int cw = winW - sidebarW - 32;

        addFlatButton(winX + winW - 28, winY + 10, 18, 18, "✕", true, btn -> this.close());

        Tab[] tabs = Tab.values();
        for (int i = 0; i < tabs.length; i++) {
            Tab tab = tabs[i];
            int by = winY + 50 + i * 26;
            addTabButton(winX + 8, by, sidebarW - 16, 22, tab, currentTab == tab, btn -> {
                currentTab = tab;
                rulesOffset = 0;
                logsOffset = 0;
                refreshWidgets();
            });
        }

        switch (currentTab) {
            case OVERVIEW -> initOverview(cx, cw);
            case CHECK -> initCheck(cx, cw);
            case SETTINGS -> initSettings(cx, cw);
            case LOGS -> initLogs(cx, cw);
            case RULES -> initRules(cx, cw);
        }
    }

    private void initOverview(int cx, int cw) {
        boolean auth = DatabaseManager.isAuthorized();
        boolean on = auth && AutoModerClient.config.enabled;

        String statusLabel = !auth ? "ЗАБЛОКИРОВАН" : (on ? "● ВКЛЮЧЕН" : "○ НА ПАУЗЕ");
        int statusBg = on ? COL_SUCCESS_SOFT : COL_DANGER_SOFT;
        int statusCol = on ? COL_SUCCESS : COL_DANGER;

        addFlatButton(
                cx + cw - 102, winY + 54, 92, 22,
                statusLabel, statusBg, statusCol,
                btn -> {
                    if (!DatabaseManager.isAuthorized()) {
                        currentTab = Tab.SETTINGS;
                        refreshWidgets();
                        return;
                    }
                    AutoModerClient.config.enabled = !AutoModerClient.config.enabled;
                    AutoModerClient.saveConfig();
                    refreshWidgets();
                }
        );

        int thirdW = (cw - 16) / 3;
        int bottomY = winY + winH - 36;
        addFlatButton(cx, bottomY, thirdW, 24, "Проверка 5.1", COL_DANGER_SOFT, COL_DANGER, btn -> {
            currentTab = Tab.CHECK;
            refreshWidgets();
        });
        addFlatButton(cx + thirdW + 8, bottomY, thirdW, 24, "Журнал логов", false, btn -> {
            currentTab = Tab.LOGS;
            refreshWidgets();
        });
        addFlatButton(cx + (thirdW + 8) * 2, bottomY, thirdW, 24, "Настройки", false, btn -> {
            currentTab = Tab.SETTINGS;
            refreshWidgets();
        });
    }

    private void initCheck(int cx, int cw) {
        checkNickField = new TextFieldWidget(this.textRenderer, cx + 10, winY + 62, cw - 118, 18, Text.literal("Ник нарушителя"));
        checkNickField.setPlaceholder(Text.literal("Введите ник игрока..."));
        checkNickField.setText(checkNickDraft);
        checkNickField.setChangedListener(s -> checkNickDraft = s);
        this.addDrawableChild(checkNickField);

        addFlatButton(
                cx + cw - 102, winY + 62, 92, 18,
                "Вставить из буфера",
                COL_ACCENT_SOFT, COL_ACCENT,
                btn -> {
                    if (this.client != null) {
                        String clip = this.client.keyboard.getClipboard();
                        if (clip != null && !clip.isBlank()) {
                            String extracted = AutoModerClient.extractNickFromClipboard(clip.replaceAll("§.", "").trim());
                            if (extracted != null) {
                                checkNickDraft = extracted;
                                refreshWidgets();
                            }
                        }
                    }
                }
        );

        int halfW = (cw - 10) / 2;
        int row1Y = winY + 104;
        int row2Y = winY + 148;

        addFlatButton(cx, row1Y, halfW, 34, "Чит (5.1)", COL_DANGER_SOFT, COL_DANGER,
                btn -> execute51Ban("ban %s 5.1 server:surv", "5.1 (Чит)"));

        addFlatButton(cx + halfW + 10, row1Y, halfW, 34, "Отказ от проверки", COL_DANGER_SOFT, COL_DANGER,
                btn -> execute51Ban("ban %s 5.1[Отказ от проверки] server:surv", "5.1[Отказ]"));

        addFlatButton(cx, row2Y, halfW, 34, "Уклон от проверки", COL_DANGER_SOFT, COL_DANGER,
                btn -> execute51Ban("ban %s 5.1[Уклон от проверки] server:surv", "5.1[Уклон]"));

        addFlatButton(cx + halfW + 10, row2Y, halfW, 34, "Лив с проверки", COL_DANGER_SOFT, COL_DANGER,
                btn -> execute51Ban("ban %s 5.1[Лив с проверки] server:surv", "5.1[Лив]"));

        if (AutoModerClient.activeCheck != null) {
            addFlatButton(
                    cx + cw - 122, winY + 206, 112, 22,
                    "Остановить таймер",
                    COL_DANGER_SOFT, COL_DANGER,
                    btn -> {
                        AutoModerClient.activeCheck = null;
                        refreshWidgets();
                    }
            );
        }
    }

    private void execute51Ban(String patternCmd, String ruleTag) {
        if (!DatabaseManager.isAuthorized()) {
            AutoModerClient.info("§cДоступ запрещён: §e" + DatabaseManager.getDetailedStatus());
            return;
        }
        String target = checkNickDraft.trim();
        if (target.isEmpty()) {
            AutoModerClient.info("§cВведите ник игрока в поле проверки!");
            return;
        }
        String cmd = String.format(patternCmd, target);
        AutoModerClient.info(ruleTag + ": §e" + target + " §7→ §c/" + cmd);
        AutoModerClient.recordActionLog(target, ruleTag, "/" + cmd);
        AutoModerClient.enqueueCommand(cmd);
        if (AutoModerClient.activeCheck != null && AutoModerClient.activeCheck.targetNick.equalsIgnoreCase(target)) {
            AutoModerClient.activeCheck = null;
        }
        this.close();
    }

    private void initSettings(int cx, int cw) {
        nickField = new TextFieldWidget(this.textRenderer, cx + 10, winY + 58, cw - 118, 17, Text.literal("Ник"));
        nickField.setPlaceholder(Text.literal("Введите ник хелпера..."));
        nickField.setText(nickDraft);
        nickField.setChangedListener(s -> nickDraft = s);
        this.addDrawableChild(nickField);

        addFlatButton(
                cx + cw - 102, winY + 58, 92, 17,
                "Привязать к ПК",
                COL_ACCENT_SOFT, COL_ACCENT,
                btn -> {
                    if (nickDraft.isBlank()) return;
                    DatabaseManager.registerNickAsync(nickDraft).thenAccept(st -> {
                        MinecraftClient.getInstance().execute(this::refreshWidgets);
                    });
                    refreshWidgets();
                }
        );

        discordField = new TextFieldWidget(this.textRenderer, cx + 10, winY + 105, cw - 118, 17, Text.literal("Discord"));
        discordField.setPlaceholder(Text.literal("Ваш юз в Discord..."));
        discordField.setText(discordDraft);
        discordField.setChangedListener(s -> discordDraft = s);
        this.addDrawableChild(discordField);

        addFlatButton(
                cx + cw - 102, winY + 105, 92, 17,
                "Сохранить ДС",
                COL_ACCENT_SOFT, COL_ACCENT,
                btn -> {
                    String val = discordDraft.trim();
                    AutoModerClient.config.discordNick = val.isEmpty() ? "yostaaa" : val;
                    discordDraft = AutoModerClient.config.discordNick;
                    AutoModerClient.saveConfig();
                    AutoModerClient.info("§aДискорд для /ww сохранён: §b" + discordDraft);
                    refreshWidgets();
                }
        );

        boolean enabled = AutoModerClient.config.enabled;
        addFlatButton(
                cx + cw - 88, winY + 137, 78, 18,
                enabled ? "ВКЛЮЧЕН" : "ВЫКЛЮЧЕН",
                enabled ? COL_SUCCESS_SOFT : COL_DANGER_SOFT,
                enabled ? COL_SUCCESS : COL_DANGER,
                btn -> {
                    AutoModerClient.config.enabled = !AutoModerClient.config.enabled;
                    AutoModerClient.saveConfig();
                    refreshWidgets();
                }
        );

        boolean auto53 = AutoModerClient.config.autoCheck53;
        addFlatButton(
                cx + cw - 88, winY + 167, 78, 18,
                auto53 ? "ВКЛ" : "ВЫКЛ",
                auto53 ? COL_SUCCESS_SOFT : COL_DANGER_SOFT,
                auto53 ? COL_SUCCESS : COL_DANGER,
                btn -> {
                    AutoModerClient.config.autoCheck53 = !AutoModerClient.config.autoCheck53;
                    AutoModerClient.saveConfig();
                    refreshWidgets();
                }
        );

        boolean wait = AutoModerClient.config.waitForReason;
        addFlatButton(
                cx + cw - 88, winY + 197, 78, 18,
                wait ? "ВКЛ" : "ВЫКЛ",
                wait ? COL_SUCCESS_SOFT : COL_CARD_BG,
                wait ? COL_SUCCESS : COL_TEXT_MUTED,
                btn -> {
                    AutoModerClient.config.waitForReason = !AutoModerClient.config.waitForReason;
                    AutoModerClient.saveConfig();
                    refreshWidgets();
                }
        );

        addFlatButton(cx + cw - 88, winY + 227, 20, 18, "-", false, btn -> {
            if (AutoModerClient.config.waitSeconds > 1) {
                AutoModerClient.config.waitSeconds--;
                AutoModerClient.saveConfig();
                refreshWidgets();
            }
        });
        addFlatButton(cx + cw - 30, winY + 227, 20, 18, "+", false, btn -> {
            if (AutoModerClient.config.waitSeconds < 10) {
                AutoModerClient.config.waitSeconds++;
                AutoModerClient.saveConfig();
                refreshWidgets();
            }
        });

        addFlatButton(
                cx + cw - 134, winY + 266, 124, 22,
                "Настроить клавиши...",
                COL_ACCENT_SOFT, COL_ACCENT,
                btn -> {
                    if (this.client != null) {
                        this.client.setScreen(new KeybindsScreen(this, this.client.options));
                    }
                }
        );
    }

    private void initLogs(int cx, int cw) {
        int bottomY = winY + winH - 34;
        addFlatButton(cx, bottomY, 72, 22, "▲ Вверх", false, btn -> {
            if (logsOffset > 0) {
                logsOffset--;
                refreshWidgets();
            }
        });
        addFlatButton(cx + 78, bottomY, 72, 22, "▼ Вниз", false, btn -> {
            int maxOffset = Math.max(0, AutoModerClient.actionLogs.size() - 8);
            if (logsOffset < maxOffset) {
                logsOffset++;
                refreshWidgets();
            }
        });
        addFlatButton(cx + cw - 92, bottomY, 92, 22, "Очистить", COL_DANGER_SOFT, COL_DANGER, btn -> {
            AutoModerClient.actionLogs.clear();
            logsOffset = 0;
            refreshWidgets();
        });
    }

    private void initRules(int cx, int cw) {
        int bottomY = winY + winH - 34;
        addFlatButton(cx, bottomY, 80, 22, "▲ Вверх", false, btn -> {
            if (rulesOffset > 0) {
                rulesOffset--;
                refreshWidgets();
            }
        });
        addFlatButton(cx + 88, bottomY, 80, 22, "▼ Вниз", false, btn -> {
            int maxOffset = Math.max(0, AUTO_RULES.size() - 8);
            if (rulesOffset < maxOffset) {
                rulesOffset++;
                refreshWidgets();
            }
        });
    }

    @Override
    public void renderBackground(DrawContext context, int mouseX, int mouseY, float delta) {
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        context.fill(0, 0, this.width, this.height, COL_BACKDROP);

        context.fill(winX, winY, winX + winW, winY + winH, COL_WINDOW_BG);
        drawBorder(context, winX, winY, winW, winH, COL_BORDER);

        context.fill(winX + 1, winY + 1, winX + sidebarW, winY + winH - 1, COL_SIDEBAR_BG);
        context.fill(winX + sidebarW, winY + 1, winX + sidebarW + 1, winY + winH - 1, COL_BORDER);

        drawShieldIcon(context, winX + 14, winY + 15, COL_ACCENT);
        context.drawText(this.textRenderer, "AutoModer", winX + 32, winY + 14, COL_TEXT_PRIMARY, false);
        context.drawText(this.textRenderer, "survival 1.21.11", winX + 32, winY + 25, COL_TEXT_MUTED, false);
        context.fill(winX + 10, winY + 42, winX + sidebarW - 10, winY + 43, COL_BORDER);

        context.fill(winX + 10, winY + winH - 38, winX + sidebarW - 10, winY + winH - 37, COL_BORDER);
        drawUserIcon(context, winX + 14, winY + winH - 27, DatabaseManager.isAuthorized() ? COL_SUCCESS : COL_DANGER);
        String savedNick = AutoModerClient.config.myNick;
        String nickText = (savedNick == null || savedNick.isEmpty()) ? "Не привязан" : savedNick;
        int nickCol = DatabaseManager.isAuthorized() ? COL_TEXT_PRIMARY : COL_DANGER;
        context.drawText(this.textRenderer, trimText(nickText, 14), winX + 30, winY + winH - 29, nickCol, false);
        context.drawText(this.textRenderer, DatabaseManager.isAuthorized() ? "Доступ: ОК" : "Заблокирован", winX + 30, winY + winH - 18, COL_TEXT_MUTED, false);

        int cx = winX + sidebarW + 16;
        int cw = winW - sidebarW - 32;
        context.drawText(this.textRenderer, currentTab.title, cx, winY + 15, COL_TEXT_PRIMARY, false);
        context.fill(cx, winY + 33, cx + cw, winY + 34, COL_BORDER);

        switch (currentTab) {
            case OVERVIEW -> renderOverview(context, cx, cw);
            case CHECK -> renderCheck(context, cx, cw);
            case SETTINGS -> renderSettings(context, cx, cw);
            case LOGS -> renderLogs(context, cx, cw);
            case RULES -> renderRules(context, cx, cw);
        }

        renderCustomButtons(context, mouseX, mouseY);
        super.render(context, mouseX, mouseY, delta);
    }

    private void renderCustomButtons(DrawContext context, int mouseX, int mouseY) {
        for (VisualButton b : visualButtons) {
            boolean hovered = mouseX >= b.x() && mouseX < b.x() + b.w() && mouseY >= b.y() && mouseY < b.y() + b.h();
            int bg = hovered ? b.hoverBg() : b.bg();
            if ((bg >>> 24) > 0) {
                context.fill(b.x(), b.y(), b.x() + b.w(), b.y() + b.h(), bg);
            }

            if (b.tabIcon() != null) {
                if (b.activeTab()) {
                    context.fill(b.x(), b.y() + 4, b.x() + 2, b.y() + b.h() - 4, COL_ACCENT);
                }
                int iconColor = b.activeTab() ? COL_ACCENT : COL_TEXT_MUTED;
                int ix = b.x() + 8;
                int iy = b.y() + 6;
                switch (b.tabIcon()) {
                    case OVERVIEW -> drawHomeIcon(context, ix, iy, iconColor);
                    case CHECK -> drawShieldIcon(context, ix - 1, iy - 1, iconColor);
                    case SETTINGS -> drawSettingsIcon(context, ix, iy, iconColor);
                    case LOGS -> drawChatIcon(context, ix, iy, iconColor);
                    case RULES -> drawRulesIcon(context, ix, iy, iconColor);
                }
                context.drawText(this.textRenderer, b.label(), b.x() + 24, b.y() + 7, b.textColor(), false);
            } else {
                int border = hovered ? b.hoverBorder() : b.border();
                if ((border >>> 24) > 0) {
                    drawBorder(context, b.x(), b.y(), b.w(), b.h(), border);
                }
                int tw = this.textRenderer.getWidth(b.label());
                int tx = b.x() + (b.w() - tw) / 2;
                int ty = b.y() + (b.h() - 8) / 2;
                context.drawText(this.textRenderer, b.label(), tx, ty, b.textColor(), false);
            }
        }
    }

    private void renderOverview(DrawContext context, int cx, int cw) {
        drawCard(context, cx, winY + 44, cw, 42);
        context.drawText(this.textRenderer, "Статус базы данных", cx + 12, winY + 52, COL_TEXT_PRIMARY, false);
        int stateColor = DatabaseManager.isAuthorized() ? COL_SUCCESS : COL_DANGER;
        context.drawText(this.textRenderer, DatabaseManager.getDetailedStatus(), cx + 12, winY + 65, stateColor, false);

        int gap = 8;
        int cardW = (cw - gap * 2) / 3;
        int statsY = winY + 94;

        drawCard(context, cx, statsY, cardW, 44);
        drawRulesIcon(context, cx + 10, statsY + 9, COL_ACCENT);
        context.drawText(this.textRenderer, "Авто 5.3", cx + 25, statsY + 9, COL_TEXT_PRIMARY, false);
        String auto53Label = AutoModerClient.config.autoCheck53 ? "iphist + hist: ВКЛ" : "iphist + hist: ВЫКЛ";
        context.drawText(this.textRenderer, auto53Label, cx + 10, statsY + 26, AutoModerClient.config.autoCheck53 ? COL_SUCCESS : COL_TEXT_MUTED, false);

        int c2x = cx + cardW + gap;
        drawCard(context, c2x, statsY, cardW, 44);
        drawChatIcon(context, c2x + 10, statsY + 9, COL_SUCCESS);
        context.drawText(this.textRenderer, "Лог /qq", c2x + 25, statsY + 9, COL_TEXT_PRIMARY, false);
        context.drawText(this.textRenderer, "Записей: " + AutoModerClient.chatViolationLogs.size(), c2x + 10, statsY + 26, COL_TEXT_MUTED, false);

        int c3x = cx + (cardW + gap) * 2;
        drawCard(context, c3x, statsY, cardW, 44);
        drawKeyIcon(context, c3x + 10, statsY + 9, COL_WARNING);
        String keysLabel = trimText(AutoModerClient.getMenuKeyName() + " / " + AutoModerClient.getToggleKeyName(), 12);
        context.drawText(this.textRenderer, keysLabel, c3x + 25, statsY + 9, COL_TEXT_PRIMARY, false);
        context.drawText(this.textRenderer, "Меню / Пауза", c3x + 10, statsY + 26, COL_TEXT_MUTED, false);

        int featY = winY + 146;
        drawCard(context, cx, featY, cw, 134);
        context.drawText(this.textRenderer, "Активные модули (Survival 1.21.11)", cx + 12, featY + 10, COL_TEXT_PRIMARY, false);

        String[] items = {
                "5.3 Авто: 3+ забан. в /alts → сверка 1 IP (/iphist) и 5.3 (/hist)",
                "Проверка /ww: /tpohere + /freezetroll + /effect clear + /seen 30с",
                "Правила: 5.1, 5.12–5.15, 6.1, 6.2, 6.3, 7.3, 7.4, 7.5, 7.7, 9.8 (/hist)",
                "Хелперы из БД: " + DatabaseManager.getHelpersSnapshot().size() + " акк. • Команда логов чата: /qq"
        };
        for (int i = 0; i < items.length; i++) {
            int iy = featY + 30 + i * 23;
            drawCheckIcon(context, cx + 12, iy, COL_SUCCESS);
            context.drawText(this.textRenderer, items[i], cx + 25, iy, COL_TEXT_MUTED, false);
        }
    }

    private void renderCheck(DrawContext context, int cx, int cw) {
        drawCard(context, cx, winY + 42, cw, 48);
        context.drawText(this.textRenderer, "Ник нарушителя для выдачи 5.1 (server:surv)", cx + 10, winY + 49, COL_ACCENT, false);

        drawCard(context, cx, winY + 194, cw, 46);
        if (AutoModerClient.activeCheck != null) {
            long remSec = Math.max(0, (AutoModerClient.activeCheck.deadlineMs - System.currentTimeMillis()) / 1000L);
            String tStr = String.format("%02d:%02d", remSec / 60, remSec % 60);
            context.drawText(this.textRenderer, "Активная проверка: " + AutoModerClient.activeCheck.targetNick + " (" + tStr + ")", cx + 10, winY + 204, COL_SUCCESS, false);
            context.drawText(this.textRenderer, AutoModerClient.activeCheck.playerOffline ? "Игрок ОФФЛАЙН — идёт проверка /seen" : "Игрок на сервере", cx + 10, winY + 220, COL_TEXT_MUTED, false);
        } else {
            context.drawText(this.textRenderer, "Активная проверка (/ww): нет", cx + 10, winY + 204, COL_TEXT_PRIMARY, false);
            context.drawText(this.textRenderer, "Используйте /ww в игре для вызова, заморозки и таймера 5:00", cx + 10, winY + 220, COL_TEXT_MUTED, false);
        }
    }

    private void renderSettings(DrawContext context, int cx, int cw) {
        drawCard(context, cx, winY + 39, cw, 43);
        String regTitle = "Ник хелпера (" + DatabaseManager.getDetailedStatus() + ")";
        int titleCol = DatabaseManager.isAuthorized() ? COL_SUCCESS : COL_WARNING;
        context.drawText(this.textRenderer, regTitle, cx + 10, winY + 45, titleCol, false);

        drawCard(context, cx, winY + 86, cw, 43);
        context.drawText(this.textRenderer, "Discord для вызова на проверку (/ww)", cx + 10, winY + 92, COL_ACCENT, false);

        drawCard(context, cx, winY + 133, cw, 26);
        context.drawText(this.textRenderer, "Мониторинг буфера обмена", cx + 10, winY + 142, COL_TEXT_PRIMARY, false);

        drawCard(context, cx, winY + 163, cw, 26);
        context.drawText(this.textRenderer, "Авто-выдача 5.3 по /iphist и /hist", cx + 10, winY + 172, COL_TEXT_PRIMARY, false);

        drawCard(context, cx, winY + 193, cw, 26);
        context.drawText(this.textRenderer, "Ожидание 2-й строки причины наказания", cx + 10, winY + 202, COL_TEXT_PRIMARY, false);

        drawCard(context, cx, winY + 223, cw, 26);
        context.drawText(this.textRenderer, "Время ожидания второй строки (сек.)", cx + 10, winY + 232, COL_TEXT_PRIMARY, false);
        String secStr = AutoModerClient.config.waitSeconds + "с";
        int sw = this.textRenderer.getWidth(secStr);
        context.drawText(this.textRenderer, secStr, cx + cw - 49 - sw / 2, winY + 232, COL_ACCENT, false);

        drawCard(context, cx, winY + 255, cw, 44);
        context.drawText(this.textRenderer, "Горячие клавиши (из настроек игры):", cx + 10, winY + 264, COL_TEXT_PRIMARY, false);
        String bindsInfo = "Меню: [" + AutoModerClient.getMenuKeyName() + "]  •  Пауза: [" + AutoModerClient.getToggleKeyName() + "]";
        context.drawText(this.textRenderer, bindsInfo, cx + 10, winY + 280, COL_TEXT_MUTED, false);
    }

    private void renderLogs(DrawContext context, int cx, int cw) {
        List<AutoModerClient.ActionLogEntry> logs = AutoModerClient.actionLogs;
        if (logs.isEmpty()) {
            drawCard(context, cx, winY + 42, cw, 44);
            context.drawText(this.textRenderer, "Журнал действий мода пуст", cx + 12, winY + 52, COL_TEXT_PRIMARY, false);
            context.drawText(this.textRenderer, "Здесь будут отображаться все выданные модом наказания", cx + 12, winY + 66, COL_TEXT_MUTED, false);
            return;
        }

        int visible = Math.min(8, Math.max(0, logs.size() - logsOffset));
        for (int i = 0; i < visible; i++) {
            AutoModerClient.ActionLogEntry entry = logs.get(logsOffset + i);
            int ry = winY + 42 + i * 33;
            drawCard(context, cx, ry, cw, 29);

            context.drawText(this.textRenderer, entry.time(), cx + 8, ry + 10, COL_TEXT_MUTED, false);
            context.fill(cx + 58, ry + 6, cx + 114, ry + 22, COL_ACCENT_SOFT);
            context.drawText(this.textRenderer, trimText(entry.rule(), 9), cx + 62, ry + 10, COL_ACCENT, false);

            String cmdText = trimText(entry.command(), 34);
            context.drawText(this.textRenderer, cmdText, cx + 120, ry + 10, COL_TEXT_PRIMARY, false);
        }
    }

    private void renderRules(DrawContext context, int cx, int cw) {
        int visible = Math.min(8, Math.max(0, AUTO_RULES.size() - rulesOffset));
        for (int i = 0; i < visible; i++) {
            RuleEntry entry = AUTO_RULES.get(rulesOffset + i);
            int ry = winY + 42 + i * 33;
            drawCard(context, cx, ry, cw, 29);

            context.fill(cx + 6, ry + 6, cx + 74, ry + 23, COL_ACCENT_SOFT);
            context.drawText(this.textRenderer, entry.code(), cx + 10, ry + 10, COL_ACCENT, false);

            context.drawText(this.textRenderer, entry.title(), cx + 79, ry + 10, COL_TEXT_PRIMARY, false);

            int aw = this.textRenderer.getWidth(entry.action());
            context.drawText(this.textRenderer, entry.action(), cx + cw - aw - 8, ry + 10, COL_WARNING, false);
        }
    }

    private static void drawCard(DrawContext gfx, int x, int y, int w, int h) {
        gfx.fill(x, y, x + w, y + h, COL_CARD_BG);
        drawBorder(gfx, x, y, w, h, COL_BORDER);
    }

    private static void drawBorder(DrawContext gfx, int x, int y, int w, int h, int color) {
        gfx.fill(x, y, x + w, y + 1, color);
        gfx.fill(x, y + h - 1, x + w, y + h, color);
        gfx.fill(x, y, x + 1, y + h, color);
        gfx.fill(x + w - 1, y, x + w, y + h, color);
    }

    private static String trimText(String text, int maxChars) {
        if (text.length() <= maxChars) return text;
        return text.substring(0, Math.max(0, maxChars - 1)) + "…";
    }

    private static void drawShieldIcon(DrawContext gfx, int x, int y, int col) {
        gfx.fill(x + 2, y + 1, x + 10, y + 3, col);
        gfx.fill(x + 1, y + 3, x + 11, y + 8, col);
        gfx.fill(x + 2, y + 8, x + 10, y + 10, col);
        gfx.fill(x + 4, y + 10, x + 8, y + 12, col);
        gfx.fill(x + 5, y + 12, x + 7, y + 13, col);
    }

    private static void drawHomeIcon(DrawContext gfx, int x, int y, int col) {
        gfx.fill(x + 4, y + 1, x + 6, y + 2, col);
        gfx.fill(x + 3, y + 2, x + 7, y + 3, col);
        gfx.fill(x + 2, y + 3, x + 8, y + 4, col);
        gfx.fill(x + 1, y + 4, x + 9, y + 5, col);
        gfx.fill(x + 2, y + 5, x + 8, y + 9, col);
        gfx.fill(x + 4, y + 6, x + 6, y + 9, COL_SIDEBAR_BG);
    }

    private static void drawSettingsIcon(DrawContext gfx, int x, int y, int col) {
        gfx.fill(x + 4, y, x + 6, y + 10, col);
        gfx.fill(x, y + 4, x + 10, y + 6, col);
        gfx.fill(x + 2, y + 2, x + 8, y + 8, col);
        gfx.fill(x + 4, y + 4, x + 6, y + 6, COL_SIDEBAR_BG);
    }

    private static void drawRulesIcon(DrawContext gfx, int x, int y, int col) {
        drawBorder(gfx, x + 1, y, 8, 10, col);
        gfx.fill(x + 3, y + 2, x + 7, y + 3, col);
        gfx.fill(x + 3, y + 4, x + 7, y + 5, col);
        gfx.fill(x + 3, y + 6, x + 6, y + 7, col);
    }

    private static void drawUserIcon(DrawContext gfx, int x, int y, int col) {
        gfx.fill(x + 3, y + 1, x + 7, y + 4, col);
        gfx.fill(x + 2, y + 5, x + 8, y + 6, col);
        gfx.fill(x + 1, y + 6, x + 9, y + 9, col);
    }

    private static void drawChatIcon(DrawContext gfx, int x, int y, int col) {
        gfx.fill(x + 1, y + 1, x + 9, y + 7, col);
        gfx.fill(x + 2, y + 7, x + 4, y + 9, col);
    }

    private static void drawKeyIcon(DrawContext gfx, int x, int y, int col) {
        drawBorder(gfx, x + 1, y + 2, 4, 4, col);
        gfx.fill(x + 5, y + 3, x + 9, y + 4, col);
        gfx.fill(x + 7, y + 4, x + 8, y + 6, col);
        gfx.fill(x + 8, y + 4, x + 9, y + 6, col);
    }

    private static void drawCheckIcon(DrawContext gfx, int x, int y, int col) {
        gfx.fill(x + 1, y + 4, x + 2, y + 6, col);
        gfx.fill(x + 2, y + 5, x + 4, y + 7, col);
        gfx.fill(x + 4, y + 4, x + 5, y + 6, col);
        gfx.fill(x + 5, y + 3, x + 6, y + 5, col);
        gfx.fill(x + 6, y + 2, x + 7, y + 4, col);
        gfx.fill(x + 7, y + 1, x + 8, y + 3, col);
    }
}
