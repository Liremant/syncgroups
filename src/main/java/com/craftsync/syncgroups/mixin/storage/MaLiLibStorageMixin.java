package com.craftsync.syncgroups.mixin.storage;

import com.craftsync.syncgroups.SyncGroupsMod;
import com.craftsync.syncgroups.integration.LitematicaStorage;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.multiplayer.ServerData;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

@Pseudo
@Mixin(targets = "fi.dy.masa.malilib.util.StringUtils", remap = false)
abstract class MaLiLibStorageMixin {
    @WrapOperation(method = "getWorldOrServerName()Ljava/lang/String;",
            at = @At(value = "FIELD", opcode = Opcodes.GETFIELD,
                    target = "Lnet/minecraft/client/multiplayer/ServerData;ip:Ljava/lang/String;"))
    private static String syncgroups$storageAddress(ServerData server, Operation<String> original) {
        String address = original.call(server);
        return LitematicaStorage.inLookup() ? SyncGroupsMod.storageAddress(server, "litematica", address) : address;
    }
}
