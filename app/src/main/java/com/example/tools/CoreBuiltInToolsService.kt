package com.example.tools

import net.ladenthin.llama.callback.ToolHandler
import net.ladenthin.llama.value.ToolDefinition
import org.json.JSONObject
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.time.DayOfWeek
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Always-on built-in core tools:
 * 1) High-precision math calculator (BigDecimal DECIMAL128 for exact decimal arithmetic + scientific functions)
 * 2) Exact system date/time & timezone lookup
 */
class CoreBuiltInToolsService {
    fun buildToolDefinitions(): List<ToolDefinition> = listOf(
        ToolDefinition(
            TOOL_CALC,
            "高精度数学计算器（默认十进制精确计算，避免浮点误差）。支持 + - * / % ^ ()、sqrt、abs、round、floor、ceil、sin、cos、tan、ln、log10、exp、pow(a,b)、min、max、avg、sum、fact、pi、e。",
            """{"type":"object","properties":{"expression":{"type":"string","description":"要计算的数学表达式，例如 (123456.789 * 987.654) + sqrt(144)"},"scale":{"type":"integer","description":"可选小数位数（0到28），不填则保留精确结果"}},"required":["expression"]}"""
        ),
        ToolDefinition(
            TOOL_TIME,
            "获取设备当前准确的系统日期、时间、星期、时区与 Unix 时间戳。回答“现在几点/今天几号/星期几”时必须调用。",
            """{"type":"object","properties":{"timezone":{"type":"string","description":"可选 IANA 时区，例如 Asia/Shanghai 或 UTC，不填使用设备本地时区"}},"required":[]}"""
        )
    )

    fun buildHandlers(onActivity: (ToolActivityEvent) -> Unit): Map<String, ToolHandler> = mapOf(
        TOOL_CALC to ToolHandler { argsJson ->
            val obj = runCatching { JSONObject(argsJson) }.getOrElse { JSONObject() }
            val expr = obj.optString("expression").trim()
            val scale = if (obj.has("scale") && !obj.isNull("scale")) obj.optInt("scale").coerceIn(0, 28) else null
            if (expr.isBlank()) return@ToolHandler JSONObject().put("error", "缺少 expression 参数").toString()
            onActivity(ToolActivityEvent(TOOL_CALC, "高精度计算：$expr"))
            runCatching {
                val res = evaluateHighPrecision(expr, scale)
                JSONObject()
                    .put("expression", expr)
                    .put("result", res)
                    .toString()
            }.getOrElse { err ->
                JSONObject().put("error", "计算失败：${err.message ?: "表达式无效"}").toString()
            }
        },
        TOOL_TIME to ToolHandler { argsJson ->
            val obj = runCatching { JSONObject(argsJson) }.getOrElse { JSONObject() }
            val tzRaw = obj.optString("timezone").trim()
            onActivity(ToolActivityEvent(TOOL_TIME, "读取系统时间${if (tzRaw.isNotBlank()) " ($tzRaw)" else ""}"))
            getSystemTimeJson(tzRaw).toString()
        }
    )

