package com.shvmpk.retrybox;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

import com.shvmpk.retrybox.execution.JobHandler;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.RestController;

@AnalyzeClasses(packages = "com.shvmpk.retrybox", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    @ArchTest
    static final ArchRule job_core_does_not_depend_on_adapters = noClasses()
            .that()
            .resideInAPackage("com.shvmpk.retrybox.job..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage(
                    "com.shvmpk.retrybox.api..",
                    "com.shvmpk.retrybox.persistence..",
                    "com.shvmpk.retrybox.execution..",
                    "com.shvmpk.retrybox.recovery..",
                    "com.shvmpk.retrybox.retry..");

    @ArchTest
    static final ArchRule job_domain_is_independent_of_application_layers = noClasses()
            .that()
            .resideInAPackage("com.shvmpk.retrybox.job.domain..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage("com.shvmpk.retrybox.job", "com.shvmpk.retrybox.job.application..");

    @ArchTest
    static final ArchRule api_does_not_depend_on_runtime_internals = noClasses()
            .that()
            .resideInAPackage("com.shvmpk.retrybox.api..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage(
                    "com.shvmpk.retrybox.persistence..",
                    "com.shvmpk.retrybox.execution..",
                    "com.shvmpk.retrybox.recovery..",
                    "com.shvmpk.retrybox.retry..");

    @ArchTest
    static final ArchRule persistence_does_not_depend_on_upper_layers = noClasses()
            .that()
            .resideInAPackage("com.shvmpk.retrybox.persistence..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage(
                    "com.shvmpk.retrybox.api..",
                    "com.shvmpk.retrybox.execution..",
                    "com.shvmpk.retrybox.recovery..",
                    "com.shvmpk.retrybox.retry..");

    @ArchTest
    static final ArchRule execution_does_not_depend_on_web_or_persistence_implementation = noClasses()
            .that()
            .resideInAPackage("com.shvmpk.retrybox.execution..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage("com.shvmpk.retrybox.api..", "com.shvmpk.retrybox.persistence..");

    @ArchTest
    static final ArchRule modules_are_free_of_cycles =
            slices().matching("com.shvmpk.retrybox.(*)..").should().beFreeOfCycles();

    @ArchTest
    static final ArchRule controllers_live_in_the_api_module = classes()
            .that()
            .areAnnotatedWith(RestController.class)
            .should()
            .resideInAPackage("com.shvmpk.retrybox.api..");

    @ArchTest
    static final ArchRule handlers_are_spring_components =
            classes().that().implement(JobHandler.class).should().beAnnotatedWith(Component.class);
}
