## HMCL CE 26.8-yuanli-2

本版本为圆理（Fodoth-jinzi89）独立分发的 HMCL CE 构建，固定使用自建版本号，不跟随上游发布节奏。

### 本版本改动

**修复：无法登录微软账户**

- 内置 Microsoft OAuth client ID。此前本地构建缺少 `MICROSOFT_AUTH_ID` 环境变量，导致 client ID 为空，微软令牌端点直接拒绝请求（`AADSTS900144: request body must contain client_id`），登录按钮被禁用。
- 该 client ID 与官方 HMCL CE 26.8 Release 2 产物内嵌的一致。

**说明**：添加微软账户时仍会显示「你正在使用非官方构建」的提示，这是准确的信息披露（本构建没有官方代码签名），不影响登录与使用。

### 校验

每个产物均附带 `.sha1`、`.sha256`、`.sha512` 校验文件，请下载后核对完整性。

### 说明

- 直接运行 `.jar` 需要 Java 17 或更高版本
- 本构建**未附带签名**（本地构建缺少签名密钥），不适用于正式分发验证
- 上游归属与版权声明已按 GPLv3 §7 要求保留
