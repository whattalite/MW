package com.automoder;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.Text;

import java.util.Collection;

public class AutoModerScreen extends Screen {

    private enum Tab {
        HOME("Главная"),
        CHECK_51("Проверка 5.1"),
        STATS("Статистика"),
        NOTES("Заметки (/note)"),
        SETTINGS("Настройки"),
        LOGS("Логи"),
        RULES("Правила");

        final String title;

        Tab(String title) {
            this.title = title;
        }
    }

    private Tab currentTab = Tab.HOME;

    private TextFieldWidget checkNickField;
    private TextFieldWidget noteNickField;
    private TextFieldWidget noteTextField;
    private TextFieldWidget myNickField;
    private TextFieldWidget discordField;

    private final int sidebarW = 148;
    private final int headerH = 38;

    public AutoModerScreen() {
        super(Text.literal("AutoModer"));
    }

    @Override
    protected void init() {
        this.clearChildren();

        this.addDrawableChild(ButtonWidget.builder(Text.literal("§c✕"), btn -> this.close())
                .dimensions(this.width - 28, 8, 20, 20)
                .build());

        Tab[] tabs = Tab.values();
        for (int i = 0; i < tabs.length; i++) {
            final Tab tab = tabs[i];
            int y = 44 + i * 22;
            String prefix = (tab == currentTab) ? "§b▶ " : "§7  ";
            this.addDrawableChild(ButtonWidget.builder(Text.literal(prefix + tab.title), btn -> {
                currentTab = tab;
                this.init();
            }).dimensions(8, y, sidebarW - 16, 19).build());
        }

        int contentX = sidebarW + 14;
        int contentW = this.width - contentX - 14;

        if (currentTab == Tab.HOME) {
            String toggleText = AutoModerClient.config.enabled ? "§a• ВКЛЮЧЕН" : "§c• ВЫКЛЮЧЕН";
            this.addDrawableChild(ButtonWidget.builder(Text.literal(toggleText), btn -> {
                if (!DatabaseManager.isAuthorized()) {
                    AutoModerClient.info("§cСначала привяжите ник во вкладке Настройки!");
                    return;
                }
                AutoModerClient.config.enabled = !AutoModerClient.config.enabled;
                AutoModerClient.saveConfig();
                this.init();
            }).dimensions(this.width - 126, 62, 100, 22).build());

            int btnY = this.height - 34;
            int gap = 10;
            int btnW = (contentW - gap * 2) / 3;

            this.addDrawableChild(ButtonWidget.builder(Text.literal("§cПроверка 5.1"), btn -> {
                currentTab = Tab.CHECK_51;
                this.init();
            }).dimensions(contentX, btnY, btnW, 22).build());

            this.addDrawableChild(ButtonWidget.builder(Text.literal("§eСтатистика"), btn -> {
                currentTab = Tab.STATS;
                this.init();
            }).dimensions(contentX + btnW + gap, btnY, btnW, 22).build());

            this.addDrawableChild(ButtonWidget.builder(Text.literal("§dЗаметки (/note)"), btn -> {
                currentTab = Tab.NOTES;
                this.init();
            }).dimensions(contentX + (btnW + gap) * 2, btnY, btnW, 22).build());

        } else if (currentTab == Tab.CHECK_51) {
            checkNickField = new TextFieldWidget(this.textRenderer, contentX + 12, 82, 190, 20, Text.literal("Ник игрока"));
            checkNickField.setMaxLength(24);
            checkNickField.setPlaceholder(Text.literal("Введите ник игрока..."));
            this.addDrawableChild(checkNickField);

            this.addDrawableChild(ButtonWidget.builder(Text.literal("§aВызвать (/ww)"), btn -> {
                String nick = checkNickField.getText().trim();
                if (!nick.isEmpty()) {
                    AutoModerClient.startCheatCheck(nick);
                    this.init();
                }
            }).dimensions(contentX + 210, 82, 115, 20).build());

            if (AutoModerClient.activeCheatCheck != null) {
                int actY = 148;
                this.addDrawableChild(ButtonWidget.builder(Text.literal("§e+1 мин"), btn -> {
                    if (AutoModerClient.activeCheatCheck != null) {
                        AutoModerClient.activeCheatCheck.endTimeMs += 60_000L;
                    }
                }).dimensions(contentX + 12, actY, 72, 20).build());

                this.addDrawableChild(ButtonWidget.builder(Text.literal("§cБан 5.1 (14d)"), btn -> {
                    AutoModerClient.finishCheatCheckWithBan();
                    this.init();
                }).dimensions(contentX + 90, actY, 105, 20).build());

                this.addDrawableChild(ButtonWidget.builder(Text.literal("§aОтпустить"), btn -> {
                    AutoModerClient.releaseCheatCheck();
                    this.init();
                }).dimensions(contentX + 201, actY, 90, 20).build());
            }

        } else if (currentTab == Tab.STATS) {
            this.addDrawableChild(ButtonWidget.builder(Text.literal("§cСбросить дневную"), btn -> {
                AutoModerClient.config.dailyPlaytimeMs = 0L;
                AutoModerClient.config.dailyBans = 0;
                AutoModerClient.config.dailyMutes = 0;
                AutoModerClient.config.dailyChecks = 0;
                AutoModerClient.saveConfig();
                AutoModerClient.info("§eДневная статистика сброшена.");
                this.init();
            }).dimensions(contentX, this.height - 34, 145, 20).build());

            this.addDrawableChild(ButtonWidget.builder(Text.literal("§cСбросить недельную"), btn -> {
                AutoModerClient.config.weeklyPlaytimeMs = 0L;
                AutoModerClient.config.weeklyBans = 0;
                AutoModerClient.config.weeklyMutes = 0;
                AutoModerClient.config.weeklyChecks = 0;
                AutoModerClient.saveConfig();
                AutoModerClient.info("§eНедельная статистика сброшена.");
                this.init();
            }).dimensions(contentX + 153, this.height - 34, 155, 20).build());

        } else if (currentTab == Tab.NOTES) {
            noteNickField = new TextFieldWidget(this.textRenderer, contentX + 10, 74, 110, 20, Text.literal("Ник"));
            noteNickField.setMaxLength(24);
            noteNickField.setPlaceholder(Text.literal("Ник игрока"));
            this.addDrawableChild(noteNickField);

            int textW = Math.max(120, contentW - 230);
            noteTextField = new TextFieldWidget(this.textRenderer, contentX + 126, 74, textW, 20, Text.literal("Текст заметки"));
            noteTextField.setMaxLength(140);
            noteTextField.setPlaceholder(Text.literal("Текст заметки..."));
            this.addDrawableChild(noteTextField);

            this.addDrawableChild(ButtonWidget.builder(Text.literal("§a+"), btn -> {
                String n = noteNickField.getText().trim();
                String t = noteTextField.getText().trim();
                if (!n.isEmpty() && !t.isEmpty()) {
                    AutoModerClient.saveNoteFromCommand(n, t);
                    noteNickField.setText("");
                    noteTextField.setText("");
                }
            }).dimensions(contentX + 132 + textW, 74, 34, 20).build());

            this.addDrawableChild(ButtonWidget.builder(Text.literal("§cDel"), btn -> {
                String n = noteNickField.getText().trim();
                if (!n.isEmpty()) {
                    AutoModerClient.deleteNoteFromCommand(n);
                    noteNickField.setText("");
                }
            }).dimensions(contentX + 170 + textW, 74, 42, 20).build());

        } else if (currentTab == Tab.SETTINGS) {
            int y = 56;
            int btnW = Math.min(285, contentW - 20);

            this.addDrawableChild(ButtonWidget.builder(
                    Text.literal("Авто-Дон (листы + /hist server:surv-X): " + (AutoModerClient.config.autoPunishDonators ? "§aВКЛ" : "§cВЫКЛ")),
                    btn -> {
                        AutoModerClient.config.autoPunishDonators = !AutoModerClient.config.autoPunishDonators;
                        AutoModerClient.saveConfig();
                        this.init();
                    }).dimensions(contentX + 10, y, btnW, 20).build());

            y += 26;
            this.addDrawableChild(ButtonWidget.builder(
                    Text.literal("Авто 5.3 (подсеть IP /iphist): " + (AutoModerClient.config.autoCheck53 ? "§aВКЛ" : "§cВЫКЛ")),
                    btn -> {
                        AutoModerClient.config.autoCheck53 = !AutoModerClient.config.autoCheck53;
                        AutoModerClient.saveConfig();
                        this.init();
                    }).dimensions(contentX + 10, y, btnW, 20).build());

            y += 26;
            this.addDrawableChild(ButtonWidget.builder(
                    Text.literal("Чит-радар (KA / Reach / AKB / Crit / Totem): " + (AutoModerClient.config.cheatRadarEnabled ? "§aВКЛ" : "§cВЫКЛ")),
                    btn -> {
                        AutoModerClient.config.cheatRadarEnabled = !AutoModerClient.config.cheatRadarEnabled;
                        AutoModerClient.saveConfig();
                        this.init();
                    }).dimensions(contentX + 10, y, btnW, 20).build());

            y += 26;
            this.addDrawableChild(ButtonWidget.builder(
                    Text.literal("Ждать 2-ю строку причины: " + (AutoModerClient.config.waitForReason ? "§aВКЛ (" + AutoModerClient.config.waitSeconds + "с)" : "§cВЫКЛ")),
                    btn -> {
                        AutoModerClient.config.waitForReason = !AutoModerClient.config.waitForReason;
                        AutoModerClient.saveConfig();
                        this.init();
                    }).dimensions(contentX + 10, y, btnW, 20).build());

            y += 34;
            myNickField = new TextFieldWidget(this.textRenderer, contentX + 10, y, 165, 20, Text.literal("Ваш ник"));
            myNickField.setMaxLength(24);
            myNickField.setText(AutoModerClient.config.myNick != null ? AutoModerClient.config.myNick : "");
            myNickField.setPlaceholder(Text.literal("Ваш ник в игре"));
            this.addDrawableChild(myNickField);

            this.addDrawableChild(ButtonWidget.builder(Text.literal("§aПривязать ник"), btn -> {
                String nick = myNickField.getText().trim();
                if (!nick.isEmpty()) {
                    AutoModerClient.config.myNick = nick;
                    AutoModerClient.saveConfig();
                    DatabaseManager.registerNickAsync(nick).thenRun(() -> {
                        if (this.client != null) {
                            this.client.execute(this::init);
                        }
                    });
                }
            }).dimensions(contentX + 182, y, 115, 20).build());

            y += 30;
            discordField = new TextFieldWidget(this.textRenderer, contentX + 10, y, 165, 20, Text.literal("Ваш Discord"));
            discordField.setMaxLength(40);
            discordField.setText(AutoModerClient.config.discordNick != null ? AutoModerClient.config.discordNick : "yostaaa");
            discordField.setPlaceholder(Text.literal("Discord юз для /ww"));
            this.addDrawableChild(discordField);

            this.addDrawableChild(ButtonWidget.builder(Text.literal("§bСохранить ДС"), btn -> {
                AutoModerClient.config.discordNick = discordField.getText().trim();
                AutoModerClient.saveConfig();
                AutoModerClient.info("§aDiscord сохранён: §b" + AutoModerClient.getDiscordNick());
                this.init();
            }).dimensions(contentX + 182, y, 115, 20).build());
        }
    }

