# MCphone 番茄书源（mcphone-reader-fanqie）

给 [MCphone 在线阅读器](https://github.com/Beijingdragon233/mcphone-online-reader) 加一个**番茄小说**书源。
它不是 Legado JSON 规则，而是一个独立附属模组：通过阅读器的 `ModBookSource` 扩展 API 注册，
所以聚合搜索、发现页榜单、详情目录、离线缓存、换源、书签这些能力直接复用阅读器的实现。

> ⚠️ 非官方第三方客户端，仅供个人学习与技术研究，严禁商用。数据由你的设备直接向番茄官方服务器请求，
> 本模组不存储、不分发任何小说内容。算法移植自 [fanqie-desktop](https://github.com/MoYiC6/fanqie-desktop)（MIT）。

## 为什么必须做成模组而不是书源 JSON

番茄的**网页版**正文有两道墙：字体混淆（私用区字符靠 woff 映射）和只给开头几章试读。
阅读器的 Legado 规则引擎没有字体反混淆能力，所以网页书源拿不到完整正文。

能拿到明文的只有 **App 接口**（`reading.snssdk.com` / `api5-normal-sinfonline*.fqnovel.com`），
它要求：设备注册 → 密钥交换 → `x-gorgon` / `x-helios` / `x-medusa` 签名 → AES 解密。
这套东西没法写成抓网页的规则，只能写成代码——也就是这个模组。

## 功能

| 能力 | 状态 | 说明 |
| --- | --- | --- |
| 搜索 | ✅ | 优先 App 搜索接口，**支持翻页**；失败时回退网页搜索（仅第一页） |
| 书籍详情 / 完整目录 | ✅ | 网页接口（不需要签名） |
| 正文 | ✅ | App 接口，无章节限制、无字体加密 |
| 发现页榜单 | ✅ | 11 个官方榜单：推荐/完本/番茄/黑马/热搜/听书/巅峰/男频高分/男频新上/女频高分/女频新上（巅峰榜可翻页，其余一页给全） |
| 扫码登录 + 云书架 | ✅ | 登录后「发现」页多一个「云书架」分类 |
| 阅读进度回写 | ❌ | 阅读器没有「进度变化」回调，暂不支持 |
| 听书（官方 AI 朗读） | ✅ | 解密番茄的 CENC 加密音频，重封装成 Ogg Opus 交给阅读器；**需要装 mcphone-audio**，没装则自动回退本地 TTS；音色可在书源详情里选 |
| 听书（真人主播） | ❌ | 那份是 M4A(AAC)，同样加密；解密后交给 mcphone-audio 可以解，但音色选择没有 UI 入口，暂未接 |
| 段评 | ❌ | 桌面端有，这里没做 |

## 支持平台

全部 14 个目标共用同一份纯 Java `common/` 代码（无 Minecraft 版本 API 依赖），Forge / NeoForge 仅额外挂接无客户端依赖的空 `@Mod` 入口类；产物按目标编译至对应 Java 字节码（17 / 21 / 25）并打包对应加载器元数据：

| Minecraft | Loader | Java | 状态 |
| --- | --- | --- | --- |
| 1.20.1 | Fabric / Forge | 17 | ✅ 已验证（编译 + 123 项金标对拍；Forge 已过客户端联调与 JDK 17 联网冒烟） |
| 1.21.1 | Fabric / NeoForge | 21 | ✅ 已验证（编译 + 123 项金标对拍；Fabric 已过 5 模组客户端联调） |
| 1.21.11 | Fabric / NeoForge | 21 | ✅ 已验证（编译 + 123 项金标对拍） |
| 26.1.2 | Fabric / NeoForge | 25 | ✅ 已验证（编译 + 123 项金标对拍） |
| 26.2 | Fabric / NeoForge | 25 | ✅ 已验证（编译 + 123 项金标对拍） |
| 26.3 | Fabric / NeoForge | 25 | ✅ 已验证（编译 + 123 项金标对拍；NeoForge 已过 5 模组客户端与服务端联调） |
| 26.4 | Fabric / NeoForge | 25 | ✅ 已验证（编译 + 123 项金标对拍；Fabric 已过 5 模组客户端联调，NeoForge 已过联网冒烟） |

## 运行依赖

- [MCphone](https://github.com/november521/mcphone) `>= 1.12.0`（26.2~26.4 / 26.1.2-fabric 可用 [MCphone - More Versions](https://www.curseforge.com/minecraft/mc-mods/mcphone-more-versions)）
- [MCphone 在线阅读器](https://github.com/Beijingdragon233/mcphone-online-reader) `>= 1.0.0`（[CurseForge](https://www.curseforge.com/minecraft/mc-mods/mcphone-online-reader)，提供 `ModBookSource` API）
- **听书必需**：[mcphone-media](https://github.com/Beijingdragon233/mcphone-media) `>= 0.2.1`（[CurseForge](https://www.curseforge.com/minecraft/mc-mods/mcphone-media)，兼容旧名 `mcphone-audio`；NeoForge 端请使用 `>= 0.2.1`；番茄音频解出来是 Ogg Opus，阅读器内置解码器只认 WAV/OGG-Vorbis/MP3；没装这个前置就不会提供音频，自动用 TTS 朗读）
- 可选：[MCphone 现代化UI](https://www.curseforge.com/minecraft/mc-mods/mcphone-modernui)（阅读器自己会依赖）

## 构建

仓库根目录提供统一清单 [targets.json](targets.json) 与一键构建脚本 [build-all.ps1](build-all.ps1)（自动按目标切换 JDK 17 / 21 / 25，逐目标执行 `check build --no-daemon`，并将 14 份发布 JAR 与 `SHA256SUMS.txt` 汇总到 `dist/`）：

```powershell
# 构建并自测全部 14 个目标
.\build-all.ps1

# 仅构建指定子集（支持 -Offline 离线模式）
.\build-all.ps1 -Targets @('26.4-fabric', '26.3-neoforge', '1.20.1-forge') -Offline
```

也可以进单个平台目录手动构建：

```bash
cd platforms/26.4-neoforge
./gradlew check build    # 产物在 build/libs/
```

各平台 `platforms/<mc>-<loader>/libs/` 下需放对应版本的两个编译期依赖 jar（已在 `.gitignore` 中忽略）：

| 文件 | 用途 |
| --- | --- |
| `mcphone-*-<mc>-<loader>.jar` | MCphone 主模组（运行期依赖校验 / `runClient`） |
| `mcphoneonlinereader-<mc>-<loader>-*.jar` | 在线阅读器（只用它的 `ModBookSource` 扩展 API） |
| `libs/mcphone-media-*.jar`（仓库根目录可选） | 仅运行 `fanqieLiveSmoke` 验证听书解码时用到（兼容旧版 `mcphone-audio-*.jar`） |

## 自测

两个 Gradle 任务，都不需要启动 Minecraft：

```bash
./gradlew fanqieSignSelfTest   # 签名算法与金标向量逐字对拍（123 项，离线）
./gradlew fanqieLiveSmoke      # 真实联网：搜索 → 详情/目录 → 设备注册 → 正文解密 → 榜单
```

`fanqieSignSelfTest` 用的是 fanqie-desktop 里由参考实现生成的
`appsign_vectors.json`（8 组向量，覆盖 f13 的分支 0 与 2，带/不带 body）。
移植过程中常量表由 `tools/gen-sign-consts.ps1` 从 Rust 源自动生成，避免手抄出错。

`fanqieLiveSmoke` 会真的向番茄发请求（约 5 次），通过后说明整条链路可用。

## 实现说明

```
common/src/main/java/com/mcphone/addon/fanqie/
├── FanqieBookSource.java     ModBookSource 实现：搜索 / 详情 / 正文 / 发现 / 登录
└── data/
    ├── AppSign.java          新版签名 x-gorgon / x-helios / x-medusa（逐字节移植）
    ├── SignConsts.java       签名常量表（由 Rust 源自动生成，勿手改）
    ├── Hashes.java           MD5 / SM3 / hex / base64 / 8 位旋转
    ├── Crypto.java           SHA-512 / AES-CBC / gzip / TTEncrypt（设备注册）
    ├── AppApi.java           设备注册、密钥交换、签名请求、正文解密、App 搜索
    ├── WebApi.java           网页接口：详情、目录、搜索兜底、榜单 cell
    ├── Rank.java             11 个榜单目录
    ├── Account.java          登录 Cookie 与云书架
    ├── SpadeKey.java         从 spade_a 派生听书音频的内容密钥
    ├── CencAudio.java        CENC 解密（AES-128-CTR）+ 重封装成 Ogg Opus
    ├── ChapterParser.java    正文 xhtml → 段落
    ├── Http.java             java.net.http 封装
    └── Store.java            本地存储（config/mcphone-fanqie/）
```

几个和桌面端对齐的细节：

- **请求间隔 1 秒**：正文接口有频率限制，连续翻章会等一会儿；
- **空响应 / code 110 先重试再换设备**：刚注册的设备偶尔会被拒一次，换设备会消耗注册配额，所以先退避重试 3 次；
- **搜索翻页靠服务端会话**：第一页响应里的 `search_id` / `next_offset` / `passback` / `plan_id` 要原样带回，
  否则服务端会重新从第一页给（看起来就是「翻页没反应」）。这些凭据按关键词缓存，只留最近 8 个；
- **榜单翻页**：App 书城的 cell 榜单服务端一次给全、`offset` / `limit` 都不起作用，所以第 2 页起返回空列表
  （阅读器据此停止加载，不会重复第一页）；巅峰榜走官网接口一次拿全，按 30 本一页本地切；
- **设备画像与签名耦合**：注册用的 Android 画像（小米 23127PN0CC / 6.1.7.32）里带版本号，签名里也带，改一处要一起改；
- **签名失败会重签**：`ts` 让 f13 落到分支 1 时接口不认，所以时间戳顺延 1ms 重签，最多 32 次。
- **听书要自己解密**：番茄的音频是 CENC 加密的 MP4（`enca` + `schm=cenc` + `senc` 每样本 8 字节 IV），
  内容密钥由播放信息里 `video_model.video_list.*.spade_a` 派生（一段交错的状态机变换，见 `SpadeKey`）。
  解出来的 Opus 包必须换成 Ogg 容器——阅读器和 mcphone-audio 的 MP4 分支只认 AAC，遇到 Opus 会解析失败。

## 数据存储

| 内容 | 位置 |
| --- | --- |
| 设备注册信息与正文密钥 | `config/mcphone-fanqie/device.json` |
| 登录 Cookie | `config/mcphone-fanqie/account.json` |
| 书籍缓存与进度 | 由阅读器统一管理（`config/mcphone-online-reader/`） |

`device.json` 里的设备号是向番茄注册来的，**不要分享给别人**。

## 听书音色

番茄的 AI 朗读有多个音色（《三体》能选 8 个：升级版（多角色）/ 经典版（多角色）/ 成熟大叔音 /
成熟大叔音升级版 / 甜美少女音 / 开朗青年音 / 清亮青叔音 / 温柔淑女音）。

设置入口在**书源详情页的「登录/配置」抽屉**里（和番茄扫码登录在同一个抽屉）：

| 字段 | 说明 |
| --- | --- |
| 听书音色 | 下拉选择，默认「官方推荐」（= 番茄给这本书推荐的第一个音色） |
| 自定义音色名 | 列表里没有的填这里，按名称**包含**匹配（填「大叔音」能命中「成熟大叔音」）；填了就优先生效 |

音色是按书取的（不同书能选的音色不一样），所以设置是「首选音色名」：对每本书拿它的音色列表去匹配，
匹配不到就退回官方推荐。

想给**某一本**单独设音色，手改 `config/mcphone-fanqie/audio.json`：

```json
{
  "voice": "甜美少女音",
  "perBook": { "6983938353934634020": "成熟大叔音" }
}
```

## 常见问题

**正文加载失败，日志里出现 `tls handshake eof`？**
设备注册会请求 `i.snssdk.com` / `log5-applog-lq.fqnovel.com`，部分代理软件的去广告规则会拦掉这两个域名。
请在代理规则里放行 `snssdk.com` 与 `fqnovel.com`，或临时关闭代理。

**搜索没结果？**
先确认 `fanqieLiveSmoke` 能通过。App 搜索接口如果改了签名，会退到网页搜索，而网页搜索页是客户端渲染的，
结果通常很少——这时候就是接口变了，需要更新签名。

**突然全部取不到正文？**
番茄换签名时就是这样（桌面端 v1.4.2 的更新日志就是「正文又取不到了：番茄换了签名」）。
需要重新对拍参考实现并更新 `SignConsts.java` 与 `AppSign.java`。

## 免责声明

本项目是非官方第三方客户端，与番茄小说及北京字节跳动科技有限公司无任何关联。
仅供个人学习与技术研究，严禁用于商业用途或批量抓取、传播受版权保护的内容。
使用本项目产生的一切后果由使用者自行承担。请支持正版，支持作者。

## 许可

GPL-3.0。因为听书的密钥派生移植自 GPL-3.0 的 [fqapp1](https://github.com/duongden/fqapp1)，
整个项目随之采用同一许可；其余部分（签名、正文、榜单）移植自 MIT 的
[fanqie-desktop](https://github.com/MoYiC6/fanqie-desktop)，详见 `THIRD_PARTY_NOTICES.md`。

