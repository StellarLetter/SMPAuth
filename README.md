# SMPAuth — Minecraft 26.4 服务器认证（Paper 插件 + Fabric 可选客户端）

SMPAuth 是朔望 SMP 的邀请制认证体系：Paper 插件是服务端主体，负责邀请码、密码/客户端密钥认证、未认证就地拦截、世界组范围，以及登录阶段的 MUA 联合认证 / Mojang 正版外部认证。Fabric 模组只保留客户端逻辑（客户端密钥缓存与挑战应答），不再是服务端模组。

- 平台：Minecraft 26.4、Paper 26.4（API `26.4.build.71-alpha`）、Java 25
- 本仓库：
  - `paper/`：Paper 插件，产物 `SMPAuth-Paper-2.2.8.jar`
  - 根目录：Fabric **仅客户端**模组，产物 `SMPAuth-1.7.0.jar`
- 服务端依赖：
  - **PacketEvents 2.15.1 或更新版本**（Paper/Spigot 插件）。用于登录阶段外部认证拦截；未安装时 SMPAuth 仍能工作，但登录阶段的 MUA/Mojang 外部认证停用。
  - 可选 ZstdNet：仅用于压缩；SMPAuth 不依赖 ZstdNet 做认证。压缩连接由 ZstdNet 打传输标记，SMPAuth 认证后对这些连接不启用加密，以保留明文压缩。
  - 可选 **SkinsRestorer**（`softdepend`，以 API 15.12.6 编译、运行时由 SkinsRestorer 15.12.x 提供）：外部认证成功且 `hasJoined` 返回已签名 `textures` 时，SMPAuth 把该皮肤保存为玩家的 SkinsRestorer 皮肤并立即应用；未安装、未启用或 API 不可用时跳过，不影响认证。
- 客户端：
  - 原版客户端即可进服。认证输入使用服务端下发的原版对话框；未安装 Fabric 客户端模组时走密码流程。
  - 外部登录需要启动器配置 authlib-injector（MUA/成员皮肤站外置登录，或 Mojang 正版登录），客户端不需要安装额外模组。
  - Fabric 客户端模组 1.7.0 只负责缓存客户端密钥并在进服后应答 `smpauth:login_challenge`。

## 认证方式与进服规则

服务端的 `online-mode=false`，所有玩家的身份始终是**按名字派生的离线 UUID**（`UUID.nameUUIDFromBytes("OfflinePlayer:" + name)`）。MUA/Union UUID、Mojang UUID 只用于外部认证与身份绑定，从不替换玩家 UUID；切换认证方式不会更换档案。

### 外部认证（登录阶段，PacketEvents）

1. Socket 连接进入；PacketEvents 在登录 `LOGIN_START` 拦截：
   - LoginStart 里的 `profileId` 是 PCL 旧版离线 UUID → 离线登录，放行给 Paper，走 SMPAuth 基础认证；
   - `profileId` 等于离线 UUID 时不能直接断定是离线登录：MUA（成员皮肤站 / Blessing Skin）账号默认按角色名生成 UUID，常与离线 UUID 相同。SMPAuth 会异步查询 Union 的 `.../api/union/profile/mapped/byname/<名字>`，返回的 uuid 与声明的一致（且名字在 `mua-force-offline-names` 之外）才视为 MUA 外部登录继续握手，否则按离线登录放行；
   - `profileId` 不等于离线 UUID → 视为客户端用启动器外置登录/正版启动，开始 26.4 的 X25519 会话密钥交换（`ClientboundKeyPacket`，`shouldAuthenticate=true`）。
2. 客户端（原版客户端 + authlib-injector，或正版客户端）在本地调用 `joinServer`；access token 不出客户端。
3. SMPAuth 服务端（不是 ZstdNet）用同一个 digest 查询外部服务：
   - 先查 Union 全量 `.../api/union/yggdrasil/sessionserver/session/minecraft/hasJoined`；
   - 命中后再查白名单 `.../only/<mua-whitelist-sites>/sessionserver/session/minecraft/hasJoined`；
   - Union 未命中再查 Mojang `https://sessionserver.mojang.com/session/minecraft/hasJoined`。
   - 返回的 `name` 必须与登录名一致（忽略大小写）；返回的 `id`（外部账号 UUID）随结果保存，仅用于外部身份绑定。
