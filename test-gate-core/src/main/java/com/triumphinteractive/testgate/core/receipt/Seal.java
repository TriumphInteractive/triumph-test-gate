package com.triumphinteractive.testgate.core.receipt;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.Digests;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Seals a JSON document over its canonical form. Without a key the seal is a plain digest: it detects corruption and
 * mix-ups, but anybody who can write the file can also write the seal.
 */
public final class Seal {

    public static final String KEY_VARIABLE = "TEST_GATE_SEAL_KEY";

    private static final String ALGORITHM = "sealAlgorithm";
    private static final String VALUE = "seal";
    private static final String PLAIN = "sha256";
    private static final String KEYED = "hmac-sha256";

    private final byte[] key;

    private Seal(byte[] key) {
        this.key = key;
    }

    /** Uses the key from {@link #KEY_VARIABLE}. An empty value counts as no key. */
    public static Seal fromEnvironment(Map<String, String> environment) {
        String key = environment.get(KEY_VARIABLE);
        return new Seal(key == null || key.isEmpty() ? null : key.getBytes(StandardCharsets.UTF_8));
    }

    /** Whether this seal is made and checked with a key. */
    public boolean hasKey() {
        return key != null;
    }

    /**
     * What a plan keeps of the seal that it was made with: without a key the name of the plain digest, with a key
     * the name of the keyed one and a keyed digest of a fixed text, which tells two keys apart without giving
     * either away.
     */
    public String policy() {
        return key == null ? PLAIN : KEYED + " " + keyed("the key of a seal");
    }

    /** The algorithm that the document names for its seal. It says nothing about whether the seal is valid. */
    public static Optional<String> algorithm(Map<String, Object> document) {
        return document.get(ALGORITHM) instanceof String algorithm ? Optional.of(algorithm) : Optional.empty();
    }

    /** Whether the document names a seal with a key. Only {@link #check} says whether it is valid. */
    public static boolean isKeyed(Map<String, Object> document) {
        return KEYED.equals(document.get(ALGORITHM));
    }

    public Map<String, Object> seal(Map<String, Object> document) {
        Map<String, Object> sealed = new TreeMap<>(document);
        sealed.put(ALGORITHM, key == null ? PLAIN : KEYED);
        sealed.put(VALUE, compute(sealed));
        return sealed;
    }

    /** @return why the seal is not acceptable; empty if it is valid */
    public Optional<Problem> check(Map<String, Object> document) {
        Map<String, Object> content = new TreeMap<>(document);
        Object value = content.remove(VALUE);
        Object algorithm = content.get(ALGORITHM);
        if (value == null || algorithm == null) {
            return Optional.of(new Problem(false, "it has no seal"));
        }
        if (key == null && KEYED.equals(algorithm)) {
            return Optional.of(new Problem(false, "it is sealed with a key, and " + KEY_VARIABLE + " is not set"));
        }
        if (key != null && PLAIN.equals(algorithm)) {
            return Optional.of(new Problem(false, "it is not sealed with a key, although " + KEY_VARIABLE
                    + " is set"));
        }
        if (!(value instanceof String text) || !algorithm.equals(key == null ? PLAIN : KEYED)
                || !MessageDigest.isEqual(compute(content).getBytes(StandardCharsets.UTF_8),
                        text.getBytes(StandardCharsets.UTF_8))) {
            return Optional.of(new Problem(true, "its content does not match its seal"));
        }
        return Optional.empty();
    }

    /**
     * The form in which a baseline names the content of a file. The baseline is committed, and the SHA-256 of a file
     * with few possible contents confirms a guess of them: a file that Git ignores can be a local setting. With a
     * key, nobody without it can confirm a guess. Without a key it is the SHA-256 itself.
     *
     * @param sha256 of the content of the file
     */
    public String fileDigest(String sha256) {
        return key == null ? sha256 : keyed("file " + sha256);
    }

    private String compute(Map<String, Object> content) {
        String canonical = CanonicalJson.write(content);
        return key == null ? Digests.sha256(canonical) : keyed(canonical);
    }

    private String keyed(String text) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(text.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 is required by the Java platform", e);
        }
    }

    /** @param damaged the content does not match, as opposed to a seal that is absent or of the wrong kind */
    public record Problem(boolean damaged, String message) {
    }
}
