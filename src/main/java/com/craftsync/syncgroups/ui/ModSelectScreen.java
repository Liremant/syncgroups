package com.craftsync.syncgroups.ui;

import com.craftsync.syncgroups.SyncGroupsMod;
import com.craftsync.syncgroups.core.Group;
import com.craftsync.syncgroups.integration.ModSyncSpec;
import com.craftsync.syncgroups.integration.SyncMode;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Checkbox;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratableEntry;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public class ModSelectScreen extends Screen {
    private static final int TOP = 32;
    private static final int FOOTER = 60;
    private final Screen parent;
    private final Group group;
    private final List<ModSyncSpec> specs;
    private final Set<String> original;
    private final Set<String> selected;
    private boolean defaults;
    private ModList list;
    private Button defaultsButton;

    public ModSelectScreen(Screen parent, Group group) {
        super(Component.translatable("syncgroups.mods.title", group.tag));
        this.parent = parent;
        this.group = group;
        specs = SyncGroupsMod.engine().activeSpecs();
        original = new LinkedHashSet<>(group.mods != null ? group.mods : specs.stream().map(s -> s.modId).toList());
        selected = new LinkedHashSet<>(original);
        defaults = group.mods == null;
    }

    @Override
    protected void init() {
        int w = Math.min(320, width - 16);
        int half = (w - 4) / 2;
        int x = (width - w) / 2;
        if (!specs.isEmpty()) {
            double scroll = list == null ? 0 : list.scrollAmount();
            list = addRenderableWidget(new ModList(w, Math.max(1, height - TOP - FOOTER)));
            list.setScrollAmount(scroll);
        }
        defaultsButton = addRenderableWidget(Button.builder(Component.translatable("syncgroups.mods.defaults"), button -> {
            selected.clear();
            specs.forEach(spec -> selected.add(spec.modId));
            defaults = true;
            rebuildWidgets();
        }).bounds(x, height - 52, w, 20).build());
        defaultsButton.active = !defaults;
        addRenderableWidget(Button.builder(Component.translatable("gui.cancel"), button -> onClose())
                .bounds(x, height - 28, half, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("gui.done"), button -> {
            group.mods = defaults ? null : List.copyOf(selected);
            onClose();
        }).bounds(x + half + 4, height - 28, w - half - 4, 20).build());
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        super.extractRenderState(g, mouseX, mouseY, partialTick);
        g.centeredText(font, SyncGroupsScreen.clip(font, title.getString(), width - 16), width / 2, 16, 0xFFFFFFFF);
        if (specs.isEmpty()) {
            g.centeredText(font, Component.translatable("syncgroups.mods.empty"), width / 2, 55, 0xFFAAAAAA);
        }
    }

    @Override
    public void onClose() {
        minecraft.setScreenAndShow(parent);
    }

    private final class ModList extends ContainerObjectSelectionList<ModEntry> {
        private final int rowWidth;

        ModList(int rowWidth, int listHeight) {
            super(ModSelectScreen.this.minecraft, ModSelectScreen.this.width, listHeight, TOP, 24);
            this.rowWidth = rowWidth;
            specs.forEach(spec -> addEntry(new ModEntry(spec, rowWidth)));
        }

        @Override
        public int getRowWidth() {
            return rowWidth;
        }
    }

    private final class ModEntry extends ContainerObjectSelectionList.Entry<ModEntry> {
        private final Checkbox box;

        ModEntry(ModSyncSpec spec, int rowWidth) {
            String id = spec.modId;
            Component name = Component.literal(FabricLoader.getInstance().getModContainer(id)
                    .map(mod -> mod.getMetadata().getName()).orElse(id));
            var builder = Checkbox.builder(name, font).selected(selected.contains(id)).maxWidth(rowWidth - 24)
                    .onValueChange((box, on) -> {
                        if (on) {
                            selected.add(id);
                        } else {
                            selected.remove(id);
                        }
                        defaults = group.mods == null && selected.equals(original);
                        defaultsButton.active = !defaults;
                    });
            if (SyncGroupsMod.config().activeMode() == SyncMode.REDIRECT && !SyncGroupsMod.engine().redirectAvailable(id)) {
                builder.tooltip(Tooltip.create(Component.translatable("syncgroups.mods.redirectUnavailable")));
            }
            box = builder.build();
        }

        @Override
        public void extractContent(GuiGraphicsExtractor graphics, int mouseX, int mouseY, boolean hovered, float tick) {
            box.setX(getContentX() + 8);
            box.setY(getContentY() + (getContentHeight() - box.getHeight()) / 2);
            box.extractRenderState(graphics, mouseX, mouseY, tick);
        }

        @Override
        public List<? extends GuiEventListener> children() {
            return List.of(box);
        }

        @Override
        public List<? extends NarratableEntry> narratables() {
            return List.of(box);
        }
    }
}
