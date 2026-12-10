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
@Mixin(targets = "xaero.map.MapProcessor", remap = false)
abstract class WorldMapStorageMixin {
    @WrapOperation(method = "getMainId(ILnet/minecraft/client/multiplayer/ClientPacketListener;)Ljava/lang/String;",
            at = @At(value = "FIELD", opcode = Opcodes.GETFIELD,
                    target = "Lnet/minecraft/client/multiplayer/ServerData;ip:Ljava/lang/String;"))
    private String syncgroups$storageAddress(ServerData server, Operation<String> original) {
        return SyncGroupsMod.storageAddress(server, "xaeroworldmap", original.call(server));
    }
}
