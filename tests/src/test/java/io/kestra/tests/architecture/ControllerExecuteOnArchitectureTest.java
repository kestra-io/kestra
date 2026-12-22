package io.kestra.tests.architecture;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Error;
import io.micronaut.http.annotation.HttpMethodMapping;
import io.micronaut.scheduling.annotation.ExecuteOn;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;
import static com.tngtech.archunit.library.freeze.FreezingArchRule.freeze;

@AnalyzeClasses(packages = "io.kestra.webserver.controllers", importOptions = ImportOption.DoNotIncludeTests.class)
public class ControllerExecuteOnArchitectureTest {

    @ArchTest
    public static final ArchRule route_methods_declare_execute_on = freeze(
        methods()
            .that().areDeclaredInClassesThat().areAnnotatedWith(Controller.class)
            // @Error also carries @HttpMethodMapping, but an error handler is not a route.
            .and().areMetaAnnotatedWith(HttpMethodMapping.class).and().areNotAnnotatedWith(Error.class)
            .should().beAnnotatedWith(ExecuteOn.class)
            .because(
                "a blocking route method must not run on the event loop, so annotate it with @ExecuteOn(TaskExecutors.IO), "
                    + "as in webserver/src/main/java/io/kestra/webserver/controllers/api/PluginEndpointController.java"
            )
    );
}
