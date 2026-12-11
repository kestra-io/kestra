package io.kestra.core.models.assets;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import io.kestra.core.serializers.JacksonMapper;

import static org.assertj.core.api.Assertions.assertThat;

class DatabaseLocatorTest {
    private static Map<String, Object> vectors;

    @BeforeAll
    @SuppressWarnings("unchecked")
    static void readVectors() throws IOException {
        try (InputStream file = DatabaseLocatorTest.class.getResourceAsStream("/locator/vectors.json")) {
            vectors = JacksonMapper.ofJson().readValue(file, Map.class);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldBuildThePlaceholderIdsOfTheSharedVectors() {
        for (Map<String, String> vector : (List<Map<String, String>>) vectors.get("databases")) {
            Optional<String> id = DatabaseLocator.placeholderId(vector.get("system"), vector.get("host"), vector.get("port"), vector.get("database"));
            String fullId = vector.get("fullId");
            if (fullId == null) {
                assertThat(id).as("%s", vector).isEmpty();
                continue;
            }
            assertThat(id).as("%s", vector).contains(vector.getOrDefault("id", fullId));
            assertThat(Asset.normalizeId(fullId)).as("%s", vector).isEqualTo(vector.getOrDefault("id", fullId));
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldBuildTheTableIdsOfTheSharedVectors() {
        for (Map<String, String> vector : (List<Map<String, String>>) vectors.get("tables")) {
            assertThat(DatabaseLocator.tableId(vector.get("database"), vector.get("schema"), vector.get("table"))).as("%s", vector).isEqualTo(vector.get("fullId"));
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldTellTheHostSystemsOfTheSharedVectors() {
        for (Map<String, Object> vector : (List<Map<String, Object>>) vectors.get("hostSystems")) {
            assertThat(DatabaseLocator.isHostSystem((String) vector.get("system"))).as("%s", vector).isEqualTo(vector.get("hostSystem"));
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldNameTheDatabasesOfTheSharedVectors() {
        for (Map<String, Object> vector : (List<Map<String, Object>>) vectors.get("displayNames")) {
            Optional<String> displayName = DatabaseLocator.displayName((List<String>) vector.get("addresses"), (List<String>) vector.get("learnedAddresses"), (String) vector.get("database"));
            assertThat(displayName).as("%s", vector).isEqualTo(Optional.ofNullable((String) vector.get("displayName")));
        }
    }
}
