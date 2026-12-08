package com.example.dateswitcher

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

class DateService : AccessibilityService() {
    companion object {
        var instance: DateService? = null
            private set
        private val FIRST_DATE = LocalDate.of(2015, 1, 1)
        private val SECOND_DATE = LocalDate.of(2037, 12, 31)
        private val DATE_FORMAT = DateTimeFormatter.ofPattern("dd.MM.yyyy")
        private const val SETTINGS_PACKAGE = "com.android.settings"
        private const val SETTINGS_STEP_MS = 305L
        private const val NO_PROGRESS_MS = 9_000L
    }

    private enum class Phase {
        IDLE, FIRST_DATE, FIRST_OPENING, FIRST_ACTIVE, SECOND_DATE, SECOND_OPENING, WAITING,
        RESTORE_AUTO, RESTORE_DATE, RESTORE_ENABLE_AUTO, RESTORE_PAUSED
    }

    private val handler = Handler(Looper.getMainLooper())
    private val tick = Runnable { advance() }
    private val clock by lazy { ClockRecovery(this) }
    private val calendar by lazy { SettingsCalendar(this) }
    private var phase = Phase.IDLE
    private var targetApp = ""
    private var firstDuration = 1_000L
    private var deadline = 0L
    private var progressAt = 0L
    private var lastAction: String? = null
    private var manual = false
    private var stopReason = ""
    private var overlay: LinearLayout? = null
    private var overlayLabel: TextView? = null
    private var continueButton: Button? = null
    private var stopButton: Button? = null

