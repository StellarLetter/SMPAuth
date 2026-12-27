# 配置与数据文件

> 当前可验证状态；完整说明见 `README.md`「设置」「数据文件」；认证规则见 `docs/facts/auth.md`。历史见 `CHANGELOG.md`。

## Paper 设置

文件：`plugins/SMPAuth/settings.properties`（首次启动自动创建；修改后由 `/smpauth reload` 热重载，不必重启服务器）。

| 键 | 默认值 | 当前校验/说明 |
|---|---|---|
| `premium-check` | `true` | 只影响档案首次认证时的 `premium` 标记，不影响邀请码/客户端密钥/密码/外部认证 |
| `hub-world` | `world` | `/hub` 的目标世界，填 Bukkit 世界名；空值会警告并使用默认值 |
| `world-groups` | `default=world,world_nether,world_the_end` | 分号分隔的 `组=世界1,世界2`；组名不带命名空间时补 `minecraft:`；同一组重复出现时按顺序合并；未列出的世界按 `minecraft:<世界名>` 处理 |
| `external-auth` | `true` | 登录阶段外部认证总开关；`false` 时不注册登录监听 |
| `mua-union-base` | `https://skin.mualliance.ltd/api/union/yggdrasil` | 需为合法 `http(s)` URL；尾斜杠会去掉；非法时警告并使用默认值 |
| `mua-whitelist-sites` | 空 | 白名单皮肤站代码，只允许字母、数字、下划线；留空表示没有免邀请码通道 |
| `mua-force-offline-names` | 空 | 逗号分隔的玩家名；每项须为 1~16 位字母/数字/下划线，按小写保存并按忽略大小写匹配 |
| `mojang-session-base` | `https://sessionserver.mojang.com` | 需为合法 `http(s)` URL；非法时警告并使用默认值 |
| `external-auth-timeout-ms` | `5000` | 整数，只接受 1000~30000；超出范围或非整数时警告并使用默认值 |

- 非法或空的配置项会记录警告并按默认值/忽略处理；`world-groups` 的非法条目会被跳过。

## 服务端数据

- `plugins/SMPAuth/data.json`：当前数据版本为 4，包含 `players`（档案）、`invites`（邀请码）、`unrestrictedPlayers`（管理员授予全部世界组权限）、`externalBindings`（外部账号到本地档案的绑定）。加载低于 version 4 的文件时自动升级并写回；缺失的集合字段会按空集合处理。
- 档案中的 `clientKey` 是明文（挑战-响应需要），密码是 PBKDF2 哈希；外部认证绑定只写外部账号 UUID，不保存 access token。
- 保存先写临时文件，再尝试原子替换（不支持原子移动时普通替换）；POSIX 环境将文件权限设为 `0600`。读取失败时先把原文件改名为 `data.json.corrupt-<时间戳>`，再以空数据启动。

## 客户端数据

- `config/smpauth/client-keys.json`：Fabric 客户端密钥缓存，数据版本 1；`keys` 映射的键为 `服务器地址|服务端玩家UUID`，值为 Base64 密钥；服务端玩家 UUID 始终是离线 UUID。
- 客户端只保存服务端认证后下发的密钥。

运行数据只有上述文件（不含运行日志）；`data.json` 与 `client-keys.json` 不提交到仓库。
