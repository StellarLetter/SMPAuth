package me.stellarletter.smpauth.paper.login;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.util.crypto.SignatureData;
import com.github.retrooper.packetevents.wrapper.login.client.WrapperLoginClientEncryptionResponse;
import com.github.retrooper.packetevents.wrapper.login.client.WrapperLoginClientLoginStart;
import com.github.retrooper.packetevents.wrapper.login.server.WrapperLoginServerApplyOptions;
import com.github.retrooper.packetevents.wrapper.login.server.WrapperLoginServerEncryptionRequest;
import io.netty.channel.ChannelPipeline;
import me.stellarletter.smpauth.paper.PaperSettings;
import me.stellarletter.smpauth.paper.SMPAuthPlugin;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.regex.Pattern;

/**
 * 登录阶段的外部认证（MUA Union / Mojang 正版）。
 *
 * <p>服务端保持离线模式与离线 UUID：客户端在 LoginStart 里声称的 UUID 与按名字算出的离线 UUID
 * 不同（说明启动器用外置登录/正版账号启动）时，拦截登录包，按 26.4 的 X25519 会话密钥交换让
 * 客户端完成 joinServer，再由 SMPAuth 自己向 Union/Mojang 查询 hasJoined。PCL 旧版离线启动
 * 使用自己的非标准离线 UUID，SMPAuth 识别其格式后按离线放行，避免误触发外部认证。</p>
 *
 * <p>认证结果只作为“本次登录的外部认证凭据”交给 {@link ExternalAuthResults}，无论成功失败都会
 * 让登录继续（回退到 SMPAuth 基础认证）；认证失败不会在登录阶段踢人。加密策略：ZstdNet 压缩
 * 连接跳过 ApplyOptions(加密) 以保留明文压缩；其余连接按原版启用 AES/CFB8。最终玩家 UUID 始终
 * 由 Paper 离线模式按名字生成。</p>
 */
public final class ExternalAuthPacketListener extends PacketListenerAbstract {

    private static final Pattern VALID_USERNAME = Pattern.compile("^[a-zA-Z0-9_]{2,16}$");
    private static final String[] DECRYPT_ANCHORS = {"splitter", "frame-decoder"};
    private static final String[] ENCRYPT_ANCHORS = {"prepender", "frame-prepender-compress"};
    private static final String DECRYPT_HANDLER = "smpauth_decrypt";
    private static final String ENCRYPT_HANDLER = "smpauth_encrypt";
    private static final long PENDING_TTL_MS = 60_000L;

    private final PaperSettings settings;
    private final ExternalAuthVerifier verifier;
    private final SecureRandom random = new SecureRandom();
    private final Map<Object, Pending> pending = new HashMap<>();
    private final Set<Object> resumed = new HashSet<>();
    private final ExecutorService executor;

    public ExternalAuthPacketListener(PaperSettings settings) {
        this.settings = settings;
        this.verifier = new ExternalAuthVerifier(settings);
        this.executor = Executors.newFixedThreadPool(4, r -> {
            Thread thread = new Thread(r, "smpauth-external-auth");
            thread.setDaemon(true);
            return thread;
        });
    }

    public void shutdown() {
        executor.shutdownNow();
        synchronized (pending) {
            pending.clear();
        }
        synchronized (resumed) {
            resumed.clear();
        }
    }

    @Override
    public void onPacketReceive(PacketReceiveEvent event) {
        if (!(event.getPacketType() instanceof PacketType.Login.Client)) {
            return;
        }
        User user = event.getUser();
        Object channel = user.getChannel();
        try {
            if (event.getPacketType() == PacketType.Login.Client.LOGIN_START) {
                boolean wasResumed;
                synchronized (resumed) {
                    wasResumed = resumed.remove(channel);
                }
                if (wasResumed) {
                    return;
                }
                handleLoginStart(event, user, channel);
            } else if (event.getPacketType() == PacketType.Login.Client.ENCRYPTION_RESPONSE) {
                handleEncryptionResponse(event, user, channel);
            } else if (event.getPacketType() == PacketType.Login.Client.OPTIONS_APPLIED) {
                handleOptionsApplied(event, user, channel);
            }
        } catch (Throwable t) {
            SMPAuthPlugin.LOGGER.warn("处理登录阶段外部认证失败，关闭连接：{}", t.toString());
            fail(user, channel, "internal error");
        }
    }

