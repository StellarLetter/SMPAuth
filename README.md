# SMPAuth — 服务器安全认证（Minecraft 26.4 / Fabric）

SMPAuth 是一套服务端邀请制认证 mod，用来阻止未授权玩家进入、阻止他人冒用账号：
玩家进服后先被隔离在专门的世界 `smpauth:login` 中，完成认证后才回到原来的位置；
认证通过后，这个 ID 会与凭据（客户端密钥或密码）永久绑定，以后进服不再需要邀请码。

- 平台：Minecraft 26.4、Fabric Loader 0.20.1、Fabric API 0.169.4+26.4、Java 25
- 依赖：**服务端**必须安装 `mc-worlds`（Worlds）2.3.8+26.4；客户端不强制安装本 mod，也不强制安装 Worlds
- 纯服务端可玩：客户端未安装本 mod 时，服务端会用原版对话框（Dialog）让玩家输入邀请码/密码
- DDoS 防护不在本 mod 范围内（由平台负责）

## 功能对照

| 需求 | 实现 |
|---|---|
| 邀请码树，从根邀请码开始创建 | `/auth root <最大深度> <最大数量>` 创建根码（**仅服务器控制台/RCON 可执行**，游戏内 OP 与命令方块都会被拒绝）；已绑定邀请码的玩家用 `/invite create <深度> <数量>` 创建子码（不带参数时按 `0 0` 创建）；控制台/RCON 可用 `/invite-as <玩家> <深度> <数量>` 代玩家创建子码（等效于该玩家执行 `/invite create`） |
| 最大深度/最大数量，任意为 0 即不可继续邀请 | 码的 `maxDepth` 是“还能往下传几层”，`maxCount` 是“持有者最多能直接创建多少张子码”；任一为 0 时持有者不能再创建子码。子码深度 ≤ 父码深度−1，子码数量 ≤ 父码数量 |
| 进服先输入邀请码，绑定该 ID | 新玩家在登录世界通过对话框或 `/invite <码>` 输入邀请码；验证通过即与 UUID 永久绑定 |
| 首次连接生成随机密钥缓存在客户端 | 客户端在线时，认证成功/管理员放行后服务端生成 32 字节随机密钥（256 bit），通过自定义载荷下发；客户端存到 `config/smpauth/client-keys.json` 并回执，回执后才算生效 |
| 正版玩家额外记录为正版（仅第一次） | 首次成功认证时把 `premium` 写入档案，之后不再修改。判定：后端在线模式直接为 true；后端被 ZstdNet/代理切成离线时，玩家 UUID 不等于按名字算出的离线 UUID（即来自认证层的真实 UUID）也算 true |
| 首次登录没装客户端则要求设置密码，后续先输入密码 | 未检测到客户端时，邀请码/管理员放行通过后弹出“设置密码”对话框；以后进服弹出密码对话框或用 `/login <密码>`。密码为 PBKDF2-HMAC-SHA256（210,000 次迭代、随机 16 字节盐） |
| 管理员 `/auth [玩家]` 放行，有客户端则自动拿到密钥缓存 | 已认证的 OP 或服务器控制台/RCON 可用 `/auth <玩家>`（`/auth` 对自己已无引导作用）；在线且装了本 mod 客户端时自动下发新密钥并等待客户端回执；无客户端时要求设置密码（已有密码则直接放行）。**未认证玩家（包括 OP）不能使用任何 `/auth` 命令** |
| 登录后可 `/set` 设置密码 | `/set <密码>`：已认证玩家设置/修改密码；待设置密码的玩家用它完成认证 |
| 登录后可 `/hub` 传送回大厅世界 | `/hub`：已认证玩家（不需要任何权限/OP）被传送到 `config/smpauth/settings.properties` 中 `hub-world` 指定的世界出生点（默认 `minecraft:overworld`） |
| 禁止与在线玩家相同的 ID 登录 | 在**原版踢掉旧玩家之前**（登录阶段）检查 UUID/名字；若旧玩家仍在线则拒绝新连接并踢掉新连接。旧玩家保持在线 |
| 登录/输入邀请码前暂存在 worlds 的登录专用世界，隔离物品栏、冒险模式，登录后回原位 | 独立世界组 `smpauth:login` + 世界 `smpauth:login`（超平坦）。Worlds 按世界组隔离玩家数据：登录组里是空物品栏、冒险模式，原组物品栏/位置原样保留；认证后跨组传送回进入登录世界前记录的原位置 |

## 安装

