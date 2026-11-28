<div align="center">
  <img src="HMCL/src/main/resources/assets/img/icon@8x.png" alt="HMCL CE" width="80">
  <h1>HMCL CE · 圆理版</h1>
  <p>社区驱动、跨平台、可扩展的 Minecraft 启动器</p>

  [![Release](https://img.shields.io/github/v/release/Fodoth-jinzi89/HMCL-Neon?style=flat-square)](https://github.com/Fodoth-jinzi89/HMCL-Neon/releases)
  [![License](https://img.shields.io/badge/license-GPLv3-blue?style=flat-square)](LICENSE)
</div>

> **本仓库是 HMCL CE 的独立分发分支。**
> 版本号固定为自建编号（`26.8-yuanli-N`），**不跟随上游更新**，也不会自动检查或安装上游版本。
> 如果你需要上游官方版本，请访问 [HMCL-Community/HMCL-CE](https://github.com/HMCL-Community/HMCL-CE)。

## 项目简介

本分支基于 [HMCL CE](https://github.com/HMCL-Community/HMCL-CE)，保留其全部能力：实例管理、自动安装、模组与整合包管理、多账户、插件系统与跨平台支持。

在此基础上维护的自有改动：

- **整合包导出性能优化**：压缩策略、哈希缓冲、正则预编译与白名单查找优化；Modrinth 远程版本匹配改为批量查询，避免逐文件 HTTP 往返；导出过程补齐进度反馈。
- **版本与更新策略**：固定自建版本号，关闭上游自动更新检查与预览更新弹窗。

完整的问题分析与分阶段实测数据见 [PERF-MODPACK-EXPORT.md](PERF-MODPACK-EXPORT.md)。
平台兼容详情见 [支持平台](docs/PLATFORM_zh.md)，插件格式见 [插件系统文档](docs/PLUGIN_SYSTEM.md)。

## 下载与运行

从 [Releases](https://github.com/Fodoth-jinzi89/HMCL-Neon/releases) 下载适合当前系统的 `.exe`、`.jar` 或 `.sh` 文件，并使用发布页附带的 `.sha256` 文件核对完整性。

直接运行 `.jar` 需要 Java 17 或更高版本，推荐使用 Java 21。

> **关于签名**：本分支的产物未附带 HMCL 官方代码签名，因此在添加微软账户或第三方认证账户时会显示「非官方构建」提示。这是准确的信息披露，不影响功能。官方签名私钥仅由上游持有。

## 从源码构建

准备 JDK 17 或更高版本后，在仓库根目录执行：

```bash
./gradlew build
```

Windows PowerShell：

```powershell
.\gradlew.bat build
```

构建产物位于 `HMCL/build/libs/`。运行开发构建：

```powershell
.\gradlew.bat :HMCL:run
```

提交前请额外执行以下检查，它们**不在** `build` 任务内，但 CI 会运行：

```powershell
.\gradlew.bat checkstyle
.\gradlew.bat :HMCL:checkTranslations
```

## 参与贡献

本分支主要用于自有分发，不保证与上游同步。若发现问题：

- [提交 Issue](https://github.com/Fodoth-jinzi89/HMCL-Neon/issues/new/choose)
- 若问题同样存在于上游，也建议向 [HMCL CE](https://github.com/HMCL-Community/HMCL-CE/issues) 反馈

## 上游归属与致谢

本项目依据 GPLv3 基于 [HMCL CE](https://github.com/HMCL-Community/HMCL-CE) 开发，而 HMCL CE 又基于 [HMCL-dev/HMCL](https://github.com/HMCL-dev/HMCL)。感谢上游维护者与所有贡献者提供的基础代码、设计与长期工作。

本仓库保留完整的上游 Git 历史，包括原始作者、带 Pull Request 编号的提交记录以及基线提交 [`5796dad`](https://github.com/HMCL-dev/HMCL/commit/5796dad18ca71f7fd1f13ad9297f34223ea54dbc)。软件界面内继续保留上游作者、依赖项目及贡献者致谢信息。

## 开源许可与原声明

本项目依据 [GNU General Public License Version 3](LICENSE) 发布，并保留原 README 所声明的 GPLv3 第 7 条附加要求：

1. 分发本软件的修改版本时，必须以合理方式修改软件名称或版本号，使其能够与原始版本区分。该要求依据 GPLv3 Section 7(c)。
2. 不得移除软件界面中显示的版权声明。该要求依据 GPLv3 Section 7(b)。

完整许可文本与条款以仓库中的 [LICENSE](LICENSE) 为准。任何再分发和衍生版本均须继续保留适用的作者归属、版权声明和许可信息。