    @Override
    public void renderBackground(DrawContext ctx, int mouseX, int mouseY, float delta) {
        ctx.fill(0, 0, this.width, this.height, 0xE60B0F17);
    }

    @Override
    public void render(DrawContext ctx, int mouseX, int mouseY, float delta) {
        this.renderBackground(ctx, mouseX, mouseY, delta);
        AutoModerClient.ensureStatsPeriodCurrent();

        ctx.fill(0, 0, sidebarW, this.height, 0xFF111622);
        ctx.fill(sidebarW, 0, sidebarW + 1, this.height, 0xFF1E293B);

        ctx.drawText(this.textRenderer, "§b■ §fAutoModer", 14, 14, 0xFFFFFFFF, true);
        ctx.drawText(this.textRenderer, "§7survival 1.21.11", 24, 26, 0xFF94A3B8, false);

        String nick = (AutoModerClient.config.myNick != null && !AutoModerClient.config.myNick.isBlank())
                ? AutoModerClient.config.myNick : "Не привязан";
        String accessStr = DatabaseManager.isAuthorized() ? "§aДоступ: ОК" : "§cДоступ: НЕТ";
        ctx.drawText(this.textRenderer, "§a● §f" + nick, 14, this.height - 28, 0xFFFFFFFF, true);
        ctx.drawText(this.textRenderer, accessStr, 24, this.height - 16, 0xFF94A3B8, false);

        int contentX = sidebarW + 14;
        int contentW = this.width - contentX - 14;
        ctx.drawText(this.textRenderer, "§f" + currentTab.title, contentX, 14, 0xFFFFFFFF, true);
        ctx.fill(contentX, headerH, this.width - 14, headerH + 1, 0xFF1E293B);

        if (currentTab == Tab.HOME) {
            renderHomeTab(ctx, contentX, contentW);
        } else if (currentTab == Tab.CHECK_51) {
            renderCheck51Tab(ctx, contentX, contentW);
        } else if (currentTab == Tab.STATS) {
            renderStatsTab(ctx, contentX, contentW);
        } else if (currentTab == Tab.NOTES) {
            renderNotesTab(ctx, contentX, contentW);
        } else if (currentTab == Tab.SETTINGS) {
            renderSettingsTab(ctx, contentX, contentW);
        } else if (currentTab == Tab.LOGS) {
            renderLogsTab(ctx, contentX, contentW);
        } else if (currentTab == Tab.RULES) {
            renderRulesTab(ctx, contentX, contentW);
        }

        super.render(ctx, mouseX, mouseY, delta);
    }

