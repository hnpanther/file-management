package com.hnp.filemanagement.identity.domain;

import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.TestData;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.util.Base64;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The master key changed by setting another: what was stored under the one before is encrypted again (issue 151). */
@SpringBootTest
@Transactional
class SecretResealerTest extends DatabaseSupport {

    @Autowired private ApiKeyService apiKeys;
    @Autowired private UserRepository users;
    @Autowired private EntityManager entityManager;
    @Autowired private JdbcTemplate jdbc;

    @Test
    @DisplayName("an S3 key made under the development key: its client signs on with the same secret, now under the installation's own key; a second start changes nothing")
    void anS3KeyGoesOnWorking() {
        ApiKeyDTO request = new ApiKeyDTO();
        request.setTitle("reseal " + TestData.nextSequence());
        request.setKind(ApiKeyKind.S3);
        request.setFolderGrants(List.of());
        ApiKeyCreatedDTO key = apiKeys.create(request, users.save(TestData.user()).getId());
        entityManager.flush();
        jdbc.update("UPDATE api_key SET secret_encrypted = ? WHERE id = ?",
                new S3SecretCipher(S3SecretCipher.DEVELOPMENT_KEY).encrypt(key.credential(), key.keyId()), key.id());
        String before = stored(key);

        byte[] own = new byte[32];
        own[3] = 42;
        S3SecretCipher cipher = new S3SecretCipher(Base64.getEncoder().encodeToString(own));
        SecretResealer resealer = new SecretResealer(jdbc, cipher);
        assertThat(resealer.reseal()).isPositive();
        assertThat(stored(key)).isNotEqualTo(before);
        assertThat(cipher.resealed(stored(key), key.keyId())).as("under the current key").isEmpty();
        assertThat(cipher.decrypt(stored(key), key.keyId())).isEqualTo(key.credential());
        assertThat(resealer.reseal()).isZero();
    }

    private String stored(ApiKeyCreatedDTO key) {
        return jdbc.queryForObject("SELECT secret_encrypted FROM api_key WHERE id = ?", String.class, key.id());
    }
}
