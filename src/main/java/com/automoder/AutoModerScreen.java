package com.automoder;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.Text;

import java.util.Collection;
import java.util.List;

public class AutoModerScreen extends Screen {

    private enum Tab {
        MODULES("Модули"),
        CHECKS("Проверки / IP"),
        NOTES("Заметки"),
        LOGS("Логи и чат"),
        STATS("Статистика"),
        SETTINGS("Настройки");

        final String title;

        Tab(String title) {
            this.title = title;
        }
    }

    private Tab currentTab = Tab.MODULES;
    private int panelX;
    private int panelY;
    private int panelW;
    private int panelH;

    // Поля ввода
    private TextFieldWidget nickRegBox;
    private TextFieldWidget targetPlayerBox;
    private TextFieldWidget banReason51Box;
    private TextFieldWidget noteNickBox;
    private TextFieldWidget noteTextBox;
    private TextFieldWidget discordNickBox;
    private TextFieldWidget twoIpTokenBox;
    private TextFieldWidget waitSecBox;

    public AutoModerScreen() {
        super(Text.literal("AutoModer"));
    }

    @Override
    protected void init() {
        super.init();
        this.panelW = Math.min(540, this.width - 24);
        this.panelH = Math.min(340, this.height - 24);
        this.panelX = (this.width - this.panelW) / 2;
        this.panelY = (this.height - this.panelH) / 2;

        // Кнопка закрытия
        this.addDrawableChild(ButtonWidget.builder(Text.literal("§c✕"), btn -> this.close())
                .dimensions(this.panelX + this.panelW - 26, this.panelY + 6, 18, 16)
                .build());

        int leftX = this.panelX + 16;
        int colW = this.panelW - 32;

        // Если не авторизован — показываем только экран авторизации через меню
        if (!DatabaseManager.isAuthorized()) {
            initAuthWidgets(leftX, this.panelY + 34, colW);
            return;
        }

        // Вкладки сверху (доступны только после авторизации)
        Tab[] tabs = Tab.values();
        int tabGap = 4;
        int tabW = (this.panelW - 24 - tabGap * (tabs.length - 1)) / tabs.length;
        int tabY = this.panelY + 28;

        for (int i = 0; i < tabs.length; i++) {
            Tab tab = tabs[i];
            int tx = this.panelX + 12 + i * (tabW + tabGap);
            String label = (tab == currentTab) ? "§b§l" + tab.title : "§7" + tab.title;
            this.addDrawableChild(ButtonWidget.builder(Text.literal(label), btn -> {
                this.currentTab = tab;
                this.clearAndInit();
            }).dimensions(tx, tabY, tabW, 20).build());
        }

        int contentY = this.panelY + 58;

        switch (currentTab) {
            case MODULES -> initModulesWidgets(leftX, contentY, colW);
            case CHECKS -> initChecksWidgets(leftX, contentY, colW);
            case NOTES -> initNotesWidgets(leftX, contentY, colW);
            case LOGS -> initLogsWidgets(leftX, contentY, colW);
            case STATS -> initStatsWidgets(leftX, contentY, colW);
            case SETTINGS -> initSettingsWidgets(leftX, contentY, colW);
        }
    }

