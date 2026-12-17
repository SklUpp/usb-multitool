package usb.ui

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Picker input kept outside the list so typing a value never recomposes key rows.
 *
 * Selection is independent from expansion: a checkbox can be ticked without opening
 * the inline editor, while tapping a row expands the editor and typing a non-empty
 * value marks the key as selected. State is pure Compose snapshot state so the
 * lifecycle rules stay testable without a Compose UI test rule.
 */
@Stable
internal class OfficialPickerState {
    var query by mutableStateOf("")
    var searchOpen by mutableStateOf(false)
    var selectedCount by mutableStateOf(0)
        private set
    private val expanded = mutableStateMapOf<String, Boolean>()
    private val selected = mutableStateMapOf<String, Boolean>()
    private val values = mutableStateMapOf<String, String>()
    private val problems = mutableStateMapOf<String, String>()

    fun isExpanded(key: String): Boolean = expanded[key] == true

    fun isSelected(key: String): Boolean = selected[key] == true

    fun valueFor(key: String): String = values[key].orEmpty()

    fun problemFor(key: String): String? = problems[key]

    fun toggleExpanded(key: String) {
        if (isExpanded(key)) expanded.remove(key) else expanded[key] = true
    }

    fun expand(key: String) {
        expanded[key] = true
    }

    fun setSelected(key: String, checked: Boolean) {
        if (checked) selected[key] = true else selected.remove(key)
        selectedCount = selected.count { it.value }
    }

    fun setValue(key: String, value: String) {
        values[key] = value
        problems.remove(key)
        if (value.isNotEmpty() && !isSelected(key)) setSelected(key, true)
    }

    fun setProblem(key: String, problem: String?) {
        if (problem == null) problems.remove(key) else problems[key] = problem
    }

    /** Drop keys that no longer exist in the refreshed catalog. */
    fun prune(keys: Set<String>) {
        expanded.keys.toList().filterNot { it in keys }.forEach(expanded::remove)
        selected.keys.toList().filterNot { it in keys }.forEach(selected::remove)
        values.keys.toList().filterNot { it in keys }.forEach(values::remove)
        problems.keys.toList().filterNot { it in keys }.forEach(problems::remove)
        selectedCount = selected.count { it.value }
    }

    fun clearQuery() {
        query = ""
        problems.clear()
    }
}
