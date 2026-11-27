vm_code = """package ru.metrolog.scanner.ui.verify
import android.net.Uri
import androidx.lifecycle.*
import androidx.work.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import ru.metrolog.scanner.data.local.dao.InspectionDao
import ru.metrolog.scanner.data.local.entity.*
import ru.metrolog.scanner.data.remote.dto.ArshinVriDoc
import ru.metrolog.scanner.data.repository.*
import ru.metrolog.scanner.domain.ocr.*
import ru.metrolog.scanner.domain.rules.*
import ru.metrolog.scanner.security.DeviceLicenseManager
import ru.metrolog.scanner.ui.camera.CapturedFrame
import ru.metrolog.scanner.worker.ArshinSyncWorker
import java.io.File
import java.time.Instant

data class InspectionVerifyUiState(
    val inspectionId: Long? = null, val frames: List<CapturedFrame> = emptyList(),
    val isOcrProcessing: Boolean = false, val isAiRecognizing: Boolean = false,
    val isSearchingGrsi: Boolean = false, val isCheckingArshin: Boolean = false,
    val instrumentName: String = "", val modelType: String = "", val modelCandidates: List<FieldCandidate> = emptyList(),
    val serialNumber: String = "", val serialCandidates: List<FieldCandidate> = emptyList(),
    val manufactureYear: Int? = null,
    val grsiList: List<GrsiRegistryInfo> = emptyList(),
    val selectedGrsi: GrsiRegistryInfo? = null,
    val manualGrsiInput: String = "",
    val detectedQrVriId: String? = null, val activeRuleWarning: InstrumentFieldRule? = null,
    val verdict: VerificationVerdict = VerificationVerdict.UNKNOWN, val arshinResult: ArshinResultEntity? = null,
    val arshinHistory: List<ArshinVriDoc> = emptyList(),
    val multipleMatches: List<ArshinVriDoc> = emptyList(), val statusMessage: String? = null, val isOfflineQueued: Boolean = false
)

class InspectionVerifyViewModel(
    private val ocrProcessor: MlKitOcrProcessor, private val barcodeProcessor: BarcodeScannerProcessor,
    private val fusionEngine: MultiFrameOcrFusionEngine, private val classifier: InstrumentClassifier,
    private val licenseManager: DeviceLicenseManager, private val arshinRepository: ArshinRepository,
    private val inspectionDao: InspectionDao, private val workManager: WorkManager
) : ViewModel() {
    private val _uiState = MutableStateFlow(InspectionVerifyUiState()); val uiState: StateFlow<InspectionVerifyUiState> = _uiState.asStateFlow()
    private val processedOcrCache = mutableMapOf<Long, FrameOcrResult>()
    private var grsiJob: Job? = null

    fun resetForNewScan() { processedOcrCache.clear(); grsiJob?.cancel(); _uiState.value = InspectionVerifyUiState() }

    fun loadExistingInspection(inspectionId: Long) {
        viewModelScope.launch {
            val d = inspectionDao.getInspectionDetailsById(inspectionId) ?: return@launch; processedOcrCache.clear()
            _uiState.value = InspectionVerifyUiState(
                inspectionId = d.item.id, frames = d.photos.map { CapturedFrame(it.id, Uri.fromFile(File(it.localFilePath)), it.localFilePath, it.angleType) },
                instrumentName = d.item.instrumentName, modelType = d.item.modelType, serialNumber = d.item.serialNumber,
                manufactureYear = d.item.manufactureYear,
                manualGrsiInput = d.arshinResult?.regNumber.orEmpty(),
                activeRuleWarning = InstrumentRulesCatalog.evaluateModel(d.item.modelType), verdict = d.item.verdict,
                arshinResult = d.arshinResult, isOfflineQueued = d.item.syncStatus == ArshinSyncStatus.PENDING_SYNC
            )
            if (d.item.modelType.isNotBlank()) triggerGrsiSearch(d.item.modelType, d.item.manufactureYear, d.arshinResult?.regNumber)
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
                var updatedModel = ""
                var updatedYear: Int? = null
                _uiState.update { cur ->
                    val name = if (cur.instrumentName.isBlank() || cur.instrumentName == "Средство измерений") detectedCategory else cur.instrumentName
                    val m = cur.modelType.ifBlank { fused.modelType?.value.orEmpty() }
                    val s = cur.serialNumber.ifBlank { fused.serialNumber?.value.orEmpty() }
                    val yr = cur.manufactureYear ?: fused.manufactureYear
                    updatedModel = m; updatedYear = yr
                    cur.copy(
                        isOcrProcessing = false, instrumentName = name, modelType = m,
                        modelCandidates = listOfNotNull(fused.modelType) + fused.modelAlternatives,
                        serialNumber = s, serialCandidates = listOfNotNull(fused.serialNumber) + fused.serialAlternatives,
                        manufactureYear = yr,
                        detectedQrVriId = qr?.arshinVriId ?: cur.detectedQrVriId, activeRuleWarning = InstrumentRulesCatalog.evaluateModel(m)
                    )
                }
                if (updatedModel.isNotBlank()) triggerGrsiSearch(updatedModel, updatedYear)
                persistDraftToDatabase(combined, allOcr, updatedYear)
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
                    var modelForGrsi = ""
                    var yearForGrsi: Int? = null
                    _uiState.update { cur ->
                        val newModel = ai.modelType ?: cur.modelType
                        val newYear = ai.manufactureYear ?: cur.manufactureYear
                        modelForGrsi = newModel; yearForGrsi = newYear
                        cur.copy(
                            isAiRecognizing = false, instrumentName = ai.instrumentName, modelType = newModel,
                            serialNumber = ai.serialNumber ?: cur.serialNumber,
                            manufactureYear = newYear,
                            activeRuleWarning = InstrumentRulesCatalog.evaluateModel(newModel),
                            statusMessage = "ИИ определил: ${ai.instrumentName}" + (newYear?.let { " ($it г.в.)" } ?: "")
                        )
                    }
                    if (modelForGrsi.isNotBlank()) triggerGrsiSearch(modelForGrsi, yearForGrsi)
                    saveOrUpdateCurrentItem(ArshinSyncStatus.DRAFT)
                } else {
                    _uiState.update { it.copy(isAiRecognizing = false) }
                }
            } catch (e: Exception) {
                _uiState.update { it.
cat << 'EOF' > step2_grsi.py
vm_code = """package ru.metrolog.scanner.ui.verify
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
import ru.metrolog.scanner.security.DeviceLicenseManager
import ru.metrolog.scanner.ui.camera.CapturedFrame
import ru.metrolog.scanner.worker.ArshinSyncWorker
import java.io.File
import java.time.Instant

