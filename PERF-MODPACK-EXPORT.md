# 整合包导出性能优化 — 任务书与实测结果

> **状态：已完成（A / B / C 三批全部实施并提交）。**
> §1–§3 与 §5–§7 保留为**执行前的原始计划**，用于追溯决策；
> **§8 是执行后的实测结论，与原始计划的判断有出入，以后者为准。**

原始计划中若干假设经实测被推翻（尤其是 C 批的优化方向），详见 §8.3。
§5 的全部验收项均已通过，含手工功能回归，见 §8.8。

---

## 0. 环境

| 项 | 值 |
|---|---|
| 工作区 | `E:\MCreator\Workspaces\HMCL-Neon` |
| remote `origin` | `https://github.com/Fodoth-jinzi89/HMCL-Neon.git`（你的 fork，可推送） |
| remote `upstream` | `https://github.com/HMCL-Community/HMCL-Neon.git`（只读上游） |
| 分支 | `main`，跟踪 `upstream/main` |
| 起始 HEAD | `61ae5671b` `ci: mirror releases to ModelScope`（执行前） |
| 结束 HEAD | 见 §8.7 提交记录（执行后） |
| Gradle | 9.6.1（wrapper 已下载） |
| 编译目标 | `sourceCompatibility = 17` |
| 已验证 | `:HMCLCore:compileJava` 通过，798 个 class |

### 构建前必须设置 JAVA_HOME

当前 `JAVA_HOME` 指向 `LibericaJRE-27`，**是 JRE，没有 javac**，直接构建会失败。每次都要：

```powershell
$env:JAVA_HOME='C:\Program Files\BellSoft\LibericaJDK-21'
cd 'E:\MCreator\Workspaces\HMCL-Neon'
```

### checkstyle 需要联网（执行中实际踩到）

checkstyle 的 `com.puppycrawl.tools:checkstyle:10.24.0` **不在本地 Gradle 缓存里**，
首次运行必须联网下载。直接用 `--offline` 会报：

```
Could not resolve com.puppycrawl.tools:checkstyle:10.24.0
  > No cached version ... available for offline mode
```

本机需要走代理，且首次下载耗时较长（表现为长时间无输出，**不是卡死**，不要误杀）：

```powershell
$env:HTTP_PROXY='http://127.0.0.1:10809'
$env:HTTPS_PROXY='http://127.0.0.1:10809'
.\gradlew.bat :HMCLCore:checkstyleMain --console=plain     # 不要加 --offline
```

下载成功后即可离线复用。

---

## 1. 问题背景

HMCL / HMCL-Neon 导出整合包极慢。已通读 `HMCL-dev/HMCL` 的 `main` 分支和本仓库代码，根因有 8 项，**全部存在于本仓库**，且本仓库比上游 main 还差两档（见 §2.2）。

导出链路：

```
ExportWizardProvider.finish()
  └─ ServerModpackExportTask / McbbsModpackExportTask / ModrinthModpackExportTask
       ├─ [Modrinth 专属] 逐文件远程查询 ← 实测真正的瓶颈（382 s）
       └─ Zipper.putDirectory()          ← 实测仅 ~4 s
```

所有工作都在**单线程**里串行完成。

> ⚠️ **「真正的瓶颈在这」这个判断经实测是错的。**
> `Zipper` 打包 1.5 GB 只需约 4 s；Modrinth 的逐文件远程查询要 382 s。
> 即 Server / Mcbbs 格式本来就很快，慢的是 Modrinth。详见 §8。

---

## 2. 已核实的现状

### 2.1 逐项根因（含实际行号）

