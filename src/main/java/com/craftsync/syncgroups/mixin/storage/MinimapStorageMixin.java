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
@Mixin(targets = "xaero.hud.minimap.world.state.MinimapWorldStateUpdater", remap = false)
abstract class MinimapStorageMixin {
    @WrapOperation(method = "getAutoRootContainerPath(I)Lxaero/hud/path/XaeroPath;",
            at = @At(value = "FIELD", opcode = Opcodes.GETFIELD,
                    target = "Lnet/minecraft/client/multiplayer/ServerData;ip:Ljava/lang/String;"))
    private String syncgroups$storageAddress(ServerData server, Operation<String> original) {
        return SyncGroupsMod.storageAddress(server, "xaerominimap", original.call(server));
    }
}
