package dev.skydroid;

import android.content.*;
import android.security.keystore.*;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Base64;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import org.json.JSONObject;

/** A single authenticated record prevents mixing accounts during token rotation. */
final class AccountStorage {
    private static final String KEY = "skydroid.chatgpt.v1";
    private final SharedPreferences prefs;

    AccountStorage(Context app) {
        prefs = app.getSharedPreferences("chatgpt", Context.MODE_PRIVATE);
    }

    private SecretKey key() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias(KEY)) return (SecretKey) store.getKey(KEY, null);
        KeyGenerator generator = KeyGenerator.getInstance("AES", "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(KEY,
            KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return generator.generateKey();
    }

    JSONObject load() throws Exception {
        String raw = prefs.getString("profiles", null);
        if (raw == null) return new JSONObject();
        String[] parts = raw.split(":");
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128,
            Base64.getDecoder().decode(parts[0])));
        byte[] data = c.doFinal(Base64.getDecoder().decode(parts[1]));
        return new JSONObject(new String(data, StandardCharsets.UTF_8));
    }

    void save(JSONObject record) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, key());
        byte[] data = c.doFinal(record.toString().getBytes(StandardCharsets.UTF_8));
        String raw = Base64.getEncoder().encodeToString(c.getIV()) + ":" +
            Base64.getEncoder().encodeToString(data);
        if (!prefs.edit().putString("profiles", raw).commit())
            throw new OpenAiHttp.Failure("Could not save the connection.");
    }
}
