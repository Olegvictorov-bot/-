package ru.metrolog.scanner.ui.verify
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.*
import coil.compose.AsyncImage
import kotlinx.coroutines.launch
import ru.metrolog.scanner.data.local.entity.*
import ru.metrolog.scanner.data.remote.dto.ArshinVriDoc
import ru.metrolog.scanner.domain.ocr.FieldCandidate
import ru.metrolog.scanner.domain.rules.RuleSeverity
import ru.metrolog.scanner.security.UserRole
import ru.metrolog.scanner.ui.camera.*
import ru.metrolog.scanner.util.InspectionPdfExporter
import java.text.SimpleDateFormat
import java.util.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InspectionVerifyScreen(state: InspectionVerifyUiState, userRole: UserRole, onBack: () -> Unit, onAddMorePhotos: () -> Unit, onInstrumentNameChange: (String) -> Unit, onModelTypeChange: (String) -> Unit, onSerialNumberChange: (String) -> Unit, onStampCodeChange: (String) -> Unit, onLocationNoteChange: (String) -> Unit, onAiRecognizeClick: () -> Unit, onVerifyInArshinClick: () -> Unit, onSelectMultipleCandidate: (ArshinVriDoc) -> Unit, onRequestExportDetails: suspend () -> InspectionFullDetails?) {
    val context = LocalContext.current; val scope = rememberCoroutineScope(); var zoomedFrame by remember { mutableStateOf<CapturedFrame?>(null) }
    Scaffold(topBar = { TopAppBar(title = { Text("Проверка данных СИ", fontWeight = FontWeight.SemiBold) }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) } }, actions = { if (userRole != UserRole.VIEWER && state.inspectionId != null) IconButton(onClick = { scope.launch { onRequestExportDetails()?.let { InspectionPdfExporter.exportAndSharePdf(context, it) } } }) { Icon(Icons.Default.PictureAsPdf, null) } }) }) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(state.frames, key = { it.id }) { frame -> Box(modifier = Modifier.size(84.dp, 100.dp).clip(RoundedCornerShape(12.dp)).border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp)).clickable { zoomedFrame = frame }) { AsyncImage(model = frame.fileUri, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()); Text(frame.angleType.shortTitle(), color = Color.White, fontSize = 10.sp, modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color.Black.copy(alpha = 0.65f)).padding(horizontal = 6.dp, vertical = 2.dp)) } }
                item { Box(modifier = Modifier.size(84.dp, 100.dp).clip(RoundedCornerShape(12.dp)).border(1.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f), RoundedCornerShape(12.dp)).clickable { onAddMorePhotos() }, contentAlignment = Alignment.Center) { Column(horizontalAlignment = Alignment.CenterHorizontally) { Icon(Icons.Default.AddAPhoto, null, tint = MaterialTheme.colorScheme.primary); Text("Ещё кадр", fontSize = 11.sp, color = MaterialTheme.colorScheme.primary) } } }
            }
            if (state.isOcrProcessing || state.isAiRecognizing) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            if (state.frames.isNotEmpty()) {
                OutlinedButton(onClick = onAiRecognizeClick, enabled = !state.isAiRecognizing, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
                    Icon(Icons.Default.AutoAwesome, null, modifier = Modifier.size(18.dp)); Spacer(modifier = Modifier.width(8.dp))
                    Text(if (state.isAiRecognizing) "ИИ анализирует прибор по фото..." else "Уточнить вид и данные СИ по фото (ИИ)")
                }
            }
            state.activeRuleWarning?.let { rule -> val bg = if (rule.severity == RuleSeverity.PROHIBITED) Color(0xFFFFEBEE) else Color(0xFFFFF8E1); val fg = if (rule.severity == RuleSeverity.PROHIBITED) Color(0xFFB71C1C) else Color(0xFFE65100); Row(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(bg).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) { Icon(Icons.Default.Warning, null, tint = fg); Column { Text(rule.title, fontWeight = FontWeight.Bold, color = fg, fontSize = 13.sp); Text(rule.description, color = fg, fontSize = 12.sp) } } }
            if (state.detectedQrVriId != null) Surface(color = Color(0xFFE8F5E9), shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) { Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) { Icon(Icons.Default.QrCode2, null, tint = Color(0xFF1B5E20)); Text("Считан QR-код наклейки (VRI: ${state.detectedQrVriId})", color = Color(0xFF1B5E20), fontSize = 13.sp, fontWeight = FontWeight.SemiBold) } }
            Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(value = state.instrumentName, onValueChange = onInstrumentNameChange, label = { Text("Вид СИ (наименование)") }, singleLine = true, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp))
                    OcrDropdownField("Тип / модификация СИ", state.modelType, state.modelCandidates, onModelTypeChange)
                    OcrDropdownField("Заводской номер *", state.serialNumber, state.serialCandidates, onSerialNumberChange, bold = true)
                    if (userRole != UserRole.VIEWER) { OcrDropdownField("Шифр клейма (с фото)", state.stampCode, state.stampCandidates, onStampCodeChange); OutlinedTextField(value = state.locationNote, onValueChange = onLocationNoteChange, label = { Text("Объект / адрес") }, singleLine = true, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) }
                }
            }
            Button(onClick = onVerifyInArshinClick, enabled = (state.serialNumber.isNotBlank() || state.detectedQrVriId != null) && !state.isCheckingArshin, modifier = Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(14.dp)) {
                if (state.isCheckingArshin) { CircularProgressIndicator(modifier = Modifier.size(22.dp), color = MaterialTheme.colorScheme.onPrimary, strokeWidth = 2.5.dp); Spacer(modifier = Modifier.width(10.dp)); Text("Запрос в ФГИС «Аршин»...") } else { Icon(Icons.Default.VerifiedUser, null); Spacer(modifier = Modifier.width(8.dp)); Text("Проверить поверку в «Аршине»", fontWeight = FontWeight.Bold) }
            }
            if (state.multipleMatches.isNotEmpty()) {
                Card(shape = RoundedCornerShape(14.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Найдено ${state.multipleMatches.size} СИ с этим номером. Выберите:", fontWeight = FontWeight.Bold)
                        state.multipleMatches.forEach { doc -> Surface(onClick = { onSelectMultipleCandidate(doc) }, shape = RoundedCornerShape(10.dp)) { Column(modifier = Modifier.fillMaxWidth().padding(10.dp)) { Text("${doc.mitTitle.orEmpty()} (${doc.mitNotation.orEmpty()})", fontWeight = FontWeight.SemiBold); Text("ГРСИ: ${doc.mitNumber ?: "—"} • Поверка: ${doc.verificationDateRaw?.take(10) ?: "—"}", style = MaterialTheme.typography.bodySmall) } } }
                    }
                }
            }
            AnimatedVisibility(visible = state.arshinResult != null || state.statusMessage != null) {
                if (state.arshinResult != null) ArshinResultCard(state.arshinResult, state.verdict, state.stampCode, userRole) { vriId -> context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://fgis.gost.ru/fundmetrology/cm/results/$vriId"))) }
                else if (state.statusMessage != null) Surface(color = if (state.isOfflineQueued) Color(0xFFE3F2FD) else Color(0xFFFFEBEE), shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) { Text(state.statusMessage, color = if (state.isOfflineQueued) Color(0xFF0D47A1) else Color(0xFFB71C1C), modifier = Modifier.padding(14.dp), fontWeight = FontWeight.Medium) }
            }
            Spacer(modifier = Modifier.height(24.dp))
        }
    }
    zoomedFrame?.let { frame -> var scale by remember { mutableFloatStateOf(1f) }; var offset by remember { mutableStateOf(Offset.Zero) }; val ts = rememberTransformableState { z, p, _ -> scale = (scale * z).coerceIn(1f, 5f); offset += p }; Dialog(onDismissRequest = { zoomedFrame = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) { Box(modifier = Modifier.fillMaxSize().background(Color.Black)) { AsyncImage(model = frame.fileUri, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y).transformable(ts)); IconButton(onClick = { zoomedFrame = null }, modifier = Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(16.dp).background(Color.Black.copy(alpha = 0.6f), CircleShape)) { Icon(Icons.Default.Close, null, tint = Color.White) } } } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OcrDropdownField(label: String, value: String, candidates: List<FieldCandidate>, onValueChange: (String) -> Unit, bold: Boolean = false) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded && candidates.isNotEmpty(), onExpandedChange = { expanded = !expanded }) {
        OutlinedTextField(value = value, onValueChange = onValueChange, label = { Text(label) }, singleLine = true, textStyle = if (bold) MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold) else MaterialTheme.typography.bodyLarge, trailingIcon = { if (candidates.isNotEmpty()) IconButton(onClick = { expanded = !expanded }) { Badge { Text("${candidates.size}") } } }, modifier = Modifier.fillMaxWidth().menuAnchor(MenuAnchorType.PrimaryEditable, enabled = true), shape = RoundedCornerShape(12.dp))
        ExposedDropdownMenu(expanded = expanded && candidates.isNotEmpty(), onDismissRequest = { expanded = false }) { candidates.forEach { c -> DropdownMenuItem(text = { Text("${c.value} (${(c.score * 100).toInt()}%)") }, onClick = { onValueChange(c.value); expanded = false }) } }
    }
}