    private void initAuthWidgets(int x, int y, int w) {
        this.nickRegBox = new TextFieldWidget(this.textRenderer, x, y + 52, w - 126, 20, Text.literal("Ник хелпера"));
        this.nickRegBox.setMaxLength(24);
        String defaultNick = (AutoModerClient.config.myNick != null && !AutoModerClient.config.myNick.isBlank())
                ? AutoModerClient.config.myNick
                : MinecraftClient.getInstance().getSession().getUsername();
        this.nickRegBox.setText(defaultNick != null ? defaultNick : "");
        this.addDrawableChild(this.nickRegBox);

        boolean checking = DatabaseManager.getAuthState() == DatabaseManager.AuthState.CHECKING;
        ButtonWidget authBtn = ButtonWidget.builder(
                Text.literal(checking ? "§eПроверка..." : "§aВойти и привязать"),
                btn -> {
                    String nick = this.nickRegBox.getText().trim();
                    if (!nick.isEmpty() && DatabaseManager.getAuthState() != DatabaseManager.AuthState.CHECKING) {
                        DatabaseManager.registerNickAsync(nick).thenRun(() ->
                                MinecraftClient.getInstance().execute(this::clearAndInit));
                        this.clearAndInit();
                    }
                }
        ).dimensions(x + w - 120, y + 52, 120, 20).build();
        authBtn.active = !checking;
        this.addDrawableChild(authBtn);

        this.addDrawableChild(ButtonWidget.builder(Text.literal("§7Обновить статус"), btn -> {
            DatabaseManager.verifySavedNickAsync();
            this.clearAndInit();
        }).dimensions(x, y + 82, 130, 20).build());
    }

    private void initModulesWidgets(int x, int y, int w) {
        int btnW = (w - 10) / 2;

        this.addDrawableChild(ButtonWidget.builder(
                Text.literal("Мод: " + (AutoModerClient.config.enabled ? "§aВКЛ" : "§cВЫКЛ")),
                btn -> {
                    AutoModerClient.config.enabled = !AutoModerClient.config.enabled;
                    AutoModerClient.saveConfig();
                    this.clearAndInit();
                }
        ).dimensions(x, y, btnW, 22).build());

        this.addDrawableChild(ButtonWidget.builder(
                Text.literal("Авто-Дон: " + (AutoModerClient.config.autoPunishDonators ? "§aВКЛ" : "§cВЫКЛ")),
                btn -> {
                    AutoModerClient.config.autoPunishDonators = !AutoModerClient.config.autoPunishDonators;
                    AutoModerClient.saveConfig();
                    this.clearAndInit();
                }
        ).dimensions(x + btnW + 10, y, btnW, 22).build());

        this.addDrawableChild(ButtonWidget.builder(
                Text.literal("Авто 5.3 (/24): " + (AutoModerClient.config.autoCheck53 ? "§aВКЛ" : "§cВЫКЛ")),
                btn -> {
                    AutoModerClient.config.autoCheck53 = !AutoModerClient.config.autoCheck53;
                    AutoModerClient.saveConfig();
                    this.clearAndInit();
                }
        ).dimensions(x, y + 28, btnW, 22).build());

        this.addDrawableChild(ButtonWidget.builder(
                Text.literal("Чит-радар: " + (AutoModerClient.config.cheatRadarEnabled ? "§aВКЛ" : "§cВЫКЛ")),
                btn -> {
                    AutoModerClient.config.cheatRadarEnabled = !AutoModerClient.config.cheatRadarEnabled;
                    AutoModerClient.saveConfig();
                    this.clearAndInit();
                }
        ).dimensions(x + btnW + 10, y + 28, btnW, 22).build());

        this.addDrawableChild(ButtonWidget.builder(
                Text.literal("HUD модулей: " + (AutoModerClient.config.showModuleHud ? "§aВКЛ" : "§cВЫКЛ")),
                btn -> {
                    AutoModerClient.config.showModuleHud = !AutoModerClient.config.showModuleHud;
                    AutoModerClient.saveConfig();
                    this.clearAndInit();
                }
        ).dimensions(x, y + 56, btnW, 22).build());

        this.addDrawableChild(ButtonWidget.builder(
                Text.literal("Ждать причину в чате: " + (AutoModerClient.config.waitForReason ? "§aВКЛ" : "§cВЫКЛ")),
                btn -> {
                    AutoModerClient.config.waitForReason = !AutoModerClient.config.waitForReason;
                    AutoModerClient.saveConfig();
                    this.clearAndInit();
                }
        ).dimensions(x + btnW + 10, y + 56, btnW, 22).build());
    }

