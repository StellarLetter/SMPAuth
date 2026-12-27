# AGENTS.md — SMPAuth

本文件是 `plugins/SMPAuth`（独立 git 仓库）的规范入口：阅读顺序、构建与验证、文档索引、代码地图与协作约定。SMPAuth 是朔望 SMP 的邀请制认证：`paper/` 的 Paper 插件是服务端主体，根目录 `src/` 是 Fabric 仅客户端模组。用户级约定见 `$DSH_HOME/AGENTS.md`；根工作区入口、构建环境与测试服见根仓库 `AGENTS.md` 与 `docs/facts/`。行为、配置、依赖和完整命令表以 `README.md` 为准。

## 1. 阅读顺序

1. 本文件：阅读顺序、构建与验证、文档索引、代码地图。
2. `docs/intent.md`：目标、非目标、约束、设计决定与长期指令（由现有项目说明整理，待用户确认）。
3. 与本次改动相关的 `docs/facts/*.md`。
4. `README.md`：当前行为、配置、依赖、命令表、进服判定表与已知限制的详细说明。
5. 代码与配置。`CHANGELOG.md` 只在需要历史时读取。

改动完成前按同样顺序回查：代码地图与受影响的事实文档随代码在同一提交更新，有历史价值的内容写入 `CHANGELOG.md`。

## 2. 文档索引

| 文档 | 内容 |
|---|---|
| `docs/intent.md` | 意图：目标、非目标、约束、设计决定、长期指令（由 `README.md` 整理，待用户确认） |
| `docs/facts/platform-build.md` | 平台与版本、Gradle 工程、源码复用边界、测试归属、构建产物 |
| `docs/facts/auth.md` | 身份与凭据、外部认证、进服判定、皮肤同步、冻结/命令/超时、世界组 |
| `docs/facts/dependencies.md` | 服务端运行时依赖、客户端要求、构建与测试依赖 |
| `docs/facts/config-data.md` | `settings.properties` 各键与默认值、服务端与客户端数据文件 |
| `docs/facts/entrypoints-constraints.md` | 入口注册、协议通道、当前约束、已知偏差与限制 |
| `README.md` | 面向使用者的完整行为、配置、依赖、命令与已知限制说明 |
| `CHANGELOG.md` | 项目唯一日志（按会话）；非必要不读 |

## 3. 构建与验证

平台为 Minecraft 26.4 / Paper 26.4（API `26.4.build.71-alpha`）/ Java 25；Fabric 客户端工程同样使用 Java 25（Loom 1.19 要求 JVM 25）。版本、依赖与源码复用边界见 `docs/facts/platform-build.md` 与 `docs/facts/dependencies.md`。

Windows（PowerShell，与 `README.md` 一致）：

```powershell
cd D:\COSMOS\SMP\plugins\SMPAuth
$env:JAVA_HOME='D:\Java\jdk-25.0.4.1+1'
$env:GRADLE_USER_HOME='D:\Gradle\home'
.\gradlew.bat -p paper build      # Paper 插件；包含测试
.\gradlew.bat -p paper test       # 仅 Paper 测试
.\gradlew.bat build               # Fabric 客户端；包含测试
.\gradlew.bat test                # 仅 Fabric 客户端工程测试
```

Ubuntu 侧使用共享 Gradle（wrapper 的 `distributionUrl` 是 Windows 本地路径，不能直接 `./gradlew`）：

```bash
cd /mnt/d/COSMOS/SMP/plugins/SMPAuth
export JAVA_HOME=/home/sky/.jdks/jdk-25.0.5.1+2
export GRADLE_USER_HOME=/mnt/d/Gradle/home
/mnt/d/Gradle/gradle-9.9.1/bin/gradle -p paper test
/mnt/d/Gradle/gradle-9.9.1/bin/gradle test
```

- 两个工程都定义了 JUnit Platform 的 `test` 任务，`build` 任务包含 `test`（已用共享 Gradle 的 `tasks --all` 核实）。
- 产物路径见 `docs/facts/platform-build.md`。`build` 不自动部署；按 `README.md` 手动复制到测试服 `plugins/` 与客户端 `mods/`。
- 改完代码必须构建通过；改认证、协议或交互行为时，还要按 `README.md` 在测试服/客户端联调。仅改文档不跑构建。
- `build/`、`.gradle/`、`logs/`、运行数据（如 `plugins/SMPAuth/data.json`、`settings.properties`、客户端 `config/smpauth/client-keys.json`）和凭据不提交。

