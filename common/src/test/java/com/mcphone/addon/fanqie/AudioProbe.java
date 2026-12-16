package com.mcphone.addon.fanqie;

import com.mcphone.addon.fanqie.data.AppApi;
import com.mcphone.addon.fanqie.data.CencAudio;
import com.mcphone.addon.fanqie.data.Http;
import com.mcphone.addon.fanqie.data.SpadeKey;
import com.mcphone.addon.fanqie.data.WebApi;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/** 临时探针：验证 spade_a → 内容密钥 → CENC 解密 → Ogg Opus 全链路。 */
public final class AudioProbe {

    public static void main(String[] args) throws Exception {
        String bookId = args.length > 0 ? args[0] : "6983938353934634020";
        List<WebApi.Chapter> chapters = WebApi.chapters(bookId);
        WebApi.Chapter chapter = chapters.get(Math.min(3, chapters.size() - 1));
        String tone = AppApi.get().defaultTone(bookId);
        System.out.println("书 " + bookId + " / 章 " + chapter.id() + "（" + chapter.title() + "）/ 音色 " + tone);

        AppApi.AudioInfo info = AppApi.get().audioPlayInfo(chapter.id(), tone);
        System.out.println("is_encrypt=" + info.encrypted() + "，video_model " + info.videoModel().length() + " 字符");
        Files.writeString(Path.of("build-video-model.json"), info.videoModel());
        com.google.gson.JsonObject model = com.google.gson.JsonParser.parseString(info.videoModel()).getAsJsonObject();
        System.out.println("video_model 顶层键：" + model.keySet());
        com.google.gson.JsonElement vl = model.get("video_list");
        if (vl != null && vl.isJsonArray()) {
            System.out.println("video_list " + vl.getAsJsonArray().size() + " 条");
            for (com.google.gson.JsonElement el : vl.getAsJsonArray()) {
                com.google.gson.JsonObject s = el.getAsJsonObject();
                System.out.println("  流键：" + s.keySet());
                com.google.gson.JsonElement ei = s.get("encrypt_info");
                if (ei != null) {
                    System.out.println("  encrypt_info：" + ei);
                }
                break;
            }
        }

        byte[] key = AppApi.contentKey(info.videoModel(), info.mainUrl());
        System.out.println("派生密钥：" + (key == null ? "null" : hex(key)));

        Http.Response res = Http.get(info.mainUrl(), Map.of("User-Agent", "com.dragon.read"), Duration.ofSeconds(90));
        byte[] mp4 = res.body();
        System.out.println("下载 " + mp4.length + " 字节");

        CencAudio.Result result = CencAudio.toOggOpus(mp4, key);
        System.out.println("转封装完成：" + result.ogg().length + " 字节，"
                + result.packets() + " 个包，声道 " + result.channels() + "，加密=" + result.encrypted());
        Path out = Path.of("build-audio-probe.ogg");
        Files.write(out, result.ogg());
        System.out.println("已写出 " + out.toAbsolutePath());
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) {
            sb.append(String.format("%02x", x));
        }
        return sb.toString();
    }
}