    private void renderHomeTab(DrawContext ctx, int x, int w) {
        drawCard(ctx, x, 48, w, 48);
        ctx.drawText(this.textRenderer, "§fСтатус базы данных", x + 12, 57, 0xFFFFFFFF, true);
        String dbStatus = DatabaseManager.isAuthorized()
                ? "§aАвторизован (" + AutoModerClient.config.myNick + ")"
                : "§cНе авторизован (" + DatabaseManager.getDetailedStatus() + ")";
        ctx.drawText(this.textRenderer, dbStatus, x + 12, 72, 0xFFFFFFFF, false);

        int cardY = 104;
        int gap = 8;
        int cardW = (w - gap * 2) / 3;

        drawCard(ctx, x, cardY, cardW, 44);
        ctx.drawText(this.textRenderer, "§b▤ §fСегодня", x + 10, cardY + 9, 0xFFFFFFFF, true);
        ctx.drawText(this.textRenderer, "§7Б:§c" + AutoModerClient.config.dailyBans + " §7М:§e" + AutoModerClient.config.dailyMutes + " §7П:§b" + AutoModerClient.config.dailyChecks, x + 10, cardY + 25, 0xFF94A3B8, false);

        drawCard(ctx, x + cardW + gap, cardY, cardW, 44);
        ctx.drawText(this.textRenderer, "§e▤ §fЗа неделю", x + cardW + gap + 10, cardY + 9, 0xFFFFFFFF, true);
        ctx.drawText(this.textRenderer, "§7Б:§c" + AutoModerClient.config.weeklyBans + " §7М:§e" + AutoModerClient.config.weeklyMutes + " §7П:§b" + AutoModerClient.config.weeklyChecks, x + cardW + gap + 10, cardY + 25, 0xFF94A3B8, false);

        drawCard(ctx, x + (cardW + gap) * 2, cardY, cardW, 44);
        ctx.drawText(this.textRenderer, "§6⌨ §f" + AutoModerClient.getMenuKeyName() + " / " + AutoModerClient.getToggleKeyName(), x + (cardW + gap) * 2 + 10, cardY + 9, 0xFFFFFFFF, true);
        ctx.drawText(this.textRenderer, "§7Меню / Пауза", x + (cardW + gap) * 2 + 10, cardY + 25, 0xFF94A3B8, false);

        int modY = 156;
        int modH = this.height - modY - 42;
        drawCard(ctx, x, modY, w, modH);
        ctx.drawText(this.textRenderer, "§fАктивные модули (Survival 1.21.11)", x + 12, modY + 10, 0xFFFFFFFF, true);

        int ly = modY + 27;
        ctx.drawText(this.textRenderer, "§a✔ §fАвто-Дон (" + (AutoModerClient.config.autoPunishDonators ? "§aВКЛ" : "§cВЫКЛ") + "§f): листы + /hist server:surv-X + сверка 4ч", x + 12, ly, 0xFFE2E8F0, false);
        ly += 15;
        ctx.drawText(this.textRenderer, "§a✔ §f5.3 Авто + Буфер: подсеть IP /24 (/iphist) + /realname для ~ников", x + 12, ly, 0xFFE2E8F0, false);
        ly += 15;
        ctx.drawText(this.textRenderer, "§a✔ §fПроверка /ww: /tpohere + /freezetroll + /effect clear + таймер 05:00", x + 12, ly, 0xFFE2E8F0, false);
        ly += 15;
        ctx.drawText(this.textRenderer, "§a✔ §fЧит-радар (" + (AutoModerClient.config.cheatRadarEnabled ? "§aВКЛ" : "§cВЫКЛ") + "§f): KA, Reach, AKB, Crit, Totem (без Speed)", x + 12, ly, 0xFFE2E8F0, false);
        ly += 15;
        int notesCount = DatabaseManager.getAllNotesSnapshot().size();
        ctx.drawText(this.textRenderer, "§a✔ §fЗаметок в БД: " + notesCount + " • Команды: /note, /delnote, /notes, /qq", x + 12, ly, 0xFFE2E8F0, false);
    }

