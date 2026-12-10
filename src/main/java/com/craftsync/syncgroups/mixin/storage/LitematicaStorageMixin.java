package com.craftsync.syncgroups.mixin.storage;

import com.craftsync.syncgroups.integration.LitematicaStorage;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

@Pseudo
@Mixin(targets = "fi.dy.masa.litematica.data.DataManager", remap = false)
abstract class LitematicaStorageMixin {
    @WrapOperation(method = "getAreaSelectionsBaseDirectory", at = @At(value = "INVOKE",
            target = "Lfi/dy/masa/malilib/util/StringUtils;getWorldOrServerName()Ljava/lang/String;"))
    private static String syncgroups$selectionFolder(Operation<String> original) {
        return LitematicaStorage.duringLookup(original::call);
    }

    @WrapOperation(method = "getCurrentStorageFile", at = @At(value = "INVOKE",
            target = "Lfi/dy/masa/malilib/util/StringUtils;getStorageFileName(ZLjava/lang/String;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;"))
    private static String syncgroups$settingsFile(boolean perServer, String prefix, String suffix,
                                                  String fallback, Operation<String> original) {
        return LitematicaStorage.duringLookup(() -> original.call(perServer, prefix, suffix, fallback));
    }
}
