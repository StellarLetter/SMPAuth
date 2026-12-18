package me.stellarletter.smpauth.client;

import me.stellarletter.smpauth.SMPAuth;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 客户端密钥缓存：config/smpauth/client-keys.json。
 * 键为 "服务器地址|玩家UUID"，值为 Base64 密钥。
 * 仅接收服务端在认证成功后下发的密钥，不会自动向陌生服务器发送。
 */
final class ClientKeyStore {

    private static final Path FILE = FabricLoader.getInstance().getConfigDir()
            .resolve(SMPAuth.MOD_ID).resolve("client-keys.json");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    private static final class Data {
        int version = 1;
        Map<String, String> keys = new HashMap<>();
    }

    private static final Map<String, String> KEYS = new HashMap<>();
    private static boolean loaded;

    private ClientKeyStore() {
    }

    private static void ensureLoaded() {
        if (loaded) {
            return;
        }
        loaded = true;
        if (!Files.exists(FILE)) {
            return;
        }
        try (Reader reader = Files.newBufferedReader(FILE, StandardCharsets.UTF_8)) {
            Data data = GSON.fromJson(reader, Data.class);
            if (data != null && data.keys != null) {
                KEYS.putAll(data.keys);
            }
        } catch (Exception e) {
            SMPAuth.LOGGER.warn("读取客户端密钥缓存 {} 失败：{}", FILE, e.toString());
        }
    }

    static String get(String address, UUID uuid) {
        ensureLoaded();
        return KEYS.get(key(address, uuid));
    }

    static boolean put(String address, UUID uuid, String key) {
        ensureLoaded();
        KEYS.put(key(address, uuid), key);
        return save();
    }

    private static boolean save() {
        try {
            Files.createDirectories(FILE.getParent());
            Data data = new Data();
            data.keys = new HashMap<>(KEYS);
            Path tmp = FILE.resolveSibling(FILE.getFileName() + ".tmp");
            try (Writer writer = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                GSON.toJson(data, writer);
            }
            Files.move(tmp, FILE, StandardCopyOption.REPLACE_EXISTING);
            return true;
        } catch (IOException e) {
            SMPAuth.LOGGER.warn("写入客户端密钥缓存 {} 失败：{}", FILE, e.toString());
            return false;
        }
    }

    private static String key(String address, UUID uuid) {
        return address + "|" + uuid;
    }
}
