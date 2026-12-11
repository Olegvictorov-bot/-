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
    val isOcrProcessing: Boolean = false, val isAiRecognizing: Boolean = false, val isCheckingArshin: Boolean = false,
    val instrumentName: String = "", val modelType: String = "", val modelCandidates: List<FieldCandidate> = emptyList(),
    val serialNumber: String = "", val serialCandidates: List<FieldCandidate> = emptyList(),
    val stampCode: String = "", val stampCandidates: List<FieldCandidate> = emptyList(),
    val locationNote: String = "", val detectedQrVriId: String? = null, val activeRuleWarning: InstrumentFieldRule? = null,
    val verdict: VerificationVerdict = VerificationVerdict.UNKNOWN, val arshinResult: ArshinResultEntity? = null,
    val arshinHistory: List<ArshinVriDoc> = emptyList(),
    val auditFindings: List<AuditFinding> = emptyList(),
    val multipleMatches: List<ArshinVriDoc> = emptyList(), val grsiOptions: List<GrsiRegistryInfo> = emptyList(), val selectedGrsi: GrsiRegistryInfo? = null, val detectedYear: Int? = null, val statusMessage: String? = null, val isOfflineQueued: Boolean = false
)

class InspectionVerifyViewModel(
    private val ocrProcessor: MlKitOcrProcessor, private val barcodeProcessor: BarcodeScannerProcessor,
    private val fusionEngine: MultiFrameOcrFusionEngine, private val classifier: InstrumentClassifier,
    private val licenseManager: DeviceLicenseManager, private val arshinRepository: ArshinRepository,
    private val inspectionDao: InspectionDao, private val workManager: WorkManager
) : ViewModel() {
    private val _uiState = MutableStateFlow(InspectionVerifyUiState()); val uiState: StateFlow<InspectionVerifyUiState> = _uiState.asStateFlow()
    private val processedOcrCache = mutableMapOf<Long, FrameOcrResult>()

    fun resetForNewScan() { processedOcrCache.clear(); _uiState.value = InspectionVerifyUiState() }

    fun loadExistingInspection(inspectionId: Long) {
        viewModelScope.launch {
            val d = inspectionDao.getInspectionDetailsById(inspectionId) ?: return@launch; processedOcrCache.clear()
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
        _uiState.update { it.copy(frames = combined, isOcrProcessing = true, statusMessage = null) }
        viewModelScope.launch {
            try {
                val uncached = combined.filter { it.id !in processedOcrCache }
                val qr = barcodeProcessor.scanFrames(uncached)
                ocrProcessor.processFrames(uncached).forEach { processedOcrCache[it.photoId] = it }
                val allOcr = combined.mapNotNull { processedOcrCache[it.id] }
                val fused = fusionEngine.fuse(allOcr)
                val detectedCategory = classifier.classifyOffline(combined, allOcr.flatMap { f -> f.lines.map { it.text } })
                _uiState.update { cur ->
                    val name = if (cur.instrumentName.isBlank() || cur.instrumentName == "Средство измерений") detectedCategory else cur.instrumentName
                    val m = cur.modelType.ifBlank { fused.modelType?.value.orEmpty() }
                    val s = cur.serialNumber.ifBlank { fused.serialNumber?.value.orEmpty() }
                    val st = cur.stampCode.ifBlank { qr?.stickerNumber ?: fused.stampCode?.value.orEmpty() }
                    cur.copy(
                        isOcrProcessing = false, instrumentName = name, modelType = m,
                        modelCandidates = listOfNotNull(fused.modelType) + fused.modelAlternatives,
                        serialNumber = s, serialCandidates = listOfNotNull(fused.serialNumber) + fused.serialAlternatives,
                        stampCode = st, stampCandidates = listOfNotNull(fused.stampCode) + fused.stampAlternatives,
                        detectedQrVriId = qr?.arshinVriId ?: cur.detectedQrVriId, activeRuleWarning = InstrumentRulesCatalog.evaluateModel(m)
                    )
                }
                val detectedYear = fused.manufactureYear ?: _uiState.value.detectedYear
                persistDraftToDatabase(combined, allOcr, detectedYear)
            if (_uiState.value.modelType.isNotBlank()) loadGrsiOptions(_uiState.value.modelType, detectedYear)
            } catch (e: Exception) {
                _uiState.update { it.copy(isOcrProcessing = false, statusMessage = "Ошибка анализа фото: ${e.localizedMessage}") }
            }
        }
    }

    fun recognizeWithAiVision() {
        val frames = _uiState.value.frames; if (frames.isEmpty()) return
        val apiKey = licenseManager.getGeminiApiKey()
        if (apiKey.isBlank()) {
            _uiState.update { it.copy(statusMessage = "Укажите API-ключ Gemini в меню ключа (верхний правый угол на главном экране)") }
            return
        }
        _uiState.update { it.copy(isAiRecognizing = true, statusMessage = null) }
        viewModelScope.launch {
            try {
                val ai = classifier.recognizeWithGeminiApi(apiKey, frames)
                if (ai != null) {
                    val detectedYear = ai.manufactureYear ?: _uiState.value.detectedYear
                    _uiState.update { cur ->
                        val newModel = ai.modelType ?: cur.modelType
                        val newName = if (ai.instrumentName == "Средство измерений" && cur.instrumentName.isNotBlank()) cur.instrumentName else ai.instrumentName
                        cur.copy(
                            isAiRecognizing = false, instrumentName = newName, modelType = newModel,
                            serialNumber = ai.serialNumber ?: cur.serialNumber,
                            stampCode = ai.stampCode ?: cur.stampCode,
                            detectedYear = detectedYear,
                            activeRuleWarning = InstrumentRulesCatalog.evaluateModel(newModel),
                            statusMessage = "ИИ определил: ${ai.instrumentName}"
                        )
                    }
                    val model = ai.modelType ?: _uiState.value.modelType
                    if (model.isNotBlank()) loadGrsiOptions(model, detectedYear)
                    saveOrUpdateCurrentItem(ArshinSyncStatus.DRAFT, detectedYear)
                } else {
                    _uiState.update { it.copy(isAiRecognizing = false) }
                }
            } catch (e: Exception) {
                _uiState.update { it.copy(isAiRecognizing = false, statusMessage = "Ошибка Vision AI: ${e.localizedMessage}") }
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

    private suspend fun persistDraftToDatabase(frames: List<CapturedFrame>, ocrResults: List<FrameOcrResult>, year: Int?) {
        val item = saveOrUpdateCurrentItem(ArshinSyncStatus.DRAFT, year); val ocrMap = ocrResults.associateBy { it.photoId }
        inspectionDao.replacePhotosForInspection(item.id, frames.map { f ->
            val ocr = ocrMap[f.id]
            InspectionPhotoEntity(inspectionId = item.id, localFilePath = f.filePath, angleType = f.angleType, rawOcrText = ocr?.lines?.joinToString("\n") { it.text }, extractedSerialCandidate = null, extractedStampCandidate = null, confidenceScore = ocr?.lines?.takeIf { it.isNotEmpty() }?.map { it.confidence }?.average()?.toFloat() ?: 0f)
        })
    }

    private suspend fun saveOrUpdateCurrentItem(status: ArshinSyncStatus, year: Int? = null): InspectionItemEntity {
        val s = _uiState.value; val existingId = s.inspectionId
        val entity = InspectionItemEntity(id = existingId ?: 0L, instrumentName = s.instrumentName.ifBlank { "Средство измерений" }, modelType = s.modelType.trim(), serialNumber = s.serialNumber.trim(), manufactureYear = year ?: s.detectedYear, ocrStampCode = s.stampCode.trim().ifBlank { null }, locationNote = s.locationNote.trim().ifBlank { null }, updatedAt = System.currentTimeMillis(), syncStatus = status, verdict = s.verdict)
        val savedId = inspectionDao.upsertInspectionItem(entity); val finalId = if (existingId != null && existingId > 0L) existingId else savedId
        _uiState.update { it.copy(inspectionId = finalId) }; return entity.copy(id = finalId)
    }

    override fun onCleared() { super.onCleared(); ocrProcessor.close(); barcodeProcessor.close(); classifier.close() }
}