    private void initChecksWidgets(int x, int y, int w) {
        this.targetPlayerBox = new TextFieldWidget(this.textRenderer, x, y + 14, w - 180, 20, Text.literal("Ник игрока"));
        this.targetPlayerBox.setMaxLength(24);
        if (AutoModerClient.activeCheatCheck != null) {
            this.targetPlayerBox.setText(AutoModerClient.activeCheatCheck.targetNick);
        }
        this.addDrawableChild(this.targetPlayerBox);

        this.addDrawableChild(ButtonWidget.builder(Text.literal("§6Вызвать 5.1 (/ww)"), btn -> {
            String nick = this.targetPlayerBox.getText().trim();
            if (!nick.isEmpty()) {
                AutoModerClient.startCheatCheck(nick);
                this.close();
            }
        }).dimensions(x + w - 174, y + 14, 96, 20).build());

        this.addDrawableChild(ButtonWidget.builder(Text.literal("§b/ipcheck"), btn -> {
            String nick = this.targetPlayerBox.getText().trim();
            if (!nick.isEmpty()) {
                AutoModerClient.startAccountIpCheck(nick);
                this.close();
            }
        }).dimensions(x + w - 74, y + 14, 74, 20).build());

        this.addDrawableChild(ButtonWidget.builder(Text.literal("§eОстановить /ipcheck"), btn -> {
            AutoModerClient.stopAccountIpCheck();
            this.clearAndInit();
        }).dimensions(x, y + 40, 140, 20).build());

        if (AutoModerClient.activeCheatCheck != null) {
            this.banReason51Box = new TextFieldWidget(this.textRenderer, x, y + 92, w - 190, 20, Text.literal("Причина бана 5.1 (напр. отказ / читы)"));
            this.banReason51Box.setMaxLength(60);
            this.banReason51Box.setText(AutoModerClient.activeCheatCheck.pendingBanReason);
            this.addDrawableChild(this.banReason51Box);

            this.addDrawableChild(ButtonWidget.builder(Text.literal("§cЗабанить 5.1"), btn -> {
                String r = this.banReason51Box.getText().trim();
                AutoModerClient.executeCheatCheckBan(AutoModerClient.activeCheatCheck.targetNick, r);
                this.clearAndInit();
            }).dimensions(x + w - 184, y + 92, 92, 20).build());

            this.addDrawableChild(ButtonWidget.builder(Text.literal("§aОтпустить"), btn -> {
                AutoModerClient.releaseCheatCheck();
                this.clearAndInit();
            }).dimensions(x + w - 88, y + 92, 88, 20).build());
        }
    }

    private void initNotesWidgets(int x, int y, int w) {
        this.noteNickBox = new TextFieldWidget(this.textRenderer, x, y + 12, 115, 20, Text.literal("Ник"));
        this.noteNickBox.setMaxLength(24);
        this.addDrawableChild(this.noteNickBox);

        this.noteTextBox = new TextFieldWidget(this.textRenderer, x + 120, y + 12, w - 235, 20, Text.literal("Текст заметки"));
        this.noteTextBox.setMaxLength(120);
        this.addDrawableChild(this.noteTextBox);

        this.addDrawableChild(ButtonWidget.builder(Text.literal("§aСохранить"), btn -> {
            String n = this.noteNickBox.getText().trim();
            String t = this.noteTextBox.getText().trim();
            if (!n.isEmpty() && !t.isEmpty()) {
                AutoModerClient.saveNoteFromCommand(n, t);
                this.noteNickBox.setText("");
                this.noteTextBox.setText("");
                this.clearAndInit();
            }
        }).dimensions(x + w - 110, y + 12, 62, 20).build());

        this.addDrawableChild(ButtonWidget.builder(Text.literal("§cУдал."), btn -> {
            String n = this.noteNickBox.getText().trim();
            if (!n.isEmpty()) {
                AutoModerClient.deleteNoteFromCommand(n);
                this.noteNickBox.setText("");
                this.clearAndInit();
            }
        }).dimensions(x + w - 44, y + 12, 44, 20).build());
    }

