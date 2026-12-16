package com.mcphone.addon.fanqie.data;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;

/**
 * 哈希与小工具：MD5 / SM3(GB/T 32905-2016) / hex / base64 / 小端读写。
 *
 * <p>移植自 fanqie-desktop 的 {@code crypto.rs} 与 {@code appsign.rs}，算法细节必须逐位一致，
 * 签名侧有金标向量对拍（见 {@code AppSignSelfTest}）。</p>
 */
public final class Hashes {

    private static final char[] HEX_LOWER = "0123456789abcdef".toCharArray();
    private static final char[] HEX_UPPER = "0123456789ABCDEF".toCharArray();

    private Hashes() {}

    // ------------------------------------------------------------------ MD5

    public static byte[] md5(byte[] data) {
        try {
            return MessageDigest.getInstance("MD5").digest(data);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("运行环境缺少 MD5", e);
        }
    }

    public static String md5Hex(byte[] data) {
        return hex(md5(data));
    }

    public static String md5HexUpper(byte[] data) {
        return hexUpper(md5(data));
    }

    // ------------------------------------------------------------------ SM3

    private static int p0(int x) {
        return x ^ Integer.rotateLeft(x, 9) ^ Integer.rotateLeft(x, 17);
    }

    private static int p1(int x) {
        return x ^ Integer.rotateLeft(x, 15) ^ Integer.rotateLeft(x, 23);
    }

    public static byte[] sm3(byte[] data) {
        long bitLen = (long) data.length * 8L;
        int total = data.length + 1;
        while (total % 64 != 56) {
            total++;
        }
        total += 8;

        byte[] msg = new byte[total];
        System.arraycopy(data, 0, msg, 0, data.length);
        msg[data.length] = (byte) 0x80;
        for (int i = 0; i < 8; i++) {
            msg[total - 1 - i] = (byte) (bitLen >>> (8 * i));
        }

        int[] state = {
                0x7380166F, 0x4914B2B9, 0x172442D7, 0xDA8A0600,
                0xA96F30BC, 0x163138AA, 0xE38DEE4D, 0xB0FB0E4E,
        };

        int[] w = new int[68];
        for (int off = 0; off < total; off += 64) {
            for (int i = 0; i < 16; i++) {
                w[i] = be32(msg, off + i * 4);
            }
            for (int i = 16; i < 68; i++) {
                w[i] = p1(w[i - 16] ^ w[i - 9] ^ Integer.rotateLeft(w[i - 3], 15))
                        ^ Integer.rotateLeft(w[i - 13], 7)
                        ^ w[i - 6];
            }
            int a = state[0], b = state[1], c = state[2], d = state[3];
            int e = state[4], f = state[5], g = state[6], h = state[7];
            for (int i = 0; i < 64; i++) {
                int t = i <= 15 ? 0x79CC4519 : 0x7A879D8A;
                int ss1 = Integer.rotateLeft(
                        Integer.rotateLeft(a, 12) + e + Integer.rotateLeft(t, i % 32), 7);
                int ss2 = ss1 ^ Integer.rotateLeft(a, 12);
                int ff;
                int gg;
                if (i <= 15) {
                    ff = a ^ b ^ c;
                    gg = e ^ f ^ g;
                } else {
                    ff = (a & b) | (a & c) | (b & c);
                    gg = (e & f) | (~e & g);
                }
                int tt1 = ff + d + ss2 + (w[i] ^ w[i + 4]);
                int tt2 = gg + h + ss1 + w[i];
                d = c;
                c = Integer.rotateLeft(b, 9);
                b = a;
                a = tt1;
                h = g;
                g = Integer.rotateLeft(f, 19);
                f = e;
                e = p0(tt2);
            }
            state[0] ^= a;
            state[1] ^= b;
            state[2] ^= c;
            state[3] ^= d;
            state[4] ^= e;
            state[5] ^= f;
            state[6] ^= g;
            state[7] ^= h;
        }

        byte[] out = new byte[32];
        for (int i = 0; i < 8; i++) {
            putBe32(out, i * 4, state[i]);
        }
        return out;
    }

