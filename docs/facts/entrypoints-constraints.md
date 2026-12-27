# 入口与当前约束/已知偏差

> 当前可验证状态；模块职责与关键文件见 `AGENTS.md` §4；完整行为与已知限制见 `README.md`。历史见 `CHANGELOG.md`。

## 入口注册

| 端 | 入口与注册 |
|---|---|
| Paper | `plugin.yml` 主类 `me.stellarletter.smpauth.paper.SMPAuthPlugin`；`onEnable` 创建 `AuthManager`，注册事件监听、命令、PLAY 插件通道与每 5 tick 的维护任务 |
| Paper 外部认证 | 仅当 `settings.properties` 的 `external-auth=true` 且 PacketEvents 插件已启用时，创建并注册 `ExternalAuthPacketListener`；注册失败只记录警告并停用外部认证 |
| Fabric 客户端 | `fabric.mod.json` 声明 `environment: "client"`，入口为 `me.stellarletter.smpauth.client.SMPAuthClient`；只有 `client` 入口，没有服务端入口 |
| 命令 | `plugin.yml` 声明 `invite`、`invite-as`、`invite-multiple-as`、`login`、`set`、`hub`、`auth`、`smpauth`；`PaperCommands` 统一执行与 Tab 补全；权限 `smpauth.admin` 默认 op |
| 设置热重载 | `/smpauth reload` 调用 `SMPAuthPlugin.reloadSettings()`：`AuthManager.reloadSettings()` 替换设置快照并重建世界组，随后由 `SMPAuthPlugin.applyExternalAuth()` 注销并按新设置重建登录阶段外部认证监听器；`data.json` 与在线会话不变 |

PLAY 插件通道：

- S2C：`smpauth:login_challenge`、`smpauth:key`。
- C2S：`smpauth:proof`、`smpauth:unavailable`、`smpauth:key_ack`。
- Paper 注册并处理上述通道；当前客户端的发送差异见下方已知偏差。

## 当前约束

- Paper 26.4 仍为 alpha；登录阶段外部认证需要通过 Paper 内部对象反射取得玩家的 Netty channel 来绑定认证结果（`AuthManager.connectionChannelOf`）；取不到时 `ExternalAuthResults` 退回按远端端口匹配，Paper 内部结构变化时需重新验证。
- 服务端只以 Paper 插件运行；Fabric 侧没有服务端入口。原版客户端无需模组即可完成邀请码/密码流程。
- 登录阶段外部认证与 ZstdNet 压缩标记的运行时依赖见 `docs/facts/dependencies.md`；认证触发与加密规则见 `docs/facts/auth.md`。

## 已知偏差

- `AuthStore` 的类注释仍将数据文件写作 `config/smpauth/data.json`；Paper 实际使用插件数据目录下的 `plugins/SMPAuth/data.json`（由 `AuthManager` 传入插件数据目录，`README.md` 与 `docs/facts/config-data.md` 为准）。未改代码。
- 当前 Fabric 客户端只注册 `login_challenge`、`key`、`proof`、`key_ack` 载荷，没有 `smpauth:unavailable` 载荷类；无缓存密钥时发送空 `smpauth:proof`。Paper 侧仍注册并解码 `smpauth:unavailable`。未改代码。

## 已知限制

完整列表见 `README.md`「已知限制」。以下是未在上方规则中重复说明的一项：

- 除标准离线 UUID 与 PCL 旧版离线 UUID 外，其他启动器传入的无法识别的非标准离线 UUID 仍可能被当作外部认证；若客户端在本地 `joinServer` 阶段失败，服务端无法回退。
