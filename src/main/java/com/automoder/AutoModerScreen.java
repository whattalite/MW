package com.automoder;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.Text;

import java.util.List;

public class AutoModerScreen extends Screen {

    private enum Tab {
        MAIN("Основные"),
        LOGS("Логи действий"),
        CHAT("Нарушения чата"),
        STATS("Статистика");

        final String title;

        Tab(String title) {
            this.title = title;
        }
    }

    private Tab currentTab = Tab.MAIN;
    private int scrollOffset = 0;

    private TextFieldWidget nickField;
    private TextFieldWidget discordField;

    public AutoModerScreen() {
        super(Text.literal("AutoModer — Панель управления"));
    }

    @Override
    protected void init() {
        super.init();
        this.clearChildren();

        int panelW = 360;
        int left = (this.width - panelW) / 2;
        int top = 28;

        // Вкладки
        Tab[] tabs = Tab.values();
        int tabW = (panelW - (tabs.length - 1) * 4) / tabs.length;
        for (int i = 0; i < tabs.length; i++) {
            final Tab tab = tabs[i];
            String label = (tab == currentTab ? "§e▶ " : "§7") + tab.title;
            this.addDrawableChild(ButtonWidget.builder(Text.literal(label), btn -> {
                currentTab = tab;
                scrollOffset = 0;
                this.init();
            }).dimensions(left + i * (tabW + 4), top, tabW, 20).build());
        }

        int contentTop = top + 30;

        if (currentTab == Tab.MAIN) {
            initMainTab(left, contentTop, panelW);
        } else if (currentTab == Tab.LOGS || currentTab == Tab.CHAT) {
            this.addDrawableChild(ButtonWidget.builder(Text.literal("Очистить список"), btn -> {
                if (currentTab == Tab.LOGS) {
                    AutoModerClient.actionLogs.clear();
                } else {
                    AutoModerClient.chatViolationLogs.clear();
                }
                scrollOffset = 0;
            }).dimensions(left, this.height - 52, 130, 20).build());
        }

        // Кнопка закрытия
        this.addDrawableChild(ButtonWidget.builder(Text.literal("Закрыть"), btn -> this.close())
                .dimensions(left + panelW - 90, this.height - 52, 90, 20).build());
    }