    private void renderStatsTab(DrawContext ctx, int x, int w) {
        int colGap = 12;
        int colW = (w - colGap) / 2;
        int cardH = this.height - 92;

        // Левая карточка — Ежедневная статистика
        drawCard(ctx, x, 48, colW, cardH);
        ctx.drawText(this.textRenderer, "§b§lЕжедневная статистика", x + 12, 58, 0xFFFFFFFF, true);
        ctx.drawText(this.textRenderer, "§7Дата: §f" + AutoModerClient.config.statsDayKey, x + 12, 72, 0xFF94A3B8, false);
        ctx.fill(x + 12, 85, x + colW - 12, 86, 0xFF1E293B);

        int dy = 94;
        ctx.drawText(this.textRenderer, "§7Онлайн за день: §a" + AutoModerClient.formatDurationRussian(AutoModerClient.config.dailyPlaytimeMs), x + 12, dy, 0xFFE2E8F0, false);
        dy += 18;
        ctx.drawText(this.textRenderer, "§7Выдано банов: §c" + AutoModerClient.config.dailyBans, x + 12, dy, 0xFFE2E8F0, false);
        dy += 18;
        ctx.drawText(this.textRenderer, "§7Выдано мутов: §e" + AutoModerClient.config.dailyMutes, x + 12, dy, 0xFFE2E8F0, false);
        dy += 18;
        ctx.drawText(this.textRenderer, "§7Проверок 5.1 (/ww): §b" + AutoModerClient.config.dailyChecks, x + 12, dy, 0xFFE2E8F0, false);
        dy += 20;
        int dailyTotal = AutoModerClient.config.dailyBans + AutoModerClient.config.dailyMutes + AutoModerClient.config.dailyChecks;
        ctx.drawText(this.textRenderer, "§7Всего действий: §f" + dailyTotal, x + 12, dy, 0xFFFFFFFF, true);

        // Правая карточка — Еженедельная статистика
        int rx = x + colW + colGap;
        drawCard(ctx, rx, 48, colW, cardH);
        ctx.drawText(this.textRenderer, "§e§lЕженедельная статистика", rx + 12, 58, 0xFFFFFFFF, true);
        ctx.drawText(this.textRenderer, "§7Неделя с пн: §f" + AutoModerClient.config.statsWeekKey, rx + 12, 72, 0xFF94A3B8, false);
        ctx.fill(rx + 12, 85, rx + colW - 12, 86, 0xFF1E293B);

        int wy = 94;
        ctx.drawText(this.textRenderer, "§7Онлайн за неделю: §a" + AutoModerClient.formatDurationRussian(AutoModerClient.config.weeklyPlaytimeMs), rx + 12, wy, 0xFFE2E8F0, false);
        wy += 18;
        ctx.drawText(this.textRenderer, "§7Выдано банов: §c" + AutoModerClient.config.weeklyBans, rx + 12, wy, 0xFFE2E8F0, false);
        wy += 18;
        ctx.drawText(this.textRenderer, "§7Выдано мутов: §e" + AutoModerClient.config.weeklyMutes, rx + 12, wy, 0xFFE2E8F0, false);
        wy += 18;
        ctx.drawText(this.textRenderer, "§7Проверок 5.1 (/ww): §b" + AutoModerClient.config.weeklyChecks, rx + 12, wy, 0xFFE2E8F0, false);
        wy += 20;
        int weeklyTotal = AutoModerClient.config.weeklyBans + AutoModerClient.config.weeklyMutes + AutoModerClient.config.weeklyChecks;
        ctx.drawText(this.textRenderer, "§7Всего действий: §f" + weeklyTotal, rx + 12, wy, 0xFFFFFFFF, true);
    }

