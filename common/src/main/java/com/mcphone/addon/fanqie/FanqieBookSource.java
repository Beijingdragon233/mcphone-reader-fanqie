package com.mcphone.addon.fanqie;

import com.mcphone.addon.fanqie.data.Account;
import com.mcphone.addon.fanqie.data.AppApi;
import com.mcphone.addon.fanqie.data.AudioPrefs;
import com.mcphone.addon.fanqie.data.CencAudio;
import com.mcphone.addon.fanqie.data.ChapterParser;
import com.mcphone.addon.fanqie.data.Http;
import com.mcphone.addon.fanqie.data.Rank;
import com.mcphone.addon.fanqie.data.WebApi;
import com.mcphone.addon.onlinereader.api.ModBookSource;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 番茄小说书源：正文走 App 接口（无章节限制、无字体加密），详情与目录走网页接口，
 * 发现页给官方榜单，登录后可拉云书架。
 */
public final class FanqieBookSource implements ModBookSource {

    public static final String BOOK_SCHEME = "fanqie://book/";
    public static final String CHAPTER_SCHEME = "fanqie://chapter/";
    private static final String CLOUD_SHELF = "cloud_shelf";

    @Override
    public String id() {
        return "fanqie:app";
    }

    @Override
    public String name() {
        return "番茄小说";
    }

    @Override
    public String group() {
        return "番茄";
    }

    @Override
    public String description() {
        return "番茄 App 接口书源：正文无章节限制、无字体加密；发现页含 11 个官方榜单，登录后可拉云书架。";
    }

    @Override
    public String homeUrl() {
        return "https://fanqienovel.com";
    }

    // ------------------------------------------------------------------ 搜索 / 详情 / 正文

    @Override
    public List<BookEntry> search(String keyword, int pageIndex) throws IOException {
        int page = Math.max(0, pageIndex);
        // 优先走 App 搜索接口（支持 offset 翻页），失败或为空时退回网页搜索
        List<WebApi.WebBook> books = new ArrayList<>();
        try {
            for (com.google.gson.JsonObject raw : AppApi.get().searchApp(keyword, page)) {
                WebApi.WebBook book = WebApi.normalize(raw);
                if (book != null) {
                    books.add(book);
                }
            }
        } catch (IOException e) {
            books.clear();
        }
        // 网页搜索页是客户端渲染、翻页不可靠，只在第一页兜底
        if (books.isEmpty() && page == 0) {
            books = WebApi.search(keyword);
        }
        return toEntries(books);
    }

    @Override
    public BookDetail fetchDetail(String bookUrl) throws IOException {
        String bookId = bookIdOf(bookUrl);
        WebApi.WebBook book = WebApi.detail(bookId);
        List<ChapterEntry> chapters = new ArrayList<>();
        for (WebApi.Chapter chapter : WebApi.chapters(bookId)) {
            chapters.add(new ChapterEntry(
                    chapter.title(),
                    CHAPTER_SCHEME + bookId + "/" + chapter.id(),
                    chapter.volume()));
        }
        return new BookDetail(BOOK_SCHEME + bookId, book.title(), book.author(),
                book.intro(), book.cover(), chapters);
    }

    @Override
    public String fetchChapter(String chapterUrl) throws IOException {
        String rest = stripPrefix(chapterUrl, CHAPTER_SCHEME);
        int slash = rest.indexOf('/');
        if (slash <= 0) {
            throw new IOException("章节地址格式不对：" + chapterUrl);
        }
        String bookId = rest.substring(0, slash);
        String itemId = rest.substring(slash + 1);
        String xhtml = AppApi.get().fetchChapter(itemId, bookId);
        return ChapterParser.plainText(xhtml);
    }

    /**
     * 单章原生音频：番茄服务端合成的 AI 朗读。
     *
     * <p>音频是 CENC 加密的 MP4(Opus)，内容密钥由播放信息里的 {@code spade_a} 派生，
     * 这里解密后重封装成 Ogg Opus 交给阅读器（它会经 mcphone-audio 解码）。
     * 任何一步失败都返回 {@code null}，让阅读器回退到本地 TTS。</p>
     */
    @Override
    public AudioResource fetchChapterAudio(String chapterUrl) throws IOException {
        // 产出的是 Ogg Opus，只有装了 mcphone-audio 才解得开；否则阅读器会直接判定播放失败
        // （它只在「取音频」这一步回退 TTS，解码失败不会回退），所以这里先探测一下
        if (!audioDecoderAvailable()) {
            return null;
        }
        String rest = stripPrefix(chapterUrl, CHAPTER_SCHEME);
        int slash = rest.indexOf('/');
        if (slash <= 0) {
            return null;
        }
        String bookId = rest.substring(0, slash);
        String itemId = rest.substring(slash + 1);

        String tone = AppApi.get().resolveTone(bookId);
        if (tone.isEmpty()) {
            return null;
        }
        AppApi.AudioInfo info = AppApi.get().audioPlayInfo(itemId, tone);
        byte[] key = AppApi.contentKey(info.videoModel(), info.mainUrl());
        if (info.encrypted() && key == null) {
            return null;
        }

        Http.Response res = Http.get(info.mainUrl(),
                Map.of("User-Agent", "com.dragon.read"), Duration.ofSeconds(90));
        if ((res.status() != 200 || res.body().length == 0)
                && info.backupUrl() != null && !info.backupUrl().isEmpty()) {
            res = Http.get(info.backupUrl(),
                    Map.of("User-Agent", "com.dragon.read"), Duration.ofSeconds(90));
        }
        if (res.status() != 200 || res.body().length == 0) {
            return null;
        }
        CencAudio.Result result;
        try {
            result = CencAudio.toOggOpus(res.body(), key);
        } catch (IOException e) {
            // 真人主播那份是 AAC，这里解不了，交给 TTS
            return null;
        }
        return AudioResource.ofBytes(result.ogg(), "ogg");
    }