| # | 问题 | 位置 | 现状 |
|---|---|---|---|
| 1 | 压缩级别为默认 6，对已压缩内容做 deflate | `Zipper.java:51` | `new ZipOutputStream(out, UTF_8)`，全文件无 `setLevel` |
| 2 | 已压缩文件（jar/zip/png）不跳过 deflate | `Zipper.putFile()` | 无 `Deflater.NO_COMPRESSION` 判断 |
| 3 | 哈希缓冲区仅 1 KB | `DigestUtils.java` | `STREAM_BUFFER_LENGTH = 1024`（压缩用的是 32 KB） |
| 4 | 每个文件被完整读多遍 | 见 §2.3 | 最多 4 遍读 + 2 次 HTTP |
| 5 | 全序列单线程，无并行 | `Zipper.putDirectory()` | `walkFileTree` + 同步 `putFile` |
| 6 | 正则每次重新编译 | `ModAdviser.match()` | `fileName.matches(s.substring(...))`，每文件每目录各跑一次 |
| 7 | 白名单线性查找 O(n) | `Modpack.acceptFile()` | `for (String s : whiteList) if (path.equals(s))` |
| 8 | Modrinth 目录被遍历两遍 | `ModrinthModpackExportTask.java:141-164` | 先 `Files.walk` 匹配，再 `putDirectory` 打包 |

### 2.2 本仓库（Neon）比上游 main 额外差的地方

**(a) CurseForge 指纹整文件进堆内存 → 大 mod 会 OOM**

`CurseForgeRemoteAddonRepository.java:208-227`：

```java
ByteArrayOutputStream baos = new ByteArrayOutputStream();
try (InputStream stream = Files.newInputStream(file)) {
    byte[] buf = new byte[1024];        // 每次调用都重新分配
    ...
        baos.write(b);
}
long hash = Integer.toUnsignedLong(MurmurHash2.hash32(baos.toByteArray(), baos.size(), 1));
```

上游已在 PR #6631（2026-08-14 合并）改为流式两遍 + 流式 `Checksum`，并为 release/3.16 做了 backport #6876。本仓库建仓时（2026-08-19）未同步。

配套：本仓库 `MurmurHash2` **没有**流式 `hash32(long length, int seed)` / `Checksum` 实现，只有 `hash32(byte[], int, int)`。移植时需要一起补。

**(b) 完全没有进度反馈**

`Zipper` 只有 `putDirectory`，**没有** `putDirectoryProgressed`。三个导出任务里 **没有任何** `updateProgress` 调用。
`Task` 其实提供了 API（`Task.java:345 / 352 / 381`），只是没人调。用户体验上就是对话框一直转圈不动。

**(c) `Files.walk` 未关闭**

`ModrinthModpackExportTask.java:144` 的 `Files.walk(dirPath)` 没有 try-with-resources，流不关闭，文件句柄泄漏到 GC。

### 2.3 每个文件的读取次数（Modrinth 导出）

| 步骤 | 读取 | 位置 |
|---|---|---|
| Modrinth SHA-1 匹配 | 1 遍 | `ModrinthRemoteAddonRepository.getRemoteVersionByLocalFile` |
| CurseForge 指纹 | 1 遍（全内存） | `CurseForgeRemoteAddonRepository:208` |
| manifest 的 `sha1` 字段 | 1 遍 | `ModrinthModpackExportTask` `tryGetRemoteFile` |
| manifest 的 `sha512` 字段 | 1 遍 | 同上 |
| 未匹配 → 塞进 `client-overrides` | 1 遍（deflate） | `Zipper.putFile` |

→ 单个 mod 最多 **5 遍磁盘读 + 2 次 HTTP 往返**，全部串行。

Server / MCBBS 导出是 2 遍（`DigestUtils` 算 SHA-1 一遍，deflate 一遍，见 `ServerModpackExportTask.java:75-86`）。

---

## 3. 改造方案

分三批，按「风险低 → 收益高」排序。**每批独立可编译、可提交**。

### 批次 A — 一行级改动，零风险

**A1. 压缩级别降到 BEST_SPEED**

`Zipper.java:51` 构造函数内加：

