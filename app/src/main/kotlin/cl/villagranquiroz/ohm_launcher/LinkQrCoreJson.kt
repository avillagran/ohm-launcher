package cl.villagranquiroz.ohm_launcher

internal object LinkQrUnicode {
    fun isWellFormed(value: CharSequence): Boolean {
        var index = 0
        while (index < value.length) {
            val char = value[index]
            if (Character.isHighSurrogate(char)) {
                if (index + 1 >= value.length || !Character.isLowSurrogate(value[index + 1])) return false
                index += 2
            } else {
                if (Character.isLowSurrogate(char)) return false
                index++
            }
        }
        return true
    }

    fun isWellFormed(value: CharArray): Boolean {
        var index = 0
        while (index < value.size) {
            val char = value[index]
            if (Character.isHighSurrogate(char)) {
                if (index + 1 >= value.size || !Character.isLowSurrogate(value[index + 1])) return false
                index += 2
            } else {
                if (Character.isLowSurrogate(char)) return false
                index++
            }
        }
        return true
    }

    fun codePointCount(value: String): Int {
        require(isWellFormed(value)) { "Invalid Unicode text" }
        return Character.codePointCount(value, 0, value.length)
    }
}

/** Minimal strict JSON reader for small security-sensitive protocol documents. */
internal object LinkQrStrictJson {
    internal data class NumberToken(val raw: String)

    fun parseObject(text: String): Map<String, Any?> {
        val parser = Parser(text)
        val value = parser.value(0)
        parser.whitespace()
        require(parser.atEnd()) { "Invalid QR JSON" }
        @Suppress("UNCHECKED_CAST")
        return value as? Map<String, Any?> ?: throw IllegalArgumentException("Invalid QR JSON")
    }

    private class Parser(private val input: String) {
        private var offset = 0

        fun atEnd(): Boolean = offset == input.length

        fun whitespace() {
            while (offset < input.length && (input[offset] == ' ' || input[offset] == '\t' ||
                    input[offset] == '\r' || input[offset] == '\n')) offset++
        }

        fun value(depth: Int): Any? {
            require(depth <= 16) { "Invalid QR JSON" }
            whitespace()
            require(offset < input.length) { "Invalid QR JSON" }
            return when (input[offset]) {
                '{' -> objectValue(depth + 1)
                '[' -> arrayValue(depth + 1)
                '"' -> stringValue()
                't' -> literal("true", true)
                'f' -> literal("false", false)
                'n' -> literal("null", null)
                '-', in '0'..'9' -> numberValue()
                else -> throw IllegalArgumentException("Invalid QR JSON")
            }
        }

        private fun objectValue(depth: Int): Map<String, Any?> {
            offset++
            whitespace()
            val fields = LinkedHashMap<String, Any?>()
            if (take('}')) return fields
            while (true) {
                whitespace()
                require(offset < input.length && input[offset] == '"') { "Invalid QR JSON" }
                val key = stringValue()
                require(!fields.containsKey(key)) { "Invalid QR JSON" }
                whitespace()
                require(take(':')) { "Invalid QR JSON" }
                fields[key] = value(depth)
                whitespace()
                if (take('}')) return fields
                require(take(',')) { "Invalid QR JSON" }
            }
        }

        private fun arrayValue(depth: Int): List<Any?> {
            offset++
            whitespace()
            val values = ArrayList<Any?>()
            if (take(']')) return values
            while (true) {
                values.add(value(depth))
                whitespace()
                if (take(']')) return values
                require(take(',')) { "Invalid QR JSON" }
            }
        }

        private fun stringValue(): String {
            require(take('"')) { "Invalid QR JSON" }
            val out = StringBuilder()
            while (offset < input.length) {
                val char = input[offset++]
                when {
                    char == '"' -> {
                        val result = out.toString()
                        require(validSurrogates(result)) { "Invalid QR JSON" }
                        return result
                    }
                    char == '\\' -> {
                        require(offset < input.length) { "Invalid QR JSON" }
                        when (val escape = input[offset++]) {
                            '"', '\\', '/' -> out.append(escape)
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000c')
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'u' -> out.append(readHexChar())
                            else -> throw IllegalArgumentException("Invalid QR JSON")
                        }
                    }
                    char < ' ' -> throw IllegalArgumentException("Invalid QR JSON")
                    else -> out.append(char)
                }
            }
            throw IllegalArgumentException("Invalid QR JSON")
        }

        private fun readHexChar(): Char {
            require(offset + 4 <= input.length) { "Invalid QR JSON" }
            var value = 0
            repeat(4) {
                val digit = input[offset++].digitToIntOrNull(16)
                    ?: throw IllegalArgumentException("Invalid QR JSON")
                value = (value shl 4) or digit
            }
            return value.toChar()
        }

        private fun numberValue(): NumberToken {
            val start = offset
            take('-')
            require(offset < input.length) { "Invalid QR JSON" }
            if (take('0')) {
                require(offset >= input.length || input[offset] !in '0'..'9') { "Invalid QR JSON" }
            } else {
                require(offset < input.length && input[offset] in '1'..'9') { "Invalid QR JSON" }
                while (offset < input.length && input[offset] in '0'..'9') offset++
            }
            if (take('.')) {
                require(offset < input.length && input[offset] in '0'..'9') { "Invalid QR JSON" }
                while (offset < input.length && input[offset] in '0'..'9') offset++
            }
            if (offset < input.length && (input[offset] == 'e' || input[offset] == 'E')) {
                offset++
                if (offset < input.length && (input[offset] == '+' || input[offset] == '-')) offset++
                require(offset < input.length && input[offset] in '0'..'9') { "Invalid QR JSON" }
                while (offset < input.length && input[offset] in '0'..'9') offset++
            }
            return NumberToken(input.substring(start, offset))
        }

        private fun <T> literal(token: String, result: T): T {
            require(input.regionMatches(offset, token, 0, token.length)) { "Invalid QR JSON" }
            offset += token.length
            return result
        }

        private fun take(char: Char): Boolean {
            if (offset < input.length && input[offset] == char) {
                offset++
                return true
            }
            return false
        }

        private fun validSurrogates(value: String): Boolean {
            var index = 0
            while (index < value.length) {
                val char = value[index]
                if (Character.isHighSurrogate(char)) {
                    if (index + 1 >= value.length || !Character.isLowSurrogate(value[index + 1])) return false
                    index += 2
                } else {
                    if (Character.isLowSurrogate(char)) return false
                    index++
                }
            }
            return true
        }
    }
}