1. 服务端 `mods/` 放入：Fabric API、`worlds-2.3.8+26.4.jar`、`SMPAuth-<版本>.jar`（缺 Worlds 时 mod 会拒绝所有玩家进入并在日志报错，不会无保护地开放）。
2. 想让玩家自动免邀请码登录，把 `SMPAuth-<版本>.jar` 也放进玩家的 `mods/`（推荐）。不装的玩家仍可通过邀请码/密码进服。
3. 启动服务器。首次启动会在 `config/smpauth/data.json` 创建数据文件，并创建登录世界 `smpauth:login`。

## 首次启用（管理员引导）

**未认证玩家（包括 OP）一律不能使用 `/auth`**；首次引导必须在**服务器控制台**（或 RCON）完成。

1. 启动服务器后，在控制台/RCON 执行 `/auth root <深度> <数量>`（例如 `/auth root 3 2`）创建根邀请码。
   控制台命令不需要先认证；把输出的码发给要邀请的玩家。**根邀请码只能由控制台/RCON 创建**，游戏内 OP 执行 `/auth root` 会被拒绝。
2. 玩家进服后仍会被送进登录世界并看到邀请码对话框；按 **ESC** 或点底部“改用命令”关闭后输入 `/invite <码>`，或直接在对话框里输入。
3. 管理员自己的账号也需要像普通玩家一样用邀请码（或由另一名管理员/控制台在其处于登录世界时执行 `/auth <管理员名>` 放行）；不能自己 `/auth` 自己。
4. 之后被邀请的玩家登录后输入 `/invite create <深度> <数量>` 创建子码继续邀请；已认证的 OP 也可以用 `/auth <玩家名>` 放行在线玩家。

> 未认证玩家只能执行 `invite`、`login`、`set` 三类命令（处理器里还有状态校验）；`/auth` 不在其中，即使是 OP 也会被拦截并提示“请先完成认证”。需要引导时请使用控制台/RCON。

## 命令

| 命令 | 可用者 | 说明 |
|---|---|---|
| `/invite <邀请码>` | 未认证玩家 | 兑换邀请码（可带或不带连字符，大小写不敏感） |
| `/invite` | 任意 | 查看自己绑定的邀请码和剩余邀请额度 |
| `/invite create [<深度> <数量>]` | 已认证且绑定了邀请码的玩家 | 创建子码；深度 ≤ 自己的码深度−1，数量 ≤ 自己的码数量上限；创建时自己和整条上级码链各扣 1 个名额；**不带任何参数时按深度 0、数量 0 创建**（该码仍可用来绑定/进服，但持有者不能再邀请） |
| `/invite list` | 同上 | 列出自己创建的邀请码（含状态和剩余额度） |
| `/invite revoke <邀请码>` | 同上 | 撤销自己创建且尚未被兑换的子码，归还整条上级码链的名额 |
| `/invite-as <玩家名\|UUID> [<深度> <数量>]` | 仅控制台 / RCON | **等效于该玩家自己执行 `/invite create [<深度> <数量>]`**：按该玩家的邀请码额度创建子码，创建者/父码记为该玩家，同样沿祖先链扣名额；不带深度/数量时按 `0 0` 创建。目标在线时必须已完成认证，离线时必须是有认证凭据（完成过认证）的档案；同名多档案需用 UUID。游戏内 OP 与命令方块会被拒绝 |
| `/login <密码>` | 未认证玩家 | 用密码登录（聊天命令兜底；装了客户端的玩家正常会自动认证） |
| `/set <密码>` | 已认证玩家 / 待设置密码的玩家 | 设置或更新密码；首位玩家第一次没装客户端时用它完成认证 |
| `/hub` | 已认证玩家（无需权限） | 传送到配置的大厅世界出生点（`hub-world`，默认 `minecraft:overworld`）；未认证玩家仍会被拦截并提示“请先完成认证” |
| `/auth` | 已认证 OP（对自己已是认证状态，仅提示已认证） | 自我放行仅对已认证账号无实际作用；未认证时不可用 |
| `/auth <玩家>` | 已认证 OP / 控制台 / RCON | 放行指定在线玩家 |
| `/auth root <深度> <数量>` | 控制台 / RCON | 创建根邀请码（可创建多张）；游戏内 OP 与命令方块都会被拒绝 |
| `/auth info <玩家名\|UUID>` | 已认证 OP / 控制台 / RCON | 查看玩家认证档案：在线认证阶段、凭据有无、正版标记、绑定邀请码/额度、放行人与时间 |
| `/auth code <邀请码>` | 已认证 OP / 控制台 / RCON | 查看邀请码：类型、深度/数量/剩余名额、状态、创建者、父码、持有者 |
| `/auth quota <玩家名\|UUID> <最大深度> <最大数量>` | 已认证 OP / 控制台 / RCON（授予新个人根码仅控制台 / RCON） | 提升玩家绑定邀请码的深度/数量上限；玩家没有邀请码时创建并绑定一张个人根码，这一步只能由控制台/RCON 执行 |