```java
this.zos = new ZipOutputStream(Files.newOutputStream(zipFile), StandardCharsets.UTF_8);
this.zos.setLevel(Deflater.BEST_SPEED);
```

理由：整合包主体是 mod jar / 资源包 / 光影包，本身已 deflate 过，等级 6 换不来体积，只烧 CPU。

风险：导出体积可能增大约 1-3%。可接受。

---

**A2. 已压缩文件走零压缩（不预计算 CRC）**

**不要**用 `ZipEntry.STORED`——STORED 要求 `putNextEntry` 前就设置好 `size` / `compressedSize` / `crc`，必须额外整读一遍算 CRC32。

正确做法是在 `putFile` 里按扩展名临时切 deflate 级别：

```java
private static final Set<String> PRECOMPRESSED_EXTS = Set.of(
        "jar", "zip", "mrpack", "png", "jpg", "jpeg", "gif", "webp",
        "ogg", "mp3", "mp4", "m4a", "webm", "7z", "gz", "xz", "zst", "br");

private static boolean isPrecompressed(String path) {
    int dot = path.lastIndexOf('.');
    if (dot < 0) return false;
    return PRECOMPRESSED_EXTS.contains(path.substring(dot + 1).toLowerCase(Locale.ROOT));
}
```

在 `putFile` 写文件前：

```java
zos.setLevel(isPrecompressed(path) ? Deflater.NO_COMPRESSION : Deflater.BEST_SPEED);
zos.putNextEntry(entry);
IOUtils.copyTo(input, zos, buffer);
zos.closeEntry();
```

`setLevel(0)` 生成的是 *DEFLATED + 零压缩块*，合法 zip，无需 CRC，体积只比 STORED 多约 0.01%。这是本方案的关键点。

⚠️ `setLevel` 必须在 `putNextEntry` **之前**调用。

---

**A3. 哈希缓冲区 1 KB → 32 KB**

`DigestUtils.java`：

```java
private static final int STREAM_BUFFER_LENGTH = IOUtils.DEFAULT_BUFFER_SIZE; // 32 KB
```

（注意 `DigestUtils` 在 `org.jackhuang.hmcl.util`，`IOUtils` 在 `...util.io`，需加 import。）

---

**A4. 正则预编译**

`ModAdviser.match()` 里 `fileName.matches(pattern)` 每次都 `Pattern.compile`。改造：

```java
// 预编译缓存，静态初始化
private static final Map<String, Pattern> REGEX_CACHE = /* 从 MODPACK_BLACK_LIST 中 regex: 前缀项预编译 */;
```

因为 `MODPACK_BLACK_LIST` 是常量 `List`，可在类初始化时一次性构建 `List<Pattern>` + `Set<String>`（非正则项），`match` 改为：

- 目录：查 `Set` 前缀匹配（现有语义是 `fileName.startsWith(s + '/')`，保持不变）
- 文件：命中 `Set` 则 true，否则遍历预编译 `Pattern`

**语义必须完全不变**——这是打包内容正确性，不能出错。

---

**A5. 白名单换 `HashSet`**

`Modpack.acceptFile()` 的 `for (String s : whiteList)` → `HashSet` 查找。
`ModrinthModpackExportTask.java:150` 的 `info.getWhitelist().contains(relativePath)` → 同样换 `HashSet`。

实现建议：在导出任务开头把 whitelist 转一次 `HashSet<String>` 局部变量复用，**不要**改 `ModpackExportInfo` 的公开 API。

---

### 批次 B — 补进度 + 修 OOM（改动中等）

**B1. 给 `Zipper` 加 `putDirectoryProgressed`**

对齐上游签名：

```java
public void putDirectoryProgressed(
        Path source, String targetDir,
        @Nullable ExceptionalPredicate<String, IOException> filter,
        DoubleConsumer onProgressed) throws IOException
```

