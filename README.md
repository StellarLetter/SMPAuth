# SMPAuth — 服务器安全认证（Minecraft 26.4 / Fabric + Paper）

SMPAuth 是一套服务端邀请制认证组件，用来阻止未授权玩家进入、阻止他人冒用账号：
玩家进服后留在原位置，未认证期间会被就地拦截（位置冻结、禁止交互/聊天/指令），认证通过后解除；
认证通过后，这个 ID 会与凭据（客户端密钥或密码）永久绑定，以后进服不再需要邀请码。

- 平台：Minecraft 26.4、Java 25
  - **Fabric 模组**：Fabric Loader 0.20.1、Fabric API 0.169.4+26.4，产物 `SMPAuth-1.6.0.jar`
  - **Paper 插件**：Paper 26.4（API 26.4，`api-version: '26.4'`），产物 `SMPAuth-Paper-2.0.2.jar`（插件名 SMPAuth）
- 依赖：
  - Fabric 服务端必须安装 `mc-worlds`（Worlds）2.3.8+26.4（提供邀请码世界组授权范围）；
  - Paper 服务端不依赖 Worlds：多世界由 Multiverse-Core 等插件管理，SMPAuth 自己读取 `settings.properties` 的 `world-groups`（组名 → 世界列表）作为世界组范围；Paper 侧不需要任何额外插件依赖；
  - 客户端不强制安装本 mod；装有 Fabric 客户端 1.6.0 时使用缓存的客户端密钥自动认证，未安装时由服务端用原版 Dialog 让玩家输入邀请码/密码。
- 纯服务端可玩：客户端未安装本 mod 时，服务端会用原版对话框（Dialog）让玩家输入邀请码/密码
- DDoS 防护不在本 mod 范围内（由平台负责）

## 功能对照

| 需求 | 实现 |
|---|---|
| 邀请码树，从根邀请码开始创建 | `/auth root <最大深度> <最大数量> [<世界组,...>]` 创建根码（**仅服务器控制台/RCON 可执行**，游戏内 OP 与命令方块都会被拒绝）；已绑定邀请码的玩家用 `/invite create <深度> <数量> [<世界组,...>]` 创建子码（不带参数时按 `0 0` 创建）；控制台/RCON 可用 `/invite-as <玩家> <深度> <数量> [<世界组,...>]` 代玩家创建子码（等效于该玩家执行 `/invite create`） |
| **可复用邀请码**：一张码可兑换多次 | `/invite multiple [<深度> <数量> <次数> [<世界组,...>]]` 生成可复用码（次数 0 = 不限）；每次兑换自动生成 `前缀#1`、`前缀#2`… 的序号子码，兑换者绑定各自序号，拥有同样的邀请额度（深度/数量）与世界组范围；可复用码也可由控制台用 `/auth multiple <深度> <数量> <次数> [<世界组,...>]` 创建，或 `/invite-multiple-as <玩家> <深度> <数量> <次数> [<世界组,...>]` 代玩家创建 |
| **邀请码权限范围（世界组）** | 每张码可带世界组范围（不带 = 全部）：`/invite create … <世界组,...>`、`/auth root … <世界组,...>`、`/invite multiple … <世界组,...>`，或 `/auth holdup <邀请码> <世界组,...>` 修改已有码（`all` = 全部）。兑换后该玩家只能待在这些世界组：原位置不在范围内则认证后送到范围内第一个组的出生点；之后每个 tick 检查，进入范围外的世界组（传送、传送门、指令等任何方式）会被立刻送回 |
| 最大深度/最大数量，任意为 0 即不可继续邀请 | 码的 `maxDepth` 是“还能往下传几层”，`maxCount` 是“持有者最多能直接创建多少张子码”；任一为 0 时持有者不能再创建子码。子码深度 ≤ 父码深度−1，子码数量 ≤ 父码数量 |
| 进服先输入邀请码，绑定该 ID | 新玩家进服后就地拦截（留在原位置）并通过对话框或 `/invite <码>` 输入邀请码；验证通过即与 UUID 永久绑定 |
| 首次连接生成随机密钥缓存在客户端 | 客户端在线时，邀请码通过或管理员放行后服务端生成 32 字节随机密钥（256 bit），通过自定义载荷下发；Paper 的密码登录成功后也会补发。客户端存到 `config/smpauth/client-keys.json` 并回执，回执后才算生效（Fabric 与 Paper 服务端共用同一份客户端缓存格式） |
| 正版玩家额外记录为正版（仅第一次） | 首次成功认证时把 `premium` 写入档案，之后不再修改。判定：后端在线模式直接为 true；后端被 ZstdNet/代理切成离线时，玩家 UUID 不等于按名字算出的离线 UUID（即来自认证层的真实 UUID）也算 true |
| 首次登录没装客户端则要求设置密码，后续先输入密码 | 未检测到客户端时，邀请码/管理员放行通过后弹出“设置密码”对话框；以后进服弹出密码对话框或用 `/login <密码>`。密码为 PBKDF2-HMAC-SHA256（210,000 次迭代、随机 16 字节盐） |
| 管理员 `/auth [玩家]` 放行，有客户端则自动拿到密钥缓存 | 已认证的 OP 或服务器控制台/RCON 可用 `/auth <玩家>`（`/auth` 对自己已无引导作用）；在线且装了本 mod 客户端时自动下发新密钥并等待客户端回执；无客户端时要求设置密码（已有密码则直接放行）。**未认证玩家（包括 OP）不能使用任何 `/auth` 命令** |
| 登录后可 `/set` 设置密码 | `/set <密码>`：已认证玩家设置/修改密码；待设置密码的玩家用它完成认证 |
| 登录后可 `/hub` 传送回大厅世界 | `/hub`：已认证玩家（不需要任何权限/OP）被传送到服务端设置 `settings.properties` 中 `hub-world` 指定的世界出生点（Fabric：维度 id，默认 `minecraft:overworld`；Paper：Bukkit 世界名，默认 `world`） |
| 禁止与在线玩家相同的 ID 登录 | 在**原版/Paper 踢掉旧玩家之前**检查 UUID/名字；若旧玩家仍在线则拒绝新连接并踢掉新连接。旧玩家保持在线（Fabric 用登录阶段 Mixin；Paper 用 PlayerLoginEvent） |
| 未认证时就地拦截（不传送） | 玩家原地冻结（Fabric 每 tick 钉回位置、丢弃移动包；Paper 取消移动/传送事件并定时回拉），伤害/交互/聊天/动作包/非白名单命令全部拦截；Fabric 登录阶段本地密钥验签通过则直接放行，Paper 在进服后（PLAY 阶段）挑战通过则直接放行，否则走密码/邀请码/管理员放行 |