    companion object {
        const val TOOL_CALC = "calc_math"
        const val TOOL_TIME = "get_system_time"

        private val MC = MathContext(34, RoundingMode.HALF_UP)

        fun getSystemTimeJson(timezoneRaw: String = ""): JSONObject {
            val zone = if (timezoneRaw.isNotBlank()) {
                runCatching { ZoneId.of(timezoneRaw) }.getOrElse { ZoneId.systemDefault() }
            } else {
                ZoneId.systemDefault()
            }
            val now = ZonedDateTime.now(zone)
            val weekCn = when (now.dayOfWeek) {
                DayOfWeek.MONDAY -> "星期一"
                DayOfWeek.TUESDAY -> "星期二"
                DayOfWeek.WEDNESDAY -> "星期三"
                DayOfWeek.THURSDAY -> "星期四"
                DayOfWeek.FRIDAY -> "星期五"
                DayOfWeek.SATURDAY -> "星期六"
                DayOfWeek.SUNDAY -> "星期日"
            }
            return JSONObject()
                .put("date", now.format(DateTimeFormatter.ofPattern("yyyy-MM-dd")))
                .put("time", now.format(DateTimeFormatter.ofPattern("HH:mm:ss")))
                .put("datetime", now.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")))
                .put("iso8601", now.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME))
                .put("weekday_cn", weekCn)
                .put("weekday_en", now.dayOfWeek.name.lowercase().replaceFirstChar { it.uppercase() })
                .put("timezone", zone.id)
                .put("utc_offset", now.offset.id)
                .put("epoch_seconds", now.toEpochSecond())
                .put("epoch_millis", now.toInstant().toEpochMilli())
        }

        fun evaluateHighPrecision(rawExpr: String, scale: Int? = null): String {
            val cleaned = rawExpr
                .replace("×", "*")
                .replace("÷", "/")
                .replace("−", "-")
                .replace("，", ",")
                .replace("（", "(")
                .replace("）", ")")
                .replace("**", "^")
                .trim()
            if (cleaned.isEmpty()) error("表达式为空")
            if (cleaned.length > 512) error("表达式过长")

            val value = ExpressionParser(cleaned).parse()
            val finalVal = if (scale != null) {
                value.setScale(scale, RoundingMode.HALF_UP)
            } else {
                value.stripTrailingZeros()
            }
            return finalVal.toPlainString()
        }

        private class ExpressionParser(private val s: String) {
            private var pos = 0

            fun parse(): BigDecimal {
                val v = parseAddSub()
                skipWs()
                if (pos < s.length) error("无法识别的字符：'${s[pos]}' (位置 $pos)")
                return v
            }

            private fun skipWs() {
                while (pos < s.length && s[pos].isWhitespace()) pos++
            }

            private fun match(ch: Char): Boolean {
                skipWs()
                if (pos < s.length && s[pos] == ch) {
                    pos++
                    return true
                }
                return false
            }

            private fun parseAddSub(): BigDecimal {
                var left = parseMulDiv()
                while (true) {
                    when {
                        match('+') -> left = left.add(parseMulDiv(), MC)
                        match('-') -> left = left.subtract(parseMulDiv(), MC)
                        else -> return left
                    }
                }
            }

            private fun parseMulDiv(): BigDecimal {
                var left = parseUnary()
                while (true) {
                    when {
                        match('*') -> left = left.multiply(parseUnary(), MC)
                        match('/') -> {
                            val right = parseUnary()
                            if (right.compareTo(BigDecimal.ZERO) == 0) error("除数不能为 0")
                            left = left.divide(right, MC)
                        }
                        match('%') -> {
                            val right = parseUnary()
                            if (right.compareTo(BigDecimal.ZERO) == 0) error("取模除数不能为 0")
                            left = left.remainder(right, MC)
                        }
                        else -> return left
                    }
                }
            }

            private fun parseUnary(): BigDecimal {
                skipWs()
                return when {
                    match('+') -> parseUnary()
                    match('-') -> parseUnary().negate()
                    else -> parsePower()
                }
            }

            private fun parsePower(): BigDecimal {
                val base = parsePrimary()
                skipWs()
                if (match('^')) {
                    val exponent = parseUnary()
                    return powBig(base, exponent)
                }
                return base
            }

            private fun parsePrimary(): BigDecimal {
                skipWs()
                if (pos >= s.length) error("表达式不完整")
                val c = s[pos]
                if (c == '(') {
                    pos++
                    val v = parseAddSub()
                    if (!match(')')) error("缺少右括号 ')'")
                    return v
                }
                if (c.isDigit() || c == '.') {
                    return parseNumber()
                }
                if (c.isLetter() || c == '_') {
                    val start = pos
                    while (pos < s.length && (s[pos].isLetterOrDigit() || s[pos] == '_')) pos++
                    val ident = s.substring(start, pos).lowercase()
                    skipWs()
                    if (pos < s.length && s[pos] == '(') {
                        pos++
                        val args = mutableListOf<BigDecimal>()
                        skipWs()
                        if (!match(')')) {
                            do {
                                args.add(parseAddSub())
                            } while (match(','))
                            if (!match(')')) error("函数 $ident 缺少右括号 ')'")
                        }
                        return callFunc(ident, args)
                    }
                    return when (ident) {
                        "pi" -> BigDecimal("3.141592653589793238462643383279502")
                        "e" -> BigDecimal("2.718281828459045235360287471352662")
                        else -> error("未知标识符：$ident")
                    }
                }
                error("意外字符：'$c'")
            }

            private fun parseNumber(): BigDecimal {
                val start = pos
                while (pos < s.length && (s[pos].isDigit() || s[pos] == '.')) pos++
                if (pos < s.length && (s[pos] == 'e' || s[pos] == 'E')) {
                    val expStart = pos
                    pos++
                    if (pos < s.length && (s[pos] == '+' || s[pos] == '-')) pos++
                    if (pos >= s.length || !s[pos].isDigit()) {
                        pos = expStart
                    } else {
                        while (pos < s.length && s[pos].isDigit()) pos++
                    }
                }
                val token = s.substring(start, pos)
                return runCatching { BigDecimal(token, MC) }.getOrElse { error("数字格式无效：$token") }
            }

            private fun callFunc(name: String, args: List<BigDecimal>): BigDecimal {
                fun need(n: Int) { if (args.size != n) error("函数 $name 需要 $n 个参数") }
                fun needAtLeast1(): List<BigDecimal> {
                    if (args.isEmpty()) error("函数 $name 至少需要 1 个参数")
                    return args
                }
                return when (name) {
                    "sqrt" -> {
                        need(1)
                        val x = args[0]
                        if (x < BigDecimal.ZERO) error("负数不能开平方")
                        sqrtBig(x)
                    }
                    "abs" -> { need(1); args[0].abs() }
                    "floor" -> { need(1); args[0].setScale(0, RoundingMode.FLOOR) }
                    "ceil" -> { need(1); args[0].setScale(0, RoundingMode.CEILING) }
                    "round" -> {
                        if (args.size == 1) args[0].setScale(0, RoundingMode.HALF_UP)
                        else if (args.size == 2) args[0].setScale(args[1].toInt().coerceIn(0, 28), RoundingMode.HALF_UP)
                        else error("round 需要 1 或 2 个参数")
                    }
                    "pow" -> { need(2); powBig(args[0], args[1]) }
                    "min" -> needAtLeast1().minOrNull()!!
                    "max" -> needAtLeast1().maxOrNull()!!
                    "sum" -> needAtLeast1().fold(BigDecimal.ZERO) { acc, v -> acc.add(v, MC) }
                    "avg", "mean" -> {
                        val list = needAtLeast1()
                        list.fold(BigDecimal.ZERO) { acc, v -> acc.add(v, MC) }
                            .divide(BigDecimal.valueOf(list.size.toLong()), MC)
                    }
                    "fact", "factorial" -> {
                        need(1)
                        val n = args[0].toInt()
                        if (n < 0 || n > 170 || args[0].compareTo(BigDecimal.valueOf(n.toLong())) != 0) {
                            error("阶乘参数需为 0 到 170 的整数")
                        }
                        var acc = BigDecimal.ONE
                        for (i in 2..n) acc = acc.multiply(BigDecimal.valueOf(i.toLong()), MC)
                        acc
                    }
                    "sin" -> { need(1); BigDecimal.valueOf(sin(args[0].toDouble())).round(MC) }
                    "cos" -> { need(1); BigDecimal.valueOf(cos(args[0].toDouble())).round(MC) }
                    "tan" -> { need(1); BigDecimal.valueOf(tan(args[0].toDouble())).round(MC) }
                    "asin" -> { need(1); BigDecimal.valueOf(asin(args[0].toDouble())).round(MC) }
                    "acos" -> { need(1); BigDecimal.valueOf(acos(args[0].toDouble())).round(MC) }
                    "atan" -> { need(1); BigDecimal.valueOf(atan(args[0].toDouble())).round(MC) }
                    "ln", "log" -> {
                        need(1)
                        val d = args[0].toDouble()
                        if (d <= 0.0) error("对数参数必须大于 0")
                        BigDecimal.valueOf(ln(d)).round(MC)
                    }
                    "log10" -> {
                        need(1)
                        val d = args[0].toDouble()
                        if (d <= 0.0) error("log10 参数必须大于 0")
                        BigDecimal.valueOf(log10(d)).round(MC)
                    }
                    "exp" -> { need(1); BigDecimal.valueOf(exp(args[0].toDouble())).round(MC) }
                    else -> error("不支持的函数：$name")
                }
            }

            private fun powBig(base: BigDecimal, exponent: BigDecimal): BigDecimal {
                val isInt = exponent.stripTrailingZeros().scale() <= 0
                if (isInt) {
                    val expLong = runCatching { exponent.intValueExact() }.getOrNull()
                    if (expLong != null && expLong in -999..999) {
                        return if (expLong >= 0) base.pow(expLong, MC)
                        else BigDecimal.ONE.divide(base.pow(-expLong, MC), MC)
                    }
                }
                val d = base.toDouble().pow(exponent.toDouble())
                if (d.isNaN() || d.isInfinite()) error("幂运算结果超出范围")
                return BigDecimal.valueOf(d).round(MC)
            }

            private fun sqrtBig(value: BigDecimal): BigDecimal {
                if (value.compareTo(BigDecimal.ZERO) == 0) return BigDecimal.ZERO
                // Newton-Raphson iteration for 34-digit precision on Android minSdk 28 (BigDecimal.sqrt is API 33+).
                var x = BigDecimal.valueOf(sqrt(value.toDouble()))
                if (x.compareTo(BigDecimal.ZERO) == 0) x = BigDecimal.ONE
                val two = BigDecimal.valueOf(2L)
                repeat(8) {
                    val next = x.add(value.divide(x, MC), MC).divide(two, MC)
                    if (next.compareTo(x) == 0) return next
                    x = next
                }
                return x
            }
        }
    }
}
