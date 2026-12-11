package com.kien.snaptranslate

import android.content.ComponentName
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.provider.Settings
import android.service.quicksettings.TileService
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.google.mlkit.nl.translate.TranslateLanguage
import com.kien.snaptranslate.data.TranslatePrefs
import com.kien.snaptranslate.databinding.ActivityMainBinding
import com.kien.snaptranslate.ml.ModelManagerHelper
import com.kien.snaptranslate.ml.OfflineModelStatus
import com.kien.snaptranslate.ml.PriceConverter
import com.kien.snaptranslate.service.TranslateAccessibilityService
import com.kien.snaptranslate.service.TranslateTileService
import kotlinx.coroutines.launch

/**
 * Minimalist Vietnamese setup screen for permissions, Hybrid Gemini AI mode & API Key,
 * CNY-to-VND price conversion, offline fallback language packs, default language,
 * and Control Center Quick Settings Tile instructions.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private var isDownloadingModels = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applyEdgeToEdgeInsets()
        loadSavedSettings()
        setupListeners()
    }

    override fun onResume() {
        super.onResume()
        refreshAccessibilityStatus()
        refreshModelStatus()
        requestTileRefresh()
    }

    private fun applyEdgeToEdgeInsets() {
        val basePadH = binding.contentContainer.paddingLeft
        val basePadTop = binding.contentContainer.paddingTop
        val basePadBottom = binding.contentContainer.paddingBottom

        ViewCompat.setOnApplyWindowInsetsListener(binding.rootScroll) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            binding.contentContainer.setPadding(
                basePadH + bars.left,
                basePadTop + bars.top,
                basePadH + bars.right,
                basePadBottom + bars.bottom
            )
            insets
        }
    }

    private fun loadSavedSettings() {
        // Hybrid Gemini AI preferences
        val geminiEnabled = TranslatePrefs.isGeminiEnabled(this)
        val savedKey = TranslatePrefs.getGeminiApiKey(this)
        binding.switchGeminiAi.isChecked = geminiEnabled
        binding.etGeminiApiKey.setText(savedKey)
        updateApiKeyBadge(savedKey.isNotEmpty())
        updateGeminiInputEnabled(geminiEnabled)

        // CNY -> VND price conversion preferences
        val priceEnabled = TranslatePrefs.isPriceConversionEnabled(this)
        val savedRate = TranslatePrefs.getCnyToVndRate(this)
        binding.switchPriceConversion.isChecked = priceEnabled
        binding.etCnyRate.setText(savedRate.toString())
        updatePriceInputsEnabled(priceEnabled)
        updatePricePreview(savedRate)

        // Default target language
        val savedLang = TranslatePrefs.getDefaultTargetLanguage(this)
        val buttonId = if (savedLang == TranslateLanguage.ENGLISH) {
            R.id.btnLangEn
        } else {
            R.id.btnLangVi
        }
        binding.toggleDefaultLang.check(buttonId)
    }

    private fun setupListeners() {
        binding.btnOpenAccessibility.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        // Toggle Hybrid Gemini AI mode
        binding.switchGeminiAi.setOnCheckedChangeListener { _, isChecked ->
            TranslatePrefs.setGeminiEnabled(this, isChecked)
            updateGeminiInputEnabled(isChecked)
        }

        // Save Gemini API Key
        binding.btnSaveApiKey.setOnClickListener {
            val key = binding.etGeminiApiKey.text?.toString()?.trim().orEmpty()
            TranslatePrefs.setGeminiApiKey(this, key)
            updateApiKeyBadge(key.isNotEmpty())
            val msgRes = if (key.isNotEmpty()) R.string.msg_api_key_saved else R.string.msg_api_key_cleared
            Toast.makeText(this, msgRes, Toast.LENGTH_SHORT).show()
            binding.etGeminiApiKey.clearFocus()
        }

        // Toggle CNY -> VND price conversion
        binding.switchPriceConversion.setOnCheckedChangeListener { _, isChecked ->
            TranslatePrefs.setPriceConversionEnabled(this, isChecked)
            updatePriceInputsEnabled(isChecked)
        }

        // Auto-save CNY -> VND exchange rate on valid edit
        binding.etCnyRate.doAfterTextChanged { editable ->
            val parsed = editable?.toString()?.trim()?.toIntOrNull()
            if (parsed != null && parsed > 0) {
                TranslatePrefs.setCnyToVndRate(this, parsed)
                updatePricePreview(parsed)
            }
        }

        binding.btnDownloadModels.setOnClickListener {
            if (!isDownloadingModels) {
                startOfflineModelDownload()
            }
        }

        binding.toggleDefaultLang.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val selectedLang = if (checkedId == R.id.btnLangEn) {
                TranslateLanguage.ENGLISH
            } else {
                TranslateLanguage.VIETNAMESE
            }
            TranslatePrefs.setDefaultTargetLanguage(this, selectedLang)
            requestTileRefresh()
        }
    }

    private fun updateGeminiInputEnabled(enabled: Boolean) {
        binding.tilGeminiApiKey.isEnabled = enabled
        binding.btnSaveApiKey.isEnabled = enabled
    }

    private fun updateApiKeyBadge(hasKey: Boolean) {
        styleStatusBadge(
            textView = binding.tvApiKeyStatus,
            isReady = hasKey,
            readyText = getString(R.string.status_key_saved),
            pendingText = getString(R.string.status_key_empty)
        )
    }

    private fun updatePriceInputsEnabled(enabled: Boolean) {
        binding.tilCnyRate.isEnabled = enabled
        binding.tvPricePreview.alpha = if (enabled) 1.0f else 0.45f
    }

    private fun updatePricePreview(rate: Int) {
        val sample199 = PriceConverter.formatVndCompact(199.0 * rate)
        val sample1200 = PriceConverter.formatVndCompact(1200.0 * rate)
        binding.tvPricePreview.text = getString(R.string.price_preview_fmt, sample199, sample1200)
    }

    private fun refreshAccessibilityStatus() {
        val enabled = TranslateAccessibilityService.isServiceEnabled(this)
        styleStatusBadge(
            textView = binding.tvAccessibilityStatus,
            isReady = enabled,
            readyText = getString(R.string.status_enabled),
            pendingText = getString(R.string.status_disabled)
        )
    }

    private fun refreshModelStatus() {
        lifecycleScope.launch {
            val status = ModelManagerHelper.getModelStatus()
            renderModelStatus(status)
        }
    }

    private fun renderModelStatus(status: OfflineModelStatus) {
        val ready = getString(R.string.model_status_ready)
        val missing = getString(R.string.model_status_missing)

        styleStatusBadge(binding.tvModelZhStatus, status.chineseDownloaded, ready, missing)
        styleStatusBadge(binding.tvModelViStatus, status.vietnameseDownloaded, ready, missing)
        styleStatusBadge(binding.tvModelEnStatus, status.englishDownloaded, ready, missing)

        if (!isDownloadingModels) {
            binding.btnDownloadModels.isEnabled = !status.allDownloaded
            binding.btnDownloadModels.setText(
                if (status.allDownloaded) R.string.btn_models_ready else R.string.btn_download_models
            )
        }
    }

    private fun startOfflineModelDownload() {
        if (!ModelManagerHelper.isWifiConnected(this)) {
            Toast.makeText(this, R.string.download_wifi_required, Toast.LENGTH_LONG).show()
            return
        }

        isDownloadingModels = true
        binding.btnDownloadModels.isEnabled = false
        binding.progressModels.visibility = View.VISIBLE
        binding.progressModels.isIndeterminate = true
        binding.tvDownloadProgress.visibility = View.VISIBLE

        lifecycleScope.launch {
            try {
                ModelManagerHelper.downloadAllModelsOverWifi { step, total, langCode ->
                    val langLabel = when (langCode) {
                        TranslateLanguage.CHINESE -> getString(R.string.model_chinese)
                        TranslateLanguage.VIETNAMESE -> getString(R.string.model_vietnamese)
                        TranslateLanguage.ENGLISH -> getString(R.string.model_english)
                        else -> langCode
                    }
                    binding.tvDownloadProgress.text =
                        getString(R.string.downloading_model_fmt, langLabel, step, total)
                    binding.progressModels.isIndeterminate = false
                    val progressPct = (((step - 1).toFloat() / total.toFloat()) * 100f).toInt()
                        .coerceIn(10, 95)
                    binding.progressModels.setProgressCompat(progressPct, true)
                }

                binding.progressModels.setProgressCompat(100, true)
                binding.tvDownloadProgress.text = getString(R.string.download_complete)
                Toast.makeText(this@MainActivity, R.string.download_complete, Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                val errText = e.localizedMessage ?: "Không rõ lỗi"
                binding.tvDownloadProgress.text = getString(R.string.download_failed_fmt, errText)
                Toast.makeText(
                    this@MainActivity,
                    getString(R.string.download_failed_fmt, errText),
                    Toast.LENGTH_LONG
                ).show()
            } finally {
                isDownloadingModels = false
                binding.progressModels.visibility = View.GONE
                val updated = ModelManagerHelper.getModelStatus()
                renderModelStatus(updated)
            }
        }
    }

    private fun styleStatusBadge(
        textView: TextView,
        isReady: Boolean,
        readyText: String,
        pendingText: String
    ) {
        textView.text = if (isReady) readyText else pendingText
        val bgColor = ContextCompat.getColor(
            this,
            if (isReady) R.color.status_ok_bg else R.color.status_warn_bg
        )
        val txtColor = ContextCompat.getColor(
            this,
            if (isReady) R.color.status_ok_text else R.color.status_warn_text
        )
        textView.backgroundTintList = ColorStateList.valueOf(bgColor)
        textView.setTextColor(txtColor)
    }

    private fun requestTileRefresh() {
        try {
            TileService.requestListeningState(
                this,
                ComponentName(this, TranslateTileService::class.java)
            )
        } catch (_: Exception) {
        }
    }
}
