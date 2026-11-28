package ru.metrolog.scanner.ui.verify

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ru.metrolog.scanner.R

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutProgramScreen(onBack: () -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("О программе «МетроКонтроль»", fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Card(shape = RoundedCornerShape(16.dp)) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text("Правообладатель: ${stringResource(R.string.author_name)}", fontWeight = FontWeight.Medium)
                    Text(stringResource(R.string.copyright_notice), style = MaterialTheme.typography.bodyMedium)
                }
            }

            Card(shape = RoundedCornerShape(16.dp)) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("Назначение и возможности", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Мобильное приложение «МетроКонтроль» предназначено для метрологического контроля, сверки сведений о поверке средств измерений во ФГИС «Аршин», работы с данными Госреестра (ГРСИ), Описаниями типа и Методиками поверки в соответствии с требованиями законодательства об обеспечении единства измерений (102-ФЗ).",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text("• Съёмка фото СИ и документов, локальное распознавание через ML Kit и уточнение данных по фото с автоподбором модели.", style = MaterialTheme.typography.bodySmall)
                    Text("• Автоподбор номера ГРСИ по году выпуска, проверка срока действия свидетельства и прямой доступ к карточке утверждения типа, ОТ и МП.", style = MaterialTheme.typography.bodySmall)
                    Text("• Анализ истории поверок, выявление расхождений (номер ГРСИ, сокращённый объём, эталоны, пригодность), учёт СИ вне СГРОЕИ и формирование отчётов.", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
