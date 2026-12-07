package com.automoder;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.resource.Resource;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.MathHelper;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.metadata.IIOMetadataNode;
import javax.imageio.stream.ImageInputStream;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.util.*;

public class AutoModerScreen extends Screen {

    private static final Identifier BG_GIF_ID = Identifier.of("automoder", "textures/gui/menu_bg.gif");

    // Палитра (полупрозрачное тёмное стекло + холодный ледяной акцент под воду и туман)
    private static final int COL_BACKDROP      = 0x7A04060A;
    private static final int COL_GLASS_MAIN    = 0x920B0F17;
    private static final int COL_GLASS_SIDEBAR = 0xCC070A10;
    private static final int COL_CARD_BG       = 0x8C121824;
    private static final int COL_CARD_HOVER    = 0xB51A2334;
    private static final int COL_BORDER        = 0x6638BDF8;
    private static final int COL_BORDER_DIM    = 0x55263244;
    private static final int COL_ACCENT        = 0xFF38BDF8;
    private static final int COL_ACCENT_GLOW   = 0x3838BDF8;
    private static final int COL_TEXT_PRIMARY  = 0xFFF1F5F9;
    private static final int COL_TEXT_MUTED    = 0xFF94A3B8;
    private static final int COL_SUCCESS       = 0xFF22C55E;
    private static final int COL_SUCCESS_SOFT  = 0x3322C55E;
    private static final int COL_DANGER        = 0xFFEF4444;
    private static final int COL_DANGER_SOFT   = 0x33EF4444;
    private static final int COL_WARNING       = 0xFFF59E0B;

    private enum Tab {
        MODULES("Модули"),
        CHECK_51("Проверка 5.1"),
        PUNISH("Наказания"),
        NOTES("Заметки"),
        LOGS("Логи"),
        STATS("Статистика"),
        SETTINGS("Настройки");

        final String title;
        Tab(String title) { this.title = title; }
    }

    private static class AnimatedButton {
        final ButtonWidget widget;
        final int x, y, w, h;
        final String label;
        final int baseBg, hoverBg;
        final int baseBorder, hoverBorder;
        final int baseText, hoverText;
        final Tab tab;
        final boolean isTab;
        float hoverAnim = 0f;
        float pressAnim = 0f;

        AnimatedButton(ButtonWidget widget, int x, int y, int w, int h, String label,
                       int baseBg, int hoverBg, int baseBorder, int hoverBorder,
                       int baseText, int hoverText, Tab tab, boolean isTab) {
            this.widget = widget;
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
            this.label = label;
            this.baseBg = baseBg;
            this.hoverBg = hoverBg;
            this.baseBorder = baseBorder;
            this.hoverBorder = hoverBorder;
            this.baseText = baseText;
            this.hoverText = hoverText;
            this.tab = tab;
            this.isTab = isTab;
        }
    }

    private static class GifPlayer {
        private static boolean loaded = false;
        private static boolean failed = false;
        private static final List<Identifier> frameIds = new ArrayList<>();
        private static final List<Integer> frameDelaysMs = new ArrayList<>();
        private static int totalDurationMs = 0;

        static void ensureLoaded(MinecraftClient client) {
            if (loaded || failed) return;
            loaded = true;
            try {
                Optional<Resource> resOpt = client.getResourceManager().getResource(BG_GIF_ID);
                if (resOpt.isEmpty()) {
                    failed = true;
                    return;
                }
                try (InputStream is = resOpt.get().getInputStream();
                     ImageInputStream iis = ImageIO.createImageInputStream(is)) {
                    Iterator<ImageReader> readers = ImageIO.getImageReadersByFormatName("gif");
                    if (!readers.hasNext()) {
                        failed = true;
                        return;
                    }
                    ImageReader reader = readers.next();
                    reader.setInput(iis, false);
                    int numFrames = reader.getNumImages(true);
                    if (numFrames <= 0) {
                        failed = true;
                        return;
                    }

                    int canvasW = reader.getWidth(0);
                    int canvasH = reader.getHeight(0);
                    BufferedImage master = new BufferedImage(canvasW, canvasH, BufferedImage.TYPE_INT_ARGB);
                    java.awt.Graphics2D g2d = master.createGraphics();

                    for (int i = 0; i < numFrames; i++) {
                        BufferedImage frame = reader.read(i);
                        IIOMetadata meta = reader.getImageMetadata(i);
                        int delayMs = extractDelayMs(meta);
                        int offX = extractOffset(meta, "imageLeftPosition");
                        int offY = extractOffset(meta, "imageTopPosition");

                        g2d.drawImage(frame, offX, offY, null);
                        BufferedImage blurred = applySoftBoxBlur(master, 3);

                        NativeImage ni = new NativeImage(canvasW, canvasH, false);
                        for (int py = 0; py < canvasH; py++) {
                            for (int px = 0; px < canvasW; px++) {
                                int argb = blurred.getRGB(px, py);
                                int a = (argb >>> 24) & 0xFF;
                                int r = (argb >>> 16) & 0xFF;
                                int g = (argb >>> 8) & 0xFF;
                                int b = argb & 0xFF;
                                int abgr = (a << 24) | (b << 16) | (g << 8) | r;
                                ni.setColorArgb(px, py, abgr);
                            }
                        }
                        
                        final int frameIndex = i;
                        Identifier id = Identifier.of("automoder", "dynamic/menu_bg_frame_" + frameIndex);
                        NativeImageBackedTexture tex = new NativeImageBackedTexture(
                            () -> "automoder_bg_" + frameIndex, ni
                        );
                        client.getTextureManager().registerTexture(id, tex);
                        frameIds.add(id);
                        frameDelaysMs.add(delayMs);
                        totalDurationMs += delayMs;
                    }
                    g2d.dispose();
                    reader.dispose();
                }
            } catch (Exception e) {
                failed = true;
            }
        }