    private void initMainTab(int left, int top, int panelW) {
        AutoModerClient.ModConfig cfg = AutoModerClient.config;
        int halfW = (panelW - 8) / 2;
        int y = top;

        // 1. Статус мода и Авто 5.3
        this.addDrawableChild(ButtonWidget.builder(
                Text.literal("Мод: " + (cfg.enabled ? "§aВКЛ" : "§cВЫКЛ")),
                btn -> {
                    if (!DatabaseManager.isAuthorized()) {
                        AutoModerClient.info("§cСначала привяжите ник через /automoder reg <ник>");
                        return;
                    }
                    cfg.enabled = !cfg.enabled;
                    AutoModerClient.saveConfig();
                    btn.setMessage(Text.literal("Мод: " + (cfg.enabled ? "§aВКЛ" : "§cВЫКЛ")));
                }
        ).dimensions(left, y, halfW, 20).build());

        this.addDrawableChild(ButtonWidget.builder(
                Text.literal("Авто 5.3 (/alts): " + (cfg.autoCheck53 ? "§aВКЛ" : "§cВЫКЛ")),
                btn -> {
                    cfg.autoCheck53 = !cfg.autoCheck53;
                    AutoModerClient.saveConfig();
                    btn.setMessage(Text.literal("Авто 5.3 (/alts): " + (cfg.autoCheck53 ? "§aВКЛ" : "§cВЫКЛ")));
                }
        ).dimensions(left + halfW + 8, y, halfW, 20).build());
        y += 24;

        // 2. Авто-Дон (чат + листы + /doninfo + /hist) и Чит-радар
        this.addDrawableChild(ButtonWidget.builder(
                Text.literal("Авто-Дон (эксп.): " + (cfg.autoPunishDonators ? "§aВКЛ" : "§cВЫКЛ")),
                btn -> {
                    cfg.autoPunishDonators = !cfg.autoPunishDonators;
                    AutoModerClient.saveConfig();
                    btn.setMessage(Text.literal("Авто-Дон (эксп.): " + (cfg.autoPunishDonators ? "§aВКЛ" : "§cВЫКЛ")));
                }
        ).dimensions(left, y, halfW, 20).build());

        this.addDrawableChild(ButtonWidget.builder(
                Text.literal("Чит-радар: " + (cfg.cheatRadarEnabled ? "§aВКЛ" : "§cВЫКЛ")),
                btn -> {
                    cfg.cheatRadarEnabled = !cfg.cheatRadarEnabled;
                    AutoModerClient.saveConfig();
                    btn.setMessage(Text.literal("Чит-радар: " + (cfg.cheatRadarEnabled ? "§aВКЛ" : "§cВЫКЛ")));
                }
        ).dimensions(left + halfW + 8, y, halfW, 20).build());
        y += 24;

        // 3. Ожидание 2-й строки причины (буфер) и время ожидания
        this.addDrawableChild(ButtonWidget.builder(
                Text.literal("Ждать причину: " + (cfg.waitForReason ? "§aДА" : "§cНЕТ")),
                btn -> {
                    cfg.waitForReason = !cfg.waitForReason;
                    AutoModerClient.saveConfig();
                    btn.setMessage(Text.literal("Ждать причину: " + (cfg.waitForReason ? "§aДА" : "§cНЕТ")));
                }
        ).dimensions(left, y, halfW, 20).build());

        this.addDrawableChild(ButtonWidget.builder(
                Text.literal("Таймаут причины: §e" + cfg.waitSeconds + "с"),
                btn -> {
                    cfg.waitSeconds = (cfg.waitSeconds >= 10) ? 1 : cfg.waitSeconds + 1;
                    AutoModerClient.saveConfig();
                    btn.setMessage(Text.literal("Таймаут причины: §e" + cfg.waitSeconds + "с"));
                }
        ).dimensions(left + halfW + 8, y, halfW, 20).build());
        y += 30;

        // 4. Поле ника модератора + привязка
        nickField = new TextFieldWidget(this.textRenderer, left, y + 11, panelW - 96, 18, Text.literal("Ваш ник"));
        nickField.setMaxLength(20);
        nickField.setText(cfg.myNick != null ? cfg.myNick : "");
        this.addDrawableChild(nickField);

        this.addDrawableChild(ButtonWidget.builder(Text.literal("Привязать"), btn -> {
            String entered = nickField.getText().trim();
            if (!entered.isEmpty()) {
                DatabaseManager.registerNickAsync(entered).thenAccept(state ->
                        MinecraftClient.getInstance().execute(() -> {
                            if (state == DatabaseManager.AuthState.AUTHORIZED) {
                                AutoModerClient.info("§aНик §e" + entered + " §aуспешно привязан!");
                            } else {
                                AutoModerClient.info("§cОшибка: §e" + DatabaseManager.getDetailedStatus());
                            }
                        }));
            }
        }).dimensions(left + panelW - 90, y + 10, 90, 20).build());
        y += 36;

        // 5. Поле Discord для /ww + сохранение
        discordField = new TextFieldWidget(this.textRenderer, left, y + 11, panelW - 96, 18, Text.literal("Discord для /ww"));
        discordField.setMaxLength(36);
        discordField.setText(AutoModerClient.getDiscordNick());
        this.addDrawableChild(discordField);

        this.addDrawableChild(ButtonWidget.builder(Text.literal("Сохранить ДС"), btn -> {
            String ds = discordField.getText().trim();
            if (!ds.isEmpty()) {
                cfg.discordNick = ds;
                AutoModerClient.saveConfig();
                AutoModerClient.info("§aДискорд для /ww сохранён: §b" + ds);
            }
        }).dimensions(left + panelW - 90, y + 10, 90, 20).build());
        y += 38;

        // 6. Синхронизация БД
        this.addDrawableChild(ButtonWidget.builder(Text.literal("Синхронизировать базу хелперов и заметок"), btn -> {
            btn.active = false;
            DatabaseManager.syncAllAsync().thenRun(() ->
                    MinecraftClient.getInstance().execute(() -> {
                        btn.active = true;
                        AutoModerClient.info("§aБаза обновлена! Хелперов: §e" + DatabaseManager.getHelpersSnapshot().size()
                                + "§a, заметок: §e" + DatabaseManager.getAllNotesSnapshot().size());
                    }));
        }).dimensions(left, y, panelW, 20).build());
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        if (currentTab == Tab.LOGS || currentTab == Tab.CHAT) {
            int maxItems = (currentTab == Tab.LOGS)
                    ? AutoModerClient.actionLogs.size()
                    : AutoModerClient.chatViolationLogs.size();
            int visibleRows = Math.max(1, (this.height - 135) / 14);
            int maxScroll = Math.max(0, maxItems - visibleRows);

            if (verticalAmount < 0) {
                scrollOffset = Math.min(maxScroll, scrollOffset + 1);
            } else if (verticalAmount > 0) {
                scrollOffset = Math.max(0, scrollOffset - 1);
            }
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount);
    }

