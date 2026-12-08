package com.craftsync.syncgroups.ui;

import com.craftsync.syncgroups.SyncGroupsMod;
import com.craftsync.syncgroups.core.Group;
import com.craftsync.syncgroups.integration.ModSyncSpec;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Checkbox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Which supported mods this group syncs. Toggling a mod off stops syncing it for
 * this group only (data stays where it is, nothing is deleted); toggling it back on
 * pulls that mod's data on the next join. No need to recreate the group.
 */
public class ModSelectScreen extends Screen {

    private final Screen parent;
    private final Group group;
    /** Working copy of the enabled-mod set; empty means "all". */
    private final List<String> enabled;
    private Component error;

    public ModSelectScreen(Screen parent, Group group) {
        super(Component.translatable("syncgroups.mods.title"));
        this.parent = parent;
        this.group = group;
        // An empty list means "all": materialise the full set so toggles are explicit.
        this.enabled = new ArrayList<>();
        for (ModSyncSpec spec : SyncGroupsMod.engine().activeSpecs()) {
            if (group.syncsMod(spec.modId)) {
                enabled.add(spec.modId);
            }
        }
    }

    @Override
    protected void init() {
        List<ModSyncSpec> specs = SyncGroupsMod.engine().activeSpecs();
        int rowH = 24;
        int top = 44;
        for (int i = 0; i < specs.size(); i++) {
            ModSyncSpec spec = specs.get(i);
            String id = spec.modId;
            Checkbox box = Checkbox.builder(Component.literal(id), font)
                    .pos(width / 2 - 150, top + i * rowH)
                    .selected(enabled.contains(id))
                    .onValueChange((cb, on) -> {
                        if (on) {
                            if (!enabled.contains(id)) {
                                enabled.add(id);
                            }
                        } else {
                            enabled.remove(id);
                        }
                    })
                    .build();
            addRenderableWidget(box);
        }
        if (specs.isEmpty()) {
            // nothing installed: say so instead of an empty screen
        }
        addRenderableWidget(Button.builder(Component.translatable("gui.done"), b -> save())
                .bounds(width / 2 - 100, height - 28, 200, 20)
                .build());
        addRenderableWidget(Button.builder(Component.translatable("gui.cancel"), b -> onClose())
                .bounds(width / 2 - 100, height - 52, 200, 20)
                .build());
    }

    private void save() {
        try {
            Group updated = group.copyOf();
            updated.mods = new ArrayList<>(enabled);
            SyncGroupsMod.store().update(updated);
            SyncGroupsMod.toast(Component.translatable("syncgroups.toast.title"),
                    Component.translatable("syncgroups.toast.mods", updated.tag, enabled.size()));
            minecraft.setScreenAndShow(parent);
        } catch (IOException e) {
            SyncGroupsMod.LOGGER.error("Failed to save group mods", e);
            error = Component.translatable("syncgroups.manage.removeFailed", String.valueOf(e.getMessage()));
        }
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        super.extractRenderState(g, mouseX, mouseY, partialTick);
        g.centeredText(font, title, width / 2, 16, 0xFFFFFF);
        g.centeredText(font, Component.translatable("syncgroups.mods.hint"), width / 2, 30, 0x909090);
        if (error != null) {
            g.centeredText(font, error, width / 2, height - 72, 0xFF5555);
        }
    }

    @Override
    public void onClose() {
        minecraft.setScreenAndShow(parent);
    }
}
