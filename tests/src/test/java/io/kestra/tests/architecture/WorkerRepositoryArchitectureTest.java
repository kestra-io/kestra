package io.kestra.tests.architecture;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

@AnalyzeClasses(packages = "io.kestra.worker", importOptions = ImportOption.DoNotIncludeTests.class)
public class WorkerRepositoryArchitectureTest {

    @ArchTest
    public static final ArchRule worker_does_not_depend_on_repositories = noClasses()
        .that().resideInAPackage("io.kestra.worker..")
        .should().dependOnClassesThat().resideInAPackage("io.kestra.core.repositories..")
        .orShould().dependOnClassesThat().haveSimpleNameEndingWith("RepositoryInterface")
        .because(
            "a Worker may not have access to the database, so read and write through a MetaStore or StateStore facade backed by the controller "
                + "instead of a repository, as in worker/src/main/java/io/kestra/worker/stores/GrpcWorkerFlowMetaStore.java"
        );
}
