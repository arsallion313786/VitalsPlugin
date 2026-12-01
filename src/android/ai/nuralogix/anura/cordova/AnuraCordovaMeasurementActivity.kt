package ai.nuralogix.anura.cordova

import ai.nuralogix.anuracream.ui.views.MeasurementView
import ai.nuralogix.anuracream.utils.DisplayUtil.maximizeScreenBrightness
import ai.nuralogix.anuracream.utils.DisplayUtil.resumeScreenBrightness
import ai.nuralogix.anurasdk.config.CameraConfiguration
import ai.nuralogix.anurasdk.config.Configuration
import ai.nuralogix.anurasdk.config.DfxPipeConfiguration
import ai.nuralogix.anurasdk.config.RenderingVideoSinkConfig
import ai.nuralogix.anurasdk.core.Core
import ai.nuralogix.anurasdk.core.MeasurementPipeline
import ai.nuralogix.anurasdk.core.MeasurementPipelineListener
import ai.nuralogix.anurasdk.core.VideoFormat
import ai.nuralogix.anurasdk.core.entity.MeasurementQuestionnaire
import ai.nuralogix.anurasdk.core.result.MeasurementResults
import ai.nuralogix.anurasdk.core.states.MeasurementState
import ai.nuralogix.anurasdk.error.AnuraError
import ai.nuralogix.anurasdk.face.MediaPipeFaceTracker
import ai.nuralogix.anurasdk.network.TokenStore
import ai.nuralogix.anurasdk.render.Render
import ai.nuralogix.anurasdk.utils.Countdown
import ai.nuralogix.anurasdk.utils.DCResult
import ai.nuralogix.anurasdk.utils.DefaultCountdown
import ai.nuralogix.anurasdk.utils.ImageUtils
import ai.nuralogix.anurasdk.views.AbstractTrackerView
import ai.nuralogix.anurasdk.views.utils.MeasurementUIConfiguration
import ai.nuralogix.dfx.ChunkPayload
import ai.nuralogix.dfx.ConstraintResult
import ai.nuralogix.dfx.ConstraintResult.ConstraintReason
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Resources
import android.opengl.GLSurfaceView.Renderer
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Window
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.LiveData
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.max

