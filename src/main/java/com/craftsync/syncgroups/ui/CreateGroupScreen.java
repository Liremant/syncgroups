package com.craftsync.syncgroups.ui;

import com.craftsync.syncgroups.SyncGroupsMod;
import com.craftsync.syncgroups.core.Colors;
import com.craftsync.syncgroups.core.Group;
import com.craftsync.syncgroups.core.ServerKey;
import net.minecraft.client.Minecraft;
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
    /** Shown under the buttons when creation failed; null while everything is fine. */
    private Component error;
    /** Typed tag, restored across init() (window resize rebuilds the box empty). */
    private String tagText = "";
    private Button create;
    /** Seeding moves whole folders (Xaero maps are hundreds of MB): off the render thread. */
    private volatile boolean busy;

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
        // Centre the whole block (picker + tag column) and keep it on screen: at
        // small window sizes the old fixed offset pushed the tag field and the
        // buttons past the right edge.
        int total = ColorPicker.layoutWidth(PICKER_W) + COLUMN_GAP + COLUMN_W;
        int x0 = Math.max(8, (width - total) / 2);
        picker = new ColorPicker(x0, 50, PICKER_W, PICKER_H, initialColor);

        // On narrow windows (min 427px) the fixed 470px block overflows right:
        // clamp the right column so the tag box and buttons stay on screen.
        int rx = Math.min(x0 + ColorPicker.layoutWidth(PICKER_W) + COLUMN_GAP, width - COLUMN_W - 4);

        tagBox = new EditBox(font, rx, 70, COLUMN_W, 20, Component.translatable("syncgroups.create.tag"));
        tagBox.setMaxLength(16);
        tagBox.setValue(tagText); // resize rebuilds the box empty; keep what was typed
        addRenderableWidget(tagBox);

        // Cancel sits above Create: the primary action takes the bottom slot,
        // matching vanilla screens where "Done"/"Create" is the last button.
        addRenderableWidget(Button.builder(Component.translatable("gui.cancel"), b -> onClose())
                .bounds(rx, 102, COLUMN_W, 20)
                .build());
        // Keep a field reference: the responder below updates it as the tag is typed.
        create = Button.builder(Component.translatable("syncgroups.create.confirm"), b -> onCreate())
                .bounds(rx, 128, COLUMN_W, 20)
                .build();
        create.active = !tagText.isBlank();
        addRenderableWidget(create);
        // Registered after `create` exists: setValue above fires it once, and every
        // keystroke after that keeps the button's state in sync with the text.
        tagBox.setResponder(s -> {
            tagText = s;
            create.active = !s.isBlank();
        });
    }

    private void onCreate() {
        String tag = tagBox.getValue().trim();
        if (tag.isEmpty()) {
            error = Component.translatable("syncgroups.create.needTag");
            return;
        }
        if (busy) {
            return;
        }
        busy = true;
        error = null;
        create.active = false;
        tagBox.setValue(tag); // persist into tagText for the rebuild
        Thread worker = new Thread(() -> {
            String failure = null;
            Group group = null;
            int serverCount = 0;
            try {
                List<String> keys = new ArrayList<>();
                Map<String, String> names = new LinkedHashMap<>();
                for (ServerData server : servers) {
                    String key = ServerKey.normalize(server.ip);
                    // Two saved entries can point at the same address; a duplicated key
                    // would put the same server in the group twice and dissolve the whole
                    // group on the first Remove.
                    if (!names.containsKey(key)) {
                        keys.add(server.ip);
                        names.put(key, server.name);
                    }
                }
                if (keys.size() < 2) {
                    failure = Component.translatable("syncgroups.create.sameServers").getString();
                } else {
                    group = SyncGroupsMod.engine().createGroup(tag, picker.colorInt(), keys, names,
                            SyncGroupsMod.store());
                    serverCount = keys.size();
                }
            } catch (Exception e) {
                // A failed seed (locked file, no write permission, a server already
                // grouped) must not look like a successful create.
                SyncGroupsMod.LOGGER.error("Failed to create group '{}'", tag, e);
                failure = String.valueOf(e.getMessage());
            }
            boolean ok = failure == null && group != null;
            String createdTag = tag;
            Group created = group;
            int count = serverCount;
            final String failureMsg = failure == null
                    ? Component.translatable("syncgroups.create.needTag").getString()
                    : Component.translatable("syncgroups.create.failed", failure).getString();
            Minecraft.getInstance().execute(() -> {
                busy = false;
                if (ok) {
                    SyncGroupsMod.LOGGER.info("Created sync group '{}' ({}) for {} server(s)",
                            createdTag, created.id, count);
                    SyncGroupsMod.toast(Component.translatable("syncgroups.toast.title"),
                            Component.translatable("syncgroups.toast.created", createdTag));
                    // Spec: after creating a group, return to the multiplayer server list.
                    minecraft.setScreenAndShow(doneScreen);
                } else {
                    error = Component.translatable("syncgroups.create.failed", failureMsg);
                    rebuildWidgets();
                }
            });
        }, "syncgroups-create");
        worker.setDaemon(true);
        worker.start();
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        super.extractRenderState(g, mouseX, mouseY, partialTick);
        g.centeredText(font, title, width / 2, 12, 0xFFFFFF);
        g.centeredText(font, Component.translatable("syncgroups.create.step"), width / 2, 26, 0x909090);
        g.text(font, Component.translatable("syncgroups.create.color"), pickerX(), 40, 0xA0A0A0);
        int rx = pickerX() + ColorPicker.layoutWidth(PICKER_W) + COLUMN_GAP;
        g.text(font, Component.translatable("syncgroups.create.tag"), rx, 60, 0xA0A0A0);
        picker.draw(g, font);
        if (error != null) {
            // After the picker and below the swatch: at y=156 the message was painted
            // underneath the SV square, so a rejected create looked like a dead click.
            int ey = Math.min(height - 40, 50 + PICKER_H + 10 + 16 + 12);
            for (var line : font.split(error, Math.max(160, width - 40))) {
                g.centeredText(font, line, width / 2, ey, 0xFF5555);
                ey += font.lineHeight;
            }
        }
    }

    private int pickerX() {
        int total = ColorPicker.layoutWidth(PICKER_W) + COLUMN_GAP + COLUMN_W;
        return Math.max(8, (width - total) / 2);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubled) {
        if (picker.mouseClicked(event)) {
            return true;
        }
        return super.mouseClicked(event, doubled);
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dragX, double dragY) {
        if (picker.mouseDragged(event)) {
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
        minecraft.setScreenAndShow(parent);
    }
}
