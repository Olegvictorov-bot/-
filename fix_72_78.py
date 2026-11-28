path = "app/src/main/java/ru/metrolog/scanner/ui/verify/InspectionVerifyScreen.kt"
lines = open(path, "r", encoding="utf-8").read().splitlines()

# Индексы 0-based: строки 72..78 это индексы 71..77
start_i, end_i = 71, 78
print("BEFORE:")
for idx in range(start_i, min(end_i, len(lines))):
    print(f"{idx+1}: {lines[idx]}")

replacement = [
    '                OutlinedTextField(value = state.selectedGrsi ?: "", onValueChange = { _ -> }, label = { Text("Номер ГРСИ") }, singleLine = true, modifier = Modifier.fillMaxWidth())',
    '                Spacer(modifier = Modifier.height(4.dp))'
]
new_lines = lines[:start_i] + replacement + lines[end_i:]
new_src = "\n".join(new_lines) + "\n"
assert new_src.count("{") == new_src.count("}"), f"Brace mismatch: {new_src.count('{')} vs {new_src.count('}')}"
assert new_src.count("(") == new_src.count(")"), f"Paren mismatch: {new_src.count('(')} vs {new_src.count(')')}"
open(path, "w", encoding="utf-8").write(new_src)
print("UPDATED_72_78_OK")
