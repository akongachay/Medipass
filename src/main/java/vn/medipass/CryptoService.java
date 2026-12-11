package vn.medipass;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

@Service
public class CryptoService {
    private static final SecureRandom RANDOM = new SecureRandom();
    private final byte[] aesKey;
    public CryptoService(@Value("${medipass.crypto-key}") String key) {
        this.aesKey=Base64.getDecoder().decode(key);
        if (aesKey.length != 32) throw new IllegalStateException("MEDIPASS_CRYPTO_KEY must decode to 32 bytes");
    }
    public String encrypt(String plaintext) {
        try { byte[] iv=new byte[12]; RANDOM.nextBytes(iv); Cipher c=Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE,new SecretKeySpec(aesKey,"AES"),new GCMParameterSpec(128,iv)); byte[] ct=c.doFinal(plaintext.getBytes(StandardCharsets.UTF_8)); byte[] out=new byte[iv.length+ct.length]; System.arraycopy(iv,0,out,0,iv.length); System.arraycopy(ct,0,out,iv.length,ct.length); return Base64.getEncoder().encodeToString(out); }
        catch(Exception e){throw new IllegalStateException("Encryption failed",e);}
    }
    public String decrypt(String ciphertext) {
        try { byte[] in=Base64.getDecoder().decode(ciphertext),iv=java.util.Arrays.copyOfRange(in,0,12),ct=java.util.Arrays.copyOfRange(in,12,in.length); Cipher c=Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.DECRYPT_MODE,new SecretKeySpec(aesKey,"AES"),new GCMParameterSpec(128,iv)); return new String(c.doFinal(ct),StandardCharsets.UTF_8); }
        catch(Exception e){throw new IllegalStateException("Unable to decrypt record",e);}
    }
    public String sha256(String value) {
        try{return Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}
        catch(Exception e){throw new IllegalStateException(e);}
    }
    public String hmacSha256(String value) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(aesKey, "HmacSHA256"));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("HMAC calculation failed", e);
        }
    }
    public String randomToken(){byte[] b=new byte[32];RANDOM.nextBytes(b);return Base64.getUrlEncoder().withoutPadding().encodeToString(b);}
}
