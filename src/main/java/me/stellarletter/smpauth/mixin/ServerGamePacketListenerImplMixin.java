package me.stellarletter.smpauth.mixin;

import me.stellarletter.smpauth.AuthCommands;
import me.stellarletter.smpauth.AuthRuntime;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundChatCommandPacket;
import net.minecraft.network.protocol.game.ServerboundChatCommandSignedPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 未认证玩家只允许使用认证相关命令（invite / login / set，以及带权限的 auth）。
 * 其余命令（含其他 mod 提供的命令）一律拦截，防止在登录世界被传送出去或越权操作。
 */
@Mixin(ServerGamePacketListenerImpl.class)
public abstract class ServerGamePacketListenerImplMixin {

    @Shadow
    public ServerPlayer player;

    @Inject(method = "handleChatCommand", at = @At("HEAD"), cancellable = true)
    private void smpauth$filterUnsignedCommand(ServerboundChatCommandPacket packet, CallbackInfo ci) {
        if (AuthRuntime.isPending(this.player) && !AuthCommands.isAllowedWhilePending(packet.command())) {
            this.player.sendSystemMessage(Component.literal("[认证] 请先完成认证。"));
            ci.cancel();
        }
    }

    @Inject(method = "handleSignedChatCommand", at = @At("HEAD"), cancellable = true)
    private void smpauth$filterSignedCommand(ServerboundChatCommandSignedPacket packet, CallbackInfo ci) {
        if (AuthRuntime.isPending(this.player) && !AuthCommands.isAllowedWhilePending(packet.command())) {
            this.player.sendSystemMessage(Component.literal("[认证] 请先完成认证。"));
            ci.cancel();
        }
    }
}