登录世界/聊天中，未认证玩家只能执行 `invite`、`login`、`set` 这几个命令名；其他命令（**包括 `/auth`、`/hub`**）都会被拦截并提示“请先完成认证”。

### 邀请码规则（重要）

- 一张码被兑换后永久绑定该 UUID；不能被其他玩家再次兑换，也不能被持有者自己再次兑换（没有凭据时的“恢复上次未完成认证”例外）。
- 持有者的邀请能力来自其兑换的码：`剩余额度` 是还能创建的子孙码总数；`深度` 是这份邀请关系还能往下传的层数。管理员 `/auth` 放行的玩家默认没有邀请额度，且已获得凭据后不能再兑换邀请码；需要额度时由管理员用 `/auth quota <玩家> <深度> <数量>` 另行授予（会给该玩家创建并绑定一张个人根码）。**根邀请码只能由服务器控制台/RCON 创建**：无论是 `/auth root`，还是 `/auth quota` 给无码玩家授予个人根码，游戏内 OP 执行都不会生效（会提示只能由控制台/RCON 创建）；游戏内 OP 仍可提升已有邀请码的额度。管理员如需代某位玩家创建子码（该玩家不在线也可），在控制台/RCON 执行 `/invite-as <玩家名|UUID> <深度> <数量>`，效果等同该玩家自己执行 `/invite create`。
- **名额按整棵子树递归扣减**：创建任意一张子码时，创建者绑定的码以及它的父码、祖父码……直到根码，链上每张码各消耗 1 个名额；只要任意一张上级码的 `remaining` 为 0 就不能创建（会提示是哪张上级码名额用完）。`剩余额度 = 数量上限 − 当前未撤销的全部子孙码数`（所有层级合计）。兑换子码本身不扣名额。
- 创建子码时：`0 ≤ 子深度 ≤ 父码深度−1`，`0 ≤ 子数量 ≤ 父码数量`。数量为 0 或深度为 0 的码仍可用于绑定/进服，但持有者不能再创建子码。`/invite create` 不带参数等价于 `/invite create 0 0`；只给一个参数（缺数量）仍是语法错误。
- 撤销只允许针对自己创建、尚未被兑换的码；撤销后整条上级码链（父码直到根码）的剩余额度各 +1。
- 邀请码格式为 12 位（字符表去掉了 `I/O/0/1`），展示为 `XXXX-XXXX-XXXX`，约 60 bit 随机性。创建者、父码、兑换者和额度都会落盘。
- **聊天里的邀请码可点击复制**：`/invite create`、`/invite list`、`/invite`、`/invite revoke`、`/auth root`、`/auth info`、`/auth code`、`/auth quota` 等提示中的邀请码显示为青色下划线，鼠标悬停提示“点击复制邀请码”，点击即把带连字符的展示格式复制到剪贴板（`/invite` 与对话框都接受带连字符的码）。点击复制用的是原版聊天组件自带的 `CopyToClipboard` 点击事件、随服务端消息下发，**玩家不需要安装本 mod 的客户端部分**；控制台/RCON 输出仍是同样的纯文本（无法点击）。

## 认证流程

### 装了客户端（SMPAuth 在客户端加载）

1. `JOIN` 后玩家立刻被记录原位置并跨组传送到 `smpauth:login`；期间伤害、方块/实体/物品交互、聊天、非白名单命令全部被拦截。
2. 服务端检测到玩家已绑定客户端密钥后，发送 `smpauth:challenge`（一次性 32 字节 nonce + 服务端侧玩家 UUID）。
3. 客户端用本地缓存的密钥计算 `HMAC-SHA256(key, nonce || '|' || uuid 的 UTF-8)` 并回传 `smpauth:proof`。
4. 服务端常量时间比较；通过后认证完成，传回原位置。密钥不匹配/无缓存时回退到密码（若有），否则等待管理员放行。
5. 新密钥通过 `smpauth:key` 下发；客户端写入缓存后回 `smpauth:key_ack`，服务端才把密钥写进档案并放行（超时 10 秒则改为要求设置密码）。

> 客户端密钥缓存按 `服务器地址|服务端侧玩家UUID` 存储。这条 UUID 由服务端在挑战里下发，
> **不是**客户端启动器里的本地 UUID —— 离线模式服务器上两者通常不同。
> 因此请使用同一个服务器地址连接；换了地址（如 `localhost` 与 `127.0.0.1`）会认不出缓存，需要密码或管理员放行。

