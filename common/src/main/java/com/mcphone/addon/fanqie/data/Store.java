package com.mcphone.addon.fanqie.data;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/** 本模组的本地存储：设备注册信息放在游戏目录的 config/mcphone-fanqie 下。 */
public final class Store {

    private static Path root;

    private Store() {}

    public static synchronized Path dir() {
        if (root == null) {
            Path candidate = Paths.get(System.getProperty("user.dir", "."), "config", "mcphone-fanqie");
            try {
                Files.createDirectories(candidate);
                root = candidate;
            } catch (IOException e) {
                Path fallback = Paths.get(System.getProperty("java.io.tmpdir", "."), "mcphone-fanqie");
                try {
                    Files.createDirectories(fallback);
                } catch (IOException ignored) {
                    // 连临时目录都写不了，就只能每次重新注册设备了
                }
                root = fallback;
            }
        }
        return root;
    }

    public static Path file(String name) {
        return dir().resolve(name);
    }

    public static String read(String name) {
        try {
            Path path = file(name);
            return Files.exists(path) ? Files.readString(path, StandardCharsets.UTF_8) : "";
        } catch (IOException e) {
            return "";
        }
    }

    public static void write(String name, String text) {
        try {
            Files.writeString(file(name), text, StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            // 写不进去只影响下次要重新注册，不影响本次阅读
        }
    }
}
