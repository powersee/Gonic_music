package io.github.gonicdrive;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Opaque local identities. Neither addresses nor credentials are used as file/cache names. */
final class CacheIdentity {
    private CacheIdentity() { }

    static String namespace(String profileId, String fingerprint) {
        return hash("gonic-cache-v1\n" + profileId + "\n" + fingerprint);
    }

    static String hash(String value) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(64);
            for (byte item : bytes) result.append(Character.forDigit((item >> 4) & 15, 16))
                    .append(Character.forDigit(item & 15, 16));
            return result.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError("SHA-256 is required by Android", impossible);
        }
    }
}
