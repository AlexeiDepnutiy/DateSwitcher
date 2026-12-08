package com.example.dateswitcher

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.Collator
import java.util.Locale
import kotlin.math.roundToInt

class MainActivity : Activity() {

    private data class LaunchableApp(val name: String, val packageName: String)

    private val config by lazy { getSharedPreferences("config", MODE_PRIVATE) }
    private val recovery by lazy { ClockRecovery(this) }
    private val handler = Handler(Looper.getMainLooper())
    private var observedService: DateService? = null
    private var selectedPackage = ""
    private val stateChanged: () -> Unit = { render() }
    private val checkConnection = object : Runnable {
        override fun run() {
            bindService()
            handler.postDelayed(this, 500)
        }
    }

    private lateinit var setup: LinearLayout
    private lateinit var picker: Button
    private lateinit var seconds: EditText
    private lateinit var start: Button
    private lateinit var stop: Button
    private lateinit var reopenSettings: Button
    private lateinit var serviceStatus: TextView
    private lateinit var counter: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        selectedPackage = config.getString("app", "").orEmpty()
        window.statusBarColor = BRAND_NAVY

        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(24))
            setBackgroundColor(PAGE_BG)
            isFocusableInTouchMode = true
        }
        page.addView(label("DateSwitcher", 32f, bold = true))
        page.addView(label("01.01.2015  →  31.12.2037", 16f, color = SECONDARY))

        setup = card(page)
        setup.addView(label("Подключите службу", 19f, bold = true))
        setup.addView(label(
            "Один раз включите DateSwitcher в разделе «Установленные приложения» специальных возможностей.",
            14f,
            color = SECONDARY
        ))
        setup.addView(button("Включить службу") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        setup.addView(label(
            "Если Android ограничил доступ, в сведениях о DateSwitcher откройте меню ⋮ и выберите «Разрешить ограниченные настройки».",
            13f,
            color = SECONDARY
        ))

        val configuration = card(page)
        configuration.addView(label("Приложение", 19f, bold = true))
        picker = button("Выбрать приложение", ::pickApp)
        configuration.addView(picker)

        seconds = EditText(this).apply {
            id = View.generateViewId()
            inputType = InputType.TYPE_CLASS_NUMBER
            imeOptions = EditorInfo.IME_ACTION_DONE
            setSingleLine()
            setSelectAllOnFocus(true)
            setText(config.getInt("seconds", 1).toString())
            setTextColor(INK)
        }
        configuration.addView(label("Первый запуск, секунд", 15f, bold = true).apply {
            labelFor = seconds.id
        })
        configuration.addView(seconds)

        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        start = button("Старт", ::startCycle).apply {
            backgroundTintList = ColorStateList(
                arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
                intArrayOf(DISABLED_BG, BRAND_NAVY)
            )
            setTextColor(ColorStateList(
                arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
                intArrayOf(SECONDARY, Color.WHITE)
            ))
        }
        stop = button("Стоп") { DateService.instance?.stopCycle() }
        actions.addView(start, LinearLayout.LayoutParams(0, -2, 1f))
        actions.addView(stop, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(8) })
        configuration.addView(actions)

        val status = card(page)
        status.addView(label("Состояние", 19f, bold = true))
        serviceStatus = label("", 15f, color = SECONDARY).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        counter = label("", 15f, bold = true)
        reopenSettings = button("Открыть дату и время") { DateService.instance?.retrySettings() }
        status.addView(serviceStatus)
        status.addView(counter)
        status.addView(reopenSettings)

        setContentView(ScrollView(this).apply {
            isFillViewport = true
            addView(page)
        })
        page.requestFocus()
        render()
    }

    override fun onResume() {
        super.onResume()
        refreshAppLabel()
        render()
        handler.post(checkConnection)
    }

    override fun onPause() {
        handler.removeCallbacks(checkConnection)
        unbindService()
        super.onPause()
    }

    private fun bindService() {
        val service = DateService.instance
        if (service === observedService) return
        unbindService()
        observedService = service
        service?.onStateChanged = stateChanged
        render()
    }

    private fun unbindService() {
        observedService?.let { service ->
            if (service.onStateChanged === stateChanged) service.onStateChanged = null
        }
        observedService = null
    }

    private fun render() {
        val service = DateService.instance
        val running = service?.running == true
        val pending = recovery.pending
        setup.visibility = if (service == null) View.VISIBLE else View.GONE
        picker.isEnabled = !running
        seconds.isEnabled = !running
        start.isEnabled = service != null && !running && !pending && selectedPackage.isNotBlank()
        stop.isEnabled = service != null && (running || pending)
        reopenSettings.visibility = if (service != null && pending && !running) View.VISIBLE else View.GONE

        val message = when {
            running -> service?.status.orEmpty()
            pending -> "Дата ожидает восстановления. Нажмите «Стоп», когда служба DateSwitcher включена."
            service == null -> "Служба DateSwitcher отключена."
            else -> service.status.ifBlank { "Готово к запуску." }
        }
        if (serviceStatus.text.toString() != message) serviceStatus.text = message
        counter.text = "Выполнено циклов: " + (service?.cycles ?: config.getLong("cycles", 0L))
    }

    private fun startCycle() {
        val service = DateService.instance ?: return
        val delay = seconds.text.toString().trim().toIntOrNull()
        if (delay == null || delay !in 1..3600) {
            seconds.error = "Введите целое число секунд от 1 до 3600"
            seconds.requestFocus()
            return
        }
        if (packageManager.getLaunchIntentForPackage(selectedPackage) == null) {
            selectedPackage = ""
            config.edit().remove("app").apply()
            refreshAppLabel()
            render()
            pickApp()
            return
        }

        config.edit().putInt("seconds", delay).apply()
        getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(seconds.windowToken, 0)
        service.begin(selectedPackage, delay)
        render()
    }

    private fun pickApp() {
        val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val collator = Collator.getInstance(Locale.forLanguageTag("ru"))
        val apps = packageManager.queryIntentActivities(query, 0)
            .filter { it.activityInfo.packageName != packageName }
            .map { LaunchableApp(it.loadLabel(packageManager).toString(), it.activityInfo.packageName) }
            .distinctBy { it.packageName }
            .sortedWith { first, second -> collator.compare(first.name, second.name) }
        val nameCounts = apps.groupingBy { it.name }.eachCount()
        val dialog = AlertDialog.Builder(this).setTitle("Выберите приложение")
        if (apps.isEmpty()) {
            dialog.setMessage("Список приложений для запуска пуст.")
        } else {
            val names = apps.map {
                if (nameCounts[it.name] == 1) it.name else it.name + "\n" + it.packageName
            }.toTypedArray()
            dialog.setSingleChoiceItems(names, apps.indexOfFirst { it.packageName == selectedPackage }) { popup, index ->
                selectedPackage = apps[index].packageName
                config.edit().putString("app", selectedPackage).apply()
                refreshAppLabel()
                render()
                popup.dismiss()
            }
        }
        dialog.setNegativeButton("Отмена", null).show()
    }

    private fun refreshAppLabel() {
        picker.text = if (selectedPackage.isBlank()) "Выбрать приложение" else {
            try {
                packageManager.getApplicationInfo(selectedPackage, 0).loadLabel(packageManager)
            } catch (_: PackageManager.NameNotFoundException) {
                selectedPackage = ""
                config.edit().remove("app").apply()
                "Выбрать приложение"
            }
        }
    }

    private fun card(page: LinearLayout) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(12), dp(16), dp(12))
        background = GradientDrawable().apply {
            setColor(Color.WHITE)
            cornerRadius = dp(18).toFloat()
            setStroke(dp(1), BORDER)
        }
        page.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })
    }

    private fun label(value: String, size: Float, color: Int = INK, bold: Boolean = false) =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            setPadding(0, dp(4), 0, dp(4))
            if (bold) setTypeface(null, Typeface.BOLD)
        }

    private fun button(value: String, click: () -> Unit) = Button(this).apply {
        text = value
        isAllCaps = false
        minimumHeight = dp(48)
        setOnClickListener { click() }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    private companion object {
        const val BRAND_NAVY = 0xff25418b.toInt()
        const val PAGE_BG = 0xfff0f3f9.toInt()
        const val INK = 0xff172642.toInt()
        const val SECONDARY = 0xff4c5972.toInt()
        const val BORDER = 0xffdce2ed.toInt()
        const val DISABLED_BG = 0xffdfe5ef.toInt()
    }
}
