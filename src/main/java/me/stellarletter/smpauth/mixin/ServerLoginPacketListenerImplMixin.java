package me.stellarletter.smpauth.mixin;

import me.stellarletter.smpauth.AuthRuntime;
import me.stellarletter.smpauth.auth.AuthManager;
import com.mojang.authlib.GameProfile;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerLoginPacketListenerImpl;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 原版 26.4 在登录阶段会先踢掉“已在线的同名/UUID 玩家”再让新连接进来
 * （ServerLoginPacketListenerImpl.verifyLoginAndFinishConnectionSetup 调用
 * PlayerList.disconnectAllPlayersWithProfile）。本 mod 要求在旧玩家仍在线时
 * 直接拒绝新连接，因此在原版踢人之前拦截。
 */
@Mixin(ServerLoginPacketListenerImpl.class)
public abstract class ServerLoginPacketListenerImplMixin {

    @Shadow
    @Final
    private MinecraftServer server;

    @Shadow
    @Final
    private Connection connection;

    @Inject(method = "verifyLoginAndFinishConnectionSetup", at = @At("HEAD"), cancellable = true)
    private void smpauth$blockDuplicateLogin(GameProfile profile, CallbackInfo ci) {
        if (profile == null) {
            return;
        }
        AuthManager manager = AuthRuntime.get(this.server);
        if (manager != null && manager.isIdentityInUse(profile.id(), profile.name(), this.connection)) {
            ((ServerLoginPacketListenerImpl) (Object) this).disconnect(
                    Component.literal("[认证] 已有一名使用相同 ID 的玩家在线，禁止登录。"));
            ci.cancel();
        }
    }
}