    private static Boolean audioDecoderAvailable;

    /** 是否装了 mcphone-audio（它提供 Ogg Opus 解码；阅读器内置解码器只支持 WAV/OGG-Vorbis/MP3）。 */
    private static synchronized boolean audioDecoderAvailable() {
        if (audioDecoderAvailable == null) {
            try {
                Class.forName("com.mcphone.audio.api.McphoneAudioApi");
                audioDecoderAvailable = true;
            } catch (Throwable t) {
                audioDecoderAvailable = false;
            }
        }
        return audioDecoderAvailable;
    }

    // ------------------------------------------------------------------ 发现页

    @Override
    public boolean supportsExplore() {
        return true;
    }

    @Override
    public List<ExploreCategory> exploreCategories() {
        List<ExploreCategory> list = new ArrayList<>();
        if (Account.loggedIn()) {
            list.add(ExploreCategory.header("我的"));
            list.add(ExploreCategory.of(CLOUD_SHELF, "云书架"));
        }
        list.add(ExploreCategory.header("番茄榜单"));
        for (Rank.Board board : Rank.BOARDS) {
            list.add(ExploreCategory.of(board.id(), board.name()));
        }
        return list;
    }

    @Override
    public List<BookEntry> explore(ExploreCategory category, int pageIndex) throws IOException {
        if (category == null) {
            return new ArrayList<>();
        }
        int page = Math.max(0, pageIndex);
        if (CLOUD_SHELF.equals(category.id())) {
            // 云书架一次给全，不翻页
            return page == 0 ? toEntries(Account.cloudShelf()) : new ArrayList<>();
        }
        Rank.Board board = Rank.find(category.id());
        if (board == null) {
            return new ArrayList<>();
        }
        return toEntries(Rank.fetch(board, page));
    }

    // ------------------------------------------------------------------ 登录

    @Override
    public boolean supportsLogin() {
        return true;
    }

    @Override
    public String loginUrl() {
        // 番茄网页版的扫码登录页；登录后内嵌浏览器会把 Cookie 同步过来
        return "https://fanqienovel.com/main/writer/login";
    }

    @Override
    public boolean isLoggedIn() {
        return Account.loggedIn();
    }

    @Override
    public void onLoginUpdated(Map<String, String> loginInfo, Map<String, String> loginHeaders) {
        // 表单里的听书音色（同一个抽屉既是登录也是配置）
        if (loginInfo != null && (loginInfo.containsKey(FIELD_VOICE) || loginInfo.containsKey(FIELD_CUSTOM))) {
            String custom = trim(loginInfo.get(FIELD_CUSTOM));
            String picked = trim(loginInfo.get(FIELD_VOICE));
            if (!custom.isEmpty()) {
                AudioPrefs.setVoice(custom);
            } else if (!picked.isEmpty()) {
                AudioPrefs.setVoice(OFFICIAL.equals(picked) ? "" : picked);
            }
        }
        if (loginHeaders == null) {
            return;
        }
        for (Map.Entry<String, String> e : loginHeaders.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase("Cookie") && e.getValue() != null
                    && !e.getValue().isEmpty()) {
                Account.setCookie(e.getValue());
                return;
            }
        }
        // 退出登录时上游会给空 Cookie
        if (loginHeaders.isEmpty()) {
            Account.clear();
        }
    }

    // ------------------------------------------------------------------ 配置表单

    private static final String FIELD_VOICE = "听书音色";
    private static final String FIELD_CUSTOM = "自定义音色名";
    private static final String OFFICIAL = "官方推荐";

    /**
     * 书源详情页的「登录/配置」抽屉：上面是番茄扫码登录，下面这个表单用来选听书音色。
     *
     * <p>音色按书名/作者从番茄的 {@code toneinfo} 接口取，不同书能选的音色不一样，所以这里只列
     * 常见的几个；要选列表里没有的，填「自定义音色名」，它会按名称包含匹配
     * （例如填「大叔音」能命中「成熟大叔音」）。</p>
     */
    @Override
    public String loginUiJson() {
        return "["
                + "{\"name\":\"" + FIELD_VOICE + "\",\"type\":\"select\",\"default\":\"" + OFFICIAL + "\","
                + "\"chars\":[\"" + OFFICIAL + "\",\"升级版（多角色）\",\"经典版（多角色）\","
                + "\"成熟大叔音\",\"成熟大叔音升级版\",\"甜美少女音\",\"开朗青年音\","
                + "\"清亮青叔音\",\"温柔淑女音\"]},"
                + "{\"name\":\"" + FIELD_CUSTOM + "\",\"type\":\"text\",\"default\":\"\"}"
                + "]";
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }

    // ------------------------------------------------------------------ 工具

    private static String stripPrefix(String url, String prefix) {
        String value = url == null ? "" : url.trim();
        return value.startsWith(prefix) ? value.substring(prefix.length()) : value;
    }

    private static String bookIdOf(String bookUrl) {
        String id = stripPrefix(bookUrl, BOOK_SCHEME);
        int slash = id.indexOf('/');
        return slash > 0 ? id.substring(0, slash) : id;
    }

    private static List<BookEntry> toEntries(List<WebApi.WebBook> books) {
        List<BookEntry> entries = new ArrayList<>(books.size());
        for (WebApi.WebBook book : books) {
            entries.add(new BookEntry(
                    BOOK_SCHEME + book.id(),
                    book.title(),
                    book.author(),
                    book.intro(),
                    book.cover(),
                    book.category(),
                    book.wordCount() > 0 ? String.valueOf(book.wordCount()) : "",
                    book.latestChapter()));
        }
        return entries;
    }
}