4. 认证结果存入本次连接；无论成功还是服务端验证失败，都会继续完成登录，再按进服规则决定直接认证、绑定、邀请码或回退到 SMPAuth 基础认证（不会在登录阶段直接踢出）。
5. 加密策略：
   - **ZstdNet 压缩连接**（ZstdNet Bukkit 插件给该连接打了 `zstdnet-compressed=1` 传输标记）：不发送启用加密的 `ApplyOptions`，保持明文，ZstdNet 继续压缩；
   - **其他连接**（纯原版/直连、Raw 透传）：启用原版 26.4 AES/CFB8 加密；
   - ZstdNet 未安装/旧版本/查询失败时按非压缩连接处理（启用加密，安全默认）。

> 客户端自身的 `joinServer` 失败（如启动器会话过期）会在客户端侧直接断开，服务器无法把它转成回退；这里的回退指服务端 `hasJoined` 未确认（Union/Mojang 不可达、名字不匹配等）。

### 进服资格（JOIN 时由 SMPAuth 决定）

| 外部认证结果 | 档案/绑定状态 | 处理 |
|---|---|---|
| MUA 通过，且白名单皮肤站 | 无档案（新名字） | 直接建档并绑定该外部账号，**免邀请码** |
| MUA 通过，非白名单皮肤站 | 无档案（新名字） | 需要邀请码；兑换成功后建档并绑定，直接认证，不再要求设置密码/客户端密钥 |
| Mojang 正版通过 | 无档案（新名字） | **仍需邀请码**；兑换成功后建档并绑定，直接认证 |
| 外部认证通过 | 该外部账号**已绑定**到当前档案 | 直接认证（外部认证代替密码/客户端密钥），不再弹密码/下发密钥；原离线密码/客户端密钥保留作备用 |
| 外部认证通过 | 同名档案存在，但该外部账号**未绑定** | 不直接认证：先用该档案的原密码/客户端密钥验证（或管理员 `/auth` 放行），成功后绑定该外部账号 |
| 外部认证通过 | 同名档案存在且没有离线密码/客户端密钥 | 停在等待管理员，只能管理员 `/auth <玩家>` 放行并完成绑定 |
| 外部认证通过 | 该外部账号已绑定到**其他**档案 | 不能用于当前名字；有原凭据则回退基础认证，否则等待管理员 |
| 外部认证失败 | 有密码或客户端密钥 | 回退到原基础认证（客户端密钥 / 密码），不改绑定 |
| 外部认证失败 | 无 SMPAuth 凭据（含新建档案） | 不能使用邀请码；停在等待管理员，只能管理员 `/auth <玩家>` 放行；放行后设置密码/下发密钥，后续可作回退凭据 |
| 未尝试外部认证（离线启动） | 任意 | 按原流程：新号邀请码 → 密码/密钥；已有凭据者密钥/密码；仅有外部绑定且无离线凭据者等待管理员 |

- 白名单只影响**新名字是否免邀请认领**；已绑定玩家后续用外部认证成功时直接进入，不再检查白名单。已有档案的名字不能用白名单 MUA 直接认领。
- 官方正版账号不是白名单皮肤站，新名字同样需要邀请码，故不享受免邀请码。
- 外部认证失败后的“首次回退只能管理员 /auth 放行”是强制的，邀请码命令在此时会被拒绝。

### 外部身份绑定

