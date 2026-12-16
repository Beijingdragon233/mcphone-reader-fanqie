package com.mcphone.addon.fanqie.data;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Pattern;

/**
 * 番茄 App 接口客户端：设备注册 → 密钥交换 → 签名请求 → 正文解密。
 *
 * <p>对应 fanqie-desktop 的 {@code appapi.rs}（设备与正文部分）。搜索走网页接口，
 * 见 {@link WebApi}——App 搜索接口要的是旧版 x-argus/x-ladon 签名，暂时没移植。</p>
 */
public final class AppApi {

    private static final String AID = "1967";
    private static final String APP_BASE = "https://reading.snssdk.com/reading";
    private static final String CONTENT_HOST = "https://api5-normal-sinfonlinea.fqnovel.com";
    private static final String REGISTER_URL = "https://log5-applog-lq.fqnovel.com/service/2/device_register/";
    private static final String APP_UA = "com.dragon.read";

    private static final String V2_VERSION_NAME = "6.1.7.32";
    private static final String V2_VERSION_CODE = "61732";
    private static final String V2_CHANNEL = "xiaomi_1967_64";
    private static final String V2_BRAND = "Xiaomi";
    private static final String V2_MODEL = "23127PN0CC";
    private static final String V2_OS_VERSION = "14";
    private static final int V2_OS_API = 34;
    private static final String V2_UA = "com.dragon.read/61732 (Linux; U; Android 14; zh_CN; 23127PN0CC; "
            + "Build/UKQ1.230804.001; Cronet/TTNetVersion:8d40f833 2026-03-03 QuicVersion:21ac1950 2025-11-18)";

    private static final Duration TIMEOUT = Duration.ofSeconds(30);
    /** 正文请求间隔：单章接口实测 1 秒一章连续取没有被限流。 */
    private static final long INTERVAL_MS = 1000;
    /** App 搜索每页条数（接口的 count 参数）。 */
    private static final int SEARCH_PAGE_SIZE = 10;
    private static final int MAX_DEVICES = 3;
    private static final String CACHE_FILE = "device.json";

    public record Device(String deviceId, String installId, String deviceType, String deviceBrand,
                         String cdid, String openudid) {}

    private record Ready(Device device, byte[] key) {}

    private static final AppApi INSTANCE = new AppApi();

    public static AppApi get() {
        return INSTANCE;
    }

    private final Object lock = new Object();
    private Device device;
    private byte[] key;
    private long lastRequestAt;
    private int devicesMade;

    private AppApi() {}

    // ------------------------------------------------------------------ 对外