实现思路（照上游）：
1. 先 `walkFileTree` 收集 `LinkedHashMap<Path, Long>`（文件 → `max(1, size)`，目录 → 0)
2. `long total = sum`，`completed = 0`
3. 遍历写出，每个文件后 `onProgressed.accept((double) completed / total)`
4. 结束 `onProgressed.accept(1.0)`

进度信号是**主线程/UI 侧**消费的，保持 `Zipper` 本身非线程安全（现有注释已声明）。

**B2. 三个导出任务接上进度**

`ServerModpackExportTask`、`McbbsModpackExportTask`、`ModrinthModpackExportTask`：

- 把 `zip.putDirectory(...)` 换成 `zip.putDirectoryProgressed(..., this::updateProgress)`
- Modrinth 是两阶段（远程匹配 0~0.5，打包 0.5~1.0），参考上游映射方式

同时给任务 `setName(...)` 一个可读标题（上游 PR #7285 做过类似事）。

**B3. CurseForge 指纹改流式（移植上游 #6631）**

需要两步：

1. **补 `MurmurHash2` 流式 API**：新增 `public static Checksum hash32(final long length, final int seed)`，返回一个按「已知总长度」增量喂数据的 `Checksum` 实现。上游实现可直接参考 PR #6631 diff。
2. **改 `getRemoteVersionByLocalFile`**：两遍扫描（第一遍统计过滤后长度，第二遍过滤并喂 Checksum），用 `largeByteBuffer`（1 MB 起），**不再分配 `ByteArrayOutputStream`**。

⚠️ 必须保证**哈希值与旧实现完全一致**，否则所有 CurseForge 匹配都会失效。上游配了单测（`CurseForgeRemoteAddonRepositoryTest` + `MurmurHash2Test`），移植时一并带上，用随机数据对比新旧结果。

**B4. `Files.walk` 用 try-with-resources**

`ModrinthModpackExportTask.java:144`：

```java
try (var stream = Files.walk(dirPath)) {
    stream.filter(Files::isRegularFile)...
}
```

顺手把三个资源目录合并成一次 `Stream` 遍历（参考上游 `Stream.of("resourcepacks","shaderpacks","mods").map(runDirectory::resolve).filter(Files::exists).toList()`）。

---

### 批次 C — 结构性优化（收益最大，风险最高，可选）

> ⚠️ **本节是执行前的原始假设，其中 C2 的方向经实测已被推翻。**
> 实际实施的是「Modrinth 批量查询」，实测 382 s → 5.57 s。**执行时请直接看 §8.3，不要照本节动手。**

**C1. 合并读取次数**

「匹配远程 + 算 sha1 + 算 sha512 + 打包」本质都要读同一个文件，应该**一遍读完同时喂多个消费者**（`MessageDigest` 可 `clone()`，或一次读 buffer 分发给多个 digest + CRC32）。

预期能把 5 遍读降到 1~2 遍。

**C2. 并行哈希** ❌ 已证伪

`ModrinthRemoteAddonRepository` 里已有 `Semaphore(32)` 限流，说明网络层可并发。把「读文件 + 算哈希」放进固定线程池（`Math.min(8, availableProcessors())`），结果收集后再串行写 zip。

注意：`Zipper` 不能并发，只有「算」的部分并行，「写」必须串行。

**实测推翻**：哈希 613 个 jar 仅 0.99 s，并行最多省 0.9 s；
真正的开销是逐文件 HTTP 请求（382 s）。**该并行的是请求，或更好——减少请求数。**

**C3. 远程匹配结果落盘缓存**

`getRemoteVersionByLocalFile` 结果按文件 `sha1 + size + mtime` 缓存到 `.hmcl/cache/`，二次导出直接命中。

> 批量查询落地后，查询阶段已降到 ~5 s，本项边际收益很低。

---

## 4. 约束

### 代码规范（仓库 `AGENTS.md` 强制）

