package ru.metrolog.scanner.ui.navigation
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton

@Composable
fun AppNavigation(licenseManager: DeviceLicenseManager, inspectionDao: InspectionDao, verifyViewModel: InspectionVerifyViewModel, sharedEmailText: String?, onSharedEmailHandled: () -> Unit) {
    val context = LocalContext.current; val navController = rememberNavController(); val scope = rememberCoroutineScope()
    var currentRole by remember { mutableStateOf(licenseManager.getCurrentRole()) }
    val inspections by inspectionDao.observeAllInspections().collectAsState(initial = emptyList())
    val verifyState by verifyViewModel.uiState.collectAsState()
    val camPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) { verifyViewModel.resetForNewScan(); navController.navigate("camera") } }
    NavHost(navController = navController, startDestination = if (currentRole != null) "journal" else "activation") {
        composable("activation") { ActivationScreen(licenseManager) { role -> currentRole = role; navController.navigate("journal") { popUpTo("activation") { inclusive = true } } } }
        composable("journal") { InspectionJournalScreen(inspections, currentRole ?: UserRole.VIEWER, licenseManager, { if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) { verifyViewModel.resetForNewScan(); navController.navigate("camera") } else camPerm.launch(Manifest.permission.CAMERA) }, { frames -> verifyViewModel.resetForNewScan(); verifyViewModel.onFramesCaptured(frames); navController.navigate("verify") }, { id -> verifyViewModel.loadExistingInspection(id); navController.navigate("verify") }, { id -> scope.launch { inspectionDao.deleteInspectionById(id) } }, sharedEmailText, onSharedEmailHandled) }
        composable("camera") { SerialCameraScreen({ navController.popBackStack() }, { frames -> verifyViewModel.onFramesCaptured(frames); navController.navigate("verify") { popUpTo("camera") { inclusive = true } } }) }
        composable("about") { AboutProgramScreen(onBack = { navController.popBackStack() }) }
        composable("verify") { InspectionVerifyScreen(
                state = verifyState,
                userRole = currentRole ?: UserRole.VIEWER,
                onBack = { navController.popBackStack("journal", inclusive = false) },
                onAddMorePhotos = { navController.navigate("camera") },
                onInstrumentNameChange = verifyViewModel::onInstrumentNameChanged,
                onModelTypeChange = verifyViewModel::onModelTypeChanged,
                onSerialNumberChange = verifyViewModel::onSerialNumberChanged,
                onSelectGrsi = verifyViewModel::onSelectGrsi,
                onAiRecognizeClick = verifyViewModel::recognizeWithAiVision,
                    onVerifyInArshinClick = verifyViewModel::verifyInArshin,
                    onSelectMultipleCandidate = verifyViewModel::onSelectMultipleCandidate,
                    onRequestExportDetails = verifyViewModel::getFullDetailsForExport
            ) }
    }
}
