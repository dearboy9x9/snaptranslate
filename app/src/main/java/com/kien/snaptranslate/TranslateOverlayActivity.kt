package com.kien.snaptranslate

import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.google.mlkit.nl.translate.TranslateLanguage
import com.kien.snaptranslate.data.ScreenshotHolder
import com.kien.snaptranslate.data.TranslatePrefs
import com.kien.snaptranslate.databinding.ActivityTranslateOverlayBinding
import com.kien.snaptranslate.ml.ModelManagerHelper
import com.kien.snaptranslate.ml.OcrBlock
import com.kien.snaptranslate.ml.ScreenTranslatorEngine
import com.kien.snaptranslate.ml.TranslatedBlock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Edge-to-Edge fullscreen overlay displaying the RAM screenshot and Google Translate-style
 * offline translations. Swiping Back recycles the Bitmap and exits with zero transition animation.
 */
class TranslateOverlayActivity : AppCompatActivity() {

    private lateinit var binding: ActivityTranslateOverlayBinding
    private val translatorEngine = ScreenTranslatorEngine()

    private var currentTargetLanguage: String = TranslateLanguage.VIETNAMESE
    private var cachedOcrBlocks: List<OcrBlock>? = null
    private val translationCache = mutableMapOf<String, List<TranslatedBlock>>()
    private var translateJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        disableOpenAndCloseTransitions()
        enableImmersiveEdgeToEdge()

        binding = ActivityTranslateOverlayBinding.inflate(layoutInflater)
        setContentView(binding.root)

        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED

        setupToolbarInsets()
        setupControls()
        setupBackGesture()

        currentTargetLanguage = TranslatePrefs.getDefaultTargetLanguage(this)
        updateLanguageButtonLabel()

        loadScreenshotAndTranslate()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        cachedOcrBlocks = null
        translationCache.clear()
        currentTargetLanguage = TranslatePrefs.getDefaultTargetLanguage(this)
        updateLanguageButtonLabel()
        loadScreenshotAndTranslate()
    }

    private fun enableImmersiveEdgeToEdge() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }

        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    private fun disableOpenAndCloseTransitions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    private fun setupToolbarInsets() {
        val baseMarginTop = dpToPx(12)
        val baseMarginEnd = dpToPx(12)
        ViewCompat.setOnApplyWindowInsetsListener(binding.overlayRoot) { _, insets ->
            val topInset = insets.getInsetsIgnoringVisibility(
                WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout()
            ).top
            val rightInset = insets.getInsetsIgnoringVisibility(
                WindowInsetsCompat.Type.displayCutout()
            ).right

            val lp = binding.floatingToolbar.layoutParams as ViewGroup.MarginLayoutParams
            lp.topMargin = topInset + baseMarginTop
            lp.marginEnd = rightInset + baseMarginEnd
            binding.floatingToolbar.layoutParams = lp
            insets
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupControls() {
        // Quick toggle VI <-> EN: re-translates directly from the RAM Bitmap without recapturing
        binding.btnSwitchLang.setOnClickListener {
            currentTargetLanguage = if (currentTargetLanguage == TranslateLanguage.VIETNAMESE) {
                TranslateLanguage.ENGLISH
            } else {
                TranslateLanguage.VIETNAMESE
            }
            updateLanguageButtonLabel()
            runTranslationPipeline()
        }

        // Press-and-hold eye button: hide translated overlay to inspect original Chinese text
        binding.btnPeekOriginal.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    binding.translatedImageView.setShowOverlay(false)
                    view.alpha = 0.65f
                    true
                }
                MotionEvent.ACTION_UP -> {
                    binding.translatedImageView.setShowOverlay(true)
                    view.alpha = 1.0f
                    view.performClick()
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    binding.translatedImageView.setShowOverlay(true)
                    view.alpha = 1.0f
                    true
                }
                else -> false
            }
        }
    }

    private fun setupBackGesture() {
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    closeAndCleanup()
                }
            }
        )
    }

    private fun updateLanguageButtonLabel() {
        binding.btnSwitchLang.setText(
            if (currentTargetLanguage == TranslateLanguage.ENGLISH) {
                R.string.lang_code_en
            } else {
                R.string.lang_code_vi
            }
        )
    }

    private fun loadScreenshotAndTranslate() {
        val bitmap = ScreenshotHolder.get()
        if (bitmap == null || bitmap.isRecycled) {
            closeAndCleanup()
            return
        }

        binding.translatedImageView.setScreenshot(bitmap)
        binding.translatedImageView.setTranslatedBlocks(emptyList())
        binding.translatedImageView.setShowOverlay(true)
        runTranslationPipeline()
    }

    private fun runTranslationPipeline() {
        val bitmap: Bitmap = ScreenshotHolder.get() ?: run {
            closeAndCleanup()
            return
        }
        val targetLang = currentTargetLanguage

        // Instant switch if this language was already translated for the current screenshot
        translationCache[targetLang]?.let { cached ->
            binding.progressTranslating.visibility = View.GONE
            binding.translatedImageView.setTranslatedBlocks(cached)
            if (cached.isEmpty()) {
                showStatusMessage(getString(R.string.msg_no_chinese_found))
            } else {
                hideStatusMessage()
            }
            return
        }

        translateJob?.cancel()
        translateJob = lifecycleScope.launch {
            binding.progressTranslating.visibility = View.VISIBLE
            hideStatusMessage()

            try {
                // 1. Run Chinese OCR once and cache blocks for instant VI <-> EN switching
                val ocrBlocks = cachedOcrBlocks ?: translatorEngine.recognizeChineseBlocks(bitmap).also {
                    cachedOcrBlocks = it
                }

                if (ocrBlocks.isEmpty()) {
                    translationCache[targetLang] = emptyList()
                    binding.translatedImageView.setTranslatedBlocks(emptyList())
                    showStatusMessage(getString(R.string.msg_no_chinese_found))
                    return@launch
                }

                // 2. Verify required offline translation models are downloaded (100% offline)
                if (!ModelManagerHelper.isPairDownloaded(targetLang)) {
                    binding.translatedImageView.setTranslatedBlocks(emptyList())
                    showStatusMessage(getString(R.string.msg_models_not_downloaded))
                    return@launch
                }

                // 3. Translate all blocks offline and sample background/contrast colors
                val translatedBlocks = translatorEngine.translateBlocks(
                    bitmap = bitmap,
                    ocrBlocks = ocrBlocks,
                    targetLanguage = targetLang
                )
                translationCache[targetLang] = translatedBlocks
                binding.translatedImageView.setTranslatedBlocks(translatedBlocks)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                showStatusMessage(getString(R.string.msg_translate_error))
            } finally {
                binding.progressTranslating.visibility = View.GONE
            }
        }
    }

    private fun showStatusMessage(message: String) {
        binding.tvOverlayStatus.text = message
        binding.tvOverlayStatus.visibility = View.VISIBLE
    }

    private fun hideStatusMessage() {
        binding.tvOverlayStatus.visibility = View.GONE
    }

    private fun closeAndCleanup() {
        translateJob?.cancel()
        // Detach bitmap from View before recycling to guarantee zero Canvas draw crashes
        if (::binding.isInitialized) {
            binding.translatedImageView.clear()
        }
        ScreenshotHolder.clear()
        finish()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    override fun onDestroy() {
        translateJob?.cancel()
        if (::binding.isInitialized) {
            binding.translatedImageView.clear()
        }
        translatorEngine.close()
        ScreenshotHolder.clear()
        super.onDestroy()
    }

    private fun dpToPx(dp: Int): Int =
        (dp * resources.displayMetrics.density).toInt()
}
