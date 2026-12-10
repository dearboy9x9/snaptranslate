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
import androidx.lifecycle.lifecycleScope
import com.google.mlkit.nl.translate.TranslateLanguage
import com.kien.snaptranslate.data.TranslatePrefs
import com.kien.snaptranslate.databinding.ActivityMainBinding
import com.kien.snaptranslate.ml.ModelManagerHelper
import com.kien.snaptranslate.ml.OfflineModelStatus
import com.kien.snaptranslate.service.TranslateAccessibilityService
import com.kien.snaptranslate.service.TranslateTileService
import kotlinx.coroutines.launch

/**
 * Minimalist Vietnamese setup screen for permissions, offline language packs,
 * default translation direction, and Control Center Quick Settings Tile instructions.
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
        setupListeners()
        loadDefaultLanguageSelection()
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

    private fun setupListeners() {
        binding.btnOpenAccessibility.setOnClickListener {
            val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            startActivity(intent)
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

    private fun loadDefaultLanguageSelection() {
        val saved = TranslatePrefs.getDefaultTargetLanguage(this)
        val buttonId = if (saved == TranslateLanguage.ENGLISH) {
            R.id.btnLangEn
        } else {
            R.id.btnLangVi
        }
        binding.toggleDefaultLang.check(buttonId)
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