    private void renderCheck51Tab(DrawContext ctx, int x, int w) {
        drawCard(ctx, x, 48, w, 66);
        ctx.drawText(this.textRenderer, "§fВызов игрока на проверку читов (/ww <ник>)", x + 12, 58, 0xFFFFFFFF, true);
        ctx.drawText(this.textRenderer, "§7Команды: §f/tpohere §7→ §f/freezetroll §7→ §f/effect clear §7→ чат (ДС: §b" + AutoModerClient.getDiscordNick() + "§7)", x + 12, 70, 0xFF94A3B8, false);

        if (AutoModerClient.activeCheatCheck != null) {
            AutoModerClient.ActiveCheatCheck chk = AutoModerClient.activeCheatCheck;
            long remSec = chk.getRemainingMs() / 1000L;
            String timer = String.format("%02d:%02d", remSec / 60L, remSec % 60L);

            drawCard(ctx, x, 122, w, 58);
            ctx.drawText(this.textRenderer, "§6Активная проверка: §e" + chk.targetNick + "  §7|  Таймер: §c" + timer, x + 12, 132, 0xFFFFFFFF, true);
        } else {
            drawCard(ctx, x, 122, w, 44);
            ctx.drawText(this.textRenderer, "§7Активных проверок сейчас нет. Введите ник выше или используйте §e/ww <ник>§7.", x + 12, 138, 0xFF94A3B8, false);
        }
    }

