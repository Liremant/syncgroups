package com.craftsync.syncgroups.mixin.storage;

import com.craftsync.syncgroups.integration.RedirectSupport;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

/** Prevents optional-API mixins loading in modpacks that do not contain that mod. */
public final class StorageMixinPlugin implements IMixinConfigPlugin {
    @Override
    public boolean shouldApplyMixin(String target, String mixin) {
        String name = mixin.substring(mixin.lastIndexOf('.') + 1);
        String mod = switch (name) {
            case "BobbyStorageMixin" -> "bobby";
            case "MinimapStorageMixin" -> "xaerominimap";
            case "WorldMapStorageMixin" -> "xaeroworldmap";
            case "LitematicaStorageMixin", "MaLiLibStorageMixin" -> "litematica";
            case "VoxyStorageMixin" -> "voxy";
            case "DistantHorizonsStorageMixin" -> "distanthorizons";
            default -> throw new IllegalArgumentException("Unknown storage mixin: " + mixin);
        };
        return RedirectSupport.available(mod);
    }

    @Override public void onLoad(String mixinPackage) { }
    @Override public String getRefMapperConfig() { return null; }
    @Override public void acceptTargets(Set<String> own, Set<String> other) { }
    @Override public List<String> getMixins() { return null; }
    @Override public void preApply(String target, ClassNode node, String mixin, IMixinInfo info) { }
    @Override public void postApply(String target, ClassNode node, String mixin, IMixinInfo info) { }
}