## 安装

### Fabric 服务端（`SMPAuth-1.6.0.jar`）

1. 服务端 `mods/` 放入：Fabric API、`worlds-2.3.8+26.4.jar`、`SMPAuth-<版本>.jar`（缺 Worlds 时 mod 会拒绝所有玩家进入并在日志报错，不会无保护地开放）。
2. 想让玩家自动免邀请码登录，把 `SMPAuth-<版本>.jar` 也放进玩家的 `mods/`（推荐；Fabric 客户端 1.6.0 同时支持 Fabric 与 Paper 服务端）。不装的玩家仍可通过邀请码/密码进服。
3. 启动服务器。首次启动会在 `config/smpauth/data.json` 创建数据文件。

### Paper 服务端（`SMPAuth-Paper-2.0.2.jar`）

1. 运行 Paper 26.4（Java 25）。把 `SMPAuth-Paper-2.0.2.jar` 放进服务端 `plugins/`。不需要 Worlds；如需多世界，请自行安装 Multiverse-Core 等世界管理插件。
2. 启动一次服务器生成 `plugins/SMPAuth/settings.properties`，按需配置：
   - `premium-check=true/false`（与 Fabric 语义相同，默认 true；纯离线服务器设为 false）；
   - `hub-world=world`（`/hub` 目标世界的 **Bukkit 世界名**，默认 `world`）；
   - `world-groups=default=world,world_nether,world_the_end`（世界组 → 世界名列表：分号分隔多个组，组内逗号分隔世界名；组名不带命名空间时按 `minecraft:` 处理，与邀请码的 `allowedGroups` 对应；未列出的世界视为独立的 `minecraft:<世界名>` 组）。例如：
     ```
     world-groups=default=world,world_nether,world_the_end;manhunt:game=game_world,game_nether
     ```
   修改设置后重启服务器生效。
3. 认证数据与设置都在 `plugins/SMPAuth/`（`data.json` 兼容 Fabric 的 version 3 格式，字段与邀请码语义完全相同，可把 Fabric 的 `config/smpauth/data.json` 复制过来使用；客户端密钥缓存同样通用）。
4. 玩家客户端安装同一份 Fabric 客户端模组 1.6.0 即可自动认证；未安装的玩家使用原版 Dialog / 命令。

## 首次启用（管理员引导）

**未认证玩家（包括 OP）一律不能使用 `/auth`**；首次引导必须在**服务器控制台**（或 RCON）完成。

1. 启动服务器后，在控制台/RCON 执行 `/auth root <深度> <数量>`（例如 `/auth root 3 2`）创建根邀请码。
   控制台命令不需要先认证；把输出的码发给要邀请的玩家。**根邀请码只能由控制台/RCON 创建**，游戏内 OP 执行 `/auth root` 会被拒绝。
2. 玩家进服后留在原位置（就地拦截）并看到邀请码对话框；按 **ESC** 或点底部“改用命令”关闭后输入 `/invite <码>`，或直接在对话框里输入。
3. 管理员自己的账号也需要像普通玩家一样用邀请码（或由另一名管理员/控制台执行 `/auth <管理员名>` 放行）；不能自己 `/auth` 自己。
4. 之后被邀请的玩家登录后输入 `/invite create <深度> <数量>` 创建子码继续邀请；已认证的 OP 也可以用 `/auth <玩家名>` 放行在线玩家。

> 未认证玩家只能执行 `invite`、`login`、`set` 三类命令（处理器里还有状态校验）；`/auth` 不在其中，即使是 OP 也会被拦截并提示“请先完成认证”。需要引导时请使用控制台/RCON。

## 命令

