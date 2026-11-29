## HMCL CE 26.8-yuanli-4

本版本为圆理（Fodoth-jinzi89）独立分发的 HMCL CE 构建，固定使用自建版本号，不跟随上游发布节奏。

### 本版本改动

**修复：`yuanli-3` 导出整合包必定崩溃**

- `yuanli-3` 的 Modrinth 整合包导出 100% 失败，与服务端、网络和整合包内容均无关，报错为 `NullPointerException`（`ModrinthModpackExportTask.java:230`）。
- 成因：CurseForge 查询改为批量指纹匹配后，把「仅有未匹配文件才有的指纹」直接当成 key 使用。被 Modrinth 匹配到的文件取出来是 `null`，而接收侧初始值为 `Map.of()`，不可变 Map 的 `get(null)` 会抛异常而非返回 `null`。未配置 CurseForge API key 时 `fingerprintByFile` 根本不会填充，等于每个文件都是 `null` key。
- 现在先取指纹，取不到即跳过 CurseForge 配对。

**修复：构建未被识别为官方构建**

- `yuanli-1` / `yuanli-2` 由本地构建产出，JAR 没有签名、也没有构建溯源，`IntegrityChecker.isOfficial()` 恒为 `false`，添加微软账户时会提示「你正在使用非官方构建」。该提示本身是准确披露，但同时也意味着更新链与完整性校验不可用。
- 自 `yuanli-3` 起改为**全程由 GitHub Actions 构建**（`release.yml`），用本 Fork 自持的 RSA 密钥对 JAR 签名并内嵌构建提交哈希，`isOfficial()` 返回 `true`。

**修复：CurseForge 页面可能白屏**

- 未配置 CurseForge API key 时，下载页原本会完全失去可用来源；从已安装模组点「下载」入口进入 CurseForge 专属页面还会触发 `AssertionError`。现在会**自动回落到 Modrinth 页面**。

**优化：整合包导出**

- CurseForge 指纹查询改为批量请求（`POST /v1/fingerprints/432`，每批 1000 个），不再逐文件往返。
- Modrinth 远程版本匹配改为批量接口，导出进度按阶段上报。

### 校验

每个产物均附带 `.sha256` 校验文件，请下载后核对完整性。

本版本 `.jar` 与 `.exe` 均已包含 `META-INF/hmcl_signature`，可用内嵌公钥自校验。

### 说明

- 直接运行 `.jar` 需要 Java 17 或更高版本
- 本构建的签名密钥由本 Fork 自持，**与上游官方 HMCL CE 的密钥不同**：上游签名的二进制不会被本构建认可，反之亦然
- 本 Fork 不跟随上游更新（`HMCL_UPDATE_URL` 为空），自动更新功能关闭，请从发布页手动升级
- CurseForge API key 尚未配置，CurseForge 来源暂时不可用，下载页仅显示 Modrinth
- 上游归属与版权声明已按 GPLv3 §7 要求保留
