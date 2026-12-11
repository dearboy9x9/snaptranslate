package com.kien.snaptranslate.service

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.quicksettings.TileService
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.kien.snaptranslate.MainActivity
import com.kien.snaptranslate.R
import com.kien.snaptranslate.TranslateOverlayActivity
import com.kien.snaptranslate.data.ScreenshotHolder
import com.kien.snaptranslate.data.TranslatePrefs
import java.util.Locale

/**
 * AccessibilityService responsible for:
 * 1. Capturing the screen straight into RAM via takeScreenshot() without saving files.
 * 2. Smart auto-disable via disableSelf():
 *    - Priority 1 (Blacklist): Instant 0-second disableSelf() when opening Banking/E-Wallet/eID apps.
 *    - Priority 2 (Ignored): Ignore own app & SystemUI without changing countdown state.
 *    - Priority 3 (Greenlist): Cancel countdown while browsing Taobao, Pinduoduo, 1688, Xianyu.
 *    - Priority 4 (Idle / Screen Off): Start configurable countdown (default 2 min) and disableSelf() on expiry.
 */
class TranslateAccessibilityService : AccessibilityService() {

    private var idleDisableRunnable: Runnable? = null
    private var isScreenOffReceiverRegistered = false

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                startIdleCountdownIfNeeded()
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        isDisabling = false
        instance = this
        registerScreenOffReceiver()
        requestTileRefresh(this)
        notifyStateChanged()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            return
        }
        val pkg = event.packageName?.toString()?.trim().orEmpty()
        if (pkg.isEmpty()) return

        when {
            // Priority 1: Blacklist (Banking / E-Wallet / VNeID) -> Instant 0s disableSelf()
            isBlacklistedApp(pkg) -> {
                disableForBankingSecurity()
            }
            // Priority 2: Ignored (own app / SystemUI) -> Do not change countdown state
            isIgnoredApp(pkg) -> {
                return
            }
            // Priority 3: Greenlist (4 Chinese shopping apps) -> Cancel countdown, stay active
            isShoppingApp(pkg) -> {
                cancelIdleCountdown()
            }
            // Priority 4: Any other app -> Start idle countdown if not already running
            else -> {
                startIdleCountdownIfNeeded()
            }
        }
    }

    override fun onInterrupt() {
        // No-op
    }

    override fun onUnbind(intent: Intent?): Boolean {
        cleanupServiceState()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        cleanupServiceState()
        super.onDestroy()
    }

    private fun registerScreenOffReceiver() {
        if (isScreenOffReceiverRegistered) return
        try {
            ContextCompat.registerReceiver(
                this,
                screenOffReceiver,
                IntentFilter(Intent.ACTION_SCREEN_OFF),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            isScreenOffReceiverRegistered = true
        } catch (_: Exception) {
        }
    }

    private fun unregisterScreenOffReceiver() {
        if (!isScreenOffReceiverRegistered) return
        try {
            unregisterReceiver(screenOffReceiver)
        } catch (_: Exception) {
        } finally {
            isScreenOffReceiverRegistered = false
        }
    }

    private fun cleanupServiceState() {
        cancelIdleCountdown()
        unregisterScreenOffReceiver()
        if (instance === this) {
            instance = null
        }
        requestTileRefresh(this)
        notifyStateChanged()
    }

    private fun disableForBankingSecurity() {
        cancelIdleCountdown()
        cancelPendingCapture()
        ScreenshotHolder.clear()
        Toast.makeText(
            applicationContext,
            R.string.msg_auto_disabled_banking,
            Toast.LENGTH_SHORT
        ).show()
        performDisableSelf()
    }

    private fun startIdleCountdownIfNeeded() {
        if (idleDisableRunnable != null) return
        val minutes = TranslatePrefs.getAutoDisableMinutes(this)
        if (minutes <= 0) return

        val delayMs = minutes * 60_000L
        val runnable = Runnable {
            idleDisableRunnable = null
            cancelPendingCapture()
            ScreenshotHolder.clear()
            Toast.makeText(
                applicationContext,
                getString(R.string.msg_auto_disabled_idle_fmt, minutes),
                Toast.LENGTH_SHORT
            ).show()
            performDisableSelf()
        }
        idleDisableRunnable = runnable
        mainHandler.postDelayed(runnable, delayMs)
    }

    private fun cancelIdleCountdown() {
        idleDisableRunnable?.let { mainHandler.removeCallbacks(it) }
        idleDisableRunnable = null
    }

    private fun restartCountdownIfActive() {
        if (idleDisableRunnable != null) {
            cancelIdleCountdown()
            startIdleCountdownIfNeeded()
        }
    }

    private fun performDisableSelf() {
        val appContext = applicationContext
        isDisabling = true
        if (instance === this) {
            instance = null
        }
        cancelIdleCountdown()
        unregisterScreenOffReceiver()
        disableSelf()
        requestTileRefresh(appContext)
        notifyStateChanged()
        mainHandler.postDelayed({
            isDisabling = false
            requestTileRefresh(appContext)
            notifyStateChanged()
        }, 500L)
    }

    fun captureScreen() {
        takeScreenshot(
            Display.DEFAULT_DISPLAY,
            mainExecutor,
            object : TakeScreenshotCallback {
                override fun onSuccess(screenshotResult: ScreenshotResult) {
                    val hardwareBuffer = screenshotResult.hardwareBuffer
                    val colorSpace = screenshotResult.colorSpace

                    // Convert HardwareBuffer -> hardware Bitmap -> software ARGB_8888 Bitmap,
                    // then immediately close hardwareBuffer to prevent native memory leaks.
                    val softwareBitmap: Bitmap? = try {
                        val hwBitmap = Bitmap.wrapHardwareBuffer(hardwareBuffer, colorSpace)
                        try {
                            hwBitmap?.copy(Bitmap.Config.ARGB_8888, false)
                        } finally {
                            hwBitmap?.recycle()
                        }
                    } catch (_: Throwable) {
                        null
                    } finally {
                        hardwareBuffer.close()
                    }

                    if (softwareBitmap == null) {
                        Toast.makeText(
                            this@TranslateAccessibilityService,
                            R.string.msg_screenshot_failed,
                            Toast.LENGTH_SHORT
                        ).show()
                        return
                    }

                    // Store solely in RAM singleton (never persisted to storage/MediaStore).
                    ScreenshotHolder.set(softwareBitmap)

                    val overlayIntent = Intent(
                        this@TranslateAccessibilityService,
                        TranslateOverlayActivity::class.java
                    ).apply {
                        addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK or
                                Intent.FLAG_ACTIVITY_NO_ANIMATION or
                                Intent.FLAG_ACTIVITY_CLEAR_TOP
                        )
                    }
                    startActivity(overlayIntent)
                }

                override fun onFailure(errorCode: Int) {
                    val messageRes = if (errorCode == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
                        R.string.msg_screenshot_throttled
                    } else {
                        R.string.msg_screenshot_failed
                    }
                    Toast.makeText(
                        this@TranslateAccessibilityService,
                        messageRes,
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        )
    }

    companion object {
        @Volatile
        private var instance: TranslateAccessibilityService? = null

        @Volatile
        private var isDisabling: Boolean = false

        @Volatile
        var onStateChangedListener: (() -> Unit)? = null

        private val mainHandler = Handler(Looper.getMainLooper())
        private var pendingCaptureRunnable: Runnable? = null

        // Group 1: Ignored apps (do not alter idle countdown state)
        private val IGNORED_PACKAGES = setOf(
            "com.kien.snaptranslate",
            "com.android.systemui"
        )

        // Group 2: Greenlist - 4 Chinese shopping apps (keep service active indefinitely)
        private val SHOPPING_PACKAGES = setOf(
            "com.taobao.taobao",        // Taobao
            "com.taobao.litetao",       // Taobao Lite
            "com.xunmeng.pinduoduo",    // Pinduoduo
            "com.alibaba.wireless",     // 1688
            "com.taobao.idlefish"       // Xianyu (闲鱼)
        )

        // Group 3: Blacklist - Exact Vietnamese Banking, E-Wallet & eID packages (stored lowercase)
        private val BLACKLIST_EXACT_PACKAGES_LOWER = setOf(
            "com.vcb",                          // Vietcombank
            "vn.com.techcombank.bb.app",        // Techcombank
            "com.mbmobile",                     // MB Bank
            "com.vnpay.bidv",                   // BIDV
            "com.vietinbank.ipay",              // VietinBank
            "mobile.acb.com.vn",                // ACB
            "com.vnpay.vpbankonline",           // VPBank Online
            "com.vpbank.neo",                   // VPBank NEO
            "com.tpb.mb.gprsandroid",           // TPBank
            "com.vib.myvib2",                   // VIB
            "com.vnpay.agribank3g",             // Agribank
            "com.sacombank.ewallet",            // Sacombank eWallet
            "com.isacombank.sacombankpay",      // Sacombank Pay
            "com.mservice.momotransfer",        // MoMo
            "vn.com.vng.zalopay",               // ZaloPay
            "com.vnid"                          // VNeID
        )

        // Group 3 (Fallback keyword matching, case-insensitive)
        private val BLACKLIST_KEYWORDS = listOf(
            "bank",
            "ebanking",
            "ipay",
            "vnpay",
            "momo",
            "zalopay",
            "smartbanking"
        )

        fun isIgnoredApp(packageName: String): Boolean =
            packageName.lowercase(Locale.ROOT) in IGNORED_PACKAGES

        fun isShoppingApp(packageName: String): Boolean =
            packageName.lowercase(Locale.ROOT) in SHOPPING_PACKAGES

        fun isBlacklistedApp(packageName: String): Boolean {
            val lower = packageName.lowercase(Locale.ROOT)
            if (lower in BLACKLIST_EXACT_PACKAGES_LOWER) return true
            return BLACKLIST_KEYWORDS.any { keyword -> lower.contains(keyword) }
        }

        fun isRunning(): Boolean = instance != null

        fun isServiceEnabled(context: Context): Boolean {
            if (isDisabling) return false
            if (instance != null) return true
            val enabledServices = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false

            val component = ComponentName(context, TranslateAccessibilityService::class.java)
            val fullName = component.flattenToString()
            val shortName = component.flattenToShortString()
            return enabledServices.split(':').any { entry ->
                entry.equals(fullName, ignoreCase = true) ||
                    entry.equals(shortName, ignoreCase = true)
            }
        }

        /**
         * Manually disables Accessibility immediately (e.g. "Tắt ngay" button in MainActivity).
         */
        fun disableImmediately(context: Context): Boolean {
            val service = instance ?: return false
            cancelPendingCapture()
            ScreenshotHolder.clear()
            service.performDisableSelf()
            return true
        }

        /**
         * Updates any active idle countdown immediately when the user changes the timeout in MainActivity.
         */
        fun onAutoDisableTimeoutChanged() {
            instance?.restartCountdownIfActive()
        }

        private fun cancelPendingCapture() {
            pendingCaptureRunnable?.let { mainHandler.removeCallbacks(it) }
            pendingCaptureRunnable = null
        }

        private fun notifyStateChanged() {
            mainHandler.post {
                onStateChangedListener?.invoke()
            }
        }

        fun requestTileRefresh(context: Context) {
            try {
                TileService.requestListeningState(
                    context.applicationContext,
                    ComponentName(context.applicationContext, TranslateTileService::class.java)
                )
            } catch (_: Exception) {
            }
        }

        /**
         * Waits for Control Center blur/collapse animation to finish (400ms),
         * then triggers screen capture via the active AccessibilityService.
         */
        fun scheduleCapture(context: Context, delayMs: Long = 400L) {
            val appContext = context.applicationContext
            cancelPendingCapture()

            val runnable = Runnable {
                pendingCaptureRunnable = null
                val service = instance
                if (service != null) {
                    service.captureScreen()
                } else {
                    Toast.makeText(
                        appContext,
                        R.string.msg_enable_accessibility_first,
                        Toast.LENGTH_LONG
                    ).show()
                    val setupIntent = Intent(appContext, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    }
                    appContext.startActivity(setupIntent)
                }
            }

            pendingCaptureRunnable = runnable
            mainHandler.postDelayed(runnable, delayMs)
        }
    }
}