| 命令 | 可用者 | 说明 |
|---|---|---|
| `/invite <邀请码>` | 未认证玩家 | 兑换邀请码（可带或不带连字符，大小写不敏感） |
| `/invite` | 任意 | 查看自己绑定的邀请码和剩余邀请额度 |
| `/invite create [<深度> <数量>]` | 已认证且绑定了邀请码的玩家 | 创建子码；深度 ≤ 自己的码深度−1，数量 ≤ 自己的码数量上限；创建时自己和整条上级码链各扣 1 个名额；**不带任何参数时按深度 0、数量 0 创建**（该码仍可用来绑定/进服，但持有者不能再邀请） |
| `/invite multiple [<深度> <数量> <次数> [<世界组,...>]]` | 已认证且绑定了邀请码的玩家 | 创建**可复用**邀请码：沿祖先链扣 1 个名额；每次兑换生成 `前缀#1`、`前缀#2`… 的子码，兑换者获得与深度/数量相同的额度与世界组范围；`次数` 为 0 表示不限；不带参数按 `0 0 0` 创建 |
| `/invite list` | 同上 | 列出自己创建的邀请码（含状态、剩余额度、可复用码的序号子码） |
| `/invite revoke <邀请码>` | 同上 | 撤销自己创建且尚未被兑换的子码，归还整条上级码链的名额 |
| `/invite-as <玩家名\|UUID> [<深度> <数量> [<世界组,...>]]` | 仅控制台 / RCON | **等效于该玩家自己执行 `/invite create [<深度> <数量>]`**：按该玩家的邀请码额度创建子码，创建者/父码记为该玩家，同样沿祖先链扣名额；不带深度/数量时按 `0 0` 创建。目标在线时必须已完成认证，离线时必须是有认证凭据（完成过认证）的档案；同名多档案需用 UUID。游戏内 OP 与命令方块会被拒绝 |
| `/invite-multiple-as <玩家名\|UUID> [<深度> <数量> <次数> [<世界组,...>]]` | 仅控制台 / RCON | 等效于该玩家执行 `/invite multiple …`：代玩家创建可复用邀请码。目标在线时必须已认证，离线时必须有认证凭据；同名多档案需用 UUID |
| `/login <密码>` | 未认证玩家 | 用密码登录（聊天命令兜底；装了客户端的玩家正常会自动认证） |
| `/set <密码>` | 已认证玩家 / 待设置密码的玩家 | 设置或更新密码；首位玩家第一次没装客户端时用它完成认证 |
| `/hub` | 已认证玩家（无需权限） | 传送到配置的大厅世界出生点（`hub-world`，默认 `minecraft:overworld`）；未认证玩家仍会被拦截并提示“请先完成认证” |
| `/auth` | 已认证 OP（对自己已是认证状态，仅提示已认证） | 自我放行仅对已认证账号无实际作用；未认证时不可用 |
| `/auth <玩家>` | 已认证 OP / 控制台 / RCON | 放行指定在线玩家 |
| `/auth root <深度> <数量> [<世界组,...>]` | 控制台 / RCON | 创建根邀请码（可创建多张；世界组省略 = 全部）；游戏内 OP 与命令方块都会被拒绝 |
| `/auth multiple <深度> <数量> <次数> [<世界组,...>]` | 控制台 / RCON | 创建可复用根邀请码（次数 0 = 不限） |
| `/auth holdup <邀请码> <世界组,...>` | 已认证 OP / 控制台 / RCON | 修改某张码（或可复用码本体）的世界组权限范围；`all` 表示全部。对该码及其序号子码的持有者立即生效 |
| `/auth area <玩家名\|UUID> <世界组,...\|all>` | 已认证 OP / 控制台 / RCON | 修改一个玩家所在邀请码的世界组范围（可给有限制范围的玩家授予 `all` 全部权限）；同一邀请码下的其他序号持有者一并生效 |
| `/auth info <玩家名\|UUID>` | 已认证 OP / 控制台 / RCON | 查看玩家认证档案：在线认证阶段、凭据有无、正版标记、绑定邀请码/额度、放行人与时间 |
| `/auth code <邀请码>` | 已认证 OP / 控制台 / RCON | 查看邀请码：类型（普通/根/可复用/序号子码）、深度/数量/剩余名额、世界组范围、状态、创建者、父码、持有者；可复用码还会列出已生成的序号子码 |
| `/auth quota <玩家名\|UUID> <最大深度> <最大数量>` | 已认证 OP / 控制台 / RCON（授予新个人根码仅控制台 / RCON） | 提升玩家绑定邀请码的深度/数量上限；玩家没有邀请码时创建并绑定一张个人根码，这一步只能由控制台/RCON 执行 |

未认证期间（玩家留在原位置），只能执行 `invite`、`login`、`set` 这几个命令名；其他命令（**包括 `/auth`、`/hub`**）都会被拦截并提示“请先完成认证”。

- 命令名按根命令判断（去掉前导斜杠后的第一个词）；`/minecraft:invite` 这类带命名空间的写法不在白名单内。
- Fabric 的“控制台/RCON”指 `MinecraftServer` 与 `RconConsoleSource`；Paper 指 Bukkit 的 `ConsoleCommandSender`（服务器控制台）与 `RemoteConsoleCommandSender`（RCON）。Paper 中玩家、命令方块和其他命令发送者执行 `/auth`、`/invite-as`、`/invite-multiple-as` 会被拒绝（`/auth root` 与给无码玩家的 `/auth quota` 还要求控制台/RCON）。

### 邀请码规则（重要）

