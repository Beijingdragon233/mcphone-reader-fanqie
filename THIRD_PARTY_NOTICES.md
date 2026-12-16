# 第三方声明

本模组以 **GPL-3.0** 分发（见 `LICENSE`），因为它包含从同样以 GPL-3.0 分发的
[fqapp1](https://github.com/duongden/fqapp1) 移植的代码。

## fqapp1（GPL-3.0）

Copyright (C) 2026 ch6vip

移植范围：

- `common/src/main/java/com/mcphone/addon/fanqie/data/SpadeKey.java`
  —— 移植自 `rust/src/endpoints/video.rs` 的 `derive_spade_content_key`（听书音频的内容密钥派生）；
- `common/src/main/java/com/mcphone/addon/fanqie/data/CencAudio.java`
  —— CENC 解密与 Ogg Opus 重封装的思路参考该项目（`enca` / `senc` / `cenc-aes-ctr` 的判定方式）。

本模组的签名算法与设备注册流程移植自 **fanqie-desktop**，其许可证为 MIT：

- https://github.com/MoYiC6/fanqie-desktop

```
MIT License

Copyright (c) 2026 fanqie-desktop contributors

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

具体范围：

- `common/src/main/java/com/mcphone/addon/fanqie/data/AppSign.java` 与 `SignConsts.java`
  —— 移植自 fanqie-desktop 的 `src-tauri/src/appsign.rs`（x-gorgon / x-helios / x-medusa 签名）；
- `common/src/main/java/com/mcphone/addon/fanqie/data/AppApi.java`、`Crypto.java`
  —— 移植自同项目的 `src-tauri/src/appapi.rs` 与 `crypto.rs`（设备注册、密钥交换、正文解密）；
- `common/src/main/java/com/mcphone/addon/fanqie/data/WebApi.java`、`Rank.java`、`Account.java`
  —— 移植自同项目的 `webapi.rs`、`rank.rs`、`account.rs`。

`common/src/test/resources/appsign_vectors.json` 也来自 fanqie-desktop（由其参考实现生成的签名金标向量）。

---

`tools/fanqie_all.py` 是上游参考实现，仅用于对拍，不参与构建与打包：

- https://github.com/Daniel4871695/fanqnovel-downloader

```
Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
```

---

运行时依赖的 [MCphone](https://github.com/november521/mcphone) 与
[MCphone 在线阅读器](https://github.com/Beijingdragon233/mcphone-online-reader) 由各自作者授权，本项目只依赖其公开扩展 API。