### 没装客户端（原版/仅 Fabric API 客户端）

1. 进服后自动看到原版 Dialog：输入邀请码；如果账号已设置密码则显示密码框。
2. 邀请码通过后若没有客户端，弹出“设置密码”对话框（也可 ESC 后用 `/set <密码>`）。设置完成即认证并回原位。
3. 以后每次进服都会弹出密码框（或 `/login <密码>`）。密码错误会重新弹框并累计失败次数，5 次失败后锁定 60 秒；两次尝试至少间隔 0.5 秒。

### 管理员放行 `/auth [玩家]`

- 目标必须在线。若目标装了客户端：生成并下发**新的**客户端密钥（旧密钥作废），等客户端回执后放行；同时记下 `approvedBy`。
- 若目标没装客户端：已有密码则直接放行；没有密码则要求先设置密码。
- 如果目标还在跨组传送途中，批准会排队，等其进入登录世界后自动执行。
- 已经认证的玩家再次被 `/auth` 不会重复下发（提示已通过认证）。

### 管理员查看状态与调整额度

以下命令同样只能由**已认证的 OP 玩家、服务器控制台或 RCON**执行；未认证玩家（包括 OP）不能使用。
其中 `/auth root`（以及 `/auth quota` 给没有邀请码的玩家授予个人根码）**只能由服务器控制台或 RCON 执行**：
命令是否来自控制台/RCON 按命令源栈的原始来源类型判断，游戏内玩家（包括 OP、`/execute as` 改实体）和命令方块都会被拒绝。
控制台/RCON 的判定仅限服务器控制台（`MinecraftServer`）与 RCON（`RconConsoleSource`）。

- `/auth info <玩家名|UUID>`：查看认证相关状态。只显示“客户端密钥/密码是否已设置”，不会输出密钥或哈希；同一个名字若同时存在历史正版/离线档案，会列出多条，建议用 UUID 精确查询。包含：在线状态与未认证阶段、凭据、`premium` 标记、绑定邀请码及其额度、`approvedBy`、首次出现/首次认证/最近认证时间。
- `/auth code <邀请码>`：查看指定邀请码的类型、深度上限/数量上限/剩余名额、状态（未使用/已被绑定/已撤销）、创建者、父码、持有者和时间。
- `/auth quota <玩家名|UUID> <最大深度> <最大数量>`：
  - 设置的是**新的绝对上限**，只允许提升，不能降低，也不能与当前相同；玩家可以离线。
  - 上升的数量上限按差值补充 `remaining`：已有子码占用的名额不变。例如原上限深度 3/数量 2、已创建 1 张子码（剩余 1），调到深度 5/数量 4 后剩余 3。
  - 只影响该玩家**以后**创建的子码；已经发出的子码各自的深度/数量上限不会追溯修改，上级码的剩余名额也不受影响。
  - 玩家没有绑定邀请码（如被 `/auth` 放行）时，会创建一张归该玩家所有的**个人根邀请码**并直接绑定，额度为这次指定的深度/数量，之后该玩家即可用 `/invite create` 邀请。**这一步创建的是根邀请码，只能由服务器控制台/RCON 执行**；游戏内 OP 执行会被拒绝并提示原因。
  - 深度范围 `0~32`、数量范围 `0~1000`（与根码限制一致）。同名多档案时需改用 UUID。
  - 示例：`/auth quota Alice 4 3`。

### 正版记录

`premium` 在玩家第一次成功认证时写入一次，之后不再改写。`config/smpauth/settings.properties` 里
`premium-check=false` 时完全跳过下面的判定，`premium` 固定写 `false`（纯离线服务器用；默认 `true`）。
开关为 `true` 时按 `VerifiedAccountCheck` 判定：

1. 服务端 `usesAuthentication()` 为 true（原版在线模式）→ `true`。
2. 否则，玩家 UUID **不等于**按名字计算的离线 UUID（`UUID.nameUUIDFromBytes("OfflinePlayer:" + name)`，
   即原版 `UUIDUtil.createOfflinePlayerUUID`）→ `true`。这覆盖 ZstdNet 内置正版验证、Velocity/BungeeCord
   转发真实 UUID、Yggdrasil 等情况：这些场景下后端虽然是离线模式，但正版/受信档案带的是真实 Mojang UUID（v4），
   而离线身份（包括 ZstdNet 的 lenient 回落和“改用离线身份进入”）拿到的是离线 UUID（v3）。
3. 其余情况 → `false`。

