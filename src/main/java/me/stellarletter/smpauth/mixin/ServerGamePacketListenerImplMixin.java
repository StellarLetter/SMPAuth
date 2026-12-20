package me.stellarletter.smpauth.mixin;

import me.stellarletter.smpauth.AuthCommands;
import me.stellarletter.smpauth.AuthRuntime;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundChatCommandPacket;
import net.minecraft.network.protocol.game.ServerboundChatCommandSignedPacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 未认证玩家的就地拦截（登录世界已取消，玩家留在原位置）：
 * <ul>
 *   <li>命令：只允许 invite / login / set（/auth 及其他一律拒绝）；</li>
 *   <li>移动：直接丢弃玩家移动包（本地预测位移不会变成服务端位置）；</li>
 *   <li>动作：丢弃使用/丢弃/交换/冲刺/鞘翅等动作包。</li>
 * </ul>
 * 所有拦截都以“当前连接是否已认证”判定，因此有无客户端、在哪个世界都一致生效。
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

    /** 未认证玩家不能移动（丢弃移动包；tick 中的位置冻结再做兜底）。 */
    @Inject(method = "handleMovePlayer", at = @At("HEAD"), cancellable = true)
    private void smpauth$blockMove(ServerboundMovePlayerPacket packet, CallbackInfo ci) {
        if (AuthRuntime.isPending(this.player)) {
            ci.cancel();
        }
    }

    /** 未认证玩家不能使用/丢弃/交换物品等玩家动作。 */
    @Inject(method = "handlePlayerAction", at = @At("HEAD"), cancellable = true)
    private void smpauth$blockPlayerAction(ServerboundPlayerActionPacket packet, CallbackInfo ci) {
        if (AuthRuntime.isPending(this.player)) {
            ci.cancel();
        }
    }

    /** 冲刺、鞘翅、打开坐骑物品栏等玩家命令包一律丢弃。 */
    @Inject(method = "handlePlayerCommand", at = @At("HEAD"), cancellable = true)
    private void smpauth$blockPlayerCommand(ServerboundPlayerCommandPacket packet, CallbackInfo ci) {
        if (AuthRuntime.isPending(this.player)) {
            ci.cancel();
        }
    }
}
