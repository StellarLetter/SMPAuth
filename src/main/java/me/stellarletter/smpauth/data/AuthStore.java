package me.stellarletter.smpauth.data;

import me.stellarletter.smpauth.SMPAuth;
import me.stellarletter.smpauth.crypto.AuthCrypto;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 认证数据文件（config/smpauth/data.json）的读写与邀请码树的业务规则。
 * 所有方法都在服务端线程调用；为防误用仍然加上 synchronized。
 */
public final class AuthStore {

    public static final int MAX_DEPTH = 32;
    public static final int MAX_COUNT = 1000;

    public static final class Data {
        public int version = 1;
        public Map<String, PlayerRecord> players = new LinkedHashMap<>();
        public Map<String, InviteCode> invites = new LinkedHashMap<>();
    }

    private final Path file;
    private final Gson gson = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private Data data = new Data();

    public AuthStore(Path file) {
        this.file = file;
        load();
    }

    public synchronized void load() {
        if (!Files.exists(file)) {
            data = new Data();
            return;
        }
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            Data loaded = gson.fromJson(reader, Data.class);
            if (loaded == null) {
                throw new IOException("数据文件为空");
            }
            if (loaded.players == null) {
                loaded.players = new LinkedHashMap<>();
            }
            if (loaded.invites == null) {
                loaded.invites = new LinkedHashMap<>();
            }
            data = loaded;
        } catch (Exception e) {
            // 损坏的数据文件绝不能当作“全新服务器”静默覆盖前先留档，再以空库启动：
            // 空库意味着所有人都需要邀请码/管理员放行，不会因此放行未授权玩家。
            Path backup = file.resolveSibling(file.getFileName() + ".corrupt-" + System.currentTimeMillis());
            try {
                if (Files.exists(file)) {
                    Files.move(file, backup, StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (IOException moveError) {
                SMPAuth.LOGGER.error("无法备份损坏的认证数据文件 {}", file, moveError);
            }
            SMPAuth.LOGGER.error("认证数据文件 {} 读取失败，已留档为 {} 并以空数据启动：{}",
                    file, backup, e.toString());
            data = new Data();
            save();
        }
    }

    public synchronized void save() {
        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            try (Writer writer = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                gson.toJson(data, writer);
            }
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
            try {
                Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
            } catch (UnsupportedOperationException | IOException ignored) {
                // Windows 等无 POSIX 权限的环境：跳过
            }
        } catch (IOException e) {
            SMPAuth.LOGGER.error("保存认证数据文件 {} 失败", file, e);
        }
    }

    public synchronized int playerCount() {
        return data.players.size();
    }

    public synchronized int inviteCount() {
        return data.invites.size();
    }

    public synchronized PlayerRecord player(UUID uuid) {
        return data.players.get(uuid.toString());
    }

    public synchronized PlayerRecord playerOrCreate(UUID uuid, String name) {
        PlayerRecord record = data.players.get(uuid.toString());
        if (record == null) {
            record = new PlayerRecord();
            record.uuid = uuid.toString();
            record.name = name;
            record.firstSeen = System.currentTimeMillis();
            data.players.put(record.uuid, record);
        } else if (record.name == null && name != null) {
            record.name = name;
        }
        return record;
    }

    public synchronized InviteCode invite(String rawCode) {
        String code = AuthCrypto.normalizeCode(rawCode);
        return code == null ? null : data.invites.get(code);
    }

    public synchronized InviteCode createRoot(int maxDepth, int maxCount) {
        checkLimits(maxDepth, maxCount);
        long now = System.currentTimeMillis();
        InviteCode code = newCode(null, null, maxDepth, maxCount, true, now);
        data.invites.put(code.code, code);
        save();
        return code;
    }

    /**
     * 兑换者用自己的额度创建一张子码。
     *
     * @throws AuthException 玩家没有邀请码、额度/深度已用完、参数越界等
     */
    public synchronized InviteCode createChild(UUID ownerUuid, int maxDepth, int maxCount) {
        PlayerRecord owner = data.players.get(ownerUuid.toString());
        if (owner == null || owner.inviteCode == null) {
            throw new AuthException("你没有可用于邀请的邀请码（管理员放行或管理员创建的根码不会授予邀请额度）");
        }
        InviteCode parent = data.invites.get(owner.inviteCode);
        if (parent == null) {
            throw new AuthException("你所绑定的邀请码已不存在，无法继续邀请");
        }
        if (parent.revoked) {
            throw new AuthException("你所绑定的邀请码已被撤销，无法继续邀请");
        }
        if (parent.maxDepth <= 0 || parent.maxCount <= 0) {
            throw new AuthException("你所绑定的邀请码设置为不允许继续邀请");
        }
        if (parent.remaining <= 0) {
            throw new AuthException("你的邀请名额已用完");
        }
        if (maxDepth < 0 || maxDepth > parent.maxDepth - 1) {
            throw new AuthException("最大深度必须在 0~" + (parent.maxDepth - 1) + " 之间");
        }
        if (maxCount < 0 || maxCount > parent.maxCount) {
            throw new AuthException("最大数量必须在 0~" + parent.maxCount + " 之间");
        }
        InviteCode child = newCode(owner.inviteCode, owner.uuid, maxDepth, maxCount, false, System.currentTimeMillis());
        parent.remaining--;
        data.invites.put(child.code, child);
        save();
        return child;
    }

    /** 撤销自己创建、尚未被兑换的子码，并把名额还给父码。 */
    public synchronized boolean revoke(UUID ownerUuid, String rawCode) {
        String code = AuthCrypto.normalizeCode(rawCode);
        InviteCode invite = code == null ? null : data.invites.get(code);
        if (invite == null) {
            throw new AuthException("邀请码不存在");
        }
        if (invite.creator == null || !invite.creator.equals(ownerUuid.toString())) {
            throw new AuthException("只能撤销自己创建的邀请码");
        }
        if (invite.revoked) {
            throw new AuthException("该邀请码已经撤销");
        }
        if (invite.owner != null) {
            throw new AuthException("该邀请码已被兑换，不能撤销");
        }
        invite.revoked = true;
        InviteCode parent = invite.parent == null ? null : data.invites.get(invite.parent);
        if (parent != null && parent.remaining < parent.maxCount) {
            parent.remaining++;
        }
        save();
        return true;
    }

    /**
     * 兑换邀请码：首次成功即把码与该 UUID 永久绑定。
     *
     * <p>若该码已绑定到同一个 UUID 且玩家尚无任何凭据（例如上次下发客户端密钥失败），
     * 允许再次输入同一张码恢复流程。</p>
     */
    public synchronized InviteCode redeem(UUID uuid, String name, String rawCode) {
        String code = AuthCrypto.normalizeCode(rawCode);
        if (code == null) {
            throw new AuthException("邀请码格式不正确（应为 12 位字母数字，可带连字符）");
        }
        InviteCode invite = data.invites.get(code);
        if (invite == null) {
            throw new AuthException("邀请码不存在");
        }
        if (invite.revoked) {
            throw new AuthException("邀请码已撤销");
        }
        PlayerRecord record = data.players.get(uuid.toString());
        if (invite.owner != null) {
            if (!invite.owner.equals(uuid.toString())) {
                throw new AuthException("邀请码已被其他玩家使用");
            }
            if (record != null && record.inviteCode != null && record.inviteCode.equals(code) && !record.hasCredential()) {
                return invite;
            }
            throw new AuthException("该邀请码已绑定到你的账号");
        }
        if (record != null && record.hasCredential()) {
            throw new AuthException("你的账号已绑定，无需再使用邀请码");
        }
        if (record != null && record.inviteCode != null) {
            throw new AuthException("你的账号已绑定邀请码");
        }
        if (record == null) {
            record = playerOrCreate(uuid, name);
        }
        invite.owner = uuid.toString();
        invite.ownerName = name;
        invite.redeemedAt = System.currentTimeMillis();
        record.inviteCode = code;
        save();
        return invite;
    }

    public synchronized void setPassword(UUID uuid, String plaintext) {
        PlayerRecord record = data.players.get(uuid.toString());
        if (record == null) {
            throw new AuthException("玩家档案不存在");
        }
        record.password = AuthCrypto.hashPassword(plaintext);
        save();
    }

    public synchronized boolean verifyPassword(UUID uuid, String plaintext) {
        PlayerRecord record = data.players.get(uuid.toString());
        return record != null && AuthCrypto.verifyPassword(plaintext, record.password);
    }

    public synchronized List<InviteCode> invitesCreatedBy(UUID uuid) {
        List<InviteCode> list = new ArrayList<>();
        for (InviteCode invite : data.invites.values()) {
            if (invite.creator != null && invite.creator.equals(uuid.toString())) {
                list.add(invite);
            }
        }
        list.sort(Comparator.comparingLong(invite -> invite.createdAt));
        return list;
    }

    /** 按玩家名（忽略大小写）查找所有档案；同一个名字可能同时存在正版/离线两个 UUID 的旧档案。 */
    public synchronized List<PlayerRecord> playersByName(String name) {
        List<PlayerRecord> matches = new ArrayList<>();
        if (name == null) {
            return matches;
        }
        for (PlayerRecord record : data.players.values()) {
            if (record.name != null && record.name.equalsIgnoreCase(name)) {
                matches.add(record);
            }
        }
        return matches;
    }

    /**
     * 管理员提升玩家的邀请能力。
     *
     * <p>玩家已绑定邀请码：只允许把该码的 {@code maxDepth}/{@code maxCount} 调到不小于当前值；
     * 数量上限增加多少，{@code remaining} 就同步增加多少（已用掉的名额保持不变）。已有子码各自的
     * 深度/数量上限不受影响。玩家没有绑定邀请码（例如经 /auth 放行）时，创建一张管理员授予的根码并直接绑定给该玩家。</p>
     */
    public synchronized InviteCode adjustQuota(UUID playerUuid, int newMaxDepth, int newMaxCount) {
        checkLimits(newMaxDepth, newMaxCount);
        PlayerRecord record = data.players.get(playerUuid.toString());
        if (record == null) {
            throw new AuthException("玩家档案不存在");
        }
        if (record.inviteCode == null) {
            long now = System.currentTimeMillis();
            InviteCode granted = newCode(null, null, newMaxDepth, newMaxCount, true, now);
            granted.owner = record.uuid;
            granted.ownerName = record.name;
            granted.redeemedAt = now;
            data.invites.put(granted.code, granted);
            record.inviteCode = granted.code;
            save();
            return granted;
        }
        InviteCode invite = data.invites.get(record.inviteCode);
        if (invite == null) {
            throw new AuthException("绑定的邀请码记录缺失");
        }
        if (invite.revoked) {
            throw new AuthException("绑定的邀请码已被撤销，无法调整额度");
        }
        if (newMaxDepth < invite.maxDepth || newMaxCount < invite.maxCount) {
            throw new AuthException("只能提升，不能降低：当前深度 " + invite.maxDepth + "、数量 " + invite.maxCount);
        }
        if (newMaxDepth == invite.maxDepth && newMaxCount == invite.maxCount) {
            throw new AuthException("新的深度和数量与当前相同");
        }
        int countIncrease = newMaxCount - invite.maxCount;
        invite.maxDepth = newMaxDepth;
        invite.maxCount = newMaxCount;
        invite.remaining = Math.min(newMaxCount, invite.remaining + countIncrease);
        save();
        return invite;
    }

    private InviteCode newCode(String parent, String creator, int maxDepth, int maxCount, boolean root, long now) {
        InviteCode code = new InviteCode();
        code.code = uniqueCode();
        code.parent = parent;
        code.creator = creator;
        code.maxDepth = maxDepth;
        code.maxCount = maxCount;
        code.remaining = maxCount;
        code.root = root;
        code.createdAt = now;
        return code;
    }

    private String uniqueCode() {
        for (int attempt = 0; attempt < 1000; attempt++) {
            String candidate = AuthCrypto.newInviteCode();
            if (!data.invites.containsKey(candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException("无法生成唯一的邀请码");
    }

    private static void checkLimits(int maxDepth, int maxCount) {
        if (maxDepth < 0 || maxDepth > MAX_DEPTH) {
            throw new AuthException("最大深度必须在 0~" + MAX_DEPTH + " 之间");
        }
        if (maxCount < 0 || maxCount > MAX_COUNT) {
            throw new AuthException("最大数量必须在 0~" + MAX_COUNT + " 之间");
        }
    }

    /** 供测试使用：直接查看/修改数据（正式代码不要依赖）。 */
    synchronized Data rawData() {
        return data;
    }

    public static String describe(InviteCode invite) {
        String status;
        if (invite.revoked) {
            status = "已撤销";
        } else if (invite.owner == null) {
            status = "未使用（额度剩余 " + invite.remaining + "）";
        } else {
            status = "已被 " + invite.ownerName + " 绑定（额度剩余 " + invite.remaining + "）";
        }
        return AuthCrypto.formatCode(invite.code) + "  深度 " + invite.maxDepth + " / 数量 " + invite.maxCount
                + "  " + status;
    }
}
