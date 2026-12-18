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
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 认证数据文件（config/smpauth/data.json）的读写与邀请码树的业务规则。
 * 所有方法都在服务端线程调用；为防误用仍然加上 synchronized。
 */
public final class AuthStore {

    public static final int MAX_DEPTH = 32;
    public static final int MAX_COUNT = 1000;

    /** 数据格式版本 2：`remaining` 按整棵子树（所有子孙码）计算，不再只算直接子码。 */
    public static final int CURRENT_DATA_VERSION = 2;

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
            data = emptyData();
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
            if (loaded.version < CURRENT_DATA_VERSION) {
                migrate(loaded);
            }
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
            data = emptyData();
            save();
        }
    }

    private static Data emptyData() {
        Data fresh = new Data();
        fresh.version = CURRENT_DATA_VERSION;
        return fresh;
    }

    /**
     * 旧数据迁移。
     *
     * <p>版本 1 只在创建直接子码时扣减父码的 {@code remaining}；版本 2 起创建任意层级的子码都会扣整条
     * 祖先链。迁移时按现有邀请码树重算每张码的剩余名额 = {@code maxCount} − 现存（未撤销）的全部子孙码数。</p>
     */
    private void migrate(Data target) {
        Map<String, List<String>> childrenByParent = new LinkedHashMap<>();
        for (InviteCode invite : target.invites.values()) {
            if (invite.parent != null && !invite.revoked) {
                childrenByParent.computeIfAbsent(invite.parent, key -> new ArrayList<>()).add(invite.code);
            }
            if (invite.maxCount < 0) {
                invite.maxCount = 0;
            }
        }
        for (InviteCode invite : target.invites.values()) {
            int used = countDescendants(invite.code, childrenByParent);
            invite.remaining = Math.max(0, invite.maxCount - used);
        }
        target.version = CURRENT_DATA_VERSION;
        SMPAuth.LOGGER.info("SMPAuth 数据已升级到版本 {}：{} 张邀请码的剩余名额已按整棵子树重算",
                CURRENT_DATA_VERSION, target.invites.size());
        save();
    }

    private static int countDescendants(String code, Map<String, List<String>> childrenByParent) {
        int count = 0;
        Set<String> visited = new HashSet<>();
        visited.add(code);
        ArrayDeque<String> queue = new ArrayDeque<>();
        queue.add(code);
        while (!queue.isEmpty()) {
            String current = queue.poll();
            for (String child : childrenByParent.getOrDefault(current, List.of())) {
                if (visited.add(child)) {
                    count++;
                    queue.add(child);
                }
            }
        }
        return count;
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
     * <p>创建成功时，绑定码以及这条邀请关系上的每一张上级码（直到根码）都各消耗 1 个名额；
     * 因此任何一张上级码名额用完都会阻止创建。</p>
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

        // 先检查整条祖先链，全部通过后再一次性扣减，避免创建失败时把部分上级名额扣掉。
        List<InviteCode> chain = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (InviteCode current = parent; current != null; ) {
            if (!seen.add(current.code)) {
                throw new AuthException("邀请码链路存在循环，无法继续邀请");
            }
            chain.add(current);
            if (current.parent == null) {
                break;
            }
            InviteCode ancestor = data.invites.get(current.parent);
            if (ancestor == null) {
                throw new AuthException("上级邀请码记录缺失，无法继续邀请");
            }
            if (ancestor.revoked) {
                throw new AuthException("上级邀请码 " + AuthCrypto.formatCode(ancestor.code) + " 已被撤销，无法继续邀请");
            }
            if (ancestor.remaining <= 0) {
                throw new AuthException("上级邀请码 " + AuthCrypto.formatCode(ancestor.code) + " 的名额已用完，无法继续邀请");
            }
            current = ancestor;
        }
        for (InviteCode current : chain) {
            current.remaining--;
        }

        InviteCode child = newCode(owner.inviteCode, owner.uuid, maxDepth, maxCount, false, System.currentTimeMillis());
        data.invites.put(child.code, child);
        save();
        return child;
    }

    /** 撤销自己创建、尚未被兑换的子码，并把名额还给整条上级链（父码直到根码）。 */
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
        Set<String> seen = new HashSet<>();
        seen.add(invite.code);
        InviteCode ancestor = invite.parent == null ? null : data.invites.get(invite.parent);
        while (ancestor != null && seen.add(ancestor.code)) {
            if (ancestor.remaining < ancestor.maxCount) {
                ancestor.remaining++;
            }
            ancestor = ancestor.parent == null ? null : data.invites.get(ancestor.parent);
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
     * 深度/数量上限不受影响；祖先码的名额也不会因提额而变化。玩家没有绑定邀请码（例如经 /auth 放行）时，
     * 创建一张管理员授予的根码并直接绑定给该玩家。</p>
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