    private void initLogsWidgets(int x, int y, int w) {
        this.addDrawableChild(ButtonWidget.builder(Text.literal("§7Очистить логи действий"), btn -> {
            AutoModerClient.actionLogs.clear();
            this.clearAndInit();
        }).dimensions(x, y, 160, 18).build());

        this.addDrawableChild(ButtonWidget.builder(Text.literal("§7Очистить лог чата"), btn -> {
            synchronized (AutoModerClient.chatViolationLogs) {
                AutoModerClient.chatViolationLogs.clear();
            }
            this.clearAndInit();
        }).dimensions(x + 168, y, 140, 18).build());
    }

    private void initStatsWidgets(int x, int y, int w) {
        AutoModerClient.ensureStatsPeriodCurrent();
        this.addDrawableChild(ButtonWidget.builder(Text.literal("§eСбросить дневную статистику"), btn -> {
            AutoModerClient.config.dailyPlaytimeMs = 0L;
            AutoModerClient.config.dailyBans = 0;
            AutoModerClient.config.dailyMutes = 0;
            AutoModerClient.config.dailyChecks = 0;
            AutoModerClient.saveConfig();
            this.clearAndInit();
        }).dimensions(x, y + 160, 185, 20).build());
    }

    private void initSettingsWidgets(int x, int y, int w) {
        this.discordNickBox = new TextFieldWidget(this.textRenderer, x + 135, y, w - 135, 20, Text.literal("Discord юз"));
        this.discordNickBox.setMaxLength(32);
        this.discordNickBox.setText(AutoModerClient.getDiscordNick());
        this.addDrawableChild(this.discordNickBox);

        this.twoIpTokenBox = new TextFieldWidget(this.textRenderer, x + 135, y + 28, w - 135, 20, Text.literal("2ip.io токен (опционально)"));
        this.twoIpTokenBox.setMaxLength(80);
        this.twoIpTokenBox.setText(AutoModerClient.config.twoIpToken != null ? AutoModerClient.config.twoIpToken : "");
        this.addDrawableChild(this.twoIpTokenBox);

        this.waitSecBox = new TextFieldWidget(this.textRenderer, x + 135, y + 56, 60, 20, Text.literal("Сек."));
        this.waitSecBox.setMaxLength(2);
        this.waitSecBox.setText(String.valueOf(AutoModerClient.config.waitSeconds));
        this.addDrawableChild(this.waitSecBox);

        this.addDrawableChild(ButtonWidget.builder(Text.literal("§aСохранить настройки"), btn -> {
            AutoModerClient.config.discordNick = this.discordNickBox.getText().trim();
            AutoModerClient.config.twoIpToken = this.twoIpTokenBox.getText().trim();
            try {
                int sec = Integer.parseInt(this.waitSecBox.getText().trim());
                AutoModerClient.config.waitSeconds = Math.max(1, Math.min(10, sec));
            } catch (NumberFormatException ignored) {
            }
            AutoModerClient.saveConfig();
            AutoModerClient.info("§aНастройки сохранены.");
            this.clearAndInit();
        }).dimensions(x, y + 90, 155, 22).build());

        this.addDrawableChild(ButtonWidget.builder(Text.literal("§bСинхронизировать Firebase"), btn ->
                DatabaseManager.syncAllAsync().thenRun(() ->
                        MinecraftClient.getInstance().execute(() ->
                                AutoModerClient.info("§aСинхронизация завершена!")))
        ).dimensions(x + 163, y + 90, 175, 22).build());
    }

