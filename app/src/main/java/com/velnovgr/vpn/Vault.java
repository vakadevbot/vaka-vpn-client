package com.velnovgr.vpn;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

final class Vault {
    private static final String ALIAS = "vpn-panel.device.v1";
    private final SharedPreferences preferences;

    Vault(Context context) {
        preferences = context.getSharedPreferences("device", Context.MODE_PRIVATE);
    }

    private static SecretKey key() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (!store.containsAlias(ALIAS)) {
            KeyGenerator gen =
                    KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            gen.init(
                    new KeyGenParameterSpec.Builder(
                                    ALIAS,
                                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                            .build());
            return gen.generateKey();
        }
        return (SecretKey) store.getKey(ALIAS, null);
    }

    synchronized JSONObject read() throws Exception {
        return read("state");
    }

    private JSONObject read(String entry) throws Exception {
        String encoded = preferences.getString(entry, null);
        if (encoded == null) return new JSONObject();
        byte[] bytes = Base64.decode(encoded, Base64.NO_WRAP);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(
                Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, Arrays.copyOf(bytes, 12)));
        return new JSONObject(
                new String(cipher.doFinal(bytes, 12, bytes.length - 12), StandardCharsets.UTF_8));
    }

    synchronized void save(JSONObject data) throws Exception {
        save("state", data);
    }

    private void save(String entry, JSONObject data) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key());
        byte[] encrypted = cipher.doFinal(data.toString().getBytes(StandardCharsets.UTF_8));
        byte[] bytes = Arrays.copyOf(cipher.getIV(), 12 + encrypted.length);
        System.arraycopy(encrypted, 0, bytes, 12, encrypted.length);
        if (!preferences
                .edit()
                .putString(entry, Base64.encodeToString(bytes, Base64.NO_WRAP))
                .commit()) throw new java.io.IOException("Не удалось сохранить доступ устройства");
    }

    synchronized JSONObject screens(JSONObject data) {
        try {
            JSONObject saved = read("screens");
            if (data.has("challenge") && data.getString("challenge").equals(saved.optString("challenge"))
                    && origin().equals(saved.optString("origin")) && origin().equals(data.optString("origin")))
                return saved;
        } catch (Exception ignored) {
            preferences.edit().remove("screens").apply();
        }
        return new JSONObject();
    }

    synchronized void remember(JSONObject data, JSONObject view, JSONObject checks) {
        try {
            JSONObject current = read();
            if (!data.getString("challenge").equals(current.optString("challenge"))
                    || !origin().equals(data.optString("origin")) || !origin().equals(current.optString("origin"))) return;
            if (view == null && checks == null) {
                preferences.edit().remove("screens").apply();
                return;
            }
            JSONObject saved = screens(current);
            if (view != null) {
                if (!view.has("device") || view.optJSONArray("connections") == null) {
                    preferences.edit().remove("screens").apply();
                    return;
                }
                saved.put("view", view).put("updated", System.currentTimeMillis());
            }
            if (checks != null) saved.put("checks", checks);
            save("screens", saved.put("challenge", data.getString("challenge")).put("origin", origin()));
        } catch (Exception ignored) {
            // A cache write must never invalidate a successful network operation.
        }
    }

    String recommended() {
        return preferences.getLong("channelRevision", 0) > BuildConfig.PANEL_REVISION
                ? preferences.getString("channelOrigin", BuildConfig.PANEL_ORIGIN)
                : BuildConfig.PANEL_ORIGIN;
    }

    String origin() {
        return preferences.getString("server", recommended());
    }

    void updateChannel(String origin, long revision) {
        if (revision
                > Math.max(BuildConfig.PANEL_REVISION, preferences.getLong("channelRevision", 0)))
            preferences
                    .edit()
                    .putString("channelOrigin", origin)
                    .putLong("channelRevision", revision)
                    .commit();
    }

    void setOrigin(String value) {
        preferences.edit().putString("server", value.equals(recommended()) ? null : value).commit();
    }

    synchronized void clear() {
        preferences.edit().remove("state").remove("screens").commit();
    }
}
