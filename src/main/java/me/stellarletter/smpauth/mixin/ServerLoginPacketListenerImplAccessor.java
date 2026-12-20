package me.stellarletter.smpauth.mixin;

import com.mojang.authlib.GameProfile;
import net.minecraft.server.network.ServerLoginPacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 登录监听器在 QUERY_START 时还没有把 GameProfile 写入 Fabric 的 PacketContext
 * （那步在 verifyLoginAndFinishConnectionSetup 里），因此直接读取已解析的玩家档案。
 */
@Mixin(ServerLoginPacketListenerImpl.class)
public interface ServerLoginPacketListenerImplAccessor {

    @Accessor("resolvedUserProfile")
    GameProfile smpauth$getResolvedProfile();
}