        static Identifier getCurrentFrame(MinecraftClient client) {
            ensureLoaded(client);
            if (frameIds.isEmpty() || totalDurationMs <= 0) return null;
            long mod = System.currentTimeMillis() % totalDurationMs;
            int acc = 0;
            for (int i = 0; i < frameIds.size(); i++) {
                acc += frameDelaysMs.get(i);
                if (mod < acc) return frameIds.get(i);
            }
            return frameIds.get(0);
        }

        private static int extractDelayMs(IIOMetadata meta) {
            try {
                IIOMetadataNode root = (IIOMetadataNode) meta.getAsTree("javax_imageio_gif_image_1.0");
                IIOMetadataNode gce = (IIOMetadataNode) root.getElementsByTagName("GraphicControlExtension").item(0);
                int delayCs = Integer.parseInt(gce.getAttribute("delayTime"));
                return Math.max(40, delayCs * 10);
            } catch (Exception e) {
                return 80;
            }
        }

        private static int extractOffset(IIOMetadata meta, String attr) {
            try {
                IIOMetadataNode root = (IIOMetadataNode) meta.getAsTree("javax_imageio_gif_image_1.0");
                IIOMetadataNode desc = (IIOMetadataNode) root.getElementsByTagName("ImageDescriptor").item(0);
                return Integer.parseInt(desc.getAttribute(attr));
            } catch (Exception e) {
                return 0;
            }
        }

