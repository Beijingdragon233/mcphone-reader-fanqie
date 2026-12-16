package com.mcphone.addon.fanqie.data;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import static com.mcphone.addon.fanqie.data.Hashes.base64;
import static com.mcphone.addon.fanqie.data.Hashes.base64Decode;
import static com.mcphone.addon.fanqie.data.Hashes.be32Bytes;
import static com.mcphone.addon.fanqie.data.Hashes.concat;
import static com.mcphone.addon.fanqie.data.Hashes.hex;
import static com.mcphone.addon.fanqie.data.Hashes.hexUpper;
import static com.mcphone.addon.fanqie.data.Hashes.le32;
import static com.mcphone.addon.fanqie.data.Hashes.le64;
import static com.mcphone.addon.fanqie.data.Hashes.md5;
import static com.mcphone.addon.fanqie.data.Hashes.sm3;
import static com.mcphone.addon.fanqie.data.Hashes.unhex;
import static com.mcphone.addon.fanqie.data.Hashes.u32;
import static com.mcphone.addon.fanqie.data.Hashes.u64;

/**
 * 番茄 App 新版请求签名：x-gorgon / x-helios / x-medusa，x-argus 与 x-ladon 退化为时间戳。
 *
 * <p>逐字节移植自 fanqie-desktop 的 {@code src-tauri/src/appsign.rs}（其本身移植自参考实现），
 * 所有 {@code u32}/{@code u64} 运算在 Java 里分别用 {@code int}/{@code long} 承载，
 * 无符号右移用 {@code >>>}，与 Rust 的 wrapping 语义一致。改动后请跑
 * {@code AppSignSelfTest} 与金标向量对拍。</p>
 */
public final class AppSign {

    private AppSign() {}

    // ------------------------------------------------------------------ 数据结构

    /** 签名用到的随机量；自测时固定下来与参考实现对齐。 */
    public record Entropy(
            long envLaunch,
            long envPid,
            long nowSecs,
            int messageRandom,
            int random,
            int packedRandom,
            int gorgonRandom,
            int heliosRandom) {

        public static Entropy draw(long nowMs) {
            byte[] b = new byte[16];
            ThreadLocalRandom rnd = ThreadLocalRandom.current();
            for (int i = 0; i < 16; i++) {
                b[i] = (byte) rnd.nextInt(256);
            }
            long n = le64(b, 0);
            int gorgon = ((b[12] & 0xFF) | (b[13] & 0xFF) << 8);
            return new Entropy(
                    100 + Long.remainderUnsigned(n, 21),
                    10001 + (((b[8] & 0xFF) | (b[9] & 0xFF) << 8) % 2000),
                    nowMs / 1000,
                    le32(b, 0),
                    le32(b, 4),
                    le32(b, 8),
                    gorgon,
                    le32(b, 12));
        }
    }

    /** 签好的请求：query 原样拼到网址后面（已含 ts、_rticket），headers 是签名头。 */
    public record Signed(String query, Map<String, String> headers) {}

    // ------------------------------------------------------------------ 随机数 / 查询串

    private static int getIv(int iv, byte[] data) {
        int value = iv;
        for (int i = 0; i < data.length; i++) {
            int b = data[i] & 0xFF;
            if ((i & 1) == 0) {
                value = (value >>> 4) ^ value ^ (value << 6) ^ b;
            } else {
                value = ~((value >>> 7) ^ value ^ (b | (value << 12)));
            }
        }
        return value;
    }

    private static int sumMd5(byte[] data) {
        int check = 0x20220420;
        int n = Math.min(12, data.length);
        for (int i = 0; i < n; i++) {
            int d = data[i] & 0xFF;
            int temp;
            if ((i & 1) == 0) {
                temp = (check >>> 3) ^ check;
                check = d ^ (check << 7);
            } else {
                temp = (check >>> 5) ^ check;
                check = ~(d | (check << 11));
            }
            check ^= temp;
        }
        return (check | 4) ^ 0x01000000;
    }

    static int branchOf(byte[] querySm3, byte[] bodyMd5, byte[] ts) {
        int iv = getIv(getIv(getIv(0x20230928, querySm3), bodyMd5), ts);
        int low = iv & 15;
        return low - ((low * 171) >> 9) * 3;
    }

    private static boolean keepAsIs(int c) {
        if ((c >= '0' && c <= '9') || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) {
            return true;
        }
        return "-_.!~*'()".indexOf(c) >= 0;
    }

    private static String encodeComponent(String s) {
        StringBuilder out = new StringBuilder();
        for (byte raw : s.getBytes(java.nio.charset.StandardCharsets.UTF_8)) {
            int c = raw & 0xFF;
            if (keepAsIs(c)) {
                out.append((char) c);
            } else {
                out.append('%').append(Character.toUpperCase(Character.forDigit(c >>> 4, 16)))
                        .append(Character.toUpperCase(Character.forDigit(c & 15, 16)));
            }
        }
        return out.toString();
    }

