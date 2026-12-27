# CHANGELOG — SMPAuth

> 项目唯一允许记录历史的地方，按会话记录。当前状态见 `AGENTS.md`、`README.md` 与 `docs/facts/`，意图见 `docs/intent.md`。非必要不读取本文件。

## 2026-12-27 — 允许 Paper 反馈转发发送者以控制台身份执行（2.2.9）

- 改动：`PaperCommandPolicy.isConsoleSender` 除 `ConsoleCommandSender`/`RemoteConsoleCommandSender` 外，也接受 Paper `Bukkit.createCommandSender` 生成的 `io.papermc.paper.commands.FeedbackForwardingSender`（按类名判断，不引用服务端内部类）。版本 2.2.8 → 2.2.9。
- 原因：MCAgent 需要在管理员口头同意后以控制台身份代发邀请码并读回输出；Paper 会把自定义 `ConsoleCommandSender` 换成真实控制台（反馈外泄到控制台、调用方拿不到），只有 `createCommandSender` 的发送者能回收反馈，但它的类不是 `ConsoleCommandSender`，旧判据会拒绝。
- 验证：`-p paper build` BUILD SUCCESSFUL；随 MCAgent 0.17.3 一并部署到本地 Paper 测试服，重启后生效。
- 遗留：该放行只影响本插件自身的控制台判定，不改变玩家与命令方块的拒绝路径。

## 2026-12-27 — settings.properties 热重载

- 改动：新增 `/smpauth reload`（权限 `smpauth.admin`，已认证 OP / 控制台 / RCON，命令方块不可用），只重载 `plugins/SMPAuth/settings.properties`。`AuthManager` 的 `settings`/`worldGroups` 由 `final` 改为 `volatile` 并在 `reloadSettings()` 中整体替换、按新 `world-groups` 重建世界组；`SMPAuthPlugin` 抽出 `applyExternalAuth()`（注销并重建 `ExternalAuthPacketListener`），因为 `ExternalAuthVerifier` 在构造时固化 MUA/Mojang 地址、白名单站点、超时与 `HttpClient`，只换设置对象不会生效；`PaperCommands` 增加 `smpauth` 分发与 Tab 补全，`plugin.yml` 增加 `smpauth` 命令声明。`data.json`、在线会话与已认证状态不变。
- 原因：用户要求增加热重载，只重载 `settings.properties`（不重载 `data.json`）。
- 验证：共享 Gradle 9.9.1 执行 `-p paper test`（含 `PaperSettingsTest`、`PaperCommandPolicyTest` 等）与 `-p paper build` 均通过；用 PyYAML 解析 `plugin.yml` 确认 `smpauth` 命令与 `smpauth.admin` 权限声明正确。未在测试服实机执行 `/smpauth reload`。
- 遗留问题：未在测试服联调重载后的行为（如外部认证参数改动、在线玩家世界组范围变化）；MCAgent 知识库 `mc-commands/` 未新增 `/smpauth` 说明。

## 2026-12-27 — 邀请码授予与默认发码行为调整

- 改动：`AuthStore.adjustQuota` 不再给无绑定码的玩家现场创建个人根码，改为报错；新增 `AuthStore.grantChild`（从邀请人的码建子码并直接绑定给目标玩家）与 `AuthStore.createChildDefault`（默认 `[1,1]`、夹取到父码上限）。`AuthManager.approve` 增加自动发码：目标没有绑定码时从邀请人的码建 `[1,1]` 子码并绑定，邀请人默认是执行命令的 OP 自己，控制台/RCON 或 OP 无可用码时用命令里指定的 `<邀请人>`，解析失败不影响放行。新增 `/auth grant <玩家> <深度> <数量> [<邀请人>]`；`/invite` 无参数改为建码（夹取到父码上限），查看绑定码改到 `/invite info`；`/auth quota` 去掉 `consoleSource` 参数。
- 原因：用户要求（1）`/auth quota` 只能提升、不能凭空创建；（2）`/auth` 放行无码玩家时自动创建一张 `[1,1]` 邀请码；（3）`/invite` 在父码额度充足时默认创建 `[1,1]`。用户另外确认：邀请人默认用执行者自己的码、`/invite` 建不出 `[1,1]` 时夹取到父码上限、新增 `/auth grant` 给早先无码玩家补发。
- 验证：共享 Gradle 9.9.1 执行 `test`（共享工程）与 `-p paper test` 全部通过；新增 `AuthStoreGrantChildTest`（授予绑定、目标已有码、邀请人无码、源上限约束、默认 `[1,1]` 与夹取）并改写 `AuthStoreAdminQuotaTest`（无码报错、提额持久化）。未在测试服联调，未实际验证聊天反馈。
- 遗留问题：MCAgent 默认知识库 `mc-commands/auth.md`、`mc-commands/invite.md` 仍是旧行为，需按草稿审批后同步；测试服与云端插件未更新。

## 2026-12-27 — 规范化项目文档

- 改动：新增 `AGENTS.md`、`docs/intent.md`、`docs/facts/platform-build.md`、`docs/facts/auth.md`、`docs/facts/dependencies.md`、`docs/facts/config-data.md`、`docs/facts/entrypoints-constraints.md` 与 `CHANGELOG.md`。`README.md` 保留原样，未改代码、构建文件或配置。
- 原因：按用户级 `$DSH_HOME/AGENTS.md` 的项目文档协作约定，为 SMPAuth 建立入口、意图、事实与日志分离的文档结构；`README.md` 继续作为行为、配置、依赖与命令的详细说明。
- 验证：检查了新增文件与交叉引用路径（`README.md`、源码、测试、构建文件的路径均存在）；`git status --short` 与以 `HEAD` 为基准的 `git diff --stat` 只列出本次新增文档，无其他文件改动；用共享 Gradle 9.9.1 分别执行 `-p paper tasks --all --offline` 和根工程 `tasks --all --offline`，确认两个工程都有 `build`/`test` 任务（`build` 描述为 “Assembles and tests this project.”）；文档改动未运行编译或测试。
- 遗留问题：`docs/intent.md` 由 `README.md` 整理，待用户确认；本次未在共享 Gradle 下运行完整构建/测试；共享 `AuthStore` 的类注释仍把数据路径写作 `config/smpauth/data.json`（实际为插件数据目录下的 `data.json`），`paper/build.gradle.kts` 的排除列表仍含源码树中不存在的类名，均未改代码；Paper 的 `smpauth:unavailable` 通道在当前 Fabric 客户端没有对应载荷类，未改代码。
