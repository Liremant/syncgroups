package com.craftsync.syncgroups.mixin.storage;

import com.craftsync.syncgroups.SyncGroupsMod;
import com.craftsync.syncgroups.integration.ModSyncSpec;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

@Pseudo
@Mixin(targets = "com.seibel.distanthorizons.core.file.structure.ClientOnlySaveStructure", remap = false)
abstract class DistantHorizonsStorageMixin {
    @ModifyReturnValue(method = "getServerFolderName", at = @At("RETURN"))
    private static String syncgroups$canonicalFolder(String original) {
        var server = Minecraft.getInstance().getCurrentServer();
        String name = SyncGroupsMod.storageName(server, "distanthorizons");
        // Use the same NAME_ONLY folder for redirect, import and export.
        return name == null ? original : ModSyncSpec.distantHorizonsFolder(name);
    }
}