@Composable
private fun ArshinResultCard(result: ArshinResultEntity, verdict: VerificationVerdict, ocrStamp: String, role: UserRole, onOpenBrowser: (String) -> Unit) {
    val df = remember { SimpleDateFormat("dd.MM.yyyy", Locale("ru")) }
    val (bg, fg, title) = when (verdict) { VerificationVerdict.VALID -> Triple(Color(0xFFE8F5E9), Color(0xFF1B5E20), "Поверка действительна"); VerificationVerdict.WARNING -> Triple(Color(0xFFFFF8E1), Color(0xFFE65100), "Поверка есть, есть расхождения"); VerificationVerdict.EXPIRED -> Triple(Color(0xFFFFEBEE), Color(0xFFB71C1C), "Поверка просрочена / непригоден"); VerificationVerdict.UNKNOWN -> Triple(Color(0xFFF5F5F5), Color(0xFF424242), "Статус не определен") }
    Card(shape = RoundedCornerShape(16.dp), border = BorderStroke(1.5.dp, fg.copy(alpha = 0.4f))) {
        Column {
            Box(modifier = Modifier.fillMaxWidth().background(bg).padding(14.dp)) { Text(title, color = fg, fontWeight = FontWeight.Bold, fontSize = 16.sp) }
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Дата поверки: ${if (result.verificationDate > 0) df.format(Date(result.verificationDate)) else "—"}")
                Text("Действительна до: ${result.validUntilDate?.let { df.format(Date(it)) } ?: "—"}")
                Text("Пригодность: ${if (result.isApplicable) "Пригоден" else "Непригоден"}")
                Text("Поверитель: ${result.orgTitle}")
                if (role != UserRole.VIEWER) {
                    val stampMsg = when (result.stampMatchesOcr) { true -> "Шифр клейма: Совпадает (${result.arshinStampCode})"; false -> "Шифр клейма: НЕ СОВПАДАЕТ! Фото: ${ocrStamp.ifBlank { "—" }} / Аршин: ${result.arshinStampCode}"; null -> "Шифр клейма в Аршине: ${result.arshinStampCode ?: "нет данных"}" }
                    Text(stampMsg, fontWeight = FontWeight.Bold, color = if (result.stampMatchesOcr == false) Color(0xFFC62828) else Color.Unspecified)
                }
                OutlinedButton(onClick = { onOpenBrowser(result.vriId) }, modifier = Modifier.fillMaxWidth()) { Text("Открыть в ФГИС «Аршин»"); Spacer(modifier = Modifier.width(6.dp)); Icon(Icons.AutoMirrored.Filled.OpenInNew, null, modifier = Modifier.size(16.dp)) }
            }
        }
    }
}
