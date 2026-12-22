package io.kestra.tests.architecture;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;

import io.kestra.cli.BaseCommand;

import jakarta.inject.Inject;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.library.freeze.FreezingArchRule.freeze;

@AnalyzeClasses(packages = "io.kestra", importOptions = { ImportOption.DoNotIncludeTests.class, ExcludeTestsModule.class })
public class FieldInjectionArchitectureTest {

    @ArchTest
    public static final ArchRule no_field_injection = freeze(
        classes()
            // Kestra.getCommandLine() creates a command through its no-argument constructor.
            .that().areNotAssignableTo(BaseCommand.class)
            .should(new ArchCondition<>("not inject their fields") {
                @Override
                public void check(JavaClass javaClass, ConditionEvents events) {
                    if (javaClass.getFields().stream().anyMatch(field -> field.isAnnotatedWith(Inject.class))) {
                        events.add(SimpleConditionEvent.violated(javaClass, javaClass.getName() + " injects its fields"));
                    }
                }
            })
            .because(
                "field injection hides a class's dependencies and prevents final fields; declare the dependency as a final field "
                    + "assigned in an @Inject constructor, as in executor/src/main/java/io/kestra/executor/KillSwitchActionService.java"
            )
    );
}