- 一张码被兑换后永久绑定该 UUID；不能被其他玩家再次兑换，也不能被持有者自己再次兑换（没有凭据时的“恢复上次未完成认证”例外）。
- 持有者的邀请能力来自其兑换的码：`剩余额度` 是还能创建的子孙码总数；`深度` 是这份邀请关系还能往下传的层数。管理员 `/auth` 放行的玩家默认没有邀请额度，且已获得凭据后不能再兑换邀请码；需要额度时由管理员用 `/auth quota <玩家> <深度> <数量>` 另行授予（会给该玩家创建并绑定一张个人根码）。**根邀请码只能由服务器控制台/RCON 创建**：无论是 `/auth root`，还是 `/auth quota` 给无码玩家授予个人根码，游戏内 OP 执行都不会生效（会提示只能由控制台/RCON 创建）；游戏内 OP 仍可提升已有邀请码的额度。管理员如需代某位玩家创建子码（该玩家不在线也可），在控制台/RCON 执行 `/invite-as <玩家名|UUID> <深度> <数量>`，效果等同该玩家自己执行 `/invite create`。
- **名额按整棵子树递归扣减**：创建任意一张子码时，创建者绑定的码以及它的父码、祖父码……直到根码，链上每张码各消耗 1 个名额；只要任意一张上级码的 `remaining` 为 0 就不能创建（会提示是哪张上级码名额用完）。`剩余额度 = 数量上限 − 当前未撤销的全部子孙码数`（所有层级合计）。兑换子码本身不扣名额。
- 创建子码时：`0 ≤ 子深度 ≤ 父码深度−1`，`0 ≤ 子数量 ≤ 父码数量`。数量为 0 或深度为 0 的码仍可用于绑定/进服，但持有者不能再创建子码。`/invite create` 不带参数等价于 `/invite create 0 0`；只给一个参数（缺数量）仍是语法错误。
- **可复用邀请码**：`/invite multiple`（或 `/auth multiple`、`/invite-multiple-as`）创建一张可兑换多次的码。兑换时每次生成 `前缀#N` 的**序号子码**（N 从 1 开始递增、永不重复），兑换者绑定的是自己的序号子码；序号子码继承可复用码的深度/数量额度与世界组范围，可正常再创建子码（同样沿链扣额度）。创建可复用码时沿创建者祖先链扣 1 个名额（和创建普通子码一样）；兑换本身不再扣可复用码的 `remaining`（由上限控制次数）。次数上限到了或可复用码被撤销后不能再兑换；撤销可复用码会保留已被使用的序号子码（已认证玩家不受影响）。撤销可复用码 = `/invite revoke <可复用码>`；序号子码不能单独撤销。
- **世界组权限范围**：每张码可带一组允许的世界组（逗号分隔，形如 `manhunt:game,default`；不带命名空间时补 `minecraft:`；`all` 或不写 = 全部）。子码只能在父码范围内继续收窄，不能放大。玩家只能待在其绑定码（序号子码则看可复用父码）范围内：认证后若原位置不在范围内，会被送到范围内第一个世界组的出生点；之后定期检查（Fabric 每 tick，Paper 每 5 tick 并在切换世界时立即检查），任何方式进入范围外的世界组都会被立刻送回（已认证玩家都无法绕过）；范围内没有任何可用世界组时留在原地并提示联系管理员。管理员可用 `/auth holdup <码> <世界组,...>`、`/auth area <玩家> <世界组,...|all>` 调整。
  - Fabric 的世界组由 mc-worlds 定义（如 `minecraft:overworld`、`manhunt:game`）；
  - Paper 的世界组由 `settings.properties` 的 `world-groups` 定义（组名同 `allowedGroups` 写法；组内世界是 Bukkit 世界名，按配置顺序取第一个已加载的世界作为出生点），未配置的世界视为独立的 `minecraft:<世界名>` 组。
- 撤销只允许针对自己创建、尚未被兑换的码；撤销后整条上级码链（父码直到根码）的剩余额度各 +1。
- 邀请码格式为 12 位（字符表去掉了 `I/O/0/1`），展示为 `XXXX-XXXX-XXXX`，约 60 bit 随机性。创建者、父码、兑换者和额度都会落盘。
- **聊天里的邀请码可点击复制**：`/invite create`、`/invite list`、`/invite`、`/invite revoke`、`/auth root`、`/auth info`、`/auth code`、`/auth quota` 等提示中的邀请码显示为青色下划线，鼠标悬停提示“点击复制邀请码”，点击即把带连字符的展示格式复制到剪贴板（`/invite` 与对话框都接受带连字符的码）。点击复制用的是原版聊天组件自带的 `CopyToClipboard` 点击事件、随服务端消息下发，**玩家不需要安装本 mod 的客户端部分**；控制台/RCON 输出仍是同样的纯文本（无法点击）。

## 认证流程

### 装了客户端（Fabric 模组 1.6.0）

**Fabric 服务端（登录阶段挑战）：**

1. 登录阶段已通过本地密钥挑战的玩家在 `JOIN` 时直接完成认证；否则 `JOIN` 后留在原位置，位置被冻结，伤害、方块/实体/物品交互、聊天、非白名单命令全部被拦截。
2. 登录阶段（QUERY_START）服务端检测到玩家已绑定客户端密钥后，发送 `smpauth:login_challenge`（一次性 32 字节 nonce + 服务端侧玩家 UUID）。
3. 客户端用本地缓存的密钥计算 `HMAC-SHA256(key, nonce || '|' || uuid 的 UTF-8)`，并在同一个登录查询的应答里回传 mac（空串=无缓存密钥）。
4. 服务端常量时间比较；通过后玩家 JOIN 时直接认证成功（在原位置，无需传送）。密钥不匹配/无缓存时，进服后就地拦截，回退到密码（若有），否则等待管理员放行。
5. 新密钥通过 `smpauth:key` 下发；客户端写入缓存后回 `smpauth:key_ack`，服务端才把密钥写进档案并放行（超时 10 秒则改为要求设置密码）。

**Paper 服务端（进服后 PLAY 阶段挑战）：**

Paper 没有 Fabric 的登录期自定义查询，因此挑战推迟到玩家进入游戏后：

1. 玩家 `JOIN` 后立刻原地冻结；服务端等到客户端在 `minecraft:register` 里声明可接收 `smpauth:login_challenge` 后（Paper 的 `sendPluginMessage` 会静默丢弃未声明的通道，Fabric 客户端在收到 GameJoin 后才发这个声明），在 PLAY 阶段通过该通道发送 challenge（一次性 32 字节 nonce + 服务端侧玩家 UUID）。
2. 客户端模组 1.6.0 收到后用同一套 HMAC 计算证明，经 `smpauth:proof` 回传 mac（空串 = 客户端没有该服缓存密钥）；没有安装模组的客户端不应答、也不声明该通道。
3. 服务端常量时间比较；通过则立即解除冻结并完成认证（留在原位置）。进服约 3 秒内没有收到有效证明（或客户端一直未声明通道）按无客户端处理：弹 Dialog（密码/邀请码），或等待管理员放行。
4. 新密钥同样通过 `smpauth:key` 下发、客户端回 `smpauth:key_ack` 后才写档案并放行（超时 10 秒则改为要求设置密码）。邀请码验证通过后，只有本次连接里客户端应答过 challenge 才走密钥下发，否则要求设置密码。
5. 已设置密码的账号：密码验证成功后，若本次连接检测到客户端（应答过 challenge 且声明了 `smpauth:key`），服务端先下发新密钥，客户端回执后写档案；回执超时则仍以密码完成本次认证。客户端保存密钥后，下次登录即可自动认证。
6. 客户端只对当前连接服务器地址 + 服务端下发 UUID 匹配的缓存密钥应答；换服务器/换地址不会泄露证明，见下方缓存说明。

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
- 目标留在原位置被就地拦截，批准后立即放行。
- 已经认证的玩家再次被 `/auth` 不会重复下发（提示已通过认证）。

