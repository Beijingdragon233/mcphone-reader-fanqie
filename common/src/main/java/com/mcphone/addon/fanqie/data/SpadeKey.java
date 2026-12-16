package com.mcphone.addon.fanqie.data;

import java.nio.charset.StandardCharsets;

/**
 * 从播放信息里的 {@code spade_a} 派生内容密钥（16 字节 AES-128）。
 *
 * <p>移植自 <a href="https://github.com/duongden/fqapp1">fqapp1</a> 的
 * {@code derive_spade_content_key}（GPL-3.0）。流程是：base64 解码 → 用前 3 字节算出长度 →
 * 一段交错的状态机异或/移位 → 得到 32 个 ASCII 十六进制字符 → 解出 16 字节密钥。</p>
 */
public final class SpadeKey {

    private SpadeKey() {}

    /** @return 16 字节密钥；无法派生时返回 {@code null} */
    public static byte[] derive(String value) {
        if (value == null || value.isEmpty()) {
            return null;
        }
        byte[] raw = base64(value);
        if (raw == null || raw.length < 3) {
            return null;
        }
        int outLen = raw.length - ((raw[0] & 0xFF) ^ (raw[1] & 0xFF) ^ (raw[2] & 0xFF)) + 0x2F;
        if (outLen < 33 || outLen + 1 > raw.length) {
            return null;
        }

        byte[] buf = new byte[outLen];
        System.arraycopy(raw, 1, buf, 0, outLen);
        byte[] src = buf.clone();

        int prevA = 0x55;
        int prevB = 0xF6;
        for (int i = 0; i < src.length; i++) {
            int cur = src[i] & 0xFF;
            int keep;
            if ((i & 1) == 1) {
                keep = cur;
            } else {
                keep = prevA;
                prevA = prevB;
                prevB = cur;
            }
            buf[i] = (byte) (((prevA ^ cur) - Integer.bitCount(i) - 0x15) & 0xFF);
            prevA = keep;
        }

        // 变换后第 1..33 字节是 32 个 ASCII 十六进制字符
        String hex = new String(buf, 1, 32, StandardCharsets.ISO_8859_1);
        byte[] key = unhex(hex);
        return key != null && key.length == 16 ? key : null;
    }

    private static byte[] base64(String text) {
        String trimmed = text.trim();
        int pad = (4 - trimmed.length() % 4) % 4;
        StringBuilder sb = new StringBuilder(trimmed);
        for (int i = 0; i < pad; i++) {
            sb.append('=');
        }
        String cleaned = sb.toString().replace("\r", "").replace("\n", "");
        try {
            return java.util.Base64.getDecoder().decode(cleaned);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static byte[] unhex(String hex) {
        if (hex.length() % 2 != 0) {
            return null;
        }
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++) {
            int hi = Character.digit(hex.charAt(i * 2), 16);
            int lo = Character.digit(hex.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) {
                return null;
            }
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }
}