## 4. 代码地图

> 本表是模块职责、入口、关键文件与“改 X 看 Y”的唯一出处。路径相对本仓库根；源码复用与测试归属的构建细节见 `docs/facts/platform-build.md`。

### 4.1 工程与构建

| 路径 | 职责 | 改 X 看 Y |
|---|---|---|
| `paper/` | Paper 插件源码与独立 Gradle 子工程；平台层在 `paper/src/main/java/me/stellarletter/smpauth/paper/`，资源在 `paper/src/main/resources/` | 改 Paper 端看下表；构建配置看 `paper/build.gradle.kts`、`paper/settings.gradle.kts`、`paper/gradle.properties` |
| `src/` | Fabric 仅客户端模组与共享包：`auth/`、`crypto/`、`data/`、`client/`、`net/`；`src/main/resources/fabric.mod.json` 声明客户端入口与依赖 | 改客户端看 `client/` 与 `net/`；改共享包同时回归两个工程 |
| `paper/build.gradle.kts` | Paper 版本、Java 25 工具链、compileOnly 依赖、根源码复用/排除范围、JUnit 测试 | 改 Paper 依赖、版本、源码范围或测试配置看这里 |
| `build.gradle.kts`、`gradle.properties`、`settings.gradle.kts` | Fabric 客户端工程：版本、Loom、Minecraft/Loader/Fabric API、依赖与测试 | 改客户端构建、依赖或版本看这里 |
| `gradlew`、`gradlew.bat`、`gradle/wrapper/` | 仓库唯一的 Gradle wrapper；`-p paper` 也使用它 | 改 Gradle 启动入口或版本看这里；当前的 `distributionUrl` 指向 Windows 本地路径 |

### 4.2 Paper 平台层

以下路径省略前缀 `paper/src/main/java/me/stellarletter/smpauth/paper/`；资源路径为 `paper/src/main/resources/plugin.yml`。

| 文件 | 职责 | 改 X 看 Y |
|---|---|---|
| `SMPAuthPlugin.java` | 插件入口（`JavaPlugin`）：创建 `AuthManager`；`applyExternalAuth()` 按设置条件注册/重建 PacketEvents 登录监听；注册 PLAY 插件通道、事件监听、命令与每 5 tick 的 `tick` 任务；`reloadSettings()` 实现 `/smpauth reload`（只重载设置）；停用时注销并清理 | 改启动/关闭、设置热重载、插件消息分发、命令注册或监听器生命周期看这里 |
| `AuthManager.java` | Paper 认证状态机：会话阶段、进服判定、外部认证结果消费、challenge/密钥下发与回执、认证完成、外部绑定与皮肤同步、冻结回拉、超时、世界组范围、邀请码与管理员命令业务、`/hub` | 改进服资格、认证流程、邀请码业务、管理员放行或世界组看这里；规则以 `README.md` 为准 |
| `AuthListener.java` | Bukkit 事件监听：重复 ID、进服/退服、冻结（移动/传送/伤害/交互/物品/聊天/命令拦截）、世界切换后的越界检查 | 改未认证拦截的事件范围或会话挂钩看这里 |
| `PaperSettings.java` | 读取、校验并首次生成 `settings.properties`，提供默认值与访问器 | 改配置项、默认值或校验看这里 |
| `PaperCommands.java` | 解析并分发 `/invite`、`/invite-as`、`/invite-multiple-as`、`/login`、`/set`、`/hub`、`/auth`、`/smpauth`，处理权限来源与 Tab 补全 | 改命令参数、反馈、权限来源或补全看这里 |
| `PaperCommandPolicy.java` | 未认证命令白名单（`invite`/`login`/`set`）与控制台/RCON 判定 | 改未认证可用命令或控制台判定看这里 |
| `PaperDialogs.java` | 服务端原版对话框：邀请码、密码、设置密码输入 | 改认证输入界面与提示文案看这里 |
| `PaperProtocol.java` | Paper 侧 PLAY 插件消息的字节编解码（VarInt/UTF 等）与通道常量 | 改插件消息格式或通道名看这里，并与 `src/main/java/me/stellarletter/smpauth/net/` 同步 |
| `PaperChat.java` | Adventure 消息前缀与邀请码点击复制组件 | 改聊天提示样式看这里 |
| `WorldGroups.java` | 世界→世界组解析、允许范围判断、允许范围内首个可用世界 | 改世界组判定看这里 |
| `ExternalSkinSync.java` | 可选的 SkinsRestorer 皮肤保存与应用；只在插件启用时由 `AuthManager` 调用 | 改外部认证皮肤同步看这里 |
| `paper/src/main/resources/plugin.yml` | 插件名、版本占位、主类、`api-version`、`softdepend`、命令声明、`smpauth.admin` 权限 | 改插件元数据、命令声明、软依赖或权限看这里 |

