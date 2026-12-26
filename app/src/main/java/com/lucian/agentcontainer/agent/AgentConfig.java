package com.lucian.agentcontainer.agent;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.security.KeyStore;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;

/**
 * Agent 配置存储：接口地址/模型名明文存私有 SharedPreferences；
 * Key 用 AndroidKeyStore 的 AES-GCM 密钥加密后存储（等效 EncryptedSharedPreferences 的做法，
 * 不引入新依赖）；KeyStore 不可用时退回私有存储并如实标注。Key 只存本机、掩码显示、绝不写日志。
 */
public final class AgentConfig {
    private static final String PREF = "agent_config";
    private static final String KEY_ALIAS = "agentcontainer_agent_key";
    private final SharedPreferences sp;
    public boolean keyEncrypted;

    public AgentConfig(Context ctx) {
        sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        keyEncrypted = sp.getBoolean("key_encrypted", false);
    }

    // v0.4.2 预设：未配置时默认百炼兼容地址 + deepseek-v4.1-flash，Key 留空由用户填
    public String baseUrl() { return sp.getString("base_url", "https://token-plan.maas.qianwenaiapi.com/compatible-mode/v1"); }
    public String model() { return sp.getString("model", "deepseek-v4.1-flash"); }

    public String apiKey() {
        String stored = sp.getString("api_key", "");
        if (stored.isEmpty()) return "";
        if (sp.getBoolean("key_encrypted", false)) {
            try { return CryptoBox.decrypt(keyStoreKey(), stored); }
            catch (Exception e) { return ""; }
        }
        return stored;
    }

    public void save(String baseUrl, String apiKey, String model) {
        SharedPreferences.Editor ed = sp.edit();
        ed.putString("base_url", baseUrl.trim());
        ed.putString("model", model.trim());
        if (apiKey != null && !apiKey.trim().isEmpty()) {
            String k = apiKey.trim();
            try {
                ed.putString("api_key", CryptoBox.encrypt(keyStoreKey(), k));
                ed.putBoolean("key_encrypted", true);
                keyEncrypted = true;
            } catch (Exception e) {
                // KeyStore 不可用：私有存储兜底（MODE_PRIVATE，仅本应用可读），界面标注未加密
                ed.putString("api_key", k);
                ed.putBoolean("key_encrypted", false);
                keyEncrypted = false;
            }
        }
        ed.apply();
    }

    public String maskedKey() { return CryptoBox.mask(apiKey()); }

    private SecretKey keyStoreKey() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias(KEY_ALIAS)) {
            return ((KeyStore.SecretKeyEntry) ks.getEntry(KEY_ALIAS, null)).getSecretKey();
        }
        KeyGenerator gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        gen.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build());
        return gen.generateKey();
    }
}
