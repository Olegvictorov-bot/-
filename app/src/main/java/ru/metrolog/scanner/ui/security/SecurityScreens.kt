package ru.metrolog.scanner.ui.security
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.*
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
import androidx.compose.ui.unit.*
import ru.metrolog.scanner.security.*

@Composable
fun ActivationScreen(licenseManager: DeviceLicenseManager, onActivated: (UserRole) -> Unit) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val deviceId = remember { licenseManager.getShortDeviceId() }
    val contactEmail = "oleg_victorov@mail.ru"
    var codeInput by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf<String?>(null) }
    var emailError by remember { mutableStateOf<String?>(null) }
    Scaffold { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 24.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(Icons.Default.Lock, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(56.dp))
            Spacer(modifier = Modifier.height(16.dp))
            Text("Доступ ограничен", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Spacer(modifier = Modifier.height(8.dp))
            Text("Отправьте ID устройства администратору для получения персонального ключа с назначенной ролью.", textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(modifier = Modifier.height(12.dp))
            Text("Для получения ключа отправьте ID устройства на:", textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(contactEmail, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
            Spacer(modifier = Modifier.height(16.dp))
            Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
                Row(modifier = Modifier.padding(16.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column {
                        Text("ID устройства", style = MaterialTheme.typography.labelSmall)
                        Text(deviceId, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
                    }
                    FilledTonalIconButton(onClick = { clipboard.setText(AnnotatedString(deviceId)) }) { Icon(Icons.Default.ContentCopy, null) }
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
            OutlinedButton(
                onClick = {
                    val emailIntent = Intent(Intent.ACTION_SENDTO).apply {
                        data = Uri.fromParts("mailto", contactEmail, null)
                        putExtra(Intent.EXTRA_SUBJECT, "Запрос ключа активации")
                        putExtra(Intent.EXTRA_TEXT, "Здравствуйте! Прошу выдать ключ активации.\nID устройства: $deviceId")
                    }
                    try {
                        context.startActivity(emailIntent)
                        emailError = null
                    } catch (_: ActivityNotFoundException) {
                        emailError = "Не найдено приложение для отправки электронной почты"
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(Icons.Default.Email, null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Написать администратору")
            }
            emailError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            Spacer(modifier = Modifier.height(16.dp))
            OutlinedTextField(value = codeInput, onValueChange = { codeInput = it.uppercase(); errorText = null }, label = { Text("Ключ активации (R-XXXX-XXXX)") }, leadingIcon = { Icon(Icons.Default.Key, null) }, isError = errorText != null, supportingText = errorText?.let { { Text(it) } }, singleLine = true, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp))
            Spacer(modifier = Modifier.height(16.dp))
            Button(onClick = { val role = licenseManager.activateWithCode(codeInput); if (role != null) onActivated(role) else errorText = "Неверный ключ активации" }, enabled = codeInput.trim().length >= 9, modifier = Modifier.fillMaxWidth().height(50.dp), shape = RoundedCornerShape(12.dp)) { Text("Активировать", fontWeight = FontWeight.Bold) }
        }
    }
}

@Composable
fun AdminKeyGeneratorDialog(licenseManager: DeviceLicenseManager, onDismiss: () -> Unit) {
    val clipboard = LocalClipboardManager.current; var targetId by remember { mutableStateOf("") }; var selectedRole by remember { mutableStateOf(UserRole.ENGINEER) }
    var geminiKey by remember { mutableStateOf(licenseManager.getGeminiApiKey()) }
    val generated = remember(targetId, selectedRole) { if (targetId.trim().replace("-", "").length == 8) licenseManager.generateCodeForDeviceAndRole(targetId, selectedRole) else "" }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Настройки и выдача доступа", fontWeight = FontWeight.Bold) }, text = {
        Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(value = geminiKey, onValueChange = { geminiKey = it; licenseManager.saveGeminiApiKey(it) }, label = { Text("Gemini API Key (для ИИ-распознавания фото)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            HorizontalDivider()
            OutlinedTextField(value = targetId, onValueChange = { targetId = it.uppercase() }, label = { Text("ID устройства (XXXX-XXXX)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            UserRole.entries.forEach { role -> Row(modifier = Modifier.fillMaxWidth().selectable(selected = role == selectedRole, onClick = { selectedRole = role }, role = Role.RadioButton).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) { RadioButton(selected = role == selectedRole, onClick = null); Spacer(modifier = Modifier.width(8.dp)); Column { Text(role.title, fontWeight = FontWeight.Bold, fontSize = 13.sp); Text(role.description, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) } } }
            if (generated.isNotEmpty()) Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) { Row(modifier = Modifier.padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) { Text(generated, fontWeight = FontWeight.Bold, fontSize = 18.sp); IconButton(onClick = { clipboard.setText(AnnotatedString(generated)) }) { Icon(Icons.Default.ContentCopy, null) } } }
        }
    }, confirmButton = { TextButton(onClick = onDismiss) { Text("Сохранить и закрыть") } })
}
