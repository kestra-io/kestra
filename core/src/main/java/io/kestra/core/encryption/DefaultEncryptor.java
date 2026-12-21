package io.kestra.core.encryption;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import java.security.GeneralSecurityException;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Encrypts with the application encryption key.
 */
@Singleton
public class DefaultEncryptor implements Encryptor {
    private final Supplier<Optional<String>> key;

    // The key is read on each call, since a worker receives it from the controller after this bean is created.
    @Inject
    public DefaultEncryptor(EncryptionConfig encryptionConfig) {
        this(encryptionConfig::asOptional);
    }

    private DefaultEncryptor(Supplier<Optional<String>> key) {
        this.key = key;
    }

    public static Encryptor ofKey(Optional<String> key) {
        return new DefaultEncryptor(() -> key);
    }

    @Override
    public boolean isConfigured() {
        return key.get().isPresent();
    }

    @Override
    public String encrypt(String plaintext) throws GeneralSecurityException {
        return EncryptionService.encrypt(requiredKey(), plaintext);
    }

    @Override
    public String decrypt(String encrypted) throws GeneralSecurityException {
        return EncryptionService.decrypt(requiredKey(), encrypted);
    }

    private String requiredKey() {
        return key.get().orElseThrow(() -> new IllegalStateException("No encryption key is configured through '%s'.".formatted(EncryptionConfig.CONFIG_KEY)));
    }
}