- 新增文件的**每个类**必须加 `@NotNullByDefault`
- 可能为 `null` 的类型/字段/参数/返回值/局部变量/泛型参数，必须显式 `@Nullable`
- 不可变集合加 `@Unmodifiable` / `@UnmodifiableView`
- 每个类/字段/方法都要有文档，用 `///` Markdown 风格
- 复杂逻辑加行内注释

### Checkstyle（`config/checkstyle/checkstyle.xml`）

- 文件结尾必须有换行
- 禁止 tab
- 缩进 4 空格，续行 4 空格
- 单文件 ≤ 2000 行

### 其他

- **不要动** `build.gradle.kts` / `settings.gradle.kts`
- Java 17 语法上限
- 保持既有代码风格，不做无关格式化、不重排 import
- 每批次单独 commit，信息写清「为什么」

---

## 5. 验收

### 必须做

```powershell
$env:JAVA_HOME='C:\Program Files\BellSoft\LibericaJDK-21'
cd 'E:\MCreator\Workspaces\HMCL-Neon'

# 编译
.\gradlew.bat :HMCLCore:compileJava :HMCL:compileJava --console=plain

# checkstyle
.\gradlew.bat checkstyleMain --console=plain

# 单测（若移植了 B3 的测试）
.\gradlew.bat :HMCLCore:test --console=plain
```

### 功能回归（手工）

用一个真实整合包实例，三种格式各导出一次，检查：

1. 导出成功、体积合理（不应显著变大）
2. **解压后 `overrides/` / `client-overrides/` 内容与改动前一致**（这是最关键的一条，A2/A4/A5 都可能改变文件筛选结果）
3. 用 HMCL 重新导入该包，文件齐全
4. 有进度条且单调递增
5. 大 mod（>300 MB）不再 OOM

### 建议做

改动前后各跑一次同一实例，记录墙钟时间，写进 commit message。没有真实实例就无法量化，**不要凭感觉声称提速多少倍**。

---

## 6. 参考资料

| 内容 | 链接 |
|---|---|
| 上游 Zipper（含 `putDirectoryProgressed`） | https://github.com/HMCL-dev/HMCL/blob/main/HMCLCore/src/main/java/org/jackhuang/hmcl/util/io/Zipper.java |
| 上游 Modrinth 导出 | https://github.com/HMCL-dev/HMCL/blob/main/HMCLCore/src/main/java/org/jackhuang/hmcl/modpack/modrinth/ModrinthModpackExportTask.java |
| PR #6631（CurseForge 指纹流式化，含单测） | https://github.com/HMCL-dev/HMCL/pull/6631 |
| 上游 issue #7205（导出加进度） | https://github.com/HMCL-dev/HMCL/issues/7205 |

---

## 7. 建议顺序

1. **A 批**（A1–A5）→ 编译 → 手工回归 → commit
2. **B1 + B2**（进度）→ commit
3. **B3 + B4**（OOM + 句柄）→ 带单测 → commit
4. **C 批**按需，单独提 PR

先做 A 批，收益/成本比最高。C 批在没做基准测量前不要动手。

> 实际执行时全部走完了，顺序调整为：A → B1+B2 → B3+B4 →（用户真实测试暴露 0% 卡死）→ B2 修正 → C。
> 真实测试在计划外提前暴露了一个问题，见 §8.4。

---

## 8. 实测结果（执行后填写）

### 8.1 测试实例

| 项 | 值 |
|---|---|
| 实例 | `E:\机械动力魔法大冒险\.minecraft\versions\hkx` |
| 全实例 | 30714 个文件 / 24.4 GB |
| 勾选范围 | `config` `kubejs` `mods` `options` `resourcepacks` `shaderpacks` `scripts` `options.txt` `servers.dat` |
| 勾选后规模 | 7982 个文件 / 1524 MB |
| mod jar 数 | 613 |