class AnuraCordovaMeasurementActivity :
    AppCompatActivity(),
    MeasurementPipelineListener,
    AbstractTrackerView.TrackerViewListener {

    companion object {
        const val TAG = "AnuraCordovaActivity"
        var IMAGE_WIDTH = 640.0f
        var IMAGE_HEIGHT = 480.0f
        var MEASUREMENT_DURATION = 30.0
        var TOTAL_NUMBER_CHUNKS = 6

        const val PREFS_NAME = "anura_cordova_prefs"
        const val KEY_DEVICE_TOKEN = "deviceToken"
        const val KEY_DEVICE_REFRESH_TOKEN = "deviceRefreshToken"
        const val KEY_STUDY_HASH = "studyHash"
        const val KEY_STUDY_CONFIG = "studyConfig"
    }

    private var licenseKey: String = ""
    private var studyID: String = ""
    private var restUrl: String = "https://api.deepaffex.ai"
    private var wsUrl: String = "wss://api.deepaffex.ai"

    private var partnerID: String = ""
    private var questionnaire = MeasurementQuestionnaire()

    private var measurementViewState: MeasurementState = MeasurementState.Off
    private lateinit var core: Core
    private lateinit var measurementPipeline: MeasurementPipeline
    private lateinit var faceTracker: MediaPipeFaceTracker
    private lateinit var videoFormat: VideoFormat
    private lateinit var render: Render
    private lateinit var measurementView: MeasurementView
    private lateinit var measurementUIConfig: MeasurementUIConfiguration
    private lateinit var measurementStartCountdown: Countdown
    private var analyzingAlertDialog: AlertDialog? = null

    private lateinit var prefs: SharedPreferences

    private var savedStudyConfig: String
        get() = prefs.getString(KEY_STUDY_CONFIG, "") ?: ""
        set(value) = prefs.edit().putString(KEY_STUDY_CONFIG, value).apply()

    private var savedStudyHash: String
        get() = prefs.getString(KEY_STUDY_HASH, "") ?: ""
        set(value) = prefs.edit().putString(KEY_STUDY_HASH, value).apply()

    private var savedToken: String
        get() = prefs.getString(KEY_DEVICE_TOKEN, "") ?: ""
        set(value) = prefs.edit().putString(KEY_DEVICE_TOKEN, value).apply()

    private var savedRefreshToken: String
        get() = prefs.getString(KEY_DEVICE_REFRESH_TOKEN, "") ?: ""
        set(value) = prefs.edit().putString(KEY_DEVICE_REFRESH_TOKEN, value).apply()

    private var isNetworkAvailable = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        supportRequestWindowFeature(Window.FEATURE_NO_TITLE)

        prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        readIntentExtras()

        ai.nuralogix.anurasdk.network.DeepAffexDataSpec.REST_SERVER = restUrl
        ai.nuralogix.anurasdk.network.DeepAffexDataSpec.WS_SERVER = wsUrl

        setupTokenStore()

        val layoutId = resources.getIdentifier("activity_anura_measurement", "layout", packageName)
        if (layoutId != 0) {
            setContentView(layoutId)
            val viewId = resources.getIdentifier("measurement_view", "id", packageName)
            if (viewId != 0) {
                measurementView = findViewById(viewId)
            }
        } else {
            finishWithError("Layout activity_anura_measurement not found")
            return
        }

        setupMeasurementView()
        core = Core.createAnuraCore(this)
        setupFaceTracker()
        setupMeasurementDuration()
        setupCountdownTimer()
        setupRenderer()
        setupCustomViews()

        if (savedStudyConfig.isNotEmpty() && savedToken.isNotEmpty()) {
            try {
                createMeasurementPipeline()
            } catch (e: Exception) {
                Log.e(TAG, "Error initializing cached pipeline", e)
            }
        }

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val configUpdated = verifyTokenAndStudyFile()
                withContext(Dispatchers.Main) {
                    if (!isFinishing && !isDestroyed) {
                        if (!this@AnuraCordovaMeasurementActivity::measurementPipeline.isInitialized || configUpdated) {
                            createMeasurementPipeline()
                            if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                                measurementPipeline.setListener(this@AnuraCordovaMeasurementActivity)
                                val status = measurementPipeline.prepare(true)
                                if (status != AnuraError.Core.OK) {
                                    this@AnuraCordovaMeasurementActivity.handleMeasurementError(status)
                                }
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Startup flow warning", e)
            }
        }
    }

    private fun readIntentExtras() {
        intent?.let {
            licenseKey = it.getStringExtra(AnuraPlugin.EXTRA_LICENSE_KEY) ?: ""
            studyID = it.getStringExtra(AnuraPlugin.EXTRA_STUDY_ID) ?: ""
            it.getStringExtra(AnuraPlugin.EXTRA_REST_URL)?.let { url -> if (url.isNotBlank()) restUrl = url }
            it.getStringExtra(AnuraPlugin.EXTRA_WS_URL)?.let { url -> if (url.isNotBlank()) wsUrl = url }

            if (it.hasExtra(AnuraPlugin.EXTRA_HEIGHT)) {
                questionnaire.setHeightInCm(it.getIntExtra(AnuraPlugin.EXTRA_HEIGHT, 175))
            }
            if (it.hasExtra(AnuraPlugin.EXTRA_WEIGHT)) {
                questionnaire.setWeightInKg(it.getIntExtra(AnuraPlugin.EXTRA_WEIGHT, 70))
            }
            if (it.hasExtra(AnuraPlugin.EXTRA_AGE)) {
                questionnaire.setAge(it.getIntExtra(AnuraPlugin.EXTRA_AGE, 30))
            }
            if (it.hasExtra(AnuraPlugin.EXTRA_GENDER)) {
                it.getStringExtra(AnuraPlugin.EXTRA_GENDER)?.let { gender ->
                    questionnaire.setSexAssignedAtBirth(gender)
                }
            }
            partnerID = it.getStringExtra(AnuraPlugin.EXTRA_PARTNER_ID) ?: ""
        }
    }

    private fun setupTokenStore() {
        val tokenStore = object : TokenStore {
            override var tokenUsed: TokenStore.TokenType = TokenStore.TokenType.Device
            override var tokenExpirySettings: TokenStore.TokenExpirySetting = TokenStore.TokenExpirySetting()
            override fun clearTokens(tokenType: TokenStore.TokenType) {
                savedToken = ""
                savedRefreshToken = ""
            }
            override fun getDeviceName(): String = "${Build.MANUFACTURER} / ${Build.MODEL}"
            override fun getLicense(): String = licenseKey
            override fun getToken(): String = savedToken
            override fun getRefreshToken(): String = savedRefreshToken
            override fun extractTokensAndSave(jsonResult: String, tokenType: TokenStore.TokenType) {
                try {
                    val json = JSONObject(jsonResult)
                    val t = if (json.has("Token")) json.optString("Token") else json.optString("token")
                    val rt = if (json.has("RefreshToken")) json.optString("RefreshToken") else json.optString("refreshToken")
                    if (t.isNotBlank()) {
                        ai.nuralogix.anurasdk.network.DeepFXClient.getInstance().setTokenAuthorisation(t)
                        savedToken = t
                        savedRefreshToken = rt
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Error parsing tokens", e)
                }
            }
            override fun getVersionName(): String = "1.0.0"
        }
        ai.nuralogix.anurasdk.network.RestClient.getInstance().setTokenStore(tokenStore)
    }

    private suspend fun verifyTokenAndStudyFile(): Boolean {
        if (savedToken.isEmpty()) {
            val regResult = registerLicense()
            parseAndSaveToken(regResult)
        } else {
            try {
                val statusResult = getLicenseStatus(savedToken)
                val active = JSONObject(statusResult).optBoolean("ActiveLicense", true)
                if (!active) {
                    val regResult = registerLicense()
                    parseAndSaveToken(regResult)
                }
            } catch (e: Exception) {
                try {
                    val regResult = registerLicense()
                    parseAndSaveToken(regResult)
                } catch (ex: Exception) {
                    Log.w(TAG, "License re-registration failed", ex)
                }
            }
        }

        var configUpdated = false
        try {
            val hashResult = getHash(studyID)
            val serverHash = JSONObject(hashResult).optString("MD5Hash")
            if (serverHash != savedStudyHash || savedStudyConfig.isEmpty()) {
                val studyResult = getStudyFile(studyID)
                val json = JSONObject(studyResult)
                savedStudyHash = json.optString("MD5Hash")
                savedStudyConfig = json.optString("ConfigFile")
                configUpdated = true
            }
        } catch (e: Exception) {
            Log.w(TAG, "Hash/study fetch warning", e)
            if (savedStudyConfig.isEmpty()) {
                throw e
            }
        }
        if (savedToken.isNotEmpty()) {
            ai.nuralogix.anurasdk.network.DeepFXClient.getInstance().setTokenAuthorisation(savedToken)
        }
        return configUpdated
    }

    private fun parseAndSaveToken(jsonStr: String) {
        try {
            val json = JSONObject(jsonStr)
            val t = if (json.has("Token")) json.optString("Token") else json.optString("token")
            val rt = if (json.has("RefreshToken")) json.optString("RefreshToken") else json.optString("refreshToken")
            if (t.isNotBlank()) {
                savedToken = t
                savedRefreshToken = rt
                ai.nuralogix.anurasdk.network.DeepFXClient.getInstance().setTokenAuthorisation(t)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error parsing token response", e)
        }
    }

    private suspend fun registerLicense(): String = suspendCancellableCoroutine { continuation ->
        ai.nuralogix.anurasdk.network.RestClient.getInstance().setListener(object : ai.nuralogix.anurasdk.network.RestClient.Listener {
            override fun onResult(action: Int, result: String) {
                if (continuation.isActive) continuation.resume(result)
            }
            override fun onError(error: AnuraError.NetworkErrorInfo?) {
                if (continuation.isActive) continuation.resumeWithException(Exception(error?.errorMessage ?: "License registration failed"))
            }
        })
        ai.nuralogix.anurasdk.network.RestClient.getInstance().registerLicense(
            "${Build.MANUFACTURER} / ${Build.MODEL}",
            "1.0.0",
            licenseKey
        )
    }

    private suspend fun getLicenseStatus(token: String): String = suspendCancellableCoroutine { continuation ->
        ai.nuralogix.anurasdk.network.RestClient.getInstance().setListener(object : ai.nuralogix.anurasdk.network.RestClient.Listener {
            override fun onResult(action: Int, result: String) {
                if (continuation.isActive) continuation.resume(result)
            }
            override fun onError(error: AnuraError.NetworkErrorInfo?) {
                if (continuation.isActive) continuation.resumeWithException(Exception(error?.errorMessage ?: "Token verification failed"))
            }
        })
        ai.nuralogix.anurasdk.network.RestClient.getInstance().verifyToken(token)
    }

    private suspend fun getHash(sID: String): String = suspendCancellableCoroutine { continuation ->
        ai.nuralogix.anurasdk.network.RestClient.getInstance().setListener(object : ai.nuralogix.anurasdk.network.RestClient.Listener {
            override fun onResult(action: Int, result: String) {
                if (continuation.isActive) continuation.resume(result)
            }
            override fun onError(error: AnuraError.NetworkErrorInfo?) {
                if (continuation.isActive) continuation.resumeWithException(Exception(error?.errorMessage ?: "Get hash failed"))
            }
        })
        ai.nuralogix.anurasdk.network.RestClient.getInstance().getHash(savedToken, sID, "default")
    }

    private suspend fun getStudyFile(sID: String): String = suspendCancellableCoroutine { continuation ->
        ai.nuralogix.anurasdk.network.RestClient.getInstance().setListener(object : ai.nuralogix.anurasdk.network.RestClient.Listener {
            override fun onResult(action: Int, result: String) {
                if (continuation.isActive) continuation.resume(result)
            }
            override fun onError(error: AnuraError.NetworkErrorInfo?) {
                if (continuation.isActive) continuation.resumeWithException(Exception(error?.errorMessage ?: "Get study file failed"))
            }
        })
        ai.nuralogix.anurasdk.network.RestClient.getInstance().getStudyFile(savedToken, sID, "default")
    }

    private fun setupMeasurementView() = runOnUiThread {
        measurementUIConfig = MeasurementUIConfiguration()
        measurementView.setMeasurementUIConfiguration(measurementUIConfig)

        with(measurementView.tracker) {
            setImageDimension(IMAGE_HEIGHT, IMAGE_WIDTH)
            setListener(this@AnuraCordovaMeasurementActivity)
        }
    }

    private fun setupCustomViews() = runOnUiThread {
        val viewId = resources.getIdentifier("dfx_sdk_version", "id", packageName)
        if (viewId != 0) {
            val dfxIDText = findViewById<TextView>(viewId)
            if (dfxIDText != null && this::core.isInitialized) {
                dfxIDText.setTextColor(measurementUIConfig.statusMessagesTextColor)
                val versionStr = getStringResource("dfx_id_version")
                dfxIDText.text = String.format(versionStr, core.dfxSdkID, core.coreSdkVersion)
            }
        }
    }

    private fun setupFaceTracker() {
        val display = resources.displayMetrics
        val width = display.widthPixels
        val height = display.heightPixels
        faceTracker = MediaPipeFaceTracker(core.context)
        faceTracker.setTrackingRegion(0, 0, width, height)
    }

    private fun setupMeasurementDuration() {
        val dfxConfig = DfxPipeConfiguration(this, null)
        TOTAL_NUMBER_CHUNKS =
            dfxConfig.getRuntimeParameterInt(DfxPipeConfiguration.RuntimeKey.TOTAL_NUMBER_CHUNKS, 6)
        val duration = TOTAL_NUMBER_CHUNKS * dfxConfig.getRuntimeParameterFloat(
            DfxPipeConfiguration.RuntimeKey.DURATION_PER_CHUNK,
            5f
        )
        MEASUREMENT_DURATION = duration.toDouble()
        measurementView.tracker.setMeasurementDuration(duration.toDouble())
    }

    private fun setupRenderer() {
        videoFormat = VideoFormat(
            VideoFormat.ColorFormat.RGBA,
            30,
            IMAGE_HEIGHT.toInt(),
            IMAGE_WIDTH.toInt()
        )
        val usingOvalUI = measurementUIConfig.measurementOutlineStyle ==
                MeasurementUIConfiguration.MeasurementOutlineStyle.OVAL
        render = Render.createGL20Render(videoFormat, usingOvalUI)
    }

    private fun createMeasurementPipeline() {
        if (this::measurementPipeline.isInitialized) {
            try {
                measurementPipeline.close()
            } catch (e: Exception) {
                Log.e(TAG, "Error closing previous measurementPipeline", e)
            }
        }

        val configurations = getConfigurations()
        val studyBytes = getStudyFileByteData()

        measurementPipeline = MeasurementPipeline.createMeasurementPipeline(
            core,
            MEASUREMENT_DURATION.toInt(),
            videoFormat,
            studyBytes,
            render,
            configurations,
            faceTracker,
            this
        )

        measurementView.trackerImageView.setRenderer(render as Renderer)

        val w = measurementView.width
        val h = measurementView.height
        if (w > 0 && h > 0) {
            onSizeChanged(w, h, 0, 0)
        }
    }

    private fun getConfigurations(): HashMap<String, Configuration<*, *>> {
        val configurations = HashMap<String, Configuration<*, *>>()
        val cameraConfig = getCameraConfiguration()
        val dfxPipeConfig = getDfxPipeConfiguration()
        val renderingVideoSinkConfig = getRenderingVideoSinkConfig()

        configurations[cameraConfig.id] = cameraConfig
        configurations[dfxPipeConfig.id] = dfxPipeConfig
        configurations[renderingVideoSinkConfig.id] = renderingVideoSinkConfig

        return configurations
    }

    private fun getRenderingVideoSinkConfig(): RenderingVideoSinkConfig {
        val renderingVideoSinkConfig = RenderingVideoSinkConfig(application.applicationContext, null)
        renderingVideoSinkConfig.setRuntimeParameter(
            RenderingVideoSinkConfig.RuntimeKey.UPDATE_HISTOGRAM,
            measurementUIConfig.showHistograms.toString()
        )
        return renderingVideoSinkConfig
    }

    private fun getDfxPipeConfiguration(): DfxPipeConfiguration {
        val dfxPipeConfiguration = DfxPipeConfiguration(applicationContext, null)
        dfxPipeConfiguration.setRuntimeParameter(
            DfxPipeConfiguration.RuntimeKey.CHECK_FACE_DISTANCE,
            true
        )
        dfxPipeConfiguration.setRuntimeParameter(
            DfxPipeConfiguration.RuntimeKey.CHECK_MAX_FACE_DISTANCE,
            true
        )
        dfxPipeConfiguration.setRuntimeParameter(
            DfxPipeConfiguration.RuntimeKey.CHECK_FACE_CENTERED,
            true
        )
        dfxPipeConfiguration.setRuntimeParameter(
            DfxPipeConfiguration.RuntimeKey.CHECK_FACE_DIRECTION,
            true
        )
        dfxPipeConfiguration.setRuntimeParameter(
            DfxPipeConfiguration.RuntimeKey.CHECK_FACE_MOVEMENT,
            true
        )
        return dfxPipeConfiguration
    }

    private fun getCameraConfiguration(): CameraConfiguration {
        return CameraConfiguration(this, null)
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun getStudyFileByteData(): ByteArray {
        return Base64.decode(savedStudyConfig, 0, savedStudyConfig.length)
    }

    private fun setupStarPositionsBasedOnScreenSize() = runOnUiThread {
        val screenWidth = Resources.getSystem().displayMetrics.widthPixels
        val screenHeight = Resources.getSystem().displayMetrics.heightPixels
        val xScale = screenWidth.toFloat() / IMAGE_HEIGHT
        val yScale = screenHeight.toFloat() / IMAGE_WIDTH
        val scale = max(xScale, yScale)
        val top = (474 * scale).toInt()
        measurementView.setStarsPosition(30, top, 30, 0)
    }

    private fun setupCountdownTimer() {
        measurementStartCountdown = DefaultCountdown(3, object : Countdown.Listener {
            override fun onCountdownTick(value: Int) {
                runOnUiThread {
                    measurementView.setCountdown(value.toString())
                }
            }

            override fun onCountdownEnd() {
                startMeasurement()
            }

            override fun onCountdownCancel() {
                runOnUiThread {
                    measurementView.setCountdown("")
                }
            }
        })
    }

    private fun startMeasurement() {
        if (!this::core.isInitialized || !this::measurementPipeline.isInitialized) return
        val status = measurementPipeline.startMeasurement(
            questionnaire,
            studyID,
            partnerID
        )
        if (status == AnuraError.Core.OK) {
            setupMeasurementViewForStartMeasurement()
        }
    }

    private fun stopMeasurement() = runOnUiThread {
        if (!this::core.isInitialized || !this::measurementPipeline.isInitialized) return@runOnUiThread
        val status = measurementPipeline.stopMeasurement()
        if (status == AnuraError.Core.OK) {
            dismissAnalyzingDialog()
            resetMeasurementView()
        }
    }

    private fun setupMeasurementViewForStartMeasurement() = runOnUiThread {
        with(measurementView) {
            with(tracker) {
                showMeasurementProgress(true)
                setMeasurementProgress(0.0f)
            }
            promptMsg = ""
            setCountdown("")
        }
    }

    private fun resetMeasurementView() = runOnUiThread {
        resumeScreenBrightness(this)
        if (this::measurementStartCountdown.isInitialized) {
            measurementStartCountdown.cancel()
        }

        with(measurementView) {
            with(tracker) {
                showMask(true)
                showMeasurementProgress(false)
                setMeasurementProgress(0.0f)
                flipTrackerColor(false)
                showHistograms(false)
            }
            reset()
            showHeartRate(false)
            showStars(false)
        }
        setupStarPositionsBasedOnScreenSize()
    }

    private fun prepareViewForHoldState() = runOnUiThread {
        measurementView.tracker.flipTrackerColor(true)
        with(measurementView) {
            promptMsg = getStringResource("MEASURING_PERFECT")
            tracker.showHistograms(measurementUIConfig.showHistograms)
            showHeartRate(false)
            setStars(0f)
            showStars(true)
        }
    }

    private fun handleMeasurementViewState(state: MeasurementState) = runOnUiThread {
        if (!isNetworkAvailable &&
            (state == MeasurementState.Idle
                    || state == MeasurementState.Extracting
                    || state == MeasurementState.Hold
                    || state == MeasurementState.ReadyToMeasure)
        ) {
            setMeasurementErrorMsg(getStringResource("ERR_CONSTRAINT_NO_NETWORK"))
            return@runOnUiThread
        }

        if (state == measurementViewState) return@runOnUiThread

        when (state) {
            MeasurementState.Off -> {
                resetMeasurementView()
            }
            MeasurementState.Calibrating -> {
                // reserved
            }
            MeasurementState.Locked -> {
                resetMeasurementView()
            }
            MeasurementState.Idle -> {
                resetMeasurementView()
                measurementView.promptMsg = getStringResource("MEASURING_MSG_DEFAULT")
            }
            MeasurementState.Extracting -> {
                resetMeasurementView()
                maximizeScreenBrightness(this)
                measurementView.tracker.showHistograms(measurementUIConfig.showHistograms)
            }
            MeasurementState.Hold -> {
                prepareViewForHoldState()
            }
            MeasurementState.ReadyToMeasure -> {
                if (this::measurementStartCountdown.isInitialized) {
                    measurementStartCountdown.start()
                }
                measurementView.promptMsg = getStringResource("MEASURING_COUNTDOWN")
            }
            MeasurementState.Measuring -> {
                with(measurementView) {
                    showHeartRate(true)
                    setHeartRate("--")
                    promptMsg = ""
                }
            }
            MeasurementState.Analyzing -> {
                resumeScreenBrightness(this)
                resetMeasurementView()
                displayAnalyzingDialog()
            }
            MeasurementState.Complete -> {
                stopMeasurement()
            }
            MeasurementState.Failure -> {
                stopMeasurement()
            }
        }
        measurementViewState = state
    }

    private fun displayAnalyzingDialog() = runOnUiThread {
        dismissAnalyzingDialog()
        analyzingAlertDialog = AlertDialog.Builder(this)
            .setMessage("Analyzing...")
            .setCancelable(false)
            .create()
        analyzingAlertDialog?.show()
    }

    private fun dismissAnalyzingDialog() = runOnUiThread {
        analyzingAlertDialog?.dismiss()
        analyzingAlertDialog = null
    }

    private fun finishWithSuccess(results: MeasurementResults) {
        dismissAnalyzingDialog()
        try {
            val jsonObj = JSONObject()
            jsonObj.put("status", "success")
            jsonObj.put("measurementID", results.measurementID)
            jsonObj.put("snr", results.snr)
            jsonObj.put("isSNRGood", results.isSNRGood)

            val resultsMapObj = JSONObject()
            for ((key, signalResult) in results.allResults) {
                resultsMapObj.put(key, signalResult.value)
            }
            jsonObj.put("results", resultsMapObj)

            val resultIntent = Intent()
            resultIntent.putExtra(AnuraPlugin.EXTRA_MEASUREMENT_RESULTS, jsonObj.toString())
            setResult(Activity.RESULT_OK, resultIntent)
        } catch (e: Exception) {
            val resultIntent = Intent()
            resultIntent.putExtra(AnuraPlugin.EXTRA_ERROR_MESSAGE, "Failed to serialize results: ${e.message}")
            setResult(Activity.RESULT_CANCELED, resultIntent)
        }
        finish()
    }

    private fun finishWithError(errorMsg: String) {
        Log.e(TAG, "finishWithError: $errorMsg")
        dismissAnalyzingDialog()
        val resultIntent = Intent()
        resultIntent.putExtra(AnuraPlugin.EXTRA_ERROR_MESSAGE, errorMsg)
        setResult(Activity.RESULT_CANCELED, resultIntent)
        finish()
    }

    private fun getStringResource(name: String): String {
        val id = resources.getIdentifier(name, "string", packageName)
        return if (id != 0) getString(id) else name
    }

    //region MeasurementPipelineListener callbacks
    override fun onNetworkChange(isAvailable: Boolean) {
        isNetworkAvailable = isAvailable
        if (!isAvailable && (measurementViewState != MeasurementState.ReadyToMeasure
                    && measurementViewState != MeasurementState.Measuring
                    && measurementViewState != MeasurementState.Analyzing)
        ) {
            setMeasurementErrorMsg(getStringResource("ERR_CONSTRAINT_NO_NETWORK"))
        }
    }

    override fun onMeasurementStateLiveData(measurementState: LiveData<MeasurementState>?) {
        measurementState?.observe(this) { state -> handleMeasurementViewState(state) }
    }

    override fun onMeasurementCreated(measurementID: String?) {
        Log.d(TAG, "measurementID:$measurementID")
    }

    override fun onMeasurementLightParam(
        dcResult: DCResult,
        ISO: Int,
        maxISO: Int,
        exposureDuration: Long,
        aeCompensation: Int,
        lightQAS: Float
    ) = runOnUiThread {
        measurementView.setStars(lightQAS)
    }

    override fun onHistogramReceived(regionCenters: FloatArray, histograms: FloatArray) = runOnUiThread {
        Log.d(TAG, "onHistogramReceived")
        measurementView.tracker.setHistograms(histograms, regionCenters)
    }

    override fun onMeasurementConstraint(
        isMeasuring: Boolean,
        status: ConstraintResult.ConstraintStatus,
        constraints: MutableMap<String, ConstraintResult.ConstraintStatus>
    ) {
        var constraintReason: ConstraintReason = ConstraintReason.UNKNOWN
        constraints.forEach {
            constraintReason = ConstraintResult.getConstraintReasonFromString(it.key)
        }
        setConstraintMessage(isMeasuring, status, constraintReason)
    }

    private fun setConstraintMessage(
        isMeasuring: Boolean,
        status: ConstraintResult.ConstraintStatus,
        eReason: ConstraintReason
    ) {
        var constraintMessage = ""

        when (eReason) {
            ConstraintReason.UNKNOWN,
            ConstraintReason.IMAGE_EMPTY ->
                constraintMessage = getStringResource("MEASURING_MSG_DEFAULT")

            ConstraintReason.FACE_OFFTARGET,
            ConstraintReason.FACE_NONE ->
                constraintMessage = if (isMeasuring) {
                    getStringResource("ERR_CONSTRAINT_POSITION")
                } else {
                    getStringResource("WARNING_CONSTRAINT_POSITION")
                }

            ConstraintReason.FACE_FAR ->
                constraintMessage = if (isMeasuring) {
                    getStringResource("ERR_CONSTRAINT_TOO_FAR")
                } else {
                    getStringResource("WARNING_CONSTRAINT_TOO_FAR")
                }

            ConstraintReason.FACE_MOVEMENT,
            ConstraintReason.CAMERA_MOVEMENT ->
                constraintMessage = if (isMeasuring) {
                    getStringResource("ERR_CONSTRAINT_MOVEMENT")
                } else {
                    getStringResource("WARNING_CONSTRAINT_MOVEMENT")
                }

            ConstraintReason.LOW_FPS ->
                constraintMessage = if (isMeasuring) {
                    getStringResource("ERR_CONSTRAINT_FPS")
                } else {
                    getStringResource("WARNING_CONSTRAINT_FPS")
                }

            ConstraintReason.IMAGE_BRIGHT,
            ConstraintReason.IMAGE_BACKLIT ->
                constraintMessage = if (isMeasuring) {
                    getStringResource("ERR_CONSTRAINT_BRIGHTNESS")
                } else {
                    getStringResource("WARNING_CONSTRAINT_BRIGHTNESS")
                }

            ConstraintReason.IMAGE_QUALITY,
            ConstraintReason.IMAGE_DARK ->
                constraintMessage = if (isMeasuring) {
                    getStringResource("ERR_CONSTRAINT_DARKNESS")
                } else {
                    getStringResource("WARNING_CONSTRAINT_DARKNESS")
                }

            ConstraintReason.FACE_DIRECTION ->
                constraintMessage = if (isMeasuring) {
                    getStringResource("ERR_CONSTRAINT_GAZE")
                } else {
                    getStringResource("WARNING_CONSTRAINT_GAZE")
                }

            ConstraintReason.FACE_NEAR -> {
                constraintMessage = if (isMeasuring) {
                    getStringResource("ERR_CONSTRAINT_POSITION")
                } else {
                    getStringResource("WARNING_CONSTRAINT_TOO_CLOSE")
                }
            }
        }

        if (isMeasuring && (status == ConstraintResult.ConstraintStatus.Error
                    || status == ConstraintResult.ConstraintStatus.Warn)
        ) {
            val measurementCancelledMessage = getStringResource("MEASUREMENT_CANCELED")
            constraintMessage = "$measurementCancelledMessage\n $constraintMessage"
        }

        runOnUiThread {
            if (isNetworkAvailable) {
                measurementView.promptMsg = constraintMessage
            }
        }
    }

    override fun onMeasurementProgress(progressPercent: Float, frameRate: Float) = runOnUiThread {
        measurementView.tracker.setMeasurementProgress(progressPercent)
    }

    override fun onMeasurementPartialResult(payload: ChunkPayload?, results: MeasurementResults) {
        Log.d(TAG, "onMeasurementPartialResult - MeasurementID ${results.measurementID} - ${results.chunkOrder}")
        handleResultSNR(results, false)
    }

    override fun onMeasurementDone(payload: ChunkPayload?, results: MeasurementResults) {
        Log.d(TAG, "onMeasurementDone - MeasurementID ${results.measurementID} - ${results.chunkOrder}")
        handleResultSNR(results, true)
    }

    private fun handleResultSNR(results: MeasurementResults, isFinalResult: Boolean) {
        val resultIndex = results.chunkOrder
        Log.d(TAG, "Current result index=$resultIndex and snr=${results.snr}")

        updateHeartRateResult(results)

        if (this::measurementPipeline.isInitialized && measurementPipeline.shouldCancelMeasurement(results.snr, resultIndex)) {
            Log.d("handleResultSNR-shouldCancel", "stopMeasurement")
            stopMeasurement()
            setMeasurementErrorMsg(getStringResource("ERR_MSG_SNR_SHORT"))
            return
        }

        if (isFinalResult) {
            Log.d("handleResultSNR-isLastResult", "stopMeasurement")
            finishWithSuccess(results)
        }
    }

    private fun setMeasurementErrorMsg(message: String) = runOnUiThread {
        val measurementCancelledMessage = getStringResource("MEASUREMENT_CANCELED")
        val errorMsg = "$measurementCancelledMessage\n$message"
        measurementView.promptMsg = errorMsg
        resetMeasurementView()
    }

    private fun updateHeartRateResult(results: MeasurementResults) = runOnUiThread {
        if (!results.heartRate.isNaN()) {
            measurementView.setHeartRate(String.format("%.0f", results.heartRate))
        } else {
            measurementView.setHeartRate("--")
        }
    }

    override fun onMeasurementError(error: AnuraError) {
        Log.d(TAG, "onMeasurementError")
        handleMeasurementError(error)
    }

    fun handleMeasurementError(error: AnuraError) = runOnUiThread {
        Log.d(TAG, "handleMeasurementError:$error")
        when (error) {
            is AnuraError.Core -> {
                val errorMessage = when (error) {
                    AnuraError.Core.FACE_TRACKER_ERROR -> {
                        getStringResource("FACE_TRACKER_ERROR")
                    }

                    AnuraError.Core.CAMERA_NOT_SUPPORTED -> {
                        getStringResource("CAMERA_NOT_SUPPORTED_ERROR")
                    }

                    else -> {
                        ""
                    }
                }
                if (errorMessage.isNotBlank()) {
                    resetMeasurementView()
                    measurementView.promptMsg = errorMessage
                }
            }
            AnuraError.Network.LICENSE_EXPIRED -> {
                Toast.makeText(
                    this,
                    getStringResource("ERR_SERVER_CONNECTION"),
                    Toast.LENGTH_LONG
                ).show()
            }

            AnuraError.Network.LOW_SNR -> {
                setMeasurementErrorMsg(getStringResource("ERR_MSG_SNR_SHORT"))
            }

            AnuraError.Network.DFX_VALIDATION_ERROR -> {
                setMeasurementErrorMsg(getStringResource("ERR_MSG_ANALYZER_FAILED"))
            }

            AnuraError.Network.DFX_GENERAL_ERROR, AnuraError.Network.DFX_DISCONNECTED_ERROR -> {
                setMeasurementErrorMsg(getStringResource("ERR_SERVER_CONNECTION"))
            }

            AnuraError.Network.DFX_REQUEST_TIMEOUT -> {
                setMeasurementErrorMsg(getStringResource("ERR_SERVER_CONNECTION"))
            }

            AnuraError.Network.LICENSE_TOKEN_EXPIRED,
            AnuraError.Network.LICENSE_TOKEN_INVALID -> {
                setMeasurementErrorMsg(getStringResource("ERR_MSG_ANALYZER_FAILED"))
            }

            else -> {
                setMeasurementErrorMsg(getStringResource("ERR_MSG_MEASUREMENT_FAILED"))
            }
        }

        stopMeasurement()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = runOnUiThread {
        Log.d(TAG, "onSizeChanged w=$w h=$h")
        if (this::measurementUIConfig.isInitialized) {
            val targetBox = ImageUtils.getFaceTargetBox(
                w,
                h,
                IMAGE_HEIGHT.toInt(),
                IMAGE_WIDTH.toInt(),
                measurementUIConfig.measurementOutlineStyle == MeasurementUIConfiguration.MeasurementOutlineStyle.OVAL
            )
            measurementView.tracker.setFaceTargetBox(targetBox)
        }
        if (this::faceTracker.isInitialized) {
            faceTracker.setTrackingRegion(w, h, IMAGE_HEIGHT.toInt(), IMAGE_WIDTH.toInt())
        }
        if (this::measurementPipeline.isInitialized) {
            measurementPipeline.setScreenSize(w, h, oldw, oldh)
        }
    }
    //endregion

    override fun onResume() {
        super.onResume()
        if (this::core.isInitialized && this::measurementPipeline.isInitialized) {
            measurementPipeline.setListener(this)
            val status = measurementPipeline.prepare(true)
            if (status != AnuraError.Core.OK) {
                this@AnuraCordovaMeasurementActivity.handleMeasurementError(status)
            }
        }
        setupStarPositionsBasedOnScreenSize()
    }

    override fun onPause() {
        super.onPause()
        stopMeasurement()
        if (this::core.isInitialized && this::measurementPipeline.isInitialized) {
            measurementPipeline.unprepare()
            resumeScreenBrightness(this)
        }
    }

    override fun onDestroy() {
        Log.d(TAG, "Activity destroyed")
        if (this::measurementStartCountdown.isInitialized) {
            measurementStartCountdown.stop()
        }
        if (this::faceTracker.isInitialized) {
            try {
                faceTracker.close()
            } catch (e: Exception) {
                Log.e(TAG, "Error closing faceTracker: " + e.message)
            }
        }
        if (this::measurementPipeline.isInitialized) {
            try {
                measurementPipeline.close()
            } catch (e: Exception) {
                Log.e(TAG, "Error closing measurementPipeline: " + e.message)
            }
        }
        dismissAnalyzingDialog()
        super.onDestroy()
    }
}