    private void handleLoginStart(PacketReceiveEvent event, User user, Object channel) {
        WrapperLoginClientLoginStart start = new WrapperLoginClientLoginStart(event);
        String username = start.getUsername();
        if (username == null || !VALID_USERNAME.matcher(username).matches()) {
            return;
        }
        Optional<UUID> claimed = start.getPlayerUUID();
        if (claimed.isEmpty()) {
            return;
        }
        if (PclLegacyOfflineUuid.matches(username, claimed.get())) {
            return; // PCL 旧版离线启动：原样放行，走 SMPAuth 基础认证
        }
        UUID offlineUuid = offlineUuid(username);
        if (offlineUuid.equals(claimed.get())) {
            if (settings.isMuaForceOffline(username)) {
                SMPAuthPlugin.LOGGER.info("登录阶段外部认证 {}：在强制离线名单中，按离线登录处理", username);
                return;
            }
            // MUA / Blessing Skin 账号默认按角色名生成 UUID，声明的 UUID 常等于离线 UUID。
            // 先查 Union 档案映射确认是否是 MUA 账号，再决定发不发外部认证握手。
            beginUnionProfileCheck(event, user, channel, start, username, offlineUuid);
            return;
        }
        beginExternalAuth(event, user, channel, start, username, offlineUuid);
    }

    /** 外部登录（声明 UUID 与离线 UUID 不同）：拦截 LoginStart，发送 26.4 密钥交换请求。 */
    private void beginExternalAuth(PacketReceiveEvent event, User user, Object channel,
                                   WrapperLoginClientLoginStart start, String username, UUID offlineUuid) {
        event.setCancelled(true);
        Pending login = preparePending(user, channel, start, username, offlineUuid);
        user.sendPacket(new WrapperLoginServerEncryptionRequest(
                login.handshake.salt(), login.handshake.serverId(),
                login.handshake.keyPair().getPublic().getEncoded(), true));
    }

    /**
     * 声明的 UUID 等于离线 UUID 时，异步向 Union 查询该名字的映射档案；只有 UUID 也对得上才
     * 当作 MUA 外部登录继续握手，否则重新注入 LoginStart 按离线登录放行。
     */
    private void beginUnionProfileCheck(PacketReceiveEvent event, User user, Object channel,
                                        WrapperLoginClientLoginStart start, String username, UUID offlineUuid) {
        event.setCancelled(true);
        Pending login = preparePending(user, channel, start, username, offlineUuid);
        try {
            executor.execute(() -> {
                boolean unionProfile;
                try {
                    unionProfile = verifier.isUnionProfile(username, login.claimedUuid);
                } catch (Throwable t) {
                    SMPAuthPlugin.LOGGER.warn("{} 的 MUA Union 档案检查失败：{}", username, t.toString());
                    unionProfile = false;
                }
                boolean matched = unionProfile;
                ChannelHelper.runInEventLoop(channel, () -> {
                    Pending current;
                    synchronized (pending) {
                        current = pending.get(channel);
                    }
                    if (current != login) {
                        return;
                    }
                    if (matched) {
                        SMPAuthPlugin.LOGGER.info("登录阶段外部认证 {}：UUID 与离线 UUID 相同，但命中 MUA Union 档案，继续外部认证握手", username);
                        user.sendPacket(new WrapperLoginServerEncryptionRequest(
                                login.handshake.salt(), login.handshake.serverId(),
                                login.handshake.keyPair().getPublic().getEncoded(), true));
                    } else {
                        synchronized (pending) {
                            pending.remove(channel, login);
                        }
                        SMPAuthPlugin.LOGGER.info("登录阶段外部认证 {}：UUID 与离线 UUID 相同且未命中 MUA Union 档案，按离线登录处理", username);
                        resumeLogin(user, channel, login);
                    }
                });
            });
        } catch (RejectedExecutionException e) {
            synchronized (pending) {
                pending.remove(channel, login);
            }
            resumeLogin(user, channel, login);
        }
    }

    private Pending preparePending(User user, Object channel, WrapperLoginClientLoginStart start,
                                   String username, UUID offlineUuid) {
        expireStalePending();
        synchronized (pending) {
            Pending old = pending.remove(channel);
            if (old != null) {
                SMPAuthPlugin.LOGGER.info("丢弃 {} 未完成的登录握手", old.username);
            }
        }
        ExternalAuthResults.remove(offlineUuid);

        SessionKeyExchange.ServerHandshake handshake = SessionKeyExchange.generate(random);
        Pending login = new Pending(channel, username, offlineUuid, start.getPlayerUUID().orElseThrow(),
                start.getClientVersion(), start.getSignatureData().orElse(null),
                handshake, ZstdNetCompat.isCompressed(channel), System.currentTimeMillis(),
                user.getAddress());
        synchronized (pending) {
            pending.put(channel, login);
        }
        return login;
    }

