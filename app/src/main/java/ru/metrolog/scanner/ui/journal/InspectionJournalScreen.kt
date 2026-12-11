package ru.metrolog.scanner.ui.journal
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import coil.compose.AsyncImage
import kotlinx.coroutines.launch
import ru.metrolog.scanner.data.local.entity.*
import ru.metrolog.scanner.security.*
import ru.metrolog.scanner.ui.camera.CapturedFrame
import ru.metrolog.scanner.ui.security.AdminKeyGeneratorDialog
import ru.metrolog.scanner.ui.security.EmailLicenseRequestDialog
import ru.metrolog.scanner.util.GalleryPhotoImporter
import java.io.File
import java.text.SimpleDateFormat
import java.util.*
enum class JournalFilter(val title: String) { ALL("Все"), ISSUES("С нарушениями"), OFFLINE_QUEUE("В очереди") }
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InspectionJournalScreen(inspections: List<InspectionFullDetails>, userRole: UserRole, licenseManager: DeviceLicenseManager, onOpenCamera: () -> Unit, onGalleryFramesImported: (List<CapturedFrame>) -> Unit, onOpenInspectionDetails: (Long) -> Unit, onDeleteInspection: (Long) -> Unit, sharedEmailText: String?, onSharedEmailHandled: () -> Unit) {
    val context = LocalContext.current; val scope = rememberCoroutineScope()
    var searchQuery by remember { mutableStateOf("") }; var selectedFilter by remember { mutableStateOf(JournalFilter.ALL) }; var showKeyGenDialog by remember { mutableStateOf(false) }
    val galleryLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris: List<Uri> -> if (uris.isNotEmpty()) scope.launch { val frames = GalleryPhotoImporter.importUrisToFrames(context, uris.take(6)); if (frames.isNotEmpty()) onGalleryFramesImported(frames) } }
    val filtered = remember(inspections, searchQuery, selectedFilter) { inspections.filter { d -> (when (selectedFilter) { JournalFilter.ALL -> true; JournalFilter.ISSUES -> d.item.verdict == VerificationVerdict.EXPIRED || d.item.verdict == VerificationVerdict.WARNING; JournalFilter.OFFLINE_QUEUE -> d.item.syncStatus == ArshinSyncStatus.PENDING_SYNC || d.item.syncStatus == ArshinSyncStatus.DRAFT }) && (searchQuery.isBlank() || d.item.serialNumber.contains(searchQuery, true) || d.item.modelType.contains(searchQuery, true) || d.item.locationNote?.contains(searchQuery, true) == true) } }
    Scaffold(
        topBar = { TopAppBar(title = { Column { Text("МетроКонтроль", fontWeight = FontWeight.Bold); Text("${userRole.title} • Записей: ${inspections.size}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) } }, actions = { if (userRole == UserRole.ADMIN) IconButton(onClick = { showKeyGenDialog = true }) { Icon(Icons.Default.VpnKey, null) } }) },
        bottomBar = { Surface(tonalElevation = 3.dp, shadowElevation = 8.dp) { Row(modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) { OutlinedButton(onClick = { galleryLauncher.launch("image/*") }, modifier = Modifier.weight(0.42f).height(52.dp), shape = RoundedCornerShape(14.dp)) { Icon(Icons.Default.PhotoLibrary, null, modifier = Modifier.size(20.dp)); Spacer(modifier = Modifier.width(6.dp)); Text("Галерея") }; Button(onClick = onOpenCamera, modifier = Modifier.weight(0.58f).height(52.dp), shape = RoundedCornerShape(14.dp)) { Icon(Icons.Default.PhotoCamera, null, modifier = Modifier.size(20.dp)); Spacer(modifier = Modifier.width(8.dp)); Text("Сканировать СИ", fontWeight = FontWeight.Bold) } } } }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            OutlinedTextField(value = searchQuery, onValueChange = { searchQuery = it }, placeholder = { Text("Поиск по зав. №, модели или объекту...") }, leadingIcon = { Icon(Icons.Default.Search, null) }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), shape = RoundedCornerShape(12.dp))
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { items(JournalFilter.entries) { f -> FilterChip(selected = selectedFilter == f, onClick = { selectedFilter = f }, label = { Text(f.title) }) } }
            LazyColumn(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(filtered, key = { it.item.id }) { details ->
                    val item = details.item; val arshin = details.arshinResult; val df = remember { SimpleDateFormat("dd.MM.yyyy", Locale("ru")) }
                    val (color, label) = when { item.syncStatus == ArshinSyncStatus.PENDING_SYNC -> Color(0xFF1565C0) to "В очереди"; item.verdict == VerificationVerdict.VALID -> Color(0xFF2E7D32) to "Годен"; item.verdict == VerificationVerdict.WARNING -> Color(0xFFEF6C00) to "Расхождение"; item.verdict == VerificationVerdict.EXPIRED -> Color(0xFFC62828) to "Просрочен / Нет"; else -> Color(0xFF616161) to "Черновик" }
                    Card(modifier = Modifier.fillMaxWidth().clickable { onOpenInspectionDetails(item.id) }, shape = RoundedCornerShape(14.dp)) {
                        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Box(modifier = Modifier.size(60.dp).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) { val path = details.photos.firstOrNull()?.localFilePath; if (path != null) AsyncImage(model = File(path), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) else Icon(Icons.Default.Speed, null) }
                            Column(modifier = Modifier.weight(1f)) {
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text(item.modelType.ifBlank { "Модель не указана" }, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)); Text(label, color = color, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
                                Text("Зав. № ${item.serialNumber.ifBlank { "—" }}", fontWeight = FontWeight.SemiBold)
                                if (arshin?.validUntilDate != null) Text("Годен до ${df.format(Date(arshin.validUntilDate))}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (userRole != UserRole.VIEWER) IconButton(onClick = { onDeleteInspection(item.id) }) { Icon(Icons.Default.DeleteOutline, null) }
                        }
                    }
                }
            }
        }
    }
    if (showKeyGenDialog) AdminKeyGeneratorDialog(licenseManager = licenseManager, onDismiss = { showKeyGenDialog = false })
    if (sharedEmailText != null) {
        if (userRole == UserRole.ADMIN) {
            EmailLicenseRequestDialog(
                licenseManager = licenseManager,
                emailText = sharedEmailText,
                onDismiss = onSharedEmailHandled
            )
        } else {
            AlertDialog(
                onDismissRequest = onSharedEmailHandled,
                title = { Text("Выдача ключа недоступна") },
                text = { Text("Для генерации ключа активируйте роль администратора.") },
                confirmButton = { TextButton(onClick = onSharedEmailHandled) { Text("Закрыть") } }
            )
        }
    }
}