    @Override
    public void renderBackground(DrawContext context, int mouseX, int mouseY, float delta) {
        context.fill(0, 0, this.width, this.height, 0x70000000);
    }

    @Override
    public void render(DrawContext ctx, int mouseX, int mouseY, float delta) {
        int panelW = 360;
        int left = (this.width - panelW) / 2;
        int top = 10;
        int bottom = this.height - 24;

        // Фон панели
        ctx.fill(left - 8, top, left + panelW + 8, bottom, 0xD90E1117);
        drawBorder(ctx, left - 8, top, panelW + 16, bottom - top, 0xFF334155);

        // Заголовок
        String statusBadge = DatabaseManager.isAuthorized()
                ? "§a[Активен]"
                : "§c[" + DatabaseManager.getDetailedStatus() + "]";
        ctx.drawText(this.textRenderer, "§6§lAutoModer §r" + statusBadge, left, top + 6, 0xFFFFFFFF, true);

        String bindsHint = "§8Бинды: §7" + AutoModerClient.getToggleKeyName() + " §8(вкл/выкл) | §7" + AutoModerClient.getMenuKeyName() + " §8(меню)";
        int hintW = this.textRenderer.getWidth(bindsHint);
        ctx.drawText(this.textRenderer, bindsHint, left + panelW - hintW, top + 6, 0xFF94A3B8, false);

        super.render(ctx, mouseX, mouseY, delta);

        int contentTop = 58;
        if (currentTab == Tab.MAIN) {
            renderMainLabels(ctx, left, contentTop);
        } else if (currentTab == Tab.LOGS) {
            renderActionLogs(ctx, left, contentTop, panelW, bottom - 34);
        } else if (currentTab == Tab.CHAT) {
            renderChatLogs(ctx, left, contentTop, panelW, bottom - 34);
        } else if (currentTab == Tab.STATS) {
            renderStatsTab(ctx, left, contentTop, panelW);
        }
    }

    private void renderMainLabels(DrawContext ctx, int left, int top) {
        int nickLabelY = top + 78;
        int dsLabelY = top + 114;
        ctx.drawText(this.textRenderer, "§7Ваш игровой ник (для БД и проверки 9.8):", left, nickLabelY, 0xFFCBD5E1, false);
        ctx.drawText(this.textRenderer, "§7Ваш Discord (подставляется в /ww):", left, dsLabelY, 0xFFCBD5E1, false);

        int infoY = top + 178;
        ctx.drawText(this.textRenderer,
                "§8Хелперов в базе: §7" + DatabaseManager.getHelpersSnapshot().size()
                        + "   §8Общих заметок: §7" + DatabaseManager.getAllNotesSnapshot().size(),
                left, infoY, 0xFF94A3B8, false);
    }