    private void renderNotesTab(DrawContext ctx, int x, int w) {
        drawCard(ctx, x, 48, w, this.height - 62);
        ctx.drawText(this.textRenderer, "§fОбщие заметки на игроков (/note <ник> <текст>, /delnote <ник>, /notes):", x + 12, 58, 0xFFFFFFFF, true);

        Collection<DatabaseManager.PlayerNote> notes = DatabaseManager.getAllNotesSnapshot();
        int y = 104;
        if (notes.isEmpty()) {
            ctx.drawText(this.textRenderer, "§7Список заметок пока пуст.", x + 12, y, 0xFF94A3B8, false);
        } else {
            int shown = 0;
            for (DatabaseManager.PlayerNote n : notes) {
                if (shown >= 9) break;
                ctx.drawText(this.textRenderer, "§d• §e" + n.nick() + "§7: §f" + n.text() + " §8(от " + n.author() + ")", x + 12, y, 0xFFE2E8F0, false);
                y += 14;
                shown++;
            }
        }
    }

    private void renderSettingsTab(DrawContext ctx, int x, int w) {
        drawCard(ctx, x, 48, w, this.height - 62);
    }

    private void renderLogsTab(DrawContext ctx, int x, int w) {
        drawCard(ctx, x, 48, w, this.height - 62);
        ctx.drawText(this.textRenderer, "§fПоследние действия мода (баны / муты / проверки):", x + 12, 58, 0xFFFFFFFF, true);

        int y = 76;
        synchronized (AutoModerClient.actionLogs) {
            if (AutoModerClient.actionLogs.isEmpty()) {
                ctx.drawText(this.textRenderer, "§7Лог действий пока пуст.", x + 12, y, 0xFF94A3B8, false);
            } else {
                int max = Math.min(11, AutoModerClient.actionLogs.size());
                for (int i = 0; i < max; i++) {
                    AutoModerClient.ActionLogEntry e = AutoModerClient.actionLogs.get(i);
                    ctx.drawText(this.textRenderer, "§8[" + e.time() + "] §e" + e.nick() + " §c[" + e.rule() + "] §7→ §f" + e.command(), x + 12, y, 0xFFE2E8F0, false);
                    y += 14;
                }
            }
        }
    }

