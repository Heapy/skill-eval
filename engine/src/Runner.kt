@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package heapy.skilleval

import kotlinx.serialization.json.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import okio.Path
import okio.buffer
import okio.use
import okio.Path.Companion.toPath
import platform.posix.system

private const val usage = "skill-eval --skill DIR --suite DIR --model MODEL --out NEW_DIR [--mode explicit|discovery|baseline] [--judge-model MODEL] [--prices JSON_FILE] [--jobs N]"
private val flags = setOf("--skill", "--suite", "--model", "--out")
private val optional = setOf("--mode", "--judge-model", "--prices", "--jobs")

private fun runCase(case: Case, skill: Path, model: String, mode: String, artifacts: Path, judgeModel: String): JsonObject {
    val temp = newWorkspace()
    try {
        val work = temp / "workspace"
        val fixture = case.dir / "fixture"
        if (fs.exists(fixture)) copyTree(fixture, work) else fs.createDirectory(work)
        if (mode != "baseline") {
            val skills = work / ".agents" / "skills"
            fs.createDirectories(skills)
            copyTree(skill, skills / skill.name)
        }
        val instruction = if (mode == "explicit") "Use the skill in .agents/skills/${skill.name}/SKILL.md.\n\n" else ""
        val answer = codex(work, artifacts, model, instruction + case.prompt, case.writable)
        return verify(case, work, answer, artifacts, judgeModel)
    } finally {
        fs.deleteRecursively(temp)
    }
}

fun runEval(args: Array<String>): Int {
    if (args.contentEquals(arrayOf("--help")) || args.contentEquals(arrayOf("-h"))) {
        println(usage)
        return 0
    }
    try {
        require(args.size % 2 == 0) { usage }
        val options = args.toList().chunked(2).associate { it.first() to it.last() }
        require(options.size * 2 == args.size && options.keys - optional == flags &&
            options.values.all { it.isNotBlank() }) { usage }
        val mode = options["--mode"] ?: "explicit"
        require(mode in setOf("explicit", "discovery", "baseline")) { usage }
        val model = options.getValue("--model")
        val judgeModel = options["--judge-model"] ?: model
        val prices = rates(options["--prices"])
        val jobs = options["--jobs"]?.toInt() ?: 1
        require(jobs > 0) { "--jobs must be positive" }
        val skill = fs.canonicalize(options.getValue("--skill").toPath())
        require(fs.metadataOrNull(skill / "SKILL.md")?.isRegularFile == true) { "Missing SKILL.md in $skill" }
        val suite = fs.canonicalize(options.getValue("--suite").toPath())
        val cases = loadCases(suite)
        val manifest = buildJsonObject {
            put("model", model)
            put("judgeModel", judgeModel)
            put("jobs", jobs)
            putJsonObject("usdPerMillionTokens") {
                for (id in setOf(model, judgeModel)) put(id, prices[id]?.json() ?: JsonNull)
            }
            put("mode", mode)
            put("skillContentSha256", contentHash(skill))
            put("suiteContentSha256", contentHash(suite))
        }
        val requested = options.getValue("--out").toPath(normalize = true)
        val parent = requested.parent ?: ".".toPath()
        val out = fs.canonicalize(parent) / requested.name
        require(!isInside(out, skill) && !isInside(out, suite)) { "Output must be outside skill and suite" }
        fs.createDirectory(out, mustCreate = true)
        write(out / "run.json", manifest.toString() + "\n")
        val version = quote((out / "codex-version.txt").toString())
        check(system("codex --version > $version") == 0) { "Cannot read Codex version. Check codex on PATH." }
        val logs = out / "cases"
        fs.createDirectory(logs)
        val summary = out / "results.jsonl"
        val counts = mutableMapOf<String, Int>()
        val runUsage = Usage()
        val solverUsage = Usage()
        val judgeUsage = Usage()
        runBlocking {
            val finished = Channel<Pair<Case, JsonObject>>()
            val workers = Dispatchers.IO.limitedParallelism(jobs)
            for (case in cases) launch(workers) {
                val artifacts = logs / case.dir.name
                fs.createDirectory(artifacts)
                val result = try {
                    runCase(case, skill, model, mode, artifacts, judgeModel)
                } catch (e: Exception) {
                    Verdict("error", listOf(e.message ?: "Case setup or grading failed")).json()
                }
                finished.send(case to result)
            }
            repeat(cases.size) {
                val (case, result) = finished.receive()
                val artifacts = logs / case.dir.name
                val solver = Usage().apply { collect(artifacts / "events.jsonl", prices[model]) }
                val judge = Usage()
                if (fs.exists(artifacts / "judge")) judge.collect(artifacts / "judge/events.jsonl", prices[judgeModel])
                val cost = Usage()
                cost.add(solver)
                cost.add(judge)
                solverUsage.add(solver)
                judgeUsage.add(judge)
                runUsage.add(cost)
                val row = buildJsonObject {
                    put("case", case.dir.name)
                    put("skill", skill.name)
                    put("model", model)
                    put("judgeModel", judgeModel)
                    put("mode", mode)
                    put("solverUsage", solver.json())
                    put("judgeUsage", judge.json())
                    put("usage", cost.json())
                    result.forEach { (key, value) -> put(key, value) }
                }
                fs.appendingSink(summary).buffer().use { it.writeUtf8("$row\n") }
                val status = row.getValue("status").jsonPrimitive.content
                counts[status] = counts.getOrElse(status) { 0 } + 1
                val totals = buildJsonObject {
                    put("completedCases", counts.values.sum())
                    put("plannedCases", cases.size)
                    put("passed", counts["pass"] ?: 0)
                    put("failed", counts["fail"] ?: 0)
                    put("errors", counts["error"] ?: 0)
                    put("solverUsage", solverUsage.json())
                    put("judgeUsage", judgeUsage.json())
                    put("usage", runUsage.json())
                }
                write(out / "cost.tmp", totals.toString() + "\n")
                fs.atomicMove(out / "cost.tmp", out / "cost.json")
                println("${case.dir.name}: $status")
            }
        }
        println("${counts["pass"] ?: 0}/${cases.size} passed. Results: $summary")
        val usage = runUsage.json()
        val estimate = usage.getValue("estimatedUsd").jsonPrimitive.contentOrNull ?: "unavailable"
        println("Reported tokens: ${usage.getValue("totalTokens")}. Estimated USD: $estimate. See ${out / "cost.json"}")
        return when { "error" in counts -> 2; "fail" in counts -> 1; else -> 0 }
    } catch (e: Exception) {
        println("skill-eval: ${e.message}")
        return 2
    }
}
