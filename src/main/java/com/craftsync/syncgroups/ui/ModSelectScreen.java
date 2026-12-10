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

import java.io.IOException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public class ModSelectScreen extends Screen {
    private static final int TOP = 32;
    private static final int FOOTER = 74;
    private final Screen parent;
    private final Group group;
    private final List<ModSyncSpec> specs;
    private final Set<String> original;
    private final Set<String> selected;
    private boolean defaults;
    private boolean saving;
    private Component error;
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
            list = addRenderableWidget(new ModList(w, height - TOP - FOOTER));
            list.setScrollAmount(scroll);
        }
        defaultsButton = addRenderableWidget(Button.builder(Component.translatable("syncgroups.mods.defaults"), button -> {
            selected.clear();
            specs.forEach(spec -> selected.add(spec.modId));
            defaults = true;
            error = null;
            rebuildWidgets();
        }).bounds(x, height - 52, w, 20).build());
        defaultsButton.active = !saving && !defaults;
        Button cancel = addRenderableWidget(Button.builder(Component.translatable("gui.cancel"), button -> onClose())
                .bounds(x, height - 28, half, 20).build());
        Button done = addRenderableWidget(Button.builder(Component.translatable("gui.done"), button -> save())
                .bounds(x + half + 4, height - 28, half, 20).build());
        cancel.active = !saving;
        done.active = !saving;
    }

    private void save() {
        boolean unchanged = defaults ? group.mods == null : group.mods != null && selected.equals(original);
        if (unchanged) {
            onClose();
            return;
        }
        List<String> mods = defaults ? null : List.copyOf(selected);
        saving = true;
        error = null;
        rebuildWidgets();
        Thread.ofPlatform().daemon().name("syncgroups-mod-selection").start(() -> {
            try {
                SyncGroupsMod.engine().changeMods(group.id, mods, SyncGroupsMod.store());
                minecraft.execute(() -> {
                    saving = false;
                    SyncGroupsMod.toast(Component.translatable("syncgroups.toast.title"),
                            Component.translatable("syncgroups.toast.mods", group.tag));
                    minecraft.setScreenAndShow(parent);
                });
            } catch (IOException | RuntimeException e) {
                SyncGroupsMod.LOGGER.error("Could not save mod selection for {}", group.id, e);
                minecraft.execute(() -> {
                    saving = false;
                    error = Component.translatable("syncgroups.mods.saveFailed", String.valueOf(e.getMessage()));
                    rebuildWidgets();
                });
            }
        });
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        super.extractRenderState(g, mouseX, mouseY, partialTick);
        g.centeredText(font, SyncGroupsScreen.clip(font, title.getString(), width - 16), width / 2, 16, 0xFFFFFFFF);
        if (specs.isEmpty()) {
            g.centeredText(font, Component.translatable("syncgroups.mods.empty"), width / 2, 55, 0xFFAAAAAA);
        }
        Component status = saving ? Component.translatable("syncgroups.mods.saving") : error;
        if (status != null) {
            g.centeredText(font, SyncGroupsScreen.clip(font, status.getString(), width - 16),
                    width / 2, height - 66, saving ? 0xFFE0C060 : 0xFFFF5555);
        }
    }

    @Override
    public void onClose() {
        if (!saving) {
            minecraft.setScreenAndShow(parent);
        }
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
                        error = null;
                        // Do not rebuild the list here: toggling should retain focus and scroll.
                        defaultsButton.active = !defaults;
                    });
            if (SyncGroupsMod.config().activeMode() == SyncMode.REDIRECT && !SyncGroupsMod.engine().redirectAvailable(id)) {
                builder.tooltip(Tooltip.create(Component.translatable("syncgroups.mods.redirectUnavailable")));
            }
            box = builder.build();
            box.active = !saving;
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
