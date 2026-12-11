package com.craftsync.syncgroups.ui;

import com.craftsync.syncgroups.SyncGroupsMod;
import com.craftsync.syncgroups.core.ServerKey;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.screens.FaviconTexture;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

import java.util.Arrays;

/** Vanilla server rows with a checkbox in the space reserved on the right. */
public class ServerPickList extends ObjectSelectionList<ServerPickList.Entry> {
    private static final int ICON = 32;
    private static final int BOX = 16;
    private static final Identifier SELECTED = Identifier.withDefaultNamespace("widget/checkbox_selected");
    private static final Identifier UNSELECTED = Identifier.withDefaultNamespace("widget/checkbox");
    private static final Identifier UNKNOWN = Identifier.withDefaultNamespace("textures/misc/unknown_server.png");
    private final ServerPickScreen screen;

    ServerPickList(Minecraft minecraft, int width, int height, int y, ServerPickScreen screen) {
        super(minecraft, width, height, y, 36);
        this.screen = screen;
        screen.servers().forEach((key, server) -> addEntry(new Entry(key, server)));
    }

    @Override
    public int getRowWidth() {
        return Math.min(320, width - 24);
    }

    public final class Entry extends ObjectSelectionList.Entry<Entry> {
        private final String key;
        private final ServerData server;
        private final FaviconTexture icon;
        private byte[] lastIconBytes;
        private boolean iconReady;

        Entry(String key, ServerData server) {
            this.key = key;
            this.server = server;
            // The vanilla list shares this location. Closing the texture here breaks its icons.
            icon = FaviconTexture.forServer(minecraft.getTextureManager(), server.ip);
        }

        private String displayName() {
            String name = server.name;
            if (name == null || name.isBlank() || key.equals(ServerKey.normalize(name))) {
                return SyncGroupsMod.config().hideServerAddresses ? "••••••••" : server.ip;
            }
            return name;
        }

        @Override
        public void extractContent(GuiGraphicsExtractor g, int mouseX, int mouseY, boolean hovered, float tick) {
            uploadIcon();
            int x = getContentX();
            int y = getContentY();
            int bx = getContentRight() - BOX - 2;
            g.blit(RenderPipelines.GUI_TEXTURED, iconReady ? icon.textureLocation() : UNKNOWN,
                    x, y, 0f, 0f, ICON, ICON, ICON, ICON);
            int textX = x + ICON + 4;
            int room = bx - textX - 4;
            var font = minecraft.font;
            boolean unavailable = screen.locked(key);
            g.text(font, SyncGroupsScreen.clip(font, displayName(), room), textX, y + 2,
                    unavailable ? 0xFFAAAAAA : 0xFFFFFFFF);
            g.text(font, SyncGroupsScreen.clip(font, screen.secondary(key, server.ip).getString(), room),
                    textX, y + 14, 0xFFAAAAAA);
            if (!unavailable) {
                g.blitSprite(RenderPipelines.GUI_TEXTURED, screen.selected(key) ? SELECTED : UNSELECTED,
                        bx, getContentYMiddle() - BOX / 2, BOX, BOX);
            }
        }

        @Override
        public boolean mouseClicked(MouseButtonEvent event, boolean doubled) {
            return event.button() == 1 && screen.toggle(key);
        }

        @Override
        public boolean keyPressed(KeyEvent event) {
            return event.isConfirmation() && screen.toggle(key);
        }

        @Override
        public Component getNarration() {
            return Component.translatable(screen.selected(key) ? "syncgroups.pick.checked" : "syncgroups.pick.unchecked",
                    displayName()).append(". ").append(screen.secondary(key, server.ip));
        }

        private void uploadIcon() {
            byte[] bytes = server.getIconBytes();
            if (Arrays.equals(bytes, lastIconBytes)) {
                return;
            }
            lastIconBytes = bytes;
            iconReady = false;
            if (bytes != null) {
                try {
                    icon.upload(NativeImage.read(bytes));
                    iconReady = true;
                } catch (Exception e) {
                    SyncGroupsMod.LOGGER.warn("Invalid server icon for {}", key, e);
                }
            }
        }
    }
}
