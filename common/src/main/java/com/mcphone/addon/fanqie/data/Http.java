package com.mcphone.addon.fanqie.data;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/** 极简 HTTP 封装：只做 GET/POST + gzip 解压，不依赖任何 Minecraft 类。 */
public final class Http {

    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(15))
            .build();

    private Http() {}

    public record Response(int status, String url, byte[] body, Map<String, List<String>> headers) {

        public String text() {
            return new String(body, StandardCharsets.UTF_8);
        }

        public String header(String name) {
            for (Map.Entry<String, List<String>> e : headers.entrySet()) {
                if (e.getKey().equalsIgnoreCase(name) && !e.getValue().isEmpty()) {
                    return e.getValue().get(0);
                }
            }
            return "";
        }
    }

    public static Response get(String url, Map<String, String> headers, Duration timeout) throws IOException {
        return send(url, null, headers, timeout);
    }

    public static Response post(String url, byte[] body, Map<String, String> headers, Duration timeout) throws IOException {
        return send(url, body == null ? new byte[0] : body, headers, timeout);
    }

    private static Response send(String url, byte[] body, Map<String, String> headers, Duration timeout) throws IOException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url)).timeout(timeout);
        if (headers != null) {
            for (Map.Entry<String, String> e : headers.entrySet()) {
                if (e.getKey() == null || e.getValue() == null || e.getKey().isEmpty()) {
                    continue;
                }
                try {
                    builder.header(e.getKey(), e.getValue());
                } catch (IllegalArgumentException ignored) {
                    // 受限头（Host / Connection 等）不能手动设置，跳过
                }
            }
        }
        if (body == null) {
            builder.GET();
        } else {
            builder.method("POST", HttpRequest.BodyPublishers.ofByteArray(body));
        }

        HttpResponse<byte[]> response;
        try {
            response = CLIENT.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("请求被中断", e);
        }
        byte[] bytes = decode(response);
        return new Response(response.statusCode(), url, bytes, response.headers().map());
    }

    private static byte[] decode(HttpResponse<byte[]> response) throws IOException {
        byte[] raw = response.body();
        String encoding = response.headers().firstValue("content-encoding").orElse("");
        if (raw.length > 2 && encoding.toLowerCase(java.util.Locale.ROOT).contains("gzip")) {
            try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(raw))) {
                return in.readAllBytes();
            } catch (IOException e) {
                // 少数接口标了 gzip 却是明文，按原样返回
                return raw;
            }
        }
        return raw;
    }
}
