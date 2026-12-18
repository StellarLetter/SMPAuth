package me.stellarletter.smpauth.mixin;

import net.minecraft.network.Connection;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 读取监听器底层的 TCP 连接。认证状态绑定到 Connection（而不是仅 UUID），
 * 因此跨世界组切换（同一连接上重入游戏）能保持认证，新连接必须重新认证。
 */
@Mixin(ServerCommonPacketListenerImpl.class)
public interface ServerCommonPacketListenerImplAccessor {

    @Accessor("connection")
    Connection smpauth$getConnection();
}
