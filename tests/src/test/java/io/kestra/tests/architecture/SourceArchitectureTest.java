package io.kestra.tests.architecture;

import java.io.IOException;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;

class SourceArchitectureTest {

    private static final Path ROOT = Path.of("").toAbsolutePath().getParent();
    private static final Path BASELINE = Path.of("src/test/resources/architecture/source-rules-baseline.tsv");
    private static final Path LOWERED = Path.of("build/source-rules-baseline.tsv");

    @Test
    void shouldStayWithinBaselineForEveryMainSourceFile() throws IOException {
        SourceRules.assertWithinBaseline(ROOT, BASELINE, LOWERED);
    }

    @Test
    void shouldSkipNoVersionForMigrationsFrom21() {
        SourceRules.assertMigrationsWithoutGaps(ROOT, "2.1");
    }
}
