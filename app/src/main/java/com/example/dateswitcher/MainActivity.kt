package com.example.dateswitcher

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.*

class MainActivity : Activity() {
    private var selected = ""
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("config", MODE_PRIVATE)
        selected = prefs.getString("app", "") ?: ""
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32,32,32,32) }
        fun label(s: String) { root.addView(TextView(this).apply { text = s; textSize = 17f; setPadding(0,12,0,12) }) }
        fun button(s: String, action: () -> Unit): Button = Button(this).apply { text = s; setOnClickListener { action() }; root.addView(this) }
        label("DateSwitcher 2.0 — без root и Shizuku")
        label("01.01.2015 → приложение → 31.12.2037 → Продолжить → повтор")
        button("Включить специальные возможности") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        val pick = Button(this).apply { text = if(selected.isEmpty()) "Выбрать приложение" else selected }
        root.addView(pick)
        pick.setOnClickListener {
            val apps = packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),0)
                .filter { it.activityInfo.packageName != packageName }.sortedBy { it.loadLabel(packageManager).toString().lowercase() }
            val names = apps.map { it.loadLabel(packageManager).toString() }.toTypedArray()
            AlertDialog.Builder(this).setTitle("Приложение").setItems(names) { _, i ->
                selected = apps[i].activityInfo.packageName; pick.text = names[i]; prefs.edit().putString("app",selected).apply()
            }.show()
        }
        label("Время первого запуска в секундах")
        val seconds = EditText(this).apply { inputType = 2; setText(prefs.getInt("seconds",1).toString()) }
        root.addView(seconds)
        button("СТАРТ") {
            val svc = DateService.instance
            if (selected.isEmpty() || svc == null) Toast.makeText(this,"Выберите приложение и включите службу DateSwitcher",Toast.LENGTH_LONG).show()
            else { val n = seconds.text.toString().toIntOrNull()?.coerceIn(1,3600) ?: 1; prefs.edit().putInt("seconds",n).apply(); svc.begin(selected,n) }
        }
        button("СТОП / вернуть автоматическую дату") { DateService.instance?.stopCycle() ?: startActivity(Intent(Settings.ACTION_DATE_SETTINGS)) }
        label("Если календарь Samsung не распознаётся, появится подсказка для ручного выбора даты. При остановке включается автоматическая дата, если она была включена изначально. Смена даты может нарушить работу других приложений.")
        setContentView(ScrollView(this).apply { addView(root) })
    }
}