    // ------------------------------------------------------------------ 编码

    public static String hex(byte[] data) {
        char[] out = new char[data.length * 2];
        for (int i = 0; i < data.length; i++) {
            int v = data[i] & 0xFF;
            out[i * 2] = HEX_LOWER[v >>> 4];
            out[i * 2 + 1] = HEX_LOWER[v & 15];
        }
        return new String(out);
    }

    public static String hexUpper(byte[] data) {
        char[] out = new char[data.length * 2];
        for (int i = 0; i < data.length; i++) {
            int v = data[i] & 0xFF;
            out[i * 2] = HEX_UPPER[v >>> 4];
            out[i * 2 + 1] = HEX_UPPER[v & 15];
        }
        return new String(out);
    }

    public static byte[] unhex(String s) {
        int n = s.length() / 2;
        byte[] out = new byte[n];
        for (int i = 0; i < n; i++) {
            out[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    public static String base64(byte[] data) {
        return Base64.getEncoder().encodeToString(data);
    }

    public static byte[] base64Decode(String s) {
        return Base64.getDecoder().decode(s.trim());
    }

    // ------------------------------------------------------------------ 字节级旋转

    /** u8 循环左移（Integer.rotateLeft 是 32 位的，不能直接用在字节上）。 */
    public static int rotl8(int v, int n) {
        int x = v & 0xFF;
        int s = n & 7;
        return s == 0 ? x : ((x << s) | (x >>> (8 - s))) & 0xFF;
    }

    /** u8 循环右移。 */
    public static int rotr8(int v, int n) {
        int x = v & 0xFF;
        int s = n & 7;
        return s == 0 ? x : ((x >>> s) | (x << (8 - s))) & 0xFF;
    }

    /** u8 逐位反转。 */
    public static int rev8(int v) {
        return Integer.reverse(v & 0xFF) >>> 24;
    }

    // ------------------------------------------------------------------ 小端/大端

    public static int le32(byte[] b, int off) {
        return (b[off] & 0xFF)
                | (b[off + 1] & 0xFF) << 8
                | (b[off + 2] & 0xFF) << 16
                | (b[off + 3] & 0xFF) << 24;
    }

    public static long le64(byte[] b, int off) {
        long v = 0;
        for (int i = 7; i >= 0; i--) {
            v = (v << 8) | (b[off + i] & 0xFFL);
        }
        return v;
    }

    public static byte[] le32(int v) {
        return new byte[]{(byte) v, (byte) (v >>> 8), (byte) (v >>> 16), (byte) (v >>> 24)};
    }

    public static byte[] le64(long v) {
        byte[] out = new byte[8];
        for (int i = 0; i < 8; i++) {
            out[i] = (byte) (v >>> (8 * i));
        }
        return out;
    }

    public static int be32(byte[] b, int off) {
        return (b[off] & 0xFF) << 24
                | (b[off + 1] & 0xFF) << 16
                | (b[off + 2] & 0xFF) << 8
                | (b[off + 3] & 0xFF);
    }

    public static void putBe32(byte[] b, int off, int v) {
        b[off] = (byte) (v >>> 24);
        b[off + 1] = (byte) (v >>> 16);
        b[off + 2] = (byte) (v >>> 8);
        b[off + 3] = (byte) v;
    }

    public static byte[] be32Bytes(int v) {
        return new byte[]{(byte) (v >>> 24), (byte) (v >>> 16), (byte) (v >>> 8), (byte) v};
    }

    /** u32 的无符号十进制表示（拼签名参数用）。 */
    public static String u32(int v) {
        return Integer.toUnsignedString(v);
    }

    /** u64 的无符号十进制表示。 */
    public static String u64(long v) {
        return Long.toUnsignedString(v);
    }

    public static byte[] concat(byte[]... parts) {
        int n = 0;
        for (byte[] p : parts) {
            n += p.length;
        }
        byte[] out = new byte[n];
        int at = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, out, at, p.length);
            at += p.length;
        }
        return out;
    }
}
