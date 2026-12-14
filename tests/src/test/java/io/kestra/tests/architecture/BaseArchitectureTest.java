package io.kestra.tests.architecture;

import java.util.Set;

import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaAnnotation;
import com.tngtech.archunit.core.domain.JavaCodeUnit;
import com.tngtech.archunit.core.domain.JavaEnumConstant;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.codeUnits;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noMembers;
import static com.tngtech.archunit.library.GeneralCodingRules.*;

/**
 * Base architecture test with common rules that apply across all modules.
 * This class can be extended by specific modules to add their own rules while inheriting common constraints.
 */
@AnalyzeClasses(packages = "io.kestra", importOptions = { ImportOption.DoNotIncludeTests.class, ExcludeKestraCliEntryPoint.class })
public class BaseArchitectureTest {

    private static final Set<String> CLASS_NAME_TYPE_IDS = Set.of(JsonTypeInfo.Id.CLASS.name(), JsonTypeInfo.Id.MINIMAL_CLASS.name());

    private static final DescribedPredicate<JavaAnnotation<?>> RESOLVES_TYPE_BY_CLASS_NAME = DescribedPredicate.describe(
        "@JsonTypeInfo(use = Id.CLASS or Id.MINIMAL_CLASS)",
        annotation -> annotation.getRawType().isEquivalentTo(JsonTypeInfo.class)
            && annotation.get("use").filter(use -> use instanceof JavaEnumConstant constant && CLASS_NAME_TYPE_IDS.contains(constant.name())).isPresent()
    );

    private static final Set<String> DEFAULT_TYPING_METHODS = Set.of(
        "activateDefaultTyping",
        "activateDefaultTypingAsProperty",
        "enableDefaultTyping",
        "enableDefaultTypingAsProperty",
        "setDefaultTyping"
    );

    private static final DescribedPredicate<JavaMethodCall> ENABLES_JACKSON_DEFAULT_TYPING = DescribedPredicate.describe(
        "a Jackson default typing method",
        call -> DEFAULT_TYPING_METHODS.contains(call.getTarget().getName())
            && (call.getTargetOwner().getPackageName().startsWith("com.fasterxml.jackson") || call.getTargetOwner().getPackageName().startsWith("tools.jackson"))
    );

    private static final ArchCondition<JavaCodeUnit> NOT_HAVE_A_PARAMETER_RESOLVING_TYPE_BY_CLASS_NAME = new ArchCondition<>(
        "not have a parameter annotated with " + RESOLVES_TYPE_BY_CLASS_NAME.getDescription()
    ) {
        @Override
        public void check(JavaCodeUnit codeUnit, ConditionEvents events) {
            codeUnit.getParameters().stream()
                .filter(parameter -> parameter.isAnnotatedWith(RESOLVES_TYPE_BY_CLASS_NAME))
                .forEach(
                    parameter -> events.add(
                        SimpleConditionEvent.violated(
                            parameter,
                            "%s is annotated with %s".formatted(parameter.getDescription(), RESOLVES_TYPE_BY_CLASS_NAME.getDescription())
                        )
                    )
                );
        }
    };

    private static final String CLASS_NAME_TYPE_REASON = "resolving a type from a class name in the payload loads any class on the classpath; "
        + "use Id.NAME with @JsonSubTypes, or register a PluginDeserializer for plugin types";

    @ArchTest
    static final ArchRule no_java_util_logging = NO_CLASSES_SHOULD_USE_JAVA_UTIL_LOGGING;

    @ArchTest
    static final ArchRule no_joda_time = NO_CLASSES_SHOULD_USE_JODATIME;

    @ArchTest
    static final ArchRule test_same_package = testClassesShouldResideInTheSamePackageAsImplementation();

    @ArchTest
    static final ArchRule no_standard_stream = noClasses()
        .that().doNotBelongToAnyOf(
            io.kestra.core.utils.ThreadUncaughtExceptionHandler.class,
            io.kestra.cli.Kestra.class,
            io.kestra.cli.BaseCommand.class
        )
        .should(ACCESS_STANDARD_STREAMS)
        .because("the CLI entry point and its designated stdOut/stdErr helpers are the one legitimate place for console output");

    @ArchTest
    public static final ArchRule no_production_use_of_awaitility = noClasses()
        .that().doNotBelongToAnyOf(io.kestra.core.utils.Await.class, io.kestra.core.junit.extensions.AbstractLoaderExtension.class)
        .should().dependOnClassesThat().resideInAPackage("org.awaitility")
        .because("you should not use it directly but use " + io.kestra.core.utils.Await.class.getName() + " wrapper instead");

    @ArchTest
    public static final ArchRule no_class_name_type_id_on_classes = noClasses()
        .should().beAnnotatedWith(RESOLVES_TYPE_BY_CLASS_NAME)
        .because(CLASS_NAME_TYPE_REASON);

    @ArchTest
    public static final ArchRule no_class_name_type_id_on_members = noMembers()
        .should().beAnnotatedWith(RESOLVES_TYPE_BY_CLASS_NAME)
        .because(CLASS_NAME_TYPE_REASON);

    @ArchTest
    public static final ArchRule no_class_name_type_id_on_parameters = codeUnits()
        .should(NOT_HAVE_A_PARAMETER_RESOLVING_TYPE_BY_CLASS_NAME)
        .because(CLASS_NAME_TYPE_REASON);

    @ArchTest
    public static final ArchRule no_jackson_default_typing = noClasses()
        .should().callMethodWhere(ENABLES_JACKSON_DEFAULT_TYPING)
        .because(CLASS_NAME_TYPE_REASON);
}