    @Override
    public void render(DrawContext ctx, int mouseX, int mouseY, float delta) {
        // Фон панели
        ctx.fill(panelX, panelY, panelX + panelW, panelY + panelH, 0xE60B0F17);
        ctx.fill(panelX, panelY, panelX + panelW, panelY + 2, 0xFF38BDF8);
        ctx.fill(panelX, panelY + panelH - 1, panelX + panelW, panelY + panelH, 0xFF1E293B);
        ctx.fill(panelX, panelY, panelX + 1, panelY + panelH, 0xFF1E293B);
        ctx.fill(panelX + panelW - 1, panelY, panelX + panelW, panelY + panelH, 0xFF1E293B);

        String authBadge = DatabaseManager.isAuthorized()
                ? "§a[" + AutoModerClient.config.myNick + "]"
                : "§c[Не авторизован]";
        ctx.drawTextWithShadow(this.textRenderer, "§b§lAutoModer §7v1.0 " + authBadge, panelX + 12, panelY + 10, 0xFFFFFFFF);

        super.render(ctx, mouseX, mouseY, delta);

        int x = panelX + 16;

        if (!DatabaseManager.isAuthorized()) {
            int ay = panelY + 34;
            ctx.drawTextWithShadow(this.textRenderer, "§6§lАвторизация персонала", x, ay, 0xFFFFFFFF);
            ctx.drawTextWithShadow(this.textRenderer, "§7Введите ваш ник хелпера. После первой привязки ник закрепляется за этим ПК.", x, ay + 14, 0xFFFFFFFF);

            String statusColor = DatabaseManager.getAuthState() == DatabaseManager.AuthState.HWID_MISMATCH ? "§c" : "§e";
            ctx.drawTextWithShadow(this.textRenderer, "§7Статус: " + statusColor + DatabaseManager.getDetailedStatus(), x, ay + 30, 0xFFFFFFFF);
            ctx.drawTextWithShadow(this.textRenderer, "§8ID вашего устройства (HWID): §7" + DatabaseManager.getShortHwidPreview(), x, ay + 112, 0xFFFFFFFF);
            return;
        }

        int y = panelY + 58;

        switch (currentTab) {
            case MODULES -> {
                ctx.drawTextWithShadow(this.textRenderer, "§7Горячие клавиши: Вкл/Выкл мод — §e" + AutoModerClient.getToggleKeyName()
                        + "§7, Меню — §e" + AutoModerClient.getMenuKeyName(), x, y + 94, 0xFFFFFFFF);
                ctx.drawTextWithShadow(this.textRenderer, "§7Быстрые команды: §e/ww <ник>§7, §e/ipcheck <ник>§7, §e/ipcheck stop§7, §e/note§7, §e/qq", x, y + 110, 0xFFFFFFFF);
            }
            case CHECKS -> {
                ctx.drawTextWithShadow(this.textRenderer, "§7Ник игрока для проверки 5.1 или /ipcheck:", x, y + 2, 0xFFFFFFFF);
                if (AutoModerClient.activeCheatCheck != null) {
                    AutoModerClient.ActiveCheatCheck chk = AutoModerClient.activeCheatCheck;
                    long remSec = chk.getRemainingMs() / 1000L;
                    String timer = String.format("%02d:%02d", remSec / 60L, remSec % 60L);
                    ctx.drawTextWithShadow(this.textRenderer, "§6Активная проверка 5.1: §e" + chk.targetNick + " §7| Осталось: §e" + timer, x, y + 76, 0xFFFFFFFF);
                } else {
                    ctx.drawTextWithShadow(this.textRenderer, "§8Активных проверок 5.1 сейчас нет.", x, y + 76, 0xFFFFFFFF);
                }
            }
            case NOTES -> {
                ctx.drawTextWithShadow(this.textRenderer, "§7Добавить или обновить общую заметку на игрока:", x, y, 0xFFFFFFFF);
                Collection<DatabaseManager.PlayerNote> notes = DatabaseManager.getAllNotesSnapshot();
                int ny = y + 42;
                if (notes.isEmpty()) {
                    ctx.drawTextWithShadow(this.textRenderer, "§8Заметок пока нет.", x, ny, 0xFFFFFFFF);
                } else {
                    int shown = 0;
                    for (DatabaseManager.PlayerNote n : notes) {
                        if (shown++ >= 14) break;
                        ctx.drawTextWithShadow(this.textRenderer, "§8• §e" + n.nick() + "§7: §f" + n.text() + " §8(" + n.author() + ")", x, ny, 0xFFFFFFFF);
                        ny += 13;
                    }
                }
            }
            case LOGS -> {
                int ly = y + 26;
                ctx.drawTextWithShadow(this.textRenderer, "§6Последние действия мода:", x, ly, 0xFFFFFFFF);
                ly += 13;
                List<AutoModerClient.ActionLogEntry> logs = AutoModerClient.actionLogs;
                if (logs.isEmpty()) {
                    ctx.drawTextWithShadow(this.textRenderer, "§8Пока пусто.", x, ly, 0xFFFFFFFF);
                } else {
                    int count = Math.min(12, logs.size());
                    for (int i = 0; i < count; i++) {
                        AutoModerClient.ActionLogEntry e = logs.get(i);
                        ctx.drawTextWithShadow(this.textRenderer, "§8[" + e.time() + "] §e" + e.nick() + " §c[" + e.rule() + "] §7" + e.command(), x, ly, 0xFFFFFFFF);
                        ly += 12;
                    }
                }
            }
            case STATS -> {
                ctx.drawTextWithShadow(this.textRenderer, "§b§lСтатистика за сегодня (" + AutoModerClient.config.statsDayKey + "):", x, y + 4, 0xFFFFFFFF);
                ctx.drawTextWithShadow(this.textRenderer, "§7• Онлайн на сервере: §f" + AutoModerClient.formatDurationRussian(AutoModerClient.config.dailyPlaytimeMs), x + 8, y + 20, 0xFFFFFFFF);
                ctx.drawTextWithShadow(this.textRenderer, "§7• Выдано банов: §c" + AutoModerClient.config.dailyBans, x + 8, y + 34, 0xFFFFFFFF);
                ctx.drawTextWithShadow(this.textRenderer, "§7• Выдано мутов: §e" + AutoModerClient.config.dailyMutes, x + 8, y + 48, 0xFFFFFFFF);
                ctx.drawTextWithShadow(this.textRenderer, "§7• Проверок 5.1 (/ww): §a" + AutoModerClient.config.dailyChecks, x + 8, y + 62, 0xFFFFFFFF);

                ctx.drawTextWithShadow(this.textRenderer, "§d§lСтатистика за неделю (с " + AutoModerClient.config.statsWeekKey + "):", x, y + 86, 0xFFFFFFFF);
                ctx.drawTextWithShadow(this.textRenderer, "§7• Онлайн за неделю: §f" + AutoModerClient.formatDurationRussian(AutoModerClient.config.weeklyPlaytimeMs), x + 8, y + 102, 0xFFFFFFFF);
                ctx.drawTextWithShadow(this.textRenderer, "§7• Банов за неделю: §c" + AutoModerClient.config.weeklyBans, x + 8, y + 116, 0xFFFFFFFF);
                ctx.drawTextWithShadow(this.textRenderer, "§7• Мутов за неделю: §e" + AutoModerClient.config.weeklyMutes, x + 8, y + 130, 0xFFFFFFFF);
                ctx.drawTextWithShadow(this.textRenderer, "§7• Проверок за неделю: §a" + AutoModerClient.config.weeklyChecks, x + 8, y + 144, 0xFFFFFFFF);
            }
            case SETTINGS -> {
                ctx.drawTextWithShadow(this.textRenderer, "§7Discord для /ww:", x, y + 6, 0xFFFFFFFF);
                ctx.drawTextWithShadow(this.textRenderer, "§7API токен 2ip.io:", x, y + 34, 0xFFFFFFFF);
                ctx.drawTextWithShadow(this.textRenderer, "§7Ожидание причины (сек):", x, y + 62, 0xFFFFFFFF);
                ctx.drawTextWithShadow(this.textRenderer, "§8Защита аккаунта: §aАктивна (HWID " + DatabaseManager.getShortHwidPreview() + ")", x, y + 124, 0xFFFFFFFF);
            }
        }
    }

    @Override
    public boolean shouldPause() {
        return false;
    }
}
