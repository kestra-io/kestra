package io.kestra.tests.architecture;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

@AnalyzeClasses(packages = "io.kestra.webserver.controllers", importOptions = ImportOption.DoNotIncludeTests.class)
public class NotFoundResponseArchitectureTest {

    @ArchTest
    public static final ArchRule body_bound_routes_do_not_return_not_found = NotFoundResponseRules.bodyBoundRoutesDoNotReturnNotFound();
}
