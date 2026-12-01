package com.automoder;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.SliderWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.OrderedText;
import net.minecraft.text.Text;

import java.util.List;

public class AutoModerScreen extends Screen {

    private TextFieldWidget nickField;
    private ButtonWidget toggleModButton;
    private ButtonWidget toggleWaitButton;
    private DelaySlider delaySlider;
    private ButtonWidget saveButton;

    private static final int BG_DIM = 0xB0090A0F;
    private static final int PANEL_BG = 0xF0141720;
    private static final int CARD_BG = 0xFF1B1F2B;
    private static final int ACCENT_GOLD = 0xFFFFB800;
    private static final int ACCENT_RED = 0xFFE74C3C;
    private static final int BORDER_SUBTLE = 0xFF2E3446;
    private static final int TEXT_PRIMARY = 0xFFF2F4F8;
    private static final int TEXT_MUTED = 0xFF9AA4B8;

    private int panelX;
    private int panelY;
    private final int panelWidth = 520;
    private final int panelHeight = 290;

    public AutoModerScreen() {
        super(Text.literal("AutoModer — Панель управления"));
    }

    @Override
    protected void init() {
        this.panelX = (this.width - this.panelWidth) / 2;
        this.panelY = (this.height - this.panelHeight) / 2;

        int leftX = panelX + 16;
        int controlWidth = 235;
        int startY = panelY + 54;

        this.toggleModButton = ButtonWidget.builder(getModStateText(), button -> {
            AutoModerClient.config.enabled = !AutoModerClient.config.enabled;
            AutoModerClient.saveConfig();
            button.setMessage(getModStateText());
        }).dimensions(leftX, startY, controlWidth, 22).build();
        this.addDrawableChild(this.toggleModButton);

        this.nickField = new TextFieldWidget(
                this.textRenderer,
                leftX,
                startY + 44,
                controlWidth,
                20,
                Text.literal("Ник модератора")
        );
        this.nickField.setMaxLength(20);
        this.nickField.setText(AutoModerClient.config.myNick != null ? AutoModerClient.config.myNick : "");
        this.nickField.setPlaceholder(Text.literal("Введи свой ник (напр. whattal1te)..."));
        this.nickField.setChangedListener(text -> {
            AutoModerClient.config.myNick = text.trim();
            AutoModerClient.saveConfig();
        });
        this.addDrawableChild(this.nickField);

        this.toggleWaitButton = ButtonWidget.builder(getWaitStateText(), button -> {
            AutoModerClient.config.waitForReason = !AutoModerClient.config.waitForReason;
            AutoModerClient.saveConfig();
            button.setMessage(getWaitStateText());
        }).dimensions(leftX, startY + 84, controlWidth, 22).build();
        this.addDrawableChild(this.toggleWaitButton);

        this.delaySlider = new DelaySlider(
                leftX,
                startY + 114,
                controlWidth,
                22,
                AutoModerClient.config.waitSeconds
        );
        this.addDrawableChild(this.delaySlider);

        this.saveButton = ButtonWidget.builder(Text.literal("§a✔ Сохранить и закрыть"), button -> {
            AutoModerClient.config.myNick = this.nickField.getText().trim();
            AutoModerClient.saveConfig();
            this.close();
        }).dimensions(leftX, panelY + panelHeight - 34, controlWidth, 22).build();
        this.addDrawableChild(this.saveButton);
    }