> 说明：旧版本（1.0.0）只看 `usesAuthentication()`，在 ZstdNet 下会把正版玩家误记为 `false`；1.0.1 已修正。
> 该字段只在首次认证时写入，已存在的档案不会被回溯修改。

### 与 ZstdNet 内置正版验证共存（重要）

ZstdNet（`zstdnet-server.properties` 的 `premium_verification=auto`）在服务器启动后会把后端
`server.setUsesAuthentication(false)`，然后用登录阶段的 `zstdnet:auth` 自定义查询向客户端要
Mojang `joinServer` 证明；验证通过则把登录档案换成真实正版 UUID，验证不通过按
`premium_verification_mode` / `premium_uuid_guard` 处理。

- **ZstdNet 的 `ZN-A0x`（如 `ZN-A04`）断开提示不是 SMPAuth 发出的**：它发生在登录阶段，
  早于 Fabric 触发 `QUERY_START` 和 SMPAuth 的 `JOIN`，此时 SMPAuth 还没有看到这个玩家。
  `ZN-A04` 的意思是：该名字以前正版验证通过过（记录在 `config/zstdnet-premium-players.properties`），
  但本次 `https://sessionserver.mojang.com` 的 `hasJoined` 返回 204（session not confirmed），
  ZstdNet 为防止离线身份加载不到正版 UUID 的存档而拒绝。
- 常见原因：客户端没装/没加载 ZstdNet 客户端（无法回应 `zstdnet:auth` 查询）、启动器会话过期/以离线方式启动、
  用了别的账号或冒用该名字。处理：用支持 ZstdNet 内置验证的客户端并重新登录启动器；
  若确定要用离线身份，在断开界面点 ZstdNet 的“改用离线身份进入”（会删除该名字的保护条目、发离线 UUID），
  或由管理员删除 `config/zstdnet-premium-players.properties` 中对应条目。
- **没装 ZstdNet 客户端 = 无法正版登录（独立服内置验证模式的固有限制）**：ZstdNet 的内置验证靠客户端回应
  `zstdnet:auth` 登录查询并调用 Mojang `joinServer`；未装 ZstdNet 的客户端答不上来，ZstdNet 不会退回原版
  加密登录，而是按 `premium_verification_mode` 处理（`strict` → `ZN-A03` 拒绝；`lenient` → 以**离线 UUID**进服）。
  也就是说 vanilla 客户端可以进服，但不是“正版身份”。这是 ZstdNet 的设计取舍（它为了保证压缩而不开 AES 加密），
  SMPAuth 无法在它之后补救。需要“未装 ZstdNet 也能正版登录”时只有改架构：用 Velocity 在线模式代理 +
  ZstdNet Velocity 插件（vanilla 客户端走 Velocity 常规正版验证，ZstdNet 客户端走内置验证），或关闭
  ZstdNet 的内置验证/压缩（后者会失去压缩收益），或修改 ZstdNet 源码让 raw 连接走原版在线验证。
- **SMPAuth 身份按 UUID 绑定**：玩家“改用离线身份进入”后会得到另一个（离线）UUID，在 SMPAuth 看来是新身份，
  需要重新用邀请码或管理员 `/auth` 放行；原来的正版 UUID 档案（密钥/密码/邀请额度）不会转移，
  这正是“阻止使用他人账号进入”的预期行为。同一玩家若有时用 ZstdNet 客户端（正版 UUID）、有时不用（离线 UUID），
  两份身份在 SMPAuth 里也互相独立。
- 在 ZstdNet 内置验证下，`premium` 的判定由上面的 `VerifiedAccountCheck` 处理（见“正版记录”）。

### 纯离线运行（关闭 ZstdNet / SMPAuth 的正版相关功能）

如果想让服务器纯离线运行（所有人按名字派生的离线 UUID 进服，不做 Mojang 正版验证）：

1. `server.properties`：`online-mode=false`。
2. `config/zstdnet-server.properties`：`premium_verification=off`（不用内置正版验证）。
   `premium_uuid_guard` / `premium_verification_mode` 随之不再生效；保留 `raw_client_fallback=true` 允许没装 ZstdNet 的客户端进服。
   旧的正版名单 `config/zstdnet-premium-players.properties` 在关闭后不再使用（以后重新开启正版验证会再次生效；不想保留可删除）。
3. SMPAuth：`config/smpauth/settings.properties` 写 `premium-check=false`（不进行正版判定，首次认证的 `premium` 固定为 `false`）。
   SMPAuth 的邀请码/客户端密钥/密码认证与登录世界隔离照常工作。

重启后：所有玩家都是离线身份；ZstdNet 客户端仍有压缩，未装 ZstdNet 的客户端也能进（raw 透传）；输入不会再有
`ZN-A0x`、`zstdnet:auth` 查询或 `premium_uuid_guard` 拦截。