data class InspectionVerifyUiState(
    val inspectionId: Long? = null, val frames: List<CapturedFrame> = emptyList(),
    val isOcrProcessing: Boolean = false, val isAiRecognizing: Boolean = false,
    val isSearchingGrsi: Boolean = false, val isCheckingArshin: Boolean = false,
    val instrumentName: String = "", val modelType: String = "", val modelCandidates: List<FieldCandidate> = emptyList(),
    val serialNumber: String = "", val serialCandidates: List<FieldCandidate> = emptyList(),
    val manufactureYear: Int? = null,
    val grsiOptions: List<GrsiRegistryInfo> = emptyList(),
    val selectedGrsi: GrsiRegistryInfo? = null,
    val detectedQrVriId: String? = null, val activeRuleWarning: InstrumentFieldRule? = null,
    val verdict: VerificationVerdict = VerificationVerdict.UNKNOWN, val arshinResult: ArshinResultEntity? = null,
    val arshinHistory: List<ArshinVriDoc> = emptyList(),
    val multipleMatches: List<ArshinVriDoc> = emptyList(), val statusMessage: String? = null, val isOfflineQueued: Boolean = false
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
                manufactureYear = d.item.manufactureYear,
                activeRuleWarning = InstrumentRulesCatalog.evaluateModel(d.item.modelType), verdict = d.item.verdict,
                arshinResult = d.arshinResult, isOfflineQueued = d.item.syncStatus == ArshinSyncStatus.PENDING_SYNC
            )
            if (d.item.modelType.isNotBlank()) refreshGrsiList(d.item.modelType, d.item.manufactureYear)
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
                var targetModel = ""
                var targetYear: Int? = null
                _uiState.update { cur ->
                    val name = if (cur.instrumentName.isBlank() || cur.instrumentName == "Средство измерений") detectedCategory else cur.instrumentName
                    val m = cur.modelType.ifBlank { fused.modelType?.value.orEmpty() }
                    val s = cur.serialNumber.ifBlank { fused.serialNumber?.value.orEmpty() }
                    val yr = cur.manufactureYear ?: fused.manufactureYear
                    targetModel = m; targetYear = yr
                    cur.copy(
                        isOcrProcessing = false, instrumentName = name, modelType = m,
                        modelCandidates = listOfNotNull(fused.modelType) + fused.modelAlternatives,
                        serialNumber = s, serialCandidates = listOfNotNull(fused.serialNumber) + fused.serialAlternatives,
                        manufactureYear = yr,
                        detectedQrVriId = qr?.arshinVriId ?: cur.detectedQrVriId, activeRuleWarning = InstrumentRulesCatalog.evaluateModel(m)
                    )
                }
                persistDraftToDatabase(combined, allOcr, targetYear)
                if (targetModel.isNotBlank()) refreshGrsiList(targetModel, targetYear)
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
                    var newModel = ""; var newYear: Int? = null
                    _uiState.update { cur ->
                        newModel = ai.modelType ?: cur.modelType
                        newYear = ai.manufactureYear ?: cur.manufactureYear
                        cur.copy(
                            isAiRecognizing = false, instrumentName = ai.instrumentName, modelType = newModel,
                            serialNumber = ai.serialNumber ?: cur.serialNumber,
                            manufactureYear = newYear,
                            activeRuleWarning = InstrumentRulesCatalog.evaluateModel(newModel),
                            statusMessage = "ИИ определил: ${ai.instrumentName}" + (newYear?.let { " ($it г.в.)" } ?: "")
                        )
                    }
                    saveOrUpdateCurrentItem(ArshinSyncStatus.DRAFT, newYear)
                    if (newModel.isNotBlank()) refreshGrsiList(newModel, newYear)
                } else {
                    _uiState.update { it.copy(isAiRecognizing = false) }
                }
            } catch (e: Exception) {
                _uiState.update { it.copy(isAiRecognizing = false, statusMessage = "Ошибка Vision AI: ${e.localizedMessage}") }
            }
        }
    }

    fun refreshGrsiList(model: String, year: Int? = _uiState.value.manufactureYear) {
        if (model.trim().length < 2) return
        _uiState.update { it.copy(isSearchingGrsi = true) }
        viewModelScope.launch {
            val list = arshinRepository.searchGrsiByModel(model)
            val autoPicked = pickGrsiForYear(list, year)
            _uiState.update { cur ->
                val keepCurrent = cur.selectedGrsi?.takeIf { sel -> list.any { it.regNumber == sel.regNumber } }
                cur.copy(isSearchingGrsi = false, grsiOptions = list, selectedGrsi = autoPicked ?: keepCurrent)
            }
        }
    }

    private fun pickGrsiForYear(list: List<GrsiRegistryInfo>, year: Int?): GrsiRegistryInfo? {
        if (list.isEmpty()) return null
        if (list.size == 1) return list.first()
        if (year == null) return null
        return list.filter { (it.regYear ?: 0) <= year }.maxByOrNull { it.regYear ?: 0 } ?: list.last()
    }

    fun onSelectGrsi(grsi: GrsiRegistryInfo?) = _uiState.update { it.copy(selectedGrsi = grsi) }
    fun onInstrumentNameChanged(v: String) = _uiState.update { it.copy(instrumentName = v) }
    fun onModelTypeChanged(v: String) {
        _uiState.update { it.copy(modelType = v, activeRuleWarning = InstrumentRulesCatalog.evaluateModel(v)) }
        refreshGrsiList(v)
    }
    fun onSerialNumberChanged(v: String) = _uiState.update { it.copy(serialNumber = v) }

    fun verifyInArshin() {
        val state = _uiState.value; if (state.serialNumber.isBlank() && state.detectedQrVriId == null) return
        _uiState.update { it.copy(isCheckingArshin = true, statusMessage = null, multipleMatches = emptyList(), arshinHistory = emptyList(), isOfflineQueued = false) }
        viewModelScope.launch {
            val itemEntity = saveOrUpdateCurrentItem(ArshinSyncStatus.DRAFT, state.manufactureYear)
            if (state.grsiOptions.isEmpty() && state.modelType.isNotBlank()) refreshGrsiList(state.modelType, state.manufactureYear)
            val grsiFilter = _uiState.value.selectedGrsi?.regNumber
            when (val outcome = if (state.detectedQrVriId != null) arshinRepository.verifyByVriIdAndSave(itemEntity, state.detectedQrVriId) else arshinRepository.verifyAndSaveInstrument(itemEntity, grsiFilter)) {
                is ArshinCheckOutcome.FoundHistory -> _uiState.update { it.copy(isCheckingArshin = false, arshinResult = outcome.latestResult, verdict = outcome.verdict, arshinHistory = outcome.allRecords) }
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
        val itemId = _uiState.value.inspectionId ?: return
        val sameModelHistory = _uiState.value.multipleMatches.filter { it.mitNotation == doc.mitNotation && it.serialNumber == doc.serialNumber }
        viewModelScope.launch {
            val res = ArshinResultEntity(inspectionId = itemId, vriId = doc.vriId, regNumber = doc.mitNumber, orgTitle = doc.orgTitle ?: "Не указано", arshinStampCode = doc.resultDocNum ?: doc.stickerNum, verificationDate = doc.verificationDateRaw?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: 0L, validUntilDate = doc.validDateRaw?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }, isApplicable = doc.applicability ?: false, stampMatchesOcr = null)
            val verdict = when { !res.isApplicable -> VerificationVerdict.EXPIRED; res.validUntilDate != null && res.validUntilDate < System.currentTimeMillis() -> VerificationVerdict.EXPIRED; else -> VerificationVerdict.VALID }
            inspectionDao.saveArshinResultAndUpdateItem(itemId, res, ArshinSyncStatus.SYNCED, verdict)
            _uiState.update { it.copy(modelType = doc.mitNotation ?: it.modelType, multipleMatches = emptyList(), arshinResult = res, verdict = verdict, arshinHistory = sameModelHistory.ifEmpty { listOf(doc) }) }
        }
    }

    suspend fun getFullDetailsForExport(): InspectionFullDetails? = _uiState.value.inspectionId?.let { inspectionDao.getInspectionDetailsById(it) }

    private suspend fun persistDraftToDatabase(frames: List<CapturedFrame>, ocrResults: List<FrameOcrResult>, year: Int?) {
        val item = saveOrUpdateCurrentItem(ArshinSyncStatus.DRAFT, year); val ocrMap = ocrResults.associateBy { it.photoId }
        inspectionDao.replacePhotosForInspection(item.id, frames.map { f ->
            val ocr = ocrMap[f.id]
            InspectionPhotoEntity(inspectionId = item.id, localFilePath = f.filePath, angleType = f.angleType, rawOcrText = ocr?.lines?.joinToString("\\n") { it.text }, extractedSerialCandidate = null, extractedStampCandidate = null, confidenceScore = ocr?.lines?.takeIf { it.isNotEmpty() }?.map { it.confidence }?.average()?.toFloat() ?: 0f)
        })
    }

    private suspend fun saveOrUpdateCurrentItem(status: ArshinSyncStatus, year: Int? = null): InspectionItemEntity {
        val s = _uiState.value; val existingId = s.inspectionId
        val entity = InspectionItemEntity(id = existingId ?: 0L, instrumentName = s.instrumentName.ifBlank { "Средство измерений" }, modelType = s.modelType.trim(), serialNumber = s.serialNumber.trim(), manufactureYear = year ?: s.manufactureYear, ocrStampCode = null, locationNote = null, updatedAt = System.currentTimeMillis(), syncStatus = status, verdict = s.verdict)
        val savedId = inspectionDao.upsertInspectionItem(entity); val finalId = if (existingId != null && existingId > 0L) existingId else savedId
        _uiState.update { it.copy(inspectionId = finalId) }; return entity.copy(id = finalId)
    }

    override fun onCleared() { super.onCleared(); ocrProcessor.close(); barcodeProcessor.close(); classifier.close() }
}
"""
assert vm_code.count("{") == vm_code.count("}")
open("app/src/main/java/ru/metrolog/scanner/ui/verify/InspectionVerifyViewModel.kt", "w").write(vm_code)

nav_code = """package ru.metrolog.scanner.ui.navigation
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.navigation.compose.*
import kotlinx.coroutines.launch
import ru.metrolog.scanner.data.local.dao.InspectionDao
import ru.metrolog.scanner.security.*
import ru.metrolog.scanner.ui.camera.SerialCameraScreen
import ru.metrolog.scanner.ui.journal.InspectionJournalScreen
import ru.metrolog.scanner.ui.security.ActivationScreen
import ru.metrolog.scanner.ui.verify.*