    val running get() = phase != Phase.IDLE
    var status = "Готов к запуску"
        private set
    var cycles = 0L
        private set
    var onStateChanged: (() -> Unit)? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        cycles = getSharedPreferences("config", MODE_PRIVATE).getLong("cycles", 0L)
        if (clock.pending) report("После прерывания требуется восстановить дату")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        removeOverlay()
        if (instance === this) instance = null
        onStateChanged?.invoke()
        onStateChanged = null
        super.onDestroy()
    }

    fun begin(app: String, seconds: Int) {
        if (running) return
        if (clock.pending) {
            stopCycle()
            return
        }
        if (seconds !in 1..3600 || packageManager.getLaunchIntentForPackage(app) == null) {
            report("Выберите доступное приложение и время от 1 до 3600 секунд")
            return
        }
        if (!showOverlay()) {
            report("Android не разрешил показать плавающие кнопки")
            return
        }
        if (!clock.remember()) {
            removeOverlay()
            report("Не удалось сохранить дату для восстановления")
            return
        }
        targetApp = app
        firstDuration = seconds * 1_000L
        recordCycles(0)
        stopReason = ""
        changeDate(Phase.FIRST_DATE, leaveApp = false)
    }

    fun stopCycle() {
        if (!clock.pending || phase in setOf(Phase.RESTORE_AUTO, Phase.RESTORE_DATE, Phase.RESTORE_ENABLE_AUTO)) return
        restore()
    }

    fun retrySettings() {
        when (phase) {
            Phase.IDLE -> if (clock.pending) restore() else Unit
            Phase.FIRST_DATE, Phase.SECOND_DATE -> changeDate(phase, leaveApp = false)
            Phase.RESTORE_PAUSED -> restore()
            Phase.RESTORE_AUTO, Phase.RESTORE_DATE, Phase.RESTORE_ENABLE_AUTO -> {
                resetNavigation()
                openSettings()
                schedule(600)
            }
            else -> Unit
        }
    }

    private fun changeDate(next: Phase, leaveApp: Boolean) {
        phase = next
        resetNavigation()
        report("Установка " + targetDate().format(DATE_FORMAT))
        if (leaveApp) {
            performGlobalAction(GLOBAL_ACTION_HOME)
            handler.postDelayed({ if (phase == next) openSettings() }, 325)
        } else {
            openSettings()
        }
        schedule(750)
    }

    private fun targetDate() = if (phase == Phase.FIRST_DATE) FIRST_DATE else SECOND_DATE

    private fun advance() {
        val now = SystemClock.elapsedRealtime()
        val keyguard = getSystemService(KeyguardManager::class.java)
        if (keyguard.isKeyguardLocked && running && phase != Phase.RESTORE_PAUSED) {
            if (phase == Phase.FIRST_OPENING || phase == Phase.SECOND_OPENING) deadline = now + 15_000
            progressAt = now
            schedule(1_000)
            return
        }
        when (phase) {
            Phase.FIRST_DATE, Phase.SECOND_DATE -> {
                val target = targetDate()
                if (!clock.automatic && LocalDate.now() == target) {
                    launchTarget(first = phase == Phase.FIRST_DATE)
                } else {
                    val current = driveSettings(target, auto = false)
                    if (!current) {
                        report("Установите " + target.format(DATE_FORMAT) + " в настройках")
                        manual = true
                    }
                    schedule(if (manual) 650 else SETTINGS_STEP_MS)
                }
            }
            Phase.FIRST_OPENING, Phase.SECOND_OPENING -> verifyAppOpened(now)
            Phase.FIRST_ACTIVE -> changeDate(Phase.SECOND_DATE, leaveApp = true)
            Phase.RESTORE_AUTO, Phase.RESTORE_DATE, Phase.RESTORE_ENABLE_AUTO -> restoreStep(now)
            Phase.IDLE, Phase.WAITING, Phase.RESTORE_PAUSED -> Unit
        }
    }

    private fun launchTarget(first: Boolean) {
        val launch = packageManager.getLaunchIntentForPackage(targetApp)
        if (launch == null || !startScreen(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))) {
            stopReason = "Не удалось открыть выбранное приложение"
            restore()
            return
        }
        phase = if (first) Phase.FIRST_OPENING else Phase.SECOND_OPENING
        deadline = SystemClock.elapsedRealtime() + 15_000
        report("Открытие приложения")
        schedule(200)
    }

    private fun verifyAppOpened(now: Long) {
        val first = phase == Phase.FIRST_OPENING
        val expected = if (first) FIRST_DATE else SECOND_DATE
        if (clock.automatic || LocalDate.now() != expected) {
            stopReason = "Системная дата снова изменилась"
            restore()
            return
        }
        if (rootInActiveWindow?.packageName?.toString() == targetApp) {
            if (first) {
                phase = Phase.FIRST_ACTIVE
                report(FIRST_DATE.format(DATE_FORMAT))
                schedule(firstDuration)
            } else {
                recordCycles(cycles + 1)
                phase = Phase.WAITING
                report(SECOND_DATE.format(DATE_FORMAT))
            }
        } else if (now >= deadline) {
            stopReason = "Android не показал выбранное приложение"
            restore()
        } else {
            schedule(225)
        }
    }

    private fun restore() {
        handler.removeCallbacksAndMessages(null)
        if (!showOverlay()) {
            report("Откройте настройки даты и времени для восстановления")
            openSettings()
            return
        }
        phase = if (clock.wasAutomatic) Phase.RESTORE_AUTO else Phase.RESTORE_DATE
        deadline = 0
        resetNavigation()
        report("Восстановление даты")
        if (rootInActiveWindow?.packageName?.toString() != SETTINGS_PACKAGE) openSettings()
        schedule(400)
    }

    private fun restoreStep(now: Long) {
        val expected = clock.expectedDate()
        val actual = LocalDate.now()
        val automatic = clock.automatic
        when (phase) {
            Phase.RESTORE_AUTO -> {
                if (automatic && clock.isCurrentDate(actual)) {
                    finishRecovery()
                    return
                }
                if (automatic) {
                    if (deadline == 0L) deadline = now + 14_000
                    if (now < deadline) {
                        schedule(750)
                        return
                    }
                    if (!clock.sameBoot && clock.networkDate() == null) {
                        pauseRecovery("Автоматическая дата включена. Ожидается синхронизация")
                        return
                    }
                    phase = Phase.RESTORE_DATE
                    resetNavigation()
                }
            }
            Phase.RESTORE_DATE -> {
                if (!automatic && actual == expected) {
                    if (!clock.wasAutomatic) {
                        finishRecovery()
                        return
                    }
                    phase = Phase.RESTORE_ENABLE_AUTO
                    resetNavigation()
                }
            }
            Phase.RESTORE_ENABLE_AUTO -> {
                if (automatic && clock.isCurrentDate(actual)) {
                    finishRecovery()
                    return
                }
            }
            else -> return
        }

        val enableAuto = phase != Phase.RESTORE_DATE
        if (!driveSettings(expected, enableAuto)) {
            val instruction = if (enableAuto) "Включите автоматическую дату в настройках"
                else "Восстановите " + expected.format(DATE_FORMAT) + " в настройках"
            pauseRecovery(instruction)
            return
        }
        schedule(SETTINGS_STEP_MS)
    }

    private fun finishRecovery() {
        handler.removeCallbacksAndMessages(null)
        val cleared = clock.clear()
        phase = Phase.IDLE
        removeOverlay()
        val result = if (cleared) "Дата восстановлена" else "Дата восстановлена. Не удалось очистить запись восстановления"
        report(if (stopReason.isEmpty()) result else "$stopReason. $result")
        startScreen(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
    }

    private fun pauseRecovery(instruction: String) {
        phase = Phase.RESTORE_PAUSED
        report(instruction)
    }

    private fun resetNavigation() {
        calendar.reset()
        progressAt = SystemClock.elapsedRealtime()
        lastAction = null
        manual = false
    }

    private fun driveSettings(date: LocalDate, auto: Boolean): Boolean {
        if (manual) return false
        val now = SystemClock.elapsedRealtime()
        if (now - progressAt >= NO_PROGRESS_MS) return false
        val root = rootInActiveWindow
        if (root?.packageName?.toString() != SETTINGS_PACKAGE) return true
        val action = calendar.step(root, date, auto, clock.automatic)
        if (action != null && action != lastAction) {
            progressAt = now
            lastAction = action
        }
        return true
    }

    private fun openSettings() {
        val intent = Intent(Settings.ACTION_DATE_SETTINGS).setPackage(SETTINGS_PACKAGE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (!startScreen(intent)) report("Откройте «Настройки → Дата и время»")
    }

    private fun startScreen(intent: Intent): Boolean =
        runCatching { startActivity(intent) }.isSuccess

    private fun schedule(delay: Long) {
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, delay)
    }

    private fun recordCycles(completed: Long) {
        cycles = completed
        getSharedPreferences("config", MODE_PRIVATE).edit().putLong("cycles", completed).apply()
    }

    private fun report(message: String) {
        status = message
        overlayLabel?.text = "$status\nЦиклы: $cycles"
        continueButton?.isEnabled = phase == Phase.WAITING
        stopButton?.isEnabled = phase !in setOf(Phase.RESTORE_AUTO, Phase.RESTORE_DATE, Phase.RESTORE_ENABLE_AUTO)
        stopButton?.text = if (phase == Phase.RESTORE_PAUSED) "Повторить" else "Стоп"
        onStateChanged?.invoke()
    }

    private fun showOverlay(): Boolean {
        if (overlay != null) return true
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(4), dp(8), dp(4))
            background = GradientDrawable().apply {
                setColor(0xF4223053.toInt())
                cornerRadius = dp(15).toFloat()
            }
        }
        val label = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 12f
            maxWidth = dp(235)
            maxLines = 4
        }
        panel.addView(label)
        val controls = LinearLayout(this)
        val next = Button(this).apply {
            text = "Продолжить"
            isEnabled = false
            isAllCaps = false
            setOnClickListener {
                if (phase == Phase.WAITING) changeDate(Phase.FIRST_DATE, leaveApp = true)
            }
        }
        val stop = Button(this).apply {
            text = "Стоп"
            isAllCaps = false
            setOnClickListener { stopCycle() }
        }
        controls.addView(next)
        controls.addView(stop)
        panel.addView(controls)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            title = "DateSwitcher controls"
            x = dp(8)
            y = dp(9)
        }
        if (runCatching { getSystemService(WindowManager::class.java).addView(panel, params) }.isFailure) return false
        overlay = panel
        overlayLabel = label
        continueButton = next
        stopButton = stop
        return true
    }

    private fun removeOverlay() {
        overlay?.let { panel ->
            runCatching { getSystemService(WindowManager::class.java).removeViewImmediate(panel) }
        }
        overlay = null
        overlayLabel = null
        continueButton = null
        stopButton = null
    }

    private fun dp(value: Int) = (resources.displayMetrics.density * value).roundToInt()
}