    private void renderActionLogs(DrawContext ctx, int left, int top, int width, int maxY) {
        List<AutoModerClient.ActionLogEntry> logs = AutoModerClient.actionLogs;
        if (logs.isEmpty()) {
            ctx.drawText(this.textRenderer, "§7Журнал выполненных команд пуст.", left, top + 6, 0xFF94A3B8, false);
            return;
        }

        int y = top + 4;
        for (int i = scrollOffset; i < logs.size(); i++) {
            if (y + 12 > maxY) break;
            AutoModerClient.ActionLogEntry e = logs.get(i);
            String line = "§8[" + e.time() + "] §e" + e.nick() + " §7[" + e.rule() + "] §f" + e.command();
            ctx.drawText(this.textRenderer, trimToWidth(line, width), left, y, 0xFFE2E8F0, false);
            y += 14;
        }
    }

    private void renderChatLogs(DrawContext ctx, int left, int top, int width, int maxY) {
        List<AutoModerClient.ChatViolationEntry> logs = AutoModerClient.chatViolationLogs;
        if (logs.isEmpty()) {
            ctx.drawText(this.textRenderer, "§7Нарушений в чате пока не зафиксировано.", left, top + 6, 0xFF94A3B8, false);
            return;
        }

        int y = top + 4;
        for (int i = logs.size() - 1 - scrollOffset; i >= 0; i--) {
            if (y + 12 > maxY) break;
            AutoModerClient.ChatViolationEntry e = logs.get(i);
            String state = e.punished ? "§a[Выдано]" : "§c[" + e.rule + "]";
            String line = "§8[" + e.time + "] " + state + " §e" + e.nick + "§7: §f" + e.snippet;
            ctx.drawText(this.textRenderer, trimToWidth(line, width), left, y, 0xFFE2E8F0, false);
            y += 14;
        }
    }

    private void renderStatsTab(DrawContext ctx, int left, int top, int width) {
        AutoModerClient.ensureStatsPeriodCurrent();
        AutoModerClient.ModConfig cfg = AutoModerClient.config;

        int y = top + 6;
        ctx.fill(left, y, left + width, y + 66, 0x801E293B);
        drawBorder(ctx, left, y, width, 66, 0xFF475569);
        ctx.drawText(this.textRenderer, "§6§lСтатистика за день §8(" + cfg.statsDayKey + ")", left + 8, y + 6, 0xFFFFFFFF, false);
        ctx.drawText(this.textRenderer, "§7Онлайн в игре: §b" + AutoModerClient.formatDurationRussian(cfg.dailyPlaytimeMs), left + 8, y + 22, 0xFFE2E8F0, false);
        ctx.drawText(this.textRenderer, "§7Баны: §c" + cfg.dailyBans + "   §7Муты: §e" + cfg.dailyMutes + "   §7Проверки (/ww): §a" + cfg.dailyChecks, left + 8, y + 38, 0xFFE2E8F0, false);

        y += 78;
        ctx.fill(left, y, left + width, y + 66, 0x801E293B);
        drawBorder(ctx, left, y, width, 66, 0xFF475569);
        ctx.drawText(this.textRenderer, "§6§lСтатистика за неделю §8(" + cfg.statsWeekKey + ")", left + 8, y + 6, 0xFFFFFFFF, false);
        ctx.drawText(this.textRenderer, "§7Онлайн в игре: §b" + AutoModerClient.formatDurationRussian(cfg.weeklyPlaytimeMs), left + 8, y + 22, 0xFFE2E8F0, false);
        ctx.drawText(this.textRenderer, "§7Баны: §c" + cfg.weeklyBans + "   §7Муты: §e" + cfg.weeklyMutes + "   §7Проверки (/ww): §a" + cfg.weeklyChecks, left + 8, y + 38, 0xFFE2E8F0, false);
    }

    private String trimToWidth(String text, int maxWidth) {
        if (this.textRenderer.getWidth(text) <= maxWidth) {
            return text;
        }
        String trimmed = text;
        while (trimmed.length() > 4 && this.textRenderer.getWidth(trimmed + "…") > maxWidth) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed + "…";
    }

    private static void drawBorder(DrawContext ctx, int x, int y, int w, int h, int col) {
        ctx.fill(x, y, x + w, y + 1, col);
        ctx.fill(x, y + h - 1, x + w, y + h, col);
        ctx.fill(x, y, x + 1, y + h, col);
        ctx.fill(x + w - 1, y, x + w, y + h, col);
    }

    @Override
    public boolean shouldPause() {
        return false;
    }
}
