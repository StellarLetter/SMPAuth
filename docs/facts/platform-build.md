# 平台与构建

> 当前可验证状态；完整行为见 `README.md`，入口与模块职责见 `AGENTS.md` §4。历史见 `CHANGELOG.md`。

## 平台与版本

| 项 | 值 | 依据 |
|---|---|---|
| Minecraft | 26.4 | `README.md`、`gradle.properties`、构建文件 |
| 服务端 | Paper 26.4；`plugin.yml` 的 `api-version` 为 `26.4`；Paper API `26.4.build.71-alpha` | `README.md`、`paper/src/main/resources/plugin.yml`、`paper/build.gradle.kts` |
| Java | 25（两个工程的 toolchain 都是 25；Loom 1.19 也要求 JVM 25） | `README.md`、`build.gradle.kts`、`paper/build.gradle.kts`、`gradle.properties` |
| Paper 插件 | 版本 2.2.8；产物 `paper/build/libs/SMPAuth-Paper-2.2.8.jar` | `paper/build.gradle.kts`、`README.md` |
| Fabric 客户端模组 | 版本 1.7.0；产物 `build/libs/SMPAuth-1.7.0.jar` | `build.gradle.kts`、`README.md` |
| Fabric 构建链 | Loom `1.19-SNAPSHOT`；Fabric Loader `0.20.1`；Fabric API `0.169.4+26.4` | `build.gradle.kts`、`gradle.properties` |
| Fabric 客户端运行要求 | Fabric Loader `>=0.20.1`、Fabric API、Minecraft `~26.4`、Java `>=25` | `src/main/resources/fabric.mod.json` |

## Gradle 工程与源码边界

- 根工程（`settings.gradle.kts` 的 rootProject `smpauth`）构建 Fabric 客户端模组；`paper/` 是独立 Gradle 子工程（`smpauth-paper`），用 `-p paper` 构建；根工程不 `include` 它。
- `paper/build.gradle.kts` 的 `sourceSets.main.java` 引入根 `src/main/java`，编译共享的 `auth/`、`crypto/`、`data/` 包；排除 `client/**`、`net/**`、`mixin/**`、`ui/**`、平台入口类及构建脚本中的其他排除条目。
- 根工程的 `src/test` 由根工程 `test` 任务运行（共享包与载荷测试）；Paper 工程的 `paper/src/test` 由 Paper 工程 `test` 任务运行（平台与登录握手测试）。
- 两个工程都使用 JUnit Platform，测试分别运行各自工程下的测试源码（命令见 `AGENTS.md` §3）。
- 仓库只有一个 Gradle wrapper（根 `gradlew`/`gradlew.bat` 与 `gradle/wrapper/`）；其 `distributionUrl` 是 Windows 本地路径 `file:///D:/Gradle/gradle-9.9.1-bin.zip`。原生 Ubuntu 使用工作区共享 Gradle，环境路径见根仓库 `docs/facts/environment.md` 与 `AGENTS.md` §3。
## 构建产物与测试

- 构建命令、JDK/缓存环境变量见 `AGENTS.md` §3。
- Paper 测试包括 `PaperProtocolTest`、`PaperSettingsTest`、`SessionKeyExchangeTest` 等（完整清单见 `AGENTS.md` §4.5）；Fabric 工程测试覆盖共享包与载荷。
