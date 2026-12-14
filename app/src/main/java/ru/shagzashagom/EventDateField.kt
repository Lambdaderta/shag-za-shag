package ru.shagzashagom

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.ResolverStyle
import java.util.Locale

private val isoDatePattern = Regex("([0-9]{4})-([0-9]{2})-([0-9]{2})")
private val localDatePattern = Regex("([0-9]{1,2})([.-])([0-9]{1,2})\\2([0-9]{4})")
private val dateDigitsFormat = DateTimeFormatter.ofPattern("ddMMuuuu", Locale.ROOT)
    .withResolverStyle(ResolverStyle.STRICT)

internal fun eventDateDigits(input: String): String? {
    val text = input.trim()
    isoDatePattern.matchEntire(text)?.destructured?.let { (year, month, day) -> return day + month + year }
    localDatePattern.matchEntire(text)?.destructured?.let { (day, _, month, year) ->
        return day.padStart(2, '0') + month.padStart(2, '0') + year
    }
    val digits = text.filterNot { it == '.' || it == '-' || it.isWhitespace() }
    return digits.takeIf { it.length <= 8 && it.all { digit -> digit in '0'..'9' } }
}

internal fun parseEventDate(digits: String): LocalDate? = try {
    if (digits.length == 8) LocalDate.parse(digits, dateDigitsFormat).takeIf { it.year > 0 } else null
} catch (_: DateTimeParseException) {
    null
}

internal fun eventDateError(digits: String, date: LocalDate?, today: LocalDate): String? = when {
    digits.isEmpty() -> null
    digits.length < 8 -> "Введите все 8 цифр даты."
    date == null -> "Проверьте день, месяц и год. Такой даты нет."
    date > today -> "Дата события не может быть позже сегодняшней."
    else -> null
}

private val dateInput = InputTransformation {
    val input = asCharSequence().toString()
    val digits = eventDateDigits(input)
    when {
        digits == null -> revertAllChanges()
        digits != input -> replace(0, length, digits)
    }
}

private val dateOutput = OutputTransformation {
    // Insert from right to left so the second insertion uses the original digit positions.
    if (length > 4) replace(4, 4, ".")
    if (length > 2) replace(2, 2, ".")
}

@Composable
internal fun EventDateField(state: TextFieldState, error: String?, modifier: Modifier = Modifier) {
    OutlinedTextField(
        state = state,
        modifier = modifier,
        label = { Text("Дата события (если известна)") },
        placeholder = { Text("ДД.ММ.ГГГГ") },
        supportingText = { Text(error ?: "Введите день, месяц и год цифрами, например 15022024.") },
        isError = error != null,
        inputTransformation = dateInput,
        outputTransformation = dateOutput,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        lineLimits = TextFieldLineLimits.SingleLine
    )
}
