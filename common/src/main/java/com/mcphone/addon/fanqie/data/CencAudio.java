package com.mcphone.addon.fanqie.data;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 番茄听书音频的解密与重封装：MP4(CENC 加密的 Opus) → Ogg Opus。
 *
 * <p>文件本身是标准 CENC（{@code enca} + {@code schm=cenc} + {@code senc} 每样本 8 字节 IV），
 * 内容密钥由 {@link SpadeKey} 从播放信息里的 {@code spade_a} 派生，算法是 AES-128-CTR
 * （8 字节 IV 后补 8 个零字节作为计数器初值）。</p>
 *
 * <p>阅读器与 mcphone-audio 都只认 AAC 的 MP4，所以解出来之后必须换成 Ogg Opus 容器
 * （编码数据原样搬运，不重新编码）。</p>
 *
 * <p>CENC 参数判定与密钥用法参考了 <a href="https://github.com/duongden/fqapp1">fqapp1</a>
 * （GPL-3.0），本文件随本项目一并以 GPL-3.0 分发。</p>
 */
public final class CencAudio {

    private static final int[] CRC_TABLE = buildCrcTable();

    private CencAudio() {}

    public record Result(byte[] ogg, int channels, int packets, boolean encrypted) {
        public double durationSeconds() {
            return packets <= 0 ? 0 : 0; // 时长由解码方按包计算，这里不猜
        }
    }

    public static boolean looksLikeMp4(byte[] data) {
        return data != null && data.length > 12
                && data[4] == 'f' && data[5] == 't' && data[6] == 'y' && data[7] == 'p';
    }

    /**
     * @param mp4 下载到的音频文件
     * @param key 16 字节内容密钥；{@code null} 表示按未加密处理
     */
    public static Result toOggOpus(byte[] mp4, byte[] key) throws IOException {
        Box moov = find(children(mp4, 0, mp4.length), "moov");
        if (moov == null) {
            throw new IOException("MP4 里没有 moov");
        }
        for (Box trak : childrenOf(mp4, moov, "trak")) {
            Box mdia = find(childrenOf(mp4, trak), "mdia");
            if (mdia == null) {
                continue;
            }
            Box stbl = findPath(mp4, mdia, "minf", "stbl");
            if (stbl == null) {
                continue;
            }
            Box stsd = find(childrenOf(mp4, stbl), "stsd");
            if (stsd == null) {
                continue;
            }
            int entryAt = stsd.start() + 8;
            if (entryAt + 8 > stsd.end()) {
                continue;
            }
            int entrySize = (int) u32(mp4, entryAt);
            String entryType = new String(mp4, entryAt + 4, 4, StandardCharsets.ISO_8859_1);
            int childAt = entryAt + 8 + 28;   // AudioSampleEntry 固定 28 字节
            int childEnd = Math.min(entryAt + entrySize, stsd.end());
            List<Box> entryChildren = children(mp4, childAt, childEnd);

            boolean encrypted = "enca".equals(entryType);
            String originalFormat;
            if (encrypted) {
                Box sinf = find(entryChildren, "sinf");
                if (sinf == null) {
                    continue;
                }
                Box frma = find(childrenOf(mp4, sinf), "frma");
                originalFormat = frma == null ? "" : new String(mp4, frma.start(), 4, StandardCharsets.ISO_8859_1);
            } else {
                originalFormat = entryType;
            }
            if (!"Opus".equals(originalFormat)) {
                // 真人主播那份是 mp4a(AAC)，解码要另找库，这里直接放弃
                throw new IOException("这个音轨是 " + originalFormat + "，不是 Opus");
            }
            if (encrypted && (key == null || key.length != 16)) {
                throw new IOException("音频是加密的，但没拿到内容密钥");
            }

            List<int[]> packets = readPackets(mp4, stbl);
            if (packets.isEmpty()) {
                throw new IOException("MP4 里没有音频包");
            }
            List<byte[]> ivs = encrypted ? readIvs(mp4, stbl, packets.size()) : null;
            long timescale = readTimescale(mp4, mdia);
            List<Long> durations = readSampleDurations(mp4, stbl, packets.size(), timescale);

            // 解出第一个包，用 Opus TOC 的立体声位判断声道数
            byte[] first = decryptSample(mp4, packets.get(0), ivs, key, encrypted);
            int channels = first.length > 0 && (first[0] & 0x04) != 0 ? 2 : 1;

            ByteArrayOutputStream out = new ByteArrayOutputStream(mp4.length + 4096);
            int serial = 0x464E5141;   // "FNQA"
            int sequence = 0;

            ByteArrayOutputStream head = new ByteArrayOutputStream();
            head.writeBytes("OpusHead".getBytes(StandardCharsets.US_ASCII));
            head.write(1);
            head.write(channels);
            writeLe16(head, 0);              // pre-skip：容器里没带，留 0
            writeLe32(head, 48000);
            writeLe16(head, 0);
            head.write(0);
            writePage(out, 0x02, 0, serial, sequence++, new byte[][]{head.toByteArray()});

            ByteArrayOutputStream tags = new ByteArrayOutputStream();
            tags.writeBytes("OpusTags".getBytes(StandardCharsets.US_ASCII));
            byte[] vendor = "mcphone-reader-fanqie".getBytes(StandardCharsets.UTF_8);
            writeLe32(tags, vendor.length);
            tags.writeBytes(vendor);
            writeLe32(tags, 0);
            writePage(out, 0x00, 0, serial, sequence++, new byte[][]{tags.toByteArray()});

            long granule = 0;
            for (int i = 0; i < packets.size(); i++) {
                byte[] data = i == 0 ? first : decryptSample(mp4, packets.get(i), ivs, key, encrypted);
                if (data.length == 0) {
                    continue;
                }
                granule += i < durations.size() ? durations.get(i) : 960;
                boolean last = i == packets.size() - 1;
                writePage(out, last ? 0x04 : 0x00, granule, serial, sequence++, new byte[][]{data});
            }
            return new Result(out.toByteArray(), channels, packets.size(), encrypted);
        }
        throw new IOException("这个文件里没有音频轨");
    }

