package me.stellarletter.smpauth.data;

import me.stellarletter.smpauth.crypto.AuthCrypto;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 认证数据文件（config/smpauth/data.json）的读写与邀请码树的业务规则。
 * 所有方法都在服务端线程调用；为防误用仍然加上 synchronized。
 *
 * <p>邀请码分两类：</p>
 * <ul>
 *   <li>普通码（12 位 = 前缀 8 位 + 随机 4 位）：被兑换后永久绑定一个 UUID。</li>
 *   <li>可复用码：同一前缀可兑换多次。第 N 次兑换生成子码 {@code 前缀#N}（N 从 1 开始递增，
 *       永不重复使用），兑换者绑定的是序号子码，权限范围、深度/数量额度继承自可复用父码；
 *       {@code maxUses} 为 null 表示不限次数，撤销可复用码即阻止后续所有序号。</li>
 * </ul>
 */
public final class AuthStore {

    private static final Logger LOGGER = LoggerFactory.getLogger("SMPAuth");

    public static final int MAX_DEPTH = 32;
    public static final int MAX_COUNT = 1000;
    /** 可复用邀请码最大的可兑换次数上限（0 表示不限）。 */
    public static final int MAX_USES = 100_000;

    /** 数据格式版本 4：新增外部认证身份绑定（外部账号 UUID → 本地离线 UUID）。 */
    public static final int CURRENT_DATA_VERSION = 4;

    private static final Pattern GROUP_ID = Pattern.compile("(?:[a-z0-9_.-]+:)?[a-z0-9/._-]+");

    public static final class Data {
        public int version = 1;
        public Map<String, PlayerRecord> players = new LinkedHashMap<>();
        public Map<String, InviteCode> invites = new LinkedHashMap<>();
        /** 管理员授予的“全部世界组”权限（仅当玩家的码本身有限制范围时才有意义）。 */
        public Set<String> unrestrictedPlayers = new LinkedHashSet<>();
        /** 外部认证身份绑定：provider:externalUuid → 本地档案。 */
        public Map<String, ExternalBinding> externalBindings = new LinkedHashMap<>();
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
            if (loaded.unrestrictedPlayers == null) {
                loaded.unrestrictedPlayers = new LinkedHashSet<>();
            }
            if (loaded.externalBindings == null) {
                loaded.externalBindings = new LinkedHashMap<>();
            }
            data = loaded;
            if (loaded.version < 2) {
                migrateSubtreeAccounting(loaded);
            }
            if (loaded.version < CURRENT_DATA_VERSION) {
                loaded.version = CURRENT_DATA_VERSION;
                save();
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
                LOGGER.error("无法备份损坏的认证数据文件 {}", file, moveError);
            }
            LOGGER.error("认证数据文件 {} 读取失败，已留档为 {} 并以空数据启动：{}",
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
     * 旧数据（版本 1）迁移。
     *
     * <p>版本 1 只在创建直接子码时扣减父码的 {@code remaining}；版本 2 起创建任意层级的子码都会扣整条
     * 祖先链。迁移时按现有邀请码树重算每张码的剩余名额 = {@code maxCount} − 现存（未撤销）的全部子孙码数。</p>
     */
    private void migrateSubtreeAccounting(Data target) {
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
        LOGGER.info("SMPAuth 数据已升级：{} 张邀请码的剩余名额已按整棵子树重算", target.invites.size());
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
            LOGGER.error("保存认证数据文件 {} 失败", file, e);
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

    // ------------------------------------------------------------------
    // 外部认证身份绑定
    // ------------------------------------------------------------------

    private static String bindingKey(String provider, String externalUuid) {
        return provider.trim().toUpperCase(Locale.ROOT) + ":" + externalUuid.trim().toLowerCase(Locale.ROOT);
    }

    /** 按外部账号查找绑定；未绑定返回 null。 */
    public synchronized ExternalBinding externalBinding(String provider, String externalUuid) {
        if (provider == null || provider.isBlank() || externalUuid == null || externalUuid.isBlank()) {
            return null;
        }
        return data.externalBindings.get(bindingKey(provider, externalUuid));
    }

    public synchronized boolean hasExternalBinding(UUID localUuid) {
        return !externalBindings(localUuid).isEmpty();
    }

    public synchronized List<ExternalBinding> externalBindings(UUID localUuid) {
        List<ExternalBinding> result = new ArrayList<>();
        if (localUuid == null) {
            return result;
        }
        String uuid = localUuid.toString();
        for (ExternalBinding binding : data.externalBindings.values()) {
            if (binding != null && uuid.equalsIgnoreCase(binding.localUuid)) {
                result.add(binding);
            }
        }
        return result;
    }

    /**
     * 把外部账号绑定到本地档案。一个外部账号只能绑定一个本地档案；同一本地档案可绑定多个外部账号。
     * 重复绑定同一对（{@code provider, externalUuid}）是幂等的。
     */
    public synchronized ExternalBinding bindExternal(UUID localUuid, String provider, String externalUuid) {
        if (localUuid == null || provider == null || provider.isBlank() || externalUuid == null || externalUuid.isBlank()) {
            throw new AuthException("外部账号信息不完整");
        }
        String normalizedProvider = provider.trim().toUpperCase(Locale.ROOT);
        String normalizedExternal = externalUuid.trim().toLowerCase(Locale.ROOT);
        try {
            UUID.fromString(normalizedExternal);
        } catch (IllegalArgumentException e) {
            throw new AuthException("外部账号 UUID 格式不正确");
        }
        if (data.players.get(localUuid.toString()) == null) {
            throw new AuthException("玩家档案不存在");
        }
        String key = bindingKey(normalizedProvider, normalizedExternal);
        ExternalBinding existing = data.externalBindings.get(key);
        if (existing != null) {
            if (localUuid.toString().equalsIgnoreCase(existing.localUuid)) {
                return existing;
            }
            throw new AuthException("该外部账号已绑定到其他玩家档案");
        }
        ExternalBinding binding = new ExternalBinding();
        binding.provider = normalizedProvider;
        binding.externalUuid = normalizedExternal;
        binding.localUuid = localUuid.toString();
        binding.boundAt = System.currentTimeMillis();
        data.externalBindings.put(key, binding);
        save();
        return binding;
    }

    // ------------------------------------------------------------------
    // 邀请码查找与规范化
    // ------------------------------------------------------------------

    /** 归一化普通码（12 位字母数字）或序号码（前缀 8 位 + '#' + 序号）；非法返回 null。 */
    public static String normalize(String rawCode) {
        if (rawCode == null) {
            return null;
        }
        String cleaned = rawCode.trim().toUpperCase(Locale.ROOT).replace("-", "").replace(" ", "");
        int hash = cleaned.indexOf('#');
        if (hash >= 0) {
            String prefix = cleaned.substring(0, hash);
            String number = cleaned.substring(hash + 1);
            if (number.length() > 0 && number.length() <= 9 && number.matches("[1-9][0-9]*")
                    && prefix.length() == 12 && AuthCrypto.normalizeCode(prefix) != null) {
                return prefix + "#" + number;
            }
            return null;
        }
        return AuthCrypto.normalizeCode(cleaned);
    }

    /** 按原始输入查找邀请码（普通码或序号子码）；输入可复用码本体时返回可复用码本身。 */
    public synchronized InviteCode invite(String rawCode) {
        String code = normalize(rawCode);
        if (code == null) {
            return null;
        }
        InviteCode direct = data.invites.get(code);
        if (direct != null) {
            return direct;
        }
        // 序号码既可能已存在（前缀#N），也可能只是引用了可复用码的前缀
        int hash = code.indexOf('#');
        if (hash > 0) {
            return data.invites.get(code.substring(0, hash));
        }
        return null;
    }

    /** 仅查找普通（12 位）邀请码或可复用码本体；序号码返回 null。 */
    public synchronized InviteCode plainInvite(String rawCode) {
        String code = AuthCrypto.normalizeCode(rawCode);
        return code == null ? null : data.invites.get(code);
    }

    /** 查找“管理对象”邀请码：普通码/可复用码本体；也接受序号子码（返回其可复用父码）。 */
    public synchronized InviteCode inviteOrBase(String rawCode) {
        InviteCode invite = invite(rawCode);
        if (invite == null) {
            return null;
        }
        if (invite.base != null) {
            InviteCode base = data.invites.get(invite.base);
            if (base != null) {
                return base;
            }
        }
        return invite;
    }

    /** 展示用：普通码为 XXXX-XXXX-XXXX，序号为 XXXX-XXXX-XXXX#N。 */
    public static String format(String canonical) {
        if (canonical == null) {
            return null;
        }
        int hash = canonical.indexOf('#');
        if (hash < 0) {
            return AuthCrypto.formatCode(canonical);
        }
        return AuthCrypto.formatCode(canonical.substring(0, hash)) + canonical.substring(hash);
    }

    /** 解析并规范化世界组列表：null/空 = 全部（返回空列表）；未带命名空间的 ID 补 minecraft:。 */
    public static List<String> normalizeGroups(List<String> groups) {
        if (groups == null) {
            return List.of();
        }
        Set<String> out = new LinkedHashSet<>();
        for (String raw : groups) {
            if (raw == null) {
                continue;
            }
            String id = raw.trim().toLowerCase(Locale.ROOT);
            if (id.isEmpty() || "all".equals(id) || "*".equals(id)) {
                continue;
            }
            if (id.indexOf(':') < 0) {
                id = "minecraft:" + id;
            }
            if (!GROUP_ID.matcher(id).matches()) {
                throw new AuthException("世界组 ID 不合法：" + raw + "（形如 manhunt:game，不带命名空间时为 minecraft:）");
            }
            out.add(id);
        }
        return List.copyOf(out);
    }

    /**
     * 这张码实际生效的权限范围。null = 全部世界组。
     * 序号子码继承可复用父码的范围；管理员授予了“全部”的玩家始终不受限。
     */
    public synchronized List<String> effectiveGroups(InviteCode invite) {
        if (invite == null) {
            return null;
        }
        if (invite.owner != null && data.unrestrictedPlayers.contains(invite.owner)) {
            return null;
        }
        InviteCode source = invite;
        if (invite.base != null) {
            InviteCode parent = data.invites.get(invite.base);
            if (parent != null) {
                source = parent;
            }
        }
        if (source.allowedGroups == null || source.allowedGroups.isEmpty()) {
            return null;
        }
        return source.allowedGroups;
    }

    // ------------------------------------------------------------------
    // 创建
    // ------------------------------------------------------------------

    public synchronized InviteCode createRoot(int maxDepth, int maxCount) {
        return createRoot(maxDepth, maxCount, List.of());
    }

    /** 创建根邀请码（仅控制台/RCON 调用；权限范围为空 = 全部世界组）。 */
    public synchronized InviteCode createRoot(int maxDepth, int maxCount, List<String> allowedGroups) {
        checkLimits(maxDepth, maxCount);
        List<String> groups = normalizeGroups(allowedGroups);
        long now = System.currentTimeMillis();
        InviteCode code = newCode(null, null, maxDepth, maxCount, true, now);
        code.allowedGroups = groups.isEmpty() ? null : groups;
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
     * @param requestedGroups 要限制的世界组；null/空 = 不额外限制（沿用父码范围）。只有父码无限制时才能指定。
     * @throws AuthException 玩家没有邀请码、额度/深度已用完、参数越界、超出父码权限范围等
     */
    public synchronized InviteCode createChild(UUID ownerUuid, int maxDepth, int maxCount, List<String> requestedGroups) {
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
        List<String> parentGroups = effectiveGroups(parent);
        List<String> groups = resolveChildGroups(parentGroups, requestedGroups);

        // 先检查整条祖先链，全部通过后再一次性扣减，避免创建失败时把部分上级名额扣掉。
        List<InviteCode> chain = checkChain(parent);
        for (InviteCode current : chain) {
            current.remaining--;
        }

        InviteCode child = newCode(owner.inviteCode, owner.uuid, maxDepth, maxCount, false, System.currentTimeMillis());
        child.allowedGroups = groups == null ? null : List.copyOf(groups);
        data.invites.put(child.code, child);
        save();
        return child;
    }

    public synchronized InviteCode createChild(UUID ownerUuid, int maxDepth, int maxCount) {
        return createChild(ownerUuid, maxDepth, maxCount, null);
    }

    /**
     * 按默认额度创建子码：目标是一张 [1,1] 码，父码上限不够时夹取到上限
     * （父码深度为 1 时得到深度 0 的子码，即只能再邀一人且对方不能再邀请）。
     *
     * @throws AuthException 玩家没有邀请码、父码已撤销/名额用完/不允许继续邀请
     */
    public synchronized InviteCode createChildDefault(UUID ownerUuid, List<String> requestedGroups) {
        PlayerRecord owner = data.players.get(ownerUuid.toString());
        if (owner == null || owner.inviteCode == null) {
            throw new AuthException("你没有可用于邀请的邀请码（被管理员放行不授予邀请额度，可让管理员用 /auth grant 授予）");
        }
        InviteCode parent = data.invites.get(owner.inviteCode);
        if (parent == null) {
            throw new AuthException("你所绑定的邀请码已不存在，无法继续邀请");
        }
        int maxDepth = Math.min(1, Math.max(0, parent.maxDepth - 1));
        int maxCount = Math.min(1, Math.max(0, parent.maxCount));
        return createChild(ownerUuid, maxDepth, maxCount, requestedGroups);
    }

    /**
     * 管理员代发：从邀请人的邀请码创建一张子码，并直接绑定给另一名玩家。
     *
     * <p>校验与扣减与 {@link #createChild} 一致（邀请人的码及其整条上级链各扣 1 个名额），
     * 区别只是创建的码立刻归属于目标玩家，因此目标档案已有邀请码时会被拒绝。</p>
     *
     * @throws AuthException 邀请人没有可用邀请码、目标档案不存在或已绑定邀请码、参数越界等
     */
    public synchronized InviteCode grantChild(UUID sourceUuid, UUID targetUuid, int maxDepth, int maxCount,
                                              List<String> requestedGroups) {
        PlayerRecord source = data.players.get(sourceUuid.toString());
        if (source == null || source.inviteCode == null) {
            throw new AuthException("邀请人没有可用于邀请的邀请码");
        }
        PlayerRecord target = data.players.get(targetUuid.toString());
        if (target == null) {
            throw new AuthException("目标玩家档案不存在");
        }
        if (target.inviteCode != null) {
            throw new AuthException("目标玩家已绑定邀请码，无需再授予");
        }
        InviteCode parent = data.invites.get(source.inviteCode);
        if (parent == null) {
            throw new AuthException("邀请人绑定的邀请码已不存在");
        }
        if (parent.revoked) {
            throw new AuthException("邀请人绑定的邀请码已被撤销");
        }
        if (parent.maxDepth <= 0 || parent.maxCount <= 0) {
            throw new AuthException("邀请人的邀请码设置为不允许继续邀请");
        }
        if (parent.remaining <= 0) {
            throw new AuthException("邀请人的邀请名额已用完");
        }
        if (maxDepth < 0 || maxDepth > parent.maxDepth - 1) {
            throw new AuthException("最大深度必须在 0~" + (parent.maxDepth - 1) + " 之间");
        }
        if (maxCount < 0 || maxCount > parent.maxCount) {
            throw new AuthException("最大数量必须在 0~" + parent.maxCount + " 之间");
        }
        List<String> parentGroups = effectiveGroups(parent);
        List<String> groups = resolveChildGroups(parentGroups, requestedGroups);

        List<InviteCode> chain = checkChain(parent);
        for (InviteCode current : chain) {
            current.remaining--;
        }

        long now = System.currentTimeMillis();
        InviteCode child = newCode(source.inviteCode, source.uuid, maxDepth, maxCount, false, now);
        child.allowedGroups = groups == null ? null : List.copyOf(groups);
        child.owner = target.uuid;
        child.ownerName = target.name;
        child.redeemedAt = now;
        data.invites.put(child.code, child);
        target.inviteCode = child.code;
        save();
        return child;
    }

    /**
     * 子码的权限范围：父码有限制时子码只能沿用或收窄（必须是父码范围的子集）；父码无限制时，
     * 未指定 = 不限制，指定则按指定集合限制。
     */
    private static List<String> resolveChildGroups(List<String> parentGroups, List<String> requested) {
        List<String> requestedGroups = normalizeGroups(requested);
        if (parentGroups != null && !parentGroups.isEmpty()) {
            if (requestedGroups.isEmpty()) {
                return parentGroups;
            }
            for (String group : requestedGroups) {
                if (!parentGroups.contains(group)) {
                    throw new AuthException("世界组 " + group + " 不在你所绑定邀请码的权限范围内（"
                            + String.join(", ", parentGroups) + "）");
                }
            }
            return requestedGroups;
        }
        return requestedGroups.isEmpty() ? null : requestedGroups;
    }

    /**
     * 创建可复用邀请码（独立指令）：创建者用自己的邀请额度，与创建子码一样沿祖先链各扣 1 个名额。
     * 每次兑换生成 {@code 前缀#N} 子码，兑换者获得与 {@code maxDepth}/{@code maxCount} 相同的额度；
     * 兑换本身不扣名额（序号子码创建时就已占用父码及其祖先各 1 个名额）。
     *
     * @param maxUses 最多兑换次数；0 = 不限
     */
    public synchronized InviteCode createReusableChild(UUID ownerUuid, int maxDepth, int maxCount, int maxUses,
                                                       List<String> requestedGroups) {
        if (maxUses < 0 || maxUses > MAX_USES) {
            throw new AuthException("最大使用次数必须在 0~" + MAX_USES + " 之间（0 表示不限）");
        }
        PlayerRecord owner = data.players.get(ownerUuid.toString());
        if (owner == null || owner.inviteCode == null) {
            throw new AuthException("你没有可用于邀请的邀请码（管理员放行或管理员创建的根码不会授予邀请额度）");
        }
        InviteCode parent = data.invites.get(owner.inviteCode);
        checkParentUsable(parent);
        if (maxDepth < 0 || maxDepth > parent.maxDepth - 1) {
            throw new AuthException("最大深度必须在 0~" + (parent.maxDepth - 1) + " 之间");
        }
        if (maxCount < 0 || maxCount > parent.maxCount) {
            throw new AuthException("最大数量必须在 0~" + parent.maxCount + " 之间");
        }
        List<String> groups = resolveChildGroups(effectiveGroups(parent), requestedGroups);
        List<InviteCode> chain = checkChain(parent);
        for (InviteCode current : chain) {
            current.remaining--;
        }
        InviteCode reusable = newCode(owner.inviteCode, owner.uuid, maxDepth, maxCount, false, System.currentTimeMillis());
        reusable.allowedGroups = groups == null ? null : List.copyOf(groups);
        reusable.reusable = true;
        reusable.maxUses = maxUses == 0 ? null : maxUses;
        reusable.uses = 0;
        data.invites.put(reusable.code, reusable);
        save();
        return reusable;
    }

    public synchronized InviteCode createReusableRoot(int maxDepth, int maxCount, int maxUses, List<String> allowedGroups) {
        checkLimits(maxDepth, maxCount);
        if (maxUses < 0 || maxUses > MAX_USES) {
            throw new AuthException("最大使用次数必须在 0~" + MAX_USES + " 之间（0 表示不限）");
        }
        List<String> groups = normalizeGroups(allowedGroups);
        InviteCode reusable = newCode(null, null, maxDepth, maxCount, true, System.currentTimeMillis());
        reusable.allowedGroups = groups.isEmpty() ? null : groups;
        reusable.reusable = true;
        reusable.maxUses = maxUses == 0 ? null : maxUses;
        reusable.uses = 0;
        data.invites.put(reusable.code, reusable);
        save();
        return reusable;
    }

    private void checkParentUsable(InviteCode parent) {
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
    }

    /** 检查整条祖先链是否都可用（未撤销、有剩余名额、无循环），返回链上的码（含 parent）。 */
    private List<InviteCode> checkChain(InviteCode parent) {
        List<InviteCode> chain = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (InviteCode current = parent; current != null; ) {
            if (current.revoked) {
                throw new AuthException("你所绑定的邀请码已被撤销，无法继续邀请");
            }
            if (!seen.add(current.code)) {
                throw new AuthException("邀请码链路存在循环，无法继续邀请");
            }
            if (current.remaining <= 0) {
                throw new AuthException("你的邀请名额已用完");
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
        return chain;
    }

    /** 沿祖先链归还 1 个名额（撤销时）。 */
    private void refundChain(InviteCode start) {
        Set<String> seen = new HashSet<>();
        seen.add(start.code);
        InviteCode ancestor = start.parent == null ? null : data.invites.get(start.parent);
        while (ancestor != null && seen.add(ancestor.code)) {
            if (ancestor.remaining < ancestor.maxCount) {
                ancestor.remaining++;
            }
            ancestor = ancestor.parent == null ? null : data.invites.get(ancestor.parent);
        }
    }

    /** 撤销自己创建、尚未被兑换的子码（或可复用码），并把名额还给整条上级链（父码直到根码）。 */
    public synchronized boolean revoke(UUID ownerUuid, String rawCode) {
        String code = normalize(rawCode);
        InviteCode invite = code == null ? null : data.invites.get(code);
        if (invite == null) {
            throw new AuthException("邀请码不存在");
        }
        if (invite.base == null && (invite.creator == null || !invite.creator.equals(ownerUuid.toString()))) {
            throw new AuthException("只能撤销自己创建的邀请码");
        }
        if (invite.base != null && (invite.creator == null || !invite.creator.equals(ownerUuid.toString()))) {
            throw new AuthException("只能撤销自己创建的邀请码");
        }
        if (invite.revoked) {
            throw new AuthException("该邀请码已经撤销");
        }
        if (invite.base != null) {
            // 序号子码不可单独撤销；整批由撤销可复用码完成。
            throw new AuthException("序号邀请码不能单独撤销，请撤销它的可复用邀请码");
        }
        if (invite.reusable) {
            return revokeReusable(ownerUuid, invite);
        }
        if (invite.owner != null) {
            throw new AuthException("该邀请码已被兑换，不能撤销");
        }
        invite.revoked = true;
        refundChain(invite);
        save();
        return true;
    }

    /**
     * 撤销可复用码：立即阻止后续所有序号兑换，同时撤销所有尚未被兑换、且尚未创建任何子码的序号子码，并把它们占用的
     * 名额沿整条祖先链归还；已被使用的序号子码保留（已认证玩家的权限不受影响）。
     */
    private boolean revokeReusable(UUID ownerUuid, InviteCode reusable) {
        reusable.revoked = true;
        String prefix = reusable.code + "#";
        for (InviteCode numbered : List.copyOf(data.invites.values())) {
            if (numbered.base == null || !numbered.base.equals(reusable.code) || numbered.revoked) {
                continue;
            }
            if (numbered.owner != null || hasChildren(numbered.code)) {
                continue;
            }
            numbered.revoked = true;
            refundChain(numbered);
        }
        save();
        return true;
    }

    private boolean hasChildren(String code) {
        for (InviteCode invite : data.invites.values()) {
            if (!invite.revoked && code.equals(invite.parent)) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------
    // 兑换
    // ------------------------------------------------------------------

    /**
     * 兑换邀请码：首次成功即把码与该 UUID 永久绑定。
     *
     * <p>若该码已绑定到同一个 UUID 且玩家尚无任何凭据（例如上次下发客户端密钥失败），
     * 允许再次输入同一张码恢复流程。</p>
     *
     * <p>可复用码：输入可复用码本身或它的任意序号（{@code 前缀#N}）都按“下一个序号”兑换一张新的序号子码
     * （已存在的序号只能由绑定的那名玩家在自己尚无凭据时重新提交以恢复）。</p>
     */
    public synchronized InviteCode redeem(UUID uuid, String name, String rawCode) {
        String code = normalize(rawCode);
        if (code == null) {
            throw new AuthException("邀请码格式不正确（应为 12 位字母数字，可带连字符，或可复用码后加 #序号）");
        }
        PlayerRecord record = data.players.get(uuid.toString());
        int hash = code.indexOf('#');
        String prefix = hash >= 0 ? code.substring(0, hash) : code;
        InviteCode reusable = data.invites.get(prefix);
        if (reusable == null) {
            throw new AuthException("邀请码不存在");
        }
        if (!reusable.reusable) {
            if (hash >= 0) {
                throw new AuthException("邀请码不存在");
            }
            return redeemPlain(reusable, uuid, name, record);
        }
        // 可复用码：每次兑换都分配下一个序号（前缀#N），兑换者绑定序号子码。
        return issueNumbered(reusable, uuid, name);
    }
    /** 普通码兑换：首次绑定；同一玩家尚无凭据时允许重复提交以恢复。 */
    private InviteCode redeemPlain(InviteCode invite, UUID uuid, String name, PlayerRecord record) {
        if (invite.revoked) {
            throw new AuthException("邀请码已撤销");
        }
        if (invite.owner == null) {
            return bind(invite, record, uuid, name);
        }
        if (!invite.owner.equals(uuid.toString())) {
            throw new AuthException("邀请码已被其他玩家使用");
        }
        if (record != null && record.inviteCode != null && record.inviteCode.equals(invite.code)
                && !record.hasCredential()) {
            return invite;
        }
        throw new AuthException("该邀请码已绑定到你的账号");
    }
    /** 把尚未绑定的码绑定给玩家（普通码或已生成的序号子码）。 */
    private InviteCode bind(InviteCode invite, PlayerRecord record, UUID uuid, String name) {
        if (record != null && (record.hasCredential() || hasExternalBinding(uuid))) {
            throw new AuthException("你的账号已绑定，无需再使用邀请码");
        }
        if (record != null && record.inviteCode != null) {
            throw new AuthException("你的账号已绑定邀请码");
        }
        if (record == null) {
            record = playerOrCreate(uuid, name);
        }
        invite.owner = uuid.toString();
        invite.ownerName = name != null ? name : record.name;
        invite.redeemedAt = System.currentTimeMillis();
        record.inviteCode = invite.code;
        save();
        return invite;
    }

    /** 为可复用码分配下一个序号并绑定给玩家。 */
    private InviteCode issueNumbered(InviteCode reusable, UUID uuid, String name) {
        if (reusable.revoked) {
            throw new AuthException("邀请码已撤销");
        }
        PlayerRecord record = data.players.get(uuid.toString());
        if (record != null && (record.hasCredential() || hasExternalBinding(uuid))) {
            throw new AuthException("你的账号已绑定，无需再使用邀请码");
        }
        if (record != null && record.inviteCode != null) {
            throw new AuthException("你的账号已绑定邀请码");
        }
        int next = nextSequence(reusable);
        if (reusable.maxUses != null && next > reusable.maxUses) {
            throw new AuthException("该可复用邀请码的使用次数已用完");
        }
        reusable.uses = next;
        InviteCode numbered = newCode(reusable.code, reusable.creator, reusable.maxDepth, reusable.maxCount, false,
                System.currentTimeMillis());
        numbered.code = reusable.code + "#" + next;
        numbered.base = reusable.code;
        numbered.allowedGroups = reusable.allowedGroups == null ? null : List.copyOf(reusable.allowedGroups);
        data.invites.put(numbered.code, numbered);
        if (record == null) {
            record = playerOrCreate(uuid, name);
        }
        numbered.owner = uuid.toString();
        numbered.ownerName = name != null ? name : record.name;
        numbered.redeemedAt = System.currentTimeMillis();
        record.inviteCode = numbered.code;
        save();
        return numbered;
    }
    /** 下一个序号 = 现存全部序号子码的最大序号 + 1（即使历史数据丢失 uses 也不会撞号）。 */
    private int nextSequence(InviteCode reusable) {
        int max = 0;
        String prefix = reusable.code + "#";
        for (String key : data.invites.keySet()) {
            if (key.startsWith(prefix)) {
                try {
                    max = Math.max(max, Integer.parseInt(key.substring(prefix.length())));
                } catch (NumberFormatException ignored) {
                    // 非序号键：忽略
                }
            }
        }
        return Math.max(max, reusable.uses) + 1;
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
            if (invite.creator != null && invite.creator.equals(uuid.toString()) && invite.base == null) {
                list.add(invite);
            }
        }
        list.sort(Comparator.comparingLong(invite -> invite.createdAt));
        return list;
    }

    /** 某张可复用码已生成的全部序号子码（按序号）。 */
    public synchronized List<InviteCode> numberedChildren(String reusableCode) {
        List<InviteCode> list = new ArrayList<>();
        for (InviteCode invite : data.invites.values()) {
            if (reusableCode.equals(invite.base)) {
                list.add(invite);
            }
        }
        list.sort(Comparator.comparingInt(invite -> Integer.parseInt(invite.code.substring(invite.code.indexOf('#') + 1))));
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
     * 深度/数量上限不受影响；祖先码的名额也不会因提额而变化。玩家没有绑定邀请码时直接拒绝，
     * 授予新码走 {@link #grantChild}（/auth grant）。</p>
     */
    public synchronized InviteCode adjustQuota(UUID playerUuid, int newMaxDepth, int newMaxCount) {
        checkLimits(newMaxDepth, newMaxCount);
        PlayerRecord record = data.players.get(playerUuid.toString());
        if (record == null) {
            throw new AuthException("玩家档案不存在");
        }
        if (record.inviteCode == null) {
            throw new AuthException("该玩家还没有绑定邀请码，无法提升额度（可用 /auth grant 授予）");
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

    /**
     * 修改某张普通码（非序号子码）的权限范围：null/空 = 全部世界组。已有兑换者立即按新范围生效。
     * 可复用码的序号子码继承其范围，也被新范围覆盖。
     */
    public synchronized InviteCode setAllowedGroups(String rawCode, List<String> allowedGroups) {
        InviteCode invite = plainInvite(rawCode);
        if (invite == null) {
            throw new AuthException("邀请码不存在");
        }
        if (invite.base != null) {
            throw new AuthException("请修改可复用邀请码本身的权限范围（序号自动继承）");
        }
        List<String> groups = normalizeGroups(allowedGroups);
        invite.allowedGroups = groups.isEmpty() ? null : groups;
        if (!groups.isEmpty() && invite.owner != null) {
            // 限回受限范围：之前授予的全部权限不再适用
            data.unrestrictedPlayers.remove(invite.owner);
        }
        save();
        return invite;
    }

    /** 管理员授予/收回玩家的全部世界组权限（仅作用于码范围有限的玩家）；返回是否有改动。 */
    public synchronized boolean setUnrestricted(UUID playerUuid, boolean unrestricted) {
        PlayerRecord record = data.players.get(playerUuid.toString());
        if (record == null) {
            throw new AuthException("玩家档案不存在");
        }
        boolean changed = unrestricted
                ? data.unrestrictedPlayers.add(record.uuid)
                : data.unrestrictedPlayers.remove(record.uuid);
        if (changed) {
            save();
        }
        return changed;
    }

    public synchronized boolean isUnrestricted(UUID playerUuid) {
        return data.unrestrictedPlayers.contains(playerUuid.toString());
    }

    /** 玩家的邀请码（序号码则为其可复用父码）的权限范围；null = 全部。 */
    public synchronized List<String> playerAllowedGroups(UUID playerUuid) {
        PlayerRecord record = data.players.get(playerUuid.toString());
        if (record == null || record.inviteCode == null) {
            return null;
        }
        return effectiveGroups(data.invites.get(record.inviteCode));
    }

    private InviteCode newCode(String parent, String creator, int maxDepth, int maxCount, boolean root, long now) {
        InviteCode code = new InviteCode();
        code.code = uniqueInviteCode();
        code.parent = parent;
        code.creator = creator;
        code.maxDepth = maxDepth;
        code.maxCount = maxCount;
        code.remaining = maxCount;
        code.root = root;
        code.createdAt = now;
        return code;
    }

    private String uniqueInviteCode() {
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
        } else if (invite.reusable) {
            status = "可复用（已兑换 " + invite.uses + " 次"
                    + (invite.maxUses == null ? "，不限次数" : "，上限 " + invite.maxUses + " 次") + "）";
        } else if (invite.base != null) {
            status = invite.owner == null
                    ? "未使用（序号码）"
                    : "已被 " + invite.ownerName + " 绑定（序号码）";
        } else if (invite.owner == null) {
            status = "未使用（额度剩余 " + invite.remaining + "）";
        } else {
            status = "已被 " + invite.ownerName + " 绑定（额度剩余 " + invite.remaining + "）";
        }
        return format(invite.code) + "  深度 " + invite.maxDepth + " / 数量 " + invite.maxCount
                + "  世界组 " + groupsLabel(invite.allowedGroups) + "  " + status;
    }

    public static String groupsLabel(List<String> groups) {
        return groups == null || groups.isEmpty() ? "全部" : String.join(", ", groups);
    }
}
