@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package heapy.skilleval

import kotlinx.serialization.json.*
import okio.Path
import okio.buffer
import okio.use
import okio.Path.Companion.toPath
import platform.posix.system

private const val usage = "skill-eval --skill DIR --suite DIR --model MODEL --out NEW_DIR [--mode explicit|discovery|baseline]"
private val flags = setOf("--skill", "--suite", "--model", "--out")

private fun runCase(case: Case, skill: Path, model: String, mode: String, artifacts: Path): JsonObject {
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
        val answer = artifacts / "answer.txt"
        val prompt = artifacts / "prompt.txt"
        val instruction = if (mode == "explicit") "Use the skill in .agents/skills/${skill.name}/SKILL.md.\n\n" else ""
        write(prompt, instruction + case.prompt)
        val args = listOf("codex", "-a", "never", "exec", "--ephemeral", "--skip-git-repo-check",
            "--sandbox", if (case.files.isEmpty()) "read-only" else "workspace-write",
            "--model", model, "--json", "--output-last-message", answer.toString(), "-")
        val cmd = "cd " + quote(work.toString()) + " && exec " + args.joinToString(" ", transform = ::quote) +
            " < " + quote(prompt.toString()) + " > " + quote((artifacts / "events.jsonl").toString()) +
            " 2> " + quote((artifacts / "stderr.log").toString())
        val result = system(cmd)
        if (result != 0) return outcome("error", listOf("Codex process failed (wait status $result), see stderr.log and events.jsonl"))
        if (!fs.exists(answer)) return outcome("error", listOf("Codex did not emit a final answer"))
        val failures = differences(case, work, answer, artifacts)
        return outcome(if (failures.isEmpty()) "pass" else "fail", failures)
    } finally {
        fs.deleteRecursively(temp)
    }
}

private fun outcome(status: String, reasons: List<String>) = buildJsonObject {
    put("status", status)
    putJsonArray("reasons") { reasons.forEach { add(it) } }
}

fun runEval(args: Array<String>): Int {
    if (args.contentEquals(arrayOf("--help")) || args.contentEquals(arrayOf("-h"))) {
        println(usage)
        return 0
    }
    try {
        require(args.size in listOf(8, 10)) { usage }
        val options = args.toList().chunked(2).associate { it.first() to it.last() }
        require(options.size * 2 == args.size && options.keys - "--mode" == flags && options.values.all { it.isNotBlank() }) { usage }
        val mode = options["--mode"] ?: "explicit"
        require(mode in setOf("explicit", "discovery", "baseline")) { usage }
        val model = options.getValue("--model")
        val skill = fs.canonicalize(options.getValue("--skill").toPath())
        require(fs.metadataOrNull(skill / "SKILL.md")?.isRegularFile == true) { "Missing SKILL.md in $skill" }
        val suite = fs.canonicalize(options.getValue("--suite").toPath())
        val cases = loadCases(suite)
        val manifest = buildJsonObject {
            put("model", model)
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
        for (case in cases) {
            val artifacts = logs / case.dir.name
            fs.createDirectory(artifacts)
            val result = try { runCase(case, skill, model, mode, artifacts) }
                catch (e: Exception) { outcome("error", listOf(e.message ?: "Case setup or grading failed")) }
            val row = buildJsonObject {
                put("case", case.dir.name)
                put("skill", skill.name)
                put("model", model)
                put("mode", mode)
                result.forEach { (key, value) -> put(key, value) }
            }
            fs.appendingSink(summary).buffer().use { it.writeUtf8("$row\n") }
            val status = row.getValue("status").jsonPrimitive.content
            counts[status] = counts.getOrElse(status) { 0 } + 1
            println("${case.dir.name}: $status")
        }
        println("${counts["pass"] ?: 0}/${cases.size} passed. Results: $summary")
        return when { "error" in counts -> 2; "fail" in counts -> 1; else -> 0 }
    } catch (e: Exception) {
        println("skill-eval: ${e.message}")
        return 2
    }
}
