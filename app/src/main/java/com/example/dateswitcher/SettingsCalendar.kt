package com.example.dateswitcher

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo as Node
import java.time.LocalDate
import java.time.Month
import java.time.YearMonth
import java.time.format.TextStyle
import java.util.Locale

/** Drives only visible controls on the system date settings screen. */
internal class SettingsCalendar(private val service: AccessibilityService) {
    private val locale = Locale.getDefault()
    private val languages = listOf(locale, Locale.ENGLISH, Locale.forLanguageTag("ru"), Locale.forLanguageTag("et"))
    private val monthNames = Month.values().associateWith { month ->
        languages.flatMap { language ->
            TextStyle.values().map { style -> letters(month.getDisplayName(style, language)) }
        }.filter { it.length >= 3 }.toSet()
    }
    private var openedDropdown = false
    private var chosenDay: LocalDate? = null
    private var confirmations = 0

    fun reset() {
        openedDropdown = false
        chosenDay = null
        confirmations = 0
    }

    fun step(root: Node, target: LocalDate, turnAutomaticOn: Boolean, automatic: Boolean): String? {
        val ui = visibleNodes(root)
        val automaticRow = ui.firstOrNull {
            it.matches("Set time automatically", "Automatic date and time", "Automatic date & time", "Автоматическая дата и время",
                "Автоматические дата и время", "Автоматическая установка даты и времени",
                "Автонастройка даты и времени", "Автоустановка даты и времени", "Автоопределение времени",
                "Устанавливать время автоматически", "Automaatne kuupäev ja kellaaeg") ||
                it.id in setOf("auto_time", "auto_date_time", "auto_date_and_time")
        }
        val dateRow = ui.firstOrNull {
            it.matches("Set date", "Установить дату", "Установка даты", "Задать дату", "Настроить дату", "Дата", "Määra kuupäev") ||
                it.id in setOf("date", "set_date")
        }
        val datePage = dateRow != null || ui.any { it.matches("Date & time", "Date and time", "Дата и время", "Kuupäev ja kellaaeg") }
        val confirm = ui.firstOrNull { it.id == "button1" && it.isEnabled }
            ?: ui.firstOrNull { it.matches("Done", "OK", "Готово", "ОК", "Valmis") && it.isEnabled }
        val picker = ui.any { it.className?.toString()?.endsWith("DatePicker") == true ||
            it.id in setOf("datePicker", "date_picker", "day_picker_view_pager", "sem_date_picker") }

        if (picker && confirm != null) {
            if (automatic || turnAutomaticOn) {
                val closed = service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                return if (closed) "close-dialog" else null
            }
            return pick(ui, confirm, target)
        }

        if (datePage && automatic != turnAutomaticOn && automaticRow != null) {
            return if (tap(automaticRow)) "automatic:$turnAutomaticOn" else null
        }
        if (!automatic && !turnAutomaticOn && dateRow != null && automaticRow != null &&
            confirm == null && confirmations < 3 && tap(dateRow)) {
            chosenDay = null
            openedDropdown = false
            return "open-date:$confirmations"
        }
        return null
    }

    private fun pick(ui: List<Node>, confirm: Node, target: LocalDate): String? {
        if (confirmations >= 3) return null
        spinnerDate(ui, confirm, target)?.let { return it }

        val yearList = ui.firstOrNull { it.id == "date_picker_year_picker" ||
            (it.isScrollable && it.className?.toString()?.endsWith("ListView") == true &&
                ui.count { year(it) != null } >= 3) }
        if (yearList != null) {
            val years = visibleNodes(yearList).filter { year(it) != null }
            val exact = years.firstOrNull { year(it) == target.year }
            if (exact != null && tap(exact)) return "year:" + target.year
            val first = years.minOfOrNull { year(it)!! } ?: return null
            val last = years.maxOf { year(it)!! }
            if (target.year in first..last) return null
            return if (scroll(yearList, target.year > last)) "year-list:$first:$last" else null
        }

        val dayPicker = ui.firstOrNull { it.id in setOf("day_picker_view_pager", "date_picker_month_day") ||
            it.className?.toString()?.endsWith("SimpleMonthView") == true }
        val headerYear = ui.firstOrNull {
            it.id in setOf("date_picker_header_year", "date_picker_year", "header_year") && year(it) != null
        }
        val monthHeader = ui.firstOrNull { displayedMonth(it.textOnly) != null && dayLabel(it.textOnly) == null }
        val labelledDays = ui.mapNotNull { node -> dayLabel(node.description)?.let { node to it } }
        val shownMonth = monthHeader?.let { displayedMonth(it.textOnly) }
            ?: labelledDays.groupingBy { YearMonth.from(it.second) }.eachCount().maxByOrNull { it.value }?.key
            ?: return null
        val comparison = YearMonth.from(target).compareTo(shownMonth)
        if (comparison != 0) {
            if (shownMonth.year != target.year && headerYear != null && tap(headerYear)) {
                return "year-header:" + year(headerYear)
            }
            if (shownMonth.year != target.year && monthHeader != null && !openedDropdown) {
                openedDropdown = true
                if (tap(monthHeader)) return "month-header:$shownMonth"
            }
            val arrow = ui.firstOrNull { it.isEnabled && if (comparison < 0) {
                it.id in setOf("prev", "previous", "prev_month", "previous_month", "sem_datepicker_prev", "sem_date_picker_prev") ||
                    it.matches("Previous month", "Previous", "Предыдущий месяц", "Предыдущий", "Eelmine kuu")
            } else {
                it.id in setOf("next", "next_month", "sem_datepicker_next", "sem_date_picker_next") ||
                    it.matches("Next month", "Next", "Следующий месяц", "Следующий", "Järgmine kuu")
            } }
            if (arrow != null && tap(arrow)) return "month:$shownMonth"
            if (dayPicker != null && scroll(dayPicker, comparison > 0)) return "month:$shownMonth"
            return null
        }

        val day = labelledDays.firstOrNull { it.second == target }?.first
            ?: ui.filter { it.textOnly.toIntOrNull() == target.dayOfMonth && it.isClickable && it.isEnabled }.singleOrNull()
            ?: return null
        if (day.isSelected || day.isChecked || chosenDay == target) return confirm(confirm)
        // Virtual day nodes must accept their own click or receive a tap on their own bounds.
        if (!tap(day, walkParents = false)) return null
        chosenDay = target
        return "day:$target"
    }

