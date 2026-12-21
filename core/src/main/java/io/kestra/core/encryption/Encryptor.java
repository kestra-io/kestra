package io.kestra.core.encryption;

import java.security.GeneralSecurityException;

/**
 * Encrypts and decrypts the values a run context keeps encrypted, such as SECRET inputs and encrypted outputs.
 * An implementation may hold no key and delegate to a process that does.
 */
public interface Encryptor {
    /**
     * Whether values can be encrypted; when not, a run context keeps them as they are and warns.
     */
    boolean isConfigured();

    String encrypt(String plaintext) throws GeneralSecurityException;

    /**
     * @throws IllegalArgumentException if {@code encrypted} is not a value this encryptor produced
     */
    String decrypt(String encrypted) throws GeneralSecurityException;
}
