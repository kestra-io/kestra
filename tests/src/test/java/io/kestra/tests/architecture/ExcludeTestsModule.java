package io.kestra.tests.architecture;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.core.importer.Location;

/**
 * Excludes the JUnit support classes of the {@code tests} module, which inject their fields as every test does.
 */
public final class ExcludeTestsModule implements ImportOption {
    @Override
    public boolean includes(Location location) {
        return !location.contains("/tests/build/");
    }
}
