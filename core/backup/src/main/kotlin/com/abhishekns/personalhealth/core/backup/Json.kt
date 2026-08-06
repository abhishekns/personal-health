package com.abhishekns.personalhealth.core.backup

import java.math.BigDecimal

sealed interface JsonValue {
    data class ObjectValue(val fields: Map<String, JsonValue>) : JsonValue

    data class ArrayValue(val values: List<JsonValue>) : JsonValue

    data class StringValue(val value: String) : JsonValue

    data class NumberValue(val value: String) : JsonValue {
        init {
            require(NUMBER.matches(value)) { "Invalid JSON number" }
            require(BigDecimal(value).toString().length <= 256) { "JSON number is too large" }
        }
    }

    data class BooleanValue(val value: Boolean) : JsonValue

    data object NullValue : JsonValue

    private companion object {
        val NUMBER = Regex("-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?")
    }
}

object CanonicalJson {
    fun encode(value: JsonValue): ByteArray =
        buildString { appendValue(value) }.toByteArray(Charsets.UTF_8)

    private fun StringBuilder.appendValue(value: JsonValue) {
        when (value) {
            is JsonValue.ObjectValue -> {
                append('{')
                value.fields.toSortedMap().entries.forEachIndexed { index, (key, child) ->
                    if (index > 0) append(',')
                    appendString(key)
                    append(':')
                    appendValue(child)
                }
                append('}')
            }
            is JsonValue.ArrayValue -> {
                append('[')
                value.values.forEachIndexed { index, child ->
                    if (index > 0) append(',')
                    appendValue(child)
                }
                append(']')
            }
            is JsonValue.StringValue -> appendString(value.value)
            is JsonValue.NumberValue -> append(value.value)
            is JsonValue.BooleanValue -> append(value.value)
            JsonValue.NullValue -> append("null")
        }
    }

    private fun StringBuilder.appendString(value: String) {
        append('"')
        value.forEach { character ->
            when (character) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000c' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (character < ' ') {
                    append("\\u")
                    append(character.code.toString(16).padStart(4, '0'))
                } else {
                    append(character)
                }
            }
        }
        append('"')
    }
}

data class JsonLimits(
    val maximumDepth: Int = 32,
    val maximumStringLength: Int = 16_384,
)

internal class StrictJsonParser(
    bytes: ByteArray,
    private val limits: JsonLimits,
) {
    private val text = bytes.toString(Charsets.UTF_8)
    private var position = 0

    fun parse(): JsonValue {
        val value = readValue(1)
        whitespace()
        require(position == text.length) { "Trailing JSON content" }
        return value
    }

    private fun readValue(depth: Int): JsonValue {
        require(depth <= limits.maximumDepth) { "JSON depth limit exceeded" }
        whitespace()
        require(position < text.length) { "Unexpected end of JSON" }
        return when (text[position]) {
            '{' -> readObject(depth)
            '[' -> readArray(depth)
            '"' -> JsonValue.StringValue(readString())
            't' -> literal("true", JsonValue.BooleanValue(true))
            'f' -> literal("false", JsonValue.BooleanValue(false))
            'n' -> literal("null", JsonValue.NullValue)
            else -> readNumber()
        }
    }

    private fun readObject(depth: Int): JsonValue.ObjectValue {
        position++
        whitespace()
        val fields = linkedMapOf<String, JsonValue>()
        if (consume('}')) return JsonValue.ObjectValue(fields)
        while (true) {
            require(peek() == '"') { "Expected JSON object key" }
            val key = readString()
            require(fields.put(key, JsonValue.NullValue) == null) { "Duplicate JSON object key" }
            whitespace()
            require(consume(':')) { "Expected colon" }
            fields[key] = readValue(depth + 1)
            whitespace()
            if (consume('}')) break
            require(consume(',')) { "Expected comma" }
            whitespace()
        }
        return JsonValue.ObjectValue(fields)
    }

    private fun readArray(depth: Int): JsonValue.ArrayValue {
        position++
        whitespace()
        val values = mutableListOf<JsonValue>()
        if (consume(']')) return JsonValue.ArrayValue(values)
        while (true) {
            values += readValue(depth + 1)
            whitespace()
            if (consume(']')) break
            require(consume(',')) { "Expected comma" }
        }
        return JsonValue.ArrayValue(values)
    }

    private fun readString(): String {
        require(consume('"')) { "Expected string" }
        val result = StringBuilder()
        while (position < text.length) {
            val character = text[position++]
            if (character == '"') {
                require(result.length <= limits.maximumStringLength) {
                    "JSON string limit exceeded"
                }
                return result.toString()
            }
            if (character == '\\') {
                require(position < text.length) { "Incomplete JSON escape" }
                when (val escaped = text[position++]) {
                    '"', '\\', '/' -> result.append(escaped)
                    'b' -> result.append('\b')
                    'f' -> result.append('\u000c')
                    'n' -> result.append('\n')
                    'r' -> result.append('\r')
                    't' -> result.append('\t')
                    'u' -> result.append(readUnicodeEscape())
                    else -> error("Invalid JSON escape")
                }
            } else {
                require(character >= ' ') { "Unescaped JSON control character" }
                result.append(character)
            }
            require(result.length <= limits.maximumStringLength) { "JSON string limit exceeded" }
        }
        error("Unterminated JSON string")
    }

    private fun readUnicodeEscape(): Char {
        require(position + 4 <= text.length) { "Incomplete Unicode escape" }
        val value = text.substring(position, position + 4).toIntOrNull(16)
            ?: error("Invalid Unicode escape")
        position += 4
        return value.toChar()
    }

    private fun readNumber(): JsonValue.NumberValue {
        val start = position
        while (position < text.length && text[position] in "-+0123456789.eE") position++
        require(position > start) { "Expected JSON value" }
        return JsonValue.NumberValue(text.substring(start, position))
    }

    private fun <T : JsonValue> literal(expected: String, value: T): T {
        require(text.startsWith(expected, position)) { "Invalid JSON literal" }
        position += expected.length
        return value
    }

    private fun whitespace() {
        while (position < text.length && text[position] in " \n\r\t") position++
    }

    private fun peek(): Char? = text.getOrNull(position)

    private fun consume(expected: Char): Boolean =
        if (peek() == expected) {
            position++
            true
        } else {
            false
        }
}

internal fun jsonObject(vararg fields: Pair<String, JsonValue>): JsonValue.ObjectValue =
    JsonValue.ObjectValue(linkedMapOf(*fields))

internal fun jsonArray(values: Iterable<JsonValue>): JsonValue.ArrayValue =
    JsonValue.ArrayValue(values.toList())

internal fun String.json(): JsonValue.StringValue = JsonValue.StringValue(this)

internal fun Int.json(): JsonValue.NumberValue = JsonValue.NumberValue(toString())

internal fun Long.json(): JsonValue.NumberValue = JsonValue.NumberValue(toString())

internal fun String?.nullableJson(): JsonValue =
    if (this == null) JsonValue.NullValue else json()
