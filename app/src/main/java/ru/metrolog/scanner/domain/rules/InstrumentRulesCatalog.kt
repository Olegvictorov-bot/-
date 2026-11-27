package ru.metrolog.scanner.domain.rules
import java.util.Locale
enum class RuleSeverity { INFO, WARNING, PROHIBITED }
data class InstrumentFieldRule(val modelPattern: String, val title: String, val description: String, val severity: RuleSeverity)
object InstrumentRulesCatalog {
    private val rules = listOf(
        InstrumentFieldRule("СГБМ", "Струйный газовый счетчик (СГБМ)", "Проверьте год выпуска и исполнение: ряд модификаций по МП и ГОСТ Р 8.1017-2023 не допускает выездную поверку без демонтажа.", RuleSeverity.WARNING),
        InstrumentFieldRule("СГМ-", "Счетчик газа малогабаритный (СГМ)", "Сверьте исполнение по Госреестру перед выездной поверкой на месте эксплуатации.", RuleSeverity.WARNING),
        InstrumentFieldRule("G10", "Типоразмер G10 и выше", "Максимальный расход превышает диапазон 0,016–16 м³/ч. Проверьте соответствие эталона.", RuleSeverity.PROHIBITED),
        InstrumentFieldRule("G16", "Типоразмер G16", "Верхний предел расхода Qmax = 25 м³/ч — поверка только на стационарном стенде.", RuleSeverity.PROHIBITED)
    )
    fun evaluateModel(modelType: String): InstrumentFieldRule? {
        if (modelType.isBlank()) return null
        val norm = modelType.uppercase(Locale("ru")).replace('C', 'С').replace('B', 'В').replace('M', 'М').replace('K', 'К')
        return rules.firstOrNull { norm.contains(it.modelPattern.uppercase(Locale("ru"))) }
    }
}
