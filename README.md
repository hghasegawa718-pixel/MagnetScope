# 磁迹 MagnetScope

<p align="center">
  <b>轻量、纯净、极速的原生 Android 多源磁力聚合搜索引擎</b><br/>
  <sub>零广告 · 零遥测 · 零账号体系 · 零 Gradle 依赖 · 最低支持 Android 7.0 (API 24) · 安装包仅 ~790 KB</sub>
</p>

<p align="center">
  <a href="https://github.com/hghasegawa718-pixel/MagnetScope/releases/latest">
    <img src="https://img.shields.io/badge/Release-v0.1.802-0d9488?style=for-the-badge" alt="Latest Release"/>
  </a>
  <img src="https://img.shields.io/badge/Android-7.0%2B%20(API%2024--35)-3ddc84?style=for-the-badge&logo=android&logoColor=white" alt="Android 7.0+"/>
  <img src="https://img.shields.io/badge/Tests-169%20Suites%20%2F%204201%20Checks-2563eb?style=for-the-badge" alt="Tests"/>
  <img src="https://img.shields.io/badge/License-MIT-f59e0b?style=for-the-badge" alt="MIT License"/>
</p>

---

## 简介

**磁迹（MagnetScope）** 是一款使用纯原生 Java 编写的 Android 聚合磁力检索客户端。它并行检索全球 **270+ 个公开种子与磁力索引源**（涵盖通用软件、欧美影视剧集、动漫番剧、学术数据集、无损音乐、电子书及多语种公开站点），在设备本地完成 **BTIH / BTMH 哈希归一化合并、多源交叉印证、剧集同集折叠与智能相关度排序**，并将磁链或 `.torrent` 原文件一键移交外部下载器（如 Flud、LibreTorrent、1DM、迅雷等）。

安装包体积仅约 **808 KB**，无内置下载内核、无后台常驻服务、无任何数据收集或商业遥测。

## 下载安装

