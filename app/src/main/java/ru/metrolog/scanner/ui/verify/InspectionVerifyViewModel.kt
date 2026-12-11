package ru.metrolog.scanner.ui.verify
import android.net.Uri
import androidx.lifecycle.*
import androidx.work.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import ru.metrolog.scanner.data.local.dao.InspectionDao
import ru.metrolog.scanner.data.local.entity.*
import ru.metrolog.scanner.data.remote.dto.ArshinVriDoc
import ru.metrolog.scanner.data.repository.*
import ru.metrolog.scanner.domain.ocr.*
import ru.metrolog.scanner.domain.rules.*
import ru.metrolog.scanner.domain.rules.MetrologyAuditEngine
import ru.metrolog.scanner.domain.rules.AuditFinding
import ru.metrolog.scanner.security.DeviceLicenseManager
import ru.metrolog.scanner.ui.camera.CapturedFrame
import ru.metrolog.scanner.worker.ArshinSyncWorker
import java.io.File
import java.time.Instant

data class InspectionVerifyUiState(
    val inspectionId: Long? = null, val frames: List<CapturedFrame> = emptyList(),
    val isAiRecognizing: Boolean = false, val isCheckingArshin: Boolean = false,
    val instrumentName: String = "", val modelType: String = "",
    val serialNumber: String = "", val stampCode: String = "",
    val locationNote: String = "", val detectedQrVriId: String? = null, val activeRuleWarning: InstrumentFieldRule? = null,
    val verdict: VerificationVerdict = VerificationVerdict.UNKNOWN, val arshinResult: ArshinResultEntity? = null,
    val arshinHistory: List<ArshinVriDoc> = emptyList(),
    val auditFindings: List<AuditFinding> = emptyList(),
    val multipleMatches: List<ArshinVriDoc> = emptyList(), val grsiOptions: List<GrsiRegistryInfo> = emptyList(), val selectedGrsi: GrsiRegistryInfo? = null, val detectedYear: Int? = null, val statusMessage: String? = null, val isOfflineQueued: Boolean = false
)