    private void renderRulesTab(DrawContext ctx, int x, int w) {
        drawCard(ctx, x, 48, w, this.height - 62);
        int y = 58;
        ctx.drawText(this.textRenderer, "§fЗапрещённые пункты для донатеров (Авто-Дон):", x + 12, y, 0xFFFFFFFF, true);
        y += 18;
        ctx.drawText(this.textRenderer, "§eВсе наказания: §f1.0 – 5.0 (запрещены полностью)", x + 12, y, 0xFFE2E8F0, false);
        y += 16;
        ctx.drawText(this.textRenderer, "§cБан (5.12, 4h): §f5.2–5.4, 5.17, 5.19, 6.1, 6.4, 7.1–7.3, 8.2", x + 12, y, 0xFFE2E8F0, false);
        y += 16;
        ctx.drawText(this.textRenderer, "§6Мут (5.13, 2h): §f5.1–5.10, 5.12–5.16, 5.18–5.19, 6.2–6.4, 7.4–7.10, 8.1–8.2, 9.1–9.7, 10.0", x + 12, y, 0xFFE2E8F0, false);
        y += 16;
        ctx.drawText(this.textRenderer, "§bКик / Варн (5.14 / 5.15, 1h): §f5.1–5.7, 5.9–5.10, 5.12–5.19, 6.1–8.2, 9.1–10.0", x + 12, y, 0xFFE2E8F0, false);
        y += 22;
        ctx.drawText(this.textRenderer, "§aКоманды: §f/note, /delnote, /notes, /qq, /ww <ник>, /wwban, /automoder sync", x + 12, y, 0xFF94A3B8, false);
    }

    private void drawCard(DrawContext ctx, int x, int y, int w, int h) {
        ctx.fill(x, y, x + w, y + h, 0xFF131926);
        ctx.fill(x, y, x + w, y + 1, 0xFF1E293B);
        ctx.fill(x, y + h - 1, x + w, y + h, 0xFF1E293B);
        ctx.fill(x, y, x + 1, y + h, 0xFF1E293B);
        ctx.fill(x + w - 1, y, x + w, y + h, 0xFF1E293B);
    }

    @Override
    public boolean shouldPause() {
        return false;
    }
}