登录阶段外部认证（`login/` 子包）：

| 文件 | 职责 | 改 X 看 Y |
|---|---|---|
| `login/ExternalAuthPacketListener.java` | PacketEvents 登录阶段监听：`LOGIN_START` 判定、PCL 旧版离线与 MUA profile 检查、26.4 X25519 握手、验证调度、加密/压缩分支、重新注入 `LoginStart` | 改登录阶段外部认证触发、握手流程、加密策略或登录恢复看这里 |
| `login/ExternalAuthVerifier.java` | 查询 Union profile 映射、Union `hasJoined`、白名单 `hasJoined`、Mojang `hasJoined`；校验名字并解析外部 UUID 与 `textures` | 改外部查询地址/路径、校验规则或皮肤属性解析看这里 |
| `login/SessionKeyExchange.java` | Minecraft 26.4 登录 X25519 握手：密钥协商、digest、AES 密钥派生与签名校验 | 改握手密码学看这里；对应 `SessionKeyExchangeTest` |
| `login/ExternalAuthResults.java` | 在登录阶段与进服阶段之间暂存外部认证结果：按离线 UUID + 连接绑定，2 分钟过期，一次性消费 | 改跨阶段结果传递、连接匹配或 TTL 看这里 |
| `login/ExternalAuthResult.java`、`login/ExternalAuthProvider.java` | 外部认证结果记录与来源枚举（`MUA` / `MOJANG` / `FAILED`） | 改结果字段或来源标签看这里 |
| `login/ZstdNetCompat.java` | 反射查询 ZstdNet 的连接压缩标记；未安装、版本不匹配或查询失败时按非压缩处理 | 改 ZstdNet 集成看这里 |
| `login/PclLegacyOfflineUuid.java` | PCL 旧版离线 UUID 格式识别 | 改 PCL 旧版离线兼容看这里 |
| `login/AesCfb8Encoder.java`、`login/AesCfb8Decoder.java` | 登录阶段 AES/CFB8 加解密处理器 | 改登录加解密看这里 |

### 4.3 共享代码

以下路径省略前缀 `src/main/java/me/stellarletter/smpauth/`。Paper 工程复用 `auth/`、`crypto/`、`data/`；Fabric 工程还编译 `client/`、`net/` 等（边界见 `docs/facts/platform-build.md`）。

| 文件 | 职责 | 改 X 看 Y |
|---|---|---|
| `crypto/AuthCrypto.java` | 随机密钥/nonce、邀请码生成/展示/归一化、HMAC 挑战证明、PBKDF2 密码哈希与校验、密码规则 | 改认证密码学、邀请码格式或密码规则看这里 |
| `data/AuthStore.java` | `data.json` 读写、版本升级、损坏留档；玩家档案；邀请码树与可复用码、名额、撤销；世界组范围；外部身份绑定 | 改持久化、数据结构或邀请码业务规则看这里 |
| `data/PlayerRecord.java` | 玩家档案字段（凭据、邀请码、正版标记、时间、原位置暂存） | 改档案字段看这里 |
| `data/InviteCode.java` | 邀请码模型（深度、数量、可复用/序号、世界组）与说明 | 改邀请码模型看这里 |
| `data/ExternalBinding.java` | 外部账号 → 本地离线 UUID 的绑定模型 | 改绑定字段看这里 |
| `data/AuthException.java` | 业务校验异常 | 改业务错误传递看这里 |
| `auth/LoginAttemptTracker.java` | 按档案 UUID 的连续失败计数与锁定 | 改登录失败锁定看这里 |
| `auth/VerifiedAccountCheck.java` | 首次认证时 `premium` 标记的判定 | 改 `premium` 判定看这里 |