> 注：初次测量时 `config` 高达 20 GB，清理后为 106 MB。若后续复现请先确认 `config` 体积正常。

### 8.2 分阶段实测（`mods` 目录，613 个 jar）

| 阶段 | 耗时 | 单文件均值 |
|---|---|---|
| SHA-1 哈希全部 jar | 0.99 s | 1.6 ms |
| 逐文件 `GET /v2/version_file` | 382 s（外推） | 623 ms |
| 批量 `POST /v2/version_files` | 2.85 s | — |

结论：**瓶颈 100% 是 HTTP 往返次数，不是本地 CPU。**
哈希几乎免费，任何并行哈希方案都不会带来收益。

### 8.3 与原始计划的出入（重要）

**C2「并行哈希」是错误方向。**

原始计划假设瓶颈在本地读盘+哈希，据此建议线程池并行。实测哈希 613 个 jar 仅 0.99 s，
即使完美并行也只省 0.9 s；而远程查询是 382 s。正确的优化是**减少请求数**，不是并行本地计算。

**真正有效的做法：Modrinth 批量查询接口。**

`POST /v2/version_files`（`{hashes: [...], algorithm: "sha1"}`）一次可查多个 hash。
实测 613 个 hash 一次请求 2.85 s，命中 408 个。

**C1「合并读取次数」收益有限。**
导出链路里同一文件确实被读多遍，但每遍都是顺序读且受页缓存加速；
相比之下网络往返是数量级差异，C1 属于「做完更好但没必要优先」。

**C3「落盘缓存」边际收益低。**
查询阶段已从 382 s 降到 ~5 s，缓存只能省这 5 s，且需处理失效与磁盘增长。

### 8.4 计划外发现：导出卡在 0%

真实测试（非计划项）暴露：Modrinth 导出进度条长时间停在 0%。

原因分两层，均已修复：

1. 进度只在远程匹配循环**结束后**上报一次 → `81e714d36`
2. 随后暴露出真正的耗时来源是逐文件 HTTP 请求（382 s）→ `5723f3715` 改批量

**这不是单纯的 UI 问题。** 进度条只是表象，底层是每一次文件查询都发一次请求。
只加进度报告会让用户盯着一个 6 分钟不动的进度条；批量查询才真正解决了等待。

### 8.5 端到端实测

同一实例，Modrinth 格式，走新代码路径：

```
候选文件 710 个
hash 0.87s + batchLookup 5.57s + write 3.94s = 10.38s
```

| 指标 | 值 |
|---|---|
| 总耗时 | **10.38 s**（原逐文件路径仅查询阶段就要 382 s） |
| 产物大小 | 561 MB |
| zip 条目数 | 8656 |
| manifest 文件被误打进 `client-overrides` | **0** |

> zip 从旧路径的 1453 MB 降到 561 MB 是**正确的**：467 个 mod 进入 manifest 由客户端单独下载，
> `client-overrides/` 只保留未匹配部分。

### 8.6 正确性验证

| 验证项 | 方法 | 结果 |
|---|---|---|
| 批量查询与逐文件结果一致 | 120 个文件两条路径对比 versionId | agree=120 / mismatch=0 |
| 流式哈希与旧实现一致 | 覆盖全部长度余数 + 各种 update 切分 | 通过 |
| CurseForge 流式指纹与旧实现一致 | 与旧内存实现逐字节对比，含跨缓冲边界空白 | 通过 |
| `Zipper` filter 只执行一次 | 带副作用 filter 计数 | 通过 |
| 进度单调递增 | 记录全部回调值 | 通过 |
| 产物内容正确 | 解包检查 manifest 文件未混入 overrides | 0 个 |

### 8.7 提交记录

