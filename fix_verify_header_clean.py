import re

path = "app/src/main/java/ru/metrolog/scanner/ui/verify/InspectionVerifyScreen.kt"
src = open(path, "r", encoding="utf-8").read()

start_idx = src.find("fun InspectionVerifyScreen(")
assert start_idx != -1, "fun InspectionVerifyScreen( not found"

scaffold_idx = src.find("Scaffold(", start_idx)
assert scaffold_idx != -1, "Scaffold( not found after fun InspectionVerifyScreen"

# Находим закрывающую скобку списка параметров функции перед 'val context' или 'Scaffold('
header_chunk = src[start_idx:scaffold_idx]
m = re.search(r"^(fun InspectionVerifyScreen\s*\()([\s\S]*?)(\)\s*\{[\s\S]*?)(\n\s*Scaffold\()", header_chunk)
assert m, "Could not parse InspectionVerifyScreen header"

prefix, params_raw, after_brace, before_scaffold = m.group(1), m.group(2), m.group(3), m.group(4)
# Очищаем параметры: оставляем только валидные объявления 'имя: тип'
clean_params = []
for raw_line in params_raw.replace("\n", " ").split(","):
    p = " ".join(raw_line.split()).strip()
    if not p:
        continue
    if ":" in p and not p.endswith(":"):
        # Убираем лишние символы после закрытия типа или значения по умолчанию, если строка была обрезана
        clean_params.append(p)

rebuilt_header = prefix + "\n    " + ",\n    ".join(clean_params) + "\n" + after_brace + before_scaffold
new_src = src[:start_idx] + rebuilt_header + src[scaffold_idx + len("Scaffold("):]
# Восстанавливаем 'Scaffold(' один раз
new_src = src[:start_idx] + rebuilt_header + src[scaffold_idx + len("Scaffold("):]

assert new_src.count("{") == new_src.count("}"), f"Brace mismatch: {new_src.count('{')} vs {new_src.count('}')}"
open(path, "w", encoding="utf-8").write(new_src)
print("REBUILT SIGNATURE WITH PARAMS:", len(clean_params))
