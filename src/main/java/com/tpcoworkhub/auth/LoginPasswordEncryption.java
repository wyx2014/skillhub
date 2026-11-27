package com.tpcoworkhub.auth;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Base64;

/** Wire compatibility with the website's CryptoJS AES-CFB login request. */
public final class LoginPasswordEncryption {
    public static final String BASIC_AUTH = "Basic cGlnOlRwYW0xMjM0NTYh";

    private LoginPasswordEncryption() {
    }

    public static String decrypt(String encrypted) {
        if (encrypted == null || encrypted.isEmpty()) {
            throw new IllegalArgumentException("Invalid encrypted password");
        }
        try {
            byte[] key = "thanks,pig4cloud".getBytes(StandardCharsets.ISO_8859_1);
            Cipher cipher = Cipher.getInstance("AES/CFB/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(key));
            byte[] plaintext = cipher.doFinal(Base64.getDecoder().decode(encrypted));
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(plaintext)).toString();
        } catch (GeneralSecurityException | CharacterCodingException e) {
            throw new IllegalArgumentException("Invalid encrypted password", e);
        }
    }
}
