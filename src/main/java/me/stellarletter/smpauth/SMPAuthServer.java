package me.stellarletter.smpauth;

import me.stellarletter.smpauth.auth.AuthManager;
import me.stellarletter.smpauth.mixin.ServerCommonPacketListenerImplAccessor;
import me.stellarletter.smpauth.net.AuthKeyAckPayload;
import me.stellarletter.smpauth.net.AuthProofPayload;
import me.stellarletter.smpauth.net.AuthUnavailablePayload;
import me.stellarletter.smpauth.net.LoginAuth;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.fabricmc.fabric.api.networking.v1.ServerConfigurationConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;

/**
 * 专用服务端入口：注册生命周期、玩家事件、tick、命令与网络接收器。
 * 只有服务端装有 mc-worlds 时才会加载本类。
 */
public final class SMPAuthServer {

    private SMPAuthServer() {
    }

    public static void init() {
        LoginAuth.init();

        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
                AuthCommands.register(dispatcher));

        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            try {
                AuthRuntime.start(server);
            } catch (Throwable t) {
                SMPAuth.LOGGER.error("SMPAuth 启动失败，服务器将拒绝玩家进入", t);
            }
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(AuthRuntime::stop);

        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            AuthManager manager = AuthRuntime.get(server);
            if (manager == null) {
                handler.player.connection.disconnect(
                        Component.literal("[认证] 认证模块未就绪，暂时无法进入服务器。"));
                return;
            }
            manager.onJoin(handler.player);
        });

        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            AuthManager manager = AuthRuntime.get(server);
            if (manager == null) {
                return;
            }
            Connection conn = AuthManager.connectionOf(handler.player);
            if (conn != null) {
                manager.onDisconnect(handler.player.getUUID(), conn);
            }
        });

        // 世界组切换会经过配置阶段；若玩家此时断开，也必须清掉认证/会话，防止同一 UUID 的新连接误继承。
        ServerConfigurationConnectionEvents.DISCONNECT.register((handler, server) -> {
            AuthManager manager = AuthRuntime.get(server);
            if (manager == null) {
                return;
            }
            try {
                Connection conn = ((ServerCommonPacketListenerImplAccessor) (Object) handler).smpauth$getConnection();
                var owner = handler.getOwner();
                if (conn != null && owner != null) {
                    manager.onDisconnect(owner.id(), conn);
                }
            } catch (RuntimeException e) {
                SMPAuth.LOGGER.debug("处理配置阶段断开时出错：{}", e.toString());
            }
        });

        ServerTickEvents.END_SERVER_TICK.register(server -> {
            AuthManager manager = AuthRuntime.get(server);
            if (manager != null) {
                manager.tick();
            }
        });

        ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) -> {
            if (entity instanceof ServerPlayer player && player.level().getServer() != null) {
                AuthManager manager = AuthRuntime.get(player.level().getServer());
                if (manager != null && manager.isPending(player)) {
                    return false;
                }
            }
            return true;
        });

        ServerMessageEvents.ALLOW_CHAT_MESSAGE.register((message, sender, params) ->
                !AuthRuntime.isPending(sender));

        // 未认证玩家不能与世界交互 / 使用物品 / 攻击方块
        UseBlockCallback.EVENT.register((player, level, hand, hitResult) -> blockIfPending(player));
        UseItemCallback.EVENT.register((player, level, hand) -> blockIfPending(player));
        UseEntityCallback.EVENT.register((player, level, hand, entity, hitResult) -> blockIfPending(player));
        AttackBlockCallback.EVENT.register((player, level, hand, pos, direction) -> blockIfPending(player));

        // 客户端密钥协议
        ServerPlayNetworking.registerGlobalReceiver(AuthProofPayload.TYPE, (payload, context) -> {
            AuthManager manager = AuthRuntime.get(context.server());
            if (manager != null) {
                context.server().execute(() -> manager.onProof(context.player(), payload.mac()));
            }
        });
        ServerPlayNetworking.registerGlobalReceiver(AuthUnavailablePayload.TYPE, (payload, context) -> {
            AuthManager manager = AuthRuntime.get(context.server());
            if (manager != null) {
                context.server().execute(() -> manager.onUnavailable(context.player(), payload.protocolVersion()));
            }
        });
        ServerPlayNetworking.registerGlobalReceiver(AuthKeyAckPayload.TYPE, (payload, context) -> {
            AuthManager manager = AuthRuntime.get(context.server());
            if (manager != null) {
                context.server().execute(() -> manager.onKeyAck(context.player(), payload.issueId()));
            }
        });
    }

    private static InteractionResult blockIfPending(net.minecraft.world.entity.player.Player player) {
        if (player instanceof ServerPlayer serverPlayer && AuthRuntime.isPending(serverPlayer)) {
            return InteractionResult.FAIL;
        }
        return InteractionResult.PASS;
    }
}
