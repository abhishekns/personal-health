package com.abhishekns.personalhealth.core.backup

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.io.Reader
import java.io.Writer
import java.math.BigDecimal
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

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
    fun encode(value: JsonValue): ByteArray = ByteArrayOutputStream().also {
        write(value, it)
    }.toByteArray()

    fun write(value: JsonValue, output: OutputStream) {
        OutputStreamWriter(output, StandardCharsets.UTF_8).also { writer ->
            writer.appendValue(value)
            writer.flush()
        }
    }

    private fun Writer.appendValue(value: JsonValue) {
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
            is JsonValue.BooleanValue -> append(value.value.toString())
            JsonValue.NullValue -> append("null")
        }
    }

    private fun Writer.appendString(value: String) {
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
    private val reader: Reader,
    private val limits: JsonLimits,
) {
    constructor(bytes: ByteArray, limits: JsonLimits) : this(
        ByteArrayInputStream(bytes),
        limits,
    )

    constructor(input: InputStream, limits: JsonLimits) : this(
        InputStreamReader(
            input,
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT),
        ),
        limits,
    )

    private var current = reader.read()

    fun parse(): JsonValue {
        val value = readValue(1)
        whitespace()
        require(current < 0) { "Trailing JSON content" }
        return value
    }

    private fun readValue(depth: Int): JsonValue {
        require(depth <= limits.maximumDepth) { "JSON depth limit exceeded" }
        whitespace()
        require(current >= 0) { "Unexpected end of JSON" }
        return when (current.toChar()) {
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
        advance()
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
        advance()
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
        while (current >= 0) {
            val character = current.toChar()
            advance()
            if (character == '"') {
                require(result.length <= limits.maximumStringLength) {
                    "JSON string limit exceeded"
                }
                return result.toString()
            }
            if (character == '\\') {
                require(current >= 0) { "Incomplete JSON escape" }
                val escaped = current.toChar()
                advance()
                when (escaped) {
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
        var value = 0
        repeat(4) {
            require(current >= 0) { "Incomplete Unicode escape" }
            value = value * 16 + current.toChar().digitToIntOrNull(16)
                .let { requireNotNull(it) { "Invalid Unicode escape" } }
            advance()
        }
        return value.toChar()
    }

    private fun readNumber(): JsonValue.NumberValue {
        val result = StringBuilder()
        while (current >= 0 && current.toChar() in "-+0123456789.eE") {
            result.append(current.toChar())
            require(result.length <= 256) { "JSON number is too large" }
            advance()
        }
        require(result.isNotEmpty()) { "Expected JSON value" }
        return JsonValue.NumberValue(result.toString())
    }

    private fun <T : JsonValue> literal(expected: String, value: T): T {
        expected.forEach {
            require(current == it.code) { "Invalid JSON literal" }
            advance()
        }
        return value
    }

    private fun whitespace() {
        while (current >= 0 && current.toChar() in " \n\r\t") advance()
    }

    private fun peek(): Char? = current.takeIf { it >= 0 }?.toChar()

    private fun consume(expected: Char): Boolean =
        if (peek() == expected) {
            advance()
            true
        } else {
            false
        }

    private fun advance() {
        current = reader.read()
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