    @Override
    public void renderBackground(DrawContext context, int mouseX, int mouseY, float delta) {
        // Отключаем стандартное размытие 1.21.11, рисуем свой чистый фон
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        context.fill(0, 0, this.width, this.height, BG_DIM);

        context.fill(panelX, panelY, panelX + panelWidth, panelY + panelHeight, PANEL_BG);
        drawBoxBorder(context, panelX, panelY, panelWidth, panelHeight, BORDER_SUBTLE);
        context.fill(panelX, panelY, panelX + panelWidth, panelY + 2, ACCENT_GOLD);

        context.drawTextWithShadow(this.textRenderer, "§6§lAUTOMODER §8| §fПанель модератора", panelX + 16, panelY + 14, TEXT_PRIMARY);

        String authorBadge = "by whattal1te";
        int authorWidth = this.textRenderer.getWidth(authorBadge);
        int badgeX = panelX + panelWidth - authorWidth - 24;
        context.fill(badgeX - 6, panelY + 11, panelX + panelWidth - 14, panelY + 25, CARD_BG);
        drawBoxBorder(context, badgeX - 6, panelY + 11, authorWidth + 14, 14, ACCENT_GOLD);
        context.drawTextWithShadow(this.textRenderer, "§e" + authorBadge, badgeX + 1, panelY + 14, ACCENT_GOLD);

        context.fill(panelX + 14, panelY + 34, panelX + panelWidth - 14, panelY + 35, BORDER_SUBTLE);

        int leftX = panelX + 16;
        int startY = panelY + 54;
        context.drawTextWithShadow(this.textRenderer, "§71. Состояние модуля:", leftX, startY - 11, TEXT_MUTED);

        String nickLabel = this.nickField.getText().isBlank()
                ? "§c2. Регистрация ника (ОБЯЗАТЕЛЬНО):"
                : "§72. Ваш зарегистрированный ник:";
        context.drawTextWithShadow(this.textRenderer, nickLabel, leftX, startY + 33, TEXT_MUTED);

        if (this.nickField.getText().isBlank()) {
            drawBoxBorder(context, leftX - 1, startY + 43, 237, 22, ACCENT_RED);
        }

        context.drawTextWithShadow(this.textRenderer, "§73. Перехват причины из чата (LiteBans):", leftX, startY + 73, TEXT_MUTED);

        int rightX = panelX + 266;
        int rightW = panelWidth - 282;
        int rightY = panelY + 44;
        int rightH = panelHeight - 56;

        context.fill(rightX, rightY, rightX + rightW, rightY + rightH, CARD_BG);
        drawBoxBorder(context, rightX, rightY, rightW, rightH, BORDER_SUBTLE);

        HelpTopic topic = getHoveredTopic(mouseX, mouseY);
        context.drawTextWithShadow(this.textRenderer, "§6ℹ " + topic.title, rightX + 10, rightY + 10, ACCENT_GOLD);
        context.fill(rightX + 10, rightY + 23, rightX + rightW - 10, rightY + 24, BORDER_SUBTLE);

        List<OrderedText> wrappedLines = this.textRenderer.wrapLines(Text.literal(topic.description), rightW - 20);
        int textY = rightY + 30;
        for (OrderedText line : wrappedLines) {
            context.drawTextWithShadow(this.textRenderer, line, rightX + 10, textY, TEXT_PRIMARY);
            textY += 11;
        }

        int footerY = rightY + rightH - 36;
        context.fill(rightX + 10, footerY - 4, rightX + rightW - 10, footerY - 3, BORDER_SUBTLE);
        context.drawTextWithShadow(this.textRenderer, "§8[§fF8§8] §7Быстрый вкл/выкл мода", rightX + 10, footerY + 2, TEXT_MUTED);
        context.drawTextWithShadow(this.textRenderer, "§8[§fRShift§8] §7Открыть это меню", rightX + 10, footerY + 14, TEXT_MUTED);

        super.render(context, mouseX, mouseY, delta);
    }

    private static void drawBoxBorder(DrawContext context, int x, int y, int width, int height, int color) {
        context.fill(x, y, x + width, y + 1, color);
        context.fill(x, y + height - 1, x + width, y + height, color);
        context.fill(x, y, x + 1, y + height, color);
        context.fill(x + width - 1, y, x + width, y + height, color);
    }