    /** 取一章正文（已解密为 xhtml 文本）。 */
    public String fetchChapter(String itemId, String bookId) throws IOException {
        // 首次请求偶尔给空包或 code 110（刚注册的设备/密钥还没生效）：隔一会儿重试几次，
        // 仍然不行才换设备——换设备会消耗注册配额
        IOException last = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                return fetchChapterOnce(itemId, bookId);
            } catch (Retryable e) {
                last = e;
                sleepQuietly(700L + attempt * 500L);
            }
        }
        recoverDevice();
        // 换过设备后再给一次机会，避免把「首次请求偶发空包」直接甩给用户
        try {
            return fetchChapterOnce(itemId, bookId);
        } catch (IOException e) {
            throw new IOException("章节接口连续失败（已重新注册设备）：" + e.getMessage(), e);
        }
    }

    /** 可重试的失败：空响应、设备被拒——先重试，别急着重注册设备。 */
    private static final class Retryable extends IOException {
        Retryable(String message) {
            super(message);
        }
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private String fetchChapterOnce(String itemId, String bookId) throws IOException {
        Ready ready = ready();
        waitInterval();
        Map<String, String> extra = new LinkedHashMap<>();
        extra.put("book_id", bookId == null || bookId.isEmpty() ? "0" : bookId);
        extra.put("item_id", itemId);
        Http.Response res = v2Send(ready.device(), CONTENT_HOST + "/reading", "/reader/full/v", extra, null);
        lastRequestAt = System.currentTimeMillis();

        if (res.status() != 200) {
            throw new IOException("章节接口返回 HTTP " + res.status());
        }
        if (res.body().length == 0) {
            throw new Retryable("空响应");
        }
        JsonObject payload = JsonParser.parseString(res.text()).getAsJsonObject();
        int code = payload.has("code") ? payload.get("code").getAsInt() : -1;
        if (code == 110) {
            throw new Retryable("设备被拒（code 110）");
        }
        if (code != 0) {
            throw new IOException("章节接口返回 code " + code + "：" + Json.str(payload, "message"));
        }
        JsonObject item = payload.has("data") && payload.get("data").isJsonObject()
                ? payload.getAsJsonObject("data") : new JsonObject();
        String content = Json.str(item, "content");
        if (content.isEmpty()) {
            throw new IOException("该章没有正文（可能需要购买）");
        }
        if ("Invalid".equals(content)) {
            resetKey();
            throw new IOException("正文密钥失效（已尝试重新注册）");
        }
        byte[] raw = Hashes.base64Decode(content);
        if (raw.length < 16) {
            throw new IOException("正文密文长度异常");
        }
        byte[] plain;
        try {
            plain = Crypto.aesCbcDecrypt(ready.key(),
                    java.util.Arrays.copyOfRange(raw, 0, 16),
                    java.util.Arrays.copyOfRange(raw, 16, raw.length));
        } catch (IOException e) {
            resetKey();
            throw new IOException("正文解密失败（已尝试重新注册密钥）", e);
        }
        int compress = item.has("compress_status") ? item.get("compress_status").getAsInt() : 0;
        if (compress == 1) {
            try {
                plain = Crypto.gunzip(plain);
            } catch (IOException e) {
                resetKey();
                throw new IOException("正文解压失败（密钥可能过期，已尝试重新注册）", e);
            }
        }
        return new String(plain, StandardCharsets.UTF_8);
    }

    /** 提前把设备与密钥注册好，避免第一次翻章时等两次请求。 */
    public void warm() {
        try {
            ready();
        } catch (IOException ignored) {
            // 留到真正用到时再报错
        }
    }

    /**
     * App 搜索接口的第 {@code pageIndex} 页（从 0 开始）。
     *
     * <p>这个接口的翻页不是普通 offset：第一页的响应里带 {@code search_id} / {@code next_offset} /
     * {@code passback} / {@code plan_id}，后续页必须把这些原样带上，否则服务端会重新从第一页给，
     * 看起来就像「翻页没反应」。所以按关键词记住上一页给的会话，下一页接着用。</p>
     */
    public List<JsonObject> searchApp(String query, int pageIndex) throws IOException {
        int page = Math.max(0, pageIndex);
        Map<String, String> extra = new LinkedHashMap<>();
        extra.put("query", query);
        extra.put("count", String.valueOf(SEARCH_PAGE_SIZE));

        if (page == 0) {
            extra.put("offset", "0");
        } else {
            SearchSession session = searchSession(query);
            if (session == null || !session.hasMore()) {
                return new ArrayList<>();
            }
            extra.put("offset", String.valueOf(session.nextOffset()));
            extra.put("search_id", session.searchId());
            if (!session.passback().isEmpty()) {
                extra.put("passback", session.passback());
            }
            if (!session.planId().isEmpty()) {
                extra.put("plan_id", session.planId());
            }
        }

        Http.Response res = v2Send(ready().device(), APP_BASE, "/bookapi/search/page/v/", extra, null);
        lastRequestAt = System.currentTimeMillis();
        if (res.status() != 200 || res.body().length == 0) {
            return new ArrayList<>();
        }
        JsonObject payload = JsonParser.parseString(res.text()).getAsJsonObject();
        if (payload.has("code") && payload.get("code").getAsInt() != 0) {
            return new ArrayList<>();
        }
        rememberSearchSession(query, payload);

        List<JsonObject> books = new ArrayList<>();
        JsonElement data = payload.get("data");
        if (data != null && data.isJsonArray()) {
            for (JsonElement cell : data.getAsJsonArray()) {
                if (!cell.isJsonObject()) {
                    continue;
                }
                JsonElement bookData = cell.getAsJsonObject().get("book_data");
                if (bookData == null || !bookData.isJsonArray() || bookData.getAsJsonArray().size() == 0) {
                    continue;
                }
                JsonElement first = bookData.getAsJsonArray().get(0);
                if (!first.isJsonObject()) {
                    continue;
                }
                JsonObject book = first.getAsJsonObject();
                // book_type 为 1 的是有声书，没有文字正文
                if (!Json.str(book, "book_id").isEmpty() && !"1".equals(Json.str(book, "book_type"))) {
                    books.add(book);
                }
            }
        }
        return books;
    }

    /** 一个关键词的搜索会话：服务端给的翻页凭据。 */
    private record SearchSession(String searchId, int nextOffset, String passback, String planId, boolean hasMore) {}

    private final Map<String, SearchSession> searchSessions = new LinkedHashMap<>();

    private synchronized SearchSession searchSession(String query) {
        return searchSessions.get(query);
    }

    private synchronized void rememberSearchSession(String query, JsonObject payload) {
        boolean hasMore = payload.has("has_more") && payload.get("has_more").isJsonPrimitive()
                && payload.get("has_more").getAsBoolean();
        String searchId = Json.str(payload, "search_id");
        int nextOffset;
        try {
            nextOffset = payload.has("next_offset") ? payload.get("next_offset").getAsInt() : 0;
        } catch (RuntimeException e) {
            nextOffset = 0;
        }
        String passback = Json.str(payload, "passback");
        String planId = Json.str(payload, "plan_id");
        if (!hasMore || searchId.isEmpty() || nextOffset <= 0) {
            searchSessions.remove(query);
            return;
        }
        // 只留最近 8 个关键词的会话，免得长期占内存
        if (searchSessions.size() >= 8 && !searchSessions.containsKey(query)) {
            String oldest = searchSessions.keySet().iterator().next();
            searchSessions.remove(oldest);
        }
        searchSessions.put(query, new SearchSession(searchId, nextOffset, passback, planId, true));
    }

    // ------------------------------------------------------------------ 设备与密钥

    // ------------------------------------------------------------------ 听书

    /** 本书可用的音色。 */
    public record Tone(String key, String kind, String title) {
        public boolean isNarrator() {
            return "narrator".equals(kind);
        }
    }

    /** 一章的音频信息。{@code videoModel} 里带着派生内容密钥所需的 {@code spade_a}。 */
    public record AudioInfo(String mainUrl, String backupUrl, String videoModel, boolean encrypted) {}

    private static final Pattern BIG_NUMBER = Pattern.compile("\"(\\w+)\":(\\d{16,})([,}\\]])");
    private final Map<String, List<Tone>> toneCache = new LinkedHashMap<>();

    /** 本书的音色列表：真人主播（{@code abook:*}）在前，AI 朗读按官方推荐顺序在后。 */
    public List<Tone> audioTones(String bookId) throws IOException {
        synchronized (toneCache) {
            List<Tone> cached = toneCache.get(bookId);
            if (cached != null) {
                return cached;
            }
        }
        Map<String, String> extra = new LinkedHashMap<>();
        extra.put("book_id", bookId);
        JsonObject payload = audioCall("/bookapi/audio/toneinfo/", extra);
        JsonObject data = payload.has("data") && payload.get("data").isJsonObject()
                ? payload.getAsJsonObject("data") : new JsonObject();

        List<Tone> tones = new ArrayList<>();
        for (JsonElement el : WebApi.arrayOf(data, "audio_tones")) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject t = el.getAsJsonObject();
            String abookId = Json.str(t, "abook_id");
            if (abookId.isEmpty()) {
                continue;
            }
            String title = Json.str(t, "title");
            if (title.isEmpty()) {
                title = "真人主播";
            }
            tones.add(new Tone("abook:" + abookId, "narrator", title.replaceFirst("^主播[：:]", "")));
        }
        for (JsonElement el : WebApi.arrayOf(data, "tts_tones")) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject t = el.getAsJsonObject();
            String id = Json.str(t, "id");
            if (id.isEmpty()) {
                continue;
            }
            String title = Json.str(t, "title");
            if (Json.truthy(t, "is_multi_tone")) {
                title = (title.isEmpty() ? "音色 " + id : title) + "（多角色）";
            } else if (title.isEmpty()) {
                title = "音色 " + id;
            }
            tones.add(new Tone(id, "tts", title));
        }
        if (!tones.isEmpty()) {
            synchronized (toneCache) {
                if (toneCache.size() > 16) {
                    toneCache.clear();
                }
                toneCache.put(bookId, tones);
            }
        }
        return tones;
    }

    /** 默认音色：优先 AI 朗读（逐章合成、覆盖全本）；没有 AI 音色时返回空串。 */
    public String defaultTone(String bookId) throws IOException {
        for (Tone tone : audioTones(bookId)) {
            if (!tone.isNarrator()) {
                return tone.key();
            }
        }
        return "";
    }

    /**
     * 按用户在配置里写的音色名挑一个 AI 音色：先精确匹配 key，再按名称包含匹配（例如写「大叔音」
     * 能命中「成熟大叔音」），都不中就退回官方推荐的第一个。
     */
    public String resolveTone(String bookId) throws IOException {
        List<Tone> tones = audioTones(bookId);
        String want = AudioPrefs.voiceFor(bookId);
        if (!want.isEmpty()) {
            for (Tone tone : tones) {
                if (!tone.isNarrator() && tone.key().equals(want)) {
                    return tone.key();
                }
            }
            for (Tone tone : tones) {
                if (!tone.isNarrator() && tone.title().contains(want)) {
                    return tone.key();
                }
            }
        }
        for (Tone tone : tones) {
            if (!tone.isNarrator()) {
                return tone.key();
            }
        }
        return "";
    }

    /** 一章的音频地址与播放信息。 */
    public AudioInfo audioPlayInfo(String itemId, String toneId) throws IOException {
        Map<String, String> extra = new LinkedHashMap<>();
        extra.put("item_ids", itemId);
        extra.put("tone_id", toneId);
        extra.put("pv_player", "-1");
        JsonObject payload = audioCall("/reader/audio/playinfo/", extra);
        JsonElement data = payload.get("data");
        if (data == null || !data.isJsonArray() || data.getAsJsonArray().size() == 0) {
            throw new IOException("这一章暂时没有音频");
        }
        JsonObject info = data.getAsJsonArray().get(0).getAsJsonObject();
        String url = Json.str(info, "main_url");
        if (url.isEmpty()) {
            throw new IOException("这一章暂时没有音频");
        }
        return new AudioInfo(url, Json.str(info, "backup_url"), Json.str(info, "video_model"),
                Json.truthy(info, "is_encrypt"));
    }

    /**
     * 从 {@code video_model} 里找加密流并派生内容密钥。
     *
     * <p>实测结构是 {@code video_model.video_list = {"video_1": {…}}}（对象，不是数组），
     * 每个流对象顶层带 {@code spade_a} 与 {@code encrypt: true}，值就是 playinfo 里的
     * {@code encryption_key}。这里同时兼容数组形式与 {@code encrypt_info} 嵌套写法。</p>
     */
    public static byte[] contentKey(String videoModel, String mainUrl) {
        if (videoModel == null || videoModel.isEmpty()) {
            return null;
        }
        JsonObject model;
        try {
            model = JsonParser.parseString(videoModel).getAsJsonObject();
        } catch (RuntimeException e) {
            return null;
        }
        JsonElement list = model.get("video_list");
        if (list == null) {
            return null;
        }
        List<JsonObject> streams = new ArrayList<>();
        if (list.isJsonArray()) {
            for (JsonElement el : list.getAsJsonArray()) {
                if (el.isJsonObject()) {
                    streams.add(el.getAsJsonObject());
                }
            }
        } else if (list.isJsonObject()) {
            for (String key : list.getAsJsonObject().keySet()) {
                JsonElement el = list.getAsJsonObject().get(key);
                if (el != null && el.isJsonObject()) {
                    streams.add(el.getAsJsonObject());
                }
            }
        }

        byte[] fallback = null;
        for (JsonObject stream : streams) {
            String spadeA = Json.str(stream, "spade_a");
            if (spadeA.isEmpty() && stream.has("encrypt_info") && stream.get("encrypt_info").isJsonObject()) {
                JsonObject enc = stream.getAsJsonObject("encrypt_info");
                if (!Json.truthy(enc, "encrypt")) {
                    continue;
                }
                spadeA = Json.str(enc, "spade_a");
            }
            if (spadeA.isEmpty()) {
                continue;
            }
            byte[] key = SpadeKey.derive(spadeA);
            if (key == null) {
                continue;
            }
            String url = Json.str(stream, "main_url");
            if (mainUrl != null && !mainUrl.isEmpty() && !url.isEmpty() && mainUrl.equals(url)) {
                return key;
            }
            if (fallback == null) {
                fallback = key;
            }
        }
        return fallback;
    }

    private JsonObject audioCall(String path, Map<String, String> extra) throws IOException {
        try {
            return audioCallWithRetry(path, extra, 2);
        } catch (Retryable e) {
            // 重启客户端后旧 device.json 缓存的设备可能已被服务端失效，自动重注册设备再试一次
            recoverDevice();
            sleepQuietly(500);
            try {
                return audioCallWithRetry(path, extra, 2);
            } catch (IOException second) {
                throw new IOException("听书接口连续失败（已重新注册设备）：" + second.getMessage(), second);
            }
        }
    }

    private JsonObject audioCallWithRetry(String path, Map<String, String> extra, int maxAttempts) throws IOException {
        IOException last = null;
        for (int attempt = 0; attempt < maxAttempts; attempt++) {
            if (attempt > 0) {
                sleepQuietly(800L * attempt);
            }
            waitInterval();
            Http.Response res = v2Send(ready().device(), APP_BASE, path, extra, null);
            lastRequestAt = System.currentTimeMillis();
            if (res.status() != 200 || res.body().length == 0) {
                last = new Retryable("听书接口返回空响应（HTTP " + res.status() + "）");
                continue;
            }
            String text = BIG_NUMBER.matcher(res.text()).replaceAll("\"$1\":\"$2\"$3");
            JsonObject payload;
            try {
                payload = JsonParser.parseString(text).getAsJsonObject();
            } catch (RuntimeException e) {
                last = new Retryable("听书接口响应无效");
                continue;
            }
            long code = payload.has("code") ? payload.get("code").getAsLong() : -1;
            if (code == 110L) {
                last = new Retryable("设备被拒（code 110）");
                continue;
            }
            if (code == 101019L) {
                throw new IOException("这个音色暂不支持本章，换一个试试");
            }
            if (code != 0) {
                String message = Json.str(payload, "message");
                throw new IOException(message.isEmpty() ? "听书接口错误 " + code : message);
            }
            return payload;
        }
        throw last != null ? last : new Retryable("听书接口返回空响应");
    }

    private Ready ready() throws IOException {
        synchronized (lock) {
            if (device == null && !loadCache()) {
                device = registerDevice();
            }
            if (key == null) {
                registerKey(device);
                // 刚注册的密钥要一会儿才生效，先等一下，免得用户第一次翻章就吃空包
                sleepQuietly(500);
            }
            saveCache();
            return new Ready(device, key);
        }
    }

    private void recoverDevice() {
        synchronized (lock) {
            if (devicesMade >= MAX_DEVICES) {
                return;
            }
            try {
                device = registerDevice();
                key = null;
                registerKey(device);
                saveCache();
            } catch (IOException ignored) {
                // 交给下一次调用再试
            }
        }
    }

    private void resetKey() {
        synchronized (lock) {
            try {
                key = null;
                registerKey(device);
                saveCache();
            } catch (IOException ignored) {
                // 同上
            }
        }
    }

    private boolean loadCache() {
        String text = Store.read(CACHE_FILE);
        if (text.isEmpty()) {
            return false;
        }
        try {
            JsonObject root = JsonParser.parseString(text).getAsJsonObject();
            JsonObject d = root.has("device") ? root.getAsJsonObject("device") : new JsonObject();
            Device loaded = new Device(Json.str(d, "device_id"), Json.str(d, "install_id"),
                    Json.str(d, "device_type"), Json.str(d, "device_brand"),
                    Json.str(d, "cdid"), Json.str(d, "openudid"));
            // 没有 cdid 的是旧画像注册的设备，新版签名用不了
            if (loaded.deviceId().isEmpty() || loaded.installId().isEmpty() || loaded.cdid().isEmpty()) {
                return false;
            }
            device = loaded;
            String keyHex = Json.str(root, "key");
            if (!keyHex.isEmpty()) {
                key = Hashes.unhex(keyHex);
            }
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private void saveCache() {
        if (device == null) {
            return;
        }
        JsonObject root = new JsonObject();
        JsonObject d = new JsonObject();
        d.addProperty("device_id", device.deviceId());
        d.addProperty("install_id", device.installId());
        d.addProperty("device_type", device.deviceType());
        d.addProperty("device_brand", device.deviceBrand());
        d.addProperty("cdid", device.cdid());
        d.addProperty("openudid", device.openudid());
        root.add("device", d);
        root.addProperty("key", key == null ? "" : Hashes.hex(key));
        root.addProperty("updated_at", System.currentTimeMillis() / 1000);
        Store.write(CACHE_FILE, root.toString());
    }

    private Device registerDevice() throws IOException {
        String cdid = uuid();
        String openudid = randHex(16);
        String reqId = uuid();
        byte[] body = buildRegisterBody(cdid, openudid, reqId).toString().getBytes(StandardCharsets.UTF_8);
        byte[] encrypted = Crypto.ttEncrypt(body);

        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("User-Agent", V2_UA);
        headers.put("Content-Type", "application/octet-stream;tt-data=a");
        headers.put("log-encode-type", "gzip");
        headers.put("sdk-version", "2");
        headers.put("passport-sdk-version", "5051452");
        headers.put("x-vc-bdturing-sdk-version", "4.0.3.cn");
        headers.put("x-ss-dp", AID);
        headers.put("X-SS-STUB", Hashes.md5HexUpper(encrypted));

        String url = REGISTER_URL + "?req_id=" + reqId + "&tt_data=a";
        Http.Response res = Http.post(url, encrypted, headers, TIMEOUT);
        if (res.status() != 200) {
            throw new IOException("设备注册失败：HTTP " + res.status());
        }
        JsonObject payload = JsonParser.parseString(res.text()).getAsJsonObject();
        String deviceId = Json.str(payload, "device_id_str");
        String installId = Json.str(payload, "install_id_str");
        if (deviceId.isEmpty() || installId.isEmpty()) {
            throw new IOException("匿名设备注册失败：响应缺少 device_id / install_id"
                    + "（若提示 tls handshake eof，请检查代理是否拦截了 snssdk.com）");
        }
        devicesMade++;
        return new Device(deviceId, installId, V2_MODEL, V2_BRAND, cdid, openudid);
    }

    private void registerKey(Device dev) throws IOException {
        long deviceId;
        try {
            deviceId = Long.parseLong(dev.deviceId());
        } catch (NumberFormatException e) {
            throw new IOException("设备号不是数字：" + dev.deviceId());
        }
        byte[] iv = randHex(16).getBytes(StandardCharsets.US_ASCII);
        byte[] plain = Hashes.concat(Hashes.le64(deviceId), Hashes.le64(0L));
        byte[] content = Hashes.concat(iv, Crypto.aesCbcEncrypt(Crypto.SHARED_KEY, iv, plain));

        JsonObject body = new JsonObject();
        body.addProperty("content", Hashes.base64(content));
        body.addProperty("keyver", 0);

        Http.Response res = v2Send(dev, APP_BASE, "/crypt/registerkey", new LinkedHashMap<>(),
                body.toString().getBytes(StandardCharsets.UTF_8));
        if (res.status() != 200) {
            throw new IOException("正文密钥注册失败：HTTP " + res.status());
        }
        JsonObject payload = JsonParser.parseString(res.text()).getAsJsonObject();
        JsonObject data = payload.has("data") && payload.get("data").isJsonObject()
                ? payload.getAsJsonObject("data") : new JsonObject();
        String keyB64 = Json.str(data, "key");
        if (keyB64.isEmpty()) {
            throw new IOException("正文密钥注册失败：响应缺少 key");
        }
        byte[] raw = Hashes.base64Decode(keyB64);
        if (raw.length < 16) {
            throw new IOException("正文密钥注册失败：key 长度异常");
        }
        key = Crypto.aesCbcDecrypt(Crypto.SHARED_KEY,
                java.util.Arrays.copyOfRange(raw, 0, 16),
                java.util.Arrays.copyOfRange(raw, 16, raw.length));
    }

    // ------------------------------------------------------------------ 请求

    private Http.Response v2Send(Device dev, String base, String path, Map<String, String> extra, byte[] body) throws IOException {
        List<Map.Entry<String, String>> pairs = contentPairs(dev, extra);
        AppSign.Signed signed = AppSign.sign(pairs, dev.deviceId(), V2_VERSION_NAME, body);
        String url = base + path + "?" + signed.query();

        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("User-Agent", V2_UA);
        headers.put("x-ss-dp", AID);
        headers.put("lc", "101");
        headers.put("Cookie", "store-region=; store-region-src=; install_id=" + dev.installId() + "; ttreq=");
        headers.putAll(signed.headers());
        headers.put("x-reading-request",
                (System.currentTimeMillis() / 1000) + "-" + ThreadLocalRandom.current().nextInt(Integer.MAX_VALUE));

        return body == null
                ? Http.get(url, headers, TIMEOUT)
                : Http.post(url, body, headers, TIMEOUT);
    }

    /** 新版签名请求的公共参数，顺序参与签名。 */
    private List<Map.Entry<String, String>> contentPairs(Device dev, Map<String, String> extra) {
        List<Map.Entry<String, String>> pairs = new ArrayList<>();
        pairs.add(Map.entry("iid", dev.installId()));
        pairs.add(Map.entry("device_id", dev.deviceId()));
        pairs.add(Map.entry("ac", "wifi"));
        pairs.add(Map.entry("channel", V2_CHANNEL));
        pairs.add(Map.entry("aid", AID));
        pairs.add(Map.entry("app_name", "novelapp"));
        pairs.add(Map.entry("cdid", dev.cdid()));
        pairs.add(Map.entry("version_code", V2_VERSION_CODE));
        pairs.add(Map.entry("version_name", V2_VERSION_NAME));
        pairs.add(Map.entry("device_platform", "android"));
        pairs.add(Map.entry("os", "android"));
        pairs.add(Map.entry("ssmix", "a"));
        pairs.add(Map.entry("device_type", V2_MODEL));
        pairs.add(Map.entry("device_brand", V2_BRAND));
        pairs.add(Map.entry("language", "zh"));
        pairs.add(Map.entry("os_api", "34"));
        pairs.add(Map.entry("os_version", V2_OS_VERSION));
        pairs.add(Map.entry("manifest_version_code", V2_VERSION_CODE));
        pairs.add(Map.entry("resolution", "1200*2670"));
        pairs.add(Map.entry("dpi", "460"));
        pairs.add(Map.entry("update_version_code", V2_VERSION_CODE));
        pairs.add(Map.entry("host_abi", "arm64-v8a"));
        pairs.add(Map.entry("dragon_device_type", "phone"));
        pairs.add(Map.entry("pv_player", V2_VERSION_CODE));
        pairs.add(Map.entry("compliance_status", "0"));
        pairs.add(Map.entry("need_personal_recommend", "1"));
        pairs.add(Map.entry("player_so_load", "1"));
        pairs.add(Map.entry("is_android_pad_screen", "0"));
        pairs.add(Map.entry("openudid", dev.openudid()));
        if (extra != null) {
            for (Map.Entry<String, String> e : extra.entrySet()) {
                pairs.add(Map.entry(e.getKey(), e.getValue()));
            }
        }
        return pairs;
    }

    private JsonObject buildRegisterBody(String cdid, String openudid, String reqId) {
        long genTime = System.currentTimeMillis();
        String oaid = uuid();

        JsonObject header = new JsonObject();
        header.addProperty("display_name", "番茄免费小说");
        header.addProperty("update_version_code", 61732);
        header.addProperty("manifest_version_code", 61732);
        header.addProperty("app_version_minor", V2_VERSION_NAME);
        header.addProperty("aid", 1967);
        header.addProperty("channel", V2_CHANNEL);
        header.addProperty("package", "com.dragon.read");
        header.addProperty("app_version", V2_VERSION_NAME);
        header.addProperty("version_code", 61732);
        header.addProperty("os", "Android");
        header.addProperty("os_version", V2_OS_VERSION);
        header.addProperty("os_api", V2_OS_API);
        header.addProperty("device_model", V2_MODEL);
        header.addProperty("device_brand", V2_BRAND);
        header.addProperty("device_manufacturer", V2_BRAND);
        header.addProperty("cpu_abi", "arm64-v8a");
        header.addProperty("language", "zh");
        header.addProperty("timezone", 8);
        header.addProperty("access", "wifi");
        header.addProperty("region", "CN");
        header.addProperty("tz_name", "Asia/Shanghai");
        header.addProperty("tz_offset", 28800);
        header.addProperty("cdid", cdid);
        header.addProperty("openudid", openudid);
        header.addProperty("clientudid", uuid());
        header.add("ipv6_list", new JsonArray());
        header.add("sim_serial_number", new JsonArray());

        JsonObject oaidObj = new JsonObject();
        oaidObj.addProperty("req_id", oaid);
        oaidObj.addProperty("hw_id_version_code", "0");
        oaidObj.addProperty("take_ms", "6");
        oaidObj.addProperty("is_track_limited", "false");
        oaidObj.addProperty("query_times", "1");
        oaidObj.addProperty("id", oaid);
        oaidObj.addProperty("time", String.valueOf(genTime - 200));
        header.add("oaid", oaidObj);

        header.addProperty("oaid_may_support", true);
        header.addProperty("req_id", reqId);
        header.addProperty("device_platform", "android");
        header.addProperty("guest_mode", 0);
        header.addProperty("is_system_app", 0);
        header.addProperty("sdk_flavor", "china");
        header.addProperty("device_id", "0");
        header.addProperty("install_id", "0");

        JsonObject root = new JsonObject();
        root.addProperty("magic_tag", "ss_app_log");
        root.add("header", header);
        root.addProperty("_gen_time", genTime);
        return root;
    }

    // ------------------------------------------------------------------ 小工具

    private void waitInterval() {
        long wait = INTERVAL_MS - (System.currentTimeMillis() - lastRequestAt);
        if (wait > 0 && lastRequestAt > 0) {
            try {
                Thread.sleep(wait);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static String randHex(int chars) {
        ThreadLocalRandom rnd = ThreadLocalRandom.current();
        StringBuilder sb = new StringBuilder(chars);
        for (int i = 0; i < chars; i++) {
            sb.append("0123456789abcdef".charAt(rnd.nextInt(16)));
        }
        return sb.toString();
    }

    private static String uuid() {
        ThreadLocalRandom rnd = ThreadLocalRandom.current();
        byte[] b = new byte[16];
        for (int i = 0; i < 16; i++) {
            b[i] = (byte) rnd.nextInt(256);
        }
        b[6] = (byte) ((b[6] & 0x0F) | 0x40);
        b[8] = (byte) ((b[8] & 0x3F) | 0x80);
        String h = Hashes.hex(b);
        return h.substring(0, 8) + "-" + h.substring(8, 12) + "-" + h.substring(12, 16) + "-"
                + h.substring(16, 20) + "-" + h.substring(20);
    }

    /** 轻量 JSON 取值：等价于 Rust 侧 str_of 的语义。 */
    public static final class Json {
        private Json() {}

        public static String str(JsonObject obj, String key) {
            if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
                return "";
            }
            JsonElement e = obj.get(key);
            return e.isJsonPrimitive() ? e.getAsString() : "";
        }

        public static long num(JsonObject obj, String key) {
            if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
                return 0;
            }
            try {
                return obj.get(key).getAsLong();
            } catch (RuntimeException e) {
                return 0;
            }
        }

        public static boolean truthy(JsonObject obj, String key) {
            if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
                return false;
            }
            JsonElement e = obj.get(key);
            if (e.isJsonPrimitive()) {
                var p = e.getAsJsonPrimitive();
                if (p.isBoolean()) {
                    return p.getAsBoolean();
                }
                if (p.isNumber()) {
                    return p.getAsDouble() != 0;
                }
                return !p.getAsString().isEmpty();
            }
            return true;
        }
    }
}