### 4.4 Fabric 客户端

以下路径省略前缀 `src/main/java/`，资源见 `src/main/resources/fabric.mod.json`。

| 文件 | 职责 | 改 X 看 Y |
|---|---|---|
| `me/stellarletter/smpauth/SMPAuth.java` | 模组 ID、logger 与 `Identifier` 辅助 | 改模组常量看这里 |
| `me/stellarletter/smpauth/client/SMPAuthClient.java` | 客户端入口（`ClientModInitializer`）：注册载荷；收到 `login_challenge` 时用缓存密钥计算并回传证明；收到 `key` 时保存并回执 | 改客户端挑战应答或密钥回执看这里 |
| `me/stellarletter/smpauth/client/ClientKeyStore.java` | 读写 `config/smpauth/client-keys.json`；键为 `服务器地址|玩家 UUID`，UUID 是服务端离线 UUID | 改客户端密钥缓存路径/格式看这里 |
| `me/stellarletter/smpauth/net/AuthNetworking.java` | 注册 C2S/S2C 自定义载荷类型 | 改载荷注册看这里 |
| `me/stellarletter/smpauth/net/AuthPlayChallengePayload.java` | S2C `smpauth:login_challenge`（nonce、playerUuid） | 改挑战载荷看这里；与 `PaperProtocol` 保持字节格式一致 |
| `me/stellarletter/smpauth/net/AuthKeyPayload.java` | S2C `smpauth:key`（issueId、key、playerUuid） | 改密钥下发载荷看这里；同上 |
| `me/stellarletter/smpauth/net/AuthProofPayload.java` | C2S `smpauth:proof`（mac；空串表示没有缓存密钥） | 改证明载荷看这里 |
| `me/stellarletter/smpauth/net/AuthKeyAckPayload.java` | C2S `smpauth:key_ack`（issueId） | 改密钥回执载荷看这里 |
| `src/main/resources/fabric.mod.json` | Fabric 元数据：环境 `client`、入口、依赖范围 | 改客户端元数据、入口或依赖看这里 |

### 4.5 测试

- `paper/src/test/java/me/stellarletter/smpauth/paper/`：`PaperChatTest`、`PaperCommandPolicyTest`、`PaperProtocolTest`、`PaperSettingsTest`、`WorldGroupsTest`。
- `paper/src/test/java/me/stellarletter/smpauth/paper/login/`：`ExternalAuthVerifierTest`、`PclLegacyOfflineUuidTest`、`SessionKeyExchangeTest`。
- `src/test/java/me/stellarletter/smpauth/`：`AuthCryptoTest`、`auth/LoginAttemptTrackerTest`、`auth/VerifiedAccountCheckTest`、`data/AuthStoreTest`、`data/AuthStoreAdminQuotaTest`、`data/AuthStoreRecursiveQuotaTest`、`data/AuthStoreReusableAndGroupsTest`、`data/AuthStoreExternalBindingTest`、`net/AuthPlayChallengePayloadTest`。
- 改行为时补对应测试；只跑测试用 §3 的 `test` 命令。

## 5. 文档维护与协作约定

- 遵循 `$DSH_HOME/AGENTS.md` 的项目文档协作约定与根仓库 `AGENTS.md`。
- 文档分工：`README.md` 是行为、配置、依赖、命令与已知限制的详细说明，行为变化时同步更新；`docs/intent.md` 只记录用户确认的意图（当前由 `README.md` 整理，待用户确认；Agent 可起草但不得自行改写）；`docs/facts/*.md` 只写当前可验证状态，代码、配置或实测变化时在同一提交更新，不写历史；`CHANGELOG.md` 是唯一日志，一次会话有实质改动或结论时追加一条，写明改了什么、为什么、验证结果和遗留问题。
- 代码地图以本文件为唯一出处：模块职责、入口、关键文件或“改 X 看 Y”变化时，随代码在同一提交更新本文件。
- Git：一个逻辑变更一个提交；只 `git add` 本次具体文件，禁止 `git add -A` / `git add .`；不推送远程。本仓库是独立 git 仓库，改动在本仓库提交；动手前看 `git status` 和最近提交，不改其他会话、其他子项目或根仓库中的文件（除非用户明确要求）。
- 文档、日志与提交中不写凭据。
