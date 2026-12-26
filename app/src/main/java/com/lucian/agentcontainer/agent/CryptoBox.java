package com.lucian.agentcontainer.agent;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** AES-GCM 加解密（纯 Java，JVM 可测）。Android 侧密钥来自 AndroidKeyStore，见 AgentConfig。 */
public final class CryptoBox {
    private CryptoBox() {}

    public static String encrypt(SecretKey key, String plain) throws Exception {
        byte[] iv = new byte[12];
        new SecureRandom().nextBytes(iv);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
        byte[] ct = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
        byte[] out = new byte[iv.length + ct.length];
        System.arraycopy(iv, 0, out, 0, iv.length);
        System.arraycopy(ct, 0, out, iv.length, ct.length);
        return Base64.getEncoder().encodeToString(out);
    }

    public static String decrypt(SecretKey key, String encoded) throws Exception {
        byte[] all = Base64.getDecoder().decode(encoded);
        byte[] iv = new byte[12];
        System.arraycopy(all, 0, iv, 0, 12);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, iv));
        return new String(c.doFinal(all, 12, all.length - 12), StandardCharsets.UTF_8);
    }

    /** Key 掩码显示：只露首尾各 2 位，绝不把完整 Key 写日志/界面。 */
    public static String mask(String key) {
        if (key == null || key.isEmpty()) return "（未配置）";
        if (key.length() <= 6) return "******";
        return key.substring(0, 2) + "******" + key.substring(key.length() - 2);
    }
}
