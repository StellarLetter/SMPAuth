# 依赖

> 当前可验证状态；完整说明见 `README.md`「构建」「设置」；平台版本与 Gradle 工程见 `docs/facts/platform-build.md`。历史见 `CHANGELOG.md`。

## 服务端运行时依赖

| 依赖 | 版本/声明 | 用途 | 缺失或禁用时 |
|---|---|---|---|
| PacketEvents | 2.15.1 或更新（Paper/Spigot 插件）；Paper 工程 `compileOnly com.github.retrooper:packetevents-spigot:2.15.1`；`plugin.yml` 的 `softdepend` 包含它 | 在登录阶段拦截外部认证握手 | 不注册登录监听；SMPAuth 基础认证仍工作，MUA/Mojang 玩家按离线模式走基础认证 |
| ZstdNet | 可选；无编译依赖；运行时通过反射读取连接压缩标记 | ZstdNet 压缩连接保留明文压缩，SMPAuth 不依赖它认证 | 认证仍工作；加密策略与降级见 `docs/facts/auth.md` |
| SkinsRestorer | 可选；`plugin.yml` 的 `softdepend` 包含它；Paper 工程 `compileOnly net.skinsrestorer:skinsrestorer-api:15.12.6`；运行时由 SkinsRestorer 15.12.x 提供 | 外部认证成功时保存/应用皮肤 | 未安装、未启用或 API 不可用则跳过，不影响认证 |
| Gson | Paper 工程 `compileOnly` / `testImplementation com.google.code.gson:gson:2.15.0` | JSON 解析与序列化 | 以 `compileOnly` 编译、不打包，由运行环境提供 |
| Paper API | 版本见 `docs/facts/platform-build.md`；Paper 工程 `compileOnly` / `testImplementation` | 插件编译与测试 | 运行时由 Paper 服务端提供 |

- Paper 工程只声明上述 `compileOnly` 依赖，插件 jar 不打包 Paper API、PacketEvents、SkinsRestorer API 或 Gson。
- ZstdNet 的认证保持关闭（配置见 `README.md`「设置」）；SMPAuth 只读取 ZstdNet 给压缩连接附加的传输标记。

## 客户端要求

- 原版客户端即可进服并完成邀请码/密码流程；Fabric 客户端模组是可选的。
- 外部登录需要启动器配置 authlib-injector（MUA/成员皮肤站外置登录或 Mojang 正版）；客户端不需要额外模组。
- Fabric 客户端模组的 Loader/Fabric API/Minecraft/Java 运行要求见 `docs/facts/platform-build.md`。

## 构建与测试依赖

- 两个工程都使用 `org.junit.jupiter:junit-jupiter:5.11.4` 与 `org.junit.platform:junit-platform-launcher:1.11.4` 做 JUnit 5 测试。
- Paper 工程另有 Paper API、PacketEvents、SkinsRestorer API、Gson 的 `compileOnly` 依赖（见上表）；Fabric 工程的核心依赖为 Minecraft、Fabric Loader、Fabric API（版本见 `docs/facts/platform-build.md`）。
