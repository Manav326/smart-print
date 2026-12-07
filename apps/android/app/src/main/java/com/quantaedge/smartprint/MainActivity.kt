package com.quantaedge.smartprint

import android.content.ClipData
import android.content.ClipDescription
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.Menu
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.text.InputType
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.lifecycle.lifecycleScope
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.documentfile.provider.DocumentFile
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.navigation.NavigationBarView
import com.google.android.material.navigationrail.NavigationRailView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.ConcurrentHashMap
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {
    companion object {
        private const val HOME = 1
        private const val FILES = 2
        private const val SCAN_PRINT = 3
        private const val ACTIVITY = 4
        private const val SWITCH_SHOP = 91
        private const val OPEN_WITH = 92
        private const val MAX_TREE_FILES = 500
        private const val MAX_TREE_DEPTH = 12
        private const val FOLDER_PICKER_ACCEPT = "application/x-smartprint-folder-selection"
        private const val MAX_CUSTOMER_UPLOAD_PREVIEW_BYTES = UploadLimits.MAX_FILE_BYTES
        private const val MAX_CUSTOMER_UPLOAD_PREVIEW_BATCH_BYTES = UploadLimits.MAX_BATCH_BYTES
        private const val OFFLINE_PHOTO_STUDIO_ASSET_HOST = "appassets.androidplatform.net"
        private const val OFFLINE_PHOTO_STUDIO_ASSET_URL = "https://appassets.androidplatform.net/photo-studio-offline.html"
    }

    private lateinit var store: LocalDocumentStore
    private lateinit var idStudioStore: IdStudioStore
    private lateinit var photoStudioStore: PhotoStudioStore
    private lateinit var customerAccountStore: CustomerAccountStore
    private lateinit var customerPrintSessionStore: CustomerPrintSessionStore
    private lateinit var toolbar: MaterialToolbar
    private lateinit var content: FrameLayout
    private lateinit var navigation: NavigationBarView
    private lateinit var bottomNavigationSurface: FrameLayout
    private var shopDisplayName: String? = null
    private var shopLogoUrl: String? = null
    private var shopAccentColor: String? = null
    private lateinit var accountAction: ImageView
    private lateinit var toolbarPageContext: TextView
    private var documentViewer: SmartPrintDocumentViewer? = null
    private var viewingDocument: File? = null
    private var documentViewerReturnToIdStudio = false
    private var privateIdViewerOpen = false
    private var privateIdPreviewCaptureAllowed = false
    private var privateIdViewerTempFile: File? = null
    private val privateIdUploadTempFiles = mutableListOf<File>()
    private val privatePhotoUploadTempFiles = mutableListOf<File>()
    private var idStudioScreenOpen = false
    private var idStudioDraftId: String? = null
    private var idStudioEditingFile: File? = null
    private var pendingIdStudioSide: String? = null
    private var idStudioImportSide: String? = null
    private var idStudioImportFolderPath = ""
    private var idStudioFrontRotation = 0
    private var idStudioBackRotation = 0
    private var idStudioCardWidthMm = IdCardLayoutPolicy.DEFAULT_CARD_WIDTH_MM
    private var idStudioCardHeightMm = IdCardLayoutPolicy.DEFAULT_CARD_HEIGHT_MM
    private var idStudioPreviewMode = "CARD"
    private var idStudioPreviewSide = "front"
    private var idStudioReadOnlyView = false
    private var idStudioReviewBitmap: Bitmap? = null
    private var idStudioReviewScans: Pair<ByteArray, ByteArray>? = null
    private var customerUploadPdfPreviewOpen = false
    private var customerUploadPdfPreviewSensitive = false
    private val customerUploadPdfPreviewSensitiveTokens = ConcurrentHashMap.newKeySet<String>()
    private var pendingCustomerPaymentQrBytes: ByteArray? = null
    private var pendingCustomerPaymentQrReply: JavaScriptReplyProxy? = null
    private val customerUploadPdfPreviews = java.util.concurrent.ConcurrentHashMap<String, File>()
    // Keep provider URIs, not copies of customer PDFs. PdfRenderer consumes a
    // read-only descriptor and only a rendered preview sheet is returned to WebView.
    private val customerUploadPdfPreviewUris = ConcurrentHashMap<String, Uri>()
    // One active sheet render plus one replaceable pending request bounds queue
    // memory when customers rapidly change print settings or PDF pages.
    private val customerPdfPreviewExecutor = ThreadPoolExecutor(
        1, 1, 0L, TimeUnit.MILLISECONDS, LinkedBlockingQueue<Runnable>(1)
    ) { task -> Thread(task, "SmartPrint-customer-pdf-preview").apply { isDaemon = true } }
    private var customerPdfPreviewTask: Future<*>? = null
    @Volatile private var customerPdfPreviewGeneration = 0
    private var currentCustomerPdfPreviewToken: String? = null
    private var webView: WebView? = null
    private var photoStudioAssetLoader: WebViewAssetLoader? = null
    private var folderPath = ""
    private var pickerPath = ""
    private var pickerMode = false
    private var pendingImportDestinationPath = ""
    private var portalUrl: String? = null
    private var portalHost: String? = null
    private var photoStudioOpen = false
    private var photoStudioCaptureAllowed = false
    private var privatePhotoStudioPageOpen = false
    private var photoStudioLoadingOverlay: View? = null
    private var photoStudioLoadFailed = false
    private var webViewWarmupScheduled = false
    private var customerHistoryRefreshing = false
    // Remember which WebView flow opened Android's shared document picker.
    // Photo Studio needs its own source picker and must not return to shop upload.
    private var fileChooserReturnToPhotoStudio = false
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private val pendingLocalNetworkPermissionReplies = mutableListOf<JavaScriptReplyProxy>()
    private var localNetworkPermissionRequestInProgress = false
    private var exportFile: File? = null
    private var exportFolder: File? = null
    private var archiveFiles: List<File> = emptyList()
    private var accountCreateMode = false
    private var googleSignInInProgress = false
    private var editingPdf: File? = null
    private val selectedFilePaths = linkedSetOf<String>()
    private val chooserSelectedFilePaths = linkedSetOf<String>()
    private val chooserSelectedFolderPaths = linkedSetOf<String>()
    private val expandedFolderPaths = linkedSetOf<String>()
    private val chooserPreparationExecutor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "SmartPrint-document-picker").apply { isDaemon = true }
    }
    private val pickerMetadataExecutor = Executors.newFixedThreadPool(2) { task ->
        Thread(task, "SmartPrint-picker-metadata").apply { isDaemon = true }
    }
    private val pickerStudioTitles = ConcurrentHashMap<String, String>()
    private val pickerStudioMetadataAttempted = ConcurrentHashMap.newKeySet<String>()
    private var chooserPreparationGeneration = 0
    private var chooserPreparationTask: Future<*>? = null
    private var pickerPreparingSelection = false
    private var fileChooserAllowsMultiple = false
    private var fileChooserSelectFolders = false
    private var pendingScanNeedsDestination = false
    private var pendingScanDestinationPath = ""
    private var profileVisible = false
    private var profileReturnDestination = HOME
    private var customerAccountDeletionInProgress = false
    private var librarySearchQuery = ""
    private var librarySelectionMode = false
    private var bottomNavigationVisible = true
    private lateinit var bottomNavigationContent: LinearLayout
    private val bottomNavigationItemViews = linkedMapOf<Int, Triple<View, ImageView, TextView>>()
    private var webViewThemeBootstrapInstalled = false

    private lateinit var importFiles: ActivityResultLauncher<Array<String>>
    private lateinit var browsePhoneDocuments: ActivityResultLauncher<Array<String>>
    private lateinit var localNetworkPermissionLauncher: ActivityResultLauncher<String>
    private lateinit var importTree: ActivityResultLauncher<Uri?>
    private lateinit var exportOne: ActivityResultLauncher<String>
    private lateinit var exportTree: ActivityResultLauncher<Uri?>
    private lateinit var exportArchive: ActivityResultLauncher<String>
    private lateinit var saveCustomerPaymentQr: ActivityResultLauncher<String>
    private lateinit var scannerLauncher: ActivityResultLauncher<Intent>
    private lateinit var documentScanLauncher: ActivityResultLauncher<IntentSenderRequest>
    private lateinit var idStudioPhonePhotoPicker: ActivityResultLauncher<Array<String>>

    override fun onCreate(savedInstanceState: Bundle?) {
        // Restore the explicit app preference before AppCompat inflates theme-aware UI.
        SmartPrintThemePreference.apply(this)
        super.onCreate(savedInstanceState)
        photoStudioOpen = savedInstanceState?.getBoolean("photoStudioOpen") ?: false
        photoStudioCaptureAllowed = savedInstanceState?.getBoolean("photoStudioCaptureAllowed") ?: false
        privatePhotoStudioPageOpen = savedInstanceState?.getBoolean("privatePhotoStudioPageOpen") ?: false
        if ((photoStudioOpen || privatePhotoStudioPageOpen) && !photoStudioCaptureAllowed) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (handleBackNavigation()) return

                // Let the activity finish normally when the user is already at the home root.
                // Temporarily disable this callback so the dispatcher can reach its platform fallback.
                isEnabled = false
                try {
                    onBackPressedDispatcher.onBackPressed()
                } finally {
                    isEnabled = true
                }
            }
        })
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val lightSystemBars = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_NO
        window.statusBarColor = getColor(R.color.qp_surface)
        window.navigationBarColor = getColor(R.color.qp_surface)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = lightSystemBars
            isAppearanceLightNavigationBars = lightSystemBars
        }
        store = LocalDocumentStore(filesDir)
        idStudioStore = IdStudioStore(filesDir, cacheDir)
        photoStudioStore = PhotoStudioStore(filesDir, cacheDir)
        idStudioDraftId = savedInstanceState?.getString("idStudioDraftId")
        idStudioEditingFile = savedInstanceState?.getString("idStudioEditingFilePath")
            ?.let { path -> runCatching { File(path).canonicalFile.takeIf(idStudioStore::isPreparedDocument) }.getOrNull() }
        pendingIdStudioSide = savedInstanceState?.getString("pendingIdStudioSide")
        idStudioImportSide = savedInstanceState?.getString("idStudioImportSide")
            ?.takeIf { it == "front" || it == "back" }
        idStudioImportFolderPath = savedInstanceState?.getString("idStudioImportFolderPath").orEmpty()
        idStudioImportFolderPath = runCatching {
            store.pathOf(store.folder(idStudioImportFolderPath))
        }.getOrDefault("")
        idStudioFrontRotation = savedInstanceState?.getInt("idStudioFrontRotation", 0) ?: 0
        idStudioBackRotation = savedInstanceState?.getInt("idStudioBackRotation", 0) ?: 0
        idStudioCardWidthMm = savedInstanceState?.getFloat(
            "idStudioCardWidthMm", IdCardLayoutPolicy.DEFAULT_CARD_WIDTH_MM
        ) ?: IdCardLayoutPolicy.DEFAULT_CARD_WIDTH_MM
        idStudioCardHeightMm = savedInstanceState?.getFloat(
            "idStudioCardHeightMm", IdCardLayoutPolicy.DEFAULT_CARD_HEIGHT_MM
        ) ?: IdCardLayoutPolicy.DEFAULT_CARD_HEIGHT_MM
        idStudioPreviewMode = savedInstanceState?.getString("idStudioPreviewMode")?.takeIf { it == "CARD" || it == "A4" } ?: "CARD"
        idStudioPreviewSide = savedInstanceState?.getString("idStudioPreviewSide")?.takeIf { it == "front" || it == "back" } ?: "front"
        idStudioReadOnlyView = savedInstanceState?.getBoolean("idStudioReadOnlyView") ?: false
        idStudioScreenOpen = savedInstanceState?.getBoolean("idStudioScreenOpen") ?: false
        customerAccountStore = CustomerAccountStore(this)
        customerPrintSessionStore = CustomerPrintSessionStore(this)
        pendingScanNeedsDestination = savedInstanceState?.getBoolean("pendingScanNeedsDestination") ?: false
        pendingScanDestinationPath = savedInstanceState?.getString("pendingScanDestinationPath").orEmpty()
        folderPath = savedInstanceState?.getString("folderPath").orEmpty()
        folderPath = runCatching { store.pathOf(store.folder(folderPath)) }.getOrDefault("")
        pendingImportDestinationPath = savedInstanceState?.getString("pendingImportDestinationPath").orEmpty()
        librarySearchQuery = savedInstanceState?.getString("librarySearchQuery").orEmpty()
        registerFileActions()
        buildLayout()
        showHome()
        val savedShop = getSharedPreferences("smartprint.customer.last-shop", MODE_PRIVATE)
        portalUrl = savedInstanceState?.getString("portalUrl")
            ?: savedShop.getString("portalUrl", null)
        portalHost = savedInstanceState?.getString("portalHost")
            ?: savedShop.getString("portalHost", null)
            ?: portalUrl?.let { Uri.parse(it).host }
        shopDisplayName = savedShop.getString("shopDisplayName", null)
        shopLogoUrl = savedShop.getString("shopLogoUrl", null)
        shopAccentColor = savedShop.getString("shopAccentColor", null)
        portalUrl?.let { url ->
            val view = ensureWebView()
            val webState = savedInstanceState?.getBundle("webViewState")
            val restored = webState?.let { view.restoreState(it) != null } ?: false
            if (!restored) {
                view.loadUrl(url)
            } else if (SmartPrintThemePreference.hasExplicitSelection(this)) {
                view.evaluateJavascript(SmartPrintThemeWebBootstrap.syncFromNativeScript(), null)
            }
        }

        val restoredNavigation = savedInstanceState?.getInt("selectedNavigation", HOME) ?: HOME
        when (restoredNavigation) {
            FILES -> showFiles()
            SCAN_PRINT -> showScanPrint()
            ACTIVITY -> showActivity()
            else -> if (savedInstanceState == null && portalUrl != null) showPrint() else showHome()
        }
        val restoredDocumentPath = savedInstanceState?.getString("viewingDocumentPath")
        if (!restoredDocumentPath.isNullOrBlank()) {
            val restoredDocument = runCatching {
                File(restoredDocumentPath).canonicalFile.also { file ->
                    if (!runCatching { store.pathOf(file) }.isSuccess &&
                        !idStudioStore.isPreparedDocument(file)) error("Document is outside private storage.")
                }
            }.getOrNull()?.takeIf { it.isFile }
            if (restoredDocument != null) {
                folderPath = restoredDocument.parentFile?.let { folder ->
                    runCatching { store.pathOf(folder) }.getOrDefault("")
                }.orEmpty()
                if (idStudioStore.isPreparedDocument(restoredDocument)) showIdStudioHome() else showFiles()
                showDocumentViewer(
                    restoredDocument,
                    savedInstanceState?.getInt("viewerPosition", 0) ?: 0
                )
                val pendingPages = savedInstanceState?.getIntArray("viewerPendingRotationPages") ?: intArrayOf()
                val pendingDegrees = savedInstanceState?.getIntArray("viewerPendingRotationDegrees") ?: intArrayOf()
                if (pendingPages.size == pendingDegrees.size && pendingPages.isNotEmpty()) {
                    documentViewer?.restorePendingRotations(
                        pendingPages.indices.associate { pendingPages[it] to pendingDegrees[it] }
                    )
                }
            }
        } else if (savedInstanceState?.getBoolean("privatePhotoStudioPageOpen") == true) {
            showDedicatedPhotoStudio()
        } else if (savedInstanceState?.getBoolean("idStudioScreenOpen") == true) {
            if (idStudioImportSide != null && idStudioDraftId?.let(idStudioStore::draftExists) == true) {
                showIdStudioMyFilesPicker(idStudioImportSide!!, idStudioImportFolderPath)
            } else if (idStudioReadOnlyView && idStudioEditingFile?.let(idStudioStore::canEditPreparedDocument) == true) {
                showIdStudioReview()
            } else if (idStudioDraftId?.let(idStudioStore::draftExists) == true) {
                showIdStudioBackStep()
            } else {
                showIdStudioHome()
            }
        } else if (savedInstanceState?.getBoolean("profileVisible") == true) {
            profileReturnDestination = savedInstanceState.getInt(
                "profileReturnDestination",
                navigation.selectedItemId
            )
            showProfile()
        }
        handleShareIntent(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("pendingScanNeedsDestination", pendingScanNeedsDestination)
        outState.putString("pendingScanDestinationPath", pendingScanDestinationPath)
        outState.putString("folderPath", folderPath)
        outState.putString("pendingImportDestinationPath", pendingImportDestinationPath)
        outState.putString("librarySearchQuery", librarySearchQuery)
        outState.putInt("selectedNavigation", if (::navigation.isInitialized) navigation.selectedItemId else HOME)
        outState.putBoolean("profileVisible", profileVisible)
        outState.putInt("profileReturnDestination", profileReturnDestination)
        outState.putString("viewingDocumentPath", viewingDocument?.absolutePath?.takeUnless { customerUploadPdfPreviewOpen })
        outState.putInt("viewerPosition", documentViewer?.currentPosition() ?: 0)
        val pendingRotations = documentViewer?.pendingRotationSnapshot().orEmpty()
        outState.putIntArray("viewerPendingRotationPages", pendingRotations.keys.toIntArray())
        outState.putIntArray("viewerPendingRotationDegrees", pendingRotations.values.toIntArray())
        outState.putString("portalUrl", portalUrl)
        outState.putString("portalHost", portalHost)
        outState.putBoolean("photoStudioOpen", photoStudioOpen)
        outState.putBoolean("photoStudioCaptureAllowed", photoStudioCaptureAllowed)
        outState.putBoolean("privatePhotoStudioPageOpen", privatePhotoStudioPageOpen)
        outState.putString("idStudioDraftId", idStudioDraftId)
        outState.putString("idStudioEditingFilePath", idStudioEditingFile?.absolutePath)
        outState.putString("pendingIdStudioSide", pendingIdStudioSide)
        outState.putString("idStudioImportSide", idStudioImportSide)
        outState.putString("idStudioImportFolderPath", idStudioImportFolderPath)
        outState.putInt("idStudioFrontRotation", idStudioFrontRotation)
        outState.putInt("idStudioBackRotation", idStudioBackRotation)
        outState.putFloat("idStudioCardWidthMm", idStudioCardWidthMm)
        outState.putFloat("idStudioCardHeightMm", idStudioCardHeightMm)
        outState.putString("idStudioPreviewMode", idStudioPreviewMode)
        outState.putString("idStudioPreviewSide", idStudioPreviewSide)
        outState.putBoolean("idStudioReadOnlyView", idStudioReadOnlyView)
        outState.putBoolean("idStudioScreenOpen", idStudioScreenOpen)
        webView?.let { view ->
            val webState = Bundle()
            view.saveState(webState)
            outState.putBundle("webViewState", webState)
        }
        super.onSaveInstanceState(outState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
    }

    private fun handleBackNavigation(): Boolean {
        when {
            // The native picker is a child workflow of the page that opened it.
            // Cancel it before dispatching Escape to the underlying studio WebView.
            pickerMode && pickerPath.isNotBlank() -> { pickerPath = parent(pickerPath); refreshLibrary(preserveScroll = false) }
            pickerMode -> cancelPicker()
            photoStudioOpen -> {
                webView?.evaluateJavascript(
                    "document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true, cancelable: true }));",
                    null
                )
            }
            privatePhotoStudioPageOpen -> showHome()
            documentViewer != null -> if (customerUploadPdfPreviewOpen) closeCustomerUploadPdfPreview() else closeDocumentViewer()
            idStudioImportSide != null -> {
                if (idStudioImportFolderPath.isNotBlank()) {
                    showIdStudioMyFilesPicker(idStudioImportSide!!, parent(idStudioImportFolderPath))
                } else {
                    showIdStudioBackStep()
                }
            }
            idStudioScreenOpen -> showIdStudioHome()
            profileVisible -> returnFromProfile()
            editingPdf != null -> showFiles()
            navigation.selectedItemId == SCAN_PRINT && webView?.canGoBack() == true -> webView?.goBack()
            navigation.selectedItemId == FILES && folderPath.isNotEmpty() -> {
                folderPath = parent(folderPath)
                showFiles()
            }
            navigation.selectedItemId == SCAN_PRINT -> showHome()
            navigation.selectedItemId != HOME -> showHome()
            folderPath.isNotEmpty() -> { folderPath = parent(folderPath); showFiles() }
            else -> return false
        }
        return true
    }

    private fun registerFileActions() {
        localNetworkPermissionLauncher = registerForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { granted ->
            completeLocalNetworkPermissionRequest(granted)
        }
        browsePhoneDocuments = registerForActivityResult(
            ActivityResultContracts.OpenMultipleDocuments()
        ) { uris ->
            if (!uris.isNullOrEmpty()) deliverPhoneDocuments(uris)
        }
        idStudioPhonePhotoPicker = registerForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri ->
            val side = pendingIdStudioSide
            pendingIdStudioSide = null
            if (uri == null || side == null) {
                showIdStudioBackStep()
            } else {
                saveIdStudioPhoto(side) { contentResolver.openInputStream(uri) }
            }
        }
        scannerLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) {
                val scanResult = result.data
                val purpose = QrScanPurpose.fromWireValue(
                    scanResult?.getStringExtra(QrScannerActivity.EXTRA_SCAN_PURPOSE)
                )
                handleScannedQr(
                    scanResult?.getStringExtra(QrScannerActivity.EXTRA_RAW_VALUE),
                    purpose
                )
            }
        }
        documentScanLauncher = registerForActivityResult(
            ActivityResultContracts.StartIntentSenderForResult()
        ) { result ->
            if (result.resultCode == RESULT_OK) {
                try {
                    val scan = GmsDocumentScanningResult.fromActivityResultIntent(result.data)
                        ?: error("The scan could not be read.")
                    val idSide = pendingIdStudioSide
                    if (idSide != null) {
                        pendingIdStudioSide = null
                        saveIdStudioScan(scan, idSide)
                    } else if (pendingScanNeedsDestination) showScanDestinationPicker(scan)
                    else saveDocumentScan(scan, pendingScanDestinationPath)
                } catch (e: Exception) {
                    val idSide = pendingIdStudioSide
                    pendingIdStudioSide = null
                    if (idSide != null) {
                        toast("ID photo could not be saved: " + message(e))
                        if (idStudioDraftId?.let(idStudioStore::draftExists) == true) showIdStudioBackStep()
                        else showIdStudioHome()
                    } else {
                        pendingScanNeedsDestination = false
                        pendingScanDestinationPath = ""
                        toast("Could not save the scan: " + message(e))
                    }
                }
            } else {
                val idSide = pendingIdStudioSide
                pendingIdStudioSide = null
                if (idSide != null) {
                    toast("Camera cancelled. Your saved ID photos are unchanged.")
                    if (idStudioDraftId?.let(idStudioStore::draftExists) == true) showIdStudioBackStep()
                    else showIdStudioHome()
                } else {
                    pendingScanNeedsDestination = false
                    pendingScanDestinationPath = ""
                }
            }
        }
        importFiles = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNullOrEmpty()) return@registerForActivityResult
            var ok = 0
            var failed = 0
            uris.forEach { uri ->
                try { importUri(uri, pendingImportDestinationPath); ok++ }
                catch (_: Exception) { failed++ }
            }
            pendingImportDestinationPath = ""
            reportImport(ok, failed)
            refreshLibrary()
        }
        importTree = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri == null) return@registerForActivityResult
            try {
                try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                catch (_: SecurityException) { }
                val tree = DocumentFile.fromTreeUri(this, uri) ?: error("Folder is unavailable.")
                require(tree.isDirectory) { "Select a folder." }
                val counts = intArrayOf(0, 0)
                val completed = importDirectory(
                    tree, if (pickerMode) pickerPath else folderPath, 0, counts,
                    FolderTransferBudget(MAX_TREE_FILES, MAX_TREE_DEPTH)
                )
                if (!completed) counts[1]++
                reportImport(counts[0], counts[1])
            } catch (e: Exception) { toast("Folder import failed: ${message(e)}") }
            refreshLibrary()
        }
        saveCustomerPaymentQr = registerForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri ->
            val bytes = pendingCustomerPaymentQrBytes
            val reply = pendingCustomerPaymentQrReply
            pendingCustomerPaymentQrBytes = null
            pendingCustomerPaymentQrReply = null
            if (bytes == null) return@registerForActivityResult
            if (uri == null) {
                bytes.fill(0)
                reply?.postMessage("CUSTOMER_PAYMENT_QR_CANCELLED|")
                return@registerForActivityResult
            }
            try {
                val output = contentResolver.openOutputStream(uri, "w")
                    ?: error("The selected destination is unavailable.")
                output.use { it.write(bytes) }
                toast("Payment QR saved to your device.")
                reply?.postMessage("CUSTOMER_PAYMENT_QR_SAVED|")
            } catch (error: Exception) {
                toast("QR save failed: " + message(error))
                reply?.postMessage("CUSTOMER_PAYMENT_QR_FAILED|" + message(error))
            } finally {
                bytes.fill(0)
            }
        }
        exportOne = registerForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
            val source = exportFile
            exportFile = null
            if (uri == null || source == null) return@registerForActivityResult
            try {
                val output = contentResolver.openOutputStream(uri, "w") ?: error("Destination unavailable.")
                output.use { out -> FileInputStream(source).use { it.copyTo(out) } }
                toast("Exported ${source.name}")
            } catch (e: Exception) { toast("Export failed: ${message(e)}") }
        }
        exportTree = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            val source = exportFolder
            exportFolder = null
            if (uri == null || source == null) {
                if (source?.parentFile?.canonicalPath == cacheDir.canonicalPath) source.deleteRecursively()
                return@registerForActivityResult
            }
            try {
                val destination = DocumentFile.fromTreeUri(this, uri) ?: error("Destination unavailable.")
                require(destination.isDirectory) { "Select a destination folder." }
                val count = intArrayOf(0)
                val complete = copyFolder(
                    source, destination, 0, count, FolderTransferBudget(MAX_TREE_FILES, MAX_TREE_DEPTH)
                )
                toast(
                    if (complete) "Exported ${count[0]} file(s)."
                    else "Exported ${count[0]} file(s); remaining items skipped at the safe folder-transfer limit."
                )
            } catch (e: Exception) { toast("Folder export failed: ${message(e)}") }
            finally {
                if (source.parentFile?.canonicalPath == cacheDir.canonicalPath) source.deleteRecursively()
            }
        }
        exportArchive = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
            val files = archiveFiles
            archiveFiles = emptyList()
            if (uri == null || files.isEmpty()) return@registerForActivityResult
            try {
                val output = contentResolver.openOutputStream(uri, "w") ?: error("Destination unavailable.")
                ZipOutputStream(output.buffered()).use { zip ->
                    files.forEach { source ->
                        require(source.isFile && source.exists()) { "${source.name} is no longer available." }
                        val relativePath = store.pathOf(source).replace("\\", "/")
                        zip.putNextEntry(ZipEntry(relativePath))
                        FileInputStream(source).use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
                }
                toast("Exported ${files.size} file(s) as a ZIP archive.")
            } catch (e: Exception) { toast("ZIP export failed: ${message(e)}") }
        }
    }

    override fun onDestroy() {
        cancelActiveChooserPreparation()
        cancelCustomerPdfPreviewRender()
        customerPdfPreviewExecutor.shutdownNow()
        chooserPreparationExecutor.shutdownNow()
        pickerMetadataExecutor.shutdownNow()
        releaseIdStudioReviewBitmap()
        documentViewer?.dispose()
        documentViewer = null
        privateIdViewerTempFile?.let(idStudioStore::releaseTransientFile)
        privateIdViewerTempFile = null
        if (!isChangingConfigurations) releaseStudioUploadFiles()
        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        super.onDestroy()
    }

    private fun completeLocalNetworkPermissionRequest(granted: Boolean) {
        localNetworkPermissionRequestInProgress = false
        val response = if (granted) "localNetworkAccess:granted" else "localNetworkAccess:denied"
        val replies = pendingLocalNetworkPermissionReplies.toList()
        pendingLocalNetworkPermissionReplies.clear()
        replies.forEach { reply ->
            runCatching { reply.postMessage(response) }
        }
    }

    private fun requestLocalNetworkAccess(replyProxy: JavaScriptReplyProxy) {
        val permission = LocalNetworkPermissionPolicy.permissionForDevice(
            Build.VERSION.SDK_INT,
            applicationInfo.targetSdkVersion
        )
        if (permission == null) {
            replyProxy.postMessage("localNetworkAccess:not_required")
            return
        }
        if (checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) {
            replyProxy.postMessage("localNetworkAccess:granted")
            return
        }

        pendingLocalNetworkPermissionReplies.add(replyProxy)
        if (localNetworkPermissionRequestInProgress) return
        localNetworkPermissionRequestInProgress = true

        val preferences = getSharedPreferences("smartprint.local-network", MODE_PRIVATE)
        val requestedBefore = preferences.getBoolean("nearbyWifiPermissionRequested", false)
        val shouldExplain = shouldShowRequestPermissionRationale(permission)
        if (requestedBefore && !shouldExplain) {
            // Android no longer offers the runtime prompt after repeated denial. The
            // customer can grant Nearby devices from this app's Android settings.
            completeLocalNetworkPermissionRequest(false)
            return
        }

        val launchPermissionRequest = {
            preferences.edit().putBoolean("nearbyWifiPermissionRequested", true).apply()
            localNetworkPermissionLauncher.launch(permission)
        }
        if (!requestedBefore || shouldExplain) {
            AlertDialog.Builder(this)
                .setTitle(AndroidCustomerLocale.translate(this@MainActivity, "Connect to shop Wi-Fi"))
                .setMessage(AndroidCustomerLocale.translate(this@MainActivity, "Allow SmartPrint to check the shop computer and send selected documents directly over the shop Wi-Fi. Cloud-assisted upload remains available."))
                .setPositiveButton(AndroidCustomerLocale.translate(this@MainActivity, "Continue")) { _, _ -> launchPermissionRequest() }
                .setNegativeButton(AndroidCustomerLocale.translate(this@MainActivity, "Not now")) { _, _ -> completeLocalNetworkPermissionRequest(false) }
                .setOnCancelListener { completeLocalNetworkPermissionRequest(false) }
                .show()
        } else {
            launchPermissionRequest()
        }
    }

    private fun buildLayout() {
        window.statusBarColor = getColor(R.color.qp_surface)
        window.navigationBarColor = getColor(R.color.qp_surface)
        val root = FrameLayout(this).apply {
            id = R.id.smartprint_native_root
            clipChildren = false
            clipToPadding = false
            setBackgroundColor(getColor(R.color.qp_surface))
        }

        content = FrameLayout(this).apply {
            clipToPadding = false
            setPadding(0, dp(64), 0, dp(76))
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
        }
        root.addView(content, FrameLayout.LayoutParams(-1, -1))

        toolbar = MaterialToolbar(this).apply {
            title = ""
            subtitle = ""
            contentDescription = AndroidCustomerLocale.translate(this@MainActivity, "SmartPrint by QuantaEdge")
            setTitleTextColor(getColor(R.color.qp_text))
            setSubtitleTextColor(getColor(R.color.qp_muted))
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            elevation = 0f
            val brandRow = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                contentDescription = AndroidCustomerLocale.translate(this@MainActivity, "SmartPrint by QuantaEdge")
            }
            val logo = ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.ic_launcher_foreground)
                background = getDrawable(R.drawable.ic_launcher_background)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                setPadding(dp(7), dp(7), dp(7), dp(7))
                contentDescription = null
            }
            brandRow.addView(logo, LinearLayout.LayoutParams(dp(38), dp(38)))
            val brandCopy = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(9), 0, 0, 0)
            }
            brandCopy.addView(TextView(this@MainActivity).apply {
                val name = android.text.SpannableString("SmartPrint")
                name.setSpan(android.text.style.ForegroundColorSpan(getColor(R.color.qp_text)), 0, 5, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                name.setSpan(android.text.style.ForegroundColorSpan(getColor(R.color.qp_primary)), 5, 10, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                name.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, 10, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                text = name
                textSize = 16f
                includeFontPadding = false
                contentDescription = AndroidCustomerLocale.translate(this@MainActivity, "SmartPrint")
            })
            val brandMeta = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(4), 0, 0)
            }
            brandMeta.addView(TextView(this@MainActivity).apply {
                text = AndroidCustomerLocale.translate(this@MainActivity, "by")
                textSize = 9f
                setTextColor(getColor(R.color.qp_muted))
                includeFontPadding = false
            }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(4) })
            brandMeta.addView(TextView(this@MainActivity).apply {
                val isDarkTheme = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                    android.content.res.Configuration.UI_MODE_NIGHT_YES
                val parentName = android.text.SpannableString("QuantaEdge")
                parentName.setSpan(android.text.style.ForegroundColorSpan(getColor(R.color.qp_parent_navy)), 0, 6, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                parentName.setSpan(android.text.style.ForegroundColorSpan(getColor(R.color.qp_parent_orange)), 6, 10, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                parentName.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, 10, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                // Preserve each official parent-brand colour. A fine text halo, not a
                // background capsule, keeps the navy/orange letters visible per theme.
                val outlineColor = if (isDarkTheme) R.color.qp_parent_navy_outline else R.color.qp_parent_orange_outline
                val outlineRange = if (isDarkTheme) 0..5 else 6..9
                parentName.setSpan(object : android.text.style.CharacterStyle() {
                    override fun updateDrawState(tp: android.text.TextPaint) {
                        tp.setShadowLayer(dp(1).toFloat(), 0f, 0f, getColor(outlineColor))
                    }
                }, outlineRange.first, outlineRange.last + 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                text = parentName
                textSize = 10f
                includeFontPadding = false
                contentDescription = AndroidCustomerLocale.translate(this@MainActivity, "QuantaEdge")
            }, LinearLayout.LayoutParams(-2, -2))
            toolbarPageContext = TextView(this@MainActivity).apply {
                tag = "smartprint-toolbar-page"
                textSize = 9f
                setTextColor(getColor(R.color.qp_muted))
                includeFontPadding = false
                setPadding(dp(7), 0, 0, 0)
            }
            brandMeta.addView(toolbarPageContext, LinearLayout.LayoutParams(-2, -2))
            brandCopy.addView(brandMeta)
            brandRow.addView(brandCopy, LinearLayout.LayoutParams(-2, -2))
            addView(brandRow, androidx.appcompat.widget.Toolbar.LayoutParams(
                -2, dp(48), Gravity.START or Gravity.CENTER_VERTICAL
            ))

            menu.add(Menu.NONE, SWITCH_SHOP, Menu.NONE, "Manage connected shop").apply {
                setIcon(android.R.drawable.ic_menu_manage)
                setContentDescription("Manage connected shop")
                setTooltipText("Open, switch or disconnect this shop")
                setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_NEVER)
                isVisible = false
                setOnMenuItemClickListener { showShopManager(); true }
            }
            menu.add(Menu.NONE, OPEN_WITH, Menu.NONE, "Open with another app").apply {
                setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_NEVER)
                isVisible = false
                setOnMenuItemClickListener {
                    val file = viewingDocument
                    val reader = documentViewer
                    if (file != null && reader != null) {
                        reader.requestExit {
                            openDocumentExternally(file)
                            finishCloseDocumentViewer(reader)
                        }
                    } else {
                        file?.let(::openDocumentExternally)
                    }
                    true
                }
            }
            accountAction = ImageView(this@MainActivity).apply {
                contentDescription = AndroidCustomerLocale.translate(this@MainActivity, "Account")
                setImageResource(R.drawable.ic_account)
                imageTintList = ColorStateList.valueOf(this@MainActivity.getColor(R.color.qp_text))
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                setPadding(dp(12), dp(12), dp(12), dp(12))
                val selectableBackground = android.util.TypedValue()
                if (this@MainActivity.theme.resolveAttribute(
                        android.R.attr.selectableItemBackgroundBorderless,
                        selectableBackground,
                        true
                    )
                ) setBackgroundResource(selectableBackground.resourceId)
                isClickable = true
                isFocusable = true
                setOnClickListener { showProfile() }
            }
            addView(accountAction, androidx.appcompat.widget.Toolbar.LayoutParams(
                dp(44), dp(44), Gravity.END or Gravity.CENTER_VERTICAL
            ))
        }

        val topBarSurface = FrameLayout(this).apply {
            setBackgroundColor(getColor(R.color.qp_card))
            elevation = dp(2).toFloat()
            addView(toolbar, FrameLayout.LayoutParams(-1, dp(56), Gravity.BOTTOM))
        }
        root.addView(topBarSurface, FrameLayout.LayoutParams(-1, dp(64), Gravity.TOP))

        val useRail = ResponsiveLayoutPolicy.useNavigationRail(resources.configuration.orientation)
        navigation = createNavigation(useRail, resources.configuration)
        if (!useRail) createBottomNavigationContent(resources.configuration.screenWidthDp)
        bottomNavigationSurface = FrameLayout(this).apply {
            setBackgroundColor(getColor(R.color.qp_card))
            elevation = dp(4).toFloat()
            if (!useRail) addView(bottomNavigationContent, FrameLayout.LayoutParams(-1, dp(66), Gravity.BOTTOM))
        }
        if (useRail) {
            root.addView(navigation, FrameLayout.LayoutParams(dp(80), -1, Gravity.START or Gravity.TOP).apply {
                topMargin = dp(64)
            })
        } else {
            root.addView(bottomNavigationSurface, FrameLayout.LayoutParams(-1, dp(76), Gravity.BOTTOM))
        }

        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        setContentView(root)
        ViewCompat.requestApplyInsets(root)
    }

    private fun createNavigation(
        useRail: Boolean,
        configuration: Configuration,
        selectedItemId: Int = HOME
    ): NavigationBarView {
        val created = if (useRail) NavigationRailView(this) else BottomNavigationView(this)
        created.apply {
            menu.add(Menu.NONE, HOME, 0, AndroidCustomerLocale.translate(this@MainActivity, "Home")).apply {
                setIcon(R.drawable.ic_nav_home)
                setContentDescription(AndroidCustomerLocale.translate(this@MainActivity, "Home"))
            }
            menu.add(Menu.NONE, FILES, 1, AndroidCustomerLocale.translate(this@MainActivity, "Files")).apply {
                setIcon(R.drawable.ic_nav_files)
                setContentDescription(AndroidCustomerLocale.translate(this@MainActivity, "My Files"))
            }
            menu.add(Menu.NONE, SCAN_PRINT, 2, AndroidCustomerLocale.translate(this@MainActivity, "Print")).apply {
                setIcon(R.drawable.ic_nav_scan_print)
                setContentDescription(AndroidCustomerLocale.translate(this@MainActivity, "Print at a shop"))
            }
            menu.add(Menu.NONE, ACTIVITY, 3, AndroidCustomerLocale.translate(this@MainActivity, "Activity")).apply {
                setIcon(R.drawable.ic_nav_activity)
                setContentDescription(AndroidCustomerLocale.translate(this@MainActivity, "Activity"))
            }
            labelVisibilityMode = if (
                useRail || ResponsiveLayoutPolicy.showLabelsOnAllBottomItems(configuration.screenWidthDp)
            ) NavigationBarView.LABEL_VISIBILITY_LABELED
            else NavigationBarView.LABEL_VISIBILITY_SELECTED
            (this as? BottomNavigationView)?.setItemHorizontalTranslationEnabled(false)
            setItemTextAppearanceActive(R.style.TextAppearance_SmartPrint_Navigation)
            setItemTextAppearanceInactive(R.style.TextAppearance_SmartPrint_Navigation)
            itemIconSize = dp(21)
            setItemPaddingTop(dp(4))
            setItemPaddingBottom(dp(4))
            minimumHeight = dp(if (useRail) 80 else 64)
            backgroundTintList = ColorStateList.valueOf(android.graphics.Color.TRANSPARENT)
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            itemIconTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(getColor(R.color.qp_primary), getColor(R.color.qp_muted))
            )
            itemTextColor = itemIconTintList
            itemRippleColor = ColorStateList.valueOf(getColor(R.color.qp_soft))
            elevation = 0f
            setOnItemSelectedListener { item ->
                when (item.itemId) {
                    HOME -> { showHome(); true }
                    FILES -> { showFiles(); true }
                    SCAN_PRINT -> { showScanPrint(); true }
                    ACTIVITY -> { showActivity(); true }
                    else -> false
                }
            }
            menu.findItem(selectedItemId)?.isChecked = true
        }
        return created
    }

    private fun createBottomNavigationContent(screenWidthDp: Int) {
        bottomNavigationContent = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(4), 0, dp(4), 0)
            clipChildren = false
            clipToPadding = false
        }
        bottomNavigationItemViews.clear()
        addBottomNavigationItem(HOME, "Home", "Home", R.drawable.ic_nav_home)
        addBottomNavigationItem(FILES, "Files", "My Files", R.drawable.ic_nav_files)
        addBottomNavigationItem(SCAN_PRINT, "Print", "Print at a shop", R.drawable.ic_nav_scan_print)
        addBottomNavigationItem(ACTIVITY, "Activity", "Activity", R.drawable.ic_nav_activity)
        updateBottomNavigationSelection(navigation.selectedItemId, screenWidthDp)
    }

    private fun applyResponsiveNavigation(configuration: Configuration) {
        if (!::navigation.isInitialized || !::content.isInitialized || !::bottomNavigationSurface.isInitialized) return

        val useRail = ResponsiveLayoutPolicy.useNavigationRail(configuration.orientation)
        val currentlyUsesRail = navigation is NavigationRailView
        if (useRail != currentlyUsesRail) {
            val root = findViewById<ViewGroup>(R.id.smartprint_native_root) ?: return
            val selectedItemId = navigation.selectedItemId.takeIf {
                navigation.menu.findItem(it) != null
            } ?: HOME

            root.removeView(navigation)
            root.removeView(bottomNavigationSurface)
            bottomNavigationSurface.removeAllViews()
            bottomNavigationItemViews.clear()

            navigation = createNavigation(useRail, configuration, selectedItemId)
            if (useRail) {
                root.addView(
                    navigation,
                    FrameLayout.LayoutParams(dp(80), -1, Gravity.START or Gravity.TOP).apply {
                        topMargin = dp(64)
                    }
                )
            } else {
                createBottomNavigationContent(configuration.screenWidthDp)
                bottomNavigationSurface.addView(
                    bottomNavigationContent,
                    FrameLayout.LayoutParams(-1, dp(66), Gravity.BOTTOM)
                )
                root.addView(bottomNavigationSurface, FrameLayout.LayoutParams(-1, dp(76), Gravity.BOTTOM))
            }
            setBottomNavigationVisible(bottomNavigationVisible)
            return
        }

        navigation.labelVisibilityMode = if (
            useRail || ResponsiveLayoutPolicy.showLabelsOnAllBottomItems(configuration.screenWidthDp)
        ) NavigationBarView.LABEL_VISIBILITY_LABELED
        else NavigationBarView.LABEL_VISIBILITY_SELECTED
        if (!useRail) updateBottomNavigationSelection(navigation.selectedItemId, configuration.screenWidthDp)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Keep the current Activity, WebView, DOM, form values and native screen alive.
        // Only swap the responsive navigation chrome when the orientation class changes.
        applyResponsiveNavigation(newConfig)
    }

    private fun addBottomNavigationItem(destinationId: Int, label: String, description: String, iconResource: Int) {
        val item = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(11), 0, dp(11), 0)
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            id = when (destinationId) {
                HOME -> R.id.smartprint_nav_home
                FILES -> R.id.smartprint_nav_files
                else -> View.NO_ID
            }
            contentDescription = description
            isClickable = true
            isFocusable = true
            val selectable = android.util.TypedValue()
            if (this@MainActivity.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, selectable, true)) {
                foreground = this@MainActivity.getDrawable(selectable.resourceId)
            }
            setOnClickListener { navigation.selectedItemId = destinationId }
        }
        val icon = ImageView(this).apply {
            setImageResource(iconResource)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
        }
        val title = TextView(this).apply {
            text = label
            textSize = 11f
            includeFontPadding = false
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(dp(7), 0, 0, 0)
            maxLines = 1
        }
        item.addView(icon, LinearLayout.LayoutParams(dp(21), dp(21)))
        item.addView(title, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        bottomNavigationItemViews[destinationId] = Triple(item, icon, title)
        bottomNavigationContent.addView(item, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(52)))
    }

    private fun updateBottomNavigationSelection(
        selectedId: Int,
        screenWidthDp: Int = resources.configuration.screenWidthDp
    ) {
        if (!::bottomNavigationContent.isInitialized) return
        val showEveryLabel = ResponsiveLayoutPolicy.showLabelsOnAllBottomItems(screenWidthDp)
        bottomNavigationItemViews.forEach { (id, views) ->
            val (item, icon, title) = views
            val selected = id == selectedId
            item.isSelected = selected
            item.background = if (selected) roundedDrawable(getColor(R.color.qp_soft), dp(16))
                else android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT)
            icon.imageTintList = ColorStateList.valueOf(getColor(if (selected) R.color.qp_primary else R.color.qp_muted))
            title.visibility = if (showEveryLabel || selected) View.VISIBLE else View.GONE
            title.setTextColor(getColor(if (selected) R.color.qp_primary else R.color.qp_muted))
        }
    }

    private fun setToolbarPage(title: String) {
        if (::toolbarPageContext.isInitialized) {
            toolbarPageContext.text = "·  " + AndroidCustomerLocale.translate(this, title).trim().uppercase(Locale.ROOT)
        }
    }

    private fun setToolbarBackAction(description: String, action: () -> Unit) {
        toolbar.navigationIcon = getDrawable(R.drawable.ic_arrow_back)
        toolbar.setNavigationIconTint(getColor(R.color.qp_text))
        toolbar.navigationContentDescription = AndroidCustomerLocale.translate(this, description)
        toolbar.setNavigationOnClickListener { action() }
    }

    private fun clearLibrarySelection() {
        librarySelectionMode = false
        selectedFilePaths.clear()
    }

    private fun setBottomNavigationVisible(visible: Boolean) {
        bottomNavigationVisible = visible
        val visibility = if (visible) View.VISIBLE else View.GONE
        val rail = navigation is NavigationRailView
        navigation.visibility = if (rail) visibility else View.GONE
        if (::bottomNavigationContent.isInitialized) bottomNavigationContent.visibility = if (visible && !rail) View.VISIBLE else View.GONE
        if (::bottomNavigationSurface.isInitialized) bottomNavigationSurface.visibility = if (visible && !rail) View.VISIBLE else View.GONE
        if (::content.isInitialized) content.setPadding(
            if (visible && rail) dp(80) else 0,
            dp(64),
            0,
            if (visible && !rail) dp(76) else dp(8)
        )
    }

    private fun resetToolbar(title: String) {
        profileVisible = false
        setToolbarPage(title)
        toolbar.navigationIcon = null
        toolbar.navigationContentDescription = null
        toolbar.setNavigationOnClickListener(null)
        toolbar.menu.findItem(SWITCH_SHOP)?.isVisible = portalUrl != null
        toolbar.menu.findItem(OPEN_WITH)?.isVisible = false
        accountAction.visibility = View.VISIBLE
        setBottomNavigationVisible(true)
    }

    private fun showProfile() {
        clearLibrarySelection()
        pickerMode = false
        if (!profileVisible) profileReturnDestination = navigation.selectedItemId
        profileVisible = true
        setToolbarPage("Account")
        setToolbarBackAction("Back", ::returnFromProfile)
        accountAction.visibility = View.GONE
        setBottomNavigationVisible(false)
        content.removeAllViews()
        content.addView(accountView(), frameParams())
    }

    private fun returnFromProfile() {
        if (!profileVisible) return
        profileVisible = false
        when (profileReturnDestination) {
            FILES -> showFiles()
            SCAN_PRINT -> if (portalUrl != null) showPrint() else showScanPrint()
            ACTIVITY -> showActivity()
            else -> showHome()
        }
    }

    private fun refreshCustomerNavigationLabels() {
        navigation.menu.findItem(HOME)?.apply {
            title = AndroidCustomerLocale.translate(this@MainActivity, "Home")
            setContentDescription(AndroidCustomerLocale.translate(this@MainActivity, "Home"))
        }
        navigation.menu.findItem(FILES)?.apply {
            title = AndroidCustomerLocale.translate(this@MainActivity, "Files")
            setContentDescription(AndroidCustomerLocale.translate(this@MainActivity, "My Files"))
        }
        navigation.menu.findItem(SCAN_PRINT)?.apply {
            title = AndroidCustomerLocale.translate(this@MainActivity, "Print")
            setContentDescription(AndroidCustomerLocale.translate(this@MainActivity, "Print at a shop"))
        }
        navigation.menu.findItem(ACTIVITY)?.apply {
            title = AndroidCustomerLocale.translate(this@MainActivity, "Activity")
            setContentDescription(AndroidCustomerLocale.translate(this@MainActivity, "Activity"))
        }
    }

    private fun chooseCustomerLanguage() {
        val locales = arrayOf(AndroidCustomerLocale.ENGLISH, AndroidCustomerLocale.HINDI, AndroidCustomerLocale.HINGLISH)
        val labels = arrayOf("English", "हिन्दी", "Hinglish")
        val selected = locales.indexOf(AndroidCustomerLocale.current(this)).coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle(AndroidCustomerLocale.translate(this@MainActivity, "Language / भाषा"))
            .setSingleChoiceItems(labels, selected) { dialog, which ->
                AndroidCustomerLocale.save(this, locales[which])
                refreshCustomerNavigationLabels()
                dialog.dismiss()
                if (profileVisible) showProfile() else when (navigation.selectedItemId) {
                    FILES -> showFiles()
                    SCAN_PRINT -> if (portalUrl != null) showPrint() else showScanPrint()
                    ACTIVITY -> showActivity()
                    else -> showHome()
                }
                webView?.evaluateJavascript(AndroidCustomerLocale.documentStartScript(this), null)
            }
            .setNegativeButton(AndroidCustomerLocale.translate(this@MainActivity, "Cancel"), null)
            .show()
    }

    private fun accountView(): View {
        val scroll = ScrollView(this).apply { isFillViewport = true }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(28))
        }
        scroll.addView(column)
        val auth = customerAccountStore.read()

        val appearanceCard = card()
        val appearanceContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(13), dp(14), dp(13))
        }
        appearanceContent.addView(text("Appearance", 15, R.color.qp_text, true))
        appearanceContent.addView(text(
            "Choose how SmartPrint looks on this device. This setting is kept when you sign out.",
            11, R.color.qp_muted, false
        ).apply { setPadding(0, dp(4), 0, dp(12)) })
        val currentTheme = SmartPrintThemePreference.read(this)
        val themeChoices = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        themeChoices.addView(button("Light theme", currentTheme == SmartPrintTheme.LIGHT).apply {
            setOnClickListener { chooseTheme(SmartPrintTheme.LIGHT) }
        }, LinearLayout.LayoutParams(0, dp(42), 1f))
        themeChoices.addView(button("Dark theme", currentTheme == SmartPrintTheme.DARK).apply {
            setOnClickListener { chooseTheme(SmartPrintTheme.DARK) }
        }, LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginStart = dp(8) })
        appearanceContent.addView(themeChoices)
        appearanceCard.addView(appearanceContent)
        column.addView(appearanceCard, linearParams().apply { bottomMargin = dp(10) })

        val languageCard = card()
        val languageContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        languageContent.addView(text("Language", 15, R.color.qp_text, true))
        languageContent.addView(text(
            "Choose the language for customer-facing app screens.",
            11, R.color.qp_muted, false
        ).apply { setPadding(0, dp(4), 0, dp(10)) })
        languageContent.addView(button(AndroidCustomerLocale.label(this), false).apply {
            minHeight = dp(44)
            setOnClickListener { chooseCustomerLanguage() }
        }, LinearLayout.LayoutParams(-1, dp(44)))
        languageCard.addView(languageContent)
        column.addView(languageCard, linearParams().apply { bottomMargin = dp(16) })

        column.addView(text(
            if (auth == null) "Guest access is ready" else "Smart Print customer",
            12, R.color.qp_muted, false
        ).apply { setPadding(0, dp(4), 0, dp(16)) })
        column.addView(button("Privacy policy", false).apply {
            setOnClickListener { openPrivacyPolicy() }
        }, linearParams().apply { bottomMargin = dp(12) })

        if (auth != null) {
            val profileCard = card()
            val profile = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(14), dp(14), dp(14))
            }
            val avatar = TextView(this).apply {
                text = auth.displayName.trim().take(1).uppercase(Locale.ROOT).ifBlank { "S" }
                textSize = 19f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                gravity = Gravity.CENTER
                setTextColor(getColor(R.color.qp_primary_content))
                background = roundedDrawable(getColor(R.color.qp_primary), dp(18))
            }
            profile.addView(avatar, LinearLayout.LayoutParams(dp(48), dp(48)))
            val details = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), 0, 0, 0)
            }
            details.addView(text(auth.displayName.ifBlank { "Smart Print customer" }, 16, R.color.qp_text, true, translate = auth.displayName.isBlank()))
            details.addView(text(auth.email, 12, R.color.qp_muted, false, translate = false).apply {
                setPadding(0, dp(3), 0, 0)
            })
            profile.addView(details, LinearLayout.LayoutParams(0, -2, 1f))
            profileCard.addView(profile)
            column.addView(profileCard, linearParams())
            column.addView(button("Print history", true).apply {
                setOnClickListener { showActivity() }
            }, linearParams().apply { topMargin = dp(12) })
            column.addView(button("Sign out", false).apply {
                setOnClickListener {
                    showConfirmSheet("Sign out?", "Local files stay on this phone.", "Sign out") {
                        signOutCustomer()
                    }
                }
            }, linearParams().apply { topMargin = dp(8) })
            column.addView(button(
                if (customerAccountDeletionInProgress) "Deleting account…" else "Delete account",
                false
            ).apply {
                isEnabled = !customerAccountDeletionInProgress
                backgroundTintList = ColorStateList.valueOf(getColor(R.color.qp_danger))
                setTextColor(getColor(R.color.qp_danger_content))
                setOnClickListener {
                    showConfirmSheet(
                        "Delete your account?",
                        "Your account and sign-in details will be permanently deleted. Shop order and payment records may remain without an account link where required. Local files on this phone will remain unchanged.",
                        "Delete account",
                        destructive = true
                    ) { deleteCustomerAccount() }
                }
            }, linearParams().apply { topMargin = dp(8) })
            return scroll
        }

        val modeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        modeRow.addView(button("Sign in", !accountCreateMode).apply {
            setOnClickListener { accountCreateMode = false; showProfile() }
        }, LinearLayout.LayoutParams(0, dp(42), 1f))
        modeRow.addView(button("Create account", accountCreateMode).apply {
            setOnClickListener { accountCreateMode = true; showProfile() }
        }, LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginStart = dp(8) })
        column.addView(modeRow, linearParams().apply { bottomMargin = dp(12) })

        val formCard = card()
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        val displayName = EditText(this).apply {
            hint = AndroidCustomerLocale.translate(this@MainActivity, "Name")
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            visibility = if (accountCreateMode) View.VISIBLE else View.GONE
            maxLines = 1
            setTextColor(getColor(R.color.qp_text))
            setHintTextColor(getColor(R.color.qp_muted))
            background = roundedDrawable(getColor(R.color.qp_surface), dp(10), getColor(R.color.qp_outline))
            setPadding(dp(12), dp(11), dp(12), dp(11))
        }
        val email = EditText(this).apply {
            hint = AndroidCustomerLocale.translate(this@MainActivity, "Email address")
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            maxLines = 1
            setTextColor(getColor(R.color.qp_text))
            setHintTextColor(getColor(R.color.qp_muted))
            background = roundedDrawable(getColor(R.color.qp_surface), dp(10), getColor(R.color.qp_outline))
            setPadding(dp(12), dp(11), dp(12), dp(11))
        }
        val password = EditText(this).apply {
            hint = AndroidCustomerLocale.translate(this@MainActivity, if (accountCreateMode) "Password · 12+ chars" else "Password")
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            maxLines = 1
            setTextColor(getColor(R.color.qp_text))
            setHintTextColor(getColor(R.color.qp_muted))
            background = roundedDrawable(getColor(R.color.qp_surface), dp(10), getColor(R.color.qp_outline))
            setPadding(dp(12), dp(11), dp(12), dp(11))
        }
        if (accountCreateMode) form.addView(displayName, linearParams().apply { bottomMargin = dp(8) })
        form.addView(email, linearParams().apply { bottomMargin = dp(8) })
        form.addView(password, linearParams())
        form.addView(button(if (accountCreateMode) "Create account" else "Sign in", true).apply {
            setOnClickListener {
                val name = displayName.text.toString().trim()
                val emailValue = email.text.toString().trim()
                val passwordValue = password.text.toString()
                if (emailValue.isBlank() || passwordValue.isBlank() || (accountCreateMode && name.isBlank())) {
                    toast("Complete the required fields.")
                    return@setOnClickListener
                }
                authenticateCustomer(name, emailValue, passwordValue, accountCreateMode)
            }
        }, linearParams().apply { topMargin = dp(12) })
        formCard.addView(form)
        column.addView(formCard, linearParams())
        column.addView(text("OR", 10, R.color.qp_muted, true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(12))
        }, linearParams())
        column.addView(button("Continue with Google", false).apply {
            isEnabled = !googleSignInInProgress
            setOnClickListener { startGoogleCustomerSignIn() }
        }, linearParams())
        if (googleSignInInProgress) {
            column.addView(text("Connecting securely to Google…", 10, R.color.qp_muted, false).apply {
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(8), dp(8), 0)
            }, linearParams())
        } else {
            column.addView(text(
                "Sign in or create your SmartPrint account with Google. Your account works across participating print shops.",
                10, R.color.qp_muted, false
            ).apply {
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(9), dp(8), 0)
            }, linearParams())
        }
        if (accountCreateMode) {
            column.addView(text("12+ chars · Upper · Lower · Number · Symbol", 11, R.color.qp_muted, false)
                .apply { setPadding(dp(3), dp(9), dp(3), 0) })
        }
        return scroll
    }

    private inner class ThemePreferenceJavascriptInterface {
        @JavascriptInterface
        fun getTheme(): String = SmartPrintThemePreference.read(this@MainActivity).storedValue

        @JavascriptInterface
        fun getThemeUpdatedAt(): Long = SmartPrintThemePreference.readUpdatedAt(this@MainActivity)

        @JavascriptInterface
        fun hasExplicitSelection(): Boolean = SmartPrintThemePreference.hasExplicitSelection(this@MainActivity)

        @JavascriptInterface
        fun setTheme(value: String, updatedAtMillis: Double) {
            val theme = when (value) {
                SmartPrintTheme.LIGHT.storedValue -> SmartPrintTheme.LIGHT
                SmartPrintTheme.DARK.storedValue -> SmartPrintTheme.DARK
                else -> return
            }
            if (!updatedAtMillis.isFinite() || updatedAtMillis < 0.0 || updatedAtMillis > Long.MAX_VALUE.toDouble()) return
            val updatedAt = updatedAtMillis.toLong()
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    SmartPrintThemePreference.saveIfNewer(this@MainActivity, theme, updatedAt)
                }
            }
        }
    }

    private fun chooseTheme(theme: SmartPrintTheme) {
        // Keep the embedded customer WebView and native chrome in sync without
        // navigating away from an in-progress upload or print review.
        val value = theme.storedValue
        val updatedAt = SmartPrintThemePreference.nextUpdatedAt(this)
        webView?.evaluateJavascript(
            """
                (() => {
                  try {
                    localStorage.setItem('smartprint.theme', '$value');
                    localStorage.setItem('smartprint.theme.updatedAt', '$updatedAt');
                    localStorage.removeItem('qrtoprint.theme');
                  } catch {}
                  const bridge = window.SmartPrintThemeNative;
                  try { if (bridge && bridge.setTheme) bridge.setTheme('$value', $updatedAt); } catch {}
                  if (document.documentElement) {
                    document.documentElement.dataset.theme = '$value';
                    document.documentElement.style.colorScheme = '$value';
                  }
                  window.dispatchEvent(new CustomEvent('smartprint-theme-change', { detail: '$value' }));
                })();
            """.trimIndent(),
            null
        )
        SmartPrintThemePreference.save(this, theme, updatedAt)
    }

    private fun accountServiceUrl(): String = BuildConfig.SERVICE_BASE_URL

    private fun authenticateCustomer(name: String, email: String, password: String, create: Boolean) {
        toast(if (create) "Creating your Smart Print account…" else "Signing in…")
        Thread {
            try {
                val auth = if (create) {
                    CustomerAccountClient.register(accountServiceUrl(), name, email, password)
                } else {
                    CustomerAccountClient.signIn(accountServiceUrl(), email, password)
                }
                val saved = auth.copy(displayName = if (create) name else auth.displayName.ifBlank { email.substringBefore('@') })
                customerAccountStore.save(saved)
                runOnUiThread {
                    accountCreateMode = false
                    showProfile()
                    toast(if (create) "Your Smart Print account is ready." else "You're signed in.")
                }
            } catch (e: Exception) {
                runOnUiThread { toast("Account request failed: ${message(e)}") }
            }
        }.start()
    }

    private fun startGoogleCustomerSignIn() {
        if (googleSignInInProgress) return
        googleSignInInProgress = true
        showProfile()
        toast("Preparing secure Google sign-in…")

        lifecycleScope.launch {
            try {
                val (config, nonce) = withContext(Dispatchers.IO) {
                    val serviceUrl = accountServiceUrl()
                    CustomerAccountClient.googleAuthConfiguration(serviceUrl) to
                        CustomerAccountClient.googleAuthChallenge(serviceUrl, "customer")
                }
                if (!config.configured || config.clientId.isBlank()) {
                    throw IllegalStateException("Google sign-in is not configured on this SmartPrint server yet.")
                }

                val googleOption = GetSignInWithGoogleOption.Builder(config.clientId)
                    .setNonce(nonce)
                    .build()
                val request = GetCredentialRequest.Builder()
                    .addCredentialOption(googleOption)
                    .build()
                val response = CredentialManager.create(this@MainActivity).getCredential(
                    context = this@MainActivity,
                    request = request
                )
                val credential = response.credential
                if (credential !is CustomCredential ||
                    credential.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                    throw IllegalStateException("Google did not return a supported sign-in credential.")
                }

                val idToken = GoogleIdTokenCredential.createFrom(credential.data).idToken
                val auth = withContext(Dispatchers.IO) {
                    CustomerAccountClient.signInWithGoogle(accountServiceUrl(), idToken, nonce)
                }
                customerAccountStore.save(auth)
                accountCreateMode = false
                showProfile()
                toast("You're signed in to your SmartPrint customer account.")
            } catch (_: GetCredentialCancellationException) {
                toast("Google sign-in was cancelled.")
            } catch (exception: Exception) {
                toast("Google sign-in failed: ${message(exception)}")
            } finally {
                googleSignInInProgress = false
                if (profileVisible && customerAccountStore.read() == null) showProfile()
            }
        }
    }

    private fun openPrivacyPolicy() {
        val policyUrl = accountServiceUrl().trimEnd('/') + "/privacy-policy/"
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(policyUrl)))
        }.onFailure {
            toast("Could not open the privacy policy page.")
        }
    }

    private fun deleteCustomerAccount() {
        if (customerAccountDeletionInProgress) return
        val originalAuth = customerAccountStore.read()
        if (originalAuth == null) {
            showProfile()
            return
        }

        customerAccountDeletionInProgress = true
        showProfile()
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val currentAuth = if (CustomerAccountClient.accessTokenIsExpired(originalAuth)) {
                        CustomerAccountClient.refresh(accountServiceUrl(), originalAuth)
                    } else {
                        originalAuth
                    }
                    CustomerAccountClient.deleteAccount(accountServiceUrl(), currentAuth)
                }

                // Clear account-linked local history only after the server confirms deletion.
                // My Files and shop-scoped guest sessions remain independent of the account.
                CustomerHistoryStore(this@MainActivity).clear(originalAuth.email)
                customerAccountStore.clear()
                accountCreateMode = false
                runCatching {
                    CredentialManager.create(this@MainActivity)
                        .clearCredentialState(ClearCredentialStateRequest())
                }
                toast("Your SmartPrint account has been deleted. Local files remain on this phone.")
            } catch (exception: Exception) {
                toast("Account deletion failed: ${message(exception)}")
            } finally {
                customerAccountDeletionInProgress = false
                if (profileVisible) showProfile()
            }
        }
    }

    private fun signOutCustomer() {
        val auth = customerAccountStore.read()
        customerAccountStore.clear()
        lifecycleScope.launch {
            runCatching {
                CredentialManager.create(this@MainActivity)
                    .clearCredentialState(ClearCredentialStateRequest())
            }
        }
        showProfile()
        if (auth != null) Thread {
            try { CustomerAccountClient.logout(accountServiceUrl(), auth) } catch (_: Exception) { }
        }.start()
        toast("Signed out. Your local documents are unchanged.")
    }

    private fun showHome() {
        fileChooserReturnToPhotoStudio = false
        photoStudioLoadingOverlay = null
        photoStudioOpen = false
        photoStudioCaptureAllowed = false
        privatePhotoStudioPageOpen = false
        idStudioScreenOpen = false
        privateIdViewerOpen = false
        privateIdPreviewCaptureAllowed = false
        documentViewerReturnToIdStudio = false
        applySensitiveWindowProtection()
        clearLibrarySelection()
        pickerMode = false
        resetToolbar("Home")
        navigation.menu.findItem(HOME).isChecked = true
        updateBottomNavigationSelection(HOME)
        content.removeAllViews()
        content.addView(homeView(), frameParams())
        warmWebViewWhenHomeIsIdle()
    }

    private fun warmWebViewWhenHomeIsIdle() {
        if (webView != null || webViewWarmupScheduled || portalUrl != null) return
        webViewWarmupScheduled = true
        content.post {
            webViewWarmupScheduled = false
            if (!isFinishing && !isDestroyed && webView == null &&
                portalUrl == null && navigation.selectedItemId == HOME) {
                // Initialize the one shared WebView after the first Home frame.
                // Do not navigate it or create a second WebView: Photo Studio then
                // pays only the service-page load cost when the customer taps it.
                ensureWebView()
            }
        }
    }

    private fun homeView(): View {
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(11), dp(18), dp(20))
        }
        scroll.addView(column)

        val recentFiles = store.root.walkTopDown().filter { it.isFile }.toList()
        val used = android.text.format.Formatter.formatShortFileSize(this, store.storageUsageBytes())

        // A calm, high-contrast welcome surface makes the first action unmistakable.
        val heroBackground = android.graphics.drawable.LayerDrawable(arrayOf(
            android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                intArrayOf(
                    getColor(R.color.qp_hero_start),
                    getColor(R.color.qp_hero_middle),
                    getColor(R.color.qp_hero_end)
                )
            ).apply {
                cornerRadius = dp(24).toFloat()
                setStroke(dp(1), getColor(R.color.qp_hero_outline))
            },
            android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,
                if (isNightThemeActive()) intArrayOf(0x14FFFFFF, 0x05FFFFFF, 0x00FFFFFF)
                else intArrayOf(0x35FFFFFF, 0x12FFFFFF, 0x00FFFFFF)
            ).apply { cornerRadius = dp(24).toFloat() }
        )).apply { setLayerInset(1, dp(1), dp(1), dp(1), dp(1)) }
        val hero = card().apply {
            radius = dp(24).toFloat()
            cardElevation = dp(4).toFloat()
            strokeWidth = dp(0)
            setCardBackgroundColor(android.graphics.Color.TRANSPARENT)
            background = heroBackground
        }
        val heroContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(13))
        }
        heroContent.addView(text("SMARTPRINT  ·  YOUR PRINT SPACE", 10, R.color.qp_hero_muted, true))
        heroContent.addView(text(
            if (portalUrl == null) "Your next print starts here." else "Everything ready for your next print.",
            22, R.color.qp_hero_text, true
        ).apply {
            id = R.id.smartprint_home_heading
            maxLines = 2
            setPadding(0, dp(5), 0, dp(4))
        })
        heroContent.addView(text(
            if (portalUrl == null) "Your files stay private. Print when ready."
            else "Connected to ${shopDisplayName ?: "your print shop"}.",
            11, R.color.qp_hero_muted, false
        ).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, 0, 0, dp(7))
        })
        // This is the single shop action on Home. It replaces the old hero
        // button; the same row carries the saved shop identity when connected.
        val shopAction = card().apply {
            radius = dp(14).toFloat()
            cardElevation = dp(1).toFloat()
            strokeWidth = dp(1)
            strokeColor = getColor(R.color.qp_shop_action_outline)
            setCardBackgroundColor(getColor(R.color.qp_shop_action_surface))
            isClickable = true
            isFocusable = true
            contentDescription = if (portalUrl == null) {
                "Find a print shop"
            } else {
                "Manage connected shop: ${shopDisplayName ?: "Connected shop"}"
            }
            setOnClickListener { if (portalUrl == null) showScanPrint() else showShopManager() }
        }
        val shopActionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(9), dp(12), dp(9))
        }
        val shopGlyph = ImageView(this).apply {
            setImageResource(if (portalUrl == null) R.drawable.ic_nav_scan_print else R.drawable.ic_store)
            imageTintList = ColorStateList.valueOf(getColor(R.color.qp_primary))
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(9), dp(9), dp(9), dp(9))
            background = roundedDrawable(getColor(R.color.qp_shop_action_icon_surface), dp(12))
            // The parent card is the single action when unconnected; do not
            // duplicate its accessibility label on this decorative icon.
            contentDescription = if (portalUrl == null) null else "Connected shop icon"
        }
        if (portalUrl != null) loadShopLogo(shopGlyph)
        shopActionRow.addView(shopGlyph, LinearLayout.LayoutParams(dp(46), dp(46)))
        val shopActionCopy = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(11), 0, dp(8), 0)
        }
        shopActionCopy.addView(text(
            if (portalUrl == null) "Find a print shop" else shopDisplayName ?: "Connected shop",
            14, R.color.qp_shop_action_text, true
        ).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        shopActionCopy.addView(text(
            if (portalUrl == null) "Scan the shop QR to connect" else "Connected · tap to manage",
            11, R.color.qp_shop_action_muted, false
        ).apply {
            setPadding(0, dp(3), 0, 0)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        shopActionRow.addView(shopActionCopy, LinearLayout.LayoutParams(0, -2, 1f))
        shopActionRow.addView(text("›", 25, R.color.qp_shop_action_muted, false))
        shopAction.addView(shopActionRow)
        heroContent.addView(shopAction, LinearLayout.LayoutParams(-1, dp(64)).apply {
            bottomMargin = dp(2)
        })
        val studioActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        studioActions.addView(button("ID Studio", false).apply {
            icon = getDrawable(R.drawable.ic_file)
            iconTint = ColorStateList.valueOf(getColor(R.color.qp_primary))
            iconPadding = dp(4)
            iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
            textSize = 11f
            minHeight = dp(48)
            contentDescription = AndroidCustomerLocale.translate(this@MainActivity, "ID Studio — scan both sides of an ID")
            setOnClickListener { showIdStudioHome() }
        }, LinearLayout.LayoutParams(0, dp(48), 1f))
        studioActions.addView(button("Photo Studio", false).apply {
            icon = getDrawable(R.drawable.ic_file_image)
            iconTint = ColorStateList.valueOf(getColor(R.color.qp_studio_photo_icon))
            iconPadding = dp(4)
            iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
            textSize = 11f
            minHeight = dp(48)
            contentDescription = AndroidCustomerLocale.translate(this@MainActivity, "Photo Studio — prepare photo sheets")
            setOnClickListener { showDedicatedPhotoStudio() }
        }, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginStart = dp(8) })
        heroContent.addView(studioActions, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(10) })
        hero.addView(heroContent)
        column.addView(hero, linearParams().apply { bottomMargin = dp(11) })
        addNativeAdPlacement(column, "HOME")

        val spaceSummary = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(1), dp(2), dp(7))
        }
        val summaryCopy = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val privateIdCount = idStudioStore.listPrepared().size
        val privatePhotoCount = photoStudioStore.listPrepared().size
        summaryCopy.addView(text("Your space", 17, R.color.qp_text, true))
        summaryCopy.addView(text(
            "${recentFiles.size} files · $used · $privateIdCount IDs · $privatePhotoCount photo sheets",
            10, R.color.qp_muted, false
        ).apply {
            setPadding(0, dp(3), 0, 0)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        spaceSummary.addView(summaryCopy, LinearLayout.LayoutParams(0, -2, 1f))
        spaceSummary.addView(text("PRIVATE", 8, R.color.qp_muted, true))
        column.addView(spaceSummary, linearParams())

        val quickActions = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        quickActions.addView(button("Scan document", true).apply {
            icon = getDrawable(R.drawable.ic_document_scan)
            iconTint = ColorStateList.valueOf(getColor(R.color.qp_primary_content))
            iconPadding = dp(6)
            iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
            minHeight = dp(48)
            setOnClickListener { startDocumentScan() }
        }, LinearLayout.LayoutParams(-1, dp(48)))
        val secondaryActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        secondaryActions.addView(button("Choose files", false).apply {
            icon = getDrawable(R.drawable.ic_file)
            iconTint = ColorStateList.valueOf(getColor(R.color.qp_primary))
            iconPadding = dp(5)
            iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
            textSize = 11f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            minHeight = dp(48)
            setOnClickListener {
                folderPath = ""
                pendingImportDestinationPath = ""
                importFiles.launch(arrayOf("*/*"))
                navigation.selectedItemId = FILES
            }
        }, LinearLayout.LayoutParams(-1, dp(48)))
        quickActions.addView(secondaryActions, LinearLayout.LayoutParams(-1, dp(48)).apply {
            topMargin = dp(9)
        })
        column.addView(quickActions, linearParams().apply { bottomMargin = dp(17) })

        val recentHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        recentHeader.addView(text("Recent files", 17, R.color.qp_text, true),
            LinearLayout.LayoutParams(0, -2, 1f))
        recentHeader.addView(text("View library  ›", 11, R.color.qp_primary, true).apply {
            setOnClickListener { showFiles() }
            isClickable = true
            isFocusable = true
        })
        column.addView(recentHeader, linearParams().apply { bottomMargin = dp(9) })

        val recent = recentFiles.sortedByDescending { it.lastModified() }.take(5)
        if (recent.isEmpty()) {
            val empty = card()
            val emptyCopy = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(18), dp(22), dp(18), dp(22))
            }
            emptyCopy.addView(text("Your files will appear here", 13, R.color.qp_text, true))
            emptyCopy.addView(text("Scan a document or choose files from your phone.", 11, R.color.qp_muted, false)
                .apply { setPadding(0, dp(5), 0, 0); gravity = Gravity.CENTER })
            empty.addView(emptyCopy)
            column.addView(empty, linearParams())
        } else {
            recent.forEach { file ->
                column.addView(entryView(file, false, showActions = false), linearParams().apply { bottomMargin = dp(5) })
            }
        }

        return scroll
    }

    private fun isPhotoStudioPageUrl(rawUrl: String?): Boolean {
        val uri = runCatching { Uri.parse(rawUrl.orEmpty()) }.getOrNull() ?: return false
        val service = Uri.parse(BuildConfig.SERVICE_BASE_URL)
        return uri.scheme.equals(service.scheme, ignoreCase = true) &&
            uri.host.equals(service.host, ignoreCase = true) &&
            uri.port == service.port &&
            uri.path.orEmpty().trimEnd('/').equals("/photo-studio", ignoreCase = true)
    }

    private fun isOfflinePhotoStudioPageUrl(rawUrl: String?): Boolean {
        val uri = runCatching { Uri.parse(rawUrl.orEmpty()) }.getOrNull() ?: return false
        return uri.scheme.equals("https", ignoreCase = true) &&
            uri.host.equals(OFFLINE_PHOTO_STUDIO_ASSET_HOST, ignoreCase = true) &&
            uri.path.equals("/photo-studio-offline.html", ignoreCase = true)
    }

    private fun isPhotoStudioScreenUrl(rawUrl: String?): Boolean =
        isPhotoStudioPageUrl(rawUrl) || isOfflinePhotoStudioPageUrl(rawUrl)

    private fun isOfflinePhotoStudioAssetUrl(uri: Uri): Boolean =
        uri.scheme.equals("https", ignoreCase = true) &&
            uri.host.equals(OFFLINE_PHOTO_STUDIO_ASSET_HOST, ignoreCase = true) &&
            (uri.path.equals("/photo-studio-offline.html", ignoreCase = true) ||
                uri.path.orEmpty().startsWith("/assets/"))

    private fun isAllowedOfflinePhotoStudioBridgeMessage(data: String): Boolean =
        data == "listPhotoStudioDocuments" ||
            data.startsWith("savePhotoStudioDocument|") ||
            data.startsWith("updatePhotoStudioDocument|") ||
            data.startsWith("getPhotoStudioPreviewPage|") ||
            data.startsWith("getPhotoStudioSource|") ||
            data.startsWith("renamePhotoStudioDocument|") ||
            data.startsWith("deletePhotoStudioDocument|") ||
            data == "setPhotoStudioOpen|on" || data == "setPhotoStudioOpen|off" ||
            data == "setSensitivePreview|on" || data == "setSensitivePreview|off" ||
            data == "setTheme|light" || data == "setTheme|dark"

    private fun showPhotoStudioLoadError(message: String) {
        photoStudioLoadFailed = true
        val host = webView?.parent as? FrameLayout ?: return
        photoStudioLoadingOverlay?.let { overlay ->
            (overlay.parent as? ViewGroup)?.removeView(overlay)
        }
        val errorState = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(24), dp(24), dp(24))
            setBackgroundColor(getColor(R.color.qp_surface))
            addView(text("Photo Studio couldn’t open", 17, R.color.qp_text, true).apply {
                gravity = Gravity.CENTER
                textAlignment = View.TEXT_ALIGNMENT_CENTER
            })
            addView(text(message, 12, R.color.qp_muted, false, translate = false).apply {
                gravity = Gravity.CENTER
                textAlignment = View.TEXT_ALIGNMENT_CENTER
                setPadding(0, dp(7), 0, dp(16))
            })
            addView(button("Try again", true).apply {
                setOnClickListener { showDedicatedPhotoStudio() }
            }, LinearLayout.LayoutParams(-1, dp(46)))
            addView(button("Back to Home", false).apply {
                setOnClickListener { showHome() }
            }, LinearLayout.LayoutParams(-1, dp(42)).apply {
                topMargin = dp(8)
            })
            isClickable = true
            isFocusable = true
        }
        photoStudioLoadingOverlay = errorState
        host.addView(errorState, FrameLayout.LayoutParams(-1, -1))
    }

    private fun showDedicatedPhotoStudio() {
        fileChooserReturnToPhotoStudio = false
        // Android uses the bundled build of the shared React Photo Studio. This
        // keeps every editor tool available without relying on a hosted page.
        // Do not early-return: the native file picker detaches the WebView.
        // Every entry must restore the WebView to the visible screen.
        idStudioScreenOpen = false
        privateIdViewerOpen = false
        photoStudioOpen = false
        photoStudioCaptureAllowed = false
        privatePhotoStudioPageOpen = true
        applySensitiveWindowProtection()
        pickerMode = false
        clearLibrarySelection()
        setToolbarPage("Photo Studio")
        setToolbarBackAction("Back to Home", ::showHome)
        toolbar.menu.findItem(SWITCH_SHOP)?.isVisible = false
        toolbar.menu.findItem(OPEN_WITH)?.isVisible = false
        accountAction.visibility = View.GONE
        setBottomNavigationVisible(false)
        content.removeAllViews()
        val view = ensureWebView()
        (view.parent as? ViewGroup)?.removeView(view)
        photoStudioLoadingOverlay = null
        val pageReady = !photoStudioLoadFailed &&
            isOfflinePhotoStudioPageUrl(view.url) && view.progress >= 100
        val host = FrameLayout(this)
        host.addView(view, FrameLayout.LayoutParams(-1, -1))
        if (!pageReady) {
            val loading = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(24), dp(24), dp(24), dp(24))
                setBackgroundColor(getColor(R.color.qp_surface))
                addView(ProgressBar(this@MainActivity), LinearLayout.LayoutParams(dp(34), dp(34)))
                addView(text("Opening Photo Studio…", 13, R.color.qp_muted, true).apply {
                    gravity = Gravity.CENTER
                    setPadding(0, dp(12), 0, 0)
                })
                isClickable = true
                isFocusable = true
            }
            photoStudioLoadingOverlay = loading
            host.addView(loading, FrameLayout.LayoutParams(-1, -1))
        }
        content.addView(host, frameParams())
        if (!pageReady) {
            photoStudioLoadFailed = false
            view.loadUrl(OFFLINE_PHOTO_STUDIO_ASSET_URL)
        }
    }

    private fun showScanPrint() {
        clearLibrarySelection()
        pickerMode = false
        if (portalUrl != null) { showPrint(); return }
        resetToolbar("Print")
        navigation.menu.findItem(SCAN_PRINT).isChecked = true
        updateBottomNavigationSelection(SCAN_PRINT)
        content.removeAllViews()
        content.addView(scanPrintView(), frameParams())
    }

    private fun scanPrintView(): View {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            setPadding(dp(24), dp(34), dp(24), dp(28))
        }
        val icon = ImageView(this).apply {
            setImageResource(R.drawable.ic_nav_scan_print)
            imageTintList = ColorStateList.valueOf(getColor(R.color.qp_primary))
            setPadding(dp(20), dp(20), dp(20), dp(20))
            background = roundedDrawable(getColor(R.color.qp_soft), dp(24))
        }
        column.addView(icon, LinearLayout.LayoutParams(dp(88), dp(88)))
        column.addView(text("Connect to a shop", 22, R.color.qp_text, true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(18), 0, dp(6))
        })
        column.addView(text("Scan the Shop QR to send documents to this shop.", 13, R.color.qp_muted, false).apply {
            gravity = Gravity.CENTER
        })
        column.addView(button("Scan Shop QR", true).apply {
            setOnClickListener { scanQr() }
        }, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(22) })
        column.addView(text(
            "Already on the shop Wi-Fi? Check that your phone can reach the shop.",
            12, R.color.qp_muted, false
        ).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(18), 0, dp(4))
        })
        column.addView(button("Check Wi-Fi", false).apply {
            setOnClickListener { scanQr(QrScanPurpose.WIFI_READINESS) }
        }, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(4) })
        column.addView(button("Open My Files", false).apply {
            setOnClickListener { showFiles() }
        }, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(8) })
        return column
    }

    private fun showActivity() {
        clearLibrarySelection()
        pickerMode = false
        resetToolbar("Activity")
        navigation.menu.findItem(ACTIVITY).isChecked = true
        updateBottomNavigationSelection(ACTIVITY)
        content.removeAllViews()
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            setPadding(dp(18), dp(16), dp(18), dp(24))
        }
        scroll.addView(column)

        val heading = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        heading.addView(text("Print history", 23, R.color.qp_text, true),
            LinearLayout.LayoutParams(0, -2, 1f))
        column.addView(heading, linearParams())

        val auth = customerAccountStore.read()
        if (auth == null) {
            column.addView(text("Sign in to see your print orders.", 13, R.color.qp_muted, false)
                .apply { setPadding(0, dp(9), 0, dp(14)) })
            column.addView(button("Sign in", true).apply {
                setOnClickListener { showProfile() }
            }, linearParams())
        } else {
            column.addView(text(auth.email, 11, R.color.qp_muted, false, translate = false)
                .apply { setPadding(0, dp(3), 0, dp(12)) })
            val history = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            column.addView(history, linearParams())
            // Opening History is intentionally offline-first: do not call the API here.
            val cached = CustomerHistoryStore(this).read(auth.email).orEmpty()
            renderCustomerHistory(history, auth.email, cached)
        }
        content.addView(scroll, frameParams())
    }

    private fun activityStatusLabel(status: String): String =
        CustomerOrderStatusPresentation.activityStatusLabel(status)

    private fun renderCustomerHistory(
        container: LinearLayout,
        email: String,
        jobs: List<CustomerPrintHistoryItem>,
        refreshError: String? = null,
        refreshing: Boolean = false
    ) {
        container.removeAllViews()
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(10))
        }
        val groups = jobs.groupBy { it.batchId?.takeIf(String::isNotBlank) ?: it.id }
            .values
            .sortedByDescending { batch ->
                batch.minOfOrNull {
                    runCatching { Instant.parse(it.createdUtc).toEpochMilli() }.getOrDefault(0L)
                } ?: 0L
            }
        header.addView(text(
            if (groups.isEmpty()) "No saved orders" else "${groups.size} saved orders",
            11, R.color.qp_muted, true
        ), LinearLayout.LayoutParams(0, -2, 1f))
        val refreshButton = android.widget.ImageButton(this).apply {
            setImageResource(android.R.drawable.ic_popup_sync)
            imageTintList = ColorStateList.valueOf(getColor(R.color.qp_primary))
            background = roundedDrawable(getColor(R.color.qp_card), dp(10), getColor(R.color.qp_outline))
            contentDescription = AndroidCustomerLocale.translate(this@MainActivity, "Refresh print history")
            isEnabled = !refreshing
            alpha = if (refreshing) 0.55f else 1f
            setPadding(dp(9), dp(9), dp(9), dp(9))
            setOnClickListener { refreshCustomerHistory(container, email) }
        }
        header.addView(refreshButton, LinearLayout.LayoutParams(dp(40), dp(40)))
        container.addView(header, linearParams())
        if (refreshing) {
            container.addView(text("Checking for new orders…", 10, R.color.qp_muted, false)
                .apply { setPadding(0, 0, 0, dp(8)) })
        }
        if (refreshError != null) {
            container.addView(text(refreshError, 11, R.color.qp_danger, false, translate = false)
                .apply { setPadding(0, 0, 0, dp(8)) })
        }
        if (groups.isEmpty()) {
            container.addView(text(
                "Your print orders will appear here. Tap refresh to check for new orders.",
                12, R.color.qp_muted, false
            ).apply { setPadding(0, dp(14), 0, dp(14)) })
            return
        }

        val statusValues = groups.map { batch ->
            CustomerOrderStatusPresentation.batchSummaryStatus(batch.map { it.status })
        }.distinct().sorted()
        val statusOptions = listOf("ALL") + statusValues
        val filterRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(9))
        }
        filterRow.addView(text("Status", 11, R.color.qp_muted, true),
            LinearLayout.LayoutParams(dp(55), -2))
        val statusSpinner = android.widget.Spinner(this).apply {
            contentDescription = AndroidCustomerLocale.translate(this@MainActivity, "History status filter")
            val labels = listOf("All statuses") + statusValues.map(::activityStatusLabel)
            adapter = android.widget.ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_item,
                labels
            ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
            background = roundedDrawable(getColor(R.color.qp_card), dp(9), getColor(R.color.qp_outline))
        }
        filterRow.addView(statusSpinner, LinearLayout.LayoutParams(0, dp(42), 1f))
        container.addView(filterRow, linearParams())

        val results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        container.addView(results, linearParams())

        var selectedStatus = "ALL"
        var selectedPage = 0
        var selectedPageSize = 10
        var rendering = false
        val pager = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            contentDescription = AndroidCustomerLocale.translate(this@MainActivity, "History pagination")
            setPadding(0, dp(9), 0, 0)
            visibility = View.GONE
        }
        val pagerSummary = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val pageRange = text("", 10, R.color.qp_muted, true).apply {
            contentDescription = AndroidCustomerLocale.translate(this@MainActivity, "History page range")
        }
        val pageSizeChoices = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        pagerSummary.addView(pageRange, LinearLayout.LayoutParams(0, -2, 1f))
        pagerSummary.addView(pageSizeChoices, LinearLayout.LayoutParams(-2, dp(34)))
        pager.addView(pagerSummary, linearParams())

        val pageNavigation = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(3), 0, 0)
        }
        val previous = button("‹", false).apply {
            minHeight = dp(34)
            minWidth = dp(0)
            textSize = 19f
            contentDescription = AndroidCustomerLocale.translate(this@MainActivity, "Previous page")
        }
        val pageLabel = text("", 10, R.color.qp_text, true).apply {
            gravity = Gravity.CENTER
            contentDescription = AndroidCustomerLocale.translate(this@MainActivity, "History page indicator")
        }
        val next = button("›", false).apply {
            minHeight = dp(34)
            minWidth = dp(0)
            textSize = 19f
            contentDescription = AndroidCustomerLocale.translate(this@MainActivity, "Next page")
        }
        pageNavigation.addView(previous, LinearLayout.LayoutParams(dp(42), dp(34)))
        pageNavigation.addView(pageLabel, LinearLayout.LayoutParams(0, -2, 1f))
        pageNavigation.addView(next, LinearLayout.LayoutParams(dp(42), dp(34)))
        pager.addView(pageNavigation, linearParams())
        container.addView(pager, linearParams())

        fun renderPage() {
            if (rendering) return
            rendering = true
            try {
                results.removeAllViews()
                val filtered = if (selectedStatus == "ALL") groups else groups.filter { batch ->
                    CustomerOrderStatusPresentation.batchSummaryStatus(batch.map { it.status }) == selectedStatus
                }
                val pageCount = maxOf(1, (filtered.size + selectedPageSize - 1) / selectedPageSize)
                // Match mPay: don't show any pagination controls for 10 or fewer
                // filtered orders, even when the selected page size is smaller.
                pager.visibility = if (filtered.size > 10) View.VISIBLE else View.GONE
                selectedPage = selectedPage.coerceIn(0, pageCount - 1)
                val startIndex = selectedPage * selectedPageSize
                val pageGroups = filtered.drop(startIndex).take(selectedPageSize)
                if (pageGroups.isEmpty()) {
                    results.addView(text("No orders match this status.", 12, R.color.qp_muted, false)
                        .apply {
                            gravity = Gravity.CENTER
                            setPadding(0, dp(20), 0, dp(20))
                        })
                }
                pageGroups.groupBy { batch ->
                    CustomerHistoryDatePresentation.monthHeading(
                        batch.minByOrNull { it.createdUtc }?.createdUtc ?: batch.first().createdUtc
                    )
                }.forEach { (monthLabel, monthBatches) ->
                    val monthHeader = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(2), dp(8), dp(2), dp(6))
                    }
                    monthHeader.addView(text(monthLabel, 15, R.color.qp_text, true, translate = false),
                        LinearLayout.LayoutParams(0, -2, 1f))
                    monthHeader.addView(text("${monthBatches.size} orders", 10, R.color.qp_muted, true))
                    results.addView(monthHeader, linearParams())

                    monthBatches.forEach { batch ->
                        val item = card()
                        val body = LinearLayout(this).apply {
                            orientation = LinearLayout.VERTICAL
                            setPadding(dp(13), dp(11), dp(13), dp(11))
                        }
                        val outcome = CustomerOrderStatusPresentation.batchOutcome(batch.map { it.status })
                        val status = outcome.status
                        val darkMode = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                            android.content.res.Configuration.UI_MODE_NIGHT_YES
                        val palette = when (status.uppercase(Locale.ROOT)) {
                            "COMPLETED", "PDF_EXPORTED" ->
                                if (darkMode) 0xFF173D2E.toInt() to 0xFF9BE5B8.toInt()
                                else 0xFFE5F7EC.toInt() to 0xFF20774D.toInt()
                            "REJECTED", "PAYMENT_REJECTED", "REFUNDED", "CANCELLED", "FAILED" ->
                                if (darkMode) 0xFF49232C.toInt() to 0xFFFFA8B2.toInt()
                                else 0xFFFCE8EB.toInt() to 0xFFAB3347.toInt()
                            "PRINTING", "PRINT_SUBMITTING", "SPOOLER_ACCEPTED", "LOCAL_QUEUE_READY" ->
                                if (darkMode) 0xFF1B3550.toInt() to 0xFF9DD0FF.toInt()
                                else 0xFFE6F2FF.toInt() to 0xFF275F93.toInt()
                            else ->
                                if (darkMode) 0xFF3B315B.toInt() to 0xFFD2C7FF.toInt()
                                else 0xFFF0EDFF.toInt() to 0xFF5B43B7.toInt()
                        }
                        val identity = batch.first()
                        val title = identity.batchName?.takeIf(String::isNotBlank)
                            ?: identity.batchGroupName?.takeIf(String::isNotBlank)
                            ?: if (batch.size > 1) "Print batch" else "Order ${identity.jobNumber}"
                        val top = LinearLayout(this).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                        }
                        top.addView(text(title, 13, R.color.qp_text, true, translate = false),
                            LinearLayout.LayoutParams(0, -2, 1f))
                        top.addView(text(activityStatusLabel(status), 9, R.color.qp_primary, true).apply {
                            setPadding(dp(8), dp(5), dp(8), dp(5))
                            setTextColor(palette.second)
                            background = roundedDrawable(palette.first, 10)
                        })
                        body.addView(top)
                        val placedUtc = batch.minByOrNull { it.createdUtc }?.createdUtc ?: identity.createdUtc
                        val orderReference = identity.batchId?.take(8)?.uppercase(Locale.ROOT)
                            ?.let { "Batch #$it" } ?: "Order ${identity.jobNumber}"
                        body.addView(text(
                            "$orderReference · ${identity.shopName} · Placed ${CustomerHistoryDatePresentation.dateTime(placedUtc)}",
                            10, R.color.qp_muted, false
                        ).apply { setPadding(0, dp(5), 0, dp(3)) })
                        val latestUpdate = batch.maxOfOrNull { it.updatedUtc }.orEmpty()
                        if (latestUpdate.isNotBlank() && latestUpdate != identity.createdUtc) {
                            body.addView(text(
                                "Last update · ${CustomerHistoryDatePresentation.timelineDateTime(latestUpdate)}",
                                9, R.color.qp_muted, false
                            ).apply { setPadding(0, 0, 0, dp(5)) })
                        }
                        body.addView(text(
                            "${batch.size} file(s) · ${batch.sumOf { it.pageCount }} pages",
                            10, R.color.qp_primary, true
                        ))
                        body.addView(text(
                            "${outcome.readyCount} of ${outcome.fileCount} files ready · " +
                                "${outcome.activeCount} in progress · ${outcome.excludedCount} closed without output",
                            10, R.color.qp_muted, false
                        ).apply { setPadding(0, dp(7), 0, dp(3)) })
                        val progress = android.widget.ProgressBar(
                            this, null, android.R.attr.progressBarStyleHorizontal
                        ).apply {
                            max = 100
                            this.progress = outcome.progressPercent
                            progressTintList = ColorStateList.valueOf(
                                if (outcome.progressPercent == 100) android.graphics.Color.rgb(36, 139, 94)
                                else getColor(R.color.qp_primary)
                            )
                            progressBackgroundTintList = ColorStateList.valueOf(getColor(R.color.qp_outline))
                            contentDescription = AndroidCustomerLocale.translate(this@MainActivity, "Batch completion ${outcome.progressPercent} percent")
                        }
                        body.addView(progress, LinearLayout.LayoutParams(-1, dp(6)).apply {
                            topMargin = dp(2)
                            bottomMargin = dp(4)
                        })
                        val photos = batch.filter { it.printKind == "PHOTO" }
                        if (photos.isNotEmpty()) {
                            val photoSummary = photos.joinToString(" · ") { photo ->
                                "${photo.photoCount} × ${photo.photoSizeCode ?: "photo"} · ${photo.photosPerPage ?: "—"}/A4"
                            }
                            body.addView(text("Photo layout · ${photoSummary}", 10, R.color.qp_muted, false)
                                .apply { setPadding(0, dp(4), 0, 0) })
                        }
                        val paid = batch.sumOf { it.paidAmountMinor }
                        val refunded = batch.sumOf { it.refundedAmountMinor }
                        val net = maxOf(0L, paid - refunded)
                        val moneyRow = LinearLayout(this).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            setPadding(0, dp(7), 0, dp(2))
                        }
                        fun amount(label: String, value: Long, tint: Int) {
                            val part = LinearLayout(this@MainActivity).apply {
                                orientation = LinearLayout.VERTICAL
                            }
                            part.addView(text(label, 9, R.color.qp_muted, false))
                            part.addView(text(
                                "%.2f %s".format(Locale.ROOT, value / 100.0, identity.currency),
                                10, R.color.qp_text, true
                            ).apply { setTextColor(tint) })
                            moneyRow.addView(part, LinearLayout.LayoutParams(0, -2, 1f))
                        }
                        amount("Paid", paid, android.graphics.Color.rgb(36, 139, 94))
                        amount("Returned", refunded, android.graphics.Color.rgb(184, 74, 88))
                        amount("Net", net, getColor(R.color.qp_primary))
                        body.addView(moneyRow)
                        val actionRow = LinearLayout(this).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.END
                        }
                        actionRow.addView(button("Track order", false).apply {
                            minHeight = dp(28)
                            textSize = 9f
                            contentDescription = AndroidCustomerLocale.translate(this@MainActivity, "Track order $title")
                            setOnClickListener { showCustomerJobDetails(batch) }
                        }, LinearLayout.LayoutParams(dp(96), dp(28)))
                        body.addView(actionRow, linearParams().apply { topMargin = dp(5) })
                        item.addView(body)
                        results.addView(item, linearParams().apply { bottomMargin = dp(8) })
                    }
                }
                pageRange.text = if (filtered.isEmpty()) "Showing 0 of 0" else
                    "Showing ${startIndex + 1}–${minOf(startIndex + pageGroups.size, filtered.size)} of ${filtered.size}"
                pageLabel.text = "${selectedPage + 1} / $pageCount"
                previous.isEnabled = selectedPage > 0
                next.isEnabled = selectedPage + 1 < pageCount
                pageSizeChoices.removeAllViews()
                listOf(10, 20, 50).forEachIndexed { index, size ->
                    pageSizeChoices.addView(button(size.toString(), selectedPageSize == size).apply {
                        minHeight = dp(30)
                        minWidth = dp(0)
                        textSize = 10f
                        contentDescription = AndroidCustomerLocale.translate(this@MainActivity, "Show $size orders per page")
                        setPadding(dp(8), dp(4), dp(8), dp(4))
                        setOnClickListener {
                            if (selectedPageSize != size) {
                                selectedPageSize = size
                                selectedPage = 0
                                renderPage()
                            }
                        }
                    }, LinearLayout.LayoutParams(dp(42), dp(30)).apply {
                        if (index > 0) marginStart = dp(4)
                    })
                }
            } finally {
                rendering = false
            }
        }
        statusSpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
            override fun onItemSelected(
                parent: android.widget.AdapterView<*>?,
                view: View?,
                position: Int,
                id: Long
            ) {
                selectedStatus = statusOptions.getOrElse(position) { "ALL" }
                selectedPage = 0
                renderPage()
            }
        }
        previous.setOnClickListener { selectedPage--; renderPage() }
        next.setOnClickListener { selectedPage++; renderPage() }
        renderPage()
    }

    private fun refreshCustomerHistory(container: LinearLayout, email: String) {
        if (customerHistoryRefreshing) return
        customerHistoryRefreshing = true
        val store = CustomerHistoryStore(this)
        renderCustomerHistory(
            container,
            email,
            store.read(email).orEmpty(),
            refreshing = true
        )
        Thread {
            var auth = customerAccountStore.read()
            val result = runCatching {
                require(auth != null && auth.email.equals(email, ignoreCase = true)) {
                    "Sign in again to refresh this account's history."
                }
                var signedIn = auth!!
                fun freshToken(): String {
                    if (CustomerAccountClient.accessTokenIsExpired(signedIn)) {
                        signedIn = CustomerAccountClient.refresh(accountServiceUrl(), signedIn)
                        customerAccountStore.save(signedIn)
                    }
                    return signedIn.accessToken
                }
                fun <T> authenticated(action: (String) -> T): T {
                    return try {
                        action(freshToken())
                    } catch (error: CustomerApiException) {
                        if (error.statusCode != 401) throw error
                        signedIn = CustomerAccountClient.refresh(accountServiceUrl(), signedIn)
                        customerAccountStore.save(signedIn)
                        action(signedIn.accessToken)
                    }
                }

                val local = store.read(email).orEmpty()
                val serverCount = try {
                    authenticated { token -> CustomerAccountClient.historyCount(accountServiceUrl(), token) }
                } catch (error: CustomerApiException) {
                    if (error.statusCode == 404) null else throw error
                }
                if (serverCount == null) {
                    // Older deployed API builds expose only GET /jobs with a
                    // { jobs: [...] } response. Keep refresh usable during rollout.
                    // Merge with the encrypted local cache because that legacy route
                    // is capped at 100 records and must never erase older saved history.
                    val legacyItems = authenticated { token ->
                        CustomerAccountClient.legacyHistorySnapshot(accountServiceUrl(), token)
                    }
                    CustomerAccountClient.mergeLegacyHistorySnapshot(local, legacyItems)
                        .also { store.replace(email, it) }
                } else if (serverCount == 0L) {
                    local
                } else {
                    val firstPage = authenticated { token ->
                        CustomerAccountClient.historyPage(accountServiceUrl(), token, page = 0, size = 100)
                    }
                    require(firstPage.totalItems == serverCount) {
                        "The server history changed during refresh. Your saved history has not changed."
                    }
                    require(firstPage.page == 0 && firstPage.size == 100) {
                        "The server returned an invalid first history page. Your saved history has not changed."
                    }
                    val downloaded = linkedMapOf<String, CustomerPrintHistoryItem>()
                    firstPage.items.forEach { downloaded[it.id] = it }
                    var currentPage = firstPage
                    while (currentPage.hasNext) {
                        val nextPageNumber = currentPage.page + 1
                        require(nextPageNumber < firstPage.totalPages) {
                            "The server returned inconsistent history pagination. Your saved history has not changed."
                        }
                        currentPage = authenticated { token ->
                            CustomerAccountClient.historyPage(
                                accountServiceUrl(),
                                token,
                                page = nextPageNumber,
                                size = firstPage.size
                            )
                        }
                        require(
                            currentPage.page == nextPageNumber &&
                                currentPage.size == firstPage.size &&
                                currentPage.totalItems == serverCount &&
                                currentPage.totalPages == firstPage.totalPages &&
                                currentPage.items.isNotEmpty()
                        ) {
                            "The server history changed or returned an incomplete page. Your saved history has not changed."
                        }
                        currentPage.items.forEach { downloaded[it.id] = it }
                    }
                    require(!currentPage.hasNext && downloaded.size.toLong() == serverCount) {
                        "History download was incomplete. Your saved history has not changed."
                    }

                    // Offset pages can shift if a new order arrives during the sync.
                    // Verify the first page again before replacing the local snapshot.
                    val latestFirstPage = authenticated { token ->
                        CustomerAccountClient.historyPage(accountServiceUrl(), token, page = 0, size = firstPage.size)
                    }
                    require(
                        latestFirstPage.totalItems == serverCount &&
                            latestFirstPage.totalPages == firstPage.totalPages &&
                            latestFirstPage.items.map { it.id } == firstPage.items.map { it.id }
                    ) {
                        "New orders arrived during sync. Tap refresh again to get the complete history."
                    }
                    CustomerAccountClient.mergeLegacyHistorySnapshot(local, downloaded.values.toList())
                        .also { store.replace(email, it) }
                }
            }
            runOnUiThread {
                customerHistoryRefreshing = false
                if (isFinishing || isDestroyed || navigation.selectedItemId != ACTIVITY) return@runOnUiThread
                result.onSuccess { updated ->
                    renderCustomerHistory(container, email, updated)
                }.onFailure { error ->
                    renderCustomerHistory(
                        container,
                        email,
                        store.read(email).orEmpty(),
                        error.message?.takeIf(String::isNotBlank) ?: "Could not refresh history."
                    )
                }
            }
        }.start()
    }


    private fun showCustomerJobDetails(batch: List<CustomerPrintHistoryItem>) {
        if (batch.isEmpty()) return
        Thread {
            val result = runCatching {
                var auth = customerAccountStore.read() ?: error("Sign in to view order details.")
                if (CustomerAccountClient.accessTokenIsExpired(auth)) {
                    auth = CustomerAccountClient.refresh(accountServiceUrl(), auth)
                    customerAccountStore.save(auth)
                }
                fun <T> authenticated(action: (String) -> T): T {
                    return try {
                        action(auth.accessToken)
                    } catch (error: CustomerApiException) {
                        if (error.statusCode != 401) throw error
                        auth = CustomerAccountClient.refresh(accountServiceUrl(), auth)
                        customerAccountStore.save(auth)
                        action(auth.accessToken)
                    }
                }

                val orderKey = batch.first().batchId ?: batch.first().id
                try {
                    authenticated { token ->
                        CustomerAccountClient.orderTracking(accountServiceUrl(), token, orderKey)
                    }
                } catch (error: CustomerApiException) {
                    if (error.statusCode != 404) throw error
                    // Rollout compatibility: older API instances still expose one status
                    // endpoint per file. Keep tracking usable until the batch endpoint deploys.
                    val legacyFiles = JSONArray()
                    var legacyBatchPayment: JSONObject? = null
                    batch.forEach { historyItem ->
                        val detail = authenticated { token ->
                            CustomerAccountClient.jobStatus(accountServiceUrl(), token, historyItem.id)
                        }
                        legacyFiles.put(JSONObject()
                            .put("job", detail.optJSONObject("job") ?: JSONObject())
                            .put("timeline", detail.optJSONArray("timeline") ?: JSONArray())
                            .put("payment", detail.optJSONObject("payment") ?: JSONObject.NULL))
                        detail.optJSONObject("batchPayment")?.let { legacyBatchPayment = it }
                    }
                    JSONObject()
                        .put("order", JSONObject()
                            .put("key", orderKey)
                            .put("batchId", batch.first().batchId ?: JSONObject.NULL)
                            .put("batchName", batch.first().batchName ?: JSONObject.NULL)
                            .put("batchGroupName", batch.first().batchGroupName ?: JSONObject.NULL)
                            .put("shopName", batch.first().shopName)
                            .put("createdUtc", batch.minOf { it.createdUtc }))
                        .put("files", legacyFiles)
                        .put("batchPayment", legacyBatchPayment ?: JSONObject.NULL)
                }
            }

            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                result.onSuccess { payload ->
                    val order = payload.optJSONObject("order") ?: JSONObject()
                    val files = payload.optJSONArray("files") ?: JSONArray()
                    if (files.length() == 0) {
                        AlertDialog.Builder(this)
                            .setTitle(AndroidCustomerLocale.translate(this@MainActivity, "Order details unavailable"))
                            .setMessage(AndroidCustomerLocale.translate(this@MainActivity, "No files were found for this print order."))
                            .setPositiveButton(AndroidCustomerLocale.translate(this@MainActivity, "Close"), null)
                            .show()
                        return@onSuccess
                    }

                    val fileEntries = (0 until files.length()).mapNotNull { index ->
                        files.optJSONObject(index)?.let { entry ->
                            val job = entry.optJSONObject("job") ?: JSONObject()
                            Triple(job, entry.optJSONArray("timeline") ?: JSONArray(), entry.optJSONObject("payment"))
                        }
                    }
                    val statuses = fileEntries.map { it.first.optString("status") }
                    val batchPayment = payload.optJSONObject("batchPayment")
                    val paymentStatus = batchPayment?.optString("status")?.takeIf { it.isNotBlank() }
                    val filePaymentStatuses = fileEntries.map { it.third?.optString("status").orEmpty() }
                    val outcome = CustomerOrderStatusPresentation.batchOutcome(statuses)
                    val headline = CustomerOrderTrackingPresentation.currentHeadline(
                        statuses, paymentStatus, filePaymentStatuses
                    )
                    val detailScroll = ScrollView(this).apply { isFillViewport = true }
                    val detailColumn = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(16), dp(12), dp(16), dp(18))
                    }

                    detailColumn.addView(text(headline, 18, R.color.qp_text, true, translate = false)
                        .apply { setPadding(0, 0, 0, dp(5)) })
                    val orderName = order.optString("batchName").takeIf(String::isNotBlank)
                        ?: order.optString("batchGroupName").takeIf(String::isNotBlank)
                        ?: batch.first().batchName?.takeIf(String::isNotBlank)
                        ?: if (batch.size > 1) "Print batch" else "Order ${batch.first().jobNumber}"
                    val shopName = order.optString("shopName").takeIf(String::isNotBlank)
                        ?: batch.first().shopName
                    val createdUtc = order.optString("createdUtc").takeIf(String::isNotBlank)
                        ?: batch.minOf { it.createdUtc }
                    detailColumn.addView(text(
                        "$orderName · $shopName",
                        11, R.color.qp_muted, false
                    ).apply { setPadding(0, 0, 0, dp(3)) })
                    detailColumn.addView(text(
                        "Order ${batch.first().jobNumber} · ${CustomerHistoryDatePresentation.dateTime(createdUtc)}",
                        10, R.color.qp_muted, false
                    ).apply { setPadding(0, 0, 0, dp(12)) })

                    val summaryCard = card()
                    val summaryBody = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(12), dp(10), dp(12), dp(10))
                    }
                    summaryBody.addView(text(
                        "${outcome.readyCount} of ${outcome.fileCount} files ready · " +
                            "${outcome.activeCount} in progress · ${outcome.excludedCount} closed without output",
                        11, R.color.qp_text, true
                    ))
                    val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                        max = 100
                        this.progress = outcome.progressPercent
                        progressTintList = ColorStateList.valueOf(
                            if (outcome.progressPercent == 100) android.graphics.Color.rgb(36, 139, 94)
                            else getColor(R.color.qp_primary)
                        )
                        progressBackgroundTintList = ColorStateList.valueOf(getColor(R.color.qp_outline))
                        contentDescription = AndroidCustomerLocale.translate(this@MainActivity, "Order completion ${outcome.progressPercent} percent")
                    }
                    summaryBody.addView(progress, LinearLayout.LayoutParams(-1, dp(6)).apply {
                        topMargin = dp(9)
                        bottomMargin = dp(8)
                    })
                    summaryBody.addView(text(activityStatusLabel(outcome.status), 10, R.color.qp_primary, true))
                    summaryCard.addView(summaryBody)
                    detailColumn.addView(summaryCard, linearParams().apply { bottomMargin = dp(12) })

                    detailColumn.addView(text("Order progress", 14, R.color.qp_text, true)
                        .apply { setPadding(0, dp(2), 0, dp(8)) })
                    val milestones = CustomerOrderTrackingPresentation.steps(
                        statuses, paymentStatus, filePaymentStatuses
                    )
                    milestones.forEachIndexed { index, milestone ->
                        addCustomerTrackingStep(detailColumn, milestone, index == milestones.lastIndex)
                    }

                    detailColumn.addView(text("Files in this order", 14, R.color.qp_text, true)
                        .apply { setPadding(0, dp(12), 0, dp(7)) })
                    fileEntries.forEachIndexed { index, entry ->
                        val job = entry.first
                        val historyItem = batch.firstOrNull { it.id == job.optString("id") }
                        val payment = entry.third
                        val privatePrinting = job.optBoolean(
                            "privatePrinting", historyItem?.privatePrinting ?: false
                        )
                        val fileName = if (privatePrinting) AndroidCustomerLocale.translate(this, "Private document") else
                            job.optString("originalFileName").takeIf(String::isNotBlank)
                                ?: historyItem?.originalFileName
                                ?: AndroidCustomerLocale.translate(this, "Print document")
                        val fileCard = card()
                        val fileBody = LinearLayout(this).apply {
                            orientation = LinearLayout.VERTICAL
                            setPadding(dp(12), dp(10), dp(12), dp(10))
                        }
                        val fileHeader = LinearLayout(this).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                        }
                        fileHeader.addView(text(fileName, 12, R.color.qp_text, true, translate = false),
                            LinearLayout.LayoutParams(0, -2, 1f))
                        fileHeader.addView(text(
                            activityStatusLabel(job.optString("status")),
                            9, R.color.qp_primary, true
                        ))
                        fileBody.addView(fileHeader)
                        val pageCount = job.optInt("pageCount", historyItem?.pageCount ?: 0)
                        val copies = job.optInt("copies", historyItem?.copies ?: 1)
                        val paperSize = job.optString("paperSize").takeIf(String::isNotBlank) ?: "A4"
                        fileBody.addView(text(
                            "$pageCount page(s) · $copies copie(s) · $paperSize",
                            10, R.color.qp_muted, false
                        ).apply { setPadding(0, dp(5), 0, dp(2)) })
                        if (privatePrinting) {
                            fileBody.addView(text(
                                "Private Printing · document content is not shown in order history",
                                9, R.color.qp_muted, false
                            ).apply { setPadding(0, dp(2), 0, dp(3)) })
                        }
                        if (job.optString("printKind") == "PHOTO" || historyItem?.printKind == "PHOTO") {
                            val photoCount = job.optInt("photoCount", historyItem?.photoCount ?: 0)
                            val photoSize = job.optString("photoSizeCode")
                                .takeIf(String::isNotBlank) ?: historyItem?.photoSizeCode ?: "photo"
                            val density = job.optInt("photosPerPage").takeIf { it > 0 }
                                ?: historyItem?.photosPerPage
                            fileBody.addView(text(
                                "$photoCount $photoSize · ${density?.let { "$it per A4 page" } ?: "layout not recorded"}",
                                10, R.color.qp_muted, false
                            ))
                        }
                        val allocated = payment?.optLong("amountMinor")
                            ?: historyItem?.paidAmountMinor ?: 0L
                        val refunded = payment?.optLong("refundedAmountMinor")
                            ?: historyItem?.refundedAmountMinor ?: 0L
                        val paymentSummary = CustomerOrderStatusPresentation.filePaymentSummary(
                            payment?.optString("status")?.takeIf(String::isNotBlank)
                                ?: historyItem?.paymentStatus,
                            allocated,
                            refunded,
                            payment?.optString("currency")?.takeIf(String::isNotBlank)
                                ?: historyItem?.currency ?: "INR"
                        )
                        if (paymentSummary != null) {
                            fileBody.addView(text(paymentSummary, 9, R.color.qp_muted, false, translate = false)
                                .apply { setPadding(0, dp(5), 0, 0) })
                        }
                        fileCard.addView(fileBody)
                        detailColumn.addView(fileCard, linearParams().apply { bottomMargin = dp(7) })
                    }

                    val totalPaidFromFiles = fileEntries.sumOf { entry ->
                        val payment = entry.third ?: return@sumOf 0L
                        val status = payment.optString("status").uppercase(Locale.ROOT)
                        if (status in setOf("VERIFIED", "PARTIALLY_REFUNDED", "REFUNDED"))
                            payment.optLong("amountMinor").coerceAtLeast(0L) else 0L
                    }
                    val totalRefunded = fileEntries.sumOf { entry ->
                        (entry.third?.optLong("refundedAmountMinor") ?: 0L).coerceAtLeast(0L)
                    }
                    val paymentCurrency = batchPayment?.optString("currency")
                        ?.takeIf(String::isNotBlank) ?: batch.first().currency
                    val paymentStatusLabel = batchPayment?.optString("status").orEmpty().uppercase(Locale.ROOT)
                    val paymentIsVerified = paymentStatusLabel in setOf("VERIFIED", "PARTIALLY_REFUNDED", "REFUNDED")
                    val quotedTotal = batchPayment?.optLong("amountMinor")?.takeIf { it > 0L }
                        ?: fileEntries.sumOf { it.first.optLong("quotedAmountMinor").coerceAtLeast(0L) }
                    val paidTotal = if (totalPaidFromFiles > 0L) totalPaidFromFiles
                        else if (paymentIsVerified) batchPayment?.optLong("amountMinor")?.coerceAtLeast(0L) ?: 0L
                        else 0L
                    val amountDue = (quotedTotal - paidTotal).coerceAtLeast(0L)
                    detailColumn.addView(text("Payment summary", 14, R.color.qp_text, true)
                        .apply { setPadding(0, dp(8), 0, dp(7)) })
                    val paymentCard = card()
                    val paymentBody = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(12), dp(10), dp(12), dp(10))
                    }
                    fun addPaymentLine(label: String, amount: Long, emphasize: Boolean = false) {
                        val line = LinearLayout(this).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            setPadding(0, dp(3), 0, dp(3))
                        }
                        line.addView(text(label, 10, R.color.qp_muted, false),
                            LinearLayout.LayoutParams(0, -2, 1f))
                        line.addView(text(
                            "%.2f %s".format(Locale.ROOT, amount.coerceAtLeast(0L) / 100.0, paymentCurrency),
                            10, if (emphasize) R.color.qp_primary else R.color.qp_text, true
                        ))
                        paymentBody.addView(line)
                    }
                    addPaymentLine("Order total", quotedTotal)
                    addPaymentLine("Paid", paidTotal)
                    addPaymentLine("Returned", totalRefunded)
                    addPaymentLine("Net paid", (paidTotal - totalRefunded).coerceAtLeast(0L), true)
                    if (amountDue > 0L) addPaymentLine("Amount due", amountDue)
                    batchPayment?.let {
                        paymentBody.addView(text(
                            "Payment · ${CustomerOrderStatusPresentation.activityStatusLabel(it.optString("status"))}",
                            9, R.color.qp_muted, false
                        ).apply { setPadding(0, dp(5), 0, 0) })
                    }
                    paymentCard.addView(paymentBody)
                    detailColumn.addView(paymentCard, linearParams().apply { bottomMargin = dp(12) })

                    data class TrackingEvent(
                        val createdUtc: String,
                        val status: String,
                        val fileName: String,
                        val actorType: String
                    )
                    val events = fileEntries.flatMap { entry ->
                        val job = entry.first
                        val privatePrinting = job.optBoolean("privatePrinting", false)
                        val fileName = if (privatePrinting) "Private document"
                            else job.optString("originalFileName").takeIf(String::isNotBlank) ?: "Print document"
                        val timeline = entry.second
                        (0 until timeline.length()).mapNotNull { eventIndex ->
                            timeline.optJSONObject(eventIndex)?.let { event ->
                                TrackingEvent(
                                    event.optString("createdUtc"),
                                    event.optString("newStatus"),
                                    fileName,
                                    event.optString("actorType")
                                )
                            }
                        }
                    }.sortedBy { it.createdUtc }
                    if (events.isNotEmpty()) {
                        detailColumn.addView(text("Recent activity", 14, R.color.qp_text, true)
                            .apply { setPadding(0, dp(8), 0, dp(7)) })
                        events.takeLast(12).reversed().forEach { event ->
                            val actor = when {
                                event.actorType.contains("CUSTOMER", true) -> "You"
                                event.actorType.contains("SHOP", true) -> "Shop"
                                event.actorType.contains("AGENT", true) -> "Print agent"
                                else -> "SmartPrint"
                            }
                            detailColumn.addView(text(
                                "${CustomerOrderStatusPresentation.activityStatusLabel(event.status)} · ${event.fileName}",
                                10, R.color.qp_text, true
                            ).apply { setPadding(0, dp(4), 0, 0) })
                            detailColumn.addView(text(
                                "$actor · ${CustomerHistoryDatePresentation.timelineDateTime(event.createdUtc)}",
                                9, R.color.qp_muted, false
                            ).apply { setPadding(0, dp(2), 0, dp(5)) })
                        }
                    }

                    detailScroll.addView(detailColumn)
                    val trackingDialog = BottomSheetDialog(this)
                    trackingDialog.setContentView(detailScroll)
                    trackingDialog.setOnShowListener { shown ->
                        val sheet = (shown as BottomSheetDialog).findViewById<FrameLayout>(
                            com.google.android.material.R.id.design_bottom_sheet
                        )
                        sheet?.let { bottomSheet ->
                            bottomSheet.layoutParams = bottomSheet.layoutParams.apply {
                                height = (resources.displayMetrics.heightPixels * 0.88f).toInt()
                            }
                            com.google.android.material.bottomsheet.BottomSheetBehavior.from(bottomSheet).state =
                                com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
                        }
                    }
                    trackingDialog.show()
                }.onFailure { error ->
                    AlertDialog.Builder(this)
                        .setTitle(AndroidCustomerLocale.translate(this@MainActivity, "Order details unavailable"))
                        .setMessage(error.message ?: "Please reconnect and try again.")
                        .setPositiveButton(AndroidCustomerLocale.translate(this@MainActivity, "Close"), null)
                        .show()
                }
            }
        }.start()
    }

    private fun addCustomerTrackingStep(
        container: LinearLayout,
        step: CustomerTrackingStep,
        last: Boolean
    ) {
        val (marker, markerColor, titleColor) = when (step.state) {
            CustomerTrackingStepState.DONE ->
                Triple("✓", android.graphics.Color.rgb(36, 139, 94), R.color.qp_text)
            CustomerTrackingStepState.CURRENT ->
                Triple("•", getColor(R.color.qp_primary), R.color.qp_text)
            CustomerTrackingStepState.SKIPPED ->
                Triple("–", getColor(R.color.qp_outline), R.color.qp_muted)
            CustomerTrackingStepState.UPCOMING ->
                Triple("○", getColor(R.color.qp_outline), R.color.qp_muted)
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
        }
        val rail = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val dot = TextView(this).apply {
            text = marker
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(android.graphics.Color.WHITE)
            background = roundedDrawable(markerColor, dp(14))
        }
        rail.addView(dot, LinearLayout.LayoutParams(dp(28), dp(28)))
        if (!last) {
            rail.addView(View(this).apply {
                setBackgroundColor(getColor(R.color.qp_outline))
            }, LinearLayout.LayoutParams(dp(2), dp(24)))
        }
        row.addView(rail, LinearLayout.LayoutParams(dp(34), -2))
        val copy = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(3), dp(1), 0, dp(9))
        }
        copy.addView(text(step.title, 12, titleColor, true))
        copy.addView(text(step.detail, 10, R.color.qp_muted, false)
            .apply { setPadding(0, dp(2), 0, 0) })
        row.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
        container.addView(row, linearParams())
    }

    private fun showFiles() {
        idStudioScreenOpen = false
        privateIdViewerOpen = false
        applySensitiveWindowProtection()
        pickerMode = false
        editingPdf = null
        resetToolbar("Files")
        navigation.menu.findItem(FILES).isChecked = true
        updateBottomNavigationSelection(FILES)
        content.removeAllViews()
        content.addView(libraryView(false), frameParams())
    }

    private fun showPicker(resetPath: Boolean = true) {
        pickerMode = true
        if (resetPath) pickerPath = ""
        setToolbarPage(when {
            fileChooserSelectFolders -> "Select folders"
            fileChooserAllowsMultiple -> "Select files"
            else -> "Select file"
        })
        setToolbarBackAction("Back", ::cancelPicker)
        setBottomNavigationVisible(false)
        if (fileChooserReturnToPhotoStudio) {
            // The private studio WebView is retained in memory, but its host is
            // removed while the library picker is visible. Re-entry attaches the
            // same instance through showDedicatedPhotoStudio().
            val studioView = webView
            val studioHost = studioView?.parent as? ViewGroup
            (studioHost?.parent as? ViewGroup)?.removeView(studioHost)
        }
        content.removeAllViews()
        content.addView(libraryView(true), frameParams())
    }

    private fun showPrint() {
        fileChooserReturnToPhotoStudio = false
        photoStudioLoadingOverlay = null
        privatePhotoStudioPageOpen = false
        photoStudioOpen = false
        photoStudioCaptureAllowed = false
        idStudioScreenOpen = false
        privateIdViewerOpen = false
        privateIdPreviewCaptureAllowed = false
        privateIdPreviewCaptureAllowed = false
        applySensitiveWindowProtection()
        clearLibrarySelection()
        pickerMode = false
        profileVisible = false
        toolbar.menu.findItem(SWITCH_SHOP)?.isVisible = portalUrl != null
        setToolbarPage("Print")
        toolbar.navigationIcon = null
        toolbar.navigationContentDescription = null
        toolbar.setNavigationOnClickListener(null)
        accountAction.visibility = View.VISIBLE
        setBottomNavigationVisible(true)
        navigation.menu.findItem(SCAN_PRINT).isChecked = true
        updateBottomNavigationSelection(SCAN_PRINT)
        content.removeAllViews()
        val view = ensureWebView()
        (view.parent as? ViewGroup)?.removeView(view)
        content.addView(view, frameParams())
        val activeShopUrl = portalUrl
        if (activeShopUrl != null && isPhotoStudioScreenUrl(view.url)) view.loadUrl(activeShopUrl)
    }

    private fun findLibraryScrollView(view: View?): ScrollView? {
        if (view is ScrollView) return view
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                findLibraryScrollView(view.getChildAt(index))?.let { return it }
            }
        }
        return null
    }

    private fun refreshLibrary(preserveScroll: Boolean = true) {
        val previousScroll = if (preserveScroll) findLibraryScrollView(content.getChildAt(0))?.scrollY ?: 0 else 0
        if (pickerMode) showPicker(resetPath = false) else showFiles()
        if (preserveScroll) {
            content.post {
                findLibraryScrollView(content.getChildAt(0))?.scrollTo(0, previousScroll)
            }
        }
    }

    private fun folderActionTile(
        iconResource: Int,
        label: String,
        description: String,
        action: () -> Unit
    ): View {
        val tile = MaterialCardView(this).apply {
            radius = dp(12).toFloat()
            cardElevation = 0f
            strokeWidth = dp(1)
            strokeColor = getColor(R.color.qp_outline)
            setCardBackgroundColor(getColor(R.color.qp_card))
            rippleColor = ColorStateList.valueOf(getColor(R.color.qp_soft))
            contentDescription = description
            isClickable = true
            isFocusable = true
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(11), 0, dp(8), 0)
        }
        val icon = ImageView(this).apply {
            setImageResource(iconResource)
            imageTintList = ColorStateList.valueOf(getColor(R.color.qp_primary))
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(6), dp(6), dp(6), dp(6))
            background = roundedDrawable(getColor(R.color.qp_soft), dp(9))
        }
        row.addView(icon, LinearLayout.LayoutParams(dp(36), dp(36)))
        row.addView(
            text(label, 12, R.color.qp_text, true).apply {
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(dp(9), 0, 0, 0)
            },
            LinearLayout.LayoutParams(0, -2, 1f)
        )
        tile.addView(row, ViewGroup.LayoutParams(-1, -1))
        tile.setOnClickListener { action() }
        return tile
    }

    private fun libraryView(isPicker: Boolean): View {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { isFillViewport = true; clipToPadding = false }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(22))
        }
        scroll.addView(column)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        val path = if (isPicker) pickerPath else folderPath
        val rootFolder = try { store.folder(path) } catch (_: Exception) { store.root }
        val allEntries = store.list(rootFolder)
        val visibleEntries = allEntries.filter {
            when {
                isPicker && fileChooserSelectFolders -> it.isDirectory
                isPicker -> it.isDirectory || DocumentNamePolicy.isPrintable(it)
                librarySearchQuery.isBlank() -> true
                else -> it.name.contains(librarySearchQuery, ignoreCase = true)
            }
        }
        val heading = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val copy = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        copy.addView(text(
            if (!isPicker) "My Files"
            else if (fileChooserSelectFolders) "Choose folders"
            else if (fileChooserAllowsMultiple) "Choose files"
            else "Choose a file",
            21, R.color.qp_text, true
        ).apply {
            if (!isPicker) id = R.id.smartprint_files_heading
        })
        copy.addView(text(
            when {
                !isPicker -> "${allEntries.count { it.isDirectory }} folders · ${allEntries.count { !it.isDirectory }} files"
                fileChooserSelectFolders -> "Select one or more folders. Only files directly inside each folder are added."
                else -> "${visibleEntries.count { !it.isDirectory }} printable files available"
            },
            11, R.color.qp_muted, false
        ).apply { setPadding(0, dp(2), 0, 0) })
        heading.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
        if (!isPicker) {
            heading.addView(button(if (librarySelectionMode) "Done" else "Select", false).apply {
                minHeight = dp(36)
                contentDescription = if (librarySelectionMode) "Finish file selection" else "Enter file selection mode"
                setOnClickListener { librarySelectionMode = !librarySelectionMode; showFiles() }
            }, LinearLayout.LayoutParams(-2, dp(36)).apply { marginStart = dp(8) })
        }
        column.addView(heading, linearParams().apply { bottomMargin = dp(9) })
        if (isPicker && !fileChooserSelectFolders) {
            val sourceRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(2), 0, dp(2), dp(10))
            }
            val sourceCopy = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
            }
            sourceCopy.addView(text("SmartPrint My Files", 13, R.color.qp_text, true))
            sourceCopy.addView(text("Files already saved in SmartPrint", 11, R.color.qp_muted, false)
                .apply { setPadding(0, dp(2), 0, 0) })
            sourceRow.addView(sourceCopy, LinearLayout.LayoutParams(0, -2, 1f))
            sourceRow.addView(button("Browse phone", false).apply {
                minHeight = dp(40)
                setOnClickListener {
                    try {
                        // Customer uploads are classified by file bytes in the Portal. Do not
                        // let a provider's missing or incorrect MIME label hide a valid file.
                        val acceptedMimeTypes = if (fileChooserReturnToPhotoStudio) {
                            arrayOf("image/jpeg", "image/png")
                        } else {
                            arrayOf("*/*")
                        }
                        browsePhoneDocuments.launch(acceptedMimeTypes)
                    } catch (e: Exception) {
                        toast("Phone files could not be opened: " + message(e))
                    }
                }
            }, LinearLayout.LayoutParams(-2, dp(40)).apply { marginStart = dp(8) })
            column.addView(sourceRow, linearParams().apply { bottomMargin = dp(4) })
        }
        if (isPicker && !fileChooserSelectFolders && portalUrl != null) {
            requestPickerStudioMetadata()
            addIdStudioPickerSection(column)
            addPhotoStudioPickerSection(column)
        }
        if (!isPicker) {
            val folderActions = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            folderActions.addView(
                folderActionTile(
                    R.drawable.ic_document_scan,
                    "Scan here",
                    "Scan document into this folder"
                ) { startDocumentScan(path) },
                LinearLayout.LayoutParams(0, dp(52), 1f)
            )
            folderActions.addView(
                folderActionTile(
                    R.drawable.ic_create_new_folder,
                    "New folder",
                    "Create a new folder"
                ) {
                    nameDialog("New folder", "") { name ->
                        try { store.createFolder(folderPath, name); showFiles() }
                        catch (e: Exception) { toast("Folder not created: ${message(e)}") }
                    }
                },
                LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginStart = dp(8) }
            )
            column.addView(folderActions, linearParams().apply { bottomMargin = dp(12) })
        }

        if (!isPicker) {
            val searchRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val search = EditText(this).apply {
                hint = AndroidCustomerLocale.translate(this@MainActivity, "Search this folder")
                maxLines = 1
                setSingleLine(true)
                textSize = 14f
                setTextColor(getColor(R.color.qp_text))
                setHintTextColor(getColor(R.color.qp_muted))
                background = roundedDrawable(getColor(R.color.qp_card), dp(11), getColor(R.color.qp_outline))
                setPadding(dp(12), 0, dp(12), 0)
                setText(librarySearchQuery)
            }
            searchRow.addView(search, LinearLayout.LayoutParams(0, dp(42), 1f))
            searchRow.addView(button("Go", false).apply {
                minHeight = dp(40)
                setOnClickListener { librarySearchQuery = search.text.toString().trim(); showFiles() }
            }, LinearLayout.LayoutParams(dp(54), dp(40)).apply { marginStart = dp(8) })
            column.addView(searchRow, linearParams().apply { bottomMargin = dp(10) })
        }

        val crumb = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(3), dp(2), dp(8))
        }
        val breadcrumbText = if (path.isBlank()) AndroidCustomerLocale.translate(this, "My Files") else
            AndroidCustomerLocale.translate(this, "My Files") + "  ›  " + path.replace("/", "  ›  ")
        crumb.addView(text(breadcrumbText, 12, R.color.qp_muted, true, translate = false),
            LinearLayout.LayoutParams(0, -2, 1f))
        if (path.isNotEmpty()) {
            val up = ImageView(this).apply {
                setImageResource(R.drawable.ic_arrow_upward)
                imageTintList = ColorStateList.valueOf(getColor(R.color.qp_text))
                contentDescription = AndroidCustomerLocale.translate(this@MainActivity, "Go up one folder")
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                setPadding(dp(9), dp(9), dp(9), dp(9))
                background = roundedDrawable(getColor(R.color.qp_soft), dp(11))
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    if (isPicker) pickerPath = parent(pickerPath) else folderPath = parent(folderPath)
                    refreshLibrary(preserveScroll = false)
                }
            }
            crumb.addView(up, LinearLayout.LayoutParams(dp(40), dp(40)))
        }
        column.addView(crumb, linearParams())

        if (!isPicker) {
            val actions = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            actions.addView(button("Import files", false).apply {
                minHeight = dp(38)
                setOnClickListener {
                    pendingImportDestinationPath = if (pickerMode) pickerPath else folderPath
                    importFiles.launch(arrayOf("application/pdf", "image/jpeg", "image/png"))
                }
            }, LinearLayout.LayoutParams(0, dp(38), 1f))
            actions.addView(button("Import folder", false).apply {
                minHeight = dp(38)
                setOnClickListener { importTree.launch(null) }
            }, LinearLayout.LayoutParams(0, dp(38), 1f).apply { marginStart = dp(7) })
            column.addView(actions, linearParams().apply { bottomMargin = dp(12) })
        }

        if (!isPicker && !librarySelectionMode && selectedFilePaths.isEmpty()) addNativeAdPlacement(column, "FILES")

        val selectedHere = selectedFilePaths.mapNotNull { runCatching { File(it).canonicalFile }.getOrNull() }.filter { it.isFile && it.exists() }
        val chooserSelection = if (isPicker && !fileChooserSelectFolders) selectedChooserFiles() else emptyList()
        val chooserFolderSelection = if (isPicker && fileChooserSelectFolders) selectedChooserFolders() else emptyList()
        if (isPicker && fileChooserSelectFolders) {
            val selectionRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(8), dp(12), dp(8))
                background = roundedDrawable(getColor(R.color.qp_soft), dp(12))
            }
            selectionRow.addView(text("${chooserFolderSelection.size} folders selected", 12, R.color.qp_text, true),
                LinearLayout.LayoutParams(0, -2, 1f))
            val visibleFolders = visibleEntries.filter { it.isDirectory }
            val allVisibleFoldersSelected = visibleFolders.isNotEmpty() && visibleFolders.all { chooserSelectedFolderPaths.contains(it.canonicalPath) }
            selectionRow.addView(button(if (allVisibleFoldersSelected) "Deselect all" else "Select all", false).apply {
                minHeight = dp(34)
                setOnClickListener {
                    visibleFolders.forEach { folder ->
                        if (allVisibleFoldersSelected) chooserSelectedFolderPaths.remove(folder.canonicalPath)
                        else chooserSelectedFolderPaths.add(folder.canonicalPath)
                    }
                    refreshLibrary()
                }
            })
            selectionRow.addView(button("Clear", false).apply {
                minHeight = dp(34)
                isEnabled = chooserFolderSelection.isNotEmpty()
                setOnClickListener { chooserSelectedFolderPaths.clear(); refreshLibrary() }
            }, LinearLayout.LayoutParams(-2, dp(34)).apply { marginStart = dp(5) })
            selectionRow.addView(button("Add folders", true).apply {
                minHeight = dp(34)
                isEnabled = chooserFolderSelection.isNotEmpty()
                setOnClickListener { attachSelectedFolders() }
            }, LinearLayout.LayoutParams(-2, dp(34)).apply { marginStart = dp(6) })
            column.addView(selectionRow, linearParams().apply { bottomMargin = dp(10) })
        } else if (isPicker) {
            val selectionRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(8), dp(12), dp(8))
                background = roundedDrawable(getColor(R.color.qp_soft), dp(12))
            }
            selectionRow.addView(text(
                if (fileChooserAllowsMultiple) "Select files to add" else "Choose one file",
                12, R.color.qp_text, true
            ), LinearLayout.LayoutParams(0, -2, 1f))
            val selectablePickerFiles = visibleEntries.filter {
                !it.isDirectory && DocumentNamePolicy.isPrintable(it)
            }
            if (fileChooserAllowsMultiple) {
                val allVisiblePickerFilesSelected = selectablePickerFiles.isNotEmpty() &&
                    selectablePickerFiles.all { chooserSelectedFilePaths.contains(it.canonicalPath) }
                selectionRow.addView(button(if (allVisiblePickerFilesSelected) "Deselect all" else "Select all", false).apply {
                    minHeight = dp(34)
                    isEnabled = !pickerPreparingSelection && selectablePickerFiles.isNotEmpty()
                    setOnClickListener {
                        if (allVisiblePickerFilesSelected) {
                            selectablePickerFiles.forEach { chooserSelectedFilePaths.remove(it.canonicalPath) }
                        } else {
                            val candidate = (selectedChooserFiles().filterNot { selected ->
                                selectablePickerFiles.any { it.canonicalPath == selected.canonicalPath }
                            } + selectablePickerFiles)
                            val error = chooserSelectionValidationError(candidate)
                            if (error != null) {
                                toast(error)
                                return@setOnClickListener
                            }
                            selectablePickerFiles.forEach { chooserSelectedFilePaths.add(it.canonicalPath) }
                        }
                        refreshLibrary()
                    }
                })
            }
            selectionRow.addView(button("Clear", false).apply {
                minHeight = dp(34)
                isEnabled = !pickerPreparingSelection && chooserSelection.isNotEmpty()
                setOnClickListener { chooserSelectedFilePaths.clear(); refreshLibrary() }
            }, LinearLayout.LayoutParams(-2, dp(34)).apply { marginStart = dp(5) })
            column.addView(selectionRow, linearParams().apply { bottomMargin = dp(10) })
        }
        val selectableCurrentFiles = visibleEntries.filter { !it.isDirectory && it.isFile }
        val allCurrentFilesSelected = selectableCurrentFiles.isNotEmpty() && selectableCurrentFiles.all { selectedFilePaths.contains(it.canonicalPath) }
        if (!isPicker && (librarySelectionMode || selectedHere.isNotEmpty())) {
            val selectionControls = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(7), dp(10), dp(7)); background = roundedDrawable(getColor(R.color.qp_soft), dp(12))
            }
            selectionControls.addView(text("${selectedHere.size} selected", 12, R.color.qp_text, true), LinearLayout.LayoutParams(0, -2, 1f))
            if (librarySelectionMode) {
                selectionControls.addView(button(if (allCurrentFilesSelected) "Deselect all" else "Select all", false).apply {
                    minHeight = dp(34)
                    setOnClickListener {
                        selectableCurrentFiles.forEach { file ->
                            if (allCurrentFilesSelected) selectedFilePaths.remove(file.canonicalPath) else selectedFilePaths.add(file.canonicalPath)
                        }
                        refreshLibrary()
                    }
                })
                selectionControls.addView(button("Clear", false).apply {
                    minHeight = dp(34); isEnabled = selectedHere.isNotEmpty()
                    setOnClickListener { selectedFilePaths.clear(); refreshLibrary() }
                }, LinearLayout.LayoutParams(-2, dp(34)).apply { marginStart = dp(5) })
            } else {
                selectionControls.addView(button("Edit", false).apply { minHeight = dp(34); setOnClickListener { librarySelectionMode = true; showFiles() } })
                selectionControls.addView(button("Clear", false).apply {
                    minHeight = dp(34); setOnClickListener { selectedFilePaths.clear(); showFiles() }
                }, LinearLayout.LayoutParams(-2, dp(34)).apply { marginStart = dp(5) })
            }
            column.addView(selectionControls, linearParams().apply { bottomMargin = dp(7) })
        }
        if (!isPicker && selectedHere.isNotEmpty()) {
            column.addView(button("Move", false).apply {
                minHeight = dp(38)
                setOnClickListener { showMoveDestinationPicker(selectedHere) }
            }, linearParams().apply { bottomMargin = dp(7) })
            val selectionActions = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            selectionActions.addView(button("ZIP", false).apply {
                minHeight = dp(38)
                setOnClickListener { exportSelected(selectedHere); clearLibrarySelection(); showFiles() }
            }, LinearLayout.LayoutParams(0, dp(38), 1f))
            val selectedBytes = selectedHere.sumOf { it.length() }
            val overCombinedLimit = selectedBytes > DocumentBatchComposer.MAX_SOURCE_BYTES
            val supportedBatch = selectedHere.size in 2..UploadLimits.MAX_BATCH_FILES && selectedHere.all {
                DocumentNamePolicy.isBatchSource(it) && it.length() in 1..UploadLimits.MAX_FILE_BYTES
            } && !overCombinedLimit
            selectionActions.addView(button("Combine PDF", true).apply {
                minHeight = dp(38)
                isEnabled = supportedBatch
                alpha = if (supportedBatch) 1f else 0.45f
                setOnClickListener { preparePrintBatch(selectedHere); clearLibrarySelection(); showFiles() }
            }, LinearLayout.LayoutParams(0, dp(38), 1f).apply { marginStart = dp(7) })
            column.addView(selectionActions, linearParams().apply { bottomMargin = dp(5) })
            val combineHint = if (overCombinedLimit) {
                "Selected files total ${android.text.format.Formatter.formatShortFileSize(this, selectedBytes)}. Combine limit is 50 MB; remove files to continue."
            } else {
                "PDF pages are kept as vector content; photos are fitted to A4. Combined source limit: 50 MB and 500 pages."
            }
            column.addView(text(combineHint, 10, if (overCombinedLimit) R.color.qp_danger else R.color.qp_muted, false)
                .apply { setPadding(dp(2), 0, 0, dp(6)) })
        }

        if (visibleEntries.isEmpty()) {
            column.addView(text(
                when {
                    librarySearchQuery.isNotBlank() && !isPicker -> "No matches"
                    isPicker && fileChooserSelectFolders -> "No folders yet"
                    isPicker -> "No printable files"
                    else -> "This folder is empty"
                },
                13, R.color.qp_muted, false
            ).apply { setPadding(dp(4), dp(24), dp(4), dp(24)) })
        } else {
            addLibraryEntries(column, visibleEntries, isPicker, 0)
        }
        if (!isPicker) {
            val used = android.text.format.Formatter.formatShortFileSize(this, store.storageUsageBytes())
            column.addView(text("$used used on this device", 10, R.color.qp_muted, false)
                .apply { setPadding(dp(2), dp(12), 0, 0) })
        }

        if (isPicker && !fileChooserSelectFolders) {
            val footer = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(9), dp(16), dp(12))
                setBackgroundColor(getColor(R.color.qp_surface))
                elevation = dp(8).toFloat()
            }
            footer.addView(text(
                if (chooserSelection.size == 1) "1 file selected"
                else "${chooserSelection.size} files selected",
                11, R.color.qp_muted, true
            ).apply { setPadding(dp(2), 0, 0, dp(7)) })
            val actionLabel = when {
                pickerPreparingSelection -> "Preparing selected documents…"
                fileChooserAllowsMultiple && chooserSelection.isNotEmpty() ->
                    "Add selected files (${chooserSelection.size})"
                fileChooserAllowsMultiple -> "Add selected files (0)"
                chooserSelection.isNotEmpty() -> "Add selected file"
                else -> "Select a file to continue"
            }
            footer.addView(button(actionLabel, true).apply {
                minHeight = dp(48)
                isEnabled = !pickerPreparingSelection && chooserSelection.isNotEmpty()
                setOnClickListener {
                    chooseFiles(chooserSelection, chooserSelection.map(::printBatchGroupName))
                }
                if (pickerPreparingSelection) alpha = 0.75f
            }, LinearLayout.LayoutParams(-1, dp(48)))
            root.addView(footer, LinearLayout.LayoutParams(-1, -2))
        }
        return root
    }

    private fun addLibraryEntries(parentView: LinearLayout, entries: List<File>, isPicker: Boolean, depth: Int) {
        entries.forEach { entry ->
            if (!isPicker || entry.isDirectory || (!fileChooserSelectFolders && DocumentNamePolicy.isPrintable(entry))) {
                parentView.addView(entryView(entry, isPicker, depth), linearParams())
                if (entry.isDirectory && expandedFolderPaths.contains(entry.canonicalPath) && depth < MAX_TREE_DEPTH) {
                    val children = runCatching { store.list(entry).toList() }.getOrDefault(emptyList())
                    if (children.isNotEmpty()) addLibraryEntries(parentView, children, isPicker, depth + 1)
                }
            }
        }
    }

    private fun entryView(file: File, isPicker: Boolean, depth: Int = 0, showActions: Boolean = true): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8 + depth * 15), dp(7), dp(5), dp(7))
            minimumHeight = dp(52)
            background = roundedDrawable(
                if (file.isDirectory && expandedFolderPaths.contains(file.canonicalPath)) getColor(R.color.qp_soft) else getColor(R.color.qp_surface),
                dp(9)
            )
        }
        val icon = ImageView(this).apply {
            setImageResource(fileIconResource(file))
            imageTintList = ColorStateList.valueOf(
                getColor(if (file.isDirectory) R.color.qp_primary else R.color.qp_muted)
            )
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(7), dp(7), dp(7), dp(7))
            background = roundedDrawable(
                getColor(if (file.isDirectory) R.color.qp_soft else R.color.qp_surface), dp(10)
            )
        }
        row.addView(icon, LinearLayout.LayoutParams(dp(38), dp(38)))
        val details = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), 0, dp(4), 0)
        }
        details.addView(text(file.name, 13, R.color.qp_text, true, translate = false).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        val info = if (file.isDirectory) {
            val count = runCatching { store.list(file).size }.getOrDefault(0)
            "$count items"
        } else android.text.format.Formatter.formatShortFileSize(this@MainActivity, file.length())
        details.addView(text(info, 10, R.color.qp_muted, false, translate = false).apply { setPadding(0, dp(2), 0, 0) })
        row.addView(details, LinearLayout.LayoutParams(0, -2, 1f))

        if (file.isDirectory) {
            val expanded = expandedFolderPaths.contains(file.canonicalPath)
            val chevron = ImageView(this).apply {
                setImageResource(R.drawable.ic_chevron_right)
                imageTintList = ColorStateList.valueOf(getColor(R.color.qp_muted))
                rotation = if (expanded) 90f else 0f
                contentDescription = if (expanded) "Collapse ${file.name}" else "Expand ${file.name}"
                setPadding(dp(7), dp(7), dp(7), dp(7))
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    if (!expandedFolderPaths.add(file.canonicalPath)) expandedFolderPaths.remove(file.canonicalPath)
                    refreshLibrary()
                }
            }
            row.addView(chevron, LinearLayout.LayoutParams(dp(38), dp(40)))
            if (isPicker && fileChooserSelectFolders) {
                val selected = CheckBox(this).apply {
                    isChecked = chooserSelectedFolderPaths.contains(file.canonicalPath)
                    contentDescription = AndroidCustomerLocale.translate(this@MainActivity, "Select folder ") + file.name
                    buttonTintList = ColorStateList.valueOf(getColor(R.color.qp_primary))
                    setOnCheckedChangeListener { _, checked -> setChooserFolderSelected(file, checked) }
                }
                row.addView(selected, LinearLayout.LayoutParams(dp(40), dp(40)))
            }
        } else if (isPicker && !fileChooserSelectFolders) {
            val selected = CheckBox(this).apply {
                isChecked = chooserSelectedFilePaths.contains(file.canonicalPath)
                isEnabled = !pickerPreparingSelection
                contentDescription = AndroidCustomerLocale.translate(this@MainActivity, "Select ") + file.name
                setOnCheckedChangeListener { _, checked -> setChooserFileSelected(file, checked) }
            }
            row.addView(selected, LinearLayout.LayoutParams(dp(40), dp(40)))
        } else if (!isPicker && showActions && librarySelectionMode) {
            val selected = CheckBox(this).apply {
                isChecked = selectedFilePaths.contains(file.canonicalPath)
                contentDescription = AndroidCustomerLocale.translate(this@MainActivity, "Select ") + file.name
                buttonTintList = ColorStateList.valueOf(getColor(R.color.qp_primary))
                setOnCheckedChangeListener { _, checked ->
                    if (checked) selectedFilePaths.add(file.canonicalPath) else selectedFilePaths.remove(file.canonicalPath)
                    refreshLibrary()
                }
            }
            row.addView(selected, LinearLayout.LayoutParams(dp(38), dp(40)))
        }

        if (!isPicker && showActions && !librarySelectionMode) {
            val more = ImageView(this).apply {
                setImageResource(R.drawable.ic_more_vertical)
                imageTintList = ColorStateList.valueOf(getColor(R.color.qp_muted))
                contentDescription = AndroidCustomerLocale.translate(this@MainActivity, "More options for ") + file.name
                setPadding(dp(8), dp(8), dp(8), dp(8))
                isClickable = true
                isFocusable = true
                setOnClickListener { showEntryMenu(this, file) }
            }
            row.addView(more, LinearLayout.LayoutParams(dp(36), dp(40)))
        }
        row.setOnClickListener {
            when {
                !isPicker && showActions && librarySelectionMode && file.isFile -> {
                    val path = file.canonicalPath
                    if (!selectedFilePaths.add(path)) selectedFilePaths.remove(path)
                    refreshLibrary()
                }
                file.isDirectory && isPicker && fileChooserSelectFolders ->
                    setChooserFolderSelected(file, !chooserSelectedFolderPaths.contains(file.canonicalPath))
                file.isDirectory -> {
                    if (isPicker) pickerPath = store.pathOf(file) else folderPath = store.pathOf(file)
                    refreshLibrary(preserveScroll = false)
                }
                isPicker && !fileChooserSelectFolders -> setChooserFileSelected(
                    file, !chooserSelectedFilePaths.contains(file.canonicalPath)
                )
                isPicker -> chooseFile(file)
                else -> openDocument(file)
            }
        }
        if (!isPicker && showActions && file.isDirectory && !librarySelectionMode) {
            row.setOnLongClickListener { showEntryMenu(row, file); true }
        } else if (!isPicker && showActions && !librarySelectionMode) {
            row.setOnLongClickListener {
                val clip = ClipData.newPlainText("SmartPrint item order", file.name)
                row.startDragAndDrop(clip, View.DragShadowBuilder(row), file.canonicalPath, 0)
            }
            row.setOnDragListener { _, event ->
                when (event.action) {
                    android.view.DragEvent.ACTION_DRAG_STARTED ->
                        event.clipDescription?.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN) == true
                    android.view.DragEvent.ACTION_DRAG_ENTERED -> { row.alpha = 0.65f; true }
                    android.view.DragEvent.ACTION_DRAG_EXITED -> { row.alpha = 1f; true }
                    android.view.DragEvent.ACTION_DROP -> {
                        val sourcePath = event.localState as? String
                        val source = sourcePath?.let(::File)
                        if (source != null) {
                            try {
                                if (store.moveBefore(source, file)) {
                                    selectedFilePaths.remove(source.canonicalPath)
                                    showFiles()
                                }
                            } catch (e: Exception) { toast("Could not reorder: " + message(e)) }
                        }
                        true
                    }
                    android.view.DragEvent.ACTION_DRAG_ENDED -> { row.alpha = 1f; true }
                    else -> true
                }
            }
        }
        return row
    }

    private fun fileIconResource(file: File): Int {
        if (file.isDirectory) return R.drawable.ic_folder
        val mediaType = DocumentNamePolicy.mimeType(file)
        return when (mediaType) {
            "application/pdf" -> R.drawable.ic_file_pdf
            "image/jpeg", "image/png", "image/webp", "image/bmp", "image/gif" -> R.drawable.ic_file_image
            else -> R.drawable.ic_file
        }
    }

    private fun showEntryMenu(anchor: View, file: File) {
        val mediaType = if (file.isFile) DocumentNamePolicy.mimeType(file) else null
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        if (!file.isDirectory) actions += "Open" to { openDocument(file, mediaType) }
        if (mediaType != null && DocumentNamePolicy.supportsInAppViewer(mediaType)) {
            actions += "Open with another app" to { openDocumentExternally(file, mediaType) }
        }
        if (mediaType == "application/pdf") {
            actions += "Edit PDF" to { showPdfEditor(file) }
        }
        actions += "Rename" to {
            nameDialog("Rename", file.name) { name ->
                try {
                    store.rename(file, name)
                    selectedFilePaths.remove(file.canonicalPath)
                    expandedFolderPaths.remove(file.canonicalPath)
                    showFiles()
                } catch (e: Exception) { toast("Rename failed: " + message(e)) }
            }
        }
        actions += (if (file.isDirectory) "Export folder" else "Export") to {
            if (file.isDirectory) { exportFolder = file; exportTree.launch(null) }
            else { exportFile = file; exportOne.launch(file.name) }
        }
        actions += "Move to folder" to { showMoveDestinationPicker(file) }
        val siblings = file.parentFile?.let { store.list(it) }.orEmpty()
        val position = siblings.indexOfFirst { it.canonicalPath == file.canonicalPath }
        if (position > 0) actions += "Move earlier" to {
            try { store.reorder(file, -1); showFiles() }
            catch (e: Exception) { toast("Reorder failed: " + message(e)) }
        }
        if (position >= 0 && position < siblings.lastIndex) actions += "Move later" to {
            try { store.reorder(file, 1); showFiles() }
            catch (e: Exception) { toast("Reorder failed: " + message(e)) }
        }
        if (!file.isDirectory) actions += "Share" to { shareDocument(file, mediaType) }
        actions += "Delete" to {
            showConfirmSheet(
                if (file.isDirectory) "Delete folder?" else "Delete file?",
                "This removes the local copy.",
                "Delete",
                destructive = true
            ) {
                try {
                    store.delete(file)
                    selectedFilePaths.remove(file.canonicalPath)
                    expandedFolderPaths.remove(file.canonicalPath)
                    showFiles()
                } catch (e: Exception) { toast("Delete failed: " + message(e)) }
            }
        }
        showOptionSheet(if (file.isDirectory) "Folder actions" else "File actions", actions)
    }

    private fun showMoveDestinationPicker(file: File) {
        val sourcePath = runCatching { store.pathOf(file) }.getOrDefault("")
        val currentParent = file.parentFile?.let { store.pathOf(it) }.orEmpty()
        val destinations = mutableListOf("")
        store.root.walkTopDown()
            .filter { it.isDirectory && it.canonicalPath != store.root.canonicalPath }
            .take(MAX_TREE_FILES)
            .forEach { directory ->
                val path = runCatching { store.pathOf(directory) }.getOrNull() ?: return@forEach
                if (path != currentParent &&
                    !(file.isDirectory && (path == sourcePath || path.startsWith("$sourcePath/")))) {
                    destinations.add(path)
                }
            }
        val labels = destinations.map { if (it.isBlank()) "My Files" else it.replace("/", "  /  ") }
        val actions = labels.mapIndexed { index, label ->
            label to {
                try {
                    store.move(file, destinations[index])
                    selectedFilePaths.remove(file.canonicalPath)
                    expandedFolderPaths.remove(file.canonicalPath)
                    showFiles()
                } catch (e: Exception) { toast("Move failed: " + message(e)) }
            }
        }
        showOptionSheet("Move to folder", actions)
    }

    private fun showMoveDestinationPicker(files: List<File>) {
        showMoveDestinationPicker(files, "Move selected files to folder", includeCurrentFolder = false)
    }

    private fun showMoveDestinationPicker(
        files: List<File>,
        title: String,
        includeCurrentFolder: Boolean
    ) {
        val candidates = files.filter { it.isFile && it.exists() }
        if (candidates.isEmpty()) {
            toast("Select files that are still available in My Files.")
            return
        }
        val destinations = mutableListOf<String>()
        store.root.walkTopDown()
            .filter { it.isDirectory }
            .take(MAX_TREE_FILES)
            .forEach { directory ->
                val path = runCatching { store.pathOf(directory) }.getOrNull() ?: return@forEach
                val alreadyContainsEveryFile = candidates.all { file ->
                    file.parentFile?.canonicalPath == directory.canonicalPath
                }
                if (includeCurrentFolder || !alreadyContainsEveryFile) destinations.add(path)
            }
        val actions = destinations.distinct().map { path ->
            val label = if (path.isBlank()) "My Files" else "My Files  /  " + path.replace("/", "  /  ")
            label to { moveSelectedFiles(candidates, path) }
        }
        if (actions.isEmpty()) {
            toast("No other destination folders are available.")
        } else {
            showOptionSheet(title, actions)
        }
    }

    private fun moveSelectedFiles(files: List<File>, destinationPath: String) {
        try {
            val destination = store.folder(destinationPath)
            val moving = files.filter { it.parentFile?.canonicalPath != destination.canonicalPath }
            if (moving.isEmpty()) {
                selectedFilePaths.removeAll(files.map { it.canonicalPath }.toSet())
                if (selectedFilePaths.isEmpty()) librarySelectionMode = false
                folderPath = destinationPath
                showFiles()
                toast("The files are already in this folder.")
                return
            }
            val conflicts = moving.filter { File(destination, it.name).exists() }
            if (conflicts.isNotEmpty()) {
                toast("A file with the same name already exists in this folder. Choose another destination.")
                return
            }
            var moved = 0
            val failures = mutableListOf<String>()
            moving.forEach { file ->
                try {
                    store.move(file, destinationPath)
                    selectedFilePaths.remove(file.canonicalPath)
                    moved++
                } catch (error: Exception) {
                    failures += file.name
                }
            }
            if (selectedFilePaths.isEmpty()) librarySelectionMode = false
            folderPath = destinationPath
            showFiles()
            val summary = if (failures.isEmpty()) {
                "Moved $moved file${if (moved == 1) "" else "s"} to ${if (destinationPath.isBlank()) "My Files" else destinationPath}."
            } else {
                "Moved $moved file${if (moved == 1) "" else "s"}; ${failures.size} could not be moved."
            }
            toast(summary)
        } catch (error: Exception) {
            toast("Move failed: " + message(error))
        }
    }

    private fun exportSelected(files: List<File>) {
        if (files.isEmpty()) return
        archiveFiles = files.toList()
        selectedFilePaths.clear()
        exportArchive.launch("Smart Print files ${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date())}.zip")
    }

    private fun preparePrintBatch(files: List<File>) {
        val orderedFiles = files.toList()
        val output = File(cacheDir, "SmartPrint-batch-${System.currentTimeMillis()}.pdf")
        val destinationPath = orderedFiles.firstOrNull()?.parentFile?.let { store.pathOf(it) }.orEmpty()
        toast("Preparing your PDF…")
        Thread {
            try {
                val pages = DocumentBatchComposer.compose(applicationContext, orderedFiles, output)
                val name = "Smart Print document ${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date())}.pdf"
                val saved = FileInputStream(output).use { store.importFile(it, name, destinationPath) }
                runOnUiThread {
                    folderPath = destinationPath
                    clearLibrarySelection()
                    showFiles()
                    toast("PDF created with $pages pages. Choose a folder to keep it in My Files.")
                    showMoveDestinationPicker(listOf(saved), "Save PDF in folder", includeCurrentFolder = true)
                }
            } catch (e: Exception) {
                runOnUiThread { toast("PDF creation failed: " + message(e)) }
            } finally {
                output.delete()
            }
        }.start()
    }

    private fun showPdfEditor(file: File) {
        try {
            require(file.isFile && DocumentNamePolicy.isPdf(file)) {
                "Only saved PDFs can be edited here."
            }
            val pages = DocumentBatchComposer.pageEdits(file).toMutableList()
            editingPdf = file
            renderPdfEditor(file, pages)
        } catch (e: Exception) {
            toast("Could not open the PDF editor: ${message(e)}")
        }
    }

    private fun renderPdfEditor(file: File, pages: MutableList<PdfPageEdit>) {
        pickerMode = false
        clearLibrarySelection()
        setToolbarPage("Edit PDF")
        setToolbarBackAction("Back to My Files") { showFiles() }
        setBottomNavigationVisible(false)
        content.removeAllViews()

        val scroll = ScrollView(this).apply { isFillViewport = true; clipToPadding = false }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(24))
        }
        scroll.addView(column)

        column.addView(text(file.name, 15, R.color.qp_text, true, translate = false))
        column.addView(text(
            "Rasterized copy · Original kept.",
            11, R.color.qp_muted, false
        ).apply { setPadding(0, dp(4), 0, dp(12)) })
        column.addView(button("Save copy", true).apply {
            setOnClickListener { savePdfEdits(file, pages.toList()) }
        }, linearParams().apply { bottomMargin = dp(12) })

        pages.forEachIndexed { position, page ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(9), dp(8), dp(7), dp(8))
                background = roundedDrawable(getColor(R.color.qp_card), dp(11), getColor(R.color.qp_outline))
            }
            val pageHeader = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val pageMark = TextView(this).apply {
                text = (position + 1).toString()
                textSize = 13f
                gravity = Gravity.CENTER
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(getColor(R.color.qp_primary))
                background = roundedDrawable(getColor(R.color.qp_soft), dp(9))
            }
            pageHeader.addView(pageMark, LinearLayout.LayoutParams(dp(36), dp(40)))
            val meta = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), 0, dp(6), 0)
            }
            meta.addView(text("Page ${position + 1}", 12, R.color.qp_text, true))
            meta.addView(text(
                if (page.rotationDegrees == 0) "Original" else "${page.rotationDegrees}°",
                10, R.color.qp_muted, false
            ).apply { setPadding(0, dp(2), 0, 0) })
            pageHeader.addView(meta, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(pageHeader, linearParams())

            // Keep every page action on its own full-width row. A horizontal
            // action strip below the metadata avoids clipping the final action
            // on narrow phones while preserving generous touch targets.
            val actions = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            actions.addView(button("View", false).apply {
                minHeight = dp(42)
                minWidth = dp(0)
                contentDescription = AndroidCustomerLocale.translate(this@MainActivity, "Preview page ${position + 1}")
                setOnClickListener {
                    try {
                        showImageSheet("Page ${position + 1}", DocumentBatchComposer.renderPagePreview(file, page))
                    } catch (e: Exception) {
                        toast("Preview failed: ${message(e)}")
                    }
                }
            }, LinearLayout.LayoutParams(0, dp(42), 1f))
            actions.addView(button("↻", false).apply {
                minHeight = dp(42)
                minWidth = dp(0)
                contentDescription = AndroidCustomerLocale.translate(this@MainActivity, "Rotate page ${position + 1}")
                setOnClickListener {
                    pages[position] = page.copy(rotationDegrees = (page.rotationDegrees + 90) % 360)
                    renderPdfEditor(file, pages)
                }
            }, LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginStart = dp(4) })
            actions.addView(button("↑", false).apply {
                minHeight = dp(42)
                minWidth = dp(0)
                contentDescription = AndroidCustomerLocale.translate(this@MainActivity, "Move page ${position + 1} up")
                isEnabled = position > 0
                alpha = if (position > 0) 1f else 0.4f
                setOnClickListener {
                    if (position > 0) {
                        val value = pages.removeAt(position)
                        pages.add(position - 1, value)
                        renderPdfEditor(file, pages)
                    }
                }
            }, LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginStart = dp(4) })
            actions.addView(button("↓", false).apply {
                minHeight = dp(42)
                minWidth = dp(0)
                contentDescription = AndroidCustomerLocale.translate(this@MainActivity, "Move page ${position + 1} down")
                isEnabled = position < pages.lastIndex
                alpha = if (position < pages.lastIndex) 1f else 0.4f
                setOnClickListener {
                    if (position < pages.lastIndex) {
                        val value = pages.removeAt(position)
                        pages.add(position + 1, value)
                        renderPdfEditor(file, pages)
                    }
                }
            }, LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginStart = dp(4) })
            actions.addView(button("×", false).apply {
                minHeight = dp(42)
                minWidth = dp(0)
                contentDescription = AndroidCustomerLocale.translate(this@MainActivity, "Remove page ${position + 1}")
                setOnClickListener {
                    if (pages.size <= 1) {
                        toast("A PDF needs one page.")
                    } else {
                        pages.removeAt(position)
                        renderPdfEditor(file, pages)
                    }
                }
            }, LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginStart = dp(4) })
            row.addView(actions, LinearLayout.LayoutParams(-1, dp(42)).apply { topMargin = dp(8) })
            row.setOnLongClickListener {
                showConfirmSheet("Remove page?", "The original stays unchanged.", "Remove", destructive = true) {
                    if (pages.size <= 1) {
                        toast("A PDF needs one page.")
                    } else {
                        pages.removeAt(position)
                        renderPdfEditor(file, pages)
                    }
                }
                true
            }
            column.addView(row, linearParams().apply { bottomMargin = dp(5) })
        }
        column.addView(text("Swipe-free · Use arrows to reorder.", 10, R.color.qp_muted, false)
            .apply { setPadding(dp(2), dp(8), 0, 0) })
        content.addView(scroll, frameParams())
    }

    /**
     * Ask once when leaving the PDF, after all per-page rotations are accumulated.
     * Copy and replace are separate, explicit choices. Discard never writes to disk.
     */
    private fun showPdfExitDecision(
        source: File,
        rotations: Map<Int, Int>,
        afterExit: () -> Unit
    ) {
        if (rotations.isEmpty()) {
            afterExit()
            return
        }
        val changedPages = rotations.keys.sorted().joinToString(", ") { (it + 1).toString() }
        val (dialog, root) = sheetRoot(
            "Save PDF changes?",
            "${rotations.size} page(s) rotated · Pages $changedPages. Choose how to keep these changes."
        )
        val status = text(
            "The 50 MB print-batch limit does not apply to PDF rotation. Page content stays vector and is not rasterized.",
            11,
            R.color.qp_muted,
            false
        ).apply { setPadding(0, dp(4), 0, dp(9)) }
        root.addView(status, linearParams())

        fun addChoice(
            title: String,
            detail: String,
            primary: Boolean = false,
            destructive: Boolean = false,
            action: () -> Unit
        ) {
            val card = MaterialCardView(this).apply {
                radius = dp(13).toFloat()
                strokeWidth = dp(1)
                strokeColor = getColor(R.color.qp_outline)
                setCardBackgroundColor(getColor(R.color.qp_card))
                cardElevation = dp(1).toFloat()
                isClickable = true
                isFocusable = true
                contentDescription = title
            }
            val body = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(13), dp(10), dp(13), dp(10))
            }
            body.addView(text(
                title,
                13,
                if (destructive) R.color.qp_danger else if (primary) R.color.qp_primary else R.color.qp_text,
                true
            ))
            body.addView(text(detail, 10, R.color.qp_muted, false).apply {
                setPadding(0, dp(3), 0, 0)
            })
            card.addView(body)
            card.setOnClickListener {
                if (!isFinishing && !isDestroyed) action()
            }
            root.addView(card, linearParams().apply { bottomMargin = dp(7) })
        }

        addChoice(
            "Save as a copy",
            "Create a separate rotated PDF. The original remains unchanged.",
            primary = true
        ) {
            dialog.dismiss()
            val progressDialog = showPdfSaveProgressSheet(
                "Saving a separate PDF copy",
                "Creating a high-quality copy. The original remains unchanged."
            )
            saveRotatedPdfChanges(
                source, rotations, replaceOriginal = false, afterExit = afterExit,
                progressDialog = progressDialog
            )
        }
        addChoice(
            "Update original PDF",
            "Replace this PDF with the rotated pages. This changes the existing file.",
            destructive = true
        ) {
            dialog.dismiss()
            showConfirmSheet(
                "Replace original PDF?",
                "This permanently updates ${source.name}. SmartPrint validates the new PDF and stages a recovery backup before replacing the original.",
                "Replace original",
                destructive = true
            ) {
                val progressDialog = showPdfSaveProgressSheet(
                    "Updating the original PDF",
                    "Applying page rotations without rasterizing document content."
                )
                saveRotatedPdfChanges(
                    source, rotations, replaceOriginal = true, afterExit = afterExit,
                    progressDialog = progressDialog
                )
            }
        }
        addChoice(
            "Discard changes",
            "Leave the PDF exactly as it was before this editing session."
        ) {
            dialog.dismiss()
            afterExit()
            toast("PDF rotations discarded.")
        }
        root.addView(button("Continue editing", false).apply {
            minHeight = dp(42)
            setOnClickListener { dialog.dismiss() }
        }, linearParams().apply { topMargin = dp(2) })
        dialog.show()
    }

    private fun showPdfSaveProgressSheet(title: String, detail: String): BottomSheetDialog {
        val (dialog, root) = sheetRoot(title, detail)
        val progress = ProgressBar(this).apply {
            isIndeterminate = true
        }
        root.addView(progress, LinearLayout.LayoutParams(dp(34), dp(34)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(7)
            bottomMargin = dp(5)
        })
        root.addView(text("Preparing document…", 11, R.color.qp_muted, false).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(3), 0, 0)
        }, linearParams())
        dialog.setCancelable(false)
        dialog.setCanceledOnTouchOutside(false)
        dialog.show()
        return dialog
    }

    /**
     * PDFBox performs a disk-backed metadata rewrite. Existing PDF page streams,
     * fonts and embedded images are not rendered into bitmaps or recompressed.
     * The source remains untouched until the selected save action is complete.
     */
    private fun saveRotatedPdfChanges(
        source: File,
        rotations: Map<Int, Int>,
        replaceOriginal: Boolean,
        afterExit: () -> Unit,
        progressDialog: BottomSheetDialog
    ) {
        val output = try {
            store.createDerivedPdfTempFile()
        } catch (error: Exception) {
            progressDialog.dismiss()
            toast("Could not prepare PDF storage: ${message(error)}")
            return
        }
        Thread({
            try {
                val pageCount = DocumentBatchComposer.rotatePages(this, source, rotations, output)
                require(output.isFile && output.length() > 0L && DocumentNamePolicy.isPdf(output)) {
                    "The rotated PDF did not pass validation."
                }

                val result = if (replaceOriginal) {
                    // Keep the reader and pending edits available if validation, disk-space
                    // checks or the atomic replacement fail. Exit only after the swap succeeds.
                    store.replacePdfContents(source, output)
                    source
                } else {
                    val destination = source.parentFile?.let(store::pathOf).orEmpty()
                    store.finalizeDerivedPdf(
                        output,
                        "${source.nameWithoutExtension}_rotated.pdf",
                        destination
                    )
                }

                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        progressDialog.dismiss()
                        afterExit()
                        toast(
                            if (replaceOriginal) {
                                "Updated ${result.name} · $pageCount pages. PDF quality preserved."
                            } else {
                                "Saved ${result.name} · $pageCount pages. Original unchanged."
                            }
                        )
                    }
                }
            } catch (error: Exception) {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        progressDialog.dismiss()
                        toast("Could not save PDF rotations: ${message(error)}. Your pending edits remain open.")
                    }
                }
            } finally {
                output.delete()
            }
        }, "SmartPrint-PDF-rotation-save").start()
    }

    private fun savePdfEdits(source: File, edits: List<PdfPageEdit>) {
        val output = File(cacheDir, "SmartPrint-edited-${System.currentTimeMillis()}.pdf")
        val destinationPath = source.parentFile?.let { store.pathOf(it) }.orEmpty()
        toast("Saving a new edited PDF…")
        Thread {
            try {
                val pageCount = DocumentBatchComposer.editPdf(source, edits, output)
                val editedName = "${source.nameWithoutExtension}_edited.pdf"
                val saved = FileInputStream(output).use { store.importFile(it, editedName, destinationPath) }
                runOnUiThread {
                    folderPath = destinationPath
                    editingPdf = null
                    showFiles()
                    toast("Saved ${saved.name} with $pageCount pages. The original PDF is unchanged.")
                }
            } catch (e: Exception) {
                runOnUiThread { toast("Could not save edited PDF: ${message(e)}") }
            } finally {
                output.delete()
            }
        }.start()
    }

    private fun sheetRoot(title: String, subtitle: String? = null): Pair<BottomSheetDialog, LinearLayout> {
        val dialog = BottomSheetDialog(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), dp(22))
            background = GradientDrawable().apply { setColor(getColor(R.color.qp_card)); cornerRadius = dp(22).toFloat(); setStroke(dp(1), getColor(R.color.qp_outline)) }
        }
        val handle = View(this).apply {
            background = roundedDrawable(getColor(R.color.qp_outline), dp(2))
        }
        root.addView(handle, LinearLayout.LayoutParams(dp(36), dp(4)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(15)
        })
        root.addView(text(title, 18, R.color.qp_text, true))
        subtitle?.takeIf { it.isNotBlank() }?.let {
            root.addView(text(it, 12, R.color.qp_muted, false).apply {
                setPadding(0, dp(5), 0, dp(12))
            })
        } ?: run { root.addView(View(this), LinearLayout.LayoutParams(1, dp(10))) }
        dialog.setContentView(root)
        return dialog to root
    }

    private fun showOptionSheet(title: String, actions: List<Pair<String, () -> Unit>>) {
        val (dialog, root) = sheetRoot(title)
        val scroll = ScrollView(this).apply { isFillViewport = false }
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        actions.forEach { (label, action) ->
            val item = button(label, false).apply {
                minHeight = dp(46)
                gravity = Gravity.CENTER_VERTICAL
                setOnClickListener { dialog.dismiss(); action() }
            }
            list.addView(item, linearParams().apply { bottomMargin = dp(6) })
        }
        scroll.addView(list)
        // Bound the destination list to the visible sheet. A wrap-content
        // ScrollView can otherwise measure to the full height of hundreds of
        // folders, leaving later buttons below the screen and untappable.
        val maxListHeight = (resources.displayMetrics.heightPixels * 0.52f).toInt().coerceAtLeast(dp(180))
        val desiredListHeight = (actions.size.coerceAtLeast(1) * dp(52)).coerceAtMost(maxListHeight)
        root.addView(scroll, LinearLayout.LayoutParams(-1, desiredListHeight))
        root.addView(button("Cancel", false).apply {
            minHeight = dp(42)
            setOnClickListener { dialog.dismiss() }
        }, linearParams().apply { topMargin = dp(6) })
        dialog.show()
    }

    private fun showConfirmSheet(
        title: String,
        detail: String,
        confirmLabel: String,
        destructive: Boolean = false,
        onConfirm: () -> Unit
    ) {
        val (dialog, root) = sheetRoot(title, detail)
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        actions.addView(button("Cancel", false).apply {
            minHeight = dp(44)
            setOnClickListener { dialog.dismiss() }
        }, LinearLayout.LayoutParams(0, dp(44), 1f))
        actions.addView(button(confirmLabel, true).apply {
            minHeight = dp(44)
            if (destructive) {
                backgroundTintList = ColorStateList.valueOf(getColor(R.color.qp_danger))
                setTextColor(getColor(R.color.qp_danger_content))
            }
            setOnClickListener { dialog.dismiss(); onConfirm() }
        }, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginStart = dp(8) })
        root.addView(actions, linearParams().apply { topMargin = dp(12) })
        dialog.show()
    }

    private fun showImageSheet(title: String, bitmap: android.graphics.Bitmap) {
        val (dialog, root) = sheetRoot(title)
        val preview = ImageView(this).apply {
            setImageBitmap(bitmap)
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(4), dp(6), dp(4), dp(6))
        }
        root.addView(preview, LinearLayout.LayoutParams(-1, -2))
        root.addView(button("Close", false).apply {
            minHeight = dp(42)
            setOnClickListener { dialog.dismiss() }
        }, linearParams().apply { topMargin = dp(8) })
        dialog.setOnDismissListener { if (!bitmap.isRecycled) bitmap.recycle() }
        dialog.show()
    }

    private fun nameDialog(title: String, initial: String, onSave: (String) -> Unit) {
        val (dialog, root) = sheetRoot(title)
        val input = EditText(this).apply {
            setSingleLine(true)
            setText(initial)
            setSelection(text.length)
            hint = AndroidCustomerLocale.translate(this@MainActivity, "Name")
            textSize = 14f
            setTextColor(getColor(R.color.qp_text))
            setHintTextColor(getColor(R.color.qp_muted))
            background = roundedDrawable(getColor(R.color.qp_surface), dp(11), getColor(R.color.qp_outline))
            setPadding(dp(12), dp(11), dp(12), dp(11))
        }
        root.addView(input, linearParams())
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(button("Cancel", false).apply {
            minHeight = dp(44)
            setOnClickListener { dialog.dismiss() }
        }, LinearLayout.LayoutParams(0, dp(44), 1f))
        actions.addView(button("Save", true).apply {
            minHeight = dp(44)
            setOnClickListener {
                val value = input.text.toString().trim()
                if (value.isBlank()) {
                    input.error = "Enter a name"
                    return@setOnClickListener
                }
                dialog.dismiss()
                onSave(value)
            }
        }, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginStart = dp(8) })
        root.addView(actions, linearParams().apply { topMargin = dp(12) })
        dialog.show()
    }

    private fun addPrivateSecurityWatermark(container: FrameLayout) {
        val securityMark = TextView(this).apply {
            text = AndroidCustomerLocale.translate(this@MainActivity, "SMARTPRINT · SHOP PRINT ONLY · PRIVATE PREVIEW")
            textSize = 9f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            letterSpacing = 0.12f
            gravity = Gravity.CENTER
            setTextColor(android.graphics.Color.argb(45, 38, 52, 78))
            rotation = -28f
            isClickable = false
            isFocusable = false
            includeFontPadding = false
        }
        container.addView(
            securityMark,
            FrameLayout.LayoutParams(-1, dp(48), Gravity.CENTER)
        )
    }

    private fun addPrivatePreviewWatermarks(container: FrameLayout) {
        addPrivateSecurityWatermark(container)
        val brandMark = TextView(this).apply {
            text = "SmartPrint by QuantaEdge"
            textSize = 10f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            letterSpacing = 0.08f
            gravity = Gravity.CENTER
            setTextColor(android.graphics.Color.argb(190, 28, 43, 69))
            background = roundedDrawable(android.graphics.Color.argb(90, 255, 255, 255), dp(5))
            setPadding(dp(8), dp(5), dp(8), dp(5))
            isClickable = false
            isFocusable = false
        }
        container.addView(
            brandMark,
            FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                leftMargin = dp(10)
                rightMargin = dp(10)
                bottomMargin = dp(10)
            }
        )
    }

    private fun roundedDrawable(fillColor: Int, radiusDp: Int, strokeColor: Int? = null): android.graphics.drawable.GradientDrawable =
        android.graphics.drawable.GradientDrawable().apply {
            setColor(fillColor)
            cornerRadius = dp(radiusDp).toFloat()
            strokeColor?.let { setStroke(dp(1), it) }
        }

    private fun ensureWebView(): WebView {
        webView?.let { return it }
        // Capture the Activity context before entering WebViewClient callbacks.
        val customerLocaleContext = applicationContext
        val view = WebView(this).apply {
            setBackgroundColor(getColor(R.color.qp_surface))
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        // The portal owns an explicit Light/Dark palette. Do not let WebView's
        // algorithmic darkening independently recolour controls or surfaces.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            androidx.webkit.WebSettingsCompat.setAlgorithmicDarkeningAllowed(view.settings, false)
        }
        view.settings.userAgentString = "${view.settings.userAgentString} SmartPrintAndroid/1"
        // Never trust the QR-selected route as a credential-sharing origin.
        // The bridge is pinned to the configured service origin for this build.
        val trustedPage = Uri.parse(BuildConfig.SERVICE_BASE_URL)
        val trustedOrigin = "${trustedPage.scheme}://${trustedPage.authority}"
        val offlinePhotoStudioOrigin = "https://$OFFLINE_PHOTO_STUDIO_ASSET_HOST"
        photoStudioAssetLoader = WebViewAssetLoader.Builder()
            .setDomain(OFFLINE_PHOTO_STUDIO_ASSET_HOST)
            .addPathHandler("/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()
        val themeBootstrapPlan = WebViewThemeBootstrapPolicy.create(
            documentStartScriptAvailable = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT),
            webMessageListenerAvailable = WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)
        )
        // This interface exposes only four appearance operations and no account,
        // session, document, network or filesystem capabilities. It is independent
        // of WEB_MESSAGE_LISTENER support, so old WebView providers can persist theme.
        if (themeBootstrapPlan.installThemeJavascriptInterface) {
            view.addJavascriptInterface(ThemePreferenceJavascriptInterface(), "SmartPrintThemeNative")
        }
        if (themeBootstrapPlan.injectAtDocumentStart) {
            WebViewCompat.addDocumentStartJavaScript(
                view,
                SmartPrintThemeWebBootstrap.script() + AndroidCustomerLocale.documentStartScript(this),
                setOf(trustedOrigin, offlinePhotoStudioOrigin)
            )
            webViewThemeBootstrapInstalled = true
        }
        if (trustedPage.scheme in setOf("https", "http") && trustedPage.host != null &&
            themeBootstrapPlan.webMessageListenerAvailable) {
            WebViewCompat.addWebMessageListener(
                view,
                "SmartPrintNative",
                setOf(trustedOrigin, offlinePhotoStudioOrigin)
            ) { _, message, sourceOrigin, isMainFrame, replyProxy ->
                // Only the configured service origin and fixed packaged Photo Studio origin and the top-level document may use this bridge.
                val data = message.data.orEmpty()
                val serviceOrigin = sourceOrigin.scheme == trustedPage.scheme &&
                    sourceOrigin.host.equals(trustedPage.host, true) &&
                    sourceOrigin.port == trustedPage.port
                val offlineStudioOrigin = sourceOrigin.scheme.equals("https", true) &&
                    sourceOrigin.host.equals(OFFLINE_PHOTO_STUDIO_ASSET_HOST, true) &&
                    (sourceOrigin.port == -1 || sourceOrigin.port == 443) &&
                    isOfflinePhotoStudioPageUrl(webView?.url)
                if (isMainFrame && (serviceOrigin || offlineStudioOrigin)) {
                    if (offlineStudioOrigin && !isAllowedOfflinePhotoStudioBridgeMessage(data)) {
                        replyProxy.postMessage("PHOTO_LIBRARY_FAILED|This action is not available from the offline Photo Studio page.")
                    } else if (data == "requestLocalNetworkAccess" && serviceOrigin)  {
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed) requestLocalNetworkAccess(replyProxy)
                            else runCatching { replyProxy.postMessage("localNetworkAccess:denied") }
                        }
                    } else {
                        val parts = data.split("|", limit = 3)
                        val previewParts = if (data.startsWith("previewCustomerPdf|")) {
                            data.split("|", limit = 7)
                        } else emptyList()
                        val photoStudioLibraryCommand =
                            data == "listPhotoStudioDocuments" ||
                            data.startsWith("savePhotoStudioDocument|") ||
                            data.startsWith("updatePhotoStudioDocument|") ||
                            data.startsWith("getPhotoStudioPreviewPage|") ||
                            data.startsWith("getPhotoStudioSource|") ||
                            data.startsWith("renamePhotoStudioDocument|") ||
                            data.startsWith("deletePhotoStudioDocument|")
                        val photoStudioRouteActive = privatePhotoStudioPageOpen &&
                            isPhotoStudioScreenUrl(webView?.url)
                        when {
                            data == "releaseStudioUploadFiles" || data == "releasePhotoStudioUploadFiles" -> {
                                runOnUiThread {
                                    if (!isFinishing && !isDestroyed) {
                                        // Remove only decrypted, short-lived picker copies for both studios.
                                        // The encrypted ID/Photo Studio vault entries remain untouched.
                                        releaseStudioUploadFiles()
                                        replyProxy.postMessage("OK")
                                    }
                                }
                            }
                            photoStudioLibraryCommand && !photoStudioRouteActive -> {
                                replyProxy.postMessage("PHOTO_LIBRARY_FAILED|Open the dedicated Photo Studio screen to access private documents.")
                            }
                            parts.size == 2 && parts[0] == "setPhotoStudioOpen" &&
                                parts[1] in setOf("on", "off") -> {
                                runOnUiThread {
                                    if (!isFinishing && !isDestroyed) {
                                        photoStudioOpen = parts[1] == "on"
                                        if (parts[1] == "off") photoStudioCaptureAllowed = false
                                        applySensitiveWindowProtection()
                                        replyProxy.postMessage("OK")
                                    }
                                }
                            }
                            parts.size == 2 && parts[0] == "setSensitivePreview" &&
                                parts[1] in setOf("on", "off") -> {
                                runOnUiThread {
                                    if (!isFinishing && !isDestroyed) {
                                        photoStudioCaptureAllowed = parts[1] == "off"
                                        applySensitiveWindowProtection()
                                        replyProxy.postMessage("OK")
                                    }
                                }
                            }
                            previewParts.size in 3..7 && previewParts[0] == "previewCustomerPdf" &&
                                isCustomerUploadPdfPreviewToken(previewParts[1]) && previewParts[2].toIntOrNull() != null -> {
                                val token = previewParts[1]
                                // The requested index now identifies an output sheet, not a source PDF page.
                                val sheetIndex = previewParts[2].toInt()
                                val pagesPerSheet = previewParts.getOrNull(3)?.toIntOrNull() ?: 1
                                val paperSize = previewParts.getOrNull(4)?.takeIf {
                                    it in setOf("A4", "A3", "A5", "LETTER", "LEGAL")
                                } ?: "A4"
                                val orientation = previewParts.getOrNull(5)?.takeIf {
                                    it in setOf("AUTO", "PORTRAIT", "LANDSCAPE")
                                } ?: "AUTO"
                                val pagesPerSheetDirection = previewParts.getOrNull(6)?.takeIf {
                                    it in setOf(
                                        "RightBottom", "BottomRight", "LeftBottom", "BottomLeft",
                                        "RightTop", "TopRight", "LeftTop", "TopLeft"
                                    )
                                } ?: "RightBottom"
                                if (pagesPerSheet !in 1..500) {
                                    replyProxy.postMessage("CUSTOMER_PDF_PREVIEW_FAILED|$token|Invalid pages-per-sheet value.")
                                } else {
                                    runOnUiThread {
                                        if (!isFinishing && !isDestroyed) {
                                            customerUploadPdfPreviewOpen = true
                                            customerUploadPdfPreviewSensitive = token in customerUploadPdfPreviewSensitiveTokens
                                            applySensitiveWindowProtection()
                                            renderCustomerPdfPreview(
                                                token, sheetIndex, pagesPerSheet, paperSize, orientation,
                                                pagesPerSheetDirection, replyProxy
                                            )
                                        }
                                    }
                                }
                            }
                            data == "closeCustomerPdfPreview" -> {
                                runOnUiThread {
                                    cancelCustomerPdfPreviewRender()
                                    customerUploadPdfPreviewOpen = false
                                    customerUploadPdfPreviewSensitive = false
                                    applySensitiveWindowProtection()
                                    replyProxy.postMessage("OK")
                                }
                            }
                            parts.size == 3 && parts[0] == "saveCustomerPaymentQr" -> {
                                val rawName = parts[1].take(100)
                                val safeName = rawName.replace(Regex("[^A-Za-z0-9._-]"), "-")
                                    .let { if (it.endsWith(".png", true)) it else "$it.png" }
                                val bytes = runCatching {
                                    android.util.Base64.decode(parts[2], android.util.Base64.DEFAULT)
                                }.getOrNull()
                                val validPng = bytes != null && bytes.size in 8..1_000_000 &&
                                    bytes.copyOfRange(0, 8).contentEquals(
                                        byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
                                    )
                                if (!validPng || pendingCustomerPaymentQrBytes != null) {
                                    bytes?.fill(0)
                                    replyProxy.postMessage("CUSTOMER_PAYMENT_QR_FAILED|The QR image is invalid or another save is already in progress.")
                                } else {
                                    runOnUiThread {
                                        if (!isFinishing && !isDestroyed) {
                                            pendingCustomerPaymentQrBytes = bytes
                                            pendingCustomerPaymentQrReply = replyProxy
                                            runCatching { saveCustomerPaymentQr.launch(safeName) }.onFailure { error ->
                                                pendingCustomerPaymentQrBytes?.fill(0)
                                                pendingCustomerPaymentQrBytes = null
                                                pendingCustomerPaymentQrReply = null
                                                replyProxy.postMessage("CUSTOMER_PAYMENT_QR_FAILED|" + (error.message ?: "Could not open the save dialog."))
                                            }
                                        } else {
                                            bytes?.fill(0)
                                        }
                                    }
                                }
                            }
                            data.startsWith("savePhotoStudioDocument|") -> {
                                Thread {
                                    val response = try {
                                        val payload = JSONObject(data.substringAfter('|'))
                                        val pdfBytes = android.util.Base64.decode(payload.getString("pdfBase64"), android.util.Base64.DEFAULT)
                                        val sourceBytes = android.util.Base64.decode(payload.getString("sourceBase64"), android.util.Base64.DEFAULT)
                                        try {
                                            val output = photoStudioStore.savePreparedOutput(pdfBytes, sourceBytes, payload)
                                            val id = output.name.removePrefix(PhotoStudioStore.FILE_PREFIX).removeSuffix(".spph")
                                            "PHOTO_SAVED|$id"
                                        } finally {
                                            pdfBytes.fill(0)
                                            sourceBytes.fill(0)
                                        }
                                    } catch (error: Exception) {
                                        "PHOTO_SAVE_FAILED|" + message(error)
                                    }
                                    runOnUiThread {
                                        if (!isFinishing && !isDestroyed) replyProxy.postMessage(response)
                                    }
                                }.start()
                            }
                            data == "listPhotoStudioDocuments" -> {
                                Thread {
                                    val response = try {
                                        val library = org.json.JSONArray().apply {
                                            photoStudioStore.listPrepared().forEach { file ->
                                                val metadata = photoStudioStore.readMetadata(file)
                                                put(JSONObject(metadata.toString()).apply {
                                                    put("id", file.name.removePrefix(PhotoStudioStore.FILE_PREFIX).removeSuffix(".spph"))
                                                    put("sizeBytes", file.length())
                                                    photoStudioStore.createThumbnailBase64(file)?.let { put("thumbnailBase64", it) }
                                                })
                                            }
                                        }
                                        "PHOTO_LIBRARY|" + library.toString()
                                    } catch (error: Exception) {
                                        "PHOTO_LIBRARY_FAILED|" + message(error)
                                    }
                                    runOnUiThread {
                                        if (!isFinishing && !isDestroyed) replyProxy.postMessage(response)
                                    }
                                }.start()
                            }
                            parts.size == 3 && parts[0] == "updatePhotoStudioDocument" -> {
                                Thread {
                                    val response = try {
                                        val payload = JSONObject(parts[2])
                                        val pdfBytes = android.util.Base64.decode(payload.getString("pdfBase64"), android.util.Base64.DEFAULT)
                                        val sourceBytes = android.util.Base64.decode(payload.getString("sourceBase64"), android.util.Base64.DEFAULT)
                                        try {
                                            photoStudioStore.updatePreparedOutput(parts[1], pdfBytes, sourceBytes, payload)
                                            "PHOTO_UPDATED|" + parts[1]
                                        } finally {
                                            pdfBytes.fill(0)
                                            sourceBytes.fill(0)
                                        }
                                    } catch (error: Exception) {
                                        "PHOTO_UPDATE_FAILED|" + message(error)
                                    }
                                    runOnUiThread {
                                        if (!isFinishing && !isDestroyed) replyProxy.postMessage(response)
                                    }
                                }.start()
                            }
                            parts.size == 3 && parts[0] == "getPhotoStudioPreviewPage" -> {
                                Thread {
                                    val response = try {
                                        val file = photoStudioStore.findById(parts[1]) ?: error("This private photo sheet is no longer available.")
                                        val pageIndex = parts[2].toIntOrNull() ?: error("Choose a valid preview page.")
                                        val image = photoStudioStore.renderPageBase64(file, pageIndex, 1200)
                                            ?: error("The requested private preview page could not be rendered.")
                                        "PHOTO_PREVIEW_PAGE|" + parts[1] + "|" + pageIndex + "|" + image
                                    } catch (error: Exception) {
                                        "PHOTO_PREVIEW_FAILED|" + message(error)
                                    }
                                    runOnUiThread {
                                        if (!isFinishing && !isDestroyed) replyProxy.postMessage(response)
                                    }
                                }.start()
                            }
                            parts.size == 2 && parts[0] == "getPhotoStudioSource" -> {
                                Thread {
                                    val response = try {
                                        val file = photoStudioStore.findById(parts[1]) ?: error("This private photo sheet is no longer available.")
                                        val metadata = photoStudioStore.readMetadata(file)
                                        val source = photoStudioStore.readOriginalPhoto(file)
                                        try {
                                            val payload = JSONObject()
                                                .put("metadata", metadata)
                                                .put("sourceBase64", android.util.Base64.encodeToString(source, android.util.Base64.NO_WRAP))
                                            "PHOTO_SOURCE|" + payload.toString()
                                        } finally {
                                            source.fill(0)
                                        }
                                    } catch (error: Exception) {
                                        "PHOTO_SOURCE_FAILED|" + message(error)
                                    }
                                    runOnUiThread {
                                        if (!isFinishing && !isDestroyed) replyProxy.postMessage(response)
                                    }
                                }.start()
                            }
                            parts.size == 3 && parts[0] == "renamePhotoStudioDocument" -> {
                                Thread {
                                    val response = try {
                                        val file = photoStudioStore.findById(parts[1]) ?: error("This private photo sheet is no longer available.")
                                        photoStudioStore.renamePrepared(file, parts[2])
                                        "PHOTO_RENAMED|" + parts[1]
                                    } catch (error: Exception) {
                                        "PHOTO_RENAME_FAILED|" + message(error)
                                    }
                                    runOnUiThread {
                                        if (!isFinishing && !isDestroyed) replyProxy.postMessage(response)
                                    }
                                }.start()
                            }
                            parts.size == 2 && parts[0] == "deletePhotoStudioDocument" -> {
                                Thread {
                                    val response = try {
                                        val file = photoStudioStore.findById(parts[1]) ?: error("This private photo sheet is no longer available.")
                                        photoStudioStore.deletePrepared(file)
                                        "PHOTO_DELETED|" + parts[1]
                                    } catch (error: Exception) {
                                        "PHOTO_DELETE_FAILED|" + message(error)
                                    }
                                    runOnUiThread {
                                        if (!isFinishing && !isDestroyed) replyProxy.postMessage(response)
                                    }
                                }.start()
                            }
                            parts.size == 2 && parts[0] == "retainCustomerPdfPreviews" -> {
                                runOnUiThread {
                                    if (!isFinishing && !isDestroyed) {
                                        retainCustomerUploadPdfPreviews(parts[1])
                                        replyProxy.postMessage("OK")
                                    }
                                }
                            }
                            else -> Thread {
                        val response = try {
                            when {
                                message.data == "getCustomerAccessToken" -> {
                                    var auth = customerAccountStore.read()
                                    if (auth != null && CustomerAccountClient.accessTokenIsExpired(auth)) {
                                        auth = CustomerAccountClient.refresh(BuildConfig.SERVICE_BASE_URL, auth)
                                        customerAccountStore.save(auth)
                                    }
                                    auth?.accessToken.orEmpty()
                                }
                                parts.size == 2 && parts[0] == "getCustomerPrintSession" && isActiveStationCode(parts[1]) ->
                                    customerPrintSessionStore.read(parts[1]).orEmpty()
                                parts.size == 3 && parts[0] == "saveCustomerPrintSession" && isActiveStationCode(parts[1]) -> {
                                    customerPrintSessionStore.save(parts[1], parts[2]); "OK"
                                }
                                parts.size == 3 && parts[0] == "setCustomerShopProfile" && isActiveStationCode(parts[1]) ->
                                    saveCustomerShopProfile(parts[2])
                                parts.size == 2 && parts[0] == "clearCustomerPrintSession" && isActiveStationCode(parts[1]) -> {
                                    customerPrintSessionStore.clear(parts[1]); "OK"
                                }
                                parts.size == 2 && parts[0] == "setTheme" &&
                                    parts[1] in setOf("light", "dark") -> {
                                    val selected = if (parts[1] == "dark") SmartPrintTheme.DARK else SmartPrintTheme.LIGHT
                                    runOnUiThread { SmartPrintThemePreference.save(this@MainActivity, selected) }
                                    "OK"
                                }
                                else -> ""
                            }
                        } catch (_: Exception) { "" }
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed) replyProxy.postMessage(response)
                        }
                        }.start()
                        }
                    }
                }
            }
        }
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowContentAccess = true
            allowFileAccess = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            // The print page is HTTPS, but the paired Agent intentionally exposes
            // its private-LAN status/upload API over HTTP. WebView's compatibility
            // mixed-content mode blocks active fetch() calls to that endpoint.
            // Cleartext is enabled at the WebView engine only because every HTTP
            // request is subsequently denied by shouldInterceptRequest unless it
            // matches the strict private-IP / TCP 17842 / Agent-route allowlist.
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            safeBrowsingEnabled = true
        }
        CookieManager.getInstance().setAcceptCookie(true)
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val uri = request.url
                return when (uri.scheme?.lowercase(Locale.ROOT)) {
                    "https" -> when {
                        isOfflinePhotoStudioAssetUrl(uri) -> false
                        uri.host.equals(portalHost, true) -> false
                        else -> { launchExternal(uri); true }
                    }
                    "upi", "tel", "mailto" -> { launchExternal(uri); true }
                    "intent" -> { launchIntent(uri.toString()); true }
                    "http" -> !(allowedAgentLocalEndpoint(uri, request.method, request.requestHeaders) || allowedLocalDevelopmentEndpoint(uri))
                    // Android's WebView does not render PDF iframe documents. The
                    // customer form opens selected PDFs in the existing native reader.
                    "about" -> false
                    else -> true
                }
            }
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val uri = request.url
                if (uri.host.equals(OFFLINE_PHOTO_STUDIO_ASSET_HOST, true)) {
                    return photoStudioAssetLoader?.shouldInterceptRequest(uri)
                        ?: WebResourceResponse(
                            "text/plain", "UTF-8", 404, "Not Found", emptyMap(),
                            ByteArrayInputStream("Bundled Photo Studio asset not found.".toByteArray())
                        )
                }
                if (uri.scheme.equals("http", true) &&
                    !allowedAgentLocalEndpoint(uri, request.method, request.requestHeaders) &&
                    !allowedLocalDevelopmentEndpoint(uri)) {
                    return WebResourceResponse(
                        "text/plain", "UTF-8", 403, "Blocked by Smart Print", emptyMap(),
                        ByteArrayInputStream("Only the selected private-LAN development portal and paired-Agent status/upload endpoints are allowed over HTTP.".toByteArray())
                    )
                }
                return super.shouldInterceptRequest(view, request)
            }
            override fun onPageFinished(view: WebView, url: String) {
                super.onPageFinished(view, url)
                if (privatePhotoStudioPageOpen && isPhotoStudioScreenUrl(url)) {
                    photoStudioLoadingOverlay?.let { overlay ->
                        (overlay.parent as? ViewGroup)?.removeView(overlay)
                    }
                    photoStudioLoadingOverlay = null
                    photoStudioLoadFailed = false
                }
                val loadedUrl = runCatching { Uri.parse(url) }.getOrNull() ?: return
                val isTrustedServicePage = loadedUrl.scheme.equals(trustedPage.scheme, true) &&
                    loadedUrl.host.equals(trustedPage.host, true) &&
                    loadedUrl.port == trustedPage.port
                val isOfflinePhotoStudio = isOfflinePhotoStudioPageUrl(url)
                if (!isTrustedServicePage && !isOfflinePhotoStudio) return

                if (!webViewThemeBootstrapInstalled) {
                    // Fallback for WebView providers without DOCUMENT_START_SCRIPT.
                    // Reconcile saved preferences without forcing a reload or erasing
                    // a newer selection made inside the embedded portal.
                    view.evaluateJavascript(SmartPrintThemeWebBootstrap.script() + AndroidCustomerLocale.documentStartScript(customerLocaleContext), null)
                } else if (SmartPrintThemePreference.hasExplicitSelection(customerLocaleContext)) {
                    // Reconcile restored/cached pages (e.g. WebView.restoreState after theme toggle)
                    // so React state never stays stuck on the previous theme.
                    view.evaluateJavascript(SmartPrintThemeWebBootstrap.syncFromNativeScript(), null)
                }
            }
            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: android.webkit.WebResourceError
            ) {
                super.onReceivedError(view, request, error)
                if (request.isForMainFrame && privatePhotoStudioPageOpen &&
                    isPhotoStudioScreenUrl(request.url.toString())) {
                    showPhotoStudioLoadError("Check your connection and try again.")
                }
            }
            override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: android.net.http.SslError) {
                handler.cancel()
                if (privatePhotoStudioPageOpen && isPhotoStudioScreenUrl(view.url)) {
                    showPhotoStudioLoadError(
                        "The secure connection failed. Your saved photo sheets remain on this device."
                    )
                } else {
                    toast("The shop connection could not be verified securely.")
                }
            }
        }
        view.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView,
                callback: ValueCallback<Array<Uri>>,
                params: FileChooserParams
            ): Boolean {
                cancelActiveChooserPreparation()
                fileCallback?.onReceiveValue(null)
                fileCallback = callback
                fileChooserReturnToPhotoStudio =
                    privatePhotoStudioPageOpen && isPhotoStudioScreenUrl(webView.url)
                fileChooserSelectFolders = params.acceptTypes.any { accepted ->
                    accepted.split(',').any { it.trim().equals(FOLDER_PICKER_ACCEPT, ignoreCase = true) }
                }
                fileChooserAllowsMultiple = fileChooserSelectFolders ||
                    params.mode == FileChooserParams.MODE_OPEN_MULTIPLE
                chooserSelectedFilePaths.clear()
                chooserSelectedFolderPaths.clear()
                showPicker()
                return true
            }
        }
        webView = view
        return view
    }

    private fun isActiveStationCode(candidate: String): Boolean {
        val activeCode = portalUrl?.let { Uri.parse(it).lastPathSegment } ?: return false
        return candidate.matches(Regex("^[A-Za-z0-9_-]{32}$")) && candidate == activeCode
    }

    private fun saveCustomerShopProfile(encodedProfile: String): String {
        val profile = JSONObject(Uri.decode(encodedProfile))
        val name = profile.optString("displayName").trim().take(100)
            .ifBlank { "Connected shop" }
        val logo = profile.optString("logoUrl").trim().takeIf {
            it.isNotBlank() && it != "null"
        }?.take(2048)
        val accent = profile.optString("accentColor").trim().takeIf {
            it.matches(Regex("^#[0-9A-Fa-f]{6}$"))
        }
        getSharedPreferences("smartprint.customer.last-shop", MODE_PRIVATE).edit()
            .putString("shopDisplayName", name)
            .putString("shopLogoUrl", logo)
            .putString("shopAccentColor", accent)
            .apply()
        runOnUiThread {
            shopDisplayName = name
            shopLogoUrl = logo
            shopAccentColor = accent
            if (!isFinishing && !isDestroyed && ::navigation.isInitialized &&
                navigation.selectedItemId == HOME) showHome()
        }
        return "OK"
    }

    private fun loadShopLogo(imageView: ImageView) {
        val raw = shopLogoUrl?.takeIf { it.isNotBlank() } ?: return
        val service = Uri.parse(BuildConfig.SERVICE_BASE_URL)
        val target = try { URL(URL(BuildConfig.SERVICE_BASE_URL), raw) } catch (_: Exception) { return }
        val targetUri = Uri.parse(target.toString())
        val targetHost = targetUri.host?.lowercase(Locale.ROOT) ?: return
        val servicePort = if (service.port == -1) 443 else service.port
        val targetPort = if (targetUri.port == -1) 443 else targetUri.port
        val sameServiceOrigin = targetHost.equals(service.host, true) && targetPort == servicePort
        if (!targetUri.scheme.equals("https", true) ||
            targetUri.userInfo != null || targetUri.fragment != null ||
            (!sameServiceOrigin && (targetPort != 443 || isPrivateOrLocalLogoHost(targetHost)))) return
        imageView.tag = raw
        Thread {
            val bitmap = try {
                val connection = target.openConnection() as? HttpURLConnection
                    ?: return@Thread
                try {
                    connection.instanceFollowRedirects = false
                    connection.connectTimeout = 5000
                    connection.readTimeout = 5000
                    connection.useCaches = false
                    connection.setRequestProperty("Accept", "image/png,image/jpeg,image/webp")
                    connection.connect()
                    val contentType = connection.contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
                    if (connection.responseCode != 200 ||
                        contentType !in setOf("image/png", "image/jpeg", "image/webp") ||
                        connection.contentLengthLong > 2L * 1024L * 1024L) {
                        null
                    } else {
                        val bytes = connection.inputStream.use { input ->
                            val output = ByteArrayOutputStream()
                            val buffer = ByteArray(8192)
                            var total = 0
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                total += count
                                if (total > 2 * 1024 * 1024) return@use ByteArray(0)
                                output.write(buffer, 0, count)
                            }
                            output.toByteArray()
                        }
                        if (bytes.isEmpty()) null else {
                            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) null else {
                                val sample = maxOf(1, maxOf(bounds.outWidth, bounds.outHeight) / 512)
                                BitmapFactory.decodeByteArray(
                                    bytes, 0, bytes.size,
                                    BitmapFactory.Options().apply { inSampleSize = sample }
                                )
                            }
                        }
                    }
                } finally {
                    connection.disconnect()
                }
            } catch (_: Exception) { null }
            if (bitmap != null) runOnUiThread {
                if (!isFinishing && !isDestroyed && imageView.tag == raw) {
                    imageView.setPadding(0, 0, 0, 0)
                    imageView.contentDescription = AndroidCustomerLocale.translate(this@MainActivity, "Connected shop logo")
                    imageView.setImageBitmap(bitmap)
                } else bitmap.recycle()
            }
        }.start()
    }

    private fun addNativeAdPlacement(parent: LinearLayout, placement: String) {
        val serviceBase = BuildConfig.SERVICE_BASE_URL.trimEnd('/')
        if (serviceBase.isBlank()) return
        val insertionIndex = parent.childCount
        Thread {
            val campaign = try {
                val endpoint = URL(serviceBase + "/api/v1/advertising/active?placement=" + placement)
                val connection = endpoint.openConnection() as? HttpURLConnection
                    ?: return@Thread
                try {
                    connection.instanceFollowRedirects = false
                    connection.connectTimeout = 5000
                    connection.readTimeout = 5000
                    connection.useCaches = false
                    connection.setRequestProperty("Accept", "application/json")
                    connection.connect()
                    if (connection.responseCode != 200 ||
                        !connection.contentType.orEmpty().substringBefore(';').trim()
                            .equals("application/json", true) ||
                        connection.contentLengthLong > 64 * 1024) {
                        null
                    } else {
                        val bytes = connection.inputStream.use { input ->
                            val output = ByteArrayOutputStream()
                            val buffer = ByteArray(4096)
                            var total = 0
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                total += count
                                if (total > 64 * 1024) return@use ByteArray(0)
                                output.write(buffer, 0, count)
                            }
                            output.toByteArray()
                        }
                        if (bytes.isEmpty()) null else JSONObject(String(bytes, Charsets.UTF_8))
                    }
                } finally {
                    connection.disconnect()
                }
            } catch (_: Exception) { null } ?: return@Thread

            val campaignId = campaign.optString("id").takeIf { it.isNotBlank() } ?: return@Thread
            val advertiser = campaign.optString("advertiserName").takeIf { it.isNotBlank() } ?: "Advertiser"
            val headline = campaign.optString("headline").takeIf { it.isNotBlank() } ?: return@Thread
            val body = campaign.optString("body").takeIf { it.isNotBlank() }.orEmpty()
            val destination = campaign.optString("destinationUrl")
            val imagePath = campaign.optString("imageUrl")
            val imageTarget = try { URL(URL(serviceBase + "/"), imagePath) } catch (_: Exception) { return@Thread }
            val serviceUri = Uri.parse(serviceBase)
            val imageUri = Uri.parse(imageTarget.toString())
            val servicePort = if (serviceUri.port == -1) 443 else serviceUri.port
            val imagePort = if (imageUri.port == -1) 443 else imageUri.port
            if (!imageUri.scheme.equals(serviceUri.scheme, true) ||
                !imageUri.host.equals(serviceUri.host, true) ||
                imagePort != servicePort ||
                imageUri.userInfo != null ||
                imageUri.fragment != null ||
                !imageUri.path.orEmpty().startsWith("/api/v1/advertising/creatives/")) return@Thread

            val bitmap = try {
                val connection = imageTarget.openConnection() as? HttpURLConnection
                    ?: return@Thread
                try {
                    connection.instanceFollowRedirects = false
                    connection.connectTimeout = 5000
                    connection.readTimeout = 5000
                    connection.useCaches = false
                    connection.setRequestProperty("Accept", "image/jpeg,image/png,image/webp")
                    connection.connect()
                    val contentType = connection.contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
                    if (connection.responseCode != 200 ||
                        contentType !in setOf("image/jpeg", "image/png", "image/webp") ||
                        connection.contentLengthLong > 3L * 1024L * 1024L) {
                        null
                    } else {
                        val bytes = connection.inputStream.use { input ->
                            val output = ByteArrayOutputStream()
                            val buffer = ByteArray(8192)
                            var total = 0
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                total += count
                                if (total > 3 * 1024 * 1024) return@use ByteArray(0)
                                output.write(buffer, 0, count)
                            }
                            output.toByteArray()
                        }
                        if (bytes.isEmpty()) null else {
                            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) null else {
                                val sample = maxOf(1, maxOf(bounds.outWidth, bounds.outHeight) / 640)
                                BitmapFactory.decodeByteArray(
                                    bytes, 0, bytes.size,
                                    BitmapFactory.Options().apply { inSampleSize = sample }
                                )
                            }
                        }
                    }
                } finally {
                    connection.disconnect()
                }
            } catch (_: Exception) { null } ?: return@Thread

            runOnUiThread {
                if (isFinishing || isDestroyed || !parent.isAttachedToWindow) {
                    bitmap.recycle()
                    return@runOnUiThread
                }
                val cardAd = card().apply {
                    radius = dp(14).toFloat()
                    cardElevation = dp(1).toFloat()
                    strokeWidth = dp(1)
                    strokeColor = getColor(R.color.qp_outline)
                    setCardBackgroundColor(getColor(R.color.qp_card))
                    isClickable = true
                    isFocusable = true
                    contentDescription = AndroidCustomerLocale.translate(this@MainActivity, "Sponsored: ") + headline
                }
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(10), dp(10), dp(10), dp(10))
                }
                val isCard = campaign.optString("format") == "CARD"
                val adImage = ImageView(this).apply {
                    setImageBitmap(bitmap)
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    contentDescription = null
                    background = roundedDrawable(getColor(R.color.qp_soft), dp(8))
                }
                row.addView(adImage, LinearLayout.LayoutParams(
                    if (isCard) dp(76) else dp(112),
                    if (isCard) dp(76) else dp(58)
                ))
                val copy = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(11), 0, dp(5), 0)
                }
                copy.addView(text(AndroidCustomerLocale.translate(this, "SPONSORED · ") + advertiser, 8, R.color.qp_muted, true, translate = false))
                copy.addView(text(headline, 12, R.color.qp_text, true, translate = false).apply {
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setPadding(0, dp(3), 0, 0)
                })
                if (body.isNotBlank()) {
                    copy.addView(text(body, 10, R.color.qp_muted, false, translate = false).apply {
                        maxLines = 2
                        ellipsize = android.text.TextUtils.TruncateAt.END
                        setPadding(0, dp(3), 0, 0)
                    })
                }
                row.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
                row.addView(text("↗", 20, R.color.qp_muted, true))
                cardAd.addView(row)
                cardAd.setOnClickListener {
                    trackNativeAdEvent(serviceBase, campaignId, "CLICK")
                    try {
                        val target = Uri.parse(destination)
                        if (target.scheme.equals("https", true) && target.userInfo == null) {
                            startActivity(Intent(Intent.ACTION_VIEW, target))
                        }
                    } catch (_: Exception) {
                        toast("This advertisement link could not be opened.")
                    }
                }
                parent.addView(
                    cardAd,
                    insertionIndex.coerceIn(0, parent.childCount),
                    linearParams().apply { bottomMargin = dp(11) }
                )
                trackNativeAdEvent(serviceBase, campaignId, "IMPRESSION")
            }
        }.start()
    }

    private fun trackNativeAdEvent(serviceBase: String, campaignId: String, eventType: String) {
        Thread {
            val connection = try {
                URL(serviceBase.trimEnd('/') + "/api/v1/advertising/" + campaignId + "/events")
                    .openConnection() as? HttpURLConnection
            } catch (_: Exception) { null } ?: return@Thread
            try {
                connection.instanceFollowRedirects = false
                connection.requestMethod = "POST"
                connection.connectTimeout = 4000
                connection.readTimeout = 4000
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.setRequestProperty("Accept", "application/json")
                val payload = JSONObject().put("eventType", eventType).toString().toByteArray(Charsets.UTF_8)
                connection.outputStream.use { it.write(payload) }
                connection.responseCode
            } catch (_: Exception) {
                // Ad metrics are best-effort and never affect the customer's files or print flow.
            } finally {
                connection.disconnect()
            }
        }.start()
    }

    private fun isPrivateOrLocalLogoHost(host: String): Boolean {
        if (host == "localhost" || host.endsWith(".localhost") ||
            host.endsWith(".local") || host.endsWith(".internal") ||
            host == "::1" || host.startsWith("fc", true) ||
            host.startsWith("fd", true) || host.startsWith("fe80:", true)) return true
        val octets = host.split('.').mapNotNull { it.toIntOrNull() }
        if (octets.size != 4 || octets.any { it !in 0..255 }) return false
        return octets[0] == 0 || octets[0] == 10 || octets[0] == 127 ||
            (octets[0] == 172 && octets[1] in 16..31) ||
            (octets[0] == 169 && octets[1] == 254) ||
            (octets[0] == 192 && octets[1] == 168)
    }

    private fun clearShopProfile() {
        shopDisplayName = null
        shopLogoUrl = null
        shopAccentColor = null
        getSharedPreferences("smartprint.customer.last-shop", MODE_PRIVATE).edit()
            .remove("shopDisplayName")
            .remove("shopLogoUrl")
            .remove("shopAccentColor")
            .apply()
    }

    private fun allowedAgentLocalEndpoint(uri: Uri, method: String, headers: Map<String, String>): Boolean {
        if (uri.query != null || uri.fragment != null || uri.userInfo != null) return false
        val preflightMethod = headers.entries.firstOrNull { it.key.equals("Access-Control-Request-Method", ignoreCase = true) }
            ?.value
        return LocalAgentUploadPolicy.allows(
            uri.scheme.orEmpty(), uri.host.orEmpty(), uri.port, uri.path.orEmpty(), method, preflightMethod
        )
    }

    private fun allowedLocalDevelopmentEndpoint(uri: Uri): Boolean {
        val isolatedPhotoStudioLoopback =
            BuildConfig.PHOTO_STUDIO_QA_ENABLED &&
                (packageName == "com.quantaedge.smartprint.localqa" ||
                    packageName.startsWith("com.quantaedge.smartprint.localqa.")) &&
                uri.host.equals("127.0.0.1", true) &&
                uri.port == 3000
        return BuildConfig.DEBUG &&
            uri.scheme.equals("http", true) &&
            uri.port in setOf(3000, 8080) &&
            uri.host.equals(portalHost, true) &&
            (LocalAgentUploadPolicy.isPrivateIpv4Host(uri.host.orEmpty()) || isolatedPhotoStudioLoopback)
    }

    private fun showShopManager() {
        if (portalUrl == null) {
            showOptionSheet(
                "Shop connection",
                listOf(
                    "Scan Shop QR" to { scanQr() },
                    "Check Wi-Fi" to { scanQr(QrScanPurpose.WIFI_READINESS) }
                )
            )
            return
        }
        val shopName = shopDisplayName?.takeIf { it.isNotBlank() } ?: "this shop"
        showOptionSheet(
            "Connected to " + shopName,
            listOf(
                "Open print station" to { showPrint() },
                "Check Wi-Fi" to { scanQr(QrScanPurpose.WIFI_READINESS) },
                "Switch to another shop" to { switchShop() },
                "Disconnect this device" to {
                    showConfirmSheet(
                        "Disconnect from " + shopName + "?",
                        "This only removes the shop connection from this device. Shop orders, payments and your saved files are not deleted.",
                        "Disconnect",
                        destructive = true
                    ) { detachShop() }
                }
            )
        )
    }

    private fun detachShop() {
        val url = portalUrl
        val code = url?.let { Uri.parse(it).lastPathSegment }
            ?.takeIf { it.matches(Regex("^[A-Za-z0-9_-]{32}$")) }
        if (code != null) customerPrintSessionStore.clear(code)

        val page = webView
        if (page != null) {
            page.stopLoading()
            if (code != null) {
                val quotedCode = JSONObject.quote(code)
                page.evaluateJavascript(
                    "(function(){try{sessionStorage.removeItem('qrtoprint.customer-session');" +
                        "sessionStorage.removeItem('qrtoprint.customer-session:' + " + quotedCode +
                        ");}catch(e){}})();"
                ) {
                    page.loadUrl("about:blank")
                    page.clearHistory()
                }
            } else {
                page.loadUrl("about:blank")
                page.clearHistory()
            }
        }

        getSharedPreferences("smartprint.customer.last-shop", MODE_PRIVATE).edit()
            .remove("portalUrl")
            .remove("portalHost")
            .apply()
        portalUrl = null
        portalHost = null
        clearShopProfile()
        toolbar.menu.findItem(SWITCH_SHOP)?.isVisible = false
        showHome()
        toast("Disconnected from this shop on this device. Shop orders and payments are unchanged.")
    }

    private fun switchShop() {
        if (portalUrl == null) { scanQr(); return }
        showConfirmSheet(
            "Switch shop?",
            "Your saved files and completed shop orders stay unchanged.",
            "Scan new shop"
        ) { scanQr() }
    }

    private fun scanQr(purpose: QrScanPurpose = QrScanPurpose.SHOP_CONNECTION) {
        val intent = Intent(this, QrScannerActivity::class.java)
            .putExtra(QrScannerActivity.EXTRA_SCAN_PURPOSE, purpose.wireValue)
        val localQaPackage = packageName == "com.quantaedge.smartprint.localqa" ||
            packageName.startsWith("com.quantaedge.smartprint.localqa.")
        val pauseCameraForQa = BuildConfig.DEBUG && localQaPackage &&
            getSharedPreferences("smartprint.qa.instrumentation", MODE_PRIVATE)
                .getBoolean("pauseQrCameraForPurposeTest", false)
        if (pauseCameraForQa) {
            intent.putExtra(QrScannerActivity.EXTRA_QA_PAUSE_CAMERA, true)
        }
        scannerLauncher.launch(intent)
    }

    private fun handleScannedQr(rawValue: String?, purpose: QrScanPurpose) {
        when (val route = QrScanRoutingPolicy.route(
            rawValue = rawValue,
            purpose = purpose,
            expectedServiceUrl = BuildConfig.SERVICE_BASE_URL,
            allowLocalDevelopment = BuildConfig.DEBUG
        )) {
            is QrScanRoute.ConnectToShop -> confirmShop(route.link)
            is QrScanRoute.VerifyShopWifi -> verifyShopPhoneConnection(route.link)
            is QrScanRoute.Unsupported -> toast(route.message)
        }
    }

    private fun showShopWifiVerificationResult(title: String, detail: String, verified: Boolean): BottomSheetDialog {
        val (dialog, root) = sheetRoot(title)
        val iconFrame = FrameLayout(this).apply { background = roundedDrawable(getColor(R.color.qp_soft), dp(22)) }
        val statusIcon = ImageView(this).apply {
            setImageResource(if (verified) R.drawable.ic_wifi_verified else R.drawable.ic_wifi)
            imageTintList = ColorStateList.valueOf(getColor(if (verified) R.color.qp_primary else R.color.qp_danger))
            contentDescription = if (verified) "Wi-Fi verified" else "Wi-Fi check not completed"
        }
        iconFrame.addView(statusIcon, FrameLayout.LayoutParams(dp(30), dp(30), Gravity.CENTER))
        root.addView(iconFrame, LinearLayout.LayoutParams(dp(62), dp(62)).apply {
            gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(2); bottomMargin = dp(13)
        })
        root.addView(text(detail, 13, R.color.qp_text, false).apply {
            gravity = Gravity.CENTER; textAlignment = View.TEXT_ALIGNMENT_CENTER
            setPadding(dp(4), 0, dp(4), dp(4))
        }, linearParams())
        root.addView(text(if (verified) "Your saved shop and files are unchanged." else "Your saved shop and files have not been changed.",
            11, R.color.qp_muted, false).apply {
            gravity = Gravity.CENTER; textAlignment = View.TEXT_ALIGNMENT_CENTER
            setPadding(dp(4), dp(9), dp(4), dp(2))
        }, linearParams())
        root.addView(button("Done", true).apply {
            minHeight = dp(46); setOnClickListener { dialog.dismiss() }
        }, linearParams().apply { topMargin = dp(15) })
        dialog.setCancelable(true)
        dialog.show()
        return dialog
    }

    private fun verifyShopPhoneConnection(link: LocalPhoneTestQrLink) {
        val (progress, progressRoot) = sheetRoot(
            "Checking shop Wi-Fi",
            "Confirming that this phone can reach the selected shop computer."
        )
        val progressRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(3), 0, dp(6))
        }
        val spinner = android.widget.ProgressBar(this).apply {
            isIndeterminate = true
            indeterminateTintList = ColorStateList.valueOf(getColor(R.color.qp_primary))
        }
        progressRow.addView(spinner, LinearLayout.LayoutParams(dp(28), dp(28)))
        progressRow.addView(text("Checking this network…", 12, R.color.qp_muted, false).apply {
            setPadding(dp(12), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        progressRoot.addView(progressRow, linearParams().apply { topMargin = dp(10) })
        progress.setCancelable(false)
        progress.show()

        Thread {
            val result = try {
                val connection = URL(link.url).openConnection() as HttpURLConnection
                try {
                    connection.instanceFollowRedirects = false
                    connection.connectTimeout = 5000
                    connection.readTimeout = 5000
                    connection.requestMethod = "GET"
                    connection.useCaches = false
                    connection.setRequestProperty("Accept", "text/html")
                    connection.setRequestProperty("Cache-Control", "no-cache")
                    when (connection.responseCode) {
                        HttpURLConnection.HTTP_OK -> Pair(
                            "Shop Wi-Fi verified",
                            "This phone reached the shop computer over the selected network. The shop's phone-readiness check is now marked as passed."
                        )
                        HttpURLConnection.HTTP_FORBIDDEN -> Pair(
                            "Wrong shop network",
                            "The shop computer was reached from a network other than the one selected by the owner. Connect to the shop's selected Wi-Fi or network and scan again."
                        )
                        HttpURLConnection.HTTP_GONE -> Pair(
                            "Readiness code expired",
                            "This one-time code has expired or has already been used. Ask the shop owner to start a new phone check."
                        )
                        else -> Pair(
                            "Connection not verified",
                            "The shop computer responded with HTTP ${connection.responseCode}. Check that the phone is on the selected shop network and try a fresh code."
                        )
                    }
                } finally {
                    connection.disconnect()
                }
            } catch (_: Exception) {
                Pair(
                    "Shop computer not reachable",
                    "Connect this phone to the same Wi-Fi or network selected by the shop owner, then ask the owner to create a fresh phone-check QR code."
                )
            }

            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                progress.dismiss()
                showShopWifiVerificationResult(result.first, result.second, result.first == "Shop Wi-Fi verified")
            }
        }.start()
    }

    private fun applySensitiveWindowProtection() {
        val privateStudioCaptureBlocked =
            (photoStudioOpen || privatePhotoStudioPageOpen) && !photoStudioCaptureAllowed
        val idCaptureBlocked = idStudioScreenOpen ||
            (privateIdViewerOpen && !privateIdPreviewCaptureAllowed)
        val customerIdPreviewCaptureBlocked = customerUploadPdfPreviewOpen && customerUploadPdfPreviewSensitive
        if (privateStudioCaptureBlocked || idCaptureBlocked || customerIdPreviewCaptureBlocked) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    private fun showIdStudioHome() {
        releaseIdStudioReviewBitmap()
        if (idStudioReadOnlyView) {
            idStudioEditingFile = null
            idStudioReadOnlyView = false
        }
        idStudioScreenOpen = true
        idStudioImportSide = null
        idStudioImportFolderPath = ""
        pendingIdStudioSide = null
        privateIdViewerOpen = false
        privateIdPreviewCaptureAllowed = false
        applySensitiveWindowProtection()
        pickerMode = false
        clearLibrarySelection()
        setToolbarPage("ID Studio")
        setToolbarBackAction("Back to Home", ::showHome)
        toolbar.menu.findItem(SWITCH_SHOP)?.isVisible = false
        toolbar.menu.findItem(OPEN_WITH)?.isVisible = false
        accountAction.visibility = View.GONE
        setBottomNavigationVisible(false)
        content.removeAllViews()

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(24))
        }
        column.addView(text("SmartPrint ID Studio", 21, R.color.qp_text, true))
        column.addView(text(
            "Scan both sides. Review and save your ID privately.",
            11, R.color.qp_muted, false
        ).apply { setPadding(0, dp(3), 0, dp(8)) })
        column.addView(button("Create a new ID card", true).apply {
            setOnClickListener { startIdStudioCapture() }
        }, linearParams().apply { bottomMargin = dp(9) })

        val draftId = idStudioDraftId?.takeIf(idStudioStore::draftExists)
        if (draftId != null) {
            val nextSide = when {
                !idStudioStore.hasFront(draftId) -> "front"
                !idStudioStore.hasBack(draftId) -> "back"
                else -> "review"
            }
            val draftStatus = when (nextSide) {
                "front" -> "No side scanned yet"
                "back" -> "Front saved · Back side needed"
                else -> "Both sides saved · Ready to review"
            }
            val resumeCard = card()
            val resumeContent = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
            }
            resumeContent.addView(text("Unfinished ID setup", 12, R.color.qp_text, true))
            resumeContent.addView(text(draftStatus, 10, R.color.qp_muted, false)
                .apply { setPadding(0, dp(3), 0, dp(8)) })
            resumeContent.addView(button("Resume", false).apply {
                minHeight = dp(36)
                setOnClickListener {
                    when (nextSide) {
                        "front" -> startIdStudioSideScan("front")
                        "back" -> showIdStudioBackStep()
                        else -> showIdStudioBackStep()
                    }
                }
            }, LinearLayout.LayoutParams(-1, dp(36)))
            resumeCard.addView(resumeContent)
            column.addView(resumeCard, linearParams().apply { bottomMargin = dp(12) })
        }

        val prepared = idStudioStore.listPrepared()
        column.addView(text("Prepared ID cards", 15, R.color.qp_text, true)
            .apply { setPadding(0, dp(3), 0, dp(8)) })
        if (prepared.isEmpty()) {
            column.addView(text(
                "Prepared cards stay private here, separate from My Files and other apps.",
                12, R.color.qp_muted, false
            ).apply { setPadding(dp(2), dp(5), dp(2), dp(15)) })
        } else {
            prepared.forEach { file ->
                val metadata = runCatching { idStudioStore.readMetadata(file) }.getOrDefault(JSONObject())
                val displayName = metadata.optString("title").ifBlank { "ID card" }
                val item = card()
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(11), dp(11), dp(11), dp(11))
                }
                val thumbnail = ImageView(this).apply {
                    setImageResource(R.drawable.ic_file)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    contentDescription = AndroidCustomerLocale.translate(this@MainActivity, "ID card front preview")
                    background = roundedDrawable(getColor(R.color.qp_soft), dp(8))
                    tag = runCatching { file.canonicalPath }.getOrDefault(file.name)
                }
                loadIdStudioCardFaceThumbnail(thumbnail, file)
                row.addView(thumbnail, LinearLayout.LayoutParams(dp(88), dp(58)))
                val details = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(10), 0, dp(6), 0)
                }
                details.addView(text(displayName, 13, R.color.qp_text, true, translate = false).apply {
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
                details.addView(text(
                    "${metadata.optDouble("cardWidthMm", IdCardLayoutPolicy.DEFAULT_CARD_WIDTH_MM.toDouble()).toFloat().let { "%.1f".format(Locale.ROOT, it) }} × ${metadata.optDouble("cardHeightMm", IdCardLayoutPolicy.DEFAULT_CARD_HEIGHT_MM.toDouble()).toFloat().let { "%.1f".format(Locale.ROOT, it) }} mm · Front + back",
                    10, R.color.qp_muted, false
                ).apply { setPadding(0, dp(4), 0, 0); maxLines = 2 })
                val actions = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                actions.addView(button("View", false).apply {
                    minHeight = dp(34)
                    textSize = 11f
                    contentDescription = AndroidCustomerLocale.translate(this@MainActivity, "View ID card for $displayName")
                    setOnClickListener { viewPreparedId(file) }
                }, LinearLayout.LayoutParams(0, dp(36), 1f))
                actions.addView(button("⋮", false).apply {
                    minHeight = dp(34)
                    minWidth = dp(40)
                    contentDescription = AndroidCustomerLocale.translate(this@MainActivity, "More actions for $displayName")
                    setOnClickListener {
                        val menu = mutableListOf<Pair<String, () -> Unit>>()
                        menu += "Rename" to {
                            nameDialog("Rename ID document", displayName) { nextName ->
                                try {
                                    idStudioStore.renamePrepared(file, nextName)
                                    showIdStudioHome()
                                    toast("ID document renamed.")
                                } catch (error: Exception) {
                                    toast("Could not rename the ID document: " + message(error))
                                }
                            }
                        }
                        menu += "Edit" to { editPreparedId(file) }
                        menu += "Delete" to {
                            showConfirmSheet(
                                "Delete prepared ID?",
                                "This removes the private sheet and its saved scan from this device. It does not change a print request already sent to a shop.",
                                "Delete",
                                destructive = true
                            ) {
                                try {
                                    if (idStudioEditingFile?.canonicalPath == file.canonicalPath) {
                                        idStudioDraftId?.takeIf(idStudioStore::draftExists)?.let(idStudioStore::deleteDraft)
                                        idStudioDraftId = null
                                        idStudioEditingFile = null
                                    }
                                    idStudioStore.deletePrepared(file)
                                    showIdStudioHome()
                                    toast("Prepared ID deleted from this device.")
                                } catch (error: Exception) {
                                    toast("Could not delete the prepared ID: " + message(error))
                                }
                            }
                        }
                        showOptionSheet("ID document actions", menu)
                    }
                }, LinearLayout.LayoutParams(dp(40), dp(36)).apply { marginStart = dp(6) })
                details.addView(actions)
                row.addView(details, LinearLayout.LayoutParams(0, -2, 1f))
                item.addView(row)
                column.addView(item, linearParams().apply { bottomMargin = dp(8) })
            }
        }
        val printHelp = if (portalUrl == null) {
            "Scan a shop QR when ready, then add this saved ID in the upload form."
        } else {
            "Open the connected shop's upload form and add this saved ID."
        }
        column.addView(text(printHelp, 11, R.color.qp_muted, false)
            .apply { setPadding(dp(2), dp(12), dp(2), dp(3)) })
        content.addView(ScrollView(this).apply {
            isFillViewport = true
            addView(column)
        }, frameParams())
    }

    private fun loadIdStudioCardFaceThumbnail(target: ImageView, file: File) {
        val canonicalPath = runCatching { file.canonicalPath }.getOrNull() ?: return
        target.tag = canonicalPath
        Thread {
            val bitmap = runCatching {
                val encoded = idStudioStore.createCardFaceThumbnailBase64(file, "front")
                    ?: return@runCatching null
                val bytes = android.util.Base64.decode(encoded, android.util.Base64.DEFAULT)
                try {
                    android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                } finally {
                    bytes.fill(0)
                }
            }.getOrNull()
            runOnUiThread {
                if (bitmap == null) return@runOnUiThread
                if (isFinishing || isDestroyed || target.tag != canonicalPath) {
                    bitmap.recycle()
                } else {
                    target.setImageBitmap(bitmap)
                }
            }
        }.start()
    }

    private fun viewPreparedId(file: File) {
        if (!idStudioStore.canEditPreparedDocument(file)) {
            toast("This older ID sheet has no saved original scans. Showing its saved print sheet.")
            showDocumentViewer(file)
            return
        }
        try {
            val metadata = idStudioStore.readMetadata(file)
            idStudioEditingFile = file
            idStudioReadOnlyView = true
            idStudioFrontRotation = metadata.optInt("frontRotation", 0).takeIf { it in setOf(0, 180) } ?: 0
            idStudioBackRotation = metadata.optInt("backRotation", 0).takeIf { it in setOf(0, 180) } ?: 0
            idStudioCardWidthMm = metadata.optDouble("cardWidthMm", IdCardLayoutPolicy.DEFAULT_CARD_WIDTH_MM.toDouble()).toFloat()
            idStudioCardHeightMm = metadata.optDouble("cardHeightMm", IdCardLayoutPolicy.DEFAULT_CARD_HEIGHT_MM.toDouble()).toFloat()
            idStudioPreviewMode = "CARD"
            idStudioPreviewSide = "front"
            IdCardLayoutPolicy.calculate(idStudioCardWidthMm, idStudioCardHeightMm)
            showIdStudioReview()
        } catch (error: Exception) {
            idStudioReadOnlyView = false
            idStudioEditingFile = null
            toast("Could not open this ID: " + message(error))
            showIdStudioHome()
        }
    }

    private fun editPreparedId(file: File) {
        idStudioReadOnlyView = false
        if (!idStudioStore.canEditPreparedDocument(file)) {
            toast("This older ID sheet has no saved original scans, so it can still be viewed, renamed and printed but cannot be edited.")
            return
        }
        try {
            val metadata = idStudioStore.readMetadata(file)
            val draftId = idStudioStore.createDraft()
            val frontBytes = idStudioStore.readPreparedSideBytes(file, "front")
            val backBytes = idStudioStore.readPreparedSideBytes(file, "back")
            try {
                idStudioStore.saveScan(draftId, "front", java.io.ByteArrayInputStream(frontBytes))
                idStudioStore.saveScan(draftId, "back", java.io.ByteArrayInputStream(backBytes))
            } catch (error: Exception) {
                idStudioStore.deleteDraft(draftId)
                throw error
            } finally {
                frontBytes.fill(0)
                backBytes.fill(0)
            }
            idStudioDraftId = draftId
            idStudioEditingFile = file
            idStudioFrontRotation = metadata.optInt("frontRotation", 0).takeIf { it in setOf(0, 180) } ?: 0
            idStudioBackRotation = metadata.optInt("backRotation", 0).takeIf { it in setOf(0, 180) } ?: 0
            idStudioCardWidthMm = metadata.optDouble("cardWidthMm", IdCardLayoutPolicy.DEFAULT_CARD_WIDTH_MM.toDouble()).toFloat()
            idStudioCardHeightMm = metadata.optDouble("cardHeightMm", IdCardLayoutPolicy.DEFAULT_CARD_HEIGHT_MM.toDouble()).toFloat()
            IdCardLayoutPolicy.calculate(idStudioCardWidthMm, idStudioCardHeightMm)
            showIdStudioReview()
        } catch (error: Exception) {
            toast("Could not reopen this ID for editing: " + message(error))
            showIdStudioHome()
        }
    }

    private fun startIdStudioCapture() {
        val current = idStudioDraftId?.takeIf(idStudioStore::draftExists)
        if (current != null && (idStudioStore.hasFront(current) || idStudioStore.hasBack(current))) {
            showConfirmSheet(
                "Start a new ID scan?",
                "The unfinished scan currently saved in ID Studio will be discarded. Prepared ID cards are not affected.",
                "Discard and scan",
                destructive = true
            ) {
                try {
                    idStudioStore.deleteDraft(current)
                    idStudioEditingFile = null
                    idStudioDraftId = idStudioStore.createDraft()
                    idStudioFrontRotation = 0
                    idStudioBackRotation = 0
                    idStudioPreviewMode = "CARD"
                    idStudioPreviewSide = "front"
                    idStudioCardWidthMm = IdCardLayoutPolicy.DEFAULT_CARD_WIDTH_MM
                    idStudioCardHeightMm = IdCardLayoutPolicy.DEFAULT_CARD_HEIGHT_MM
                    showIdStudioBackStep()
                } catch (error: Exception) {
                    toast("Could not start an ID scan: " + message(error))
                    showIdStudioHome()
                }
            }
            return
        }
        idStudioEditingFile = null
        idStudioDraftId = try {
            current ?: idStudioStore.createDraft()
        } catch (error: Exception) {
            toast("Could not start an ID scan: " + message(error))
            return
        }
        idStudioFrontRotation = 0
        idStudioBackRotation = 0
        idStudioPreviewMode = "CARD"
        idStudioPreviewSide = "front"
        idStudioCardWidthMm = IdCardLayoutPolicy.DEFAULT_CARD_WIDTH_MM
        idStudioCardHeightMm = IdCardLayoutPolicy.DEFAULT_CARD_HEIGHT_MM
        showIdStudioBackStep()
    }

    private fun startIdStudioSideScan(side: String) {
        val draftId = idStudioDraftId
        if (draftId == null || !idStudioStore.draftExists(draftId)) {
            toast("Start a new ID card before taking a photo.")
            showIdStudioHome()
            return
        }
        if (side != "front" && side != "back") {
            toast("Choose the front or back side of the ID.")
            showIdStudioHome()
            return
        }
        releaseIdStudioReviewBitmap()
        idStudioImportSide = null
        idStudioImportFolderPath = ""
        pendingIdStudioSide = side
        launchIdStudioScanner(side)
    }

    private fun launchIdStudioScanner(side: String) {
        val draftId = idStudioDraftId
        if (draftId == null || !idStudioStore.draftExists(draftId)) {
            pendingIdStudioSide = null
            showIdStudioHome()
            return
        }
        pendingIdStudioSide = side
        val options = GmsDocumentScannerOptions.Builder()
            .setGalleryImportAllowed(true)
            .setPageLimit(1)
            .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
            .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
            .build()
        GmsDocumentScanning.getClient(options)
            .getStartScanIntent(this)
            .addOnSuccessListener { sender ->
                try {
                    // ML Kit owns the entire capture and review surface. No floating
                    // system window is placed over its shutter, gallery or discard controls.
                    documentScanLauncher.launch(IntentSenderRequest.Builder(sender).build())
                } catch (error: Exception) {
                    pendingIdStudioSide = null
                    toast("The ID camera could not be opened. Your saved photos are unchanged. " + message(error))
                    showIdStudioBackStep()
                }
            }
            .addOnFailureListener { error ->
                pendingIdStudioSide = null
                toast("The ID camera is unavailable. You can still import a saved photo. " + message(error))
                showIdStudioBackStep()
            }
    }

    private fun saveIdStudioScan(scan: GmsDocumentScanningResult, side: String) {
        val draftId = idStudioDraftId
        try {
            require(draftId != null && idStudioStore.draftExists(draftId)) {
                "The private ID session is no longer available. Start again."
            }
            val page = scan.pages?.firstOrNull()
                ?: error("The scanner did not return a corrected ID image. Please try again.")
            val uri = page.imageUri
                ?: error("The corrected ID image is unavailable. Please try again.")
            val input = contentResolver.openInputStream(uri)
                ?: error("The corrected ID image could not be opened.")
            input.use { idStudioStore.saveScan(draftId, side, it) }
            toast(if (side == "front") "Front photo saved privately." else "Back photo saved privately.")
            showIdStudioBackStep()
        } catch (error: Exception) {
            toast("Could not save the " + side + " photo: " + message(error))
            if (draftId != null && idStudioStore.draftExists(draftId)) showIdStudioBackStep()
            else showIdStudioHome()
        }
    }

    private fun showIdStudioPhotoSourceSheet(side: String) {
        if (side != "front" && side != "back") return
        val sideLabel = if (side == "front") "front" else "back"
        showOptionSheet(
            "Import $sideLabel photo",
            listOf(
                "Choose from SmartPrint My Files" to { showIdStudioMyFilesPicker(side) },
                "Import from phone gallery" to { launchIdStudioPhonePhotoPicker(side) }
            )
        )
    }

    private fun launchIdStudioPhonePhotoPicker(side: String) {
        val draftId = idStudioDraftId
        if (draftId == null || !idStudioStore.draftExists(draftId)) {
            toast("Start a new ID card before importing a photo.")
            showIdStudioHome()
            return
        }
        if (side != "front" && side != "back") return
        pendingIdStudioSide = side
        idStudioImportSide = null
        idStudioImportFolderPath = ""
        try {
            idStudioPhonePhotoPicker.launch(arrayOf("image/*"))
        } catch (error: Exception) {
            pendingIdStudioSide = null
            toast("Phone photos could not be opened. " + message(error))
            showIdStudioBackStep()
        }
    }

    private fun saveIdStudioPhoto(side: String, openInput: () -> java.io.InputStream?) {
        val draftId = idStudioDraftId
        try {
            require(side == "front" || side == "back") { "Choose the front or back side of the ID." }
            require(draftId != null && idStudioStore.draftExists(draftId)) {
                "The private ID session is no longer available. Start again."
            }
            val input = openInput() ?: error("The selected photo could not be opened.")
            input.use { idStudioStore.saveScan(draftId, side, it) }
            toast(if (side == "front") "Front photo saved privately." else "Back photo saved privately.")
        } catch (error: Exception) {
            toast("This photo could not be used: " + message(error))
        } finally {
            pendingIdStudioSide = null
            idStudioImportSide = null
            idStudioImportFolderPath = ""
        }
        if (draftId != null && idStudioStore.draftExists(draftId)) showIdStudioBackStep()
        else showIdStudioHome()
    }

    private fun showIdStudioMyFilesPicker(side: String, requestedPath: String = "") {
        if (idStudioDraftId?.let(idStudioStore::draftExists) != true) {
            toast("Start a new ID card before importing a photo.")
            showIdStudioHome()
            return
        }
        if (side != "front" && side != "back") {
            showIdStudioBackStep()
            return
        }
        idStudioScreenOpen = true
        idStudioImportSide = side
        pendingIdStudioSide = side
        idStudioImportFolderPath = runCatching {
            store.pathOf(store.folder(requestedPath))
        }.getOrDefault("")
        privateIdViewerOpen = false
        privateIdPreviewCaptureAllowed = false
        applySensitiveWindowProtection()
        pickerMode = false
        clearLibrarySelection()
        setToolbarPage(if (side == "front") "Choose front photo" else "Choose back photo")
        setToolbarBackAction("Back to ID capture") {
            if (idStudioImportFolderPath.isNotBlank()) {
                showIdStudioMyFilesPicker(side, parent(idStudioImportFolderPath))
            } else {
                showIdStudioBackStep()
            }
        }
        toolbar.menu.findItem(SWITCH_SHOP)?.isVisible = false
        toolbar.menu.findItem(OPEN_WITH)?.isVisible = false
        accountAction.visibility = View.GONE
        setBottomNavigationVisible(false)
        content.removeAllViews()

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(24))
        }
        column.addView(text("Choose from SmartPrint My Files", 19, R.color.qp_text, true))
        column.addView(text(
            "Only image files can be used for an ID side. Your original file stays in My Files; a protected copy is saved in ID Studio.",
            11, R.color.qp_muted, false
        ).apply { setPadding(0, dp(4), 0, dp(10)) })
        column.addView(button("Import from phone gallery instead", false).apply {
            minHeight = dp(42)
            setOnClickListener { launchIdStudioPhonePhotoPicker(side) }
        }, linearParams().apply { bottomMargin = dp(10) })

        if (idStudioImportFolderPath.isNotBlank()) {
            column.addView(button("← Up one folder", false).apply {
                minHeight = dp(38)
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                setOnClickListener {
                    showIdStudioMyFilesPicker(side, parent(idStudioImportFolderPath))
                }
            }, linearParams().apply { bottomMargin = dp(8) })
        }
        val folder = runCatching { store.folder(idStudioImportFolderPath) }.getOrNull()
        val entries = folder?.let { runCatching { store.list(it).toList() }.getOrDefault(emptyList()) }
            .orEmpty()
        val folders = entries.filter { it.isDirectory }.sortedBy { it.name.lowercase(Locale.ROOT) }
        val photos = entries.filter { it.isFile && DocumentNamePolicy.isImage(it) }
            .sortedBy { it.name.lowercase(Locale.ROOT) }
        folders.forEach { child ->
            column.addView(button("Folder  ·  ${child.name}", false).apply {
                minHeight = dp(44)
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                setOnClickListener {
                    showIdStudioMyFilesPicker(side, store.pathOf(child))
                }
            }, linearParams().apply { bottomMargin = dp(5) })
        }
        photos.forEach { photo ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(7), dp(8), dp(7))
                background = roundedDrawable(getColor(R.color.qp_card), dp(10), getColor(R.color.qp_outline))
            }
            val icon = ImageView(this).apply {
                setImageResource(R.drawable.ic_file_image)
                imageTintList = ColorStateList.valueOf(getColor(R.color.qp_primary))
                contentDescription = AndroidCustomerLocale.translate(this@MainActivity, "Photo file")
                background = roundedDrawable(getColor(R.color.qp_soft), dp(8))
                setPadding(dp(9), dp(9), dp(9), dp(9))
            }
            row.addView(icon, LinearLayout.LayoutParams(dp(42), dp(42)))
            row.addView(text(photo.name, 12, R.color.qp_text, true, translate = false).apply {
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(dp(9), 0, dp(6), 0)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(button("Use photo", true).apply {
                minHeight = dp(38)
                contentDescription = AndroidCustomerLocale.translate(this@MainActivity, "Use ${photo.name} for ID $side")
                setOnClickListener { saveIdStudioPhoto(side) { FileInputStream(photo) } }
            }, LinearLayout.LayoutParams(-2, dp(38)))
            column.addView(row, linearParams().apply { bottomMargin = dp(6) })
        }
        if (folders.isEmpty() && photos.isEmpty()) {
            column.addView(text(
                "No photos in this folder. Open another folder or import a photo from your phone.",
                12, R.color.qp_muted, false
            ).apply { setPadding(dp(3), dp(18), dp(3), dp(18)) })
        }
        content.addView(ScrollView(this).apply {
            isFillViewport = true
            addView(column)
        }, frameParams())
    }

    private fun showIdStudioBackStep() {
        val draftId = idStudioDraftId?.takeIf(idStudioStore::draftExists) ?: run {
            showIdStudioHome()
            return
        }
        val hasFront = idStudioStore.hasFront(draftId)
        val hasBack = idStudioStore.hasBack(draftId)
        releaseIdStudioReviewBitmap()
        idStudioScreenOpen = true
        idStudioImportSide = null
        idStudioImportFolderPath = ""
        privateIdViewerOpen = false
        applySensitiveWindowProtection()
        setToolbarPage("ID photos")
        setToolbarBackAction("Back to ID Studio", ::showIdStudioHome)
        toolbar.menu.findItem(SWITCH_SHOP)?.isVisible = false
        toolbar.menu.findItem(OPEN_WITH)?.isVisible = false
        accountAction.visibility = View.GONE
        setBottomNavigationVisible(false)
        content.removeAllViews()

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(24))
        }
        column.addView(text("Add photos of your ID", 21, R.color.qp_text, true))
        val instruction = when {
            hasFront && hasBack -> "Both sides are ready. Review them before preparing your A4 sheet."
            hasFront -> "Front photo saved. Add the back of your ID to continue."
            hasBack -> "Back photo saved. Add the front of your ID to continue."
            else -> "Add the front and back. You can take a new photo or choose one you already have."
        }
        column.addView(text(instruction, 12, R.color.qp_muted, false).apply {
            setPadding(0, dp(5), 0, dp(13))
        })
        column.addView(idStudioSideSourceCard("front", hasFront), linearParams().apply {
            bottomMargin = dp(9)
        })
        column.addView(idStudioSideSourceCard("back", hasBack), linearParams().apply {
            bottomMargin = dp(12)
        })
        column.addView(button(
            if (hasFront && hasBack) "Continue to review" else "Add both sides to continue",
            true
        ).apply {
            minHeight = dp(48)
            isEnabled = hasFront && hasBack
            alpha = if (isEnabled) 1f else 0.55f
            contentDescription = AndroidCustomerLocale.translate(this@MainActivity, "Continue to ID review")
            setOnClickListener {
                if (idStudioStore.hasFront(draftId) && idStudioStore.hasBack(draftId)) {
                    showIdStudioReview()
                } else {
                    toast("Add both the front and back photos first.")
                }
            }
        }, linearParams())
        column.addView(text(
            "You can replace either photo at any time before saving the ID card.",
            10, R.color.qp_muted, false
        ).apply { setPadding(dp(2), dp(9), dp(2), 0) })
        content.addView(ScrollView(this).apply {
            isFillViewport = true
            addView(column)
        }, frameParams())
    }

    private fun idStudioSideSourceCard(side: String, captured: Boolean): View {
        val title = if (side == "front") "Front side" else "Back side"
        val card = MaterialCardView(this).apply {
            radius = dp(13).toFloat()
            cardElevation = 0f
            strokeWidth = dp(1)
            strokeColor = getColor(R.color.qp_outline)
            setCardBackgroundColor(getColor(R.color.qp_card))
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        val preview = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            contentDescription = AndroidCustomerLocale.translate(this@MainActivity, "ID $side scan preview")
            background = roundedDrawable(getColor(R.color.qp_soft), dp(9))
            if (captured) loadIdStudioDraftThumbnail(this, side)
            else setImageResource(R.drawable.ic_file_image)
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        row.addView(preview, LinearLayout.LayoutParams(dp(94), dp(68)))
        val details = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(11), 0, 0, 0)
        }
        details.addView(text(title, 13, R.color.qp_text, true, translate = false))
        details.addView(text(
            if (captured) "Photo saved privately" else "No photo added yet",
            10, R.color.qp_muted, false
        ).apply { setPadding(0, dp(2), 0, dp(7)) })
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        actions.addView(button("Take photo", true).apply {
            minHeight = dp(36)
            textSize = 11f
            contentDescription = AndroidCustomerLocale.translate(this@MainActivity, "Take $side photo")
            setOnClickListener { startIdStudioSideScan(side) }
        }, LinearLayout.LayoutParams(0, dp(38), 1f))
        actions.addView(button("Import photo", false).apply {
            minHeight = dp(36)
            textSize = 11f
            contentDescription = AndroidCustomerLocale.translate(this@MainActivity, "Import $side photo")
            setOnClickListener { showIdStudioPhotoSourceSheet(side) }
        }, LinearLayout.LayoutParams(0, dp(38), 1f).apply { marginStart = dp(6) })
        details.addView(actions)
        row.addView(details, LinearLayout.LayoutParams(0, -2, 1f))
        card.addView(row, ViewGroup.LayoutParams(-1, -2))
        return card
    }

    private fun loadIdStudioDraftThumbnail(target: ImageView, side: String) {
        val draftId = idStudioDraftId?.takeIf(idStudioStore::draftExists) ?: return
        val expectedTag = "$draftId:$side"
        target.tag = expectedTag
        Thread {
            val bitmap = runCatching {
                val bytes = idStudioStore.readScanBytes(draftId, side)
                try {
                    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                        null
                    } else {
                        var sample = 1
                        while (maxOf(bounds.outWidth / sample, bounds.outHeight / sample) > 480) {
                            sample *= 2
                        }
                        android.graphics.BitmapFactory.decodeByteArray(
                            bytes,
                            0,
                            bytes.size,
                            android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
                        )
                    }
                } finally {
                    bytes.fill(0)
                }
            }.getOrNull()
            runOnUiThread {
                if (bitmap == null) return@runOnUiThread
                if (isFinishing || isDestroyed || target.tag != expectedTag) bitmap.recycle()
                else target.setImageBitmap(bitmap)
            }
        }.start()
    }

    private fun releaseIdStudioReviewBitmap() {
        idStudioReviewBitmap?.takeUnless { it.isRecycled }?.recycle()
        idStudioReviewBitmap = null
        idStudioReviewScans?.let { (front, back) ->
            front.fill(0)
            back.fill(0)
        }
        idStudioReviewScans = null
    }

    private fun showIdStudioReview() {
        val readOnly = idStudioReadOnlyView
        val preparedFile = idStudioEditingFile
        val draftId = idStudioDraftId
        val canShowSavedId = readOnly && preparedFile != null &&
            idStudioStore.canEditPreparedDocument(preparedFile)
        val canShowDraft = !readOnly && draftId != null && idStudioStore.draftExists(draftId) &&
            idStudioStore.hasFront(draftId) && idStudioStore.hasBack(draftId)
        if (!canShowSavedId && !canShowDraft) {
            toast("Scan both sides before reviewing the ID.")
            showIdStudioHome()
            return
        }
        releaseIdStudioReviewBitmap()
        idStudioScreenOpen = true
        privateIdViewerOpen = false
        applySensitiveWindowProtection()
        setToolbarPage("Review ID")
        setToolbarBackAction("Back to ID Studio", ::showIdStudioHome)
        toolbar.menu.findItem(SWITCH_SHOP)?.isVisible = false
        toolbar.menu.findItem(OPEN_WITH)?.isVisible = false
        accountAction.visibility = View.GONE
        setBottomNavigationVisible(false)
        content.removeAllViews()

        val front = if (readOnly) idStudioStore.readPreparedSideBytes(preparedFile!!, "front")
            else idStudioStore.readScanBytes(draftId!!, "front")
        val back = if (readOnly) idStudioStore.readPreparedSideBytes(preparedFile!!, "back")
            else idStudioStore.readScanBytes(draftId!!, "back")
        idStudioReviewScans = front to back
        var cardWidthMm = idStudioCardWidthMm
        var cardHeightMm = idStudioCardHeightMm
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(7), dp(12), dp(9))
        }

        val heading = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        heading.addView(text(if (readOnly) "View your ID" else "Review your ID", 17, R.color.qp_text, true),
            LinearLayout.LayoutParams(0, -2, 1f))
        heading.addView(text("FRONT + BACK", 9, R.color.qp_muted, true))
        root.addView(heading, linearParams().apply { bottomMargin = dp(5) })

        val viewModes = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        viewModes.addView(button("ID card", idStudioPreviewMode == "CARD").apply {
            minHeight = dp(38)
            textSize = 11f
            setOnClickListener {
                idStudioPreviewMode = "CARD"
                showIdStudioReview()
            }
        }, LinearLayout.LayoutParams(0, dp(38), 1f))
        viewModes.addView(button("View", idStudioPreviewMode == "A4").apply {
            minHeight = dp(38)
            textSize = 11f
            setOnClickListener {
                idStudioPreviewMode = "A4"
                showIdStudioReview()
            }
        }, LinearLayout.LayoutParams(0, dp(38), 1f).apply { marginStart = dp(7) })
        root.addView(viewModes, linearParams().apply { bottomMargin = dp(6) })

        val previewStage = FrameLayout(this).apply {
            background = roundedDrawable(getColor(R.color.qp_card), dp(12), getColor(R.color.qp_outline))
            clipToPadding = true
            clipChildren = true
        }
        val preview = ZoomableDocumentImageView(this) {}
        preview.contentDescription = if (idStudioPreviewMode == "CARD") {
            "ID front card preview. Pinch to zoom."
        } else {
            "A4 ID front and back print sheet preview. Pinch to zoom."
        }
        previewStage.addView(preview, FrameLayout.LayoutParams(-1, -1))
        // The physical-card preview retains the existing private-use mark.
        // On A4, the real logo + faded wordmark is drawn inside each ID face;
        // do not overlay the older sentence watermark across the whole sheet.
        if (idStudioPreviewMode == "CARD") addPrivateSecurityWatermark(previewStage)
        root.addView(previewStage, LinearLayout.LayoutParams(-1, 0, 1f).apply {
            bottomMargin = dp(5)
        })

        val frontDpi = IdCardPdfComposer.sourceResolutionDpi(front, cardWidthMm, cardHeightMm)
        val backDpi = IdCardPdfComposer.sourceResolutionDpi(back, cardWidthMm, cardHeightMm)
        val qualityNote = text(
            if (minOf(frontDpi, backDpi) >= 300) {
                "Scan detail · Front $frontDpi DPI  ·  Back $backDpi DPI"
            } else {
                "Small text may look soft · Front $frontDpi DPI  ·  Back $backDpi DPI"
            },
            10,
            if (minOf(frontDpi, backDpi) >= 300) R.color.qp_muted else R.color.qp_primary,
            false
        ).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        root.addView(qualityNote, linearParams().apply { bottomMargin = dp(5) })

        val cardControls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val sheetControls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        fun updatePreview() {
            val bitmap = if (idStudioPreviewMode == "CARD") {
                val source = if (idStudioPreviewSide == "front") front else back
                val rotation = if (idStudioPreviewSide == "front") idStudioFrontRotation else idStudioBackRotation
                IdCardPdfComposer.renderSidePreview(source, rotation)
            } else {
                val previewWidth = (resources.displayMetrics.widthPixels - dp(48)).coerceIn(900, 1600)
                IdCardPdfComposer.renderSheetPreview(
                    front,
                    back,
                    idStudioFrontRotation,
                    idStudioBackRotation,
                    cardWidthMm,
                    cardHeightMm,
                    previewWidth,
                    getDrawable(R.drawable.smartprint_mark_watermark)?.mutate()
                )
            }
            releaseIdStudioReviewBitmap()
            idStudioReviewBitmap = bitmap
            preview.contentDescription = if (idStudioPreviewMode == "CARD") {
                "ID ${idStudioPreviewSide} card preview. Pinch to zoom."
            } else {
                "A4 ID front and back print sheet preview. Pinch to zoom."
            }
            preview.setDocumentBitmap(bitmap)
        }

        if (idStudioPreviewMode == "CARD") {
            cardControls.addView(button("Front", idStudioPreviewSide == "front").apply {
                minHeight = dp(40)
                textSize = 10f
                setOnClickListener {
                    idStudioPreviewSide = "front"
                    showIdStudioReview()
                }
            }, LinearLayout.LayoutParams(0, dp(40), 0.85f))
            cardControls.addView(button("Back", idStudioPreviewSide == "back").apply {
                minHeight = dp(40)
                textSize = 10f
                setOnClickListener {
                    idStudioPreviewSide = "back"
                    showIdStudioReview()
                }
            }, LinearLayout.LayoutParams(0, dp(40), 0.85f).apply { marginStart = dp(5) })
            if (!readOnly) {
                cardControls.addView(button("Rotate", false).apply {
                    minHeight = dp(40)
                    textSize = 10f
                    setOnClickListener {
                        if (idStudioPreviewSide == "front") idStudioFrontRotation = (idStudioFrontRotation + 180) % 360
                        else idStudioBackRotation = (idStudioBackRotation + 180) % 360
                        showIdStudioReview()
                    }
                }, LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginStart = dp(5) })
                cardControls.addView(button("Retake", false).apply {
                    minHeight = dp(40)
                    textSize = 10f
                    setOnClickListener { startIdStudioSideScan(idStudioPreviewSide) }
                }, LinearLayout.LayoutParams(0, dp(40), 0.9f).apply { marginStart = dp(5) })
            }
            root.addView(cardControls, linearParams().apply { bottomMargin = dp(5) })
        } else if (!readOnly) {
            sheetControls.addView(button("Rotate front", false).apply {
                minHeight = dp(40)
                textSize = 10f
                setOnClickListener {
                    idStudioFrontRotation = (idStudioFrontRotation + 180) % 360
                    showIdStudioReview()
                }
            }, LinearLayout.LayoutParams(0, dp(40), 1f))
            sheetControls.addView(button("Rotate back", false).apply {
                minHeight = dp(40)
                textSize = 10f
                setOnClickListener {
                    idStudioBackRotation = (idStudioBackRotation + 180) % 360
                    showIdStudioReview()
                }
            }, LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginStart = dp(6) })
            root.addView(sheetControls, linearParams().apply { bottomMargin = dp(5) })
        }

        val sizeAction = text(
            "Card size · ${"%.1f".format(Locale.ROOT, cardWidthMm)} × ${"%.1f".format(Locale.ROOT, cardHeightMm)} mm · Edit",
            10,
            R.color.qp_primary,
            true
        ).apply {
            gravity = Gravity.CENTER
            contentDescription = AndroidCustomerLocale.translate(this@MainActivity, "Change ID card dimensions")
            isClickable = true
            isFocusable = true
            setPadding(dp(8), dp(4), dp(8), dp(4))
            setOnClickListener {
                val sizeFields = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(dp(16), dp(8), dp(16), dp(4))
                }
                fun dimensionField(label: String, value: Float): EditText = EditText(this@MainActivity).apply {
                    hint = label
                    setSingleLine(true)
                    inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                    textSize = 14f
                    setText(value.toString())
                    setPadding(dp(10), dp(7), dp(10), dp(7))
                    background = roundedDrawable(getColor(R.color.qp_card), dp(8), getColor(R.color.qp_outline))
                }
                val widthInput = dimensionField("Width mm", cardWidthMm)
                val heightInput = dimensionField("Height mm", cardHeightMm)
                sizeFields.addView(widthInput, LinearLayout.LayoutParams(0, dp(48), 1f))
                sizeFields.addView(heightInput, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginStart = dp(8) })
                AlertDialog.Builder(this@MainActivity)
                    .setTitle(AndroidCustomerLocale.translate(this@MainActivity, "ID card size · mm"))
                    .setView(sizeFields)
                    .setNegativeButton(AndroidCustomerLocale.translate(this@MainActivity, "Cancel"), null)
                    .setPositiveButton(AndroidCustomerLocale.translate(this@MainActivity, "Apply")) { _, _ ->
                        val width = widthInput.text.toString().toFloatOrNull()
                        val height = heightInput.text.toString().toFloatOrNull()
                        if (width == null || height == null) {
                            toast("Enter valid card dimensions.")
                            return@setPositiveButton
                        }
                        try {
                            IdCardLayoutPolicy.calculate(width, height)
                            cardWidthMm = width
                            cardHeightMm = height
                            idStudioCardWidthMm = width
                            idStudioCardHeightMm = height
                            showIdStudioReview()
                        } catch (error: Exception) {
                            toast(message(error))
                        }
                    }
                    .show()
            }
        }
        if (!readOnly) {
            root.addView(sizeAction, LinearLayout.LayoutParams(-1, dp(25)).apply {
                bottomMargin = dp(4)
            })
            root.addView(button("Save", true).apply {
                minHeight = dp(46)
                setOnClickListener {
                    try {
                        IdCardLayoutPolicy.calculate(cardWidthMm, cardHeightMm)
                        prepareIdStudioSheet(draftId!!, cardWidthMm, cardHeightMm)
                    } catch (error: Exception) {
                        toast(message(error))
                    }
                }
            }, LinearLayout.LayoutParams(-1, dp(46)))
        } else {
            root.addView(button("View mode", false).apply {
                minHeight = dp(42)
                isEnabled = false
                alpha = 0.68f
            }, LinearLayout.LayoutParams(-1, dp(42)))
        }

        try {
            updatePreview()
        } catch (error: Exception) {
            releaseIdStudioReviewBitmap()
            front.fill(0)
            back.fill(0)
            toast("Could not preview the ID: " + message(error))
            if (readOnly) {
                showIdStudioHome()
            } else if (draftId != null && idStudioStore.draftExists(draftId) &&
                idStudioStore.hasFront(draftId)) {
                showIdStudioBackStep()
            } else {
                showIdStudioHome()
            }
            return
        }
        content.addView(root, frameParams())
    }

    private fun prepareIdStudioSheet(draftId: String, cardWidthMm: Float, cardHeightMm: Float) {
        try {
            val frontBytes = idStudioStore.readScanBytes(draftId, "front")
            val backBytes = idStudioStore.readScanBytes(draftId, "back")
            try {
                val pdfBytes = IdCardPdfComposer.compose(
                    frontBytes,
                    backBytes,
                    cardWidthMm,
                    cardHeightMm,
                    idStudioFrontRotation,
                    idStudioBackRotation
                )
                val metadata = JSONObject()
                    .put("title", "ID card")
                    .put("cardWidthMm", cardWidthMm.toDouble())
                    .put("cardHeightMm", cardHeightMm.toDouble())
                    .put("frontRotation", idStudioFrontRotation)
                    .put("backRotation", idStudioBackRotation)
                val existing = idStudioEditingFile
                val output = if (existing != null) {
                    idStudioStore.updatePreparedOutput(existing, pdfBytes, frontBytes, backBytes, metadata)
                } else {
                    idStudioStore.savePreparedOutput(pdfBytes, frontBytes, backBytes, metadata)
                }
                require(idStudioStore.isPreparedDocument(output)) {
                    "The private ID sheet could not be verified."
                }
            } finally {
                frontBytes.fill(0)
                backBytes.fill(0)
            }
            idStudioStore.deleteDraft(draftId)
            idStudioDraftId = null
            idStudioEditingFile = null
            pendingIdStudioSide = null
            showIdStudioHome()
            toast("ID print sheet saved privately. It will appear in the shop picker when you connect to a shop.")
        } catch (error: Exception) {
            toast("ID sheet was not saved: " + message(error) +
                ". Your scans remain private so you can retry.")
        }
    }

    private fun pickerStudioSelectionButton(file: File, description: String, widthDp: Int): View {
        val selected = chooserSelectedFilePaths.contains(file.canonicalPath)
        return button(if (selected) "Selected" else "Select", selected).apply {
            minHeight = dp(36)
            contentDescription = if (selected) "Deselect $description" else "Select $description"
            isEnabled = !pickerPreparingSelection
            setOnClickListener { setChooserFileSelected(file, !selected) }
            layoutParams = LinearLayout.LayoutParams(dp(widthDp), dp(36)).apply {
                marginStart = dp(6)
            }
        }
    }

    private fun pickerSavedDate(file: File): String =
        SimpleDateFormat("d MMM, h:mm a", Locale.getDefault()).format(Date(file.lastModified()))

    /**
     * Studio titles are encrypted with their metadata. Resolve them off the UI thread and
     * refresh the visible chooser only after the small metadata record is ready. Large legacy
     * Photo Studio metadata is intentionally skipped by readPickerMetadata rather than migrated
     * while a customer is simply choosing a file.
     */
    private fun requestPickerStudioMetadata() {
        val documents = buildList {
            idStudioStore.listPrepared().forEach { add(it to false) }
            photoStudioStore.listPrepared().forEach { add(it to true) }
        }
        val pending = documents.filter { (file, _) ->
            val path = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
            pickerStudioMetadataAttempted.add(path)
        }
        if (pending.isEmpty()) return

        pickerMetadataExecutor.execute {
            var titlesChanged = false
            pending.forEach { (file, isPhotoStudio) ->
                if (Thread.currentThread().isInterrupted) return@execute
                val path = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
                val title = runCatching {
                    val metadata = if (isPhotoStudio) {
                        photoStudioStore.readPickerMetadata(file)
                    } else {
                        idStudioStore.readMetadata(file)
                    }
                    metadata?.optString("title")?.trim()?.take(80).orEmpty()
                }.getOrNull().orEmpty()
                if (title.isNotBlank()) {
                    pickerStudioTitles[path] = title
                    titlesChanged = true
                }
            }
            runOnUiThread {
                if (titlesChanged && pickerMode && fileCallback != null &&
                    !isFinishing && !isDestroyed
                ) {
                    refreshLibrary()
                }
            }
        }
    }

    private fun pickerStudioTitle(file: File, fallback: String): String {
        val path = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
        return pickerStudioTitles[path] ?: fallback
    }

    private fun addPhotoStudioPickerSection(parent: LinearLayout) {
        if (portalUrl == null) return
        val prepared = photoStudioStore.listPrepared()
        if (prepared.isEmpty()) return
        val section = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(11), dp(10), dp(11), dp(10))
            background = roundedDrawable(getColor(R.color.qp_soft), dp(12))
        }
        section.addView(text("Photo Studio · Private documents", 14, R.color.qp_text, true))
        section.addView(text(
            "Choose prepared sheets here and combine them with files from My Files. Nothing is attached until you confirm below.",
            11, R.color.qp_muted, false
        ).apply { setPadding(0, dp(4), 0, dp(8)) })
        prepared.forEach { file ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(5), 0, dp(5))
            }
            val icon = ImageView(this).apply {
                setImageResource(R.drawable.ic_file_image)
                imageTintList = ColorStateList.valueOf(getColor(R.color.qp_primary))
                contentDescription = AndroidCustomerLocale.translate(this@MainActivity, "Prepared Photo Studio PDF")
                background = roundedDrawable(getColor(R.color.qp_card), dp(7))
                setPadding(dp(9), dp(9), dp(9), dp(9))
            }
            row.addView(icon, LinearLayout.LayoutParams(dp(48), dp(48)))
            val details = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(9), 0, dp(6), 0)
            }
            details.addView(text(
                pickerStudioTitle(file, fallback = "Prepared photo sheet"),
                12, R.color.qp_text, true
            ).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
            details.addView(text(
                "Private on this device · Saved ${pickerSavedDate(file)}",
                9, R.color.qp_muted, false
            ).apply { setPadding(0, dp(3), 0, 0); maxLines = 2 })
            row.addView(details, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(pickerStudioSelectionButton(file, "Photo Studio document", 88))
            section.addView(row)
        }
        parent.addView(section, linearParams().apply { bottomMargin = dp(8) })
    }

    private fun addIdStudioPickerSection(parent: LinearLayout) {
        if (portalUrl == null) return
        val prepared = idStudioStore.listPrepared()
        if (prepared.isEmpty()) return
        val section = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(11), dp(10), dp(11), dp(10))
            background = roundedDrawable(getColor(R.color.qp_soft), dp(12))
        }
        section.addView(text("ID Studio · Private documents", 14, R.color.qp_text, true))
        section.addView(text(
            "Choose prepared ID sheets here and combine them with files from My Files. Nothing is attached until you confirm below.",
            11, R.color.qp_muted, false
        ).apply { setPadding(0, dp(4), 0, dp(8)) })
        prepared.forEach { file ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(5), 0, dp(5))
            }
            val icon = ImageView(this).apply {
                setImageResource(R.drawable.ic_file)
                imageTintList = ColorStateList.valueOf(getColor(R.color.qp_primary))
                contentDescription = AndroidCustomerLocale.translate(this@MainActivity, "Prepared ID Studio PDF")
                background = roundedDrawable(getColor(R.color.qp_card), dp(7))
                setPadding(dp(9), dp(9), dp(9), dp(9))
            }
            row.addView(icon, LinearLayout.LayoutParams(dp(48), dp(48)))
            val details = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(9), 0, dp(6), 0)
            }
            details.addView(text(
                pickerStudioTitle(file, fallback = "Prepared ID card"),
                12, R.color.qp_text, true
            ).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
            details.addView(text(
                "Private on this device · A4 front + back · Saved ${pickerSavedDate(file)}",
                9, R.color.qp_muted, false
            ).apply { setPadding(0, dp(3), 0, 0); maxLines = 2 })
            row.addView(details, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(pickerStudioSelectionButton(file, "ID Studio document", 88))
            section.addView(row)
        }
        parent.addView(section, linearParams().apply { bottomMargin = dp(12) })
    }

    private fun startDocumentScan(destinationPath: String? = null) {
        pendingScanNeedsDestination = destinationPath == null
        pendingScanDestinationPath = destinationPath.orEmpty()
        // One ML Kit flow on phones and tablets. The SDK owns live capture, shutter/gallery
        // controls, crop, perspective correction, page review and PDF creation.
        val options = GmsDocumentScannerOptions.Builder()
            .setGalleryImportAllowed(true)
            .setPageLimit(50)
            .setResultFormats(
                GmsDocumentScannerOptions.RESULT_FORMAT_PDF,
                GmsDocumentScannerOptions.RESULT_FORMAT_JPEG
            )
            .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
            .build()
        GmsDocumentScanning.getClient(options)
            .getStartScanIntent(this)
            .addOnSuccessListener { sender ->
                documentScanLauncher.launch(IntentSenderRequest.Builder(sender).build())
            }
            .addOnFailureListener { error ->
                pendingScanNeedsDestination = false
                pendingScanDestinationPath = ""
                toast("Document scanner is unavailable on this device. You can still import photos or PDFs. ${message(error)}")
            }
    }

    private fun showScanDestinationPicker(scan: GmsDocumentScanningResult) {
        val (dialog, root) = sheetRoot("Save scanned document", "Choose where this scan should stay in My Files.")
        root.addView(button("My Files", true).apply {
            minHeight = dp(46)
            setOnClickListener { dialog.dismiss(); saveDocumentScan(scan, "") }
        }, linearParams().apply { bottomMargin = dp(7) })
        root.addView(button("Create a new folder", false).apply {
            minHeight = dp(42)
            setOnClickListener {
                nameDialog("New folder for this scan", "") { name ->
                    try {
                        val folder = store.createFolder("", name)
                        dialog.dismiss()
                        saveDocumentScan(scan, store.pathOf(folder))
                    } catch (error: Exception) {
                        toast("Folder not created: ${message(error)}")
                    }
                }
            }
        }, linearParams().apply { bottomMargin = dp(8) })
        val folders = store.root.walkTopDown()
            .filter { it.isDirectory && it.canonicalPath != store.root.canonicalPath }
            .sortedBy { runCatching { store.pathOf(it).lowercase(Locale.ROOT) }.getOrDefault(it.name.lowercase(Locale.ROOT)) }
            .toList()
        if (folders.isEmpty()) {
            root.addView(text("No saved folders yet. You can create one above.", 12, R.color.qp_muted, false)
                .apply { setPadding(dp(2), dp(8), 0, dp(8)) })
        } else {
            root.addView(text("Existing folders", 12, R.color.qp_muted, true)
                .apply { setPadding(dp(2), dp(4), 0, dp(7)) })
            val scroll = ScrollView(this).apply { isFillViewport = false }
            val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            folders.forEach { folder ->
                val path = store.pathOf(folder)
                val label = "My Files  ›  " + path.replace("/", "  ›  ")
                list.addView(button(label, false).apply {
                    minHeight = dp(44)
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    setOnClickListener { dialog.dismiss(); saveDocumentScan(scan, path) }
                }, linearParams().apply { bottomMargin = dp(5) })
            }
            scroll.addView(list)
            root.addView(scroll, LinearLayout.LayoutParams(-1, dp(260)))
        }
        root.addView(button("Cancel scan", false).apply {
            minHeight = dp(40)
            setOnClickListener {
                dialog.dismiss()
                pendingScanNeedsDestination = false
                pendingScanDestinationPath = ""
                toast("Scan not saved.")
            }
        }, linearParams().apply { topMargin = dp(8) })
        dialog.show()
    }

    private fun saveDocumentScan(scan: GmsDocumentScanningResult, destinationPath: String) {
        try {
            val destination = store.folder(destinationPath)
            val pdf = scan.getPdf() ?: error("The scanner did not return a PDF.")
            val input = contentResolver.openInputStream(pdf.getUri())
                ?: error("Scanned PDF is unavailable.")
            val saved = input.use { store.importFile(it, "Scanned document.pdf", destinationPath) }
            pendingScanNeedsDestination = false
            pendingScanDestinationPath = ""
            folderPath = store.pathOf(destination)
            showFiles()
            val location = if (destinationPath.isBlank()) "My Files" else "My Files / " + destinationPath.replace("/", " / ")
            toast("Saved ${saved.name} in $location.")
        } catch (error: Exception) {
            toast("Could not save the scan: ${message(error)}")
            showScanDestinationPicker(scan)
        }
    }

    private fun confirmShop(link: StationQrLink) {
        clearShopProfile()
        portalHost = link.host
        portalUrl = link.url
        getSharedPreferences("smartprint.customer.last-shop", MODE_PRIVATE).edit()
            .putString("portalUrl", link.url)
            .putString("portalHost", link.host)
            .apply()
        toolbar.menu.findItem(SWITCH_SHOP)?.isVisible = true
        val view = ensureWebView()
        showPrint()
        view.loadUrl(link.url)
    }

    private fun selectedChooserFiles(): List<File> = chooserSelectedFilePaths.mapNotNull { path ->
        runCatching { File(path).canonicalFile }.getOrNull()
    }.filter { it.isFile }

    private fun selectedChooserFolders(): List<File> = chooserSelectedFolderPaths.mapNotNull { path ->
        runCatching { File(path).canonicalFile }.getOrNull()
    }.filter { it.isDirectory }

    private fun setChooserFolderSelected(folder: File, checked: Boolean) {
        val path = folder.canonicalPath
        if (checked) chooserSelectedFolderPaths.add(path) else chooserSelectedFolderPaths.remove(path)
        refreshLibrary()
    }

    private fun attachSelectedFolders() {
        val selectedFolders = selectedChooserFolders()
        if (selectedFolders.isEmpty()) { toast("Select at least one folder."); return }
        val documents = selectedFolders.flatMap { folder ->
            val groupName = store.pathOf(folder).replace("/", " - ").take(80).ifBlank { "Loose files" }
            store.list(folder).filter { file ->
                DocumentNamePolicy.isPrintable(file)
            }.map { file -> file to groupName }
        }.distinctBy { it.first.canonicalPath }
        if (documents.isEmpty()) {
            toast("No printable PDF, JPG or PNG files were found directly inside these folders. Nested folders are not included.")
            return
        }
        val error = PrintBatchSelectionPolicy.validationError(documents.map { it.first })
        if (error != null) { toast(error); return }
        if (selectedFolders.any { folder -> store.list(folder).any { it.isDirectory } }) {
            toast("Only files directly inside each selected folder are included. Nested folders are skipped.")
        }
        chooseFiles(documents.map { it.first }, documents.map { it.second })
    }

    private fun chooserSelectionValidationError(files: List<File>): String? =
        PrintBatchSelectionPolicy.pickerValidationError(
            files,
            allowMultiple = fileChooserAllowsMultiple
        ) { candidate ->
            idStudioStore.isPreparedDocument(candidate) || photoStudioStore.isPreparedDocument(candidate)
        }

    private fun setChooserFileSelected(file: File, checked: Boolean) {
        val path = file.canonicalPath
        if (!checked) {
            chooserSelectedFilePaths.remove(path)
            refreshLibrary()
            return
        }
        val candidate = if (fileChooserAllowsMultiple) {
            selectedChooserFiles().filterNot { it.canonicalPath == path } + file
        } else {
            listOf(file)
        }
        val error = chooserSelectionValidationError(candidate)
        if (error != null) {
            toast(error)
            return
        }
        if (!fileChooserAllowsMultiple) chooserSelectedFilePaths.clear()
        chooserSelectedFilePaths.add(path)
        refreshLibrary()
    }

    private fun printBatchGroupName(file: File): String {
        if (idStudioStore.isPreparedDocument(file)) return "ID Studio"
        if (photoStudioStore.isPreparedDocument(file)) return "Photo Studio"
        val parentPath = file.parentFile?.let { runCatching { store.pathOf(it) }.getOrDefault("") }.orEmpty()
        return parentPath.replace("/", " - ").take(80).ifBlank { "Loose files" }
    }

    private fun chooseFile(file: File) = chooseFiles(listOf(file), listOf(printBatchGroupName(file)))

    private fun cancelActiveChooserPreparation() {
        chooserPreparationTask?.cancel(true)
        chooserPreparationTask = null
        chooserPreparationGeneration++
        pickerPreparingSelection = false
    }

    private fun releaseFailedPickerPreparation(
        idTemps: List<File>,
        photoTemps: List<File>,
        previewTokens: List<String>
    ) {
        previewTokens.forEach {
            customerUploadPdfPreviews.remove(it)
            customerUploadPdfPreviewUris.remove(it)
            customerUploadPdfPreviewSensitiveTokens.remove(it)
        }
        idTemps.forEach(idStudioStore::releaseTransientFile)
        photoTemps.forEach(photoStudioStore::releaseTransientFile)
    }

    private fun chooseFiles(files: List<File>, groupNames: List<String>? = null) {
        val callback = fileCallback
        if (callback == null) { toast("Open a document field in the print page first."); return }
        val selectionError = chooserSelectionValidationError(files)
        if (selectionError != null) { toast(selectionError); return }
        if (files.any { idStudioStore.isPreparedDocument(it) || photoStudioStore.isPreparedDocument(it) } && portalUrl == null) {
            toast("Connect to a print shop before selecting a private studio document.")
            return
        }
        if (!fileChooserAllowsMultiple && files.size != 1) {
            toast("This print field accepts one document at a time.")
            return
        }
        if (pickerPreparingSelection) return

        val generation = ++chooserPreparationGeneration
        val returnToPhotoStudio = fileChooserReturnToPhotoStudio
        pickerPreparingSelection = true
        showPicker(resetPath = false)

        chooserPreparationTask = chooserPreparationExecutor.submit {
            val idTemps = mutableListOf<File>()
            val photoTemps = mutableListOf<File>()
            val previewTokens = mutableListOf<String>()
            try {
                fun ensureNotCancelled() {
                    check(!Thread.currentThread().isInterrupted) {
                        "Document preparation was cancelled."
                    }
                }

                val uploadFiles = files.map { file ->
                    ensureNotCancelled()
                    when {
                        idStudioStore.isPreparedDocument(file) ->
                            idStudioStore.materializePreparedFile(file).also(idTemps::add)
                        photoStudioStore.isPreparedDocument(file) ->
                            photoStudioStore.materializePdf(file).also(photoTemps::add)
                        else -> file
                    }
                }
                ensureNotCancelled()
                val uploadError = PrintBatchSelectionPolicy.validationError(uploadFiles)
                if (uploadError != null) throw IllegalArgumentException(uploadError)

                val uris = uploadFiles.map { file ->
                    FileProvider.getUriForFile(this, "$packageName.documents", file)
                }.toTypedArray()
                val safeGroupNames = groupNames?.takeIf { it.size == files.size }
                    ?: files.map(::printBatchGroupName)
                val previewTokensJson = JSONArray().apply {
                    files.forEachIndexed { index, file ->
                        ensureNotCancelled()
                        // Reuse the upload-ready Photo Studio PDF instead of decrypting it again.
                        val token = createCustomerUploadPdfPreview(file, uploadFiles[index])
                        if (token != null) previewTokens.add(token)
                        put(token ?: JSONObject.NULL)
                    }
                }
                val nativePrintKinds = JSONArray().apply {
                    files.forEach { file ->
                        put(when {
                            idStudioStore.isPreparedDocument(file) -> "ID_DOCUMENT"
                            photoStudioStore.isPreparedDocument(file) -> "PHOTO"
                            else -> "DOCUMENT"
                        })
                    }
                }
                val nativePhotoSettings = JSONArray().apply {
                    files.forEach { file ->
                        ensureNotCancelled()
                        if (photoStudioStore.isPreparedDocument(file)) {
                            // Decrypt this small metadata record only for selected sheets, never while listing.
                            // Include the physical output contract as well as quantity.
                            // Omitting these fields makes PHOTO_PAPER sheets look like A4 sheets
                            // to the API and causes the Agent's final validation to reject them.
                            put(photoStudioStore.readUploadSettings(file))
                        } else put(JSONObject.NULL)
                    }
                }
                val metadataScript = "window.__smartPrintNativePickerGroups = " +
                    JSONArray().apply { safeGroupNames.forEach { put(it) } }.toString() + ";" +
                    "window.__smartPrintNativePdfPreviews = " + previewTokensJson.toString() + ";" +
                    "window.__smartPrintNativePrintKinds = " + nativePrintKinds.toString() + ";" +
                    "window.__smartPrintNativePhotoSettings = " + nativePhotoSettings.toString() + ";"

                runOnUiThread {
                    val stillCurrent = generation == chooserPreparationGeneration &&
                        fileCallback === callback && !isFinishing && !isDestroyed
                    if (!stillCurrent) {
                        if (generation == chooserPreparationGeneration) chooserPreparationTask = null
                        releaseFailedPickerPreparation(idTemps, photoTemps, previewTokens)
                        return@runOnUiThread
                    }

                    chooserPreparationTask = null
                    privateIdUploadTempFiles.addAll(idTemps)
                    privatePhotoUploadTempFiles.addAll(photoTemps)
                    pickerPreparingSelection = false
                    fileCallback = null
                    chooserSelectedFilePaths.clear()
                    chooserSelectedFolderPaths.clear()
                    fileChooserAllowsMultiple = false
                    fileChooserSelectFolders = false

                    if (returnToPhotoStudio) {
                        fileChooserReturnToPhotoStudio = false
                        showDedicatedPhotoStudio()
                        runCatching { callback.onReceiveValue(uris) }
                            .onFailure { toast("Could not return the selected file to Photo Studio.") }
                    } else {
                        showPrint()
                        val activeWebView = webView
                        if (activeWebView != null) {
                            activeWebView.evaluateJavascript(metadataScript) {
                                runCatching { callback.onReceiveValue(uris) }
                                    .onFailure { toast("Could not add the selected documents to the upload form.") }
                            }
                        } else {
                            runCatching { callback.onReceiveValue(uris) }
                                .onFailure { toast("Could not add the selected documents to the upload form.") }
                        }
                    }
                }
            } catch (error: Exception) {
                releaseFailedPickerPreparation(idTemps, photoTemps, previewTokens)
                val failureMessage = message(error)
                runOnUiThread {
                    if (generation == chooserPreparationGeneration) chooserPreparationTask = null
                    if (generation == chooserPreparationGeneration &&
                        fileCallback === callback && !isFinishing && !isDestroyed
                    ) {
                        pickerPreparingSelection = false
                        showPicker(resetPath = false)
                        toast("Could not add the selected documents: " + failureMessage)
                    }
                }
            }
        }
    }

    private fun deliverPhoneDocuments(uris: List<Uri>) {
        val callback = fileCallback ?: return
        val selected = uris.distinct()
        if (selected.isEmpty()) return
        if (selected.size > UploadLimits.MAX_BATCH_FILES) {
            toast("Choose up to ${UploadLimits.MAX_BATCH_FILES} documents at once.")
            return
        }
        if (!fileChooserAllowsMultiple && selected.size != 1) {
            toast("This print field accepts one document at a time.")
            return
        }
        fileCallback = null
        chooserSelectedFilePaths.clear()
        chooserSelectedFolderPaths.clear()
        fileChooserAllowsMultiple = false
        fileChooserSelectFolders = false
        if (fileChooserReturnToPhotoStudio) {
            fileChooserReturnToPhotoStudio = false
            showDedicatedPhotoStudio()
            runCatching { callback.onReceiveValue(selected.toTypedArray()) }
                .onFailure { toast("Could not attach the selected photo.") }
            return
        }
        showPrint()
        val previewTokens = JSONArray().apply {
            selected.forEach { put(createCustomerUploadPdfPreview(it) ?: JSONObject.NULL) }
        }
        val metadataScript = "window.__smartPrintNativePdfPreviews = $previewTokens;"
        val activeWebView = webView
        if (activeWebView != null) {
            activeWebView.evaluateJavascript(metadataScript) {
                runCatching { callback.onReceiveValue(selected.toTypedArray()) }
                    .onFailure { toast("Could not attach the selected phone documents.") }
            }
        } else {
            runCatching { callback.onReceiveValue(selected.toTypedArray()) }
                .onFailure { toast("Could not attach the selected phone documents.") }
        }
    }

    private fun createCustomerUploadPdfPreview(file: File, materializedPhotoPdf: File? = null): String? {
        if (idStudioStore.isPreparedDocument(file)) {
            // The upload preparation path supplies the already-decrypted staging
            // file and tracks it for secure release. Do not create an untracked copy.
            val materialized = materializedPhotoPdf?.takeIf { it.isFile }
                ?: return null
            val token = UUID.randomUUID().toString()
            customerUploadPdfPreviews[token] = materialized
            customerUploadPdfPreviewSensitiveTokens.add(token)
            return token
        }
        if (photoStudioStore.isPreparedDocument(file)) {
            val materialized = materializedPhotoPdf?.takeIf { it.isFile }
                ?: runCatching { photoStudioStore.materializePdf(file) }.getOrNull()
                ?: return null
            val token = UUID.randomUUID().toString()
            customerUploadPdfPreviews[token] = materialized
            return token
        }
        val source = runCatching { file.canonicalFile }.getOrNull() ?: return null
        if (!source.isFile || !DocumentNamePolicy.isPdf(source) ||
            source.length() !in 1..MAX_CUSTOMER_UPLOAD_PREVIEW_BYTES) return null
        val token = UUID.randomUUID().toString()
        customerUploadPdfPreviews[token] = source
        return token
    }

    private fun createCustomerUploadPdfPreview(uri: Uri): String? {
        if (uri.scheme == "file") {
            val localFile = uri.path?.let(::File) ?: return null
            return createCustomerUploadPdfPreview(localFile)
        }

        // Read only the signature window. Provider-backed documents are not
        // duplicated into cache: PdfRenderer will read them from a granted FD.
        val hasPdfContent = try {
            contentResolver.openInputStream(uri)?.use { source ->
                val header = ByteArray(DocumentNamePolicy.PDF_HEADER_SCAN_BYTES)
                var bytesRead = 0
                while (bytesRead < header.size) {
                    val count = source.read(header, bytesRead, header.size - bytesRead)
                    if (count <= 0) break
                    bytesRead += count
                }
                DocumentNamePolicy.isPdfHeader(header, bytesRead)
            } == true
        } catch (_: Exception) {
            false
        }
        if (!hasPdfContent) return null

        return try {
            val descriptor = contentResolver.openFileDescriptor(uri, "r") ?: return null
            val sizeBytes = descriptor.use { it.statSize }
            if (sizeBytes == 0L || (sizeBytes > 0L && sizeBytes > MAX_CUSTOMER_UPLOAD_PREVIEW_BYTES)) {
                return null
            }
            val token = UUID.randomUUID().toString()
            customerUploadPdfPreviewUris[token] = uri
            token
        } catch (_: Exception) {
            null
        }
    }

    private fun openCustomerUploadPdfPreviewDescriptor(token: String): ParcelFileDescriptor {
        customerUploadPdfPreviews[token]?.let { file ->
            require(file.isFile && DocumentNamePolicy.isPdf(file)) {
                "Please select this PDF again before previewing it."
            }
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        val uri = customerUploadPdfPreviewUris[token]
            ?: error("Please select this PDF again before previewing it.")
        val descriptor = contentResolver.openFileDescriptor(uri, "r")
            ?: error("The selected PDF is no longer available.")

        // PdfRenderer requires a seekable descriptor. Most document providers
        // return a file-backed descriptor and stay zero-copy. A few providers
        // return pipes; copy only those on-demand so preview still works.
        return try {
            android.system.Os.lseek(
                descriptor.fileDescriptor,
                0L,
                android.system.OsConstants.SEEK_SET
            )
            descriptor
        } catch (_: Exception) {
            runCatching { descriptor.close() }
            val localCopy = materializeCustomerUploadPdfPreview(token)
                ?: error("This PDF provider cannot stream a seekable preview. Re-select the file or save it to the device first.")
            ParcelFileDescriptor.open(localCopy, ParcelFileDescriptor.MODE_READ_ONLY)
        }
    }

    private fun materializeCustomerUploadPdfPreview(token: String): File? {
        customerUploadPdfPreviews[token]?.takeIf { it.isFile }?.let { return it }
        val uri = customerUploadPdfPreviewUris[token] ?: return null
        val directory = File(cacheDir, "customer-upload-pdf-preview")
        if (!directory.exists() && !directory.mkdirs()) return null
        val target = runCatching {
            File.createTempFile("upload-preview-reader-", ".pdf", directory)
        }.getOrNull() ?: return null
        return try {
            val copiedBytes = contentResolver.openInputStream(uri)?.use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        check(!Thread.currentThread().isInterrupted) {
                            "PDF preview preparation was cancelled."
                        }
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= MAX_CUSTOMER_UPLOAD_PREVIEW_BYTES) {
                            "This PDF is too large to open in the full-screen preview."
                        }
                        output.write(buffer, 0, count)
                    }
                    total
                }
            } ?: error("The selected PDF is no longer available.")
            require(copiedBytes > 0L && DocumentNamePolicy.isPdf(target)) {
                "The selected document does not contain valid PDF content."
            }
            customerUploadPdfPreviews[token] = target
            customerUploadPdfPreviewUris.remove(token, uri)
            target
        } catch (_: Exception) {
            target.delete()
            null
        }
    }

    private fun isCustomerUploadPdfPreviewToken(token: String): Boolean =
        runCatching { UUID.fromString(token).toString() == token }.getOrDefault(false)

    private fun retainCustomerUploadPdfPreviews(rawTokens: String) {
        val retained = rawTokens.split(',')
            .map(String::trim)
            .filter(::isCustomerUploadPdfPreviewToken)
            .toSet()
        if (currentCustomerPdfPreviewToken != null && currentCustomerPdfPreviewToken !in retained) {
            cancelCustomerPdfPreviewRender()
        }
        customerUploadPdfPreviewUris.keys.toList().forEach { token ->
            if (token !in retained) {
                customerUploadPdfPreviewUris.remove(token)
                customerUploadPdfPreviewSensitiveTokens.remove(token)
            }
        }
        val previewDirectory = File(cacheDir, "customer-upload-pdf-preview").canonicalFile
        customerUploadPdfPreviews.entries.toList().forEach { entry ->
            if (entry.key !in retained && customerUploadPdfPreviews.remove(entry.key, entry.value)) {
                customerUploadPdfPreviewSensitiveTokens.remove(entry.key)
                val parent = runCatching { entry.value.canonicalFile.parentFile }.getOrNull()
                if (parent == previewDirectory) entry.value.delete()
            }
        }
    }

    private fun releaseStudioUploadFiles() {
        if (::idStudioStore.isInitialized) {
            privateIdUploadTempFiles.toList().forEach(idStudioStore::releaseTransientFile)
            privateIdUploadTempFiles.clear()
        }
        if (::photoStudioStore.isInitialized) {
            privatePhotoUploadTempFiles.toList().forEach(photoStudioStore::releaseTransientFile)
            privatePhotoUploadTempFiles.clear()
        }
        clearCustomerUploadPdfPreviews()
    }

    private fun clearCustomerUploadPdfPreviews() {
        cancelCustomerPdfPreviewRender()
        val previewDirectory = File(cacheDir, "customer-upload-pdf-preview").canonicalFile
        customerUploadPdfPreviews.values.forEach { file ->
            val parent = runCatching { file.canonicalFile.parentFile }.getOrNull()
            if (parent == previewDirectory) file.delete()
            // Prepared Photo Studio previews live in the Photo Studio transient cache,
            // not the generic customer-preview folder. Release them through its
            // canonical-path guard; original selected files remain untouched.
            if (::photoStudioStore.isInitialized) photoStudioStore.releaseTransientFile(file)
        }
        customerUploadPdfPreviews.clear()
        customerUploadPdfPreviewUris.clear()
        customerUploadPdfPreviewSensitiveTokens.clear()
        customerUploadPdfPreviewSensitive = false
        customerUploadPdfPreviewOpen = false
        applySensitiveWindowProtection()
        previewDirectory.deleteRecursively()
    }

    private fun cancelPicker() {
        cancelActiveChooserPreparation()
        fileCallback?.onReceiveValue(null)
        fileCallback = null
        chooserSelectedFilePaths.clear()
        chooserSelectedFolderPaths.clear()
        fileChooserAllowsMultiple = false
        fileChooserSelectFolders = false
        val returnToPhotoStudio = fileChooserReturnToPhotoStudio
        fileChooserReturnToPhotoStudio = false
        if (returnToPhotoStudio) showDedicatedPhotoStudio() else showPrint()
    }

    private fun importUri(uri: Uri, destination: String) {
        val name = queryName(uri)
        val input = contentResolver.openInputStream(uri) ?: error("Selected file cannot be opened.")
        input.use { store.importFile(it, name, destination) }
    }

    private fun queryName(uri: Uri): String {
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null).use { cursor: Cursor? ->
                if (cursor != null && cursor.moveToFirst()) {
                    val i = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (i >= 0) cursor.getString(i)?.takeIf { it.isNotBlank() }?.let { return it }
                }
            }
        } catch (_: Exception) { }
        return uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { null } ?: "Imported document"
    }

    private fun importDirectory(
        source: DocumentFile,
        destinationPath: String,
        depth: Int,
        counts: IntArray,
        budget: FolderTransferBudget
    ): Boolean {
        for (child in source.listFiles()) {
            // Count folders as well as files so empty-directory trees cannot bypass the cap.
            if (!budget.tryTake(depth)) return false
            try {
                val name = child.name ?: "Imported item"
                if (child.isDirectory) {
                    if (depth >= MAX_TREE_DEPTH) return false
                    val folder = store.createFolder(destinationPath, name, allowExisting = true)
                    if (!importDirectory(child, store.pathOf(folder), depth + 1, counts, budget)) return false
                } else if (child.isFile) {
                    val input = contentResolver.openInputStream(child.uri) ?: error("File cannot be opened.")
                    input.use { store.importFile(it, name, destinationPath) }
                    counts[0]++
                }
            } catch (_: Exception) {
                counts[1]++
            }
        }
        return true
    }

    private fun copyFolder(
        source: File,
        targetParent: DocumentFile,
        depth: Int,
        count: IntArray,
        budget: FolderTransferBudget
    ): Boolean {
        if (depth > MAX_TREE_DEPTH) return false
        val target = targetParent.findFile(source.name)?.takeIf { it.isDirectory }
            ?: targetParent.createDirectory(source.name) ?: error("Could not create ${source.name}.")
        for (child in store.list(source)) {
            // Count folders as well as files so empty-folder trees stay bounded too.
            if (!budget.tryTake(depth)) return false
            if (child.isDirectory) {
                if (!copyFolder(child, target, depth + 1, count, budget)) return false
            } else {
                val outputFile = target.createFile(DocumentNamePolicy.mimeType(child), uniqueName(target, child.name))
                    ?: error("Could not create ${child.name}.")
                val output = contentResolver.openOutputStream(outputFile.uri, "w") ?: error("Cannot write ${child.name}.")
                output.use { out -> FileInputStream(child).use { it.copyTo(out) } }
                count[0]++
            }
        }
        return true
    }

    private fun uniqueName(folder: DocumentFile, name: String): String {
        if (folder.findFile(name) == null) return name
        val extAt = name.lastIndexOf('.')
        val base = if (extAt > 0) name.substring(0, extAt) else name
        val ext = if (extAt > 0) name.substring(extAt) else ""
        for (n in 2 until 10_000) {
            val candidate = "$base ($n)$ext"
            if (folder.findFile(candidate) == null) return candidate
        }
        return "$base-${System.currentTimeMillis()}$ext"
    }

    private fun showDocumentViewer(
        file: File,
        startPosition: Int? = null,
        detectedMimeType: String? = null
    ) {
        val isPreparedId = idStudioStore.isPreparedDocument(file)
        val documentFile = if (isPreparedId) {
            try { idStudioStore.materializePreparedFile(file) }
            catch (error: Exception) {
                toast("Could not open the private ID sheet: " + message(error))
                return
            }
        } else file
        val documentMimeType = detectedMimeType ?: DocumentNamePolicy.mimeType(documentFile)
        if (!DocumentNamePolicy.supportsInAppViewer(documentMimeType)) {
            if (isPreparedId) idStudioStore.releaseTransientFile(documentFile)
            else openDocumentExternally(file, documentMimeType)
            return
        }
        if (!documentFile.exists() || !documentFile.isFile) {
            if (isPreparedId) idStudioStore.releaseTransientFile(documentFile)
            toast("This document is no longer available.")
            return
        }

        documentViewer?.dispose()
        privateIdViewerTempFile?.let(idStudioStore::releaseTransientFile)
        privateIdViewerTempFile = documentFile.takeIf { isPreparedId }
        customerUploadPdfPreviewOpen = false
        viewingDocument = file
        documentViewerReturnToIdStudio = isPreparedId
        privateIdViewerOpen = documentViewerReturnToIdStudio
        privateIdPreviewCaptureAllowed = isPreparedId
        if (documentViewerReturnToIdStudio) idStudioScreenOpen = false
        applySensitiveWindowProtection()
        pickerMode = false
        profileVisible = false
        clearLibrarySelection()
        setToolbarPage(if (isPreparedId) {
            runCatching { idStudioStore.readMetadata(file).optString("title") }.getOrNull()
                ?.takeIf { it.isNotBlank() } ?: "ID card preview"
        } else file.name)
        setToolbarBackAction(
            if (documentViewerReturnToIdStudio) "Back to ID Studio" else "Back to My Files",
            ::closeDocumentViewer
        )
        toolbar.menu.findItem(SWITCH_SHOP)?.isVisible = false
        toolbar.menu.findItem(OPEN_WITH)?.isVisible = !privateIdViewerOpen
        accountAction.visibility = View.GONE
        setBottomNavigationVisible(false)
        content.removeAllViews()

        val images = if (documentMimeType == "application/pdf") {
            emptyList()
        } else {
            val siblings = documentFile.parentFile?.let { folder ->
                runCatching {
                    store.list(folder).filter { candidate ->
                        candidate.isFile && DocumentNamePolicy.isImage(candidate)
                    }
                }.getOrDefault(emptyList())
            }.orEmpty()
            (if (siblings.any { sameDocument(it, documentFile) }) siblings else siblings + documentFile)
        }
        val documentFolderPath = if (isPreparedId) null else
            documentFile.parentFile?.let { folder -> runCatching { store.pathOf(folder) }.getOrNull() }
        val documentBreadcrumbs = mutableListOf<Pair<String, String>>()
        if (documentFolderPath != null) documentBreadcrumbs += "My Files" to ""
        var breadcrumbPath = ""
        documentFolderPath?.split('/')?.filter { it.isNotBlank() }?.forEach { segment ->
            breadcrumbPath = if (breadcrumbPath.isBlank()) segment else "$breadcrumbPath/$segment"
            documentBreadcrumbs += segment to breadcrumbPath
        }
        val reader = SmartPrintDocumentViewer(
            context = this,
            startFile = documentFile,
            imageSiblings = images,
            startPosition = startPosition,
            documentMimeType = documentMimeType,
            onNavigateImage = { current ->
                viewingDocument = current
                setToolbarPage(if (isPreparedId) "ID card preview" else current.name)
            },
            folderBreadcrumbs = documentBreadcrumbs,
            onNavigateFolder = { destination ->
                documentViewer?.dispose()
                documentViewer = null
                viewingDocument = null
                this@MainActivity.folderPath = destination
                showFiles()
            },
            onResolvePendingPdfChanges = if (!isPreparedId && documentMimeType == "application/pdf") {
                { source, rotations, afterExit ->
                    showPdfExitDecision(source, rotations, afterExit)
                }
            } else null
        )
        documentViewer = reader
        if (isPreparedId) {
            val previewFrame = FrameLayout(this)
            previewFrame.addView(reader, FrameLayout.LayoutParams(-1, -1))
            addPrivateSecurityWatermark(previewFrame)
            content.addView(previewFrame, frameParams())
        } else {
            content.addView(reader, frameParams())
        }
    }

    private fun cancelCustomerPdfPreviewRender() {
        customerPdfPreviewGeneration++
        customerPdfPreviewTask?.let { task ->
            task.cancel(true)
            (task as? Runnable)?.let(customerPdfPreviewExecutor::remove)
        }
        customerPdfPreviewTask = null
        currentCustomerPdfPreviewToken = null
    }

    private fun renderCustomerPdfPreview(
        token: String,
        requestedSheet: Int,
        pagesPerSheet: Int,
        paperSize: String,
        orientation: String,
        pagesPerSheetDirection: String,
        replyProxy: JavaScriptReplyProxy
    ) {
        // One worker and latest-request-wins cancellation prevent multiple full
        // PDF page render pipelines competing for phone CPU and bitmap memory.
        cancelCustomerPdfPreviewRender()
        val generation = customerPdfPreviewGeneration
        val sourceFile = customerUploadPdfPreviews[token]
        val sourceUri = customerUploadPdfPreviewUris[token]
        if (sourceFile == null && sourceUri == null) {
            runCatching {
                replyProxy.postMessage(
                    "CUSTOMER_PDF_PREVIEW_FAILED|$token|Please select this PDF again before previewing it."
                )
            }
            return
        }
        currentCustomerPdfPreviewToken = token
        customerPdfPreviewTask = try {
            customerPdfPreviewExecutor.submit {
                val response = try {
                    openCustomerUploadPdfPreviewDescriptor(token).use { descriptor ->
                        PdfRenderer(descriptor).use { renderer ->
                            require(renderer.pageCount > 0) { "This PDF has no pages to preview." }
                            check(!Thread.currentThread().isInterrupted) {
                                "PDF preview render cancelled."
                            }
                            val sheetCount = (renderer.pageCount + pagesPerSheet - 1) / pagesPerSheet
                            val sheetIndex = requestedSheet.coerceIn(0, sheetCount - 1)
                            val firstSourcePage = sheetIndex * pagesPerSheet
                            val lastSourcePage = minOf(renderer.pageCount, firstSourcePage + pagesPerSheet)
                            val previewImage = renderCustomerPdfSheet(
                                renderer,
                                firstSourcePage,
                                lastSourcePage,
                                pagesPerSheet,
                                paperSize,
                                orientation,
                                pagesPerSheetDirection
                            )
                            JSONObject()
                                .put("token", token)
                                .put("pageIndex", sheetIndex)
                                .put("pageCount", sheetCount)
                                .put("pagesPerSheet", pagesPerSheet)
                                .put("pagesPerSheetDirection", pagesPerSheetDirection)
                                .put("paperSize", paperSize)
                                .put("orientation", orientation)
                                .put("firstSourcePage", firstSourcePage + 1)
                                .put("lastSourcePage", lastSourcePage)
                                .put("image", previewImage)
                                .put("thumbnails", JSONArray())
                                .let { "CUSTOMER_PDF_PREVIEW|" + it.toString() }
                        }
                    }
                } catch (error: Exception) {
                    "CUSTOMER_PDF_PREVIEW_FAILED|$token|" + message(error)
                }

                if (Thread.currentThread().isInterrupted) return@submit
                runOnUiThread {
                    val stillRetained = when {
                        sourceFile != null -> customerUploadPdfPreviews[token] == sourceFile
                        sourceUri != null -> customerUploadPdfPreviewUris[token] == sourceUri ||
                            customerUploadPdfPreviews[token]?.isFile == true
                        else -> false
                    }
                    if (!isFinishing && !isDestroyed &&
                        generation == customerPdfPreviewGeneration &&
                        currentCustomerPdfPreviewToken == token &&
                        stillRetained
                    ) {
                        customerPdfPreviewTask = null
                        currentCustomerPdfPreviewToken = null
                        runCatching { replyProxy.postMessage(response) }
                    }
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            null
        }
    }

    /**
     * Builds a visual-only sheet preview. Printing still sends the untouched source PDF
     * to Windows, where the selected printer driver performs the real N-up operation.
     */
    private fun renderCustomerPdfSheet(
        renderer: PdfRenderer,
        firstSourcePage: Int,
        lastSourcePageExclusive: Int,
        pagesPerSheet: Int,
        paperSize: String,
        orientation: String,
        pagesPerSheetDirection: String
    ): String {
        val firstPage = renderer.openPage(firstSourcePage)
        val firstPageLandscape = firstPage.width > firstPage.height
        firstPage.close()

        val (shortSideMm, longSideMm) = when (paperSize) {
            "A3" -> 297f to 420f
            "A5" -> 148f to 210f
            "LETTER" -> 215.9f to 279.4f
            "LEGAL" -> 215.9f to 355.6f
            else -> 210f to 297f
        }
        val landscape = when (orientation) {
            "LANDSCAPE" -> true
            "PORTRAIT" -> false
            else -> firstPageLandscape
        }
        val sheetWidth = if (landscape) 1500 else (1500f * shortSideMm / longSideMm).toInt().coerceAtLeast(1)
        val sheetHeight = if (landscape) (1500f * shortSideMm / longSideMm).toInt().coerceAtLeast(1) else 1500
        val bitmap = Bitmap.createBitmap(sheetWidth, sheetHeight, Bitmap.Config.ARGB_8888)
        try {
            val canvas = android.graphics.Canvas(bitmap)
            canvas.drawColor(android.graphics.Color.WHITE)

            val margin = sheetWidth * 0.045f
            val gap = sheetWidth * 0.012f
            val columns = kotlin.math.ceil(kotlin.math.sqrt(pagesPerSheet.toDouble())).toInt().coerceAtLeast(1)
            val rows = kotlin.math.ceil(pagesPerSheet.toDouble() / columns).toInt().coerceAtLeast(1)
            val contentWidth = sheetWidth - margin * 2 - gap * (columns - 1)
            val contentHeight = sheetHeight - margin * 2 - gap * (rows - 1)
            val cellWidth = contentWidth / columns
            val cellHeight = contentHeight / rows
            val maximumPageEdge = maxOf(120, minOf(420, maxOf(cellWidth, cellHeight).toInt()))
            val imagePaint = android.graphics.Paint(
                android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG
            )
            val borderPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.LTGRAY
                style = android.graphics.Paint.Style.STROKE
                strokeWidth = 2f
            }

            for (sourcePage in firstSourcePage until lastSourcePageExclusive) {
                check(!Thread.currentThread().isInterrupted) {
                    "PDF preview render cancelled."
                }
                val slot = sourcePage - firstSourcePage
                val (column, row) = when (pagesPerSheetDirection) {
                    "BottomRight" -> (slot / rows) to (slot % rows)
                    "LeftBottom" -> (columns - 1 - (slot % columns)) to (slot / columns)
                    "BottomLeft" -> (columns - 1 - (slot / rows)) to (slot % rows)
                    "RightTop" -> (slot % columns) to (rows - 1 - (slot / columns))
                    "TopRight" -> (slot / rows) to (rows - 1 - (slot % rows))
                    "LeftTop" -> (columns - 1 - (slot % columns)) to
                        (rows - 1 - (slot / columns))
                    "TopLeft" -> (columns - 1 - (slot / rows)) to
                        (rows - 1 - (slot % rows))
                    "RightBottom" -> (slot % columns) to (slot / columns)
                    else -> (slot % columns) to (slot / columns)
                }
                val left = margin + column * (cellWidth + gap)
                val top = margin + row * (cellHeight + gap)
                val cell = android.graphics.RectF(left, top, left + cellWidth, top + cellHeight)
                val page = renderer.openPage(sourcePage)
                var pageBitmap: Bitmap? = null
                try {
                    val pageScale = minOf(
                        1f,
                        maximumPageEdge.toFloat() / maxOf(page.width, page.height).toFloat()
                    )
                    val pageWidth = maxOf(1, (page.width * pageScale).toInt())
                    val pageHeight = maxOf(1, (page.height * pageScale).toInt())
                    pageBitmap = Bitmap.createBitmap(pageWidth, pageHeight, Bitmap.Config.ARGB_8888)
                    pageBitmap.eraseColor(android.graphics.Color.WHITE)
                    val matrix = android.graphics.Matrix().apply { setScale(pageScale, pageScale) }
                    page.render(
                        pageBitmap,
                        null,
                        matrix,
                        PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY
                    )

                    val inset = minOf(cellWidth, cellHeight) * 0.035f
                    val availableWidth = maxOf(1f, cellWidth - inset * 2)
                    val availableHeight = maxOf(1f, cellHeight - inset * 2)
                    val fit = minOf(
                        availableWidth / pageBitmap.width,
                        availableHeight / pageBitmap.height
                    )
                    val drawWidth = pageBitmap.width * fit
                    val drawHeight = pageBitmap.height * fit
                    val destination = android.graphics.RectF(
                        left + (cellWidth - drawWidth) / 2f,
                        top + (cellHeight - drawHeight) / 2f,
                        left + (cellWidth + drawWidth) / 2f,
                        top + (cellHeight + drawHeight) / 2f
                    )
                    canvas.drawBitmap(pageBitmap, null, destination, imagePaint)
                    canvas.drawRect(cell, borderPaint)
                } finally {
                    pageBitmap?.recycle()
                    page.close()
                }
            }

            // Keep the customer-visible native preview branded consistently with the browser
            // preview. This is preview-only; the source PDF sent to the Agent is unchanged.
            val watermarkPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.LTGRAY
                alpha = 100
                textSize = minOf(sheetWidth, sheetHeight) * 0.045f
                textAlign = android.graphics.Paint.Align.CENTER
                typeface = android.graphics.Typeface.create(
                    "sans-serif",
                    android.graphics.Typeface.BOLD
                )
            }
            canvas.save()
            canvas.rotate(-28f, sheetWidth / 2f, sheetHeight / 2f)
            canvas.drawText(
                "SmartPrint by QuantaEdge",
                sheetWidth / 2f,
                sheetHeight / 2f,
                watermarkPaint
            )
            canvas.restore()

            return ByteArrayOutputStream().use { output ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 88, output)
                android.util.Base64.encodeToString(output.toByteArray(), android.util.Base64.NO_WRAP)
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun renderCustomerPdfPage(
        renderer: PdfRenderer,
        pageIndex: Int,
        maximumEdge: Int,
        quality: Int
    ): String {
        val page = renderer.openPage(pageIndex)
        try {
            val scale = minOf(1f, maximumEdge.toFloat() / maxOf(page.width, page.height).toFloat())
            val width = maxOf(1, (page.width * scale).toInt())
            val height = maxOf(1, (page.height * scale).toInt())
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(android.graphics.Color.WHITE)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                return ByteArrayOutputStream().use { output ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, quality, output)
                    android.util.Base64.encodeToString(output.toByteArray(), android.util.Base64.NO_WRAP)
                }
            } finally {
                if (!bitmap.isRecycled) bitmap.recycle()
            }
        } finally {
            page.close()
        }
    }

    private fun showCustomerUploadPdfPreview(token: String) {
        val file = materializeCustomerUploadPdfPreview(token)
            ?.takeIf { it.isFile && DocumentNamePolicy.isPdf(it) }
        if (file == null) {
            toast("Please select this PDF again before previewing it.")
            return
        }

        documentViewer?.dispose()
        viewingDocument = file
        customerUploadPdfPreviewOpen = true
        pickerMode = false
        profileVisible = false
        setToolbarPage(file.name)
        setToolbarBackAction("Back to upload", ::closeCustomerUploadPdfPreview)
        toolbar.menu.findItem(SWITCH_SHOP)?.isVisible = false
        toolbar.menu.findItem(OPEN_WITH)?.isVisible = false
        accountAction.visibility = View.GONE
        setBottomNavigationVisible(false)
        content.removeAllViews()

        val reader = SmartPrintDocumentViewer(
            context = this,
            startFile = file,
            imageSiblings = emptyList(),
            startPosition = null,
            onNavigateImage = {}
        )
        documentViewer = reader
        content.addView(reader, frameParams())
    }

    private fun closeCustomerUploadPdfPreview() {
        cancelCustomerPdfPreviewRender()
        documentViewer?.dispose()
        documentViewer = null
        viewingDocument = null
        customerUploadPdfPreviewOpen = false
        customerUploadPdfPreviewSensitive = false
        applySensitiveWindowProtection()
        showPrint()
    }

    private fun sameDocument(left: File, right: File): Boolean =
        runCatching { left.canonicalPath == right.canonicalPath }.getOrDefault(false)

    private fun closeDocumentViewer() {
        val reader = documentViewer ?: return
        reader.requestExit { finishCloseDocumentViewer(reader) }
    }

    private fun finishCloseDocumentViewer(expectedReader: SmartPrintDocumentViewer? = null) {
        if (expectedReader != null && documentViewer !== expectedReader) return
        documentViewer?.dispose()
        documentViewer = null
        viewingDocument = null
        privateIdViewerTempFile?.let(idStudioStore::releaseTransientFile)
        privateIdViewerTempFile = null
        customerUploadPdfPreviewOpen = false
        privateIdViewerOpen = false
        privateIdPreviewCaptureAllowed = false
        applySensitiveWindowProtection()
        if (documentViewerReturnToIdStudio) {
            documentViewerReturnToIdStudio = false
            showIdStudioHome()
        } else showFiles()
    }

    private fun openDocument(file: File, detectedMimeType: String? = null) {
        if (idStudioStore.isPreparedDocument(file)) {
            // The encrypted library entry is not a PDF until the store materializes
            // its temporary decrypted copy. Let showDocumentViewer detect that copy.
            showDocumentViewer(file)
            return
        }

        val mediaType = detectedMimeType ?: DocumentNamePolicy.mimeType(file)
        if (DocumentNamePolicy.supportsInAppViewer(mediaType)) {
            showDocumentViewer(file, detectedMimeType = mediaType)
        } else {
            openDocumentExternally(file, mediaType)
        }
    }

    private fun openDocumentExternally(file: File, mediaType: String = DocumentNamePolicy.mimeType(file)) {
        if (idStudioStore.isPreparedDocument(file)) {
            toast("Prepared ID documents can only be viewed and printed inside SmartPrint.")
            return
        }
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.documents", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mediaType)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, AndroidCustomerLocale.translate(this@MainActivity, "Open document")))
        } catch (_: Exception) { toast("No app could open this document.") }
    }

    private fun shareDocument(file: File, detectedMimeType: String? = null) {
        if (idStudioStore.isPreparedDocument(file)) {
            toast("Prepared ID documents cannot be shared outside SmartPrint.")
            return
        }
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.documents", file)
            val mediaType = detectedMimeType ?: DocumentNamePolicy.mimeType(file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mediaType
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newUri(contentResolver, file.name, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, AndroidCustomerLocale.translate(this@MainActivity, "Share document")))
        } catch (_: Exception) { toast("Could not share this document.") }
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent == null) return
        val uris = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
            Intent.ACTION_SEND_MULTIPLE -> {
                @Suppress("DEPRECATION")
                intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.toList().orEmpty()
            }
            else -> emptyList()
        }
        if (uris.isEmpty()) return
        var ok = 0
        var failed = 0
        uris.forEach { uri ->
            try { importUri(uri, folderPath); ok++ } catch (_: Exception) { failed++ }
        }
        reportImport(ok, failed)
        showFiles()
    }

    private fun launchExternal(uri: Uri) {
        try { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
        catch (_: Exception) { toast("No app is available to open this link.") }
    }

    private fun launchIntent(raw: String) {
        try { startActivity(Intent.parseUri(raw, Intent.URI_INTENT_SCHEME).apply { component = null }) }
        catch (_: Exception) { toast("No app is available to open this payment link.") }
    }

    private fun reportImport(ok: Int, failed: Int) {
        when {
            ok == 0 && failed > 0 -> toast("No files imported. Check file access and free storage.")
            failed > 0 -> toast("Imported $ok file(s); $failed could not be imported.")
            ok > 0 -> toast("Imported $ok file(s).")
        }
    }

    private fun parent(path: String) = path.substringBeforeLast('/', "").trim('/')
    private fun card() = MaterialCardView(this).apply {
        radius = dp(21).toFloat()
        cardElevation = dp(2).toFloat()
        strokeWidth = dp(1)
        strokeColor = getColor(R.color.qp_outline)
        rippleColor = ColorStateList.valueOf(android.graphics.Color.TRANSPARENT)
        setCardBackgroundColor(getColor(R.color.qp_card))
        useCompatPadding = false
    }
    private fun text(
        value: String,
        size: Int,
        color: Int,
        bold: Boolean,
        translate: Boolean = true
    ) = TextView(this).apply {
        text = if (translate) AndroidCustomerLocale.translate(this@MainActivity, value) else value
        textSize = maxOf(size, 11).toFloat()
        setTextColor(getColor(color))
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        includeFontPadding = false
    }
    private fun button(value: String, primary: Boolean) = MaterialButton(this).apply {
        text = AndroidCustomerLocale.translate(this@MainActivity, value)
        isAllCaps = false
        minHeight = dp(42)
        minWidth = dp(0)
        insetTop = 0
        insetBottom = 0
        cornerRadius = dp(16)
        setPadding(dp(12), dp(7), dp(12), dp(7))
        textSize = 13f
        if (primary) {
            backgroundTintList = ColorStateList.valueOf(getColor(R.color.qp_primary))
            setTextColor(getColor(R.color.qp_primary_content))
        } else {
            strokeWidth = dp(1)
            strokeColor = ColorStateList.valueOf(getColor(R.color.qp_button_secondary_outline))
            backgroundTintList = ColorStateList.valueOf(getColor(R.color.qp_button_secondary))
            setTextColor(getColor(R.color.qp_text))
        }
    }
    private fun isNightThemeActive(): Boolean =
        (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    private fun linearParams() = LinearLayout.LayoutParams(-1, -2)
    private fun frameParams(): FrameLayout.LayoutParams {
        val width = if (resources.configuration.screenWidthDp >= 1200) dp(1120) else -1
        return FrameLayout.LayoutParams(width, -1, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun toast(value: String) = Toast.makeText(this, AndroidCustomerLocale.translate(this, value), Toast.LENGTH_LONG).show()
    private fun message(e: Exception) = e.message?.takeIf { it.isNotBlank() } ?: "Unexpected error"
}
