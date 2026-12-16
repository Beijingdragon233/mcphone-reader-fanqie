package com.mcphone.addon.fanqie.data;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 正文 xhtml 解析：抽 &lt;p&gt; 段落并清理空白，对应 fanqie-desktop 的 {@code parse_chapter_xhtml}。 */
public final class ChapterParser {

    private static final Pattern STYLE = Pattern.compile("(?is)<style[^>]*>.*?</style>");
    private static final Pattern H1 = Pattern.compile("(?is)<h1[^>]*>(.*?)</h1>");
    private static final Pattern P = Pattern.compile("(?is)<p(\\s[^>]*)?>(.*?)</p>");
    private static final Pattern IDX = Pattern.compile("\\sidx=\"(\\d+)\"");
    private static final Pattern BLK = Pattern.compile("(?is)<blk(?:\\s[^>]*)?>(.*?)</blk>");
    private static final Pattern TAG = Pattern.compile("<[^>]+>");
    private static final Pattern WS = Pattern.compile("[ \\t\\r\\f\\u000B\\u00a0]+");

    private ChapterParser() {}

    public record Chapter(List<String> paragraphs, List<Integer> paraIdx) {}

    public static Chapter parse(String xhtml) {
        List<String> paragraphs = new ArrayList<>();
        List<Integer> idxList = new ArrayList<>();
        if (xhtml == null || xhtml.isEmpty()) {
            return new Chapter(paragraphs, idxList);
        }
        String body = STYLE.matcher(xhtml).replaceAll("");
        String title = "";
        Matcher h1 = H1.matcher(body);
        if (h1.find()) {
            title = clean(h1.group(1));
        }

        // para_idx 是段落在原文里的 idx 属性，段评按它定位；没有时记 -1
        Matcher p = P.matcher(body);
        while (p.find()) {
            String text = clean(p.group(2));
            if (text.isEmpty()) {
                continue;
            }
            int idx = -1;
            String attrs = p.group(1);
            if (attrs != null) {
                Matcher m = IDX.matcher(attrs);
                if (m.find()) {
                    try {
                        idx = Integer.parseInt(m.group(1));
                    } catch (NumberFormatException ignored) {
                        idx = -1;
                    }
                }
            }
            paragraphs.add(text);
            idxList.add(idx);
        }

        if (paragraphs.isEmpty()) {
            Matcher blk = BLK.matcher(body);
            while (blk.find()) {
                String text = clean(blk.group(1));
                if (!text.isEmpty() && !text.equals(title)) {
                    paragraphs.add(text);
                    idxList.add(-1);
                }
            }
        }
        return new Chapter(paragraphs, idxList);
    }

    /** 纯文本：段落之间用 \n 分隔。 */
    public static String plainText(String xhtml) {
        return String.join("\n", parse(xhtml).paragraphs());
    }

    static String clean(String fragment) {
        String text = TAG.matcher(fragment).replaceAll("");
        text = text.replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&#x27;", "'")
                .replace("&nbsp;", " ");
        text = text.replace("\u200b", "").replace("\ufeff", "").replace('\u3000', ' ');
        return WS.matcher(text).replaceAll(" ").trim();
    }
}