        private static BufferedImage applySoftBoxBlur(BufferedImage src, int radius) {
            int w = src.getWidth();
            int h = src.getHeight();
            BufferedImage temp = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
            BufferedImage dst = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);

            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    long r = 0, g = 0, b = 0, a = 0;
                    int count = 0;
                    for (int dx = -radius; dx <= radius; dx++) {
                        int nx = Math.min(w - 1, Math.max(0, x + dx));
                        int p = src.getRGB(nx, y);
                        a += (p >>> 24) & 0xFF;
                        r += (p >>> 16) & 0xFF;
                        g += (p >>> 8) & 0xFF;
                        b += p & 0xFF;
                        count++;
                    }
                    int argb = ((int) (a / count) << 24) | ((int) (r / count) << 16) | ((int) (g / count) << 8) | (int) (b / count);
                    temp.setRGB(x, y, argb);
                }
            }

            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    long r = 0, g = 0, b = 0, a = 0;
                    int count = 0;
                    for (int dy = -radius; dy <= radius; dy++) {
                        int ny = Math.min(h - 1, Math.max(0, y + dy));
                        int p = temp.getRGB(x, ny);
                        a += (p >>> 24) & 0xFF;
                        r += (p >>> 16) & 0xFF;
                        g += (p >>> 8) & 0xFF;
                        b += p & 0xFF;
                        count++;
                    }
                    int argb = ((int) (a / count) << 24) | ((int) (r / count) << 16) | ((int) (g / count) << 8) | (int) (b / count);
                    dst.setRGB(x, y, argb);
                }
            }
            return dst;
        }
    }

    private Tab currentTab = Tab.MODULES;
    private final List<AnimatedButton> animButtons = new ArrayList<>();

    // Размеры меню оставлены точно такими же (540x330)
    private int winX, winY, winW, winH;
    private final int sidebarW = 150;

    private long openedAtMs = 0L;
    private float tabIndicatorY = -1f;
    private float targetTabIndicatorY = -1f;

    private TextFieldWidget regNickBox;
    private TextFieldWidget ipCheckBox;
    private TextFieldWidget check51NickBox;
    private TextFieldWidget banReason51Box;
    private TextFieldWidget punishNickBox;
    private TextFieldWidget noteNickBox;
    private TextFieldWidget noteTextBox;
    private TextFieldWidget discordNickBox;
    private TextFieldWidget twoIpTokenBox;
    private TextFieldWidget waitSecBox;

    private String ipCheckDraft = "";
    private String check51Draft = AutoModerClient.activeCheatCheck != null ? AutoModerClient.activeCheatCheck.targetNick : "";
    private String banReason51Draft = "";
    private String punishNickDraft = "";
    private String noteNickDraft = "";
    private String noteTextDraft = "";
    private boolean showChatLogs = false;

    public AutoModerScreen() {
        super(Text.literal("AutoModer"));
    }

    @Override
    protected void init() {
        if (openedAtMs == 0L) {
            openedAtMs = System.currentTimeMillis();
        }
        winW = Math.min(620, this.width - 24);
        winH = Math.min(360, this.height - 20);
        winX = (this.width - winW) / 2;
        winY = (this.height - winH) / 2;

        rebuildUi();
    }

    private void rebuildUi() {
        this.clearChildren();
        animButtons.clear();

        int cx = winX + sidebarW + 14;
        int cw = winW - sidebarW - 28;

        // Кнопка закрытия
        addGlassButton(winX + winW - 26, winY + 9, 18, 18, "✕",
                COL_DANGER_SOFT, 0x55EF4444, COL_BORDER_DIM, COL_DANGER, COL_DANGER, 0xFFFFFFFF,
                btn -> this.close());

        // Вкладки сайдбара
        Tab[] tabs = Tab.values();
        for (int i = 0; i < tabs.length; i++) {
            Tab tab = tabs[i];
            int by = winY + 48 + i * 30;
            boolean active = (currentTab == tab);
            if (active) {
                targetTabIndicatorY = by + 4;
                if (tabIndicatorY < 0f) tabIndicatorY = targetTabIndicatorY;
            }
            addTabWidget(winX + 8, by, sidebarW - 16, 25, tab, active, btn -> {
                currentTab = tab;
                rebuildUi();
            });
        }

        switch (currentTab) {
            case MODULES -> initModulesTab(cx, cw);
            case CHECK_51 -> initCheck51Tab(cx, cw);
            case PUNISH -> initPunishTab(cx, cw);
            case NOTES -> initNotesTab(cx, cw);
            case LOGS -> initLogsTab(cx, cw);
            case STATS -> initStatsTab(cx, cw);
            case SETTINGS -> initSettingsTab(cx, cw);
        }
    }

    private void addGlassButton(int x, int y, int w, int h, String label,
                                int baseBg, int hoverBg, int baseBorder, int hoverBorder,
                                int baseText, int hoverText, ButtonWidget.PressAction action) {
        ButtonWidget bw = ButtonWidget.builder(Text.literal(label), action)
                .dimensions(x, y, w, h)
                .build();
        this.addSelectableChild(bw);
        animButtons.add(new AnimatedButton(
                bw, x, y, w, h, label,
                baseBg, hoverBg, baseBorder, hoverBorder, baseText, hoverText,
                null, false
        ));
    }

    private void addAccentButton(int x, int y, int w, int h, String label, ButtonWidget.PressAction action) {
        addGlassButton(x, y, w, h, label,
                COL_ACCENT_GLOW, 0x5538BDF8, COL_BORDER, COL_ACCENT, COL_TEXT_PRIMARY, 0xFFFFFFFF, action);
    }

    private void addToggleButton(int x, int y, int w, int h, String label, boolean state, ButtonWidget.PressAction action) {
        addGlassButton(x, y, w, h, label,
                state ? COL_SUCCESS_SOFT : COL_DANGER_SOFT,
                state ? 0x4D22C55E : 0x4DEF4444,
                state ? 0x6622C55E : 0x66EF4444,
                state ? COL_SUCCESS : COL_DANGER,
                state ? COL_SUCCESS : COL_DANGER,
                0xFFFFFFFF,
                action);
    }

    private void addTabWidget(int x, int y, int w, int h, Tab tab, boolean active, ButtonWidget.PressAction action) {
        ButtonWidget bw = ButtonWidget.builder(Text.literal(tab.title), action)
                .dimensions(x, y, w, h)
                .build();
        this.addSelectableChild(bw);
        animButtons.add(new AnimatedButton(
                bw, x, y, w, h, tab.title,
                active ? 0x4438BDF8 : 0x00000000,
                active ? 0x5538BDF8 : 0x22FFFFFF,
                active ? 0x5538BDF8 : 0x00000000,
                0x4438BDF8,
                active ? COL_TEXT_PRIMARY : COL_TEXT_MUTED,
                0xFFFFFFFF,
                tab, true
        ));
    }

    private void initModulesTab(int cx, int cw) {
        int colW = (cw - 8) / 2;
        int y0 = winY + 46;

        addToggleButton(cx, y0, colW, 24,
                "Мод: " + (AutoModerClient.config.enabled ? "ВКЛ" : "ВЫКЛ"),
                AutoModerClient.config.enabled,
                b -> {
                    if (!DatabaseManager.isAuthorized()) {
                        AutoModerClient.info("§cМод не активирован в БД.");
                        return;
                    }
                    AutoModerClient.config.enabled = !AutoModerClient.config.enabled;
                    AutoModerClient.saveConfig();
                    rebuildUi();
                });

        addToggleButton(cx + colW + 8, y0, colW, 24,
                "Авто-Дон: " + (AutoModerClient.config.autoPunishDonators ? "ВКЛ" : "ВЫКЛ"),
                AutoModerClient.config.autoPunishDonators,
                b -> {
                    AutoModerClient.config.autoPunishDonators = !AutoModerClient.config.autoPunishDonators;
                    AutoModerClient.saveConfig();
                    rebuildUi();
                });

        addToggleButton(cx, y0 + 30, colW, 24,
                "Авто 5.3 (/24): " + (AutoModerClient.config.autoCheck53 ? "ВКЛ" : "ВЫКЛ"),
                AutoModerClient.config.autoCheck53,
                b -> {
                    AutoModerClient.config.autoCheck53 = !AutoModerClient.config.autoCheck53;
                    AutoModerClient.saveConfig();
                    rebuildUi();
                });

        addToggleButton(cx + colW + 8, y0 + 30, colW, 24,
                "Чит-радар: " + (AutoModerClient.config.cheatRadarEnabled ? "ВКЛ" : "ВЫКЛ"),
                AutoModerClient.config.cheatRadarEnabled,
                b -> {
                    AutoModerClient.config.cheatRadarEnabled = !AutoModerClient.config.cheatRadarEnabled;
                    AutoModerClient.saveConfig();
                    rebuildUi();
                });

        addToggleButton(cx, y0 + 60, colW, 24,
                "HUD модулей: " + (AutoModerClient.config.showModuleHud ? "ВКЛ" : "ВЫКЛ"),
                AutoModerClient.config.showModuleHud,
                b -> {
                    AutoModerClient.config.showModuleHud = !AutoModerClient.config.showModuleHud;
                    AutoModerClient.saveConfig();
                    rebuildUi();
                });

        addToggleButton(cx + colW + 8, y0 + 60, colW, 24,
                "Ждать причину: " + (AutoModerClient.config.waitForReason ? "ВКЛ" : "ВЫКЛ"),
                AutoModerClient.config.waitForReason,
                b -> {
                    AutoModerClient.config.waitForReason = !AutoModerClient.config.waitForReason;
                    AutoModerClient.saveConfig();
                    rebuildUi();
                });

        // Блок /ipcheck
        int ipY = y0 + 104;
        ipCheckBox = new TextFieldWidget(this.textRenderer, cx, ipY, cw - 122, 20, Text.literal("Ник"));
        ipCheckBox.setPlaceholder(Text.literal("Ник для /ipcheck..."));
        ipCheckBox.setText(ipCheckDraft);
        ipCheckBox.setChangedListener(s -> ipCheckDraft = s);
        this.addDrawableChild(ipCheckBox);

        addAccentButton(cx + cw - 116, ipY, 56, 20, "IP-чек", b -> {
            if (!ipCheckDraft.isBlank()) {
                AutoModerClient.startAccountIpCheck(ipCheckDraft.trim());
            }
        });

        addGlassButton(cx + cw - 56, ipY, 56, 20, "Стоп",
                COL_DANGER_SOFT, 0x55EF4444, COL_BORDER_DIM, COL_DANGER, COL_DANGER, 0xFFFFFFFF,
                b -> AutoModerClient.stopAccountIpCheck());
    }

    private void initCheck51Tab(int cx, int cw) {
        int y0 = winY + 52;
        check51NickBox = new TextFieldWidget(this.textRenderer, cx, y0, cw - 148, 20, Text.literal("Ник"));
        check51NickBox.setPlaceholder(Text.literal("Ник для проверки 5.1..."));
        check51NickBox.setText(check51Draft);
        check51NickBox.setChangedListener(s -> check51Draft = s);
        this.addDrawableChild(check51NickBox);

        addAccentButton(cx + cw - 142, y0, 68, 20, "Вызвать /ww", b -> {
            if (!check51Draft.isBlank()) {
                AutoModerClient.startCheatCheck(check51Draft.trim());
                rebuildUi();
            }
        });

        addToggleButton(cx + cw - 70, y0, 70, 20, "Отпустить", true, b -> {
            AutoModerClient.releaseCheatCheck();
            rebuildUi();
        });

        banReason51Box = new TextFieldWidget(this.textRenderer, cx, y0 + 34, cw - 96, 20, Text.literal("Причина"));
        banReason51Box.setPlaceholder(Text.literal("Доп. причина (напр. Признание / Отказ)..."));
        if (AutoModerClient.activeCheatCheck != null && !AutoModerClient.activeCheatCheck.pendingBanReason.isEmpty() && banReason51Draft.isEmpty()) {
            banReason51Draft = AutoModerClient.activeCheatCheck.pendingBanReason;
        }
        banReason51Box.setText(banReason51Draft);
        banReason51Box.setChangedListener(s -> banReason51Draft = s);
        this.addDrawableChild(banReason51Box);

        addGlassButton(cx + cw - 90, y0 + 34, 90, 20, "Забанить 5.1",
                COL_DANGER_SOFT, 0x55EF4444, 0x66EF4444, COL_DANGER, COL_DANGER, 0xFFFFFFFF,
                b -> {
                    String nick = !check51Draft.isBlank()
                            ? check51Draft.trim()
                            : (AutoModerClient.activeCheatCheck != null ? AutoModerClient.activeCheatCheck.targetNick : "");
                    if (nick.isEmpty()) {
                        AutoModerClient.info("§cУкажите ник игрока!");
                        return;
                    }
                    AutoModerClient.executeCheatCheckBan(nick, banReason51Draft);
                    this.close();
                });

        String[] presets = {"Чит", "Отказ от проверки", "Лив с проверки", "Хранение", "Признание"};
        int px = cx;
        int py = y0 + 66;
        for (String p : presets) {
            int pw = Math.min(cw, this.textRenderer.getWidth(p) + 18);
            if (px + pw > cx + cw) {
                px = cx;
                py += 26;
            }
            addAccentButton(px, py, pw, 20, p, b -> {
                banReason51Draft = p;
                if (banReason51Box != null) banReason51Box.setText(p);
            });
            px += pw + 6;
        }
    }

    private void initPunishTab(int cx, int cw) {
        int y0 = winY + 52;
        punishNickBox = new TextFieldWidget(this.textRenderer, cx, y0, cw - 74, 20, Text.literal("Ник"));
        punishNickBox.setPlaceholder(Text.literal("Ник нарушителя..."));
        punishNickBox.setText(punishNickDraft);
        punishNickBox.setChangedListener(s -> punishNickDraft = s);
        this.addDrawableChild(punishNickBox);

        addAccentButton(cx + cw - 68, y0, 68, 20, "Очистить", b -> {
            punishNickDraft = "";
            rebuildUi();
        });

        String[][] actions = {
                {"Мут 6.1 (2ч)", "mute %s 2h 6.1 -s"},
                {"Бан 6.3 (2д)", "ban %s 2d 6.3 -s"},
                {"Бан 5.3 (Навс.)", "ban %s 5.3 server:surv -s"},
                {"Бан 5.12 (4ч)", "ban %s 4h 5.12"},
                {"Бан 5.13 (2ч)", "ban %s 2h 5.13"},
                {"Бан 5.14 (1ч)", "ban %s 1h 5.14"},
                {"Бан 5.15 (30м)", "ban %s 30m 5.15"},
                {"Многократ 7д", "ban %s 7d Многократное нарушение правил проекта. [При повторном нарушении срок будет увеличен] (7d) server:surv -s"}
        };

        int colW = (cw - 8) / 2;
        for (int i = 0; i < actions.length; i++) {
            int col = i % 2;
            int row = i / 2;
            int bx = cx + col * (colW + 8);
            int by = y0 + 30 + row * 28;
            String label = actions[i][0];
            String tpl = actions[i][1];

            addAccentButton(bx, by, colW, 22, label, b -> {
                if (punishNickDraft.isBlank()) {
                    AutoModerClient.info("§cВведите ник нарушителя!");
                    return;
                }
                String cmd = String.format(tpl, punishNickDraft.trim());
                AutoModerClient.enqueueCommand(cmd);
                this.close();
            });
        }
    }

    private void initNotesTab(int cx, int cw) {
        int y0 = winY + 50;
        noteNickBox = new TextFieldWidget(this.textRenderer, cx, y0, 120, 20, Text.literal("Ник"));
        noteNickBox.setPlaceholder(Text.literal("Ник игрока..."));
        noteNickBox.setText(noteNickDraft);
        noteNickBox.setChangedListener(s -> noteNickDraft = s);
        this.addDrawableChild(noteNickBox);

        noteTextBox = new TextFieldWidget(this.textRenderer, cx + 126, y0, cw - 126, 20, Text.literal("Текст"));
        noteTextBox.setPlaceholder(Text.literal("Текст заметки..."));
        noteTextBox.setText(noteTextDraft);
        noteTextBox.setChangedListener(s -> noteTextDraft = s);
        this.addDrawableChild(noteTextBox);

        addToggleButton(cx, y0 + 26, 110, 20, "Сохранить", true, b -> {
            if (!noteNickDraft.isBlank() && !noteTextDraft.isBlank()) {
                AutoModerClient.saveNoteFromCommand(noteNickDraft.trim(), noteTextDraft.trim());
                noteTextDraft = "";
                rebuildUi();
            }
        });

        addGlassButton(cx + 116, y0 + 26, 95, 20, "Удалить",
                COL_DANGER_SOFT, 0x55EF4444, COL_BORDER_DIM, COL_DANGER, COL_DANGER, 0xFFFFFFFF,
                b -> {
                    if (!noteNickDraft.isBlank()) {
                        AutoModerClient.deleteNoteFromCommand(noteNickDraft.trim());
                        rebuildUi();
                    }
                });
    }

    private void initLogsTab(int cx, int cw) {
        int y0 = winY + 46;
        addAccentButton(cx, y0, 118, 20,
                showChatLogs ? "Лог чата (6.1/6.3)" : "Лог действий",
                b -> {
                    showChatLogs = !showChatLogs;
                    rebuildUi();
                });

        addGlassButton(cx + cw - 86, y0, 86, 20, "Очистить",
                COL_DANGER_SOFT, 0x55EF4444, COL_BORDER_DIM, COL_DANGER, COL_DANGER, 0xFFFFFFFF,
                b -> {
                    if (showChatLogs) {
                        synchronized (AutoModerClient.chatViolationLogs) {
                            AutoModerClient.chatViolationLogs.clear();
                        }
                    } else {
                        AutoModerClient.actionLogs.clear();
                    }
                    rebuildUi();
                });
    }

    private void initStatsTab(int cx, int cw) {
        AutoModerClient.ensureStatsPeriodCurrent();
        addGlassButton(cx + cw - 116, winY + 46, 116, 20, "Сброс за день",
                COL_DANGER_SOFT, 0x55EF4444, COL_BORDER_DIM, COL_DANGER, COL_DANGER, 0xFFFFFFFF,
                b -> {
                    AutoModerClient.config.dailyPlaytimeMs = 0L;
                    AutoModerClient.config.dailyBans = 0;
                    AutoModerClient.config.dailyMutes = 0;
                    AutoModerClient.config.dailyChecks = 0;
                    AutoModerClient.saveConfig();
                    rebuildUi();
                });
    }

    private void initSettingsTab(int cx, int cw) {
        int y0 = winY + 50;
        regNickBox = new TextFieldWidget(this.textRenderer, cx, y0, cw - 98, 20, Text.literal("Ник БД"));
        regNickBox.setPlaceholder(Text.literal("Ваш ник хелпера..."));
        regNickBox.setText(AutoModerClient.config.myNick != null ? AutoModerClient.config.myNick : "");
        this.addDrawableChild(regNickBox);

        addAccentButton(cx + cw - 92, y0, 92, 20, "Привязать БД", b -> {
            String n = regNickBox.getText().trim();
            if (!n.isEmpty()) {
                DatabaseManager.registerNickAsync(n).thenAccept(st ->
                        MinecraftClient.getInstance().execute(this::rebuildUi));
            }
        });

        discordNickBox = new TextFieldWidget(this.textRenderer, cx + 112, y0 + 32, cw - 112, 20, Text.literal("DS"));
        discordNickBox.setText(AutoModerClient.getDiscordNick());
        this.addDrawableChild(discordNickBox);

        twoIpTokenBox = new TextFieldWidget(this.textRenderer, cx + 112, y0 + 60, cw - 112, 20, Text.literal("2ip"));
        twoIpTokenBox.setPlaceholder(Text.literal("API токен 2ip.io..."));
        twoIpTokenBox.setText(AutoModerClient.config.twoIpToken != null ? AutoModerClient.config.twoIpToken : "");
        this.addDrawableChild(twoIpTokenBox);

        waitSecBox = new TextFieldWidget(this.textRenderer, cx + 112, y0 + 88, 52, 20, Text.literal("Сек"));
        waitSecBox.setText(String.valueOf(AutoModerClient.config.waitSeconds));
        this.addDrawableChild(waitSecBox);

        addToggleButton(cx + cw - 98, y0 + 88, 98, 20, "Сохранить", true, b -> {
            AutoModerClient.config.discordNick = discordNickBox.getText().trim();
            AutoModerClient.config.twoIpToken = twoIpTokenBox.getText().trim();
            try {
                int sec = Integer.parseInt(waitSecBox.getText().trim());
                AutoModerClient.config.waitSeconds = Math.max(1, Math.min(10, sec));
            } catch (NumberFormatException ignored) {
            }
            AutoModerClient.saveConfig();
            AutoModerClient.info("§aНастройки сохранены.");
            rebuildUi();
        });
    }

    @Override
    public void render(DrawContext ctx, int mouseX, int mouseY, float delta) {
        // Плавная интерполяция открытия окна
        float openT = MathHelper.clamp((System.currentTimeMillis() - openedAtMs) / 180f, 0f, 1f);
        float ease = 1f - (1f - openT) * (1f - openT);
        int slideOffsetY = (int) ((1f - ease) * 10f);

        ctx.fill(0, 0, this.width, this.height, COL_BACKDROP);

        int drawWinY = winY + slideOffsetY;

        // 1. Рендер заблюренного полупрозрачного GIF-фона внутри окна
        renderBlurredGifBackground(ctx, winX, drawWinY, winW, winH);

        // 2. Полупрозрачный стеклянный слой поверх GIF
        ctx.fill(winX, drawWinY, winX + winW, drawWinY + winH, COL_GLASS_MAIN);
        ctx.fill(winX + 1, drawWinY + 1, winX + sidebarW, drawWinY + winH - 1, COL_GLASS_SIDEBAR);

        // Неоновая окантовка окна и разделители
        drawNeonBorder(ctx, winX, drawWinY, winW, winH, COL_BORDER);
        ctx.fill(winX + sidebarW, drawWinY + 1, winX + sidebarW + 1, drawWinY + winH - 1, COL_BORDER_DIM);

        // Шапка сайдбара
        drawShieldIcon(ctx, winX + 14, drawWinY + 14, COL_ACCENT);
        ctx.drawTextWithShadow(this.textRenderer, "§b§lAutoModer", winX + 31, drawWinY + 13, COL_TEXT_PRIMARY);
        ctx.drawTextWithShadow(this.textRenderer, "survival 1.21.11", winX + 31, drawWinY + 24, COL_TEXT_MUTED);
        ctx.fill(winX + 10, drawWinY + 40, winX + sidebarW - 10, drawWinY + 41, COL_BORDER_DIM);

        // Плавающий анимированный индикатор активной вкладки
        if (targetTabIndicatorY >= 0f) {
            if (tabIndicatorY < 0f) tabIndicatorY = targetTabIndicatorY;
            tabIndicatorY += (targetTabIndicatorY - tabIndicatorY) * Math.min(1f, delta * 0.45f + 0.18f);
            int indY = Math.round(tabIndicatorY) + slideOffsetY;
            ctx.fill(winX + 4, indY, winX + 7, indY + 17, COL_ACCENT);
            ctx.fill(winX + 7, indY - 1, winX + 12, indY + 18, 0x2838BDF8);
        }

        // Низ сайдбара (профиль)
        ctx.fill(winX + 10, drawWinY + winH - 38, winX + sidebarW - 10, drawWinY + winH - 37, COL_BORDER_DIM);
        boolean auth = DatabaseManager.isAuthorized();
        ctx.fill(winX + 13, drawWinY + winH - 26, winX + 19, drawWinY + winH - 20, auth ? COL_SUCCESS : COL_DANGER);
        String nick = (AutoModerClient.config.myNick == null || AutoModerClient.config.myNick.isEmpty())
                ? "Не привязан" : AutoModerClient.config.myNick;
        ctx.drawTextWithShadow(this.textRenderer, trimText(nick, 14), winX + 24, drawWinY + winH - 29,
                auth ? COL_TEXT_PRIMARY : COL_DANGER);
        ctx.drawTextWithShadow(this.textRenderer, auth ? "Доступ: ОК" : "Заблокирован", winX + 24, drawWinY + winH - 18, COL_TEXT_MUTED);

        // Заголовок активного раздела
        int cx = winX + sidebarW + 14;
        int cw = winW - sidebarW - 28;
        ctx.drawTextWithShadow(this.textRenderer, "§f§l" + currentTab.title, cx, drawWinY + 14, COL_TEXT_PRIMARY);
        ctx.fill(cx, drawWinY + 32, cx + cw, drawWinY + 33, COL_BORDER_DIM);

        // Контент вкладок
        renderTabContent(ctx, cx, cw, drawWinY);

        // Сначала стандартные виджеты и поля ввода
        super.render(ctx, mouseX, mouseY, delta);
        
        // Затем собственное оформление кнопок поверх стандартного
        renderAnimatedButtons(ctx, mouseX, mouseY, delta, slideOffsetY);
    }

    private void renderBlurredGifBackground(DrawContext ctx, int x, int y, int w, int h) {
        if (this.client == null) return;
        Identifier frame = GifPlayer.getCurrentFrame(this.client);
        if (frame != null) {
            ctx.enableScissor(x + 1, y + 1, x + w - 1, y + h - 1);
            // Полупрозрачный слой текстуры GIF (tint 0x99FFFFFF задаёт мягкую прозрачность)
            ctx.drawTexture(
                    net.minecraft.client.gl.RenderPipelines.GUI_TEXTURED,
                    frame,
                    x, y,
                    0f, 0f,
                    w, h,
                    w, h,
                    0xCCFFFFFF
            );
            ctx.disableScissor();
        } else {
            // Резервный анимированный градиент в палитре озера и тумана, если GIF не найден
            float wave = (float) Math.sin(System.currentTimeMillis() / 1200.0) * 0.5f + 0.5f;
            int topCol = lerpColor(0xAA0C1524, 0xAA16263E, wave);
            int botCol = lerpColor(0xAA070B12, 0xAA0E1929, 1f - wave);
            ctx.fillGradient(x + 1, y + 1, x + w - 1, y + h - 1, topCol, botCol);
        }
    }

    private void renderTabContent(DrawContext ctx, int cx, int cw, int yBase) {
        switch (currentTab) {
            case MODULES -> {
                drawGlassCard(ctx, cx, yBase + 136, cw, 16);
                ctx.drawTextWithShadow(this.textRenderer, "Проверка IP и геолокации (2ip.io):", cx + 6, yBase + 140, COL_TEXT_MUTED);

                drawGlassCard(ctx, cx, yBase + 182, cw, 118);
                ctx.drawTextWithShadow(this.textRenderer, "§bСтатус системы:", cx + 10, yBase + 190, COL_TEXT_PRIMARY);
                ctx.drawTextWithShadow(this.textRenderer, "§7• БД: " + DatabaseManager.getDetailedStatus(), cx + 10, yBase + 205, COL_TEXT_MUTED);
                ctx.drawTextWithShadow(this.textRenderer, "§7• Авто-Дон: §fбан 4ч 5.12 / мут 2ч 5.13 / кик 1ч 5.14 / варн 30м 5.15", cx + 10, yBase + 220, COL_TEXT_MUTED);
                ctx.drawTextWithShadow(this.textRenderer, "§7• Авто 5.3: §fсверка /iphist по подсети /24 (3 красных ника)", cx + 10, yBase + 235, COL_TEXT_MUTED);
                ctx.drawTextWithShadow(this.textRenderer, "§7• Горячие клавиши: §f[" + AutoModerClient.getMenuKeyName() + "] меню, [" + AutoModerClient.getToggleKeyName() + "] пауза", cx + 10, yBase + 250, COL_TEXT_MUTED);
            }
            case CHECK_51 -> {
                drawGlassCard(ctx, cx, yBase + 178, cw, 116);
                if (AutoModerClient.activeCheatCheck != null) {
                    long rem = AutoModerClient.activeCheatCheck.getRemainingMs() / 1000L;
                    ctx.drawTextWithShadow(this.textRenderer, "§aАктивная проверка: §e" + AutoModerClient.activeCheatCheck.targetNick, cx + 10, yBase + 188, COL_TEXT_PRIMARY);
                    ctx.drawTextWithShadow(this.textRenderer, String.format("§7Осталось времени: §b%02d:%02d", rem / 60, rem % 60), cx + 10, yBase + 204, COL_TEXT_MUTED);
                } else {
                    ctx.drawTextWithShadow(this.textRenderer, "§7Активной проверки сейчас нет. Введите ник или используйте §e/ww", cx + 10, yBase + 188, COL_TEXT_MUTED);
                }
                ctx.drawTextWithShadow(this.textRenderer, "§7• §f/ww <ник> §7— вызов, ТП, заморозка, сообщение в чат и таймер 05:00", cx + 10, yBase + 224, COL_TEXT_MUTED);
                ctx.drawTextWithShadow(this.textRenderer, "§7• §f/qq §7— быстро отпустить игрока с проверки", cx + 10, yBase + 240, COL_TEXT_MUTED);
            }
            case PUNISH -> {
                ctx.drawTextWithShadow(this.textRenderer, "Быстрая выдача наказаний по регламенту:", cx, yBase + 40, COL_TEXT_MUTED);
            }
            case NOTES -> {
                drawGlassCard(ctx, cx, yBase + 106, cw, 190);
                
                ctx.drawTextWithShadow(
                    this.textRenderer,
                    "§bОбщие заметки персонала (Firebase):",
                    cx + 10, yBase + 114, COL_TEXT_PRIMARY
                );
                
                Collection<DatabaseManager.PlayerNote> notes =
                    DatabaseManager.getAllNotesSnapshot();
                
                if (notes.isEmpty()) {
                    ctx.drawTextWithShadow(
                        this.textRenderer,
                        "§7Заметок пока нет. Добавьте новую через поле выше.",
                        cx + 10, yBase + 132, COL_TEXT_MUTED
                    );
                } else {
                    int ny = yBase + 132;
                    int shown = 0;

                    
                    for (DatabaseManager.PlayerNote n : notes) {
                        if (shown++ >= 8) break;
                        
                        String line = "§e" + n.nick()
                            + "§7: §f" + trimText(n.text(), 38)
                            + " §8(" + n.author() + ")";
                        
                        ctx.drawTextWithShadow(
                            this.textRenderer,
                            line,
                            cx + 10, ny,
                            COL_TEXT_PRIMARY
                        );
                        
                        ny += 18;
                    }
                }
            }
            case LOGS -> {
                drawGlassCard(ctx, cx, yBase + 74, cw, 224);
                int ly = yBase + 84;
                if (showChatLogs) {
                    synchronized (AutoModerClient.chatViolationLogs) {
                        if (AutoModerClient.chatViolationLogs.isEmpty()) {
                            ctx.drawTextWithShadow(this.textRenderer, "§7Нарушений 6.1 / 6.3 пока не зафиксировано.", cx + 10, ly, COL_TEXT_MUTED);
                        } else {
                            for (int i = AutoModerClient.chatViolationLogs.size() - 1; i >= Math.max(0, AutoModerClient.chatViolationLogs.size() - 11); i--) {
                                ctx.drawTextWithShadow(this.textRenderer, "§7• §f" + trimText(AutoModerClient.chatViolationLogs.get(i), 54), cx + 10, ly, COL_TEXT_PRIMARY);
                                ly += 18;
                            }
                        }
                    }
                } else {
                    List<AutoModerClient.ActionLogEntry> logs = AutoModerClient.actionLogs;
                    if (logs.isEmpty()) {
                        ctx.drawTextWithShadow(this.textRenderer, "§7История команд мода пуста.", cx + 10, ly, COL_TEXT_MUTED);
                    } else {
                        for (int i = 0; i < Math.min(11, logs.size()); i++) {
                            AutoModerClient.ActionLogEntry e = logs.get(i);
                            ctx.drawTextWithShadow(this.textRenderer, "§8[" + e.time() + "] §e" + e.nick() + " §b(" + e.rule() + ") §7-> §f" + trimText(e.command(), 28), cx + 10, ly, COL_TEXT_PRIMARY);
                            ly += 18;
                        }
                    }
                }
            }
            case STATS -> {
                drawGlassCard(ctx, cx, yBase + 74, cw, 224);
                int sy = yBase + 84;
                ctx.drawTextWithShadow(this.textRenderer, "§b§lСтатистика за сегодня (" + AutoModerClient.config.statsDayKey + "):", cx + 10, sy, COL_TEXT_PRIMARY);
                ctx.drawTextWithShadow(this.textRenderer, "§7• Онлайн на сервере: §f" + AutoModerClient.formatDurationRussian(AutoModerClient.config.dailyPlaytimeMs), cx + 16, sy + 18, COL_TEXT_PRIMARY);
                ctx.drawTextWithShadow(this.textRenderer, "§7• Выдано банов: §c" + AutoModerClient.config.dailyBans, cx + 16, sy + 34, COL_TEXT_PRIMARY);
                ctx.drawTextWithShadow(this.textRenderer, "§7• Выдано мутов: §e" + AutoModerClient.config.dailyMutes, cx + 16, sy + 50, COL_TEXT_PRIMARY);
                ctx.drawTextWithShadow(this.textRenderer, "§7• Проверок 5.1 (/ww): §a" + AutoModerClient.config.dailyChecks, cx + 16, sy + 66, COL_TEXT_PRIMARY);

                ctx.drawTextWithShadow(this.textRenderer, "§d§lСтатистика за неделю (с " + AutoModerClient.config.statsWeekKey + "):", cx + 10, sy + 94, COL_TEXT_PRIMARY);
                ctx.drawTextWithShadow(this.textRenderer, "§7• Онлайн за неделю: §f" + AutoModerClient.formatDurationRussian(AutoModerClient.config.weeklyPlaytimeMs), cx + 16, sy + 112, COL_TEXT_PRIMARY);
                ctx.drawTextWithShadow(this.textRenderer, "§7• Банов за неделю: §c" + AutoModerClient.config.weeklyBans, cx + 16, sy + 128, COL_TEXT_PRIMARY);
                ctx.drawTextWithShadow(this.textRenderer, "§7• Мутов за неделю: §e" + AutoModerClient.config.weeklyMutes, cx + 16, sy + 144, COL_TEXT_PRIMARY);
                ctx.drawTextWithShadow(this.textRenderer, "§7• Проверок за неделю: §a" + AutoModerClient.config.weeklyChecks, cx + 16, sy + 160, COL_TEXT_PRIMARY);
            }
            case SETTINGS -> {
                ctx.drawTextWithShadow(this.textRenderer, "Discord модератора:", cx, yBase + 88, COL_TEXT_MUTED);
                ctx.drawTextWithShadow(this.textRenderer, "Токен 2ip.io:", cx, yBase + 116, COL_TEXT_MUTED);
                ctx.drawTextWithShadow(this.textRenderer, "Ожидание (сек):", cx, yBase + 144, COL_TEXT_MUTED);
            }
        }
    }

    private void renderAnimatedButtons(DrawContext ctx, int mouseX, int mouseY, float delta, int slideOffsetY) {
        float speed = Math.min(1f, delta * 0.35f + 0.16f);

        for (AnimatedButton b : animButtons) {
            int by = b.y + slideOffsetY;
            boolean hovered = mouseX >= b.x && mouseX < b.x + b.w && mouseY >= by && mouseY < by + b.h;
            float targetHover = hovered ? 1f : 0f;
            b.hoverAnim += (targetHover - b.hoverAnim) * speed;

            int bg = lerpColor(b.baseBg, b.hoverBg, b.hoverAnim);
            int border = lerpColor(b.baseBorder, b.hoverBorder, b.hoverAnim);
            int textCol = lerpColor(b.baseText, b.hoverText, b.hoverAnim);

            if ((bg >>> 24) > 0) {
                ctx.fill(b.x, by, b.x + b.w, by + b.h, bg);
            }
            if ((border >>> 24) > 0) {
                drawNeonBorder(ctx, b.x, by, b.w, b.h, border);
            }

            if (b.isTab) {
                int shiftX = Math.round(b.hoverAnim * 3f);
                ctx.drawTextWithShadow(this.textRenderer, b.label, b.x + 12 + shiftX, by + 8, textCol);
            } else {
                int tw = this.textRenderer.getWidth(b.label);
                int tx = b.x + (b.w - tw) / 2;
                int ty = by + (b.h - 8) / 2;
                ctx.drawTextWithShadow(this.textRenderer, b.label, tx, ty, textCol);
            }
        }
    }

    private static void drawGlassCard(DrawContext ctx, int x, int y, int w, int h) {
        ctx.fill(x, y, x + w, y + h, COL_CARD_BG);
        drawNeonBorder(ctx, x, y, w, h, COL_BORDER_DIM);
    }

    private static void drawNeonBorder(DrawContext ctx, int x, int y, int w, int h, int color) {
        ctx.fill(x, y, x + w, y + 1, color);
        ctx.fill(x, y + h - 1, x + w, y + h, color);
        ctx.fill(x, y, x + 1, y + h, color);
        ctx.fill(x + w - 1, y, x + w, y + h, color);
    }

    private static void drawShieldIcon(DrawContext ctx, int x, int y, int col) {
        ctx.fill(x + 2, y + 1, x + 10, y + 3, col);
        ctx.fill(x + 1, y + 3, x + 11, y + 8, col);
        ctx.fill(x + 2, y + 8, x + 10, y + 10, col);
        ctx.fill(x + 4, y + 10, x + 8, y + 12, col);
        ctx.fill(x + 5, y + 12, x + 7, y + 13, col);
    }

    private static int lerpColor(int c1, int c2, float t) {
        t = MathHelper.clamp(t, 0f, 1f);
        int a1 = (c1 >>> 24) & 0xFF, r1 = (c1 >>> 16) & 0xFF, g1 = (c1 >>> 8) & 0xFF, b1 = c1 & 0xFF;
        int a2 = (c2 >>> 24) & 0xFF, r2 = (c2 >>> 16) & 0xFF, g2 = (c2 >>> 8) & 0xFF, b2 = c2 & 0xFF;
        int a = Math.round(a1 + (a2 - a1) * t);
        int r = Math.round(r1 + (r2 - r1) * t);
        int g = Math.round(g1 + (g2 - g1) * t);
        int b = Math.round(b1 + (b2 - b1) * t);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    private static String trimText(String text, int maxChars) {
        if (text == null) return "";
        if (text.length() <= maxChars) return text;
        return text.substring(0, Math.max(0, maxChars - 1)) + "…";
    }
}
