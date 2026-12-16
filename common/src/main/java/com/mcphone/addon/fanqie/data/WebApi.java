package com.mcphone.addon.fanqie.data;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 番茄网页端（fanqienovel.com）接口：详情、目录、搜索兜底、发现页榜单。
 *
 * <p>对应 fanqie-desktop 的 {@code webapi.rs} 与 {@code rank.rs}。网页接口不需要签名，
 * 正文也不走这里（网页正文有字体加密且只给试读）。</p>
 */
public final class WebApi {

    private static final String WEB_HOST = "https://fanqienovel.com";
    private static final String WEB_UA = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) "
            + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
    private static final Duration TIMEOUT = Duration.ofSeconds(20);

    private WebApi() {}

    public record WebBook(String id, String title, String author, String cover, String intro,
                          String category, long wordCount, String status, String latestChapter) {}

    public record Chapter(String id, String title, boolean vip, String volume) {
        public Chapter(String id, String title, boolean vip) {
            this(id, title, vip, "");
        }

        public Chapter {
            id = id == null ? "" : id.trim();
            title = title == null ? "" : title.trim();
            volume = volume == null ? "" : volume.trim();
        }
    }

    // ------------------------------------------------------------------ 请求

    /** 对应 JS 的 encodeURI：保留 URL 保留字符，其余转 %XX。 */
    static String encodeUri(String path) {
        StringBuilder out = new StringBuilder();
        for (byte raw : path.getBytes(java.nio.charset.StandardCharsets.UTF_8)) {
            int b = raw & 0xFF;
            char c = (char) b;
            boolean keep = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || "-_.!~*'();/?:@&=+$,#[]%".indexOf(c) >= 0;
            if (keep) {
                out.append(c);
            } else {
                out.append('%').append(Character.toUpperCase(Character.forDigit(b >>> 4, 16)))
                        .append(Character.toUpperCase(Character.forDigit(b & 15, 16)));
            }
        }
        return out.toString();
    }

    private static Http.Response webRequest(String path) throws IOException {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("User-Agent", WEB_UA);
        headers.put("Accept", "text/html,application/xhtml+xml,application/json;q=0.9,*/*;q=0.8");
        headers.put("Accept-Language", "zh-CN,zh;q=0.9");
        headers.put("Cookie", "novel_web_id=" + ThreadLocalRandom.current().nextLong() + ";");
        Http.Response res = Http.get(WEB_HOST + encodeUri(path), headers, TIMEOUT);
        if (res.status() != 200) {
            throw new IOException("网页接口返回 HTTP " + res.status() + "：" + path);
        }
        return res;
    }

    /** 取页面里的 window.__INITIAL_STATE__，按花括号配对截出 JSON。 */
    static JsonObject extractState(String html) {
        String marker = "window.__INITIAL_STATE__=";
        int start = html.indexOf(marker);
        if (start < 0) {
            return null;
        }
        start += marker.length();
        int depth = 0;
        int end = start;
        for (int i = start; i < html.length(); i++) {
            char c = html.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    end = i + 1;
                    break;
                }
            }
        }
        String raw = html.substring(start, end).replaceAll("\\bundefined\\b", "null");
        try {
            return JsonParser.parseString(raw).getAsJsonObject();
        } catch (RuntimeException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ 书籍字段归一

    private static String firstOf(JsonObject obj, String... keys) {
        for (String key : keys) {
            String v = AppApi.Json.str(obj, key);
            if (!v.isEmpty() && !"null".equals(v)) {
                return v;
            }
        }
        return "";
    }

    public static WebBook normalize(JsonObject raw) {
        if (raw == null) {
            return null;
        }
        String id = firstOf(raw, "bookId", "book_id");
        if (id.isEmpty()) {
            return null;
        }
        boolean ongoing;
        if (raw.has("creationStatus") && raw.get("creationStatus").isJsonPrimitive()
                && raw.get("creationStatus").getAsJsonPrimitive().isNumber()) {
            ongoing = raw.get("creationStatus").getAsInt() == 0;
        } else {
            ongoing = "0".equals(firstOf(raw, "creation_status"));
        }
        String cover = firstOf(raw, "thumbUri", "thumbUrl", "thumb_url");
        // 有些接口的 thumbUri 是裸路径（novel-pic/xxx），当 URL 用只会 404，不如留空显示占位图
        if (!cover.startsWith("http://") && !cover.startsWith("https://")) {
            cover = "";
        }
        long words;
        try {
            words = raw.has("wordNumber") ? raw.get("wordNumber").getAsLong()
                    : raw.has("word_number") ? raw.get("word_number").getAsLong()
                    : raw.has("word_count") ? raw.get("word_count").getAsLong() : 0;
        } catch (RuntimeException e) {
            words = 0;
        }
        return new WebBook(id,
                firstOf(raw, "bookName", "book_name"),
                AppApi.Json.str(raw, "author"),
                cover,
                AppApi.Json.str(raw, "abstract"),
                AppApi.Json.str(raw, "category"),
                words,
                ongoing ? "连载中" : "已完结",
                firstOf(raw, "lastChapterTitle", "last_chapter_title"));
    }

    // ------------------------------------------------------------------ 详情 / 目录

    public static WebBook detail(String bookId) throws IOException {
        JsonObject state = pageState(bookId);
        JsonObject page = state.has("page") && state.get("page").isJsonObject()
                ? state.getAsJsonObject("page") : null;
        WebBook book = normalize(page);
        if (book == null) {
            throw new IOException("书页解析失败：" + bookId);
        }
        return book;
    }

    public static List<Chapter> chapters(String bookId) throws IOException {
        JsonObject state = pageState(bookId);
        JsonObject page = state.has("page") && state.get("page").isJsonObject()
                ? state.getAsJsonObject("page") : new JsonObject();
        List<Chapter> chapters = new ArrayList<>();
        List<String> volumeNames = new ArrayList<>();
        JsonElement volNamesEl = page.get("volumeNameList");
        if (volNamesEl != null && volNamesEl.isJsonArray()) {
            for (JsonElement vn : volNamesEl.getAsJsonArray()) {
                volumeNames.add(vn != null && vn.isJsonPrimitive() ? vn.getAsString().trim() : "");
            }
        }
        JsonElement volumes = page.get("chapterListWithVolume");
        if (volumes != null && volumes.isJsonArray()) {
            int volIdx = 0;
            for (JsonElement vol : volumes.getAsJsonArray()) {
                String fallbackVol = volIdx < volumeNames.size() ? volumeNames.get(volIdx) : "";
                volIdx++;
                if (!vol.isJsonArray()) {
                    continue;
                }
                for (JsonElement chEl : vol.getAsJsonArray()) {
                    if (!chEl.isJsonObject()) {
                        continue;
                    }
                    JsonObject ch = chEl.getAsJsonObject();
                    String itemId = AppApi.Json.str(ch, "itemId");
                    if (itemId.isEmpty()) {
                        continue;
                    }
                    String title = AppApi.Json.str(ch, "title");
                    String volName = firstOf(ch, "volume_name", "volumeName");
                    if (volName.isEmpty()) {
                        volName = fallbackVol;
                    }
                    chapters.add(new Chapter(itemId,
                            title.isEmpty() ? "第" + (chapters.size() + 1) + "章" : title,
                            AppApi.Json.truthy(ch, "needPay"),
                            volName));
                }
            }
        }
        if (chapters.isEmpty()) {
            JsonElement ids = page.get("itemIds");
            if (ids != null && ids.isJsonArray()) {
                int i = 0;
                for (JsonElement idEl : ids.getAsJsonArray()) {
                    String id = idEl.isJsonPrimitive() ? idEl.getAsString() : "";
                    if (!id.isEmpty()) {
                        chapters.add(new Chapter(id, "第" + (++i) + "章", false));
                    }
                }
            }
        }
        return chapters;
    }

    /** 书页 HTML 很大，同一本书短时间共用一次请求。 */
    private static final Map<String, Cached> PAGE_CACHE = new LinkedHashMap<>();

    private record Cached(long at, JsonObject state) {}

    private static JsonObject pageState(String bookId) throws IOException {
        synchronized (PAGE_CACHE) {
            Cached cached = PAGE_CACHE.get(bookId);
            if (cached != null && System.currentTimeMillis() - cached.at() < 10 * 60 * 1000L) {
                return cached.state();
            }
        }
        Http.Response res = webRequest("/page/" + bookId);
        JsonObject state = extractState(res.text());
        if (state == null || !state.has("page") || !state.get("page").isJsonObject()) {
            throw new IOException("书页解析失败：" + bookId);
        }
        synchronized (PAGE_CACHE) {
            if (PAGE_CACHE.size() > 32) {
                PAGE_CACHE.clear();
            }
            PAGE_CACHE.put(bookId, new Cached(System.currentTimeMillis(), state));
        }
        return state;
    }

    // ------------------------------------------------------------------ 搜索（网页兜底）

    private static final String[] HOME_LISTS =
            {"boyList", "girlList", "readRankList", "newRankList", "topRankList", "weekList"};

    public static List<WebBook> search(String query) throws IOException {
        List<WebBook> books = new ArrayList<>();
        Http.Response res = webRequest("/search/" + query);
        JsonObject state = extractState(res.text());
        if (state != null && state.has("search") && state.get("search").isJsonObject()) {
            JsonObject search = state.getAsJsonObject("search");
            JsonElement list = search.get("searchBookList");
            if (list != null && list.isJsonArray() && list.getAsJsonArray().size() > 0) {
                for (JsonElement el : list.getAsJsonArray()) {
                    if (el.isJsonObject()) {
                        WebBook book = normalize(el.getAsJsonObject());
                        if (book != null) {
                            books.add(book);
                        }
                    }
                }
                if (!books.isEmpty()) {
                    return books;
                }
            }
        }

        // 搜索页常是客户端渲染，SSR 没数据；退而在首页推荐里按书名/作者过滤
        JsonObject homeState = extractState(webRequest("/").text());
        if (homeState == null || !homeState.has("home") || !homeState.get("home").isJsonObject()) {
            return books;
        }
        JsonObject home = homeState.getAsJsonObject("home");
        String q = query.toLowerCase(Locale.ROOT);
        List<String> seen = new ArrayList<>();
        for (String key : HOME_LISTS) {
            JsonElement arr = home.get(key);
            if (arr == null || !arr.isJsonArray()) {
                continue;
            }
            for (JsonElement el : arr.getAsJsonArray()) {
                if (!el.isJsonObject()) {
                    continue;
                }
                JsonObject raw = el.getAsJsonObject();
                String name = firstOf(raw, "bookName", "book_name").toLowerCase(Locale.ROOT);
                String author = AppApi.Json.str(raw, "author").toLowerCase(Locale.ROOT);
                if (!name.contains(q) && !author.contains(q)) {
                    continue;
                }
                WebBook book = normalize(raw);
                if (book != null && !seen.contains(book.id())) {
                    seen.add(book.id());
                    books.add(book);
                }
            }
        }
        return books;
    }

    // ------------------------------------------------------------------ 发现页榜单

    /** App 书城的 cell 榜单（推荐 / 完本 / 番茄 / 黑马 / 热搜 / 男女频等）。 */
    public static List<WebBook> rankCell(String cellId, long subId) throws IOException {
        String path = "/reading/bookapi/bookmall/cell/change/v:version/?aid=1967&iid=0&version_code=57700"
                + "&update_version_code=57700&cell_gender=1&change_type=1"
                + "&cell_id=" + cellId + "&cell_sub_id=" + subId + "&offset=0&limit=30";
        JsonObject root = JsonParser.parseString(webRequest(path).text()).getAsJsonObject();
        JsonObject view = root.has("data") && root.get("data").isJsonObject()
                && root.getAsJsonObject("data").has("cell_view")
                ? root.getAsJsonObject("data").getAsJsonObject("cell_view") : new JsonObject();
        JsonElement bookData = null;
        JsonElement cellData = view.get("cell_data");
        if (cellData != null && cellData.isJsonArray() && cellData.getAsJsonArray().size() > 0) {
            JsonElement first = cellData.getAsJsonArray().get(0);
            if (first.isJsonObject()) {
                bookData = first.getAsJsonObject().get("book_data");
            }
        }
        if (bookData == null || !bookData.isJsonArray() || bookData.getAsJsonArray().size() == 0) {
            bookData = view.get("book_data");
        }
        List<WebBook> books = new ArrayList<>();
        if (bookData != null && bookData.isJsonArray()) {
            for (JsonElement el : bookData.getAsJsonArray()) {
                if (el.isJsonObject()) {
                    WebBook book = normalize(el.getAsJsonObject());
                    if (book != null) {
                        books.add(book);
                    }
                }
            }
        }
        return books;
    }

    /** 番茄巅峰榜：官网接口，文字是明文。 */
    public static List<WebBook> rankTop() throws IOException {
        JsonObject root = JsonParser.parseString(
                webRequest("/api/author/misc/top_book_list/v1/?limit=200&offset=0").text()).getAsJsonObject();
        List<WebBook> books = new ArrayList<>();
        JsonElement list = root.get("book_list");
        if (list != null && list.isJsonArray()) {
            for (JsonElement el : list.getAsJsonArray()) {
                if (el.isJsonObject()) {
                    WebBook book = normalize(el.getAsJsonObject());
                    if (book != null) {
                        books.add(book);
                    }
                }
            }
        }
        return books;
    }

    /** 分类榜单（官网排行页）：rank_id 形如 "1_2_1141"。 */
    public static List<WebBook> rankCategory(String rankId, int page) throws IOException {
        String[] parts = rankId.split("_");
        String gender = parts.length > 0 ? parts[0] : "";
        String mold = parts.length > 1 ? parts[1] : "";
        String cid = parts.length > 2 ? parts[2] : "";
        int offset = page * 30;
        String path = "/api/rank/category/list?app_id=2503&rank_list_type=3&offset=" + offset
                + "&limit=30&category_id=" + cid + "&rank_version=&gender=" + gender + "&rankMold=" + mold;
        JsonObject root = JsonParser.parseString(webRequest(path).text()).getAsJsonObject();
        JsonObject data = root.has("data") && root.get("data").isJsonObject()
                ? root.getAsJsonObject("data") : new JsonObject();
        List<WebBook> books = new ArrayList<>();
        JsonElement list = data.get("book_list");
        if (list != null && list.isJsonArray()) {
            for (JsonElement el : list.getAsJsonArray()) {
                if (el.isJsonObject()) {
                    WebBook book = normalize(el.getAsJsonObject());
                    if (book != null) {
                        books.add(book);
                    }
                }
            }
        }
        return books;
    }

    static JsonArray arrayOf(JsonObject obj, String key) {
        JsonElement el = obj == null ? null : obj.get(key);
        return el != null && el.isJsonArray() ? el.getAsJsonArray() : new JsonArray();
    }
}
