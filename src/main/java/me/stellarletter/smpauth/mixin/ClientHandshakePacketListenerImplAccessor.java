package me.stellarletter.smpauth.mixin;

import net.minecraft.client.multiplayer.ClientHandshakePacketListenerImpl;
import net.minecraft.client.multiplayer.ServerData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 登录阶段 Minecraft.getCurrentServer() 还是 null（要等进入游戏、创建 ClientPacketListener 才有），
 * 需要从登录握手监听器里读取这次连接使用的 ServerData（含服务器地址）。
 */
@Mixin(ClientHandshakePacketListenerImpl.class)
public interface ClientHandshakePacketListenerImplAccessor {

    @Accessor("serverData")
    ServerData smpauth$getServerData();
}
