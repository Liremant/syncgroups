package com.craftsync.syncgroups.mixin;

import com.craftsync.syncgroups.SyncGroupsMod;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.TransferState;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ConnectScreen.class)
abstract class ConnectScreenMixin {
    // startConnecting closes the old world first. Its mods must save under the old identity.
    @Inject(method = "connect", at = @At("HEAD"))
    private void syncgroups$prepareStorage(Minecraft client, ServerAddress address, ServerData server,
                                           TransferState transferState, CallbackInfo ci) {
        SyncGroupsMod.prepareJoin(server);
    }
}
