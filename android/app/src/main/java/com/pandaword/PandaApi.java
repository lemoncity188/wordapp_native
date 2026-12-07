package com.pandaword;

import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

final class PandaApi {
    static final String DEFAULT_URL = "http://47.97.107.100:8088/api/";
    private static final String KEY_ALIAS = "pandaword_token";
    private final SharedPreferences prefs;
    final String baseUrl;
    String token = "";

    PandaApi(SharedPreferences prefs) {
        this.prefs = prefs;
        baseUrl = prefs.getString("server", DEFAULT_URL);
    }

    void init() throws Exception {
        String encrypted = prefs.getString("encryptedToken", "");
        if (encrypted.isEmpty()) {
            String legacy = prefs.getString("token", "");
            if (!legacy.isEmpty()) saveToken(legacy);
            return;
        }
        try {
            byte[] bytes = Base64.decode(encrypted, Base64.NO_WRAP);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, bytes, 0, 12));
            token = new String(cipher.doFinal(bytes, 12, bytes.length - 12), StandardCharsets.UTF_8);
        } catch (Exception e) {
            saveToken("");
            throw new Exception("登录已过期，请重新登录", e);
        }
    }

    private SecretKey key() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        SecretKey existing = (SecretKey) store.getKey(KEY_ALIAS, null);
        if (existing != null) return existing;
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return generator.generateKey();
    }

    void saveToken(String value) throws Exception {
        SharedPreferences.Editor edit = prefs.edit().remove("token").remove("identity");
        if (value.isEmpty()) {
            edit.remove("encryptedToken");
        } else {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key());
            byte[] iv = cipher.getIV();
            byte[] payload = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
            byte[] bytes = Arrays.copyOf(iv, iv.length + payload.length);
            System.arraycopy(payload, 0, bytes, iv.length, payload.length);
            edit.putString("encryptedToken", Base64.encodeToString(bytes, Base64.NO_WRAP));
        }
        if (!edit.commit()) throw new Exception("无法保存登录状态");
        token = value;
    }

    Object post(String endpoint) throws Exception {
        return post(endpoint, new JSONObject());
    }

    Object post(String endpoint, Object body) throws Exception {
        if (!baseUrl.matches("https?://.+")) throw new Exception("接口地址无效");
        HttpURLConnection connection = (HttpURLConnection) new URL(
            baseUrl.replaceAll("/+$", "") + "/" + endpoint).openConnection();
        try {
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(20000);
            connection.setReadTimeout(20000);
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setRequestProperty("token", token);
            byte[] request = body.toString().getBytes(StandardCharsets.UTF_8);
            connection.setFixedLengthStreamingMode(request.length);
            try (OutputStream stream = connection.getOutputStream()) {
                stream.write(request);
            }
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) throw new Exception("服务器请求失败：" + status);
            JSONObject response;
            try (InputStream stream = connection.getInputStream()) {
                response = new JSONObject(readText(stream));
            }
            if (response.optInt("errorCode") == 1000 && response.optInt("subCode") == 1) {
                saveToken("");
                throw new Exception("登录已过期，请重新登录");
            }
            if (response.optInt("code", -1) != 200 && response.optInt("status", -1) != 0) {
                String message = string(response, "subMessage");
                if (message.isEmpty()) message = string(response, "errorMessage");
                throw new Exception(message.isEmpty() ? "请求失败" : message);
            }
            return response.isNull("data") ? null : response.opt("data");
        } finally {
            connection.disconnect();
        }
    }

    static String encrypt(String value) throws Exception {
        byte[] key = "gww417038_x8888x".getBytes(StandardCharsets.UTF_8);
        byte[] input = value.getBytes(StandardCharsets.UTF_8);
        Cipher cipher = Cipher.getInstance("AES/CBC/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(key));
        return Base64.encodeToString(cipher.doFinal(Arrays.copyOf(input, (input.length + 15) / 16 * 16)),
            Base64.NO_WRAP);
    }

    static JSONObject json(Object... entries) throws org.json.JSONException {
        JSONObject result = new JSONObject();
        for (int i = 0; i < entries.length; i += 2) result.put((String) entries[i], entries[i + 1]);
        return result;
    }

    static String string(JSONObject object, String key) {
        return object == null || object.isNull(key) ? "" : object.optString(key);
    }

    static String readText(InputStream stream) throws java.io.IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        for (int n; (n = stream.read(buffer)) != -1;) out.write(buffer, 0, n);
        return out.toString("UTF-8");
    }
}
