verify_path = "app/src/main/java/ru/metrolog/scanner/ui/verify/InspectionVerifyScreen.kt"
nav_path = "app/src/main/java/ru/metrolog/scanner/ui/navigation/AppNavigation.kt"

v_lines = open(verify_path, "r", encoding="utf-8").read().splitlines()
for i, ln in enumerate(v_lines):
    if "GrsiDropdownField(state.grsiOptions" in ln:
        v_lines[i] = "                GrsiDropdownField(state.grsiOptions, state.selectedGrsi, state.manufactureYear, { _ -> })"
    if "state.selectedGrsi?.let { grsi ->" in ln:
        v_lines[i] = "            state.selectedGrsiInfo?.let { grsi ->"
    if "GrsiDocsCard(grsi)" in ln:
        v_lines[i] = "                    GrsiDocsCard(grsi) { url -> context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }"

v_new = "\n".join(v_lines) + "\n"
assert v_new.count("{") == v_new.count("}"), "Brace mismatch in InspectionVerifyScreen.kt"
open(verify_path, "w", encoding="utf-8").write(v_new)

n_src = open(nav_path, "r", encoding="utf-8").read()
old_block = """            composable("verify") { InspectionVerifyScreen(verifyState, currentRole ?: UserRole.VIEWER, { navController.popBackStack("journal", inclusive = false) }, { navController.navigate("camera") }, verifyViewModel::onInstrumentNameChanged, verifyViewModel::onModelTypeChanged, verifyViewModel::onSerialNumberChanged, verifyViewModel::recognizeWithAiVision, verifyViewModel::onSelectMultipleCandidate) }"""
new_block = """            composable("verify") {
            InspectionVerifyScreen(
                state = verifyState,
                userRole = currentRole ?: UserRole.VIEWER,
                onBack = { navController.popBackStack("journal", inclusive = false) },
                onAddMorePhotos = { navController.navigate("camera") },
                onInstrumentNameChange = verifyViewModel::onInstrumentNameChanged,
                onModelTypeChange = verifyViewModel::onModelTypeChanged,
                onSerialNumberChange = verifyViewModel::onSerialNumberChanged,
                onSelectGrsi = { _ -> },
                onAiRecognizeClick = verifyViewModel::recognizeWithAiVision
            )
        }"""
# Если строка вызова написана в другом порядке аргументов — заменяем весь блок composable("verify")
import re
n_new = re.sub(
    r'composable\("verify"\)\s*\{\s*InspectionVerifyScreen\([\s\S]*?\)\s*\}',
    new_block.strip(),
    n_src,
    count=1
)
assert n_new.count("{") == n_new.count("}"), "Brace mismatch in AppNavigation.kt"
open(nav_path, "w", encoding="utf-8").write(n_new)
print("PATCHED_EXACT_LINES")