    private void handleEncryptionResponse(PacketReceiveEvent event, User user, Object channel) {
        Pending login;
        synchronized (pending) {
            login = pending.get(channel);
        }
        if (login == null) {
            return;
        }
        event.setCancelled(true);
        WrapperLoginClientEncryptionResponse response = new WrapperLoginClientEncryptionResponse(event);
        byte[] clientKey = response.getClientKeyBytes().clone();
        byte[] signature = response.getSignature().clone();

        SessionKeyExchange.Agreement agreement;
        int protocolVersion;
        SessionKeyExchange.DerivedKeys keys;
        try {
            agreement = SessionKeyExchange.agree(login.handshake, clientKey, login.username);
            int reported = user.getClientVersion().getProtocolVersion();
            int serverVersion = event.getServerVersion().getProtocolVersion();
            protocolVersion = findProtocolVersion(agreement, signature, reported, serverVersion);
            if (protocolVersion < 0) {
                SMPAuthPlugin.LOGGER.warn("{} 的 26.4 登录密钥签名不匹配", login.username);
                fail(user, channel, "signature mismatch");
                return;
            }
            keys = agreement.deriveKeys(protocolVersion);
        } catch (GeneralSecurityException e) {
            SMPAuthPlugin.LOGGER.warn("{} 的 26.4 登录密钥交换失败：{}", login.username, e.toString());
            fail(user, channel, "key exchange failed");
            return;
        }
        login.keys = keys;

        try {
            executor.execute(() -> {
                ExternalAuthResult result;
                try {
                    result = verifier.verify(login.username, keys.authDigest());
                } catch (Throwable t) {
                    result = ExternalAuthResult.failed(login.username);
                }
                finishVerification(user, channel, login, result);
            });
        } catch (RejectedExecutionException e) {
            finishVerification(user, channel, login, ExternalAuthResult.failed(login.username));
        }
    }

    private void finishVerification(User user, Object channel, Pending login, ExternalAuthResult result) {
        ExternalAuthResults.put(login.offlineUuid, channel, login.remoteAddress, result);
        String outcome = result.verified()
                ? result.provider().label() + (result.whitelisted() ? "（白名单皮肤站）" : "")
                : "失败，回退 SMPAuth 基础认证";
        SMPAuthPlugin.LOGGER.info("登录阶段外部认证 {}：{}", login.username, outcome);

        ChannelHelper.runInEventLoop(channel, () -> {
            Pending current;
            synchronized (pending) {
                current = pending.get(channel);
            }
            if (current != login) {
                return;
            }
            if (login.compressed) {
                synchronized (pending) {
                    pending.remove(channel, login);
                }
                resumeLogin(user, channel, login);
            } else {
                login.optionsSent = true;
                user.sendPacket(new WrapperLoginServerApplyOptions(WrapperLoginServerApplyOptions.FLAG_ENCRYPTION));
            }
        });
    }

    private void handleOptionsApplied(PacketReceiveEvent event, User user, Object channel) {
        Pending login;
        synchronized (pending) {
            login = pending.get(channel);
        }
        if (login == null || !login.optionsSent) {
            return;
        }
        event.setCancelled(true);
        if (!enableEncryption(channel, login.keys)) {
            fail(user, channel, "could not enable encryption");
            return;
        }
        synchronized (pending) {
            pending.remove(channel, login);
        }
        resumeLogin(user, channel, login);
    }

    private void resumeLogin(User user, Object channel, Pending login) {
        ChannelHelper.runInEventLoop(channel, () -> {
            try {
                Object pipeline = ChannelHelper.getPipeline(channel);
                if (!(pipeline instanceof ChannelPipeline) || ((ChannelPipeline) pipeline).get(PacketEvents.DECODER_NAME) == null) {
                    fail(user, channel, "missing PacketEvents decoder");
                    return;
                }
                synchronized (resumed) {
                    resumed.add(channel);
                }
                WrapperLoginClientLoginStart restart = new WrapperLoginClientLoginStart(
                        login.clientVersion, login.username, login.signatureData, login.claimedUuid);
                restart.prepareForSend(channel, false);
                ChannelHelper.fireChannelReadInContext(channel, PacketEvents.DECODER_NAME, restart.getBuffer());
            } catch (Throwable t) {
                synchronized (resumed) {
                    resumed.remove(channel);
                }
                SMPAuthPlugin.LOGGER.warn("{} 重新注入登录包失败：{}", login.username, t.toString());
                fail(user, channel, "could not resume login");
            }
        });
    }