### 管理员查看状态与调整额度

以下命令同样只能由**已认证的 OP 玩家、服务器控制台或 RCON**执行；未认证玩家（包括 OP）不能使用。
其中 `/auth root`（以及 `/auth quota` 给没有邀请码的玩家授予个人根码）**只能由服务器控制台或 RCON 执行**：
命令是否来自控制台/RCON 按命令源栈的原始来源类型判断，游戏内玩家（包括 OP、`/execute as` 改实体）和命令方块都会被拒绝。
控制台/RCON 的判定：Fabric 仅限服务器控制台（`MinecraftServer`）与 RCON（`RconConsoleSource`）；Paper 仅限 `ConsoleCommandSender` 与 `RemoteConsoleCommandSender`。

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

`premium` 在玩家第一次成功认证时写入一次，之后不再改写。服务端设置 `settings.properties`（Fabric：`config/smpauth/settings.properties`；
Paper：`plugins/SMPAuth/settings.properties`）里 `premium-check=false` 时完全跳过下面的判定，`premium` 固定写 `false`（纯离线服务器用；默认 `true`）。
开关为 `true` 时按 `VerifiedAccountCheck` 判定：

1. 服务端在线模式为 true（Fabric `usesAuthentication()`；Paper `server.getOnlineMode()`）→ `true`。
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
   SMPAuth 的邀请码/客户端密钥/密码认证与就地拦截照常工作。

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
> 服务端 `data.json`（Fabric：`config/smpauth/data.json`；Paper：`plugins/SMPAuth/data.json`）。

## 就地拦截与原位置

- Fabric：登录阶段查询（查询与应答共用 `smpauth:login_challenge` channel）：S2C 载荷为 nonce（Base64）+ 服务端侧玩家 UUID 字符串；客户端在同一登录查询的应答里回传 mac 字符串（Base64 HMAC 证明，空串=客户端没有该服缓存密钥）。3 秒超时按未通过继续登录。验签失败计入档案失败次数（连续 5 次锁定 60 秒），与游戏内 `/login` 共享同一套锁定。
- Paper：进服后在 PLAY 阶段通过 `smpauth:login_challenge` 发 challenge、`smpauth:proof` 收 mac；约 3 秒无有效应答按无客户端继续（详见“协议”）。验签失败同样计入失败次数与锁定。
- `LoginWorldService` 与 `smpauth:login` 世界的创建/传送逻辑已从代码移除；未认证玩家不会被传送到任何登录世界。

未认证玩家就地冻结：

- 未认证玩家留在原位置。Fabric 每 tick 把位置钉回加入时的坐标/朝向并丢弃移动包；Paper 取消 `PlayerMoveEvent`/`PlayerTeleportEvent` 并每 5 tick 回拉一次位置/朝向；
- 伤害（Paper 还包括未认证玩家造成的伤害）、方块/实体/物品交互、背包点击/拖拽、丢弃/拾取物品、副手交换、聊天、非白名单命令全部拦截；
- 未认证玩家仍会在 Tab/其他人视角中可见（轻量拦截，背包可看但拿不动，属预期）；
- 认证成功后直接解除拦截，不需要任何传送；
- 原位置不在邀请码限定世界组的已认证玩家会被送回权限内第一个世界组的出生点。
- **世界组权限范围**：认证后玩家只能留在其邀请码允许的世界组里。当前位置不在范围内时传送到范围内第一个组的出生点；之后定期检查（Paper 每 5 tick 及切换世界时），离开范围（传送/传送门/指令等）会被送回。范围内没有任何可用组时提示联系管理员（未认证玩家保持在原位置被就地拦截）。

## 数据文件

| 文件 | 位置 | 内容 |
|---|---|---|
| 服务端认证数据 | Fabric：`config/smpauth/data.json`；Paper：`plugins/SMPAuth/data.json` | 玩家档案（UUID、名字、正版标记、客户端密钥、密码哈希、绑定的邀请码、管理员、原位置等）与邀请码表；两种平台格式相同、可互换 |
| 客户端密钥缓存 | 客户端 `config/smpauth/client-keys.json` | `服务器地址|服务端玩家UUID` → Base64 密钥 |
| 服务端设置 | Fabric：`config/smpauth/settings.properties`；Paper：`plugins/SMPAuth/settings.properties` | `premium-check=true/false`：是否进行正版判定（默认 true；纯离线设为 false）；`hub-world`：`/hub` 的目标世界（Fabric 为维度 id，默认 `minecraft:overworld`；Paper 为 Bukkit 世界名，默认 `world`）。Paper 另有 `world-groups`（见“安装/Paper 服务端”） |