    // ------------------------------------------------------------------ 解密

    private static byte[] decryptSample(byte[] mp4, int[] packet, List<byte[]> ivs,
                                        byte[] key, boolean encrypted) throws IOException {
        int offset = packet[0];
        int size = packet[1];
        if (offset <= 0 || size <= 0 || offset + size > mp4.length) {
            return new byte[0];
        }
        if (!encrypted) {
            return java.util.Arrays.copyOfRange(mp4, offset, offset + size);
        }
        byte[] iv = ivs.get(packet[2]);
        byte[] counter = new byte[16];
        System.arraycopy(iv, 0, counter, 0, Math.min(8, iv.length));
        try {
            Cipher cipher = Cipher.getInstance("AES/CTR/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(counter));
            return cipher.doFinal(mp4, offset, size);
        } catch (Exception e) {
            throw new IOException("音频解密失败", e);
        }
    }

    /** senc 里的每样本 IV。 */
    private static List<byte[]> readIvs(byte[] d, Box stbl, int packetCount) throws IOException {
        Box senc = find(childrenOf(d, stbl), "senc");
        if (senc == null) {
            throw new IOException("加密音轨缺少 senc（每样本 IV）");
        }
        int flags = ((d[senc.start() + 1] & 0xFF) << 16) | ((d[senc.start() + 2] & 0xFF) << 8)
                | (d[senc.start() + 3] & 0xFF);
        int count = (int) u32(d, senc.start() + 4);
        List<byte[]> ivs = new ArrayList<>(Math.max(0, count));
        int at = senc.start() + 8;
        for (int i = 0; i < count && at + 8 <= senc.end(); i++) {
            ivs.add(java.util.Arrays.copyOfRange(d, at, at + 8));
            at += 8;
            if ((flags & 2) != 0) {
                int subs = ((d[at] & 0xFF) << 8) | (d[at + 1] & 0xFF);
                at += 2 + subs * 6;
            }
        }
        if (ivs.size() < packetCount) {
            throw new IOException("senc 里的 IV 数量不足");
        }
        return ivs;
    }

    // ------------------------------------------------------------------ 采样表

    private static List<int[]> readPackets(byte[] d, Box stbl) throws IOException {
        List<Box> tables = childrenOf(d, stbl);
        Box stsz = find(tables, "stsz");
        Box stsc = find(tables, "stsc");
        Box stco = find(tables, "stco");
        Box co64 = find(tables, "co64");
        if (stsz == null || stsc == null || (stco == null && co64 == null)) {
            throw new IOException("MP4 采样表缺失");
        }
        int[] sizes = readSampleSizes(d, stsz);
        int[] chunkOffsets = readChunkOffsets(d, stco != null ? stco : co64, co64 != null);
        int[][] stscEntries = readStsc(d, stsc);

        List<int[]> packets = new ArrayList<>(sizes.length);
        int sample = 0;
        for (int chunk = 1; chunk <= chunkOffsets.length && sample < sizes.length; chunk++) {
            int perChunk = samplesPerChunk(stscEntries, chunk);
            int offset = chunkOffsets[chunk - 1];
            for (int i = 0; i < perChunk && sample < sizes.length; i++) {
                if (sizes[sample] > 0) {
                    packets.add(new int[]{offset, sizes[sample], packets.size()});
                }
                offset += sizes[sample];
                sample++;
            }
        }
        return packets;
    }

    private static long readTimescale(byte[] d, Box mdia) {
        Box mdhd = find(childrenOf(d, mdia), "mdhd");
        if (mdhd == null) {
            return 48000;
        }
        int version = d[mdhd.start()] & 0xFF;
        int at = mdhd.start() + (version == 1 ? 20 : 12);
        if (at + 4 > mdhd.end()) {
            return 48000;
        }
        long v = u32(d, at);
        return v > 0 ? v : 48000;
    }

    private static List<Long> readSampleDurations(byte[] d, Box stbl, int packetCount, long timescale) {
        List<Long> durations = new ArrayList<>(packetCount);
        Box stts = find(childrenOf(d, stbl), "stts");
        if (stts == null) {
            return durations;
        }
        int count = (int) u32(d, stts.start() + 4);
        int p = stts.start() + 8;
        for (int i = 0; i < count && p + 8 <= stts.end(); i++, p += 8) {
            long sampleCount = u32(d, p);
            long delta = u32(d, p + 4);
            long scaled = timescale == 48000 ? delta : Math.round(delta * 48000.0 / timescale);
            for (long s = 0; s < sampleCount && durations.size() < packetCount; s++) {
                durations.add(scaled);
            }
        }
        return durations;
    }

    private static int[] readSampleSizes(byte[] d, Box stsz) {
        int uniform = (int) u32(d, stsz.start() + 4);
        int count = (int) u32(d, stsz.start() + 8);
        int[] sizes = new int[Math.max(0, count)];
        if (uniform != 0) {
            java.util.Arrays.fill(sizes, uniform);
            return sizes;
        }
        int p = stsz.start() + 12;
        for (int i = 0; i < count && p + 4 <= stsz.end(); i++, p += 4) {
            sizes[i] = (int) u32(d, p);
        }
        return sizes;
    }

    private static int[] readChunkOffsets(byte[] d, Box box, boolean wide) {
        int count = (int) u32(d, box.start() + 4);
        int[] out = new int[Math.max(0, count)];
        int p = box.start() + 8;
        for (int i = 0; i < count && p + (wide ? 8 : 4) <= box.end(); i++) {
            if (wide) {
                out[i] = (int) Math.min(Integer.MAX_VALUE, u64(d, p));
                p += 8;
            } else {
                out[i] = (int) u32(d, p);
                p += 4;
            }
        }
        return out;
    }

    private static int[][] readStsc(byte[] d, Box stsc) {
        int count = (int) u32(d, stsc.start() + 4);
        int[][] out = new int[Math.max(0, count)][];
        int p = stsc.start() + 8;
        for (int i = 0; i < count && p + 12 <= stsc.end(); i++, p += 12) {
            out[i] = new int[]{(int) u32(d, p), (int) u32(d, p + 4), (int) u32(d, p + 8)};
        }
        return out;
    }

    private static int samplesPerChunk(int[][] stsc, int chunk) {
        int result = 0;
        for (int[] entry : stsc) {
            if (entry[0] <= chunk) {
                result = entry[1];
            } else {
                break;
            }
        }
        return Math.max(1, result);
    }

    // ------------------------------------------------------------------ Ogg 页

    private static void writePage(ByteArrayOutputStream out, int headerType, long granule,
                                  int serial, int sequence, byte[][] packets) {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        ByteArrayOutputStream lacing = new ByteArrayOutputStream();
        for (byte[] packet : packets) {
            int remaining = packet.length;
            int at = 0;
            while (remaining >= 255) {
                lacing.write(255);
                body.write(packet, at, 255);
                at += 255;
                remaining -= 255;
            }
            lacing.write(remaining);
            body.write(packet, at, remaining);
        }
        byte[] lacingBytes = lacing.toByteArray();
        byte[] bodyBytes = body.toByteArray();

        ByteArrayOutputStream page = new ByteArrayOutputStream(27 + lacingBytes.length + bodyBytes.length);
        page.writeBytes("OggS".getBytes(StandardCharsets.US_ASCII));
        page.write(0);
        page.write(headerType);
        writeLe64(page, granule);
        writeLe32(page, serial);
        writeLe32(page, sequence);
        writeLe32(page, 0);
        page.write(lacingBytes.length);
        page.writeBytes(lacingBytes);
        page.writeBytes(bodyBytes);

        byte[] bytes = page.toByteArray();
        int crc = crc32(bytes);
        bytes[22] = (byte) (crc & 0xFF);
        bytes[23] = (byte) ((crc >> 8) & 0xFF);
        bytes[24] = (byte) ((crc >> 16) & 0xFF);
        bytes[25] = (byte) ((crc >> 24) & 0xFF);
        out.writeBytes(bytes);
    }

    // ------------------------------------------------------------------ box / 工具

    private record Box(String type, int start, int end) {}

    private static List<Box> childrenOf(byte[] d, Box parent, String type) {
        List<Box> out = new ArrayList<>();
        for (Box b : children(d, parent.start(), parent.end())) {
            if (b.type().equals(type)) {
                out.add(b);
            }
        }
        return out;
    }

    private static List<Box> childrenOf(byte[] d, Box parent) {
        return children(d, parent.start(), parent.end());
    }

    private static List<Box> children(byte[] d, int start, int end) {
        List<Box> out = new ArrayList<>();
        int pos = start;
        while (pos + 8 <= end) {
            long size = u32(d, pos);
            String type = new String(d, pos + 4, 4, StandardCharsets.ISO_8859_1);
            int header = 8;
            if (size == 1) {
                if (pos + 16 > end) {
                    break;
                }
                size = u64(d, pos + 8);
                header = 16;
            } else if (size == 0) {
                size = end - pos;
            }
            if (size < header || pos + size > end) {
                break;
            }
            out.add(new Box(type, pos + header, (int) (pos + size)));
            pos += (int) size;
        }
        return out;
    }

    private static Box find(List<Box> boxes, String type) {
        for (Box b : boxes) {
            if (b.type().equals(type)) {
                return b;
            }
        }
        return null;
    }

    private static Box findPath(byte[] d, Box start, String... path) {
        Box current = start;
        for (String type : path) {
            current = find(childrenOf(d, current), type);
            if (current == null) {
                return null;
            }
        }
        return current;
    }

    private static long u32(byte[] d, int at) {
        return ((long) (d[at] & 0xFF) << 24) | ((d[at + 1] & 0xFF) << 16)
                | ((d[at + 2] & 0xFF) << 8) | (d[at + 3] & 0xFF);
    }

    private static long u64(byte[] d, int at) {
        return (u32(d, at) << 32) | u32(d, at + 4);
    }

    private static void writeLe16(ByteArrayOutputStream out, int v) {
        out.write(v & 0xFF);
        out.write((v >> 8) & 0xFF);
    }

    private static void writeLe32(ByteArrayOutputStream out, int v) {
        out.write(v & 0xFF);
        out.write((v >> 8) & 0xFF);
        out.write((v >> 16) & 0xFF);
        out.write((v >> 24) & 0xFF);
    }

    private static void writeLe64(ByteArrayOutputStream out, long v) {
        for (int i = 0; i < 8; i++) {
            out.write((int) ((v >> (8 * i)) & 0xFF));
        }
    }

    private static int[] buildCrcTable() {
        int[] table = new int[256];
        for (int i = 0; i < 256; i++) {
            int r = i << 24;
            for (int j = 0; j < 8; j++) {
                r = (r & 0x80000000) != 0 ? (r << 1) ^ 0x04c11db7 : r << 1;
            }
            table[i] = r;
        }
        return table;
    }

    private static int crc32(byte[] data) {
        int crc = 0;
        for (byte b : data) {
            crc = (crc << 8) ^ CRC_TABLE[((crc >>> 24) ^ (b & 0xFF)) & 0xFF];
        }
        return crc;
    }
}