- 登录阶段拿到的外部账号 UUID 与 provider（`MUA` / `MOJANG`）在认证成功后写入 `data.json` 的 `externalBindings`：`provider:externalUuid` → 本地离线 UUID。
- 一个外部账号只能绑定一个本地档案；一个本地档案可以绑定多个外部账号（例如 MUA + Mojang）。
- 只有**新名字**（无档案）才能被白名单 MUA 免邀请认领；已有名字必须先用原密码/客户端密钥或管理员放行证明归属，之后才绑定。
- 绑定成功后外部认证代替密码/客户端密钥；原来的密码/客户端密钥**不删除**，玩家离线启动或外部校验失败时仍可使用 `/login` 或客户端密钥作为备用。
- 绑定按外部 UUID 记录，但本地身份仍是“当前用户名 → 离线 UUID”。因此外部角色**改名**后会得到另一个离线 UUID，旧绑定不会自动迁移；请使用原用户名，或由管理员处理档案迁移。

### 外部认证皮肤同步

- 外部认证的 `hasJoined` 响应带有已签名 `textures` 属性（MUA/Union 与 Mojang 均应返回）时，该属性随本次认证结果保留；玩家通过 SMPAuth 认证后，若已安装并启用 SkinsRestorer，SMPAuth 把皮肤存为 `smpauth-<provider>-<玩家 UUID>` 自定义皮肤条目并把玩家的 SkinsRestorer 皮肤选择指向它，随后应用到该玩家（含皮肤与披风纹理）。
- 每次外部认证成功都会重新同步，因此皮肤站上更换皮肤后，用外置登录/正版重新进服即可更新。离线登录或外部认证失败不会触发同步，沿用 SkinsRestorer 已保存的皮肤选择。
- `hasJoined` 未返回 `textures`、缺少签名或值为空时不同步，其他行为不变。

### 基础认证（原有 SMPAuth）

- 邀请码树/可复用码/世界组范围/管理员 `/auth` 放行等行为保持原样（见命令表）。
- 客户端密钥：Fabric 客户端在 PLAY 阶段应答 `smpauth:login_challenge`，服务端校验 HMAC 后直接认证；未安装客户端时用密码。
- 补交证明：进服 challenge 3 秒内没有有效证明会先进入密码/管理员回退；只要本次 challenge 的 nonce 尚未被管理员放行或下发新密钥清除，客户端因卡顿晚到的有效证明仍会验签并直接完成认证。晚到的无缓存密钥空应答只标记客户端存在，供后续密码/邀请码/管理员流程下发密钥。
- 离线启动兼容：PCL 旧版离线（Legacy）使用非标准 UUID（玩家名长度 + 稳定散列，固定 3/9 位）；服务端识别其格式后按离线放行，由 Paper 按用户名生成标准离线 UUID，再走密码/客户端密钥认证。
- 密码：PBKDF2-HMAC-SHA256（210,000 次迭代、16 字节随机盐）。
- 未认证玩家留在原位置冻结（移动/伤害/交互/聊天/非白名单命令全部拦截）；15 分钟未完成认证会被断开。
- 重复 ID 在 `PlayerLoginEvent` 阶段拒绝（在原版踢掉旧玩家之前）。
- 根邀请码只能由控制台/RCON 创建；`/auth` 命令仍要求已认证 OP 或控制台/RCON。

## 设置

Paper 端设置文件：`plugins/SMPAuth/settings.properties`（首次启动自动创建）。

```properties
premium-check=true
hub-world=world
world-groups=default=world,world_nether,world_the_end

# 外部认证（需要 PacketEvents 2.15.1+）
external-auth=true
mua-union-base=https://skin.mualliance.ltd/api/union/yggdrasil
# 白名单皮肤站代码，多个用下划线连接，如 MUA_SJMC；留空表示没有白名单免邀请码通道
mua-whitelist-sites=
# 强制离线名单（逗号分隔的玩家名）：即使名字存在于 MUA Union 也按离线登录处理，不触发外部认证握手
mua-force-offline-names=
mojang-session-base=https://sessionserver.mojang.com
external-auth-timeout-ms=5000
```