- 写入使用临时文件 + 原子替换；POSIX 环境会把权限设为 `rw-------`。数据文件损坏时会先改名为 `data.json.corrupt-<时间戳>` 留档，再以空库启动（所有人都需要邀请码/管理员放行，不会因此放行未授权玩家）。
- **注意**：服务端的 `clientKey` 是明文保存的（挑战-响应验证需要服务端持有密钥）；请像保护服务器配置/密钥一样保护 `data.json`。客户端缓存同样是本地文件，拿到该文件的人可以冒用这台客户端。
- 档案/邀请码结构用 Gson 序列化，字段名见 `PlayerRecord` / `InviteCode`。
- `data.json` 带格式版本 `version`（当前为 3）。版本 1 只在创建直接子码时扣父码名额；升到版本 2 时按现有邀请码树把每张码的 `remaining` 重算为 `maxCount − 现存未撤销的子孙码总数`（旧数据中已用超的钳到 0）；升到版本 3 新增世界组范围（`allowedGroups`、`unrestrictedPlayers`）与可复用码字段（`reusable`/`maxUses`/`uses`/`base`），旧码默认范围全部、仍为一次性码。首次加载自动迁移并写回，无需手工改文件。

## 安全设计要点

- **认证状态与连接绑定**：Fabric 绑定 TCP 连接对象（`net.minecraft.network.Connection`），同一 UUID 的新连接不会继承旧连接的认证；跨世界组切换复用同一连接，状态保持，配置阶段断开也会清理认证/会话。Paper 绑定在线 `Player` 的 UUID（Paper 同一 UUID 只允许一个在线连接），退服即清理会话与认证状态。Paper 侧的未认证判断只读并发集合，异步事件（AsyncChatEvent、插件消息等）不会调用主线程 API。
- **拦截重复 ID**：Fabric 自定义 Mixin 在 `ServerLoginPacketListenerImpl.verifyLoginAndFinishConnectionSetup` 头部检查，若同 UUID 或同名玩家仍在另一条连接上（包括正处于世界切换配置阶段的玩家）则踢掉新连接并取消登录。Paper 在 `PlayerLoginEvent` 检查在线玩家：Paper 26.4 在“踢掉同 ID 旧玩家”之前触发该事件（服务端 `verifyLoginAndFinishConnectionSetup` 先 `canPlayerLogin`，之后才 `disconnectAllPlayersWithProfile`），因此 `disallow` 新连接即可让旧玩家保持在线。
- **挑战-响应**：一次性 32 字节 nonce，证明绑定服务端侧玩家 UUID，常量时间比较；服务端密钥 256 bit。Fabric 登录期挑战和 Paper 进服后挑战都是 3 秒超时；密钥回执 10 秒超时。
- **密码**：PBKDF2-HMAC-SHA256，210,000 次迭代，16 字节随机盐；常量时间比较；6~64 位可见 ASCII，不能含空格/引号/反斜杠（对话框文本输入经 NBT 转义并代入聊天命令，这个限制能保证密码原样到达服务端）。**原版对话框的密码输入框是明文显示，不会打码。**
- **速率限制**：邀请码/密码尝试间隔 ≥ 0.5 秒；连续 5 次失败锁定 60 秒。邀请码本身约 60 bit 随机。
- **输入通道**：原版 Dialog 的“确定”按钮通过 `dynamic/run_command` 模板把输入框内容代入 `invite $(code)` / `login $(password)` / `set $(password)`；对话框允许 ESC 或“改用命令”关闭，以便用聊天命令。命令在服务端命令处理器中还会再次校验状态（例如只有处于“设置密码”阶段的人才能用 `/set` 完成认证）。Paper 使用 Paper 的 Dialog API（`io.papermc.paper.dialog.Dialog` + `Audience#showDialog`）下发同样的对话框。
- **管理员命令门禁**：`/auth` 需要 OP 权限，**且调用者必须是已认证玩家或控制台/RCON**；未认证玩家即使有 OP 权限也会在命令门禁和处理器两层被拒绝，不能自己 `/auth` 自己。首次引导只能由控制台/RCON 执行 `/auth root ...` 或 `/auth <玩家>`。Paper 的命令方块和其他非玩家/非控制台发送者被拒绝。
- **未认证期间的隔离**：Fabric 伤害事件返回 false、聊天事件取消、方块/物品/实体交互返回 `FAIL`、白名单之外的命令在 `ServerGamePacketListenerImpl` 头部取消；Paper 取消 `EntityDamageEvent`（含未认证玩家造成的伤害）、`AsyncChatEvent`、`PlayerInteractEvent`/`PlayerInteractEntityEvent`/`PlayerInteractAtEntityEvent`、背包点击/拖拽、丢弃/拾取物品、副手交换、移动/传送，未在白名单内的 `PlayerCommandPreprocessEvent` 被取消。15 分钟未完成认证会被断开连接。
- **客户端只处理自己连接的服务器**：客户端只对 `Minecraft.getCurrentServer().ip` 对应的缓存密钥做挑战应答；换服务器不会泄露证明。服务器不能通过本 mod 让客户端输出密钥（只有 `smpauth:key` 下发会写入缓存，且只会在玩家主动认证成功/管理员放行后发送）。

## 协议（自定义载荷）

| 方向 | 载荷 | 字段 |
|---|---|---|
| S2C | Fabric 登录期查询 `smpauth:login_challenge` | `nonce`（Base64，32 字节）、`playerUuid`（服务端侧 UUID 字符串） |
| C2S | Fabric 登录期查询应答（同一 `smpauth:login_challenge` 查询） | `mac` 字符串（Base64；`HMAC-SHA256(key, nonce||'|'||uuid)`；空串=无密钥缓存） |
| S2C | Paper PLAY `smpauth:login_challenge`（进服后） | `nonce`（Base64，32 字节）、`playerUuid`（服务端侧 UUID 字符串）；UTF-8 变长字符串 ×2 |
| C2S | Paper PLAY `smpauth:proof` | `mac` 字符串（UTF-8；空串=客户端的该服无缓存密钥） |
| C2S | Paper PLAY `smpauth:unavailable` | `protocolVersion`（VarInt，当前 1） |
| S2C | `smpauth:key`（Fabric 与 Paper 共用） | `issueId`（VarLong）、`key`（UTF-8，Base64 32 字节）、`playerUuid`（UTF-8） |
| C2S | `smpauth:key_ack`（Fabric 与 Paper 共用） | `issueId`（VarLong；与收到的密钥载荷一致才被接受） |

