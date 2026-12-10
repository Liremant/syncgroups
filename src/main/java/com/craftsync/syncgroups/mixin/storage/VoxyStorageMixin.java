package com.craftsync.syncgroups.mixin.storage;

import com.craftsync.syncgroups.SyncGroupsMod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.multiplayer.ServerData;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

@Pseudo
@Mixin(targets = "me.cortex.voxy.client.VoxyClientInstance", remap = false)
abstract class VoxyStorageMixin {
    @WrapOperation(method = "getBasePath()Ljava/nio/file/Path;",
            at = @At(value = "FIELD", opcode = Opcodes.GETFIELD,
                    target = "Lnet/minecraft/client/multiplayer/ServerData;ip:Ljava/lang/String;"))
    private static String syncgroups$storageAddress(ServerData server, Operation<String> original) {
        return SyncGroupsMod.storageAddress(server, "voxy", original.call(server));
    }
}
