path = "app/src/main/java/ru/metrolog/scanner/data/repository/ArshinRepository.kt"
src = open(path, "r", encoding="utf-8").read()

old_block = """        if (normModel.isNotBlank() && docs.isNotEmpty()) {
            val tokens = normModel.split(Regex("[\\\\s\\\\-/]+")).filter { it.length >= 2 }
            docs = docs.filter { doc ->
                val hay = normalizeCyrillicLookalikes("${doc.mitNotation.orEmpty()} ${doc.mitTitle.orEmpty()}")
                hay.contains(normModel, true) || (tokens.isNotEmpty() && tokens.all { hay.contains(it, true) })
            }
        }"""

new_block = """        val rawModel = item.modelType.trim()
        if (rawModel.isNotBlank() && docs.isNotEmpty()) {
            val rawTokens = rawModel.split(Regex("[\\\\s\\\\-/]+")).filter { it.length >= 2 }
            val normTokens = normModel.split(Regex("[\\\\s\\\\-/]+")).filter { it.length >= 2 }
            val filtered = docs.filter { doc ->
                val rawHay = "${doc.mitNotation.orEmpty()} ${doc.mitTitle.orEmpty()}"
                val normHay = normalizeCyrillicLookalikes(rawHay)
                rawHay.contains(rawModel, true) ||
                    normHay.contains(normModel, true) ||
                    (rawTokens.isNotEmpty() && rawTokens.all { rawHay.contains(it, true) }) ||
                    (normTokens.isNotEmpty() && normTokens.all { normHay.contains(it, true) })
            }
            if (filtered.isNotEmpty()) docs = filtered
        }"""

assert old_block in src, "Filter block not found in ArshinRepository.kt"
open(path, "w", encoding="utf-8").write(src.replace(old_block, new_block, 1))
print("ARSHIN_FILTER_FIXED")