- **编码**：除注明外均为 Minecraft 的 `STRING_UTF8`（VarInt 字节长度 + UTF-8）与 `VAR_LONG`/`VAR_INT`（LEB128）；Fabric 侧用 `StreamCodec`（`ByteBufCodecs.STRING_UTF8`/`VAR_LONG`）注册，Paper 侧用纯 Java 的 `PaperProtocol` 编解码出相同字节。`smpauth:login_challenge` 在登录查询与 PLAY 插件消息里是同一标识符但属于不同协议阶段：Fabric 服务端只用登录查询，Paper 服务端只用 PLAY 插件消息。
- Fabric 的 PLAY 载荷（`smpauth:challenge` 老客户端通道、`smpauth:proof` 等）在客户端与服务端入口注册；Paper 插件只处理上表列出的 PLAY 通道。旧版（<1.6.0）Fabric 客户端连接 Paper 时不会应答 PLAY challenge，按无客户端处理（弹 Dialog/密码），不会继承原 Fabric 服务端的登录期行为。
- 客户端 1.6.0 同时保留：Fabric 登录期 `smpauth:login_challenge` 查询应答（旧 Fabric 服务端）、Fabric 服务端 PLAY `smpauth:challenge` 接收器（兼容），以及 Paper PLAY `smpauth:login_challenge` 接收器（新）。未收到对应挑战时客户端不会主动发送任何证明。
- 连接握手通道由 Fabric API 维护（世界切换的配置阶段会自动重配通道）。Paper 插件通过 `registerOutgoingPluginChannel`/`registerIncomingPluginChannel` 注册 `smpauth:login_challenge`、`smpauth:key`、`smpauth:proof`、`smpauth:unavailable`、`smpauth:key_ack`。

## 构建与测试

```powershell
$env:JAVA_HOME='D:\Java\jdk-25.0.4.1+1'
$env:GRADLE_USER_HOME='D:\Gradle\home'
cd D:\COSMOS\SMP\mods\SMPAuth
.\gradlew.bat build               # Fabric 产物 build/libs/SMPAuth-1.6.0.jar
.\gradlew.bat test                # Fabric 单元测试（邀请码树/密码/哈希/持久化/协议字节）
.\gradlew.bat -p paper build      # Paper 产物 paper/build/libs/SMPAuth-Paper-2.0.2.jar
.\gradlew.bat deployToTestServer  # Fabric jar 复制到 server/26.4-fabric-localtest/mods（显式执行）
```

- `build` 不会自动部署到任何服务器；Paper 插件请手动放入 Paper 服务端的 `plugins/`。
- Paper 子工程 `paper/` 是独立 Gradle 构建（`.\gradlew.bat -p paper build`）：Paper API `io.papermc.paper:paper-api:26.4.build.71-alpha`（compileOnly）、Java 25；源码复用 Fabric 工程的 `crypto/`、`data/` 以及无 Minecraft 依赖的 `LoginAttemptTracker`、`VerifiedAccountCheck`，平台层在 `paper/src/main/java/.../paper/` 重写。Paper 的 Dialog API 在 26.4 中位于 `io.papermc.paper.dialog.Dialog`（`player.showDialog(dialog)` / `player.closeDialog()`），插件 `api-version` 为 `26.4`。
- 26.4 踩坑（Fabric）：命令参数必须使用 `net.minecraft.commands.arguments.IntegerArgument` / `StringArgument`（Brigadier 自带的 `IntegerArgumentType`/`StringArgumentType` 会被 Fabric 参数校验以 “Invalid argument type” 拒绝）；权限校验用 `PermissionCheck.Require(Permissions.COMMANDS_GAMEMASTER)` + `PermissionProviderCheck`。
- 源码参考（反编译）在 `.cache/mc264-src`（不提交）。

### 已验证

