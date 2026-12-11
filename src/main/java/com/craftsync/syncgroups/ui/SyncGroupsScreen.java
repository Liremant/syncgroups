package com.craftsync.syncgroups.ui;

import com.craftsync.syncgroups.SyncGroupsMod;
import com.craftsync.syncgroups.core.Group;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratableEntry;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.List;

public class SyncGroupsScreen extends Screen {
    private final Screen parent;
    private GroupList list;

    public SyncGroupsScreen(Screen parent) {
        super(Component.translatable("syncgroups.manage.title"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        double scroll = list == null ? 0 : list.scrollAmount();
        list = addRenderableWidget(new GroupList());
        list.setScrollAmount(scroll);

        int w = Math.min(320, width - 16);
        int x = (width - w) / 2;
        int left = (w - 4) / 2;
        addRenderableWidget(Button.builder(Component.translatable("syncgroups.manage.back"), b -> onClose())
                .bounds(x, height - 28, left, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("syncgroups.manage.new"),
                        b -> minecraft.setScreenAndShow(new ServerPickScreen(this, parent)))
                .bounds(x + left + 4, height - 28, w - left - 4, 20).build());
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        super.extractRenderState(g, mouseX, mouseY, partialTick);
        g.centeredText(font, title, width / 2, 14, 0xFFFFFFFF);
        if (list.children().isEmpty()) {
            g.centeredText(font, Component.translatable("syncgroups.manage.empty"), width / 2, height / 2, 0xFFAAAAAA);
        }
    }

    @Override
    public void onClose() {
        minecraft.setScreenAndShow(parent);
    }

    static String clip(Font font, String text, int maxWidth) {
        if (font.width(text) <= maxWidth) {
            return text;
        }
        int room = maxWidth - font.width("…");
        return room <= 0 ? "" : font.plainSubstrByWidth(text, room) + "…";
    }

    private final class GroupList extends ContainerObjectSelectionList<GroupEntry> {
        GroupList() {
            super(SyncGroupsScreen.this.minecraft, SyncGroupsScreen.this.width, Math.max(1, SyncGroupsScreen.this.height - 68), 32, 36);
            SyncGroupsMod.store().all().forEach(group -> addEntry(new GroupEntry(group)));
        }

        @Override
        public int getRowWidth() {
            return Math.min(320, width - 24);
        }
    }

    private final class GroupEntry extends ContainerObjectSelectionList.Entry<GroupEntry> {
        private final Group group;
        private final Component summary;
        private final Button edit;

        GroupEntry(Group group) {
            this.group = group;
            summary = Component.translatable("syncgroups.manage.summary",
                    group.servers.size(), SyncGroupsMod.engine().activeSpecs(group).size());
            edit = Button.builder(Component.translatable("syncgroups.manage.edit"),
                            b -> minecraft.setScreenAndShow(new ServerPickScreen(SyncGroupsScreen.this, group)))
                    .size(84, 20)
                    .createNarration(ignored -> Component.translatable("syncgroups.manage.editNarration", group.tag)
                            .append(". ").append(summary))
                    .build();
        }

        @Override
        public void extractContent(GuiGraphicsExtractor g, int mouseX, int mouseY, boolean hovered, float partialTick) {
            int x = getContentX();
            int y = getContentY();
            edit.setX(getContentRight() - edit.getWidth());
            edit.setY(getContentYMiddle() - 10);
            g.fill(x + 2, y + 8, x + 12, y + 18, group.colorInt());
            int textX = x + 20;
            int textWidth = edit.getX() - textX - 8;
            g.text(font, clip(font, group.tag, textWidth), textX, y + 5, 0xFFFFFFFF);
            g.text(font, clip(font, summary.getString(), textWidth), textX, y + 18, 0xFFAAAAAA);
            edit.extractRenderState(g, mouseX, mouseY, partialTick);
        }

        @Override
        public List<? extends GuiEventListener> children() {
            return List.of(edit);
        }

        @Override
        public List<? extends NarratableEntry> narratables() {
            return List.of(edit);
        }
    }
}