class InspectionVerifyViewModel(
    private val barcodeProcessor: BarcodeScannerProcessor, private val aiRecognizer: InstrumentAiRecognizer,
    private val licenseManager: DeviceLicenseManager, private val arshinRepository: ArshinRepository,
    private val inspectionDao: InspectionDao, private val workManager: WorkManager
) : ViewModel() {
    private val _uiState = MutableStateFlow(InspectionVerifyUiState()); val uiState: StateFlow<InspectionVerifyUiState> = _uiState.asStateFlow()

    fun resetForNewScan() { _uiState.value = InspectionVerifyUiState() }

    fun loadExistingInspection(inspectionId: Long) {
        viewModelScope.launch {
            val d = inspectionDao.getInspectionDetailsById(inspectionId) ?: return@launch
            _uiState.value = InspectionVerifyUiState(
                inspectionId = d.item.id, frames = d.photos.map { CapturedFrame(it.id, Uri.fromFile(File(it.localFilePath)), it.localFilePath, it.angleType) },
                instrumentName = d.item.instrumentName, modelType = d.item.modelType, serialNumber = d.item.serialNumber,
                stampCode = d.item.ocrStampCode.orEmpty(), locationNote = d.item.locationNote.orEmpty(),
                activeRuleWarning = InstrumentRulesCatalog.evaluateModel(d.item.modelType), verdict = d.item.verdict,
                arshinResult = d.arshinResult, detectedYear = d.item.manufactureYear,
                isOfflineQueued = d.item.syncStatus == ArshinSyncStatus.PENDING_SYNC
            )
        }
    }

    fun onFramesCaptured(newFrames: List<CapturedFrame>) {
        if (newFrames.isEmpty()) return
        val combined = (_uiState.value.frames + newFrames).distinctBy { it.id }
        _uiState.update { it.copy(frames = combined, isAiRecognizing = true, statusMessage = null) }
        viewModelScope.launch {
            try {
                val apiKey = licenseManager.getYandexApiKey()
                val folderId = licenseManager.getYandexFolderId()
                val item = saveOrUpdateCurrentItem(ArshinSyncStatus.DRAFT)
                persistPhotoRecords(item.id, combined)
                val qr = runCatching { barcodeProcessor.scanFrames(newFrames) }.getOrNull()
                _uiState.update { it.copy(detectedQrVriId = qr?.arshinVriId ?: it.detectedQrVriId) }
                if (apiKey.isBlank() || folderId.isBlank()) {
                    _uiState.update {
                        it.copy(
                            isAiRecognizing = false,
                            statusMessage = "Укажите API-ключ и Folder ID Yandex Cloud в меню администратора"
                        )
                    }
                    return@launch
                }

                val ai = aiRecognizer.recognize(apiKey, folderId, combined)
                if (ai == null) {
                    _uiState.update { it.copy(isAiRecognizing = false) }
                    return@launch
                }
                val detectedYear = ai.manufactureYear ?: _uiState.value.detectedYear
                _uiState.update { cur ->
                    val model = ai.modelType ?: cur.modelType
                    val name = if (ai.instrumentName == "Средство измерений" && cur.instrumentName.isNotBlank()) {
                        cur.instrumentName
                    } else {
                        ai.instrumentName
                    }
                    cur.copy(
                        isAiRecognizing = false,
                        instrumentName = name,
                        modelType = model,
                        serialNumber = ai.serialNumber ?: cur.serialNumber,
                        stampCode = ai.stampCode ?: cur.stampCode,
                        detectedYear = detectedYear,
                        activeRuleWarning = InstrumentRulesCatalog.evaluateModel(model),
                        statusMessage = "ИИ YandexGPT распознал данные с фото"
                    )
                }
                val model = ai.modelType ?: _uiState.value.modelType
                if (model.isNotBlank()) loadGrsiOptions(model, detectedYear)
                saveOrUpdateCurrentItem(ArshinSyncStatus.DRAFT, detectedYear)
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isAiRecognizing = false,
                        statusMessage = "Ошибка распознавания YandexGPT: ${e.localizedMessage}"
                    )
                }
            }
        }
    }

    fun onSelectGrsi(grsi: GrsiRegistryInfo?) {
        _uiState.update { it.copy(selectedGrsi = grsi) }
    }

    private fun loadGrsiOptions(model: String, year: Int?) {
        viewModelScope.launch {
            val list = arshinRepository.searchGrsiByModel(model)
            val best = list.firstOrNull { g -> year != null && g.regYear != null && g.regYear <= year } ?: list.firstOrNull()
            _uiState.update { cur ->
                cur.copy(
                    detectedYear = year ?: cur.detectedYear,
                    grsiOptions = list,
                    selectedGrsi = cur.selectedGrsi?.takeIf { s -> list.any { it.regNumber == s.regNumber } } ?: best
                )
            }
        }
    }

    private fun ensureGrsiCardByNumber(regNum: String?) {
        val clean = regNum?.trim().orEmpty()
        if (clean.isBlank()) return
        if (_uiState.value.selectedGrsi?.regNumber == clean) return
        viewModelScope.launch {
            val byModel = arshinRepository.searchGrsiByModel(_uiState.value.modelType)
            val found = byModel.firstOrNull { it.regNumber == clean } ?: arshinRepository.searchGrsiByModel(clean).firstOrNull()
            if (found != null) {
                _uiState.update { cur ->
                    val merged = (listOf(found) + cur.grsiOptions).distinctBy { it.regNumber }
                    cur.copy(grsiOptions = merged, selectedGrsi = found)
                }
            }
        }
    }

    fun onInstrumentNameChanged(v: String) = _uiState.update { it.copy(instrumentName = v) }
    fun onModelTypeChanged(v: String) = _uiState.update { it.copy(modelType = v, activeRuleWarning = InstrumentRulesCatalog.evaluateModel(v)) }
    fun onSerialNumberChanged(v: String) = _uiState.update { it.copy(serialNumber = v) }
    fun onStampCodeChanged(v: String) = _uiState.update { it.copy(stampCode = v) }
    fun onLocationNoteChanged(v: String) = _uiState.update { it.copy(locationNote = v) }

    fun verifyInArshin() {
        val state = _uiState.value; if (state.serialNumber.isBlank() && state.detectedQrVriId == null) return
        _uiState.update { it.copy(isCheckingArshin = true, statusMessage = null, multipleMatches = emptyList(), arshinHistory = emptyList(), isOfflineQueued = false) }
        viewModelScope.launch {
            val itemEntity = saveOrUpdateCurrentItem(ArshinSyncStatus.DRAFT)
            when (val outcome = if (state.detectedQrVriId != null) arshinRepository.verifyByVriIdAndSave(itemEntity, state.detectedQrVriId) else arshinRepository.verifyAndSaveInstrument(itemEntity, state.selectedGrsi?.regNumber)) {
                is ArshinCheckOutcome.FoundHistory -> { _uiState.update { it.copy(isCheckingArshin = false, arshinResult = outcome.latestResult, verdict = outcome.verdict, arshinHistory = outcome.allRecords) }; ensureGrsiCardByNumber(outcome.latestResult.regNumber) }
                is ArshinCheckOutcome.FoundMultiple -> _uiState.update { it.copy(isCheckingArshin = false, multipleMatches = outcome.candidates) }
                is ArshinCheckOutcome.NotFound -> _uiState.update { it.copy(isCheckingArshin = false, arshinResult = null, verdict = VerificationVerdict.EXPIRED, statusMessage = "Запись о поверке для данного типа СИ не найдена во ФГИС «Аршин».") }
                is ArshinCheckOutcome.Error -> {
                    workManager.enqueueUniqueWork("arshin_sync_${itemEntity.id}", ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<ArshinSyncWorker>().setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).setInputData(workDataOf(ArshinSyncWorker.KEY_INSPECTION_ID to itemEntity.id)).build())
                    _uiState.update { it.copy(isCheckingArshin = false, isOfflineQueued = true, statusMessage = "Ошибка Аршина: ${outcome.message} (сохранено в очередь)") }
                }
            }
        }
    }

    fun onSelectMultipleCandidate(doc: ArshinVriDoc) {
        val itemId = _uiState.value.inspectionId ?: return; val ocrStamp = _uiState.value.stampCode
        val sameModelHistory = _uiState.value.multipleMatches.filter { it.mitNotation == doc.mitNotation && it.serialNumber == doc.serialNumber }
        viewModelScope.launch {
            val arshinStamp = doc.resultDocNum?.let { Regex("""^[СCИI]-([А-ЯA-Z0-9]{2,4})/""", RegexOption.IGNORE_CASE).find(it)?.groupValues?.getOrNull(1)?.uppercase() }
            val matches = if (ocrStamp.isNotBlank() && arshinStamp != null) ocrStamp.trim().equals(arshinStamp, true) else null
            val res = ArshinResultEntity(inspectionId = itemId, vriId = doc.vriId, regNumber = doc.mitNumber, orgTitle = doc.orgTitle ?: "Не указано", arshinStampCode = arshinStamp ?: doc.stickerNum, verificationDate = doc.verificationDateRaw?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: 0L, validUntilDate = doc.validDateRaw?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }, isApplicable = doc.applicability ?: false, stampMatchesOcr = matches)
            val verdict = when { !res.isApplicable -> VerificationVerdict.EXPIRED; res.validUntilDate != null && res.validUntilDate < System.currentTimeMillis() -> VerificationVerdict.EXPIRED; res.stampMatchesOcr == false -> VerificationVerdict.WARNING; else -> VerificationVerdict.VALID }
            inspectionDao.saveArshinResultAndUpdateItem(itemId, res, ArshinSyncStatus.SYNCED, verdict)
_uiState.update { it.copy(modelType = doc.mitNotation ?: it.modelType, multipleMatches = emptyList(), arshinResult = res, verdict = verdict, arshinHistory = sameModelHistory.ifEmpty { listOf(doc) }) }; ensureGrsiCardByNumber(doc.mitNumber)
        }
    }

    suspend fun getFullDetailsForExport(): InspectionFullDetails? = _uiState.value.inspectionId?.let { inspectionDao.getInspectionDetailsById(it) }

    private suspend fun persistPhotoRecords(inspectionId: Long, frames: List<CapturedFrame>) {
        inspectionDao.replacePhotosForInspection(inspectionId, frames.map { f ->
            InspectionPhotoEntity(inspectionId = inspectionId, localFilePath = f.filePath, angleType = f.angleType, rawOcrText = null, extractedSerialCandidate = null, extractedStampCandidate = null)
        })
    }

    private suspend fun saveOrUpdateCurrentItem(status: ArshinSyncStatus, year: Int? = null): InspectionItemEntity {
        val s = _uiState.value; val existingId = s.inspectionId
        val entity = InspectionItemEntity(id = existingId ?: 0L, instrumentName = s.instrumentName.ifBlank { "Средство измерений" }, modelType = s.modelType.trim(), serialNumber = s.serialNumber.trim(), manufactureYear = year ?: s.detectedYear, ocrStampCode = s.stampCode.trim().ifBlank { null }, locationNote = s.locationNote.trim().ifBlank { null }, updatedAt = System.currentTimeMillis(), syncStatus = status, verdict = s.verdict)
        val savedId = inspectionDao.upsertInspectionItem(entity); val finalId = if (existingId != null && existingId > 0L) existingId else savedId
        _uiState.update { it.copy(inspectionId = finalId) }; return entity.copy(id = finalId)
    }

    override fun onCleared() { super.onCleared(); barcodeProcessor.close() }
}
