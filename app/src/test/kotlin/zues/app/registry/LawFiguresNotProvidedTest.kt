package zues.app.registry

import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noMethods
import org.junit.jupiter.api.Test
import org.springframework.context.annotation.Bean
import org.springframework.stereotype.Component
import zues.law.ZmdtStatementTable

/**
 * [MunicipalWaste] reads law's own due days unless a bean gives others, which only a test may: a main-source bean would
 * move a legal figure out of the `law` module (ADR-001).
 */
class LawFiguresNotProvidedTest {

    private val main = ClassFileImporter().withImportOption(ImportOption.DoNotIncludeTests()).importPackages("zues.app")

    @Test
    fun `PM-REG-006 no main-source bean provides the due days in place of law's own`() {
        for (source in listOf(ZmdtStatementTable::class.java, NationalDueDay::class.java)) {
            noMethods().that().areAnnotatedWith(Bean::class.java).should().haveRawReturnType(source).check(main)
        }
        noClasses().that().areMetaAnnotatedWith(Component::class.java).should().beAssignableTo(NationalDueDay::class.java).check(main)
    }
}
