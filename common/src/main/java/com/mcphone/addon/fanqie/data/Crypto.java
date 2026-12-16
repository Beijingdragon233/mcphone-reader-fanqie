package com.mcphone.addon.fanqie.data;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.zip.GZIPOutputStream;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** 设备注册用到的密码学小件：SHA-512 / AES-128-CBC(PKCS7) / gzip / TTEncrypt。 */
public final class Crypto {

    /** 注册密钥接口用的固定密钥（App 内置）。 */
    public static final byte[] SHARED_KEY = {
            (byte) 172, 37, (byte) 198, 125, (byte) 221, (byte) 143, 56, (byte) 193,
            (byte) 179, 122, 35, 72, (byte) 130, (byte) 142, 34, 46,
    };

    private static final String FIXED_STRING_B64 =
            "TdTC5rgxYgkOUrPHpnM7pByyRiuCmrWKGWs521cXdST0m69/COjWjSanLjfBqVovHwWlGJKu8pSXMrYqOKrdWA==";

    private Crypto() {}

    public static byte[] sha512(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-512").digest(data);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("运行环境缺少 SHA-512", e);
        }
    }

    /** AES-128-CBC + PKCS7 填充（长度恰为 16 的倍数时补满一块）。 */
    public static byte[] aesCbcEncrypt(byte[] key, byte[] iv, byte[] data) throws IOException {
        int pad = 16 - data.length % 16;
        byte[] buf = new byte[data.length + pad];
        System.arraycopy(data, 0, buf, 0, data.length);
        for (int i = data.length; i < buf.length; i++) {
            buf[i] = (byte) pad;
        }
        try {
            Cipher cipher = Cipher.getInstance("AES/CBC/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
            return cipher.doFinal(buf);
        } catch (Exception e) {
            throw new IOException("AES 加密失败", e);
        }
    }

    /** AES-128-CBC 解密，按末字节去填充（与参考实现的宽松行为一致）。 */
    public static byte[] aesCbcDecrypt(byte[] key, byte[] iv, byte[] data) throws IOException {
        try {
            Cipher cipher = Cipher.getInstance("AES/CBC/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
            byte[] out = cipher.doFinal(data);
            if (out.length > 0) {
                int pad = out[out.length - 1] & 0xFF;
                int keep = Math.max(0, out.length - pad);
                byte[] trimmed = new byte[keep];
                System.arraycopy(out, 0, trimmed, 0, keep);
                return trimmed;
            }
            return out;
        } catch (Exception e) {
            throw new IOException("AES 解密失败", e);
        }
    }

    public static byte[] gzip(byte[] data) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(out)) {
            gz.write(data);
        }
        return out.toByteArray();
    }

    public static byte[] gunzip(byte[] data) throws IOException {
        try (java.util.zip.GZIPInputStream in =
                     new java.util.zip.GZIPInputStream(new java.io.ByteArrayInputStream(data))) {
            return in.readAllBytes();
        }
    }

    /**
     * 设备注册请求体加密（TTEncrypt）：SHA-512 派生 key/iv，正文先 gzip 再 AES-CBC，
     * 结果前面拼 6 字节魔数与 32 字节随机数。
     */
    public static byte[] ttEncrypt(byte[] data) throws IOException {
        byte[] random = new byte[32];
        ThreadLocalRandom rnd = ThreadLocalRandom.current();
        for (int i = 0; i < random.length; i++) {
            random[i] = (byte) rnd.nextInt(256);
        }
        byte[] seed = Hashes.concat(sha512(random), Hashes.base64Decode(FIXED_STRING_B64));
        byte[] hash = sha512(seed);
        byte[] key = java.util.Arrays.copyOfRange(hash, 0, 16);
        byte[] iv = java.util.Arrays.copyOfRange(hash, 16, 32);

        byte[] compressed = gzip(data);
        byte[] plain = Hashes.concat(sha512(compressed), compressed);
        byte[] encrypted = aesCbcEncrypt(key, iv, plain);

        byte[] out = new byte[6 + random.length + encrypted.length];
        out[0] = 116;
        out[1] = 99;
        out[2] = 5;
        out[3] = 16;
        out[4] = 0;
        out[5] = 0;
        System.arraycopy(random, 0, out, 6, random.length);
        System.arraycopy(encrypted, 0, out, 6 + random.length, encrypted.length);
        return out;
    }
}