直接前往 [**Releases 页面**](https://github.com/hghasegawa718-pixel/MagnetScope/releases/latest) 下载最新签名版 APK 安装即可（Android 7.0 及以上系统均可运行）。

---

## 核心特性

### 1. 大规模并行检索与毫秒级流式首屏
- **分层极速调度（Tiered Fastest-First）**：基于本地指数加权移动平均（EWMA）记录各搜索源历史延迟，最快且有产出的高速源优先占据并发工作槽位，**2–3.5 秒内即可交付首波高相关结果**，慢速源在后台无感补齐合并。
- **跨站哈希去重与信息互补**：自动将 40 位十六进制 BTIH、32 位 Base32 BTIH 及 BitTorrent v2 BTMH 归一化为统一身份键。多站命中同一资源时自动合并 Tracker 列表、文件清单、文件大小、做种数与收录时间，并支持「种子直链优先」置顶。
- **同名异链归档与剧集智能折叠**：自动识别同剧集不同分辨率/压制组版本并支持一键折叠；完全同名但不同哈希的资源自动归档，方便在详情页切换核验。

### 2. 四态健康度核算与自愈韧性引擎
- **零噪音状态面板**：顶部折叠栏实时汇总检索进度，区分「有产出」「配置跳过」「上游站点客观受限跳过（WAF/403/429/链路超时）」与「客户端内部异常」，外部站点防爬或超时如实透明标注原因且不污染异常计数。
- **3 连败自动熔断与 10 分钟自愈重探**：连续 3 次不可达的上游源自动进入 10 分钟冷却窗口，避免拖慢后续搜索；冷却到期后自动恢复探测。
- **自动备用镜像接管**：主域名受阻时自动按延迟优先级调度同源备用镜像无缝接管，并提供一键「停用连败源」与「重试未完成来源」。

### 3. 强大的搜索快捷语法与场景预设
在搜索框中可直接组合使用高级语法：

| 语法示例 | 作用说明 |
| :--- | :--- |
| `ubuntu "24.04"` | 双引号精确短语匹配，结果标题或文件名必须完整包含 `24.04` |
| `movie 1080p -cam -ts` | 排除包含 `cam` 或 `ts` 的抢先版结果 |
| `linux seeds:10` | 仅保留站方报告做种数 ≥ 10 的结果 |
| `archive min:500MB max:10GB` | 按文件体积区间精确过滤（支持 `MB` / `GB` / `TB`） |
| `debian @nyaa` 或 `anime @sukebei` | `@来源名/ID` 定向单源或多源（逗号分隔）秒级检索 |
| `eztv:latest` | 直接拉取最新美剧发布流 |

内置 **全部 / 极速精选 / 本机畅通 / 影视剧集 / 动漫番剧** 等场景预设芯片，点击即可秒切参与检索的站点集合。

### 4. 完备的磁链工具箱与离线能力
- **本地 `.torrent` 种子解析与导入**：完整解析 Bencode 结构、文件树与 `private` 私有种子标记（严格保护私有种子，禁止将其降级转换为公开无标记磁链泄漏）。
- **剪贴板批量提取磁链**：一键从任意长文本或网页复制内容中提取全部合法磁链与 40 位哈希并生成结果列表。
- **多选批量操作与离线大容量二维码**：支持全选/多选批量复制、收藏、导出 `.txt` 以及纯本地生成最高支持 **2952 字节** 的离线 QR 码，方便跨设备扫码传链。
- **明暗双主题与最近会话秒开缓存**：内置清爽亮色与护眼深色模式，LRU 内存会话缓存支持切回历史查询时 0 网络耗时秒开并恢复滚动位置。

---

## 安全与隐私边界

1. **纯客户端直连架构**：无任何中转后端、无账号登录、无广告 SDK、无统计埋点。搜索词仅发往您在「搜索源」中启用的公开站点，收藏夹与自定义规则 100% 存储在设备本地。
2. **严格的传输与解析安全**：
   - 默认强制 HTTPS 并校验主机名与证书链；针对 Android 7.0 (API 24) 缺失现代根证书的问题，按域名精确锚定官方 ISRG Root X1/X2、GTS Root R4 与 USERTrust/Sectigo 根证书。
   - 内置 canonical host 解析与内网/环回地址拦截（SSRF 防护），阻断恶意重定向与非法协议降级。
3. **诚实标注原则**：界面展示的大小、做种数、发布时间均如实标注来自上游公开索引页，不伪造做种在线状态。

---

## 免 Gradle 极速构建与回归测试

本项目采用零 Gradle、零外部构建服务器的纯工具链脚本，几秒钟即可完成全量编译、Dex 打包、资源链接、4 字节对齐与 APK v2/v3 签名。

### 环境要求
- **JDK 21**（源码兼容级别 `-source 8 -target 8`）
- **Android SDK**（`build-tools/35.0.0` 及 `platforms/android-35/android.jar`）
- **PowerShell 5.1+**（Windows 原生自带）
- 唯一运行时第三方库 `lib/jsoup-1.18.3.jar`（MIT 协议）已随仓内置，无需联网下载依赖。

### 1. 构建签名 APK

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\build.ps1 `
    -JavaHome "C:\path\to\jdk-21" `
    -BuildTools "C:\path\to\android-sdk\build-tools\35.0.0" `
    -AndroidJar "C:\path\to\android-sdk\platforms\android-35\android.jar" `
    -OutputApk ".\MagnetScope-debug.apk"
```

> 未传入 `-SigningKeystore` 时，脚本会在 `build/` 目录自动生成本机开发调试签名密钥（已被 `.gitignore` 严格排除，不会提交入库）并自动完成 `apksigner verify` 与 SHA-256 校验输出。

### 2. 运行全量单元测试套件

项目内置 **169 个测试套件、4,200+ 项断言**，覆盖各站点解析器契约、乱码/空页/验证页识别、分页去重、SSRF 拦截、调度计分与四态健康核算：

```powershell
$env:JAVA_HOME = "C:\path\to\jdk-21"
$env:ANDROID_SDK_ROOT = "C:\path\to\android-sdk"
powershell -NoProfile -ExecutionPolicy Bypass -File .\run-tests.ps1
```

---

## 目录结构

```text
MagnetScope/
├── AndroidManifest.xml       # 应用清单（minSdk 24 / targetSdk 35）
├── assets/                   # 内置只读站点目录配置与第三方开源声明
├── lib/                      # 内置 jsoup-1.18.3.jar（MIT License）
├── res/                      # 应用矢量图标、网络安全配置与官方根证书锚点
├── src/org/magnetscope/app/  # 全部核心引擎、UI 与 150+ 原生搜索源适配器源码
├── tests/                    # 169 个回归测试类与真实页面离线脱敏夹具
├── build.ps1                 # 免 Gradle 一键构建、对齐与签名脚本
├── run-tests.ps1             # 单进程极速批量测试运行器
├── THIRD_PARTY_NOTICES.txt   # 第三方开源组件声明
└── LICENSE                   # MIT 开源许可证
```

---

## 开源许可与免责声明

- 本项目源码以 [MIT License](./LICENSE) 开源；内置 HTML 解析库 [jsoup 1.18.3](https://jsoup.org/) 遵循 MIT License（详见 [THIRD_PARTY_NOTICES.txt](./THIRD_PARTY_NOTICES.txt)）。
- 本软件仅为公开网页与公开 API 的聚合检索客户端工具，**不托管、不存储、不分发任何种子文件或媒体内容**。检索结果均实时来自各第三方公开站点，用户应自行遵守所在地法律法规并尊重版权方合法权益。
