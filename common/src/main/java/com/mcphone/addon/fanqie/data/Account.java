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

/**
 * 番茄账号：扫码登录得到的 Cookie（网页域），以及用它拉云书架。
 *
 * <p>对应 fanqie-desktop 的 {@code account.rs}。登录走阅读器内嵌浏览器，
 * 由 {@code ModBookSource.onLoginUpdated} 把 Cookie 交给我们；这些接口只认 Cookie，不需要 App 签名。</p>
 */
public final class Account {

    private static final String BASE = "https://fanqienovel.com";
    private static final String SHELF_PARAMS = "aid=1967&iid=0&version_code=57700&update_version_code=57700";
    private static final String WEB_UA = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) "
            + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
    private static final Duration TIMEOUT = Duration.ofSeconds(20);
    private static final String FILE = "account.json";
    private static final String[] SESSION_KEYS = {"sessionid", "sessionid_ss", "sid_tt"};

    private static String cookie;

    private Account() {}

    public static synchronized String cookie() {
        if (cookie == null) {
            cookie = Store.read(FILE);
            if (cookie.startsWith("{")) {
                // 兼容直接存成 JSON 的写法
                try {
                    JsonObject obj = JsonParser.parseString(cookie).getAsJsonObject();
                    cookie = AppApi.Json.str(obj, "cookie");
                } catch (RuntimeException e) {
                    cookie = "";
                }
            }
        }
        return cookie;
    }

    public static synchronized void setCookie(String value) {
        cookie = value == null ? "" : value.trim();
        Store.write(FILE, cookie);
    }

    public static synchronized void clear() {
        cookie = "";
        Store.write(FILE, "");
    }

    public static boolean loggedIn() {
        String c = cookie();
        if (c.isEmpty()) {
            return false;
        }
        for (String key : SESSION_KEYS) {
            if (c.contains(key + "=")) {
                return true;
            }
        }
        return false;
    }

    private static Http.Response request(String path, byte[] body) throws IOException {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("User-Agent", WEB_UA);
        headers.put("Accept", "application/json, text/plain, */*");
        headers.put("Accept-Language", "zh-CN,zh;q=0.9");
        headers.put("Referer", BASE + "/");
        headers.put("Cookie", cookie());
        if (body != null) {
            headers.put("Content-Type", "application/json; charset=utf-8");
            return Http.post(BASE + path, body, headers, TIMEOUT);
        }
        return Http.get(BASE + path, headers, TIMEOUT);
    }

    /** 云书架：书 id 列表 → 一次 multidetail 换回书名、作者、封面。 */
    public static List<WebApi.WebBook> cloudShelf() throws IOException {
        if (!loggedIn()) {
            throw new IOException("请先在书源详情里扫码登录番茄账号");
        }
        JsonObject info = JsonParser.parseString(
                request("/reading/bookapi/bookshelf/info/v:version/?" + SHELF_PARAMS, null).text()).getAsJsonObject();
        JsonElement data = info.get("data");
        JsonArray list;
        if (data != null && data.isJsonArray()) {
            list = data.getAsJsonArray();
        } else if (data != null && data.isJsonObject() && data.getAsJsonObject().has("book_shelf_info")) {
            list = data.getAsJsonObject().getAsJsonArray("book_shelf_info");
        } else {
            return new ArrayList<>();
        }

        List<String> ids = new ArrayList<>();
        for (JsonElement el : list) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject b = el.getAsJsonObject();
            String id = AppApi.Json.str(b, "book_id");
            String type = b.has("book_type") && !b.get("book_type").isJsonNull()
                    ? AppApi.Json.str(b, "book_type") : "0";
            if (!id.isEmpty() && "0".equals(type) && !ids.contains(id)) {
                ids.add(id);
            }
        }
        if (ids.isEmpty()) {
            return new ArrayList<>();
        }

        JsonArray books = new JsonArray();
        for (String id : ids) {
            JsonObject one = new JsonObject();
            one.addProperty("book_id", id);
            one.addProperty("item_id", "0");
            books.add(one);
        }
        JsonObject body = new JsonObject();
        body.add("books", books);

        JsonObject detail = JsonParser.parseString(
                request("/api/bookshelf/multidetail", body.toString().getBytes(StandardCharsets.UTF_8)).text())
                .getAsJsonObject();
        List<WebApi.WebBook> result = new ArrayList<>();
        JsonElement detailData = detail.get("data");
        if (detailData != null && detailData.isJsonObject()) {
            JsonElement detailList = detailData.getAsJsonObject().get("detail_list");
            if (detailList != null && detailList.isJsonArray()) {
                for (JsonElement el : detailList.getAsJsonArray()) {
                    if (el.isJsonObject()) {
                        WebApi.WebBook book = WebApi.normalize(el.getAsJsonObject());
                        if (book != null) {
                            result.add(book);
                        }
                    }
                }
            }
        }
        return result;
    }
}
