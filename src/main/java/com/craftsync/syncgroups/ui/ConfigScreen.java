package com.craftsync.syncgroups.ui;

import com.craftsync.syncgroups.SyncGroupsMod;
import com.craftsync.syncgroups.integration.PathsConfig;
import com.craftsync.syncgroups.integration.SyncMode;
import com.mojang.blaze3d.Blaze3D;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

public class ConfigScreen extends Screen {
    private final Screen parent;
    private Component error;
    private Button autosave;

    public ConfigScreen(Screen parent) {
        super(Component.translatable("syncgroups.config.title"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        PathsConfig cfg = SyncGroupsMod.config();
        int w = Math.min(320, width - 16);
        int x = (width - w) / 2;
        int half = (w - 4) / 2;
        int right = x + half + 4;
        int top = Math.max(30, (height - 184) / 2);

        addRenderableWidget(CycleButton.builder(
                        (SyncMode mode) -> Component.translatable("syncgroups.config.mode." + mode.id()), cfg.mode())
                .withValues(SyncMode.values())
                .withTooltip(mode -> tip("syncgroups.config.mode." + mode.id() + ".tip"))
                .create(x, top, w, 20, Component.translatable("syncgroups.config.mode"), (button, mode) -> {
                    if (!SyncGroupsMod.saveMode(mode)) {
                        button.setValue(cfg.mode());
                        error = Component.translatable("syncgroups.config.saveFailed");
                    } else {
                        error = null;
                    }
                    updateAutosave(cfg);
                }));

        autosave = addRenderableWidget(Button.builder(pushLabel(cfg), button -> {
            int previous = cfg.periodicPushMinutes;
            cfg.periodicPushMinutes = switch (previous) {
                case 1 -> 2;
                case 2 -> 5;
                case 5 -> 10;
                case 10 -> 30;
                default -> 1;
            };
            if (!save()) {
                cfg.periodicPushMinutes = previous;
            }
            button.setMessage(pushLabel(cfg));
        }).tooltip(tip("syncgroups.config.push.tip")).bounds(x, top + 24, half, 20).build());
        updateAutosave(cfg);

        addRenderableWidget(Button.builder(tagsLabel(cfg), button -> {
            cfg.showGroupTags = !cfg.showGroupTags;
            if (!save()) {
                cfg.showGroupTags = !cfg.showGroupTags;
            }
            button.setMessage(tagsLabel(cfg));
        }).tooltip(tip("syncgroups.config.tags.tip")).bounds(right, top + 24, half, 20).build());
        addRenderableWidget(Button.builder(ipLabel(cfg), button -> {
            cfg.hideServerAddresses = !cfg.hideServerAddresses;
            if (!save()) {
                cfg.hideServerAddresses = !cfg.hideServerAddresses;
            }
            button.setMessage(ipLabel(cfg));
        }).tooltip(tip("syncgroups.config.hideips.tip")).bounds(x, top + 48, half, 20).build());
        addRenderableWidget(Button.builder(menuLabel(cfg), button -> {
            cfg.showMenuButton = !cfg.showMenuButton;
            if (!save()) {
                cfg.showMenuButton = !cfg.showMenuButton;
            }
            button.setMessage(menuLabel(cfg));
        }).tooltip(tip("syncgroups.config.menubutton.tip")).bounds(right, top + 48, half, 20).build());

        addRenderableWidget(Button.builder(Component.translatable("syncgroups.config.manage"), button ->
                        minecraft.setScreenAndShow(SyncGroupsMod.store().all().isEmpty()
                                ? new ServerPickScreen(this, this, this) : new SyncGroupsScreen(this, this)))
                .bounds(x, top + 72, half, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("syncgroups.config.openFolder"), button ->
                        Blaze3D.openPath(SyncGroupsMod.engine().rootDir))
                .tooltip(tip("syncgroups.config.openFolder.tip")).bounds(right, top + 72, half, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("gui.done"), button -> onClose())
                .bounds((width - w) / 2, height - 28, w, 20).build());
    }

    private boolean save() {
        boolean saved = SyncGroupsMod.saveConfig();
        error = saved ? null : Component.translatable("syncgroups.config.saveFailed");
        return saved;
    }

    private void updateAutosave(PathsConfig cfg) {
        autosave.active = cfg.mode() != SyncMode.REDIRECT;
    }

    private static Tooltip tip(String key) {
        return Tooltip.create(Component.translatable(key));
    }

    private static Component tagsLabel(PathsConfig cfg) {
        return Component.translatable("syncgroups.config.tags", visibility(cfg.showGroupTags));
    }

    private static Component ipLabel(PathsConfig cfg) {
        return Component.translatable("syncgroups.config.hideips", visibility(!cfg.hideServerAddresses));
    }

    private static Component menuLabel(PathsConfig cfg) {
        return Component.translatable("syncgroups.config.menubutton", visibility(cfg.showMenuButton));
    }

    private static Component pushLabel(PathsConfig cfg) {
        return Component.translatable("syncgroups.config.push", cfg.periodicPushMinutes);
    }

    private static Component visibility(boolean show) {
        return Component.translatable(show ? "syncgroups.config.on" : "syncgroups.config.off");
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        super.extractRenderState(g, mouseX, mouseY, partialTick);
        g.centeredText(font, title, width / 2, 12, 0xFFFFFFFF);
        PathsConfig cfg = SyncGroupsMod.config();
        Component status = error;
        if (status == null && cfg.mode() != cfg.activeMode()) {
            status = Component.translatable(cfg.mode() == cfg.launchMode()
                    ? "syncgroups.config.mode.fallback" : "syncgroups.config.mode.deferred");
        }
        if (status != null) {
            int y = Math.max(30, (height - 184) / 2) + 100;
            for (var line : font.split(status, width - 16)) {
                g.centeredText(font, line, width / 2, y, error == null ? 0xFFE0C060 : 0xFFFF5555);
                y += font.lineHeight + 1;
            }
        }
    }

    @Override
    public void onClose() {
        minecraft.setScreenAndShow(parent);
    }
}
