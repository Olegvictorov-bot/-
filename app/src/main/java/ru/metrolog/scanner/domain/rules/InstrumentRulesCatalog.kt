package ru.metrolog.scanner.domain.rules

enum class RuleSeverity { INFO, WARNING, PROHIBITED }
data class InstrumentFieldRule(val modelPattern: String, val title: String, val description: String, val severity: RuleSeverity)

object InstrumentRulesCatalog {
    fun evaluateModel(modelType: String): InstrumentFieldRule? = null
}
