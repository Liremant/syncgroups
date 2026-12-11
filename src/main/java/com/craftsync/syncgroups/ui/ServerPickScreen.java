package com.craftsync.syncgroups.ui;

import com.craftsync.syncgroups.SyncGroupsMod;
import com.craftsync.syncgroups.core.Diag;
import com.craftsync.syncgroups.core.Group;
import com.craftsync.syncgroups.core.ServerKey;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.ServerList;
import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The same server picker backs creation and edits; only an explicit save changes an existing group. */
public class ServerPickScreen extends Screen {
    private static final int HEADER = 38;
    private final Screen parent;
    private final Screen doneScreen;
    private final Group draft;
    private final Map<String, ServerData> servers = new LinkedHashMap<>();
    private final Set<String> missing = new LinkedHashSet<>();
    private final Map<String, Component> locked = new LinkedHashMap<>();
    private final Set<String> selected = new LinkedHashSet<>();
    private ServerPickList list;
    private Button apply;
    private boolean saving;
    private Component error;

    public ServerPickScreen(Screen parent, Screen doneScreen) {
        this(parent, doneScreen, null);
    }

    ServerPickScreen(Screen parent, Group group) {
        this(parent, parent, group.copyOf());
    }

    private ServerPickScreen(Screen parent, Screen doneScreen, Group draft) {
        super(Component.translatable(draft == null ? "syncgroups.pick.title" : "syncgroups.edit.title"));
        this.parent = parent;
        this.doneScreen = doneScreen;
        this.draft = draft;
        ServerList saved = new ServerList(minecraft);
        saved.load();
        Map<String, ServerData> savedByKey = new LinkedHashMap<>();
        for (int i = 0; i < saved.size(); i++) {
            ServerData server = saved.get(i);
            String key = ServerKey.normalize(server.ip);
            if (!key.isEmpty()) {
                savedByKey.putIfAbsent(key, server);
            }
        }
        if (draft != null) {
            selected.addAll(draft.servers);
            for (String key : draft.servers) {
                ServerData data = savedByKey.remove(key);
                if (data == null) {
                    String address = draft.rawAddresses.getOrDefault(key, key);
                    String name = draft.nameOf(key);
                    data = new ServerData(name == null ? address : name, address, ServerData.Type.OTHER);
                    missing.add(key);
                }
                servers.put(key, data);
            }
        }
        servers.putAll(savedByKey);
        for (Group group : SyncGroupsMod.store().all()) {
            boolean current = draft != null && draft.id.equals(group.id);
            for (String key : group.addresses()) {
                if (!selected.contains(key)) {
                    locked.putIfAbsent(key, current ? Component.translatable("syncgroups.pick.alias")
                            : Component.translatable("syncgroups.pick.inGroup", group.tag));
                }
            }
        }
    }

    @Override
    protected void init() {
        boolean editing = draft != null;
        double scroll = list == null ? 0 : list.scrollAmount();
        int bottom = height - (editing ? 60 : 36);
        list = addRenderableWidget(new ServerPickList(minecraft, width, Math.max(1, bottom - HEADER), HEADER, this));
        list.setScrollAmount(scroll);
        int w = Math.min(320, width - 16);
        int x = (width - w) / 2;
        int half = (w - 4) / 2;
        if (editing) {
            int third = (w - 8) / 3;
            int step = third + 4;
            addButton("syncgroups.manage.rename", x, height - 52, third, () ->
                    minecraft.setScreenAndShow(new RenameGroupScreen(this, draft.tag, tag -> draft.tag = tag)));
            addButton("syncgroups.manage.recolor", x + step, height - 52, third, () ->
                    minecraft.setScreenAndShow(new RecolorGroupScreen(this, draft.colorInt(), color ->
                            draft.color = String.format("#%06X", color & 0xFFFFFF))));
            Button mods = addRenderableWidget(Button.builder(Component.translatable("syncgroups.edit.mods",
                                    SyncGroupsMod.engine().activeSpecs(draft).size()),
                            b -> minecraft.setScreenAndShow(new ModSelectScreen(this, draft)))
                    .tooltip(Tooltip.create(Component.translatable("syncgroups.manage.mods.tip")))
                    .bounds(x + 2 * step, height - 52, w - 2 * step, 20).build());
            mods.active = !saving;
            addButton("syncgroups.manage.dissolve", x, height - 28, third, this::confirmDissolve);
            addButton("gui.cancel", x + step, height - 28, third, this::onClose);
            apply = addButton("syncgroups.edit.save", x + 2 * step, height - 28, w - 2 * step, this::apply);
        } else {
            addButton("gui.cancel", x, height - 28, half, this::onClose);
            apply = addButton("syncgroups.pick.next", x + half + 4, height - 28, w - half - 4, this::apply);
        }
        refreshApply();
    }

