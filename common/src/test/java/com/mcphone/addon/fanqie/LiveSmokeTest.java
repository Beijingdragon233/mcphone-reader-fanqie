package com.mcphone.addon.fanqie;

import com.mcphone.addon.fanqie.data.AppApi;
import com.mcphone.addon.fanqie.data.ChapterParser;
import com.mcphone.addon.fanqie.data.Rank;
import com.mcphone.addon.fanqie.data.WebApi;
import com.mcphone.addon.onlinereader.api.ModBookSource;

import java.util.List;

/**
 * 联网冒烟测试：网页搜索 → 详情/目录 → 设备注册 → 正文解密 → 榜单。
 *
 * <p>默认不跑，需要真实网络：{@code gradlew fanqieLiveSmoke}。</p>
 */
public final class LiveSmokeTest {

    public static void main(String[] args) {
        int failures = 0;

        System.out.println("[1] 书源搜索「三体」（App 接口优先，网页兜底）…");
        List<ModBookSource.BookEntry> books = null;
        try {
            books = new FanqieBookSource().search("三体", 0);
            System.out.println("    命中 " + books.size() + " 本"
                    + (books.isEmpty() ? "" : "，首本：" + books.get(0).title() + " / " + books.get(0).author()));
            if (books.isEmpty()) {
                failures++;
            }
        } catch (Exception e) {
            failures++;
            System.out.println("    失败：" + e);
        }

        String bookId = books != null && !books.isEmpty()
                ? books.get(0).bookUrl().replace(FanqieBookSource.BOOK_SCHEME, "")
                : "7143038691944959011";
        System.out.println("[2] 详情与目录 " + bookId + " …");
        List<WebApi.Chapter> chapters = null;
        try {
            WebApi.WebBook book = WebApi.detail(bookId);
            chapters = WebApi.chapters(bookId);
            System.out.println("    " + book.title() + " / " + book.author() + "，目录 " + chapters.size() + " 章");
            if (chapters.isEmpty()) {
                failures++;
            }
        } catch (Exception e) {
            failures++;
            System.out.println("    失败：" + e);
        }

        System.out.println("[3] 设备注册与正文密钥…");
        try {
            AppApi.get().warm();
            System.out.println("    完成（设备信息见 config/mcphone-fanqie/device.json）");
        } catch (Exception e) {
            failures++;
            System.out.println("    失败：" + e);
        }

        if (chapters != null && !chapters.isEmpty()) {
            // 有的书前几章是版权页/作者页，正文很短；取前 5 章里第一个像正文的
            System.out.println("[4] 取正文（前 5 章里找一段像正文的）…");
            boolean ok = false;
            for (int i = 0; i < Math.min(5, chapters.size()) && !ok; i++) {
                try {
                    String xhtml = AppApi.get().fetchChapter(chapters.get(i).id(), bookId);
                    String text = ChapterParser.plainText(xhtml);
                    System.out.println("    第 " + (i + 1) + " 章：" + chapters.get(i).title()
                            + "，xhtml " + xhtml.length() + " 字符 → 正文 " + text.length() + " 字符");
                    if (text.length() >= 200) {
                        System.out.println("    首段：" + text.substring(0, Math.min(60, text.length())).replace('\n', ' '));
                        ok = true;
                    }
                } catch (Exception e) {
                    System.out.println("    第 " + (i + 1) + " 章失败：" + e);
                }
            }
            if (!ok) {
                failures++;
                System.out.println("    前 5 章都没取到像样的正文，可能被限流或接口变了");
            }
        }

        System.out.println("[5] 发现页榜单（推荐榜）…");
        try {
            List<WebApi.WebBook> rank = Rank.fetch(Rank.find("recommend"), 0);
            System.out.println("    " + rank.size() + " 本"
                    + (rank.isEmpty() ? "" : "，首本：" + rank.get(0).title()));
            if (rank.isEmpty()) {
                failures++;
            }
        } catch (Exception e) {
            failures++;
            System.out.println("    失败：" + e);
        }

        System.out.println("[6] 翻页：搜索第 2 页 / 榜单第 2 页…");
        try {
            List<ModBookSource.BookEntry> page0 = new FanqieBookSource().search("三体", 0);
            List<ModBookSource.BookEntry> page1 = new FanqieBookSource().search("三体", 1);
            List<ModBookSource.BookEntry> page2 = new FanqieBookSource().search("三体", 2);
            boolean same = !page0.isEmpty() && !page1.isEmpty()
                    && page0.get(0).bookUrl().equals(page1.get(0).bookUrl());
            System.out.println("    搜索：第 1 页 " + page0.size() + " 本，第 2 页 " + page1.size() + " 本"
                    + "，第 3 页 " + page2.size() + " 本"
                    + (same ? "（重复第一页！）" : page1.isEmpty() ? "（没有更多）" : "（内容不同）"));
            if (same) {
                failures++;
            }
            boolean same23 = !page1.isEmpty() && !page2.isEmpty()
                    && page1.get(0).bookUrl().equals(page2.get(0).bookUrl());
            if (same23) {
                failures++;
                System.out.println("    第 2、3 页重复！");
            }

            List<WebApi.WebBook> cellPage1 = Rank.fetch(Rank.find("recommend"), 1);
            System.out.println("    推荐榜第 2 页：" + cellPage1.size() + " 本（cell 榜单不分页，应为 0）");
            if (!cellPage1.isEmpty()) {
                failures++;
            }

            List<WebApi.WebBook> top0 = Rank.fetch(Rank.find("top"), 0);
            List<WebApi.WebBook> top1 = Rank.fetch(Rank.find("top"), 1);
            boolean topSame = !top0.isEmpty() && !top1.isEmpty()
                    && top0.get(0).id().equals(top1.get(0).id());
            System.out.println("    巅峰榜：第 1 页 " + top0.size() + " 本，第 2 页 " + top1.size() + " 本"
                    + (topSame ? "（重复第一页！）" : "（内容不同）"));
            if (topSame) {
                failures++;
            }
        } catch (Exception e) {
            failures++;
            System.out.println("    失败：" + e);
        }

        System.out.println("[7] 听书：解密 + 转封装一章音频…");
        try {
            ModBookSource.AudioResource audio = new FanqieBookSource()
                    .fetchChapterAudio(FanqieBookSource.CHAPTER_SCHEME + bookId + "/" + chapters.get(0).id());
            if (audio == null || !audio.hasContent()) {
                failures++;
                System.out.println("    没有拿到音频");
            } else {
                String head = new String(audio.audioBytes(), 0, Math.min(4, audio.audioBytes().length),
                        java.nio.charset.StandardCharsets.US_ASCII);
                System.out.println("    " + audio.audioBytes().length + " 字节，format=" + audio.format()
                        + "，头部=" + head);
                if (!"OggS".equals(head)) {
                    failures++;
                    System.out.println("    不是 Ogg Opus");
                }
            }
        } catch (Exception e) {
            failures++;
            System.out.println("    失败：" + e);
        }
        System.out.println("[8] 音色设置：表单 + 偏好生效…");
        try {
            FanqieBookSource source = new FanqieBookSource();
            String form = source.loginUiJson();
            System.out.println("    配置表单：" + form);
            com.google.gson.JsonArray arr = com.google.gson.JsonParser.parseString(form).getAsJsonArray();
            if (arr.size() < 2) {
                failures++;
                System.out.println("    表单字段不足");
            }
            java.util.List<com.mcphone.addon.fanqie.data.AppApi.Tone> tones =
                    com.mcphone.addon.fanqie.data.AppApi.get().audioTones(bookId);
            StringBuilder names = new StringBuilder();
            for (com.mcphone.addon.fanqie.data.AppApi.Tone t : tones) {
                names.append(t.key()).append('=').append(t.title()).append("  ");
            }
            System.out.println("    本书音色：" + names);

            com.mcphone.addon.fanqie.data.AudioPrefs.setVoice("甜美少女音");
            String picked = com.mcphone.addon.fanqie.data.AppApi.get().resolveTone(bookId);
            System.out.println("    指定「甜美少女音」→ " + picked);
            if (picked.isEmpty()) {
                failures++;
            }
            com.mcphone.addon.fanqie.data.AudioPrefs.setVoice("甜美少女音");
            ModBookSource.AudioResource voiced = source.fetchChapterAudio(
                    FanqieBookSource.CHAPTER_SCHEME + bookId + "/" + chapters.get(1).id());
            System.out.println("    用该音色取音频：" + (voiced == null ? "null" : voiced.audioBytes().length + " 字节"));
            if (voiced == null || voiced.audioBytes().length == 0) {
                failures++;
            }
            com.mcphone.addon.fanqie.data.AudioPrefs.setVoice("");
            String fallback = com.mcphone.addon.fanqie.data.AppApi.get().resolveTone(bookId);
            System.out.println("    清空偏好 → " + fallback + "（官方推荐）");
        } catch (Exception e) {
            failures++;
            System.out.println("    失败：" + e);
        }
        System.out.println(failures == 0 ? "冒烟测试全部通过" : "冒烟测试有 " + failures + " 项失败");
        if (failures > 0) {
            System.exit(1);
        }
    }
}


