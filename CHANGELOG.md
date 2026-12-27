# CHANGELOG — SMPAuth

> 项目唯一允许记录历史的地方，按会话记录。当前状态见 `AGENTS.md`、`README.md` 与 `docs/facts/`，意图见 `docs/intent.md`。非必要不读取本文件。

## 2026-12-27 — 规范化项目文档

- 改动：新增 `AGENTS.md`、`docs/intent.md`、`docs/facts/platform-build.md`、`docs/facts/auth.md`、`docs/facts/dependencies.md`、`docs/facts/config-data.md`、`docs/facts/entrypoints-constraints.md` 与 `CHANGELOG.md`。`README.md` 保留原样，未改代码、构建文件或配置。
- 原因：按用户级 `$DSH_HOME/AGENTS.md` 的项目文档协作约定，为 SMPAuth 建立入口、意图、事实与日志分离的文档结构；`README.md` 继续作为行为、配置、依赖与命令的详细说明。
- 验证：检查了新增文件与交叉引用路径（`README.md`、源码、测试、构建文件的路径均存在）；`git status --short` 与以 `HEAD` 为基准的 `git diff --stat` 只列出本次新增文档，无其他文件改动；用共享 Gradle 9.9.1 分别执行 `-p paper tasks --all --offline` 和根工程 `tasks --all --offline`，确认两个工程都有 `build`/`test` 任务（`build` 描述为 “Assembles and tests this project.”）；文档改动未运行编译或测试。
- 遗留问题：`docs/intent.md` 由 `README.md` 整理，待用户确认；本次未在共享 Gradle 下运行完整构建/测试；共享 `AuthStore` 的类注释仍把数据路径写作 `config/smpauth/data.json`（实际为插件数据目录下的 `data.json`），`paper/build.gradle.kts` 的排除列表仍含源码树中不存在的类名，均未改代码；Paper 的 `smpauth:unavailable` 通道在当前 Fabric 客户端没有对应载荷类，未改代码。