    private Button addButton(String key, int x, int y, int w, Runnable action) {
        Button button = addRenderableWidget(Button.builder(Component.translatable(key), b -> action.run())
                .bounds(x, y, w, 20).build());
        button.active = !saving;
        return button;
    }

    Map<String, ServerData> servers() {
        return servers;
    }

    boolean selected(String key) {
        return selected.contains(key);
    }

    boolean toggle(String key) {
        if (saving || locked.containsKey(key)) {
            return false;
        }
        if (!selected.remove(key)) {
            selected.add(key);
        }
        error = null;
        refreshApply();
        return true;
    }

    Component secondary(String key, String address) {
        Component reason = locked.get(key);
        if (reason != null) {
            return reason;
        }
        String shown = SyncGroupsMod.config().hideServerAddresses ? "••••••••" : address;
        return missing.contains(key) ? Component.translatable("syncgroups.pick.unsaved", shown) : Component.literal(shown);
    }

    boolean locked(String key) {
        return locked.containsKey(key);
    }

    private void refreshApply() {
        apply.active = !saving && selected.size() >= (draft == null ? 2 : 1);
        apply.setTooltip(apply.active || saving ? null : Tooltip.create(Component.translatable(
                draft == null ? "syncgroups.pick.need" : "syncgroups.edit.needServer")));
    }

    private void apply() {
        if (!apply.active) {
            return;
        }
        List<ServerData> picked = servers.entrySet().stream().filter(entry -> selected.contains(entry.getKey()))
                .map(Map.Entry::getValue).toList();
        if (draft == null) {
            minecraft.setScreenAndShow(new CreateGroupScreen(this, doneScreen, picked));
            return;
        }
        Group snapshot = draft.copyOf();
        snapshot.servers = new ArrayList<>();
        for (ServerData server : picked) {
            String key = ServerKey.normalize(server.ip);
            snapshot.servers.add(key);
            if (!draft.contains(key)) {
                snapshot.rawAddresses.put(key, server.ip);
                snapshot.rememberName(key, server.name);
            }
        }
        save(snapshot, false);
    }

    private void confirmDissolve() {
        minecraft.setScreenAndShow(new ConfirmScreen(confirmed -> {
            minecraft.setScreenAndShow(this);
            if (confirmed) {
                save(draft.copyOf(), true);
            }
        }, Component.translatable("syncgroups.manage.confirm.title"),
                Component.translatable("syncgroups.manage.confirm.dissolve.message", draft.tag)));
    }

    private void save(Group snapshot, boolean dissolve) {
        if (minecraft.level != null || minecraft.getConnection() != null) {
            error = Component.translatable("syncgroups.edit.leaveWorld");
            return;
        }
        saving = true;
        error = null;
        rebuildWidgets();
        SyncGroupsMod.afterPendingPushes(() -> {
            try {
                if (dissolve) {
                    SyncGroupsMod.engine().dissolveGroup(snapshot, SyncGroupsMod.store());
                } else {
                    SyncGroupsMod.engine().editGroup(snapshot, SyncGroupsMod.store());
                }
                minecraft.execute(() -> {
                    saving = false;
                    SyncGroupsMod.toast(Component.translatable("syncgroups.toast.title"),
                            Component.translatable(dissolve ? "syncgroups.toast.dissolved" : "syncgroups.toast.edited", snapshot.tag));
                    if (minecraft.gui.screen() == this) {
                        minecraft.setScreenAndShow(doneScreen);
                    }
                });
            } catch (IOException | RuntimeException e) {
                Diag.error("EDIT: could not save group " + snapshot.id, e);
                minecraft.execute(() -> {
                    saving = false;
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
        String heading = draft == null ? title.getString()
                : Component.translatable("syncgroups.edit.named", draft.tag).getString();
        g.centeredText(font, SyncGroupsScreen.clip(font, heading, width - 16), width / 2, 12, 0xFFFFFFFF);
        Component status = saving ? Component.translatable("syncgroups.manage.busy")
                : error != null ? error : Component.translatable(
                        draft == null ? "syncgroups.pick.step" : "syncgroups.pick.selected", selected.size());
        g.centeredText(font, SyncGroupsScreen.clip(font, status.getString(), width - 16), width / 2, 26,
                error == null ? 0xFFAAAAAA : 0xFFFF5555);
        if (servers.isEmpty()) {
            g.centeredText(font, Component.translatable("syncgroups.pick.empty"), width / 2,
                    list.getY() + list.getHeight() / 2, 0xFFAAAAAA);
        }
    }

    @Override
    public void onClose() {
        if (!saving) {
            minecraft.setScreenAndShow(parent);
        }
    }
}