> ⚠️ **切换为纯离线会改变每个人（原本正版进服的玩家）的 UUID**：Mojang 正版 UUID（如 `ExamplePlayer` 的
> `00000000-0000-4000-8000-000000000001`）→ 名字派生的离线 UUID（`ExamplePlayer` → `045e329b-7e5d-37f5-95d4-8529d6698dbb`）。
> 原正版 UUID 下的背包/位置/进度/统计、SMPAuth 档案、LuckPerms/领地等按 UUID 存的数据都不会被离线 UUID 加载，
> 表现如同新号。切换前需要迁移这些数据（把 `world/players/data|stats|advancements|mc-worlds` 等目录里的
> 正版 UUID 文件复制/改名为离线 UUID 文件，迁移 `config/smpauth/data.json` 的 UUID 键等），或者接受开新档。
> 反向切换（离线→正版）同理。
>
> 纯离线时“阻止他人用同名账号进入”完全依赖 SMPAuth（邀请码 + 客户端密钥/密码），请妥善保管根邀请码与
> `config/smpauth/data.json`。

## 登录世界与原位置

- 世界组 `smpauth:login`、世界 `smpauth:login` 由 mod 在服务器启动时用 Worlds API 创建（超平坦）；世界组被设置为默认冒险模式并强制生效。
- 进入登录组时，Worlds 给玩家加载登录组的玩家档案（空物品栏、无进度），原组的物品栏/位置/经验等保留在原组档案里。
- 跨组传送前，mod 把原组、维度、坐标、朝向记在玩家档案的 `home*` 字段里；认证成功后按这些字段构造传送，回到进入登录世界前的位置。
- 回到原组并稳定后清除 `home*` 字段。如果原世界/世界组已不可用（被删、未加载或组已变化），会退回到主世界出生点并提示玩家。
- 若未认证玩家在登录世界掉线，下次进服仍会留在登录世界继续认证（不会回到原世界活动）。
- 待认证玩家在登录世界无法受到伤害/使用物品/与方块和实体交互/聊天/执行白名单外的命令；冒险模式为世界组规则 + 每 tick 兜底。

## 数据文件

| 文件 | 位置 | 内容 |
|---|---|---|
| 服务端认证数据 | 服务器目录 `config/smpauth/data.json` | 玩家档案（UUID、名字、正版标记、客户端密钥、密码哈希、绑定的邀请码、管理员、原位置等）与邀请码表 |
| 客户端密钥缓存 | 客户端 `config/smpauth/client-keys.json` | `服务器地址|服务端玩家UUID` → Base64 密钥 |
| 服务端设置 | 服务器 `config/smpauth/settings.properties` | `premium-check=true/false`：是否进行正版判定（默认 true；纯离线设为 false）；`hub-world=<维度id>`：`/hub` 的目标世界（默认 `minecraft:overworld`，传送到该世界出生点） |

- 写入使用临时文件 + 原子替换；POSIX 环境会把权限设为 `rw-------`。数据文件损坏时会先改名为 `data.json.corrupt-<时间戳>` 留档，再以空库启动（所有人都需要邀请码/管理员放行，不会因此放行未授权玩家）。
- **注意**：服务端的 `clientKey` 是明文保存的（挑战-响应验证需要服务端持有密钥）；请像保护服务器配置/密钥一样保护 `data.json`。客户端缓存同样是本地文件，拿到该文件的人可以冒用这台客户端。
- 档案/邀请码结构用 Gson 序列化，字段名见 `PlayerRecord` / `InviteCode`。
- `data.json` 带格式版本 `version`（当前为 2）。版本 1 只在创建直接子码时扣父码名额；升级后首次加载会自动迁移：按现有邀请码树把每张码的 `remaining` 重算为 `maxCount − 现存未撤销的子孙码总数`（旧数据中已用超的钳到 0），然后写回 `version: 2`。无需手工改文件。

## 安全设计要点

