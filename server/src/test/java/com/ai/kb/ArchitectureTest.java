package com.ai.kb;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * 架构守护（见 docs/ARCH-SPEC.md）：分层依赖方向、Agent 工具边界、命名约定。
 */
class ArchitectureTest {

    private static JavaClasses classes;

    @BeforeAll
    static void importClasses() {
        classes = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("com.ai.kb");
    }

    @Test
    @DisplayName("controller 不直接依赖 repository（业务与权限校验在 service）")
    void controllerDoesNotUseRepositories() {
        noClasses().that().resideInAPackage("..controller..")
                .should().dependOnClassesThat().resideInAPackage("..repository..")
                .check(classes);
    }

    @Test
    @DisplayName("service 不依赖 controller")
    void serviceDoesNotDependOnController() {
        noClasses().that().resideInAPackage("..service..")
                .should().dependOnClassesThat().resideInAPackage("..controller..")
                .check(classes);
    }

    @Test
    @DisplayName("repository 不依赖 controller / service")
    void repositoryDoesNotDependOnUpperLayers() {
        noClasses().that().resideInAPackage("..repository..")
                .should().dependOnClassesThat().resideInAnyPackage("..controller..", "..service..")
                .check(classes);
    }

    @Test
    @DisplayName("agent.tool 是给模型调的薄封装：不直接依赖 controller / repository")
    void toolsDoNotTouchControllersOrRepositories() {
        noClasses().that().resideInAPackage("..agent.tool..")
                .should().dependOnClassesThat().resideInAnyPackage("..controller..", "..repository..")
                .check(classes);
    }

    @Test
    @DisplayName("命名（顶层类）：controller / service / repository 包的类名有统一后缀")
    void namingConventions() {
        classes().that().resideInAPackage("..controller..").and().areTopLevelClasses()
                .should().haveSimpleNameEndingWith("Controller").check(classes);
        classes().that().resideInAPackage("..service..").and().areTopLevelClasses()
                .should().haveSimpleNameEndingWith("Service").check(classes);
        classes().that().resideInAPackage("..repository..").and().areTopLevelClasses()
                .should().haveSimpleNameEndingWith("Repository").check(classes);
    }
}