package ru.metrolog.scanner.ui.security
import android.content.Intent
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.*
import ru.metrolog.scanner.security.*

@Composable
fun ActivationScreen(licenseManager: DeviceLicenseManager, onActivated: (UserRole) -> Unit) {
    val clipboard = LocalClipboardManager.current; val deviceId = remember { licenseManager.getShortDeviceId() }
    var codeInput by remember { mutableStateOf("") }; var errorText by remember { mutableStateOf<String?>(null) }; var taps by remember { mutableIntStateOf(0) }; var showAdminGen by remember { mutableStateOf(false) }
    Scaffold { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Default.Lock, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(56.dp).clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { taps++; if (taps >= 5) { showAdminGen = true; taps = 0 } })
            Spacer(modifier = Modifier.height(16.dp)); Text("Доступ ограничен", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Spacer(modifier = Modifier.height(8.dp)); Text("Отправьте ID устройства администратору для получения персонального ключа с назначенной ролью.", textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(modifier = Modifier.height(24.dp))
            Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) { Row(modifier = Modifier.padding(16.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) { Column { Text("ID устройства", style = MaterialTheme.typography.labelSmall); Text(deviceId, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp) }; FilledTonalIconButton(onClick = { clipboard.setText(AnnotatedString(deviceId)) }) { Icon(Icons.Default.ContentCopy, null) } } }
            Spacer(modifier = Modifier.height(20.dp))
            OutlinedTextField(value = codeInput, onValueChange = { codeInput = it.uppercase(); errorText = null }, label = { Text("Ключ активации (R-XXXX-XXXX)") }, leadingIcon = { Icon(Icons.Default.Key, null) }, isError = errorText != null, supportingText = errorText?.let { { Text(it) } }, singleLine = true, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp))
            Spacer(modifier = Modifier.height(16.dp))
            Button(onClick = { val role = licenseManager.activateWithCode(codeInput); if (role != null) onActivated(role) else errorText = "Неверный ключ активации" }, enabled = codeInput.trim().length >= 9, modifier = Modifier.fillMaxWidth().height(50.dp), shape = RoundedCornerShape(12.dp)) { Text("Активировать", fontWeight = FontWeight.Bold) }
        }
    }
    if (showAdminGen) AdminKeyGeneratorDialog(licenseManager) { showAdminGen = false }
}

@Composable
fun AdminKeyGeneratorDialog(licenseManager: DeviceLicenseManager, onDismiss: () -> Unit) {
    val clipboard = LocalClipboardManager.current; var targetId by remember { mutableStateOf("") }; var selectedRole by remember { mutableStateOf(UserRole.ENGINEER) }
    var yandexKey by remember { mutableStateOf(licenseManager.getYandexApiKey()) }
    var yandexFolderId by remember { mutableStateOf(licenseManager.getYandexFolderId()) }
    val generated = remember(targetId, selectedRole) { if (targetId.trim().replace("-", "").length == 8) licenseManager.generateCodeForDeviceAndRole(targetId, selectedRole) else "" }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Настройки и выдача доступа", fontWeight = FontWeight.Bold) }, text = {
        Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Yandex Cloud Vision", fontWeight = FontWeight.Bold)
            OutlinedTextField(value = yandexKey, onValueChange = { yandexKey = it; licenseManager.saveYandexApiKey(it) }, label = { Text("Yandex Cloud API-ключ") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = yandexFolderId, onValueChange = { yandexFolderId = it; licenseManager.saveYandexFolderId(it) }, label = { Text("Folder ID") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            HorizontalDivider()
            OutlinedTextField(value = targetId, onValueChange = { targetId = it.uppercase() }, label = { Text("ID устройства (XXXX-XXXX)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            UserRole.entries.forEach { role -> Row(modifier = Modifier.fillMaxWidth().selectable(selected = role == selectedRole, onClick = { selectedRole = role }, role = Role.RadioButton).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) { RadioButton(selected = role == selectedRole, onClick = null); Spacer(modifier = Modifier.width(8.dp)); Column { Text(role.title, fontWeight = FontWeight.Bold, fontSize = 13.sp); Text(role.description, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) } } }
            if (generated.isNotEmpty()) Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) { Row(modifier = Modifier.padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) { Text(generated, fontWeight = FontWeight.Bold, fontSize = 18.sp); IconButton(onClick = { clipboard.setText(AnnotatedString(generated)) }) { Icon(Icons.Default.ContentCopy, null) } } }
        }
    }, confirmButton = { TextButton(onClick = onDismiss) { Text("Сохранить и закрыть") } })
}

@Composable
fun EmailLicenseRequestDialog(licenseManager: DeviceLicenseManager, emailText: String, onDismiss: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    var targetId by remember(emailText) {
        mutableStateOf(Regex("(?i)(?<![0-9A-F])([0-9A-F]{4}-[0-9A-F]{4})(?![0-9A-F])").find(emailText)?.value.orEmpty())
    }
    var selectedRole by remember { mutableStateOf(UserRole.ENGINEER) }
    val normalizedId = targetId.trim().uppercase()
    val generated = remember(normalizedId, selectedRole) {
        if (normalizedId.matches(Regex("[0-9A-F]{4}-[0-9A-F]{4}"))) {
            licenseManager.generateCodeForDeviceAndRole(normalizedId, selectedRole)
        } else {
            ""
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Запрос ключа из письма", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = targetId,
                    onValueChange = { targetId = it.uppercase() },
                    label = { Text("ID устройства (XXXX-XXXX)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                UserRole.entries.forEach { role ->
                    Row(
                        modifier = Modifier.fillMaxWidth().selectable(
                            selected = role == selectedRole,
                            onClick = { selectedRole = role },
                            role = Role.RadioButton
                        ).padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = role == selectedRole, onClick = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Column {
                            Text(role.title, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            Text(role.description, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                if (generated.isNotEmpty()) {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(generated, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                            IconButton(onClick = { clipboard.setText(AnnotatedString(generated)) }) {
                                Icon(Icons.Default.ContentCopy, null)
                            }
                        }
                    }
                } else {
                    Text(
                        "Не найден ID в формате XXXX-XXXX. Введите его вручную.",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = generated.isNotEmpty(),
                onClick = {
                    val sendIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, "Ключ активации устройства")
                        putExtra(Intent.EXTRA_TEXT, "ID устройства: $normalizedId\nКлюч активации: $generated")
                    }
                    context.startActivity(Intent.createChooser(sendIntent, "Переслать ключ"))
                }
            ) { Text("Переслать") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Закрыть") } }
    )
}