- `mua-whitelist-sites` 的代码可从 `https://skin.mualliance.ltd/api/union` 的 `servers[].code` 获取，例如 `MUA`、`SJMC`、`FDC`；多个用 `_` 连接。
- `mua-force-offline-names` 用逗号分隔玩家名（忽略大小写），用于“名字恰好是 Union 档案、但玩家实际用离线启动”的情况：这些名字不会触发 MUA 外部认证握手，直接按离线登录走 SMPAuth 基础认证。
- `external-auth=false` 或未安装 PacketEvents 时，登录阶段外部认证不会启用；MUA/正版玩家回落到离线模式，走 SMPAuth 基础认证。
- 修改设置后可用 `/smpauth reload` 热重载（已认证 OP、控制台或 RCON）：重载 `settings.properties`、按新的 `world-groups` 重建世界组，并按新的 `external-auth` / MUA / Mojang 参数重建登录阶段外部认证监听器；`data.json`、在线玩家与已认证状态不受影响。重载后行为按新值判定，无需重启服务器。
- 旧 `premium-check` 只影响档案首次认证时的 `premium` 标记，不影响外部认证。

ZstdNet 的 `plugins/ZstdNet/zstdnet-server.properties` 保持认证关闭：

```properties
premium_verification=off
premium_uuid_guard=false
premium_session_server=
raw_client_fallback=true
```

ZstdNet 只压缩并给压缩连接附加传输标记，不查询 Union/Mojang、不判定任何账号。压缩入口（如 25571）与 Paper 直连入口（如 25570）的端口/代理关系见服务器 README。

## 命令

| 命令 | 可用者 | 说明 |
|---|---|---|
| `/invite <邀请码>` | 未认证玩家 | 兑换邀请码（外部认证失败且无 SMPAuth 凭据时会被拒绝，只能管理员放行） |
| `/invite` | 已认证且绑定邀请码的玩家 | 默认创建一张 `[1,1]` 子码；父码上限不足时夹取到上限（父码深度 1 → `[0,1]`） |
| `/invite info` | 已认证玩家 | 查看自己绑定的邀请码和剩余额度 |
| `/invite create [<深度> <数量> [<世界组,...>]]` | 已认证且绑定邀请码的玩家 | 创建子码；不带参数按 `0 0` |
| `/invite multiple [<深度> <数量> <次数> [<世界组,...>]]` | 同上 | 创建可复用码；次数 0 = 不限 |
| `/invite list` / `/invite revoke <码>` | 同上 | 列出/撤销自己创建的未兑换子码 |
| `/invite-as` / `/invite-multiple-as` | 控制台/RCON | 代玩家创建子码/可复用码 |
| `/login <密码>` | 未认证玩家 | 密码登录（未认证玩家白名单命令） |
| `/set <密码>` | 已认证玩家 / 待设置密码玩家 | 设置/修改密码 |
| `/hub` | 已认证玩家 | 传送到 `hub-world` 出生点 |
| `/auth [玩家] [邀请人]` | 已认证 OP / 控制台 / RCON | 放行在线玩家（未认证 OP 不能用）；外部认证失败且无凭据时是首次回退的唯一途径；外部认证通过但未绑定时，放行后直接完成认证并绑定该外部账号（不要求设置密码/下发密钥）。目标没有绑定邀请码时，自动从邀请人的码上建一张 `[1,1]` 子码并绑定给他：邀请人默认是执行命令的 OP 自己，控制台/RCON 或 OP 自己没有可用码时须用 `<邀请人>` 指定；解析失败不影响放行 |
| `/auth root <深度> <数量> [<世界组,...>]` | 控制台/RCON | 创建根邀请码 |
| `/auth multiple ...` | 控制台/RCON | 创建可复用根码 |
| `/auth info <玩家>` / `/auth code <码>` | 已认证 OP / 控制台 / RCON | 查询档案（含外部认证绑定）/邀请码 |
| `/auth quota <玩家> <最大深度> <最大数量>` | 已认证 OP / 控制台 / RCON | 只提升已绑定邀请码的额度，不能凭空创建；玩家没有绑定码时报错 |
| `/auth grant <玩家> <最大深度> <最大数量> [<邀请人>]` | 已认证 OP / 控制台 / RCON | 从邀请人的码建一张子码并直接绑定给目标玩家（占用邀请人名额）；邀请人解析规则同 `/auth` |
| `/auth holdup <码> <世界组,...>` / `/auth area <玩家> <世界组,...|all>` | 已认证 OP / 控制台 / RCON | 调整世界组范围 |
| `/smpauth reload` | 已认证 OP / 控制台 / RCON | 只重载 `settings.properties`（含世界组与外部认证参数）；不改 `data.json` 与在线会话。命令方块不能执行 |

