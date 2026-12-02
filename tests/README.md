# 离线行为测试

使用 JDK 21：`./run-tests.ps1 -JavaHome '你的JDK目录'`。

共 126 项检查，覆盖磁链规范化/合并、精确种子 info 字节哈希、私有标记、真实来源解析、空页与失败区分、分页、取消、轮换地址算法、请求节流和 429 不重试。新增来源检查覆盖 RUTOR、BTGoogle 与 CiLiGeGe 的实际响应，包括异步生成页、耗尽页、详情与磁链哈希冲突、重复 tracker 合并、Nuxt 空页引用的边界与循环拒绝，以及未验证分页的明确限制。测试不会联网。

原始响应中与解析无关的脚本、广告、样式和布局已经移除，提取选择器和原始/派生 SHA-256 在 `fixtures/provenance.json`、`fixtures/new-sources/provenance.json` 和 `fixtures/ciligege/provenance.json`。发布页仅保留 CONFIG 数据声明，CiLiGeGe 仅解析 inert JSON，测试不会执行第三方脚本。独立 `protocol-evidence.json` 保留站方磁链模板与详情500的边界。

依赖：主项目 jsoup 1.18.3；桌面 JVM 测试使用 Maven Central 的 `org.json:json:20240303`，见 `tests/lib/json-20240303.jar`。Android 构建使用系统自带 org.json，不打包此测试 jar。测试是桌面 JVM 验证，不能替代 Android 设备验收。

0.1.4另加入番号楼40项、移花宫37项合同检查，覆盖真实空页/错误页、详情来源固定、重复容器、Unicode表单编码及分页/取消边界。源目录的完整runner已覆盖两站；NamedSourcesLiveProbe.java是显式联网探针，不属于离线runner，不自动请求网络。所有JVM检查均不能代替安卓验收。
