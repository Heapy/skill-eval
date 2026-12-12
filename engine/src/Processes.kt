@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package heapy.skilleval

import okio.Path
import platform.posix.popen
import platform.posix.pclose

internal fun execute(dir: Path, args: List<String>, input: Path?, output: Path, errors: Path): Int {
    val cmd = "cd " + quote(dir.toString()) + " && exec " + args.joinToString(" ", transform = ::quote) +
        " < " + quote(input?.toString() ?: "/dev/null") + " > " + quote(output.toString()) +
        " 2> " + quote(errors.toString())
    // Darwin serializes system() calls. Each child has its own output files and wait handle.
    val process = checkNotNull(popen(cmd, "r")) { "Cannot launch ${args.first()}" }
    val status = pclose(process)
    check(status >= 0) { "Cannot launch ${args.first()}" }
    check((status and 0x7f) == 0) { "${args.first()} terminated by signal ${status and 0x7f}" }
    return status shr 8
}

internal fun codex(
    work: Path,
    artifacts: Path,
    model: String,
    prompt: String,
    writable: Boolean,
    schema: String? = null,
): Path {
    fs.createDirectories(artifacts)
    val answer = artifacts / "answer.txt"
    val input = artifacts / "prompt.txt"
    write(input, prompt)
    val args = mutableListOf("codex", "-a", "never", "exec", "--ephemeral", "--skip-git-repo-check",
        "--sandbox", if (writable) "workspace-write" else "read-only",
        "--model", model, "--json", "--output-last-message", answer.toString())
    if (schema != null) {
        val file = artifacts / "schema.json"
        write(file, schema)
        args.addAll(listOf("--output-schema", file.toString()))
    }
    args.add("-")
    val code = execute(work, args, input, artifacts / "events.jsonl", artifacts / "stderr.log")
    check(code == 0) { "Codex exited $code. See $artifacts/stderr.log and events.jsonl" }
    check(fs.metadataOrNull(answer)?.isRegularFile == true) { "Missing Codex answer in $artifacts" }
    return answer
}