@Composable
fun AppNavigation(licenseManager: DeviceLicenseManager, inspectionDao: InspectionDao, verifyViewModel: InspectionVerifyViewModel) {
    val context = LocalContext.current; val navController = rememberNavController(); val scope = rememberCoroutineScope()
    var currentRole by remember { mutableStateOf(licenseManager.getCurrentRole()) }
    val inspections by inspectionDao.observeAllInspections().collectAsState(initial = emptyList())
    val verifyState by verifyViewModel.uiState.collectAsState()
    val camPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) { verifyViewModel.resetForNewScan(); navController.navigate("camera") } }
    NavHost(navController = navController, startDestination = if (currentRole != null) "journal" else "activation") {
        composable("activation") { ActivationScreen(licenseManager) { role -> currentRole = role; navController.navigate("journal") { popUpTo("activation") { inclusive = true } } } }
        composable("journal") { InspectionJournalScreen(inspections, currentRole ?: UserRole.VIEWER, licenseManager, { if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) { verifyViewModel.resetForNewScan(); navController.navigate("camera") } else camPerm.launch(Manifest.permission.CAMERA) }, { frames -> verifyViewModel.resetForNewScan(); verifyViewModel.onFramesCaptured(frames); navController.navigate("verify") }, { id -> verifyViewModel.loadExistingInspection(id); navController.navigate("verify") }, { id -> scope.launch { inspectionDao.deleteInspectionById(id) } }) }
        composable("camera") { SerialCameraScreen({ navController.popBackStack() }, { frames -> verifyViewModel.onFramesCaptured(frames); navController.navigate("verify") { popUpTo("camera") { inclusive = true } } }) }
        composable("verify") { InspectionVerifyScreen(verifyState, currentRole ?: UserRole.VIEWER, { navController.popBackStack("journal", inclusive = false) }, { navController.navigate("camera") }, verifyViewModel::onInstrumentNameChanged, verifyViewModel::onModelTypeChanged, verifyViewModel::onSerialNumberChanged, verifyViewModel::onSelectGrsi, verifyViewModel::recognizeWithAiVision, verifyViewModel::verifyInArshin, verifyViewModel::onSelectMultipleCandidate, verifyViewModel::getFullDetailsForExport) }
    }
}
"""
assert nav_code.count("{") == nav_code.count("}")
open("app/src/main/java/ru/metrolog/scanner/ui/navigation/AppNavigation.kt", "w").write(nav_code)
print("STEP 2A OK")
