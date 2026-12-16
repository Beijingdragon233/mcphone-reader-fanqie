package com.mcphone.addon.fanqie.data;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 听书音色偏好：{@code config/mcphone-fanqie/audio.json}。
 *
 * <pre>
 * {
 *   "voice": "成熟大叔音",                    // 全局首选音色（按名称模糊匹配，找不到就用官方推荐）
 *   "perBook": { "6983938353934634020": "甜美少女音" }   // 按书覆盖，手改即可
 * }
 * </pre>
 *
 * <p>全局值由书源详情页的「登录/配置」抽屉里的表单写入（见 {@code FanqieBookSource.loginUiJson()}），
 * 单本覆盖只能手改文件。</p>
 */
public final class AudioPrefs {

    private static final String FILE = "audio.json";

    private static boolean loaded;
    private static String voice = "";
    private static final Map<String, String> perBook = new LinkedHashMap<>();

    private AudioPrefs() {}

    private static synchronized void ensureLoaded() {
        if (loaded) {
            return;
        }
        loaded = true;
        String text = Store.read(FILE);
        if (text.isEmpty()) {
            return;
        }
        try {
            JsonObject root = JsonParser.parseString(text).getAsJsonObject();
            voice = AppApi.Json.str(root, "voice");
            JsonElement map = root.get("perBook");
            if (map != null && map.isJsonObject()) {
                for (String key : map.getAsJsonObject().keySet()) {
                    String value = AppApi.Json.str(map.getAsJsonObject(), key);
                    if (!value.isEmpty()) {
                        perBook.put(key, value);
                    }
                }
            }
        } catch (RuntimeException ignored) {
            // 文件写坏了就当没设置
        }
    }

    public static synchronized String voice() {
        ensureLoaded();
        return voice;
    }

    public static synchronized void setVoice(String value) {
        ensureLoaded();
        voice = value == null ? "" : value.trim();
        save();
    }

    /** 某本书的音色：先看按书覆盖，再看全局，都没有返回空串。 */
    public static synchronized String voiceFor(String bookId) {
        ensureLoaded();
        String byBook = perBook.get(bookId);
        return byBook != null && !byBook.isEmpty() ? byBook : voice;
    }

    public static synchronized void setVoiceFor(String bookId, String value) {
        ensureLoaded();
        if (value == null || value.isBlank()) {
            perBook.remove(bookId);
        } else {
            perBook.put(bookId, value.trim());
        }
        save();
    }

    private static void save() {
        JsonObject root = new JsonObject();
        root.addProperty("voice", voice);
        JsonObject map = new JsonObject();
        perBook.forEach(map::addProperty);
        root.add("perBook", map);
        Store.write(FILE, root.toString());
    }
}
