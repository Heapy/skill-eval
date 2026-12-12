package heapy.skilleval

import kotlinx.serialization.json.*
import okio.Path
import okio.Path.Companion.toPath
import kotlin.math.round

// Standard text prices in USD per million tokens, including 30-minute cache writes.
// https://developers.openai.com/api/docs/pricing/
internal data class Rates(val input: Double, val cached: Double, val write: Double, val output: Double) {
    fun json() = buildJsonObject {
        put("input", input)
        put("cached", cached)
        put("write", write)
        put("output", output)
    }
}

internal fun rates(path: String?): Map<String, Rates> {
    val prices = mutableMapOf(
        "gpt-6-luna" to Rates(0.10, 0.01, 0.125, 0.50),
        "gpt-5.6-luna" to Rates(0.20, 0.02, 0.25, 1.20),
    )
    if (path != null) {
        for ((model, value) in Json.parseToJsonElement(read(path.toPath())).jsonObject) {
            fun rate(key: String) = value.jsonObject.getValue(key).jsonPrimitive.double.also {
                require(it.isFinite() && it >= 0) { "Invalid price for $model.$key" }
            }
            prices[model] = Rates(rate("input"), rate("cached"), rate("write"), rate("output"))
        }
    }
    return prices
}

internal class Usage {
    private var input = 0L
    private var cached = 0L
    private var writes = 0L
    private var output = 0L
    private var reasoning = 0L
    private var usd = 0.0
    private var missing = 0
    private var unpriced = 0
    private var turns = 0

    fun add(other: Usage) {
        input += other.input
        cached += other.cached
        writes += other.writes
        output += other.output
        reasoning += other.reasoning
        usd += other.usd
        missing += other.missing
        unpriced += other.unpriced
        turns += other.turns
    }

    private fun record(event: JsonObject, rates: Rates?) {
        val fields = event.getValue("usage").jsonObject
        fun count(key: String, default: Long? = null): Long {
            val value = fields[key]?.jsonPrimitive?.long ?: requireNotNull(default)
            require(value >= 0)
            return value
        }
        val prompt = count("input_tokens")
        val hits = count("cached_input_tokens", 0)
        val written = count("cache_write_input_tokens", 0)
        val generated = count("output_tokens")
        val thought = count("reasoning_output_tokens", 0)
        require(hits + written <= prompt && thought <= generated)
        input += prompt
        cached += hits
        writes += written
        output += generated
        reasoning += thought
        turns++
        if (rates == null) unpriced++ else {
            usd += ((prompt - hits - written) * rates.input + hits * rates.cached +
                written * rates.write + generated * rates.output) / 1_000_000
        }
    }

    fun collect(path: Path, rates: Rates?) {
        val before = turns
        if (fs.exists(path)) {
            fs.read(path) {
                while (true) {
                    val line = readUtf8Line() ?: break
                    if (line.isBlank()) continue
                    try {
                        val event = Json.parseToJsonElement(line).jsonObject
                        when (event["type"]?.jsonPrimitive?.content) {
                            "turn.completed" -> record(event, rates)
                            "turn.failed" -> missing++
                        }
                    } catch (_: IllegalArgumentException) {
                        missing++
                    } catch (_: NoSuchElementException) {
                        missing++
                    }
                }
            }
        }
        if (turns == before && missing == 0) missing++
    }

    fun json() = buildJsonObject {
        put("turns", turns)
        put("inputTokens", input)
        put("cachedInputTokens", cached)
        put("cacheWriteInputTokens", writes)
        put("outputTokens", output)
        put("reasoningOutputTokens", reasoning)
        put("totalTokens", input + output)
        put("complete", missing == 0)
        put("unpricedTurns", unpriced)
        val estimate = round(usd * 1e12) / 1e12
        put("estimatedUsd", if (missing == 0 && unpriced == 0) JsonPrimitive(estimate) else JsonNull)
        put("knownUsd", estimate)
    }
}