    private fun spinnerDate(ui: List<Node>, confirm: Node, target: LocalDate): String? {
        val year = spinner(ui, "year") ?: return null
        val month = spinner(ui, "month") ?: return null
        val day = spinner(ui, "day") ?: return null
        val values = listOf(
            Triple(year, year.value.toIntOrNull(), target.year),
            Triple(month, month.value.toIntOrNull() ?: month(month.value)?.value, target.monthValue),
            Triple(day, day.value.toIntOrNull(), target.dayOfMonth)
        )
        for ((control, current, expected) in values) {
            if (current == null) return null
            if (current == expected) continue
            // The picker commits its own scroll action immediately.
            return if (scroll(control.node, expected > current)) "spinner:" + control.node.id + ":$current" else null
        }
        return confirm(confirm)
    }

    private data class Spinner(val node: Node, val value: String)

    private fun spinner(ui: List<Node>, part: String): Spinner? {
        val node = ui.firstOrNull {
            it.id in setOf(part, "date_picker_$part", "sem_datepicker_$part", "sem_date_picker_$part") &&
                (it.isScrollable || it.className?.toString()?.endsWith("NumberPicker") == true)
        } ?: return null
        val center = visibleNodes(node).firstOrNull {
            it.isEditable || it.id in setOf("numberpicker_input", "number_picker_input", "sem_number_picker_input")
        }
        val value = center?.textOnly?.takeIf { it.isNotBlank() } ?: node.textOnly.ifBlank { node.description }
        return Spinner(node, value)
    }

    private fun confirm(node: Node): String? {
        if (!tap(node)) return null
        confirmations++
        return "confirm:$confirmations"
    }

    private fun displayedMonth(label: String): YearMonth? {
        val year = numbers(label).singleOrNull { it in 1900..2200 } ?: return null
        val month = month(label) ?: return null
        return YearMonth.of(year, month)
    }

    private fun dayLabel(label: String): LocalDate? {
        val month = displayedMonth(label) ?: return null
        val day = numbers(label).singleOrNull { it in 1..31 } ?: return null
        return if (day <= month.lengthOfMonth()) month.atDay(day) else null
    }

    private fun month(label: String): Month? {
        val words = " " + letters(label) + " "
        return monthNames.entries.firstOrNull { (_, names) -> names.any { " $it " in words } }?.key
    }

    private fun year(node: Node) = node.textOnly.toIntOrNull()?.takeIf { it in 1900..2200 }
    private fun letters(value: String) = value.lowercase(locale).replace(Regex("[^\\p{L}]+"), " ").trim()
    private fun numbers(value: String) = value.split(Regex("[^\\p{Nd}]+")).mapNotNull { it.toIntOrNull() }

    private fun scroll(node: Node, forward: Boolean): Boolean {
        val standard = if (forward) Node.ACTION_SCROLL_FORWARD else Node.ACTION_SCROLL_BACKWARD
        if (node.performAction(standard)) return true
        val direction = if (forward) Node.AccessibilityAction.ACTION_SCROLL_DOWN else Node.AccessibilityAction.ACTION_SCROLL_UP
        return node.performAction(direction.id)
    }

    private fun tap(node: Node, walkParents: Boolean = true): Boolean {
        if (!node.isVisibleToUser || !node.isEnabled) return false
        var clickable: Node? = node
        repeat(if (walkParents) 4 else 1) {
            val candidate = clickable ?: return@repeat
            val canClick = candidate.isClickable || Node.AccessibilityAction.ACTION_CLICK in candidate.actionList
            if (canClick && candidate.isEnabled && candidate.performAction(Node.ACTION_CLICK)) return true
            clickable = candidate.parent
        }
        val bounds = Rect().apply { node.getBoundsInScreen(this) }
        if (bounds.isEmpty) return false
        val path = Path().apply { moveTo(bounds.exactCenterX(), bounds.exactCenterY()) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 60)).build()
        return service.dispatchGesture(gesture, null, null)
    }

    private fun visibleNodes(root: Node): List<Node> {
        val result = mutableListOf<Node>()
        val pending = ArrayDeque<Node>()
        pending.add(root)
        var visited = 0
        while (pending.isNotEmpty() && visited++ < 1600) {
            val node = pending.removeFirst()
            if (node.isVisibleToUser) result.add(node)
            for (index in 0 until node.childCount) node.getChild(index)?.let { pending.add(it) }
        }
        return result
    }

    private val Node.id get() = viewIdResourceName.orEmpty().substringAfterLast('/')
    private val Node.textOnly get() = text?.toString()?.trim().orEmpty()
    private val Node.description get() = contentDescription?.toString()?.trim().orEmpty()
    private fun Node.matches(vararg labels: String) =
        labels.any { textOnly.equals(it, true) || description.equals(it, true) }
}