    private boolean enableEncryption(Object channel, SessionKeyExchange.DerivedKeys keys) {
        try {
            Cipher decryptCipher = Cipher.getInstance("AES/CFB8/NoPadding");
            decryptCipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(keys.clientToServerKey(), "AES"),
                    new IvParameterSpec(keys.clientToServerIv()));
            Cipher encryptCipher = Cipher.getInstance("AES/CFB8/NoPadding");
            encryptCipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(keys.serverToClientKey(), "AES"),
                    new IvParameterSpec(keys.serverToClientIv()));
            Object pipelineObject = ChannelHelper.getPipeline(channel);
            if (!(pipelineObject instanceof ChannelPipeline)) {
                return false;
            }
            ChannelPipeline pipeline = (ChannelPipeline) pipelineObject;
            String decryptAnchor = findHandler(pipeline, DECRYPT_ANCHORS);
            String encryptAnchor = findHandler(pipeline, ENCRYPT_ANCHORS);
            if (decryptAnchor == null || encryptAnchor == null) {
                SMPAuthPlugin.LOGGER.warn("无法安装登录加密处理器，管线：{}",
                        ChannelHelper.pipelineHandlerNamesAsString(channel));
                return false;
            }
            pipeline.addBefore(decryptAnchor, DECRYPT_HANDLER, new AesCfb8Decoder(decryptCipher));
            pipeline.addBefore(encryptAnchor, ENCRYPT_HANDLER, new AesCfb8Encoder(encryptCipher));
            return true;
        } catch (GeneralSecurityException | RuntimeException e) {
            SMPAuthPlugin.LOGGER.warn("安装登录加密处理器失败：{}", e.toString());
            return false;
        }
    }

    private static String findHandler(ChannelPipeline pipeline, String[] anchors) {
        for (String name : anchors) {
            if (pipeline.get(name) != null) {
                return name;
            }
        }
        return null;
    }

    private static int findProtocolVersion(SessionKeyExchange.Agreement agreement, byte[] signature,
                                           int reported, int serverVersion) throws GeneralSecurityException {
        if (reported >= 0 && agreement.verifySignature(signature, reported)) {
            return reported;
        }
        if (serverVersion >= 0 && serverVersion != reported && agreement.verifySignature(signature, serverVersion)) {
            return serverVersion;
        }
        // 个别代理/跨版本场景下客户端的 protocolVersion 与 PacketEvents 的枚举有偏差，按邻近版本探测。
        for (int distance = 1; distance <= 64; distance++) {
            if (reported >= 0) {
                int newer = reported + distance;
                if (agreement.verifySignature(signature, newer)) {
                    return newer;
                }
                int older = reported - distance;
                if (older >= 0 && agreement.verifySignature(signature, older)) {
                    return older;
                }
            }
        }
        return -1;
    }

    private void fail(User user, Object channel, String reason) {
        Pending removed;
        synchronized (pending) {
            removed = pending.remove(channel);
        }
        synchronized (resumed) {
            resumed.remove(channel);
        }
        if (removed != null) {
            SMPAuthPlugin.LOGGER.info("关闭 {} 的连接：{}", removed.username, reason);
        }
        ChannelHelper.runInEventLoop(channel, user::closeConnection);
    }

    private void expireStalePending() {
        long now = System.currentTimeMillis();
        synchronized (pending) {
            pending.entrySet().removeIf(e -> now - e.getValue().startedAtMs > PENDING_TTL_MS);
        }
    }

    private static UUID offlineUuid(String username) {
        return UUID.nameUUIDFromBytes(("OfflinePlayer:" + username).getBytes(StandardCharsets.UTF_8));
    }

    private static final class Pending {
        final Object channel;
        final String username;
        final UUID offlineUuid;
        final UUID claimedUuid;
        final ClientVersion clientVersion;
        final SignatureData signatureData;
        final SessionKeyExchange.ServerHandshake handshake;
        final boolean compressed;
        final long startedAtMs;
        final java.net.InetSocketAddress remoteAddress;
        SessionKeyExchange.DerivedKeys keys;
        boolean optionsSent;

        Pending(Object channel, String username, UUID offlineUuid, UUID claimedUuid,
                ClientVersion clientVersion, SignatureData signatureData,
                SessionKeyExchange.ServerHandshake handshake, boolean compressed, long startedAtMs,
                java.net.InetSocketAddress remoteAddress) {
            this.channel = channel;
            this.username = username;
            this.offlineUuid = offlineUuid;
            this.claimedUuid = claimedUuid;
            this.clientVersion = clientVersion;
            this.signatureData = signatureData;
            this.handshake = handshake;
            this.compressed = compressed;
            this.startedAtMs = startedAtMs;
            this.remoteAddress = remoteAddress;
        }
    }
}
