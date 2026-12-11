package io.tech.siose.identityprovider;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Architecture rules from the package review: dependencies point inward, top-level packages have
 * no cycles, and the domain packages never depend on web, security, audit, or adapter code. The
 * {@code shared} and {@code audit} packages depend on no other package of ours.
 */
@DisplayName("Architecture: inward dependencies and no package cycles")
class ArchitectureTest {

    private static final String ROOT = "io.tech.siose.identityprovider";

    private static JavaClasses classes;

    @BeforeAll
    static void importProductionClasses() {
        classes = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages(ROOT);
    }

    @Test
    @DisplayName("Top-level packages are free of dependency cycles")
    void topLevelPackagesAreFreeOfCycles() {
        slices().matching(ROOT + ".(*)..").should().beFreeOfCycles().check(classes);
    }

    @Test
    @DisplayName(
            "Domain packages (tenant, client, user, role) do not depend on web, security, audit, adapter, or bootstrap packages")
    void domainPackagesDoNotDependOnOuterPackages() {
        noClasses()
                .that()
                .resideInAnyPackage(ROOT + ".tenant..", ROOT + ".client..", ROOT + ".user..", ROOT + ".role..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage(
                        ROOT + ".api..",
                        ROOT + ".audit..",
                        ROOT + ".security..",
                        ROOT + ".operator..",
                        ROOT + ".tenantapi..",
                        ROOT + ".keycloak..",
                        ROOT + ".bootstrap..")
                .check(classes);
    }

    @Test
    @DisplayName("The shared package depends on no other application package")
    void sharedPackageDependsOnNoOtherApplicationPackage() {
        noClasses()
                .that()
                .resideInAPackage(ROOT + ".shared..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage(
                        ROOT + ".api..",
                        ROOT + ".audit..",
                        ROOT + ".bootstrap..",
                        ROOT + ".client..",
                        ROOT + ".keycloak..",
                        ROOT + ".operator..",
                        ROOT + ".role..",
                        ROOT + ".security..",
                        ROOT + ".tenant..",
                        ROOT + ".tenantapi..",
                        ROOT + ".user..")
                .check(classes);
    }

    @Test
    @DisplayName("The audit package depends on no other application package")
    void auditPackageDependsOnNoOtherApplicationPackage() {
        noClasses()
                .that()
                .resideInAPackage(ROOT + ".audit..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage(
                        ROOT + ".api..",
                        ROOT + ".bootstrap..",
                        ROOT + ".client..",
                        ROOT + ".keycloak..",
                        ROOT + ".operator..",
                        ROOT + ".role..",
                        ROOT + ".security..",
                        ROOT + ".shared..",
                        ROOT + ".tenant..",
                        ROOT + ".tenantapi..",
                        ROOT + ".user..")
                .check(classes);
    }
}
