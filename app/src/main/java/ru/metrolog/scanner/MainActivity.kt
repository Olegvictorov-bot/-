package ru.metrolog.scanner
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.*
import androidx.lifecycle.*
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.work.*
import ru.metrolog.scanner.data.local.AppDatabase
import ru.metrolog.scanner.data.remote.ArshinApiService
import ru.metrolog.scanner.data.repository.ArshinRepository
import ru.metrolog.scanner.domain.ocr.*
import ru.metrolog.scanner.security.DeviceLicenseManager
import ru.metrolog.scanner.ui.navigation.AppNavigation
import ru.metrolog.scanner.ui.verify.InspectionVerifyViewModel
import ru.metrolog.scanner.worker.*
import java.util.concurrent.TimeUnit
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState); enableEdgeToEdge()
        val ctx = applicationContext; val dao = AppDatabase.getInstance(ctx).inspectionDao(); val repo = ArshinRepository(ArshinApiService.create(false), dao); val lm = DeviceLicenseManager(ctx); lm.syncGeminiKeyFromRemote()
        if (!WorkManager.isInitialized()) WorkManager.initialize(ctx, Configuration.Builder().setWorkerFactory(MetrologWorkerFactory(dao, repo)).build())
        val wm = WorkManager.getInstance(ctx); wm.enqueueUniquePeriodicWork("storage_cleanup", ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<StorageCleanupWorker>(7, TimeUnit.DAYS).build())
        val factory = object : ViewModelProvider.Factory { @Suppress("UNCHECKED_CAST") override fun <T : ViewModel> create(c: Class<T>): T = InspectionVerifyViewModel(MlKitOcrProcessor(ctx), BarcodeScannerProcessor(ctx), MultiFrameOcrFusionEngine(), InstrumentClassifier(ctx), lm, repo, dao, wm) as T }
        setContent { MaterialTheme { Surface(color = MaterialTheme.colorScheme.background) { AppNavigation(lm, dao, viewModel(factory = factory)) } } }
    }
}