未认证期间只允许 `invite`、`login`、`set` 三类命令（外部认证失败首次回退时 `invite` 也无效）。

- 邀请能力只有两种来源：自己兑换一张邀请码，或管理员用 `/auth`（放行时自动）或 `/auth grant` 授予并绑定。被放行且拿到 `[1,1]` 码的玩家会占用邀请人的 1 个名额；邀请人名额用完时授予会被拒绝并回显原因。

## 数据文件

| 文件 | 位置 | 内容 |
|---|---|---|
| 服务端认证数据 | `plugins/SMPAuth/data.json` | 玩家档案、邀请码表与外部认证绑定（version 4；旧 version 3 自动升级） |
| 服务端设置 | `plugins/SMPAuth/settings.properties` | 上述配置 |
| 客户端密钥缓存 | 客户端 `config/smpauth/client-keys.json` | `服务器地址|服务端玩家UUID` → Base64 密钥（服务端玩家 UUID 始终是离线 UUID） |

- `data.json` 的 `clientKey` 是明文（挑战-响应需要）；请按密钥保护。
- 外部认证绑定会把外部账号 UUID（`externalBindings`）写入 `data.json`；不保存 access token，也不会因切换认证方式改变档案 UUID。

## 构建

```powershell
$env:JAVA_HOME = 'D:\Java\jdk-25.0.4.1+1'
$env:GRADLE_USER_HOME = 'D:\Gradle\home'

cd D:\COSMOS\SMP\plugins\SMPAuth
.\gradlew.bat -p paper build      # Paper 插件：paper/build/libs/SMPAuth-Paper-2.2.8.jar
.\gradlew.bat build               # Fabric 客户端：build/libs/SMPAuth-1.7.0.jar（仅客户端）
```

- `build` 不会自动部署到服务器；按工作区约定手动复制到测试服 `plugins/` / 客户端 `mods/`。
- 运行 Paper 插件前请同时安装 PacketEvents 2.15.1+（本仓库测试服来源为 Modrinth 项目 `packetevents`）。
- 外部认证的 26.4 X25519 握手与 Union/Mojang 查询实现集中在 `paper/src/main/java/me/stellarletter/smpauth/paper/login/`；独立单元测试 `SessionKeyExchangeTest` 校验服务端握手与客户端侧推导一致。
- ZstdNet 压缩连接标记由 `plugins/zstdnet` 的 Bukkit 插件提供；若 ZstdNet 未更新或未安装，MUA/Mojang 外部认证仍然可用，只是 ZstdNet 连接无法保留明文压缩。

## 已知限制

- 正版/MUA 客户端若以离线启动且启动器传入标准离线 UUID（或 PCL 旧版离线 UUID），会走 SMPAuth 基础认证，不会使用外部认证；外部认证需要启动器外置/正版登录。MUA 账号的 UUID 恰与离线 UUID 相同时，SMPAuth 会用 Union profile 查询识别为 MUA 账号；如果同名玩家实际用离线启动，把名字加入 `mua-force-offline-names`。其他启动器如传入无法识别的非标准离线 UUID，仍会被当作外部认证，客户端可能在 `joinServer` 阶段失败。
- 客户端本地 `joinServer` 失败会在客户端侧断开，服务端无法回退；服务端 `hasJoined` 失败会回退到 SMPAuth。
- 外部认证不依赖 ZstdNet 或 Fabric 客户端模组：普通非压缩连接会启用原版 26.4 AES/CFB8 加密；只有 ZstdNet 压缩连接为保留明文压缩而跳过加密（传输机密性由外部认证/网络层保证，不由本插件提供）。
- 外部认证结果（含外部 UUID）只对本次登录连接有效（绑定 Netty channel，2 分钟过期），不会成为可复用的令牌。
