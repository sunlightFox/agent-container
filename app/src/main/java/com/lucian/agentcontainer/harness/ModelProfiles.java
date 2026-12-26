package com.lucian.agentcontainer.harness;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import com.lucian.agentcontainer.agent.AgentConfig;
import com.lucian.agentcontainer.agent.CryptoBox;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;

/**
 * 多模型配置：多套接口/Key/模型，会话级切换。
 * Key 用 AndroidKeyStore AES-GCM 加密存 SQLite，掩码显示、绝不写日志。
 * 首次启动迁移 v0.3 AgentConfig 为默认 profile。
 */
public final class ModelProfiles {
    private static final String KEY_ALIAS = "agentcontainer_agent_key";
    private final Context ctx;
    private final Store store;

    public static final class Profile {
        public long id; public String name = "", baseUrl = "", model = "";
        public String keyEnc = ""; public boolean keyEncrypted;
    }

    public ModelProfiles(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        this.store = Store.get(ctx);
        migrateV03();
        applyPresets();
    }

    private void migrateV03() {
        if (!profiles().isEmpty()) return;
        AgentConfig old = new AgentConfig(ctx);
        Profile p = new Profile();
        p.name = "默认模型";
        p.baseUrl = old.baseUrl();
        p.model = old.model();
        save(p, old.apiKey());
    }

    /** v0.4.2 预设：未配置填默认、v0.4.1 旧预设无 Key 换新地址，已填地址/模型/Key 全部保留。 */
    private void applyPresets() {
        for (Profile p : profiles()) {
            boolean hasKey = p.keyEnc != null && !p.keyEnc.isEmpty();
            String[] filled = ModelDefaults.apply(p.baseUrl, p.model, hasKey);
            if (!filled[0].equals(p.baseUrl == null ? "" : p.baseUrl.trim())
                    || !filled[1].equals(p.model == null ? "" : p.model.trim())) {
                p.baseUrl = filled[0];
                p.model = filled[1];
                save(p, null); // plainKeyOrNull=null 不动已存 Key
            }
        }
    }

    public List<Profile> profiles() {
        List<Profile> out = new ArrayList<>();
        try (Cursor c = store.getReadableDatabase().query("model_profiles", null, null, null, null, null, "id ASC")) {
            while (c.moveToNext()) {
                Profile p = new Profile();
                p.id = c.getLong(0); p.name = c.getString(1); p.baseUrl = c.getString(2);
                p.model = c.getString(3); p.keyEnc = c.getString(4); p.keyEncrypted = c.getInt(5) != 0;
                out.add(p);
            }
        }
        return out;
    }

    public Profile profile(long id) {
        List<Profile> all = profiles();
        for (Profile p : all) if (p.id == id) return p;
        return all.isEmpty() ? null : all.get(0);
    }

    public long save(Profile p, String plainKeyOrNull) {
        ContentValues cv = new ContentValues();
        cv.put("name", p.name); cv.put("base_url", p.baseUrl.trim()); cv.put("model", p.model.trim());
        if (plainKeyOrNull != null && !plainKeyOrNull.trim().isEmpty()) {
            String k = plainKeyOrNull.trim();
            try {
                cv.put("key_enc", CryptoBox.encrypt(keyStoreKey(), k));
                cv.put("key_encrypted", 1);
            } catch (Exception e) {
                cv.put("key_enc", k); cv.put("key_encrypted", 0);
            }
        }
        if (p.id > 0) {
            store.getWritableDatabase().update("model_profiles", cv, "id=?", new String[]{String.valueOf(p.id)});
            return p.id;
        }
        return store.getWritableDatabase().insert("model_profiles", null, cv);
    }

    public void delete(long id) {
        if (profiles().size() <= 1) return;
        store.getWritableDatabase().delete("model_profiles", "id=?", new String[]{String.valueOf(id)});
    }

    public String apiKey(Profile p) {
        if (p == null || p.keyEnc == null || p.keyEnc.isEmpty()) return "";
        if (p.keyEncrypted) {
            try { return CryptoBox.decrypt(keyStoreKey(), p.keyEnc); } catch (Exception e) { return ""; }
        }
        return p.keyEnc;
    }
    public String maskedKey(Profile p) { return CryptoBox.mask(apiKey(p)); }

    /** 搜索服务配置（endpoint + key），key 同样加密存 kv。 */
    public String searchEndpoint() { return store.kv("search_endpoint", ""); }
    public void saveSearch(String endpoint, String plainKeyOrNull) {
        store.kvPut("search_endpoint", endpoint == null ? "" : endpoint.trim());
        if (plainKeyOrNull != null && !plainKeyOrNull.trim().isEmpty()) {
            try { store.kvPut("search_key", CryptoBox.encrypt(keyStoreKey(), plainKeyOrNull.trim())); store.kvPut("search_key_enc", "1"); }
            catch (Exception e) { store.kvPut("search_key", plainKeyOrNull.trim()); store.kvPut("search_key_enc", "0"); }
        }
    }
    public String searchKey() {
        String s = store.kv("search_key", "");
        if (s.isEmpty()) return "";
        if ("1".equals(store.kv("search_key_enc", "0"))) {
            try { return CryptoBox.decrypt(keyStoreKey(), s); } catch (Exception e) { return ""; }
        }
        return s;
    }
    /** MCP 服务器 URL（Streamable HTTP JSON-RPC），无 key 或 Bearer key。 */
    public String mcpUrl() { return store.kv("mcp_url", ""); }
    public void saveMcp(String url, String plainKeyOrNull) {
        store.kvPut("mcp_url", url == null ? "" : url.trim());
        if (plainKeyOrNull != null && !plainKeyOrNull.trim().isEmpty()) {
            try { store.kvPut("mcp_key", CryptoBox.encrypt(keyStoreKey(), plainKeyOrNull.trim())); store.kvPut("mcp_key_enc", "1"); }
            catch (Exception e) { store.kvPut("mcp_key", plainKeyOrNull.trim()); store.kvPut("mcp_key_enc", "0"); }
        }
    }
    public String mcpKey() {
        String s = store.kv("mcp_key", "");
        if (s.isEmpty()) return "";
        if ("1".equals(store.kv("mcp_key_enc", "0"))) {
            try { return CryptoBox.decrypt(keyStoreKey(), s); } catch (Exception e) { return ""; }
        }
        return s;
    }

    private SecretKey keyStoreKey() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias(KEY_ALIAS)) return ((KeyStore.SecretKeyEntry) ks.getEntry(KEY_ALIAS, null)).getSecretKey();
        KeyGenerator gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        gen.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build());
        return gen.generateKey();
    }
}
