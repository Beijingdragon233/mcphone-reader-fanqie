package com.mcphone.addon.fanqie;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mcphone.addon.fanqie.data.AppSign;
import com.mcphone.addon.fanqie.data.Hashes;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 签名移植的对拍自测：拿 fanqie-desktop 里由参考实现生成的金标向量逐字比对。
 *
 * <p>不需要启动 Minecraft，构建时由 {@code fanqieSignSelfTest} 任务执行。</p>
 */
public final class AppSignSelfTest {

    private static int checks;

    public static void main(String[] args) throws Exception {
        sm3Vector();
        appSignVectors();
        System.out.println("签名对拍通过：" + checks + " 项");
    }

    private static void sm3Vector() {
        byte[] got = Hashes.sm3("abc".getBytes(StandardCharsets.UTF_8));
        String want = "66c7f0f462eeedd9d1f2d46bdc10e4e24167c4875cf2f7a2297da02b8f4ba8e0";
        check(want.equals(Hashes.hex(got)), "SM3(\"abc\") 与国标向量不一致：" + Hashes.hex(got));
    }

    private static void appSignVectors() throws Exception {
        JsonArray vectors;
        try (InputStream in = AppSignSelfTest.class.getResourceAsStream("/appsign_vectors.json")) {
            if (in == null) {
                throw new IllegalStateException("找不到 appsign_vectors.json");
            }
            vectors = JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonArray();
        }

        List<Map.Entry<String, String>> pairs = new ArrayList<>();
        pairs.add(Map.entry("iid", "2196144468534816"));
        pairs.add(Map.entry("device_id", "2196144468530720"));
        pairs.add(Map.entry("aid", "1967"));
        pairs.add(Map.entry("cdid", "b99edba5-a4de-42d7-bf85-8c017c557875"));
        pairs.add(Map.entry("item_id", "7647057709778387518"));
        pairs.add(Map.entry("x y", "中文*~'()!"));

        AppSign.Entropy ent = new AppSign.Entropy(
                107, 11234, 0, 0x9a3b1c2d, 0x12345678, 0xdeadbeef, 0xbeef, 0xcafebeef);

        Set<Integer> branches = new LinkedHashSet<>();
        int index = 0;
        for (JsonElement element : vectors) {
            JsonObject v = element.getAsJsonObject();
            byte[] body = v.get("body").isJsonNull()
                    ? null
                    : v.get("body").getAsString().getBytes(StandardCharsets.UTF_8);
            long now = v.get("now").getAsLong();
            AppSign.Signed signed = AppSign.signWith(pairs, now, "2196144468530720", "6.1.7.32", body, ent);

            check(signed.query().equals(v.get("query").getAsString()),
                    "向量 #" + index + "（now=" + now + "）query 不一致：\n  期望 " + v.get("query").getAsString()
                            + "\n  实际 " + signed.query());

            JsonObject wantHeaders = v.getAsJsonObject("headers");
            for (String key : wantHeaders.keySet()) {
                String want = wantHeaders.get(key).getAsString();
                if (want.isEmpty()) {
                    continue;
                }
                String got = signed.headers().get(key);
                if (!want.equals(got)) {
                    System.out.println("DIFF vector #" + index + " header " + key
                            + " wantLen=" + want.length() + " gotLen=" + (got == null ? -1 : got.length()));
                    if (got != null) {
                        int diff = -1;
                        for (int i = 0; i < Math.min(want.length(), got.length()); i++) {
                            if (want.charAt(i) != got.charAt(i)) {
                                diff = i;
                                break;
                            }
                        }
                        System.out.println("  firstDiffChar=" + diff);
                    }
                }
                check(want.equals(got), "向量 #" + index + "（now=" + now + "）头 " + key + " 不一致：\n  期望 "
                        + want + "\n  实际 " + got);
            }
            branches.add(v.get("branch").getAsInt());
            index++;
        }

        check(branches.contains(0) && branches.contains(2),
                "金标向量没有覆盖 f13 的分支 0/2，实际：" + branches);
        check(vectors.size() >= 8, "金标向量数量异常：" + vectors.size());
    }

    private static void check(boolean ok, String message) {
        if (!ok) {
            throw new AssertionError(message);
        }
        checks++;
    }
}

