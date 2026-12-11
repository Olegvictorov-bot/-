package ru.metrolog.scanner.util
import android.content.*
import android.graphics.*
import android.graphics.pdf.PdfDocument
import androidx.core.content.FileProvider
import kotlinx.coroutines.*
import ru.metrolog.scanner.data.local.entity.*
import java.io.*
import java.text.SimpleDateFormat
import java.util.*
object InspectionPdfExporter {
    suspend fun exportAndSharePdf(context: Context, details: InspectionFullDetails) {
        val file = withContext(Dispatchers.IO) { generatePdf(context, details) }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply { type = "application/pdf"; putExtra(Intent.EXTRA_STREAM, uri); putExtra(Intent.EXTRA_SUBJECT, "Лист осмотра СИ № ${details.item.serialNumber}"); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }, "Отправить PDF-отчет").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
    private fun generatePdf(context: Context, details: InspectionFullDetails): File {
        val doc = PdfDocument(); val page = doc.startPage(PdfDocument.PageInfo.Builder(595, 842, 1).create()); val c = page.canvas
        val df = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale("ru")); val sf = SimpleDateFormat("dd.MM.yyyy", Locale("ru"))
        val pTitle = Paint().apply { color = Color.BLACK; textSize = 15f; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) }
        val pSec = Paint().apply { color = Color.DKGRAY; textSize = 12f; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) }
        val pTxt = Paint().apply { color = Color.BLACK; textSize = 11f }; val pLine = Paint().apply { color = Color.LTGRAY; strokeWidth = 1f }
        var y = 48f; val x = 40f
        c.drawText("КАРТОЧКА МЕТРОЛОГИЧЕСКОГО КОНТРОЛЯ СИ", x, y, pTitle); y += 18f
        c.drawText("Сформировано: ${df.format(Date())}", x, y, pTxt); y += 12f; c.drawLine(x, y, 555f, y, pLine); y += 22f
        c.drawText("1. Идентификация средства измерений", x, y, pSec); y += 18f
        val it = details.item; val ar = details.arshinResult
        listOf("Тип / модификация СИ:" to it.modelType.ifBlank { "Не указано" }, "Заводской номер:" to it.serialNumber.ifBlank { "Не указан" }, "Шифр клейма (с фото):" to (it.ocrStampCode ?: "Не распознан"), "Объект / адрес:" to (it.locationNote ?: "Не указано")).forEach { (k, v) -> c.drawText(k, x, y, pTxt); c.drawText(v, 220f, y, pTxt); y += 18f }
        y += 10f; c.drawLine(x, y, 555f, y, pLine); y += 22f; c.drawText("2. Сведения из ФГИС «Аршин»", x, y, pSec); y += 18f
        val vTxt = when (it.verdict) { VerificationVerdict.VALID -> "ГОДЕН (поверка действующая)"; VerificationVerdict.WARNING -> "ВНИМАНИЕ (есть расхождения)"; VerificationVerdict.EXPIRED -> "ПРОСРОЧЕН / НЕПРИГОДЕН / НЕТ В БАЗЕ"; VerificationVerdict.UNKNOWN -> "НЕ ПРОВЕРЕНО" }
        val rows = if (ar != null) listOf("Статус:" to vTxt, "№ в Госреестре:" to (ar.regNumber ?: "—"), "Дата поверки:" to (if (ar.verificationDate > 0) sf.format(Date(ar.verificationDate)) else "Не указана"), "Действительна до:" to (ar.validUntilDate?.let { sf.format(Date(it)) } ?: "Не указано"), "Поверитель:" to ar.orgTitle.take(48), "Клеймо в Аршине:" to (ar.arshinStampCode ?: "—"), "Запись VRI ID:" to ar.vriId) else listOf("Статус:" to vTxt)
        rows.forEach { (k, v) -> c.drawText(k, x, y, pTxt); c.drawText(v, 220f, y, pTxt); y += 18f }
        if (details.photos.isNotEmpty()) { y += 16f; c.drawText("3. Фотофиксация прибора", x, y, pSec); y += 14f; var xOff = x; details.photos.take(3).forEach { ph -> val f = File(ph.localFilePath); if (f.exists()) BitmapFactory.decodeFile(f.absolutePath)?.let { bmp -> val sc = Bitmap.createScaledBitmap(bmp, 160, 200, true); c.drawBitmap(sc, xOff, y, null); sc.recycle(); bmp.recycle(); xOff += 175f } } }
        doc.finishPage(page)
        val dir = File(context.cacheDir, "pdf_reports").apply { mkdirs() }
        val out = File(dir, "Akt_${it.serialNumber.replace(Regex("[^A-Za-zА-Яа-я0-9]"), "_").ifBlank { "SI" }}_${System.currentTimeMillis()}.pdf")
        FileOutputStream(out).use { doc.writeTo(it) }; doc.close(); return out
    }
}