- **认证状态绑定 TCP 连接**（`net.minecraft.network.Connection`），而不是只绑定 UUID：同一 UUID 的新连接不会继承旧连接的认证；跨世界组切换复用同一连接，状态保持。世界切换经过配置阶段时若断开，也会清理认证/会话。
- **登录阶段拦截重复 ID**：自定义 Mixin 在 `ServerLoginPacketListenerImpl.verifyLoginAndFinishConnectionSetup` 头部检查；若同 UUID 或同名的玩家仍在另一条连接上（包括正处于世界切换配置阶段的玩家），踢掉新连接并取消登录，旧玩家不受影响。
- **挑战-响应**：一次性 32 字节 nonce，证明绑定服务端侧玩家 UUID，常量时间比较；服务端密钥 256 bit，60 秒挑战超时。
- **密码**：PBKDF2-HMAC-SHA256，210,000 次迭代，16 字节随机盐；常量时间比较；6~64 位可见 ASCII，不能含空格/引号/反斜杠（对话框文本输入经 NBT 转义并代入聊天命令，这个限制能保证密码原样到达服务端）。**原版对话框的密码输入框是明文显示，不会打码。**
- **速率限制**：邀请码/密码尝试间隔 ≥ 0.5 秒；连续 5 次失败锁定 60 秒。邀请码本身约 60 bit 随机。
- **输入通道**：原版 Dialog 的“确定”按钮通过 `dynamic/run_command` 模板把输入框内容代入 `invite $(code)` / `login $(password)` / `set $(password)`；对话框允许 ESC 或“改用命令”关闭，以便用聊天命令。命令在服务端聊天命令处理器中还会再次校验状态（例如只有处于“设置密码”阶段的人才能用 `/set` 完成认证）。
- **管理员命令门禁**：`/auth` 需要 OP 权限（MANAGE），**且调用者必须是已认证玩家或控制台/RCON**；未认证玩家即使有 OP 权限也会在命令门禁和处理器两层被拒绝，不能自己 `/auth` 自己。首次引导只能由控制台/RCON 执行 `/auth root ...` 或 `/auth <玩家>`。
- **未认证期间的隔离**：伤害事件返回 false；聊天事件取消；方块/物品/实体交互返回 `FAIL`；白名单之外的命令在 `ServerGamePacketListenerImpl.handleChatCommand`/`handleSignedChatCommand` 头部被取消。15 分钟未完成认证会被断开连接。
- **客户端只处理自己连接的服务器**：客户端只对 `Minecraft.getCurrentServer().ip` 对应的缓存密钥做挑战应答；换服务器不会泄露证明。服务器不能通过本 mod 让客户端输出密钥（只有 `smpauth:key` 下发会写入缓存，且只会在玩家主动认证成功/管理员放行后发送）。

## 协议（自定义载荷）

| 方向 | 载荷 | 字段 |
|---|---|---|
| S2C | `smpauth:challenge` | `nonce`（Base64，32 字节）、`playerUuid`（服务端侧 UUID 字符串） |
| C2S | `smpauth:proof` | `mac`（Base64；`HMAC-SHA256(key, nonce||'|'||uuid)`） |
| C2S | `smpauth:unavailable` | `protocolVersion`（当前为 1；客户端没有该服的缓存密钥或无法计算时发送） |
| S2C | `smpauth:key` | `issueId`（长整型）、`key`（Base64 32 字节）、`playerUuid` |
| C2S | `smpauth:key_ack` | `issueId`（与收到的密钥载荷一致才被接受） |

载荷在 `SMPAuth` 主入口注册（客户端与服务端都需要注册类型）；客户端接收器只在客户端入口注册。连接握手通道由 Fabric API 维护（世界切换的配置阶段会自动重配通道）。

## 构建与测试

```powershell
$env:JAVA_HOME='D:\Java\jdk-25.0.4.1+1'
$env:GRADLE_USER_HOME='D:\Gradle\home'
cd D:\COSMOS\SMP\mods\SMPAuth
.\gradlew.bat build               # 产物 build/libs/SMPAuth-1.5.0.jar
.\gradlew.bat test                # 单元测试（邀请码树/密码/哈希/持久化）
.\gradlew.bat deployToTestServer  # 复制到 server/26.4-fabric-localtest/mods（显式执行）
```

- `build` 不会自动部署到任何服务器。
- 26.4 踩坑：命令参数必须使用 `net.minecraft.commands.arguments.IntegerArgument` / `StringArgument`（Brigadier 自带的 `IntegerArgumentType`/`StringArgumentType` 会被 Fabric 参数校验以 “Invalid argument type” 拒绝）；权限校验用 `PermissionCheck.Require(Permissions.COMMANDS_GAMEMASTER)` + `PermissionProviderCheck`。
- 源码参考（反编译）在 `.cache/mc264-src`（不提交）。

### 已验证