- `gradlew test`（Fabric）：邀请码生成/归一化、密码哈希与校验、HMAC 证明、邀请码树额度/深度/撤销/恢复、持久化、损坏文件留档；`VerifiedAccountCheck`（在线模式 / 离线 UUID / 非离线 UUID / 改名 / 空值）；`AuthSettings`（默认开启并生成默认文件 / 关闭 / 无效值回落 / `hub-world` 默认主世界、可配置、无效值回落）；`AuthCommandPolicy`（未认证白名单只含 invite/login/set，`/auth` 及其子命令与 `/hub` 被拒；控制台来源判定仅 `MinecraftServer`/`RconConsoleSource` 返回 true）；`AuthPlayChallengePayloadTest`（进服后挑战载荷的 `StreamCodec` 字节与 Paper `PaperProtocol` 完全一致：VarInt 长度 + UTF-8，两个字段，通道 `smpauth:login_challenge`）；`AuthStoreAdminQuotaTest`（提升已有码的深度/数量与剩余名额、不得降低、无邀请码时授予个人码、越界/不存在、重启持久化）；`AuthStoreRecursiveQuotaTest`（沿祖先链逐级扣名额、失败不半扣、撤销沿链返还、子码上限仍受直接父码约束、提额不影响祖先、版本 1 数据迁移重算）；`AuthChatTest`（邀请码片段带 `CopyToClipboard` 点击事件与悬停提示、一条消息多张码都可点击、UUID/小写/超长串/非法字符不被误识别）。
- `gradlew -p paper test`（Paper 插件单元测试）：`PaperProtocolTest`（PLAY 协议各载荷的字节编码/解码、VarInt/VarLong 边界、畸形载荷拒绝）；`PaperSettingsTest`（默认设置生成、`premium-check`/`hub-world` 解析与无效值回落、`world-groups` 分组/去重/非法条目跳过）；`WorldGroupsTest`（世界→组解析、未配置世界回退、权限判断、按允许组顺序+配置顺序选择第一个可用世界）；`PaperCommandPolicyTest`（未认证白名单只含 invite/login/set，`/auth`、`/hub`、带命名空间命令被拒）；`PaperChatTest`（Adventure 组件：青色下划线邀请码带 `ClickEvent.copyToClipboard` 与悬停提示、一条消息多张码、UUID/小写/超长串不误匹配）。
- 独立临时测试服（与本地测试服隔离，端口 25577）+ Minecraft 26.4 客户端实机：
  - 服务端启动、就地拦截逻辑、组件与 Mixin 正常加载。
  - 未认证 OP 在被就地拦截时输入 `/auth` 被拦截（界面提示“请先完成认证”，`data.json` 无审批/密钥）；随后由 RCON 控制台执行 `/auth root 1 1` 成功创建根码 → 客户端 `/invite <码>` → 自动下发密钥 → 客户端收到并回执 → 数据落盘（`clientKey`、`inviteCode`、`premium=false`）→ 解除拦截，留在原位置。
  - 关闭客户端后重开：仅凭客户端密钥缓存自动通过挑战-响应，无邀请码/密码输入，回到记录的位置。
  - 已认证玩家 `/invite create 1 1` 创建子码，父码剩余额度从 2 减到 1。
  - 无 mod 客户端（仅 Fabric API）：原版对话框输入子邀请码 → 弹出设置密码对话框 → 设置 `abc12345` → 认证成功并回原位；重开后密码对话框 → 输入密码 → 认证成功并回原位。
  - 清除客户端密钥缓存后无密码：等待管理员；RCON 执行 `auth BotA` → 服务端下发新密钥 → 客户端缓存并回执 → 档案中的 `clientKey` 已轮换、`approvedBy=Rcon`、回到原世界。
  - 同一 ID 双开：新连接在登录阶段被拒绝并踢掉新连接，旧连接保持在线（修复前原版会踢掉旧玩家）。
  - RCON `data get entity` 核对就地拦截效果：待认证时玩家被冻结在原位置，交互/聊天/指令全部被拦截；放行后恢复行动。
  - RCON 控制台执行 `/auth info BotA` 输出凭据/绑定码/时间；`/auth code <码>` 输出深度 1/数量 1/剩余 1；`/auth quota BotA 2 3` 后再次查询显示深度 2/数量 3/剩余 3。
- 与 ZstdNet 共存：本地测试服日志确认 `ZN-A04` 发生在 `zstdnet-premium-auth` 登录阶段（`ExamplePlayer` 在 `hasJoined` 返回 204 后被 ZstdNet 断开），此时 SMPAuth 尚未产生该玩家的 `JOIN`/档案；1.0.1 对 `premium` 判定的修正由单元测试覆盖（带 ZstdNet 的完整实机需要真实正版会话，未在临时服复现）。

## 已知限制与注意事项

- 正版标记规则见“正版记录”：后端在线模式、或存在认证层（ZstdNet 内置验证 / 代理转发真实 UUID / Yggdrasil）时记为 true；纯离线服务器为 false。没有认证层的离线登录无法被识别为正版。
- Fabric 版只支持专用服务端（`EnvType.SERVER`）；单人/LAN 整合服不启用认证逻辑。Paper 版是服务端插件，只在 Paper 服务端运行。
- 未认证玩家不能被传送走，且会被原地冻结；未认证玩家仍会在 Tab 列表里可见（轻量就地拦截方案）。
- 密码输入通过原版对话框明文显示；客户端缓存与服务器档案里的密钥为明文存储（见“数据文件”）。
- 玩家换了连接地址、换了客户端机器或清除了缓存且没有密码时，需要管理员 `/auth` 放行（会轮换密钥）。
- 控制台/RCON 也可以执行 `/auth`、`/auth root`、`/auth info`、`/auth code`、`/auth quota`（控制台有权限时）；`/auth` 无参数只能由玩家执行。`/invite-as`、`/invite-multiple-as` 仅控制台/RCON 可用。
- **平台差异**：
  - 挑战时机：Fabric 服务端在登录期（QUERY_START）挑战，通过则 JOIN 即已认证；Paper 没有登录期查询，在玩家 JOIN 后发送 PLAY challenge，因此 Paper 上即使是已缓存密钥的玩家也会先被冻结极短时间（一次网络往返，通常几十毫秒），通过后立即解除，位置不变。
  - Paper 的挑战/应答/密钥载荷编码与 Fabric 相同，但依赖 Fabric 客户端 1.6.0 的 PLAY 通道实现；旧版客户端连接 Paper 按无客户端处理。
  - 区块/世界管理：Fabric 依赖 mc-worlds 的世界组；Paper 使用 `world-groups` 静态配置，多世界本身由 Multiverse-Core 等插件管理，SMPAuth 只读取世界名；`world-groups` 只在启动时加载，修改后需重启。
  - Paper 的 `hub-world` 是世界名而不是维度 id；`/hub` 传送到该世界的出生点。
  - Paper 中未认证玩家的移动拦截依赖事件取消与 5 tick 定期回拉（不是每 tick 强制传送），极端情况下可能短暂看到位置更新后被拉回；世界组越界检查有 1 秒节流。
  - Paper 默认的重复 ID 拦截在 `PlayerLoginEvent` 中（已核对 Paper 26.4 登录流程该事件早于踢旧玩家）；若服务器上有其他插件在更早阶段踢人/改档案，行为可能不同。
- 本 mod 不处理 DDoS、连接层洪水或代理层认证；这些由平台/前置设施负责。
