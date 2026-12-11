package com.craftsync.syncgroups.ui;

import com.craftsync.syncgroups.SyncGroupsMod;
import com.craftsync.syncgroups.core.Colors;
import com.craftsync.syncgroups.core.Diag;
import com.craftsync.syncgroups.core.ServerKey;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Spec §5.3, step 2 of the wizard: tag (max 16 chars) + full color picker.
 * After a successful create the player is sent back to the server list
 * (doneScreen), not to the management screen.
 */
public class CreateGroupScreen extends Screen {

    private static final int PICKER_W = 220;
    private static final int PICKER_H = 140;
    /** Gap between the picker block and the tag/button column. */
    private static final int COLUMN_GAP = 26;
    private static final int COLUMN_W = 130;

    private final Screen parent;     // cancel goes here (the wizard's previous step)
    private final Screen doneScreen; // successful create goes here (the server list)
    private final List<ServerData> servers;
    private EditBox tagBox;
    private ColorPicker picker;
    private int initialColor;
    private int pickerX;
    /** Shown under the buttons when creation failed; null while everything is fine. */
    private Component error;
    /** Typed tag, restored across init() (window resize rebuilds the box empty). */
    private String tagText = "";
    private Button create;
    /** Seeding moves whole folders (Xaero maps are hundreds of MB): off the render thread. */
    private boolean busy;

    public CreateGroupScreen(Screen parent, Screen doneScreen, List<ServerData> servers) {
        super(Component.translatable("syncgroups.create.title"));
        this.parent = parent;
        this.doneScreen = doneScreen;
        this.servers = servers;
        // Chosen once per screen: re-initialising on window resize must not
        // silently hand the user a different color than the one they picked.
        this.initialColor = Colors.randomGroupColor();
    }

    @Override
    protected void init() {
        if (picker != null) {
            initialColor = picker.colorInt();
        }
        int pickerWidth = Math.max(1, Math.min(PICKER_W,
                width - COLUMN_W - COLUMN_GAP - ColorPicker.layoutWidth(0) - 16));
        int pickerHeight = Math.max(1, Math.min(PICKER_H, height - 110));
        pickerX = (width - ColorPicker.layoutWidth(pickerWidth) - COLUMN_GAP - COLUMN_W) / 2;
        picker = new ColorPicker(pickerX, 50, pickerWidth, pickerHeight, initialColor);
        int rx = pickerX + ColorPicker.layoutWidth(pickerWidth) + COLUMN_GAP;

        tagBox = new EditBox(font, rx, 70, COLUMN_W, 20, Component.translatable("syncgroups.create.tag"));
        tagBox.setMaxLength(16);
        tagBox.setValue(tagText); // resize rebuilds the box empty; keep what was typed
        addRenderableWidget(tagBox);

        // Cancel sits above Create: the primary action takes the bottom slot,
        // matching vanilla screens where "Done"/"Create" is the last button.
        Button cancel = addRenderableWidget(Button.builder(Component.translatable("gui.cancel"), b -> onClose())
                .bounds(rx, 102, COLUMN_W, 20).build());
        cancel.active = !busy;
        tagBox.setEditable(!busy);
        // Keep a field reference: the responder below updates it as the tag is typed.
        create = Button.builder(Component.translatable("syncgroups.create.confirm"), b -> onCreate())
                .bounds(rx, 128, COLUMN_W, 20)
                .build();
        create.active = !busy && !tagText.isBlank();
        addRenderableWidget(create);
        // Registered after `create` exists: setValue above fires it once, and every
        // keystroke after that keeps the button's state in sync with the text.
        tagBox.setResponder(s -> {
            tagText = s;
            create.active = !busy && !s.isBlank();
        });
    }

    private void onCreate() {
        String tag = tagText.trim();
        if (busy || tag.isEmpty()) {
            return;
        }
        Map<String, String> names = new LinkedHashMap<>();
        List<String> addresses = new ArrayList<>();
        for (ServerData server : servers) {
            String key = ServerKey.normalize(server.ip);
            if (!key.isEmpty() && !names.containsKey(key)) {
                addresses.add(server.ip);
                names.put(key, server.name);
            }
        }
        if (addresses.size() < 2) {
            error = Component.translatable("syncgroups.create.sameServers");
            return;
        }
        int color = picker.colorInt();
        busy = true;
        error = null;
        rebuildWidgets();
        SyncGroupsMod.afterPendingPushes(() -> {
            try {
                SyncGroupsMod.engine().createGroup(tag, color, addresses, names, SyncGroupsMod.store());
                minecraft.execute(() -> {
                    busy = false;
                    SyncGroupsMod.toast(Component.translatable("syncgroups.toast.title"),
                            Component.translatable("syncgroups.toast.created", tag));
                    if (minecraft.gui.screen() == this) {
                        minecraft.setScreenAndShow(doneScreen);
                    }
                });
            } catch (Exception e) {
                Diag.error("CREATE: could not save group", e);
                minecraft.execute(() -> {
                    busy = false;
                    error = Component.translatable("syncgroups.edit.failed");
                    if (minecraft.gui.screen() == this) {
                        rebuildWidgets();
                    }
                });
            }
        });
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        super.extractRenderState(g, mouseX, mouseY, partialTick);
        g.centeredText(font, title, width / 2, 12, 0xFFFFFF);
        g.centeredText(font, Component.translatable("syncgroups.create.step"), width / 2, 26, 0x909090);
        g.text(font, Component.translatable("syncgroups.create.color"), pickerX, 40, 0xA0A0A0);
        g.text(font, Component.translatable("syncgroups.create.tag"), tagBox.getX(), tagBox.getY() - 10, 0xA0A0A0);
        picker.draw(g, font);
        Component status = busy ? Component.translatable("syncgroups.manage.busy") : error;
        if (status != null) {
            g.centeredText(font, SyncGroupsScreen.clip(font, status.getString(), width - 16),
                    width / 2, height - 18, error == null ? 0xFFAAAAAA : 0xFFFF5555);
        }
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubled) {
        if (!busy && event.button() == 1 && picker.mouseClicked(event)) {
            return true;
        }
        return super.mouseClicked(event, doubled);
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dragX, double dragY) {
        if (!busy && picker.mouseDragged(event)) {
            return true;
        }
        return super.mouseDragged(event, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        picker.mouseReleased(event);
        return super.mouseReleased(event);
    }

    @Override
    public void onClose() {
        if (!busy) {
            minecraft.setScreenAndShow(parent);
        }
    }
}