    private static String encodeQuery(List<Map.Entry<String, String>> pairs) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : pairs) {
            if (sb.length() > 0) {
                sb.append('&');
            }
            sb.append(encodeComponent(e.getKey())).append('=').append(encodeComponent(e.getValue()));
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ x-gorgon

    private static byte[] rc4Gorgon(byte[] data, byte[] key) {
        int[] s = new int[256];
        for (int i = 0; i < 256; i++) {
            s[i] = i;
        }
        int j = 0;
        // App 里的变体：只做 s[i]=s[j]，不是标准 RC4 的交换
        for (int i = 0; i < 256; i++) {
            j = (j + s[i] + (key[i % key.length] & 0xFF)) & 255;
            s[i] = s[j];
        }
        int i = 0;
        j = 0;
        byte[] out = new byte[data.length];
        for (int n = 0; n < data.length; n++) {
            i += 1;
            j = (j + s[i & 255]) & 255;
            int y = s[j];
            s[i & 255] = y;
            out[n] = (byte) ((data[n] & 0xFF) ^ s[(y * 2) & 255]);
        }
        return out;
    }

    private static String xGorgon(String query, byte[] body, int khronos, int r) {
        byte[] queryMd5 = md5(query.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        byte[] bodyMd5 = body == null ? new byte[16] : md5(body);

        byte[] payload = new byte[20];
        System.arraycopy(queryMd5, 0, payload, 0, 4);
        System.arraycopy(bodyMd5, 0, payload, 4, 4);
        // payload[8..12] 全 0
        System.arraycopy(Hashes.le32(SignConsts.GORGON_SDK_VERSION), 0, payload, 12, 4);
        System.arraycopy(be32Bytes(khronos), 0, payload, 16, 4);

        byte[] key = {(byte) 0x4A, 0x40, 0x16, (byte) (r >>> 8), 0x47, 0x6C, 0x01, (byte) r};
        byte[] out = rc4Gorgon(payload, key);
        int n = out.length;
        for (int i = 0; i < n; i++) {
            int swapped = Hashes.rotl8(out[i] & 0xFF, 4);
            int next = (i + 1 < n ? out[i + 1] : out[0]) & 0xFF;
            int rev = Hashes.rev8(next ^ swapped);
            out[i] = (byte) (~(rev ^ 20) & 0xFF);
        }

        byte[] result = new byte[6 + n];
        result[0] = (byte) 0x84;
        result[1] = 0x04;
        result[2] = (byte) r;
        result[3] = (byte) (r >>> 8);
        result[4] = 0x40;
        result[5] = 0x01;
        System.arraycopy(out, 0, result, 6, n);
        return hex(result);
    }

    // ------------------------------------------------------------------ x-helios

    private static long[] diffuse(long[] words) {
        long[] table = new long[35];
        table[0] = words[0];
        long b0 = words[0];
        long b8 = words[1];
        java.util.ArrayDeque<Long> queue = new java.util.ArrayDeque<>();
        queue.addLast(words[2]);
        queue.addLast(words[3]);
        for (long i = 0; i < 34; i++) {
            long x8 = (Long.rotateRight(b8, 8) + b0) ^ i;
            queue.addLast(x8);
            x8 ^= Long.rotateRight(b0, 61);
            table[(int) i + 1] = x8;
            b0 = x8;
            b8 = queue.removeFirst();
        }
        return table;
    }

    private static String xHelios(int khronos, int r) {
        byte[] seed = concat(Hashes.le32(r), SignConsts.APP_ID.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        byte[] ascii = hex(md5(seed)).getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        long[] words = new long[4];
        for (int i = 0; i < 4; i++) {
            words[i] = le64(ascii, i * 8);
        }
        long[] table = diffuse(words);

        String text = u32(khronos) + "-" + SignConsts.CHANNEL_ID + "-" + SignConsts.APP_ID;
        byte[] textBytes = text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        int fill = 16 - textBytes.length % 16;
        byte[] padded = new byte[(textBytes.length + 16) / 16 * 16];
        java.util.Arrays.fill(padded, (byte) fill);
        System.arraycopy(textBytes, 0, padded, 0, textBytes.length);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(Hashes.le32(r));
        for (int off = 0; off < padded.length; off += 16) {
            long a = le64(padded, off);
            long b = le64(padded, off + 8);
            for (int t = 0; t < 34; t++) {
                long tt = table[t];
                b = tt ^ (a + Long.rotateRight(b, 8));
                a = b ^ Long.rotateRight(a, 61);
            }
            out.writeBytes(Hashes.le64(a));
            out.writeBytes(Hashes.le64(b));
        }
        return base64(out.toByteArray());
    }

    // ------------------------------------------------------------------ protobuf

    private static final class Pb {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();

        Pb varint(long v) {
            while (v > 127) {
                out.write((int) (v & 127) | 128);
                v >>>= 7;
            }
            out.write((int) v);
            return this;
        }

        Pb bytes(long tag, byte[] body) {
            if (body.length > 0) {
                varint((tag << 3) | 2);
                varint(body.length);
                out.writeBytes(body);
            }
            return this;
        }

        Pb string(long tag, String s) {
            return bytes(tag, s.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }

        Pb sint(long tag, long v) {
            varint(tag << 3);
            varint((v << 1) ^ (v >> 63));
            return this;
        }

        Pb float32(long tag, float v) {
            varint((tag << 3) | 5);
            int bits = Float.floatToRawIntBits(v);
            out.writeBytes(Hashes.le32(bits));
            return this;
        }

        byte[] build() {
            return out.toByteArray();
        }
    }

    // ------------------------------------------------------------------ medusa 的自定义 AES

    private static volatile byte[] sboxCache;

    private static byte[] medusaSbox() {
        byte[] cached = sboxCache;
        if (cached == null) {
            cached = base64Decode(SignConsts.MEDUSA_SBOX_B64);
            sboxCache = cached;
        }
        return cached;
    }

    private static byte[][] expandAes(byte[] key, int word) {
        int init = SignConsts.AES_INIT_WORD[word];
        byte[] bx = medusaSbox();
        int base = word * 256;
        byte[] initial = Hashes.le32(init);

        byte[] e = new byte[48];
        for (int i = 0; i < 16; i++) {
            e[i] = (byte) (initial[i % 4] ^ key[i]);
        }
        int rounds = 8;
        for (int i = 4; i < 12; i++) {
            int at = 4 * (i - 1);
            int a = e[at] & 0xFF;
            int b = e[at + 1] & 0xFF;
            int c = e[at + 2] & 0xFF;
            int d = e[at + 3] & 0xFF;
            if ((i & 3) == 0) {
                int t = ((init >>> (rounds & 24)) & 0xFF) ^ (bx[base + b] & 0xFF);
                b = bx[base + c] & 0xFF;
                c = bx[base + d] & 0xFF;
                d = bx[base + a] & 0xFF;
                a = t;
            }
            rounds = rounds + 2;
            e[at + 4] = (byte) (a ^ e[at - 12]);
            e[at + 5] = (byte) (b ^ e[at - 11]);
            e[at + 6] = (byte) (c ^ e[at - 10]);
            e[at + 7] = (byte) (d ^ e[at - 9]);
        }
        byte[][] keys = new byte[12][4];
        for (int i = 0; i < 12; i++) {
            keys[i][0] = e[i * 4];
            keys[i][1] = e[i * 4 + 1];
            keys[i][2] = e[i * 4 + 2];
            keys[i][3] = e[i * 4 + 3];
        }
        return keys;
    }

    private static void addCon(byte[][] state, byte[][] keys, int keyOffset, int[] con2) {
        for (int i = 0; i < 4; i++) {
            for (int j = 0; j < 4; j++) {
                state[i][j] ^= keys[keyOffset + i][con2[j]];
            }
        }
    }

    private static void aesSub(byte[] bx, int base, byte[][] state, int[] con2) {
        for (int i = 0; i < 4; i++) {
            for (int j = 0; j < 4; j++) {
                state[i][j] = bx[base + (state[i][j] & 0xFF)];
            }
        }
        byte[][] old = copyState(state);
        for (int i = 0; i < 4; i++) {
            System.arraycopy(old[con2[i]], 0, state[i], 0, 4);
        }
    }

    private static void aesShift(int[] order, byte[][] state) {
        byte[] flat = new byte[16];
        for (int i = 0; i < 4; i++) {
            System.arraycopy(state[i], 0, flat, i * 4, 4);
        }
        for (int i = 0; i < 16; i++) {
            state[i / 4][i % 4] = flat[order[i]];
        }
    }

    private static void aesShiftCon(byte[][] state, int[] con2) {
        byte[][] old = copyState(state);
        for (int i = 0; i < 4; i++) {
            for (int j = 0; j < 4; j++) {
                state[i][j] = old[i][con2[j]];
            }
        }
    }

    private static byte[][] copyState(byte[][] state) {
        byte[][] copy = new byte[4][4];
        for (int i = 0; i < 4; i++) {
            System.arraycopy(state[i], 0, copy[i], 0, 4);
        }
        return copy;
    }

    private static byte xt(byte x) {
        int v = (x & 0xFF) << 1;
        if ((x & 128) != 0) {
            v ^= 0x1B;
        }
        return (byte) v;
    }

    private static void mixColumns(byte[][] s) {
        for (int i = 0; i < 4; i++) {
            byte t = (byte) (s[0][i] ^ s[1][i] ^ s[2][i] ^ s[3][i]);
            byte u = s[0][i];
            s[0][i] ^= (byte) (t ^ xt((byte) (s[0][i] ^ s[1][i])));
            s[1][i] ^= (byte) (t ^ xt((byte) (s[1][i] ^ s[2][i])));
            s[2][i] ^= (byte) (t ^ xt((byte) (s[2][i] ^ s[3][i])));
            s[3][i] ^= (byte) (t ^ xt((byte) (s[3][i] ^ u)));
        }
    }

    private static byte[] aesBlock(byte[] bx, int base, int[] con2, int[] order, byte[][] keys, byte[] value) {
        byte[][] state = new byte[4][4];
        for (int i = 0; i < 4; i++) {
            System.arraycopy(value, i * 4, state[i], 0, 4);
        }
        addCon(state, keys, 0, con2);
        for (int i = 1; i <= 2; i++) {
            aesSub(bx, base, state, con2);
            aesShift(order, state);
            if (i == 1) {
                aesShiftCon(state, con2);
                mixColumns(state);
            }
            addCon(state, keys, i * 4, con2);
        }
        for (int i = 0; i < 4; i++) {
            for (int j = 0; j < 4; j++) {
                state[i][j] ^= keys[4 + i][j];
            }
        }
        byte[] out = new byte[16];
        for (int k = 0; k < 16; k++) {
            out[k] = state[k / 4][k % 4];
        }
        return out;
    }

    private static byte[] medusaEncrypt(byte[] data, int khronos) {
        byte[] src = data.clone();
        byte[] plaintext = new byte[32];
        for (int i = 0; i < 31; i++) {
            int at = i * 8;
            int s0 = src[at] & 0xFF;
            int s1 = src[at + 1] & 0xFF;
            int s2 = src[at + 2] & 0xFF;
            int s3 = src[at + 3] & 0xFF;
            int s4 = src[at + 4] & 0xFF;
            int s5 = src[at + 5] & 0xFF;
            int s6 = src[at + 6] & 0xFF;
            int s7 = src[at + 7] & 0xFF;
            plaintext[i] = (byte) (((s0 >> 4) & 2)
                    | (s1 & 64)
                    | ((s2 >> 2) & 1)
                    | ((s3 << 3) & 128)
                    | ((s4 >> 1) & 4)
                    | ((s5 << 3) & 16)
                    | ((s6 << 5) & 32)
                    | ((s7 >> 4) & 8));
        }
        plaintext[31] = 1;

        int word = khronos & 3;
        byte[] bx = medusaSbox();
        int base = word * 256;
        byte[][] keys = expandAes(unhex(SignConsts.MEDUSA_AES_KEY_HEX), word);
        byte[] previous = unhex(SignConsts.MEDUSA_AES_IV_HEX);

        byte[] blocks = new byte[32];
        for (int off : new int[]{0, 16}) {
            byte[] input = new byte[16];
            for (int i = 0; i < 16; i++) {
                input[i] = (byte) (plaintext[off + i] ^ previous[i]);
            }
            byte[] value = aesBlock(bx, base, SignConsts.AES_CON2[word], SignConsts.AES_ORDER[word], keys, input);
            System.arraycopy(value, 0, blocks, off, 16);
            previous = value;
        }

        for (int i = 0; i < 31; i++) {
            int at = i * 8;
            int k = blocks[i] & 0xFF;
            src[at] = (byte) ((src[at] & 0xDF) | ((k << 4) & 32));
            src[at + 1] = (byte) ((src[at + 1] & 0xBF) | (k & 64));
            src[at + 2] = (byte) ((src[at + 2] & 0xFB) | ((k << 2) & 4));
            src[at + 3] = (byte) ((src[at + 3] & 0xEF) | ((k >>> 3) & 16));
            src[at + 4] = (byte) ((src[at + 4] & 0xF7) | ((k + k) & 8));
            src[at + 5] = (byte) ((src[at + 5] & 0xFD) | ((k >>> 3) & 2));
            src[at + 6] = (byte) ((src[at + 6] & 0xFE) | ((k >>> 5) & 1));
            src[at + 7] = (byte) ((src[at + 7] & 0x7F) | ((k << 4) & 128));
        }

        byte[] out = new byte[1 + src.length];
        out[0] = blocks[31];
        System.arraycopy(src, 0, out, 1, src.length);
        return out;
    }

    // ------------------------------------------------------------------ f13 哈希

    private static int[] expandWords(byte[] data) {
        int[] di = new int[128];
        int n = data.length / 4;
        for (int i = 0; i < n; i++) {
            di[i] = Hashes.be32(data, i * 4);
        }
        int di0 = di[0];
        for (int i = 0; i < 112; i++) {
            int di1 = di[i + 1];
            int di14 = di[i + 14];
            int r1 = Integer.rotateLeft(di1, 14) ^ Integer.rotateLeft(di1, 25) ^ (di1 >>> 3);
            int r2 = Integer.rotateLeft(di14, 13) ^ Integer.rotateLeft(di14, 15) ^ (di14 >>> 10);
            di[i + 16] = di0 + di[i + 9] + r1 + r2;
            di0 = di1;
        }
        return di;
    }

    private static int[] mixRounds(int[] s, int[] r, int[] di, int[] tt, int ivV1) {
        int rounds = r[0];
        for (int i = 0; i < rounds; i++) {
            int base = ivV1 + i;
            int w = di[base & 127];
            int n1 = ((s[r[3]] ^ s[r[4]]) & s[r[1]]) ^ s[r[3]];
            int n2 = Integer.rotateLeft(s[r[1]], 26) ^ Integer.rotateLeft(s[r[1]], 21) ^ Integer.rotateLeft(s[r[1]], 7);
            int n4 = w + n1 + n2 + tt[base & 63] + s[r[5]];
            int n5 = Integer.rotateLeft(s[r[2]], 30) ^ Integer.rotateLeft(s[r[2]], 19) ^ Integer.rotateLeft(s[r[2]], 10);
            int n6 = (s[r[2]] & s[r[6]]) | ((s[r[2]] | s[r[6]]) & s[r[7]]);
            int n7 = n5 + n6;
            int old = s[r[9]];
            // Vec::rotate_right(1)：整体右移一个元素
            int last = s[s.length - 1];
            System.arraycopy(s, 0, s, 1, s.length - 1);
            s[0] = last;
            s[r[10]] = n7 + n4;
            s[r[8]] = old + n4;
        }
        return s;
    }

    private static byte[] shiftedPad(int[] seed, int shift) {
        byte[] out = new byte[seed.length];
        for (int i = 0; i < seed.length; i++) {
            int s = seed[i];
            out[i] = (byte) ((((s | (s << 8)) >>> shift) & 255));
        }
        return out;
    }

    private static byte[] branch0F13(byte[] querySm3, byte[] bodyMd5, byte[] ts, int khronos, int ivV0) {
        int ivV1 = SignConsts.BRANCH0_IV[Math.min(ivV0, SignConsts.BRANCH0_IV.length - 1)];
        int countV1 = (ivV1 + khronos + 1) & 255;
        int countV2 = ivV1 + khronos;

        int[] tt = new int[SignConsts.BRANCH0_TT.length];
        for (int i = 0; i < tt.length; i++) {
            tt[i] = Integer.rotateRight(SignConsts.BRANCH0_TT[i], countV1 & 31);
        }
        int n0 = (countV2 + 2) & 7;

        byte[] data = concat(querySm3, bodyMd5, ts,
                shiftedPad(new int[]{0xFA, 0x45, 0x61, 0xD7}, n0),
                unhex("00000000000001a0"));

        int[] di = expandWords(data);
        int[] init = new int[SignConsts.BRANCH0_INIT.length];
        for (int i = 0; i < init.length; i++) {
            init[i] = Integer.rotateRight(SignConsts.BRANCH0_INIT[i], countV2 & 31);
        }
        int[] d = mixRounds(init.clone(), SignConsts.BRANCH0_ROUNDS[ivV0], di, tt, ivV1);

        byte[] ret = new byte[32];
        for (int i = 0; i < 8; i++) {
            System.arraycopy(Hashes.be32Bytes(d[i] + init[i]), 0, ret, i * 4, 4);
        }
        for (int i = 0; i < 16; i++) {
            ret[i] ^= ret[16 + i];
        }
        byte[] out = new byte[20];
        System.arraycopy(ret, 0, out, 0, 16);
        System.arraycopy(Hashes.le32(sumMd5(java.util.Arrays.copyOfRange(ret, 0, 16))), 0, out, 16, 4);
        return out;
    }

    private static int md5V3Step(int kind, int a, int b, int c, int d, int m, int shift, int k) {
        int f;
        switch (kind) {
            case 0 -> f = (b & c) | (~b & d);
            case 1 -> f = (b & d) | (c & ~d);
            case 2 -> f = b ^ c ^ d;
            default -> f = c ^ (b | ~d);
        }
        return b + Integer.rotateLeft(a + f + m + k, shift);
    }

    private static byte[] md5SumV3(byte[] message, int countV2, byte[] orders, int countV1) {
        int[] sv = new int[SignConsts.BRANCH2_SV.length];
        for (int i = 0; i < sv.length; i++) {
            sv[i] = Integer.rotateRight(SignConsts.BRANCH2_SV[i], countV1 & 31);
        }
        int[] startRaw = {0x79E0F2FB, 0xC8B52570, 0xEBC2F8CD, 0x7C104D93};
        int[] start = new int[4];
        for (int i = 0; i < 4; i++) {
            start[i] = Integer.rotateRight(startRaw[i], countV2 & 31);
        }
        int endCount = (countV2 + 6) & 255;
        int[] endRaw = {0x19BE4866, 0xE85986B4, 0xE19B326E, 0x71D1D7D4};
        int[] end = new int[4];
        for (int i = 0; i < 4; i++) {
            end[i] = Integer.rotateRight(endRaw[i], endCount & 31);
        }

        int[] m = new int[16];
        for (int i = 0; i < 16; i++) {
            m[i] = le32(message, i * 4);
        }
        int a = start[0];
        int b = start[1];
        int c = start[2];
        int d = start[3];
        int[][] rounds = {{0, 7, 12, 17, 22}, {1, 5, 9, 14, 20}, {2, 4, 11, 16, 23}, {3, 6, 10, 15, 21}};
        for (int round = 0; round < 4; round++) {
            int kind = rounds[round][0];
            int offset = round * 16;
            for (int i = 0; i < 16; i++) {
                int w = m[orders[offset + i] & 0xFF];
                int k = sv[offset + i];
                int sh = rounds[round][1 + (i & 3)];
                switch (i & 3) {
                    case 0 -> a = md5V3Step(kind, a, b, c, d, w, sh, k);
                    case 1 -> d = md5V3Step(kind, d, a, b, c, w, sh, k);
                    case 2 -> c = md5V3Step(kind, c, d, a, b, w, sh, k);
                    default -> b = md5V3Step(kind, b, c, d, a, w, sh, k);
                }
            }
        }
        byte[] words = new byte[20];
        int[] vals = {a, b, c, d};
        for (int i = 0; i < 4; i++) {
            System.arraycopy(Hashes.le32(start[i] + vals[i] ^ end[i]), 0, words, i * 4, 4);
        }
        System.arraycopy(Hashes.le32(sumMd5(words)), 0, words, 16, 4);
        return words;
    }

    private static byte[] branch2F13(int iv, byte[] querySm3, byte[] bodyMd5, byte[] ts, int khronos) {
        int v = (iv & 13) * 86;
        int ivV0 = ((v >>> 15) & 255) + ((v >>> 8) & 255);
        int[] n1s = {0x8980F29B, 0xEB549C7F, 0xB08726DB, 0xD40CB5E6, 0xE8F559E4};
        int n1 = n1s[Math.min(ivV0, n1s.length - 1)];
        int countV1 = (n1 + khronos + 1) & 255;
        int countV2 = n1 + khronos;
        int shift = (countV2 + 5) & 7;

        byte[] data = concat(querySm3, bodyMd5, ts,
                shiftedPad(new int[]{0x84, 0x96, 0x77, 0x9D, 0xD4, 0x15, 0x0B, 0xF8}, shift),
                unhex("a0010000"));
        byte[] orders = unhex(SignConsts.BRANCH2_ORDERS_HEX);
        int begin = ivV0 << 6;
        return md5SumV3(data, countV2, java.util.Arrays.copyOfRange(orders, begin, begin + 64), countV1);
    }

    private static byte[] hashF13(byte[] querySm3, byte[] bodyMd5, byte[] ts, int khronos) {
        int iv = getIv(getIv(getIv(0x20230928, querySm3), bodyMd5), ts);
        int low = iv & 15;
        int ivV0 = (low * 171) >> 9;
        int branch = low - ivV0 * 3;
        if (branch == 2) {
            return branch2F13(iv, querySm3, bodyMd5, ts, khronos);
        }
        if (branch == 0) {
            return branch0F13(querySm3, bodyMd5, ts, khronos, ivV0);
        }
        byte[] summed = concat(querySm3, bodyMd5);
        byte[] out = new byte[36];
        System.arraycopy(querySm3, 0, out, 0, 16);
        System.arraycopy(bodyMd5, 0, out, 16, 16);
        System.arraycopy(Hashes.le32(sumMd5(summed)), 0, out, 32, 4);
        return out;
    }

    // ------------------------------------------------------------------ x-medusa

    private static byte[] xmxor(byte[] data, byte[] key) {
        int n = data.length;
        byte[] e = new byte[n];
        for (int i = 0; i < n; i++) {
            int at = (i * 4) & 28;
            int d0 = key[at] & 0xFF;
            int d1 = key[at + 1] & 0xFF;
            int d2 = (Hashes.rotl8(data[i] & 0xFF, 4) + d0) & 0xFF;
            d2 = (~d2 ^ d1) & 0xFF;
            d2 = (Hashes.rotl8(d2, 3) + d1) & 0xFF;
            d2 ^= d0;
            e[n - i - 1] = (byte) (~d2);
        }
        // 注意：last 是末两字节的异或，不是单取末字节
        int last = (e[n - 1] & 0xFF) ^ (e[n - 2] & 0xFF);
        int first = e[0] & 0xFF;
        e[0] = (byte) ((~last) + first);
        e[1] = (byte) (((e[0] & 0xFF) ^ (e[n - 1] & 0xFF) ^ 254) + (e[1] & 0xFF));
        int shifted = Hashes.rotl8(e[1] & 0xFF, 3);
        int fix2 = ((last - first) & 0xFF) ^ (shifted ^ 2);
        e[2] = (byte) ((e[2] & 0xFF) + fix2);
        for (int i = 0; i < n - 4; i++) {
            int temp = Hashes.rotl8(e[i + 2] & 0xFF, 3) ^ (e[i + 1] & 0xFF) ^ ((i + 3) & 0xFF);
            e[i + 3] = (byte) ((~temp) + (e[i + 3] & 0xFF));
        }
        e[n - 1] ^= e[n - 2];
        int sum = 0;
        for (int i = 1; i < n; i++) {
            sum += e[i] & 0xFF;
        }
        e[0] = (byte) (((e[0] & 0xFF) ^ (e[1] & 0xFF)) + (sum & 0xFF));
        return e;
    }

    private static byte[] deviceProto(String deviceId) {
        long t = 1728388016635L;
        return new Pb()
                .sint(1, 1)
                .sint(2, 2)
                .string(3, SignConsts.APP_ID)
                .string(4, deviceId)
                .string(5, "Ai6svO3PyrwDOUSmO6ZcResxu")
                .string(6, "!noperm!")
                .sint(7, -888888)
                .sint(8, -888888)
                .sint(9, 3)
                .sint(10, -888888)
                .string(11, "!notset!")
                .string(12, "Asia/Shanghai,8")
                .string(13, "zh_CN")
                .sint(14, 4)
                .float32(16, 255.24993896484375f)
                .float32(17, 35.58599090576172f)
                .float32(18, 3.467449188232422f)
                .float32(19, 3.467449188232422f)
                .float32(20, 255.1754913330078f)
                .float32(21, 42.17544174194336f)
                .string(22, "16")
                .sint(23, 41)
                .sint(24, 36)
                .sint(25, t)
                .sint(26, t)
                .sint(27, t)
                .sint(28, t + 2)
                .sint(29, -1)
                .string(30, "25053RT47C")
                .string(31, "Redmi")
                .string(32, "25053RT47C")
                .string(33, "25053RT47C")
                .string(34, "Xiaomi")
                .string(35, "Redmi")
                .string(36, "Redmi")
                .sint(38, 31)
                .build();
    }

    /** x-medusa 的 protobuf 报文；单独拆出来便于与参考实现对拍。 */
    static byte[] buildMessage(String query, byte[] bodyMd5, byte[] querySm3, byte[] qbt,
                               int khronos, String deviceId, String versionName, Entropy ent) {
        byte[] nested = new Pb()
                .sint(1, 111)
                .sint(2, 10)
                .sint(3, 694367)
                .sint(5, 586952199)
                .build();
        byte[] nested13 = new Pb()
                .sint(1, ent.nowSecs())
                .sint(2, -2)
                .sint(4, 200)
                .build();
        byte[] env = new Pb()
                .sint(1, ent.envLaunch())
                .sint(2, 146331399)
                .sint(3, 146331396)
                .sint(5, 7)
                .string(6, "v04.06.04.03-bugfix")
                .sint(7, ent.envPid())
                .bytes(12, deviceProto(deviceId))
                .bytes(13, nested13)
                .string(14, versionName)
                .build();

        byte[] queryHash = sm3(concat(
                query.getBytes(java.nio.charset.StandardCharsets.UTF_8), bodyMd5,
                "none".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        byte[] fixed1 = unhex("f7e85ffad7d7dc3bd62ac87057cf6118");
        byte[] fixed2 = unhex("4001000000000000");

        return new Pb()
                .bytes(1, fixed1)
                .sint(2, 3)
                .sint(3, Integer.toUnsignedLong(ent.messageRandom()))
                .string(4, SignConsts.APP_ID)
                .string(5, deviceId)
                .string(6, SignConsts.CHANNEL_ID)
                .string(7, versionName)
                .string(8, "v04.06.04-ml-android")
                .sint(9, 67503104)
                .bytes(10, fixed2)
                .sint(12, Integer.toUnsignedLong(khronos))
                .bytes(13, qbt)
                .bytes(14, java.util.Arrays.copyOfRange(querySm3, 0, 6))
                .bytes(15, nested)
                .string(16, "AXYQOS6n2m60x1fVZHIrH3iol")
                .sint(17, Integer.toUnsignedLong(khronos))
                .bytes(19, queryHash)
                .string(20, "none")
                .sint(21, 312)
                .bytes(23, env)
                .string(24, "{\"cmr\":16777216,\"cmr2\":16777216,\"un_h\":1879194040,\"vpn\":0,\"kd\":0,"
                        + "\"fkd\":3672518972,\"pd\":-1872573247,\"dyn\":\"\",\"do\":0,\"tk\":true}")
                .build();
    }

    private static String xMedusa(String query, byte[] body, int khronos, String deviceId, String versionName, Entropy ent) {
        byte[] bodyMd5 = body == null ? new byte[16] : md5(body);
        byte[] querySm3 = sm3(query.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        byte[] ts = Hashes.le32(khronos);
        byte[] qbt = hashF13(querySm3, bodyMd5, ts, khronos);
        int check = ((querySm3[0] & 63) << 14) | 0x18000001 | ((qbt[0] & 63) << 8);

        byte[] fixed2 = unhex("4001000000000000");
        byte[] message = buildMessage(query, bodyMd5, querySm3, qbt, khronos, deviceId, versionName, ent);

        // 密钥派生：SM3(sign_key ‖ r ‖ sign_key) 做异或表，r 再折出 4 字节种子
        int r = ent.random();
        byte[] signKey = unhex(SignConsts.MEDUSA_SIGN_KEY_HEX);
        byte[] h = sm3(concat(signKey, Hashes.le32(r), signKey));
        int d1 = (r >>> 16) & 255;
        int seedWord = ~(((((d1 << 11) | (r >>> 24)) ^ (d1 >>> 5)) ^ d1));
        byte[] seed = Hashes.le32(seedWord);

        byte[] transformed = new byte[fixed2.length + message.length];
        System.arraycopy(fixed2, 0, transformed, 0, fixed2.length);
        System.arraycopy(xmxor(message, h), 0, transformed, fixed2.length, message.length);
        reverse(transformed);
        for (int i = 0; i < transformed.length; i++) {
            transformed[i] ^= seed[3 - (i & 3)];
        }

        ByteArrayOutputStream packed = new ByteArrayOutputStream();
        packed.write(0x35);
        packed.writeBytes(Hashes.le32(ent.packedRandom()));
        packed.writeBytes(Hashes.le32(check));
        packed.writeBytes(transformed);
        packed.write((byte) (r >>> 16));
        packed.write((byte) (r >>> 24));

        byte[] encrypted = medusaEncrypt(packed.toByteArray(), khronos);

        byte[] version = unhex("03000000f7e85ffad7d7dc3bd62ac87057cf6118");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int i = 0; i < version.length; i += 4) {
            out.writeBytes(Hashes.le32(le32(version, i) ^ khronos));
        }
        out.write((byte) r);
        out.write((byte) (r >>> 8));
        out.write(0);
        out.write(1);
        out.writeBytes(encrypted);
        return base64(out.toByteArray());
    }

    private static void reverse(byte[] data) {
        for (int i = 0, j = data.length - 1; i < j; i++, j--) {
            byte t = data[i];
            data[i] = data[j];
            data[j] = t;
        }
    }

    // ------------------------------------------------------------------ 组装

    public static Signed signWith(
            List<Map.Entry<String, String>> pairs,
            long nowMs,
            String deviceId,
            String versionName,
            byte[] body,
            Entropy ent) {

        byte[] bodyMd5 = body == null ? new byte[16] : md5(body);
        String query = "";
        long ticket = 0;
        int khronos = 0;

        // f13 落到分支 1 时签名不被接受：时间戳顺延 1ms 重签，最多 32 次
        for (int offset = 0; offset < 32; offset++) {
            ticket = nowMs + offset;
            khronos = (int) (ticket / 1000);
            List<Map.Entry<String, String>> withTicket = new ArrayList<>(pairs);
            withTicket.add(Map.entry("ts", u32(khronos)));
            withTicket.add(Map.entry("_rticket", u64(ticket)));
            query = encodeQuery(withTicket);
            if (branchOf(sm3(query.getBytes(java.nio.charset.StandardCharsets.UTF_8)), bodyMd5, Hashes.le32(khronos)) != 1) {
                break;
            }
        }

        long nowSecs = ent.nowSecs() == 0 ? khronos : ent.nowSecs();
        Entropy use = ent.nowSecs() == 0
                ? new Entropy(ent.envLaunch(), ent.envPid(), nowSecs, ent.messageRandom(), ent.random(),
                        ent.packedRandom(), ent.gorgonRandom(), ent.heliosRandom())
                : ent;

        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept", "application/json; charset=utf-8,application/x-protobuf");
        headers.put("x-xs-from-web", "0");
        headers.put("x-ss-req-ticket", u64(ticket));
        headers.put("x-tt-request-tag", "t=0;n=0");
        headers.put("sdk-version", "2");
        headers.put("passport-sdk-version", "50561");
        headers.put("x-vc-bdturing-sdk-version", "3.7.2.cn");
        headers.put("x-khronos", u32(khronos));
        headers.put("x-ladon", base64(be32Bytes(khronos)));
        headers.put("x-argus", base64(Hashes.le32(khronos)));
        headers.put("x-gorgon", xGorgon(query, body, khronos, ent.gorgonRandom()));
        headers.put("x-helios", xHelios(khronos, ent.heliosRandom()));
        headers.put("x-medusa", xMedusa(query, body, khronos, deviceId, versionName, use));
        if (body != null) {
            headers.put("Content-Type", "application/json; charset=UTF-8");
            headers.put("x-ss-stub", hexUpper(md5(body)));
        }
        return new Signed(query, headers);
    }

    public static Signed sign(List<Map.Entry<String, String>> pairs, String deviceId, String versionName, byte[] body) {
        long nowMs = System.currentTimeMillis();
        return signWith(pairs, nowMs, deviceId, versionName, body, Entropy.draw(nowMs));
    }
}

