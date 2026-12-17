# MCphone 番茄书源（mcphone-reader-fanqie）

给 [MCphone 在线阅读器](https://www.curseforge.com/minecraft/mc-mods/mcphone-online-reader) 用的番茄小说书源模组。通过阅读器的 `ModBookSource` 接口注册，搜索、发现页榜单、目录、缓存、换源和书签都直接复用阅读器本体的功能。

番茄网页版正文带字体混淆，而且只给前几章试读，写 Legado JSON 规则拿不到完整内容。只有走 App 接口（设备注册、密钥交换、`x-gorgon` / `x-helios` / `x-medusa` 签名、AES 解密）才能取到明文，所以直接做成了独立附属模组。

## 支持情况

能用的功能：

- 聚合搜索（优先走 App 接口并支持翻页，失败时退回网页搜索第一页）
- 书籍详情、完整目录与无限制正文
- 11 个官方榜单：推荐、完本、番茄、黑马、热搜、听书、巅峰、男频高分、男频新上、女频高分、女频新上
- 扫码登录与云书架（登录后「发现」页会多出一个「云书架」分类）
- 官方 AI 听书：解密番茄的 CENC 加密音频并重封装为 Ogg Opus 交给阅读器播放。需要安装 `mcphone-media`，没装会自动回退阅读器本地 TTS

目前没做的：阅读进度回写到番茄账号、真人主播音色（M4A/AAC，缺选音色 UI 入口）、段评。

## 安装与依赖

到 [Releases](https://github.com/Beijingdragon233/mcphone-reader-fanqie/releases) 下载对应 MC 版本和加载器的 JAR 放进客户端 `mods/` 目录。

支持 **1.20.1**（Fabric / Forge，Java 17）、**1.21.1 / 1.21.11**（Fabric / NeoForge，Java 21）、**26.1.2 / 26.2 / 26.3 / 26.4**（Fabric / NeoForge，Java 25），共 14 个目标，共用同一份 `common/` 纯 Java 代码。

需要一起安装的前置：

- [MCphone](https://www.curseforge.com/minecraft/mc-mods/mcphone) `>= 1.12.0`（`26.1.2-fabric` 和 `26.2`–`26.4` 用 [MCphone - More Versions](https://www.curseforge.com/minecraft/mc-mods/mcphone-more-versions)）
- [MCphone 在线阅读器](https://www.curseforge.com/minecraft/mc-mods/mcphone-online-reader) `>= 1.0.0`（以及阅读器依赖的 [MCphone 现代化UI](https://www.curseforge.com/minecraft/mc-mods/mcphone-modernui)）
- 听书可选：[MCPhone Media](https://www.curseforge.com/minecraft/mc-mods/mcphone-media) `>= 0.2.1`（兼容旧名 `mcphone-audio`；NeoForge 端请用 `0.2.1` 及以上）

## 听书音色与配置文件

在书源详情页点开「登录/配置」抽屉就能选听书音色（和扫码登录在同一个面板）。不同书可用的音色列表不一样，这里选的是首选音色名，匹配不到会自动退回官方推荐；如果列表里没有想要的音色，可以在「自定义音色名」里填关键字做包含匹配，填了会优先按这个来。

想给单本书固定音色，直接改 `config/mcphone-fanqie/audio.json`：

```json
{
  "voice": "甜美少女音",
  "perBook": { "6983938353934634020": "成熟大叔音" }
}
```

模组自身的数据都在 `config/mcphone-fanqie/` 下：

- `device.json`：向番茄注册来的设备信息和正文密钥，**别发给别人**
- `account.json`：扫码登录的 Cookie
- `audio.json`：听书音色配置

书架、章节缓存和阅读进度都由在线阅读器统一存在 `config/mcphone-online-reader/`。

## 常见问题

**加载正文报 `tls handshake eof`**
设备注册要连 `i.snssdk.com` 和 `log5-applog-lq.fqnovel.com`，很多代理软件的去广告规则会把这两个域名拦掉。在规则里放行 `snssdk.com` 和 `fqnovel.com`，或者先关掉代理再试。

**突然搜不到结果，或者所有书都拿不到正文**
一般是番茄换签名了，先跑一遍 `./gradlew fanqieLiveSmoke` 确认接口是不是已经失效。App 搜索失效后会退回网页搜索，而网页版是客户端渲染的，搜出来的内容很少。碰到签名变动就需要对照上游参考实现更新 `SignConsts.java` 和 `AppSign.java`。

## 从源码构建与测试

编译前把对应目标版本的 `mcphone-*.jar` 和 `mcphoneonlinereader-*.jar` 放到 `platforms/<mc>-<loader>/libs/` 下（已在 `.gitignore` 中忽略）。如果要跑带听书解码的联网冒烟测试，再把 `mcphone-media-*.jar` 放到仓库根目录 `libs/` 下。

```powershell
# 构建并测试全部 14 个目标（自动匹配本机 JDK 17 / 21 / 25，产物输出到 dist/）
.\build-all.ps1

# 只编其中几个
.\build-all.ps1 -Targets @('26.4-fabric', '26.3-neoforge', '1.20.1-forge') -Offline
```

也可以进单个平台目录直接用 Gradle 跑两个免启动游戏的测试任务：

```bash
cd platforms/26.4-neoforge
./gradlew fanqieSignSelfTest   # 离线跑 123 项签名金标对拍（向量来自 fanqie-desktop）
./gradlew fanqieLiveSmoke      # 真实联网测搜索、目录、设备注册、正文解密和榜单
```

### 维护备忘

核心代码都在 `common/src/main/java/com/mcphone/addon/fanqie/` 下，`SignConsts.java` 由 `tools/gen-sign-consts.ps1` 从 Rust 源码自动生成，改签名时别手改常量表。几个容易踩坑的地方：

- 正文接口有频率限制，代码里固定留了 1 秒请求间隔；刚注册的设备偶尔会返回空响应或 code 110，先退避重试 3 次再考虑换设备，避免白白消耗注册配额。
- 搜索翻页依赖服务端会话，第一页返回的 `search_id`、`next_offset`、`passback`、`plan_id` 必须原样带回，否则会一直重复第一页；缓存里只保留最近 8 个关键词的凭据。
- App 书城榜单服务端一次给全，第二页直接返回空列表让阅读器停下；巅峰榜走官网接口一次拿全后按 30 本一页在本地切。
- 注册用的 Android 设备画像（小米 23127PN0CC / 6.1.7.32）和签名里的版本号是绑死的，改一处要一起改。时间戳让 f13 落进分支 1 时接口不认，会自动顺延 1ms 重签，最多试 32 次。
- 听书音频是 CENC 加密的 MP4（`enca` + `schm=cenc` + `senc` 8 字节 IV），内容密钥由 `video_model.video_list.*.spade_a` 派生（见 `SpadeKey.java`）。解密后的 Opus 帧必须重封装成 Ogg 容器，因为阅读器和 `mcphone-media` 的 MP4 分支只解 AAC。

## 许可与声明

本项目为非官方第三方客户端，与番茄小说及北京字节跳动科技有限公司无关，仅供个人学习与技术研究，请勿用于商业用途或批量抓取、传播受版权保护的内容。

本仓库采用 **GPL-3.0** 协议开源。签名、正文与榜单算法移植自 MIT 协议的 [fanqie-desktop](https://github.com/MoYiC6/fanqie-desktop)，听书密钥派生移植自 GPL-3.0 协议的 [fqapp1](https://github.com/duongden/fqapp1)，详见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。
