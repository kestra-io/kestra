package io.kestra.tests.architecture;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import io.kestra.core.models.tasks.Task;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

@AnalyzeClasses(packages = "io.kestra", importOptions = ImportOption.DoNotIncludeTests.class)
public class TaskExecutorArchitectureTest {

    @ArchTest
    public static final ArchRule tasks_do_not_depend_on_the_executor = noClasses()
        .that().areAssignableTo(Task.class)
        .and().resideInAPackage("io.kestra.plugin..")
        .should().dependOnClassesThat().resideInAPackage("io.kestra.core.executor..")
        .because(
            "the worker or the executor calls a Task and a Task must not call the executor back, so implement ExecutionUpdatableTask "
                + "or PausableTask and let the executor apply the result, as in core/src/main/java/io/kestra/plugin/core/execution/Exit.java"
        );
}