- `gradlew test`：邀请码生成/归一化、密码哈希与校验、HMAC 证明、邀请码树额度/深度/撤销/恢复、持久化、损坏文件留档；`VerifiedAccountCheck`（在线模式 / 离线 UUID / 非离线 UUID / 改名 / 空值）；`AuthSettings`（默认开启并生成默认文件 / 关闭 / 无效值回落 / `hub-world` 默认主世界、可配置、无效值回落）；`AuthCommandPolicy`（未认证白名单只含 invite/login/set，`/auth` 及其子命令与 `/hub` 被拒；控制台来源判定仅 `MinecraftServer`/`RconConsoleSource` 返回 true）；`AuthStoreAdminQuotaTest`（提升已有码的深度/数量与剩余名额、不得降低、无邀请码时授予个人码、越界/不存在、重启持久化）；`AuthStoreRecursiveQuotaTest`（沿祖先链逐级扣名额、失败不半扣、撤销沿链返还、子码上限仍受直接父码约束、提额不影响祖先、版本 1 数据迁移重算）；`AuthChatTest`（邀请码片段带 `CopyToClipboard` 点击事件与悬停提示、一条消息多张码都可点击、UUID/小写/超长串/非法字符不被误识别）。
- 独立临时测试服（与本地测试服隔离，端口 25577）+ Minecraft 26.4 客户端实机：
  - 服务端启动、登录世界 `smpauth:login` 创建与复用、组件与 Mixin 正常加载。
  - 未认证 OP 在登录世界输入 `/auth` 被拦截（界面提示“请先完成认证”，`data.json` 无审批/密钥）；随后由 RCON 控制台执行 `/auth root 1 1` 成功创建根码 → 客户端 `/invite <码>` → 自动下发密钥 → 客户端收到并回执 → 数据落盘（`clientKey`、`inviteCode`、`premium=false`）→ 回到原世界。
  - 关闭客户端后重开：仅凭客户端密钥缓存自动通过挑战-响应，无邀请码/密码输入，回到记录的位置。
  - 已认证玩家 `/invite create 1 1` 创建子码，父码剩余额度从 2 减到 1。
  - 无 mod 客户端（仅 Fabric API）：原版对话框输入子邀请码 → 弹出设置密码对话框 → 设置 `abc12345` → 认证成功并回原位；重开后密码对话框 → 输入密码 → 认证成功并回原位。
  - 清除客户端密钥缓存后无密码：等待管理员；RCON 执行 `auth BotA` → 服务端下发新密钥 → 客户端缓存并回执 → 档案中的 `clientKey` 已轮换、`approvedBy=Rcon`、回到原世界。
  - 同一 ID 双开：新连接在登录阶段被拒绝并踢掉新连接，旧连接保持在线（修复前原版会踢掉旧玩家）。
  - RCON `data get entity` 核对隔离效果：待认证时登录世界内玩家 `Inventory=[]`、`playerGameType=2`（冒险）；放行回到原组后恢复 `[diamond×3]`、`playerGameType=0`，坐标回到进入登录世界前的位置。
  - RCON 控制台执行 `/auth info BotA` 输出凭据/绑定码/时间；`/auth code <码>` 输出深度 1/数量 1/剩余 1；`/auth quota BotA 2 3` 后再次查询显示深度 2/数量 3/剩余 3。
- 与 ZstdNet 共存：本地测试服日志确认 `ZN-A04` 发生在 `zstdnet-premium-auth` 登录阶段（`ExamplePlayer` 在 `hasJoined` 返回 204 后被 ZstdNet 断开），此时 SMPAuth 尚未产生该玩家的 `JOIN`/档案；1.0.1 对 `premium` 判定的修正由单元测试覆盖（带 ZstdNet 的完整实机需要真实正版会话，未在临时服复现）。

## 已知限制与注意事项

- 正版标记规则见“正版记录”：后端在线模式、或存在认证层（ZstdNet 内置验证 / 代理转发真实 UUID / Yggdrasil）时记为 true；纯离线服务器为 false。没有认证层的离线登录无法被识别为正版。
- 只支持专用服务端（`EnvType.SERVER`）；单人/LAN 整合服不启用认证逻辑。
- 登录世界是普通永久世界组，管理员仍可通过 Worlds 命令管理；未认证玩家被限制在登录世界，但不会在 Tab 列表里隐藏。
- 密码输入通过原版对话框明文显示；客户端缓存与服务器档案里的密钥为明文存储（见“数据文件”）。
- 玩家换了连接地址、换了客户端机器或清除了缓存且没有密码时，需要管理员 `/auth` 放行（会轮换密钥）。
- 控制台/RCON 也可以执行 `/auth`、`/auth root`、`/auth info`、`/auth code`、`/auth quota`（控制台有权限时）；`/auth` 无参数只能由玩家执行。`/invite-as` 仅控制台/RCON 可用。
- 本 mod 不处理 DDoS、连接层洪水或代理层认证；这些由平台/前置设施负责。