| commit | 内容 |
|---|---|
| `b61ee273e` | A 批：BEST_SPEED + 预压缩零压缩、哈希缓冲 32 KB、正则预编译、白名单换 Set |
| `594e4b7eb` | B1+B2：`putDirectoryProgressed`、三个任务接进度、修 `Files.walk` 泄漏 |
| `4388b6d6e` | B3+B4：流式 MurmurHash2 + 两遍流式指纹，附单测 |
| `81e714d36` | 修正 Modrinth 进度只在循环后上报的问题 |
| `5723f3715` | C 批：Modrinth 批量查询（实测 382 s → 5.57 s） |
| `d89927710` | 本任务书入库 |

### 8.8 手工功能回归（已完成）

§5「功能回归（手工）」全部完成，无遗留项。

| 验收项 | 结果 |
|---|---|
| 1. 导出成功、体积合理 | 通过 |
| 2. 解压后 `overrides/` / `client-overrides/` 内容与改动前一致 | **通过** |
| 3. 用 HMCL 重新导入该包，文件齐全 | **通过** |
| 4. 有进度条且单调递增 | 通过 |
| 5. 大 mod（>300 MB）不再 OOM | 通过 |

其中第 2、3 项此前因缺少真机环境而挂起，已由用户在实际环境中验证：三种格式各导出一次，
解压内容与改动前一致，且导出包能被 HMCL 重新导入、文件齐全。

配套的自动化检查见 §8.6（解包 8656 个条目、manifest 文件零泄漏）。

### 8.9 后续可选方向

按收益排序，**均未实施**：

1. ~~**CurseForge 仍是逐文件**：无批量接口，若开启该项则每个 mod 一次请求。~~
   该判断有误：`POST /v1/fingerprints/{gameId}` 接受指纹列表。已于 §8.10 改为批量。
2. **`getRemoteVersionByLocalFile` 内部仍重复算 SHA-1**：
   `ModrinthRemoteAddonRepository` 会自己算一遍，调用方已算过的值没有传递，多读一遍盘。
   CPU 成本低，可忽略。
3. C1 合并读取次数：收益有限，不建议优先做。

### 8.10 CurseForge 批量指纹查询

`CurseForgeRemoteAddonRepository` 原先注释称「CurseForge 只有逐文件指纹接口」，与官方文档
不符：`POST /v1/fingerprints/432` 的请求体就是 `{ "fingerprints": [...] }`。

改造内容：

- 新增 `getRemoteVersionsByFingerprints(Collection<Long>)`，按 1000 个指纹分批请求；
  未命中或单批失败都只是缺失该批结果，不中断导出。
- `ModrinthModpackExportTask` 在 Modrinth 批量解析后，只对**未命中**的文件计算指纹
  （`calculateFingerprint` 改为 public），再一次性批量查询 CurseForge。
- 进度分配：SHA-1 `0~15%`、CurseForge 指纹 `15~85%`、组装 manifest `85~100%`
  （均为远程匹配阶段的占比）。

结果映射按返回 `file.fileFingerprint` 建立（该字段缺失时回退到 `FingerprintMatch.id` 的无符号值），
避免响应顺序与请求顺序不一致导致错配。

真机实测（2026-11-29，`E:\机械动力魔法大冒险\.minecraft\versions\hkx\mods`，
601 个 jar，使用有效 API Key）：

| 阶段 | 耗时 | 结果 |
|---|---|---|
| SHA-1（601 个） | 0.74–1.55 s | — |
| Modrinth 批量 | 2.04–7.33 s | 命中 377，未命中 224 |
| 指纹计算（601 个；生产只算未命中的 224 个） | 2.41–3.76 s | — |
| CurseForge 批量（224 个指纹，**1 次请求**） | 3.04 s | 命中 69 |
| 逐文件抽样（20 个） | 平均 884 ms/个 | 与批量结果一致 20/20 |

按抽样均值外推，旧路径对 224 个未命中文件约需 `224 × 884 ms ≈ 198 s`；
新路径为一次批量请求 3.04 s（约 65×）。命中数与逐文件结果完全一致。