    private HelpTopic getHoveredTopic(int mouseX, int mouseY) {
        if (toggleModButton.isMouseOver(mouseX, mouseY)) {
            return new HelpTopic(
                    "Статус работы мода",
                    "Включает или полностью ставит на паузу отслеживание буфера обмена.\n\nКогда мод включен, любое скопированное сообщение из чата или /banlist, /mutelist, /kicklist, /warnlist автоматически проверяется на нарушения.\n\nТакже переключается клавишей F8 прямо в игре."
            );
        }
        if (nickField.isMouseOver(mouseX, mouseY) || nickField.isFocused()) {
            return new HelpTopic(
                    "Регистрация вашего ника",
                    "Ваш игровой ник модератора на MasedWorld.\n\nИспользуется при проверке игроков по правилу 9.8 (/c join и /warp): мод пробивает /hist игрока по всем страницам и ищет ваши прошлые наказания, чтобы корректно выдать 9.8[1/2] (мут 30м) или 9.8[2/2] (бан 1ч)."
            );
        }
        if (toggleWaitButton.isMouseOver(mouseX, mouseY)) {
            return new HelpTopic(
                    "Ожидание копирования причины",
                    "В чате LiteBans наказание пишется в 2 строки:\n1) » Ник забанен донатером Ник\n2) » Причина: ...\n\nЕсли скопировать сначала 1-ю строку, мод будет ждать заданное время, пока вы скопируете 2-ю строку с причиной, после чего проверит её и накажет нарушителя."
            );
        }
        if (delaySlider.isMouseOver(mouseX, mouseY)) {
            return new HelpTopic(
                    "Таймер ожидания (1–6 сек.)",
                    "Сколько секунд мод ждёт копирования второй строки («» Причина: ...») после копирования первой строки наказания.\n\nМаксимум — 6 секунд. Если не успеть скопировать причину за это время, ожидание автоматически сбросится."
            );
        }
        if (saveButton.isMouseOver(mouseX, mouseY)) {
            return new HelpTopic(
                    "Сохранение настроек",
                    "Все изменения сохраняются автоматически в файл config/automoder.json и не сбрасываются после перезапуска Minecraft."
            );
        }
        return new HelpTopic(
                "Как пользоваться модом",
                "Наведите курсор на любую настройку слева, чтобы прочитать её подробное описание.\n\n• Скопируйте строку из /banlist, /mutelist, /kicklist или /warnlist — мод сам снимет неверное наказание на нужном surv и накажет донатера.\n• Скопируйте сообщение игрока — мод проверит его на 5.1, 5.3 (/alts), 5.12, 6.1, 6.2, 7.3, 7.4, 7.5, 7.7 и 9.8 (включая ники с ~ через /realname)."
        );
    }

    private Text getModStateText() {
        return AutoModerClient.config.enabled
                ? Text.literal("Статус мода: §a§lВКЛЮЧЕН")
                : Text.literal("Статус мода: §c§lВЫКЛЮЧЕН");
    }

    private Text getWaitStateText() {
        return AutoModerClient.config.waitForReason
                ? Text.literal("Ожидание причины: §aВКЛ")
                : Text.literal("Ожидание причины: §cВЫКЛ");
    }

    @Override
    public boolean shouldPause() {
        return false;
    }

    private record HelpTopic(String title, String description) {}

    private static class DelaySlider extends SliderWidget {
        private int seconds;

        public DelaySlider(int x, int y, int width, int height, int initialSeconds) {
            super(x, y, width, height, Text.empty(), (initialSeconds - 1) / 5.0);
            this.seconds = Math.max(1, Math.min(6, initialSeconds));
            this.updateMessage();
        }

        @Override
        protected void updateMessage() {
            this.setMessage(Text.literal("Время ожидания причины: §e" + this.seconds + " сек."));
        }

        @Override
        protected void applyValue() {
            this.seconds = 1 + (int) Math.round(this.value * 5.0);
            AutoModerClient.config.waitSeconds = this.seconds;
            AutoModerClient.saveConfig();
        }
    }
}