package heapy.skilleval

import okio.Path

internal sealed class Verification(val name: String) {
    class Answer(val expected: String) : Verification("answer")
    class Files(val root: Path, val paths: List<Path>) : Verification("files")
    class Script(val script: Path) : Verification("script")
    class Agent(val rubric: String) : Verification("agent")
}

internal data class Case(val dir: Path, val prompt: String, val checks: List<Verification>) {
    val writable: Boolean get() = checks.any { it !is Verification.Answer }
}

private fun requiredText(file: Path): String = read(file).also {
    require(it.isNotBlank()) { "Empty file: $file" }
}

private fun checks(dir: Path): List<Verification> = buildList {
    val answer = dir / "answer.txt"
    if (fs.exists(answer)) add(Verification.Answer(read(answer)))
    val expected = dir / "expected"
    if (fs.exists(expected)) {
        val paths = entries(expected).filter { fs.metadata(it).isRegularFile }.map { it.relativeTo(expected) }
        require(paths.isNotEmpty()) { "No expected files in $expected" }
        add(Verification.Files(expected, paths))
    }
    val script = dir / "verify.sh"
    if (fs.exists(script)) {
        requiredText(script)
        add(Verification.Script(script))
    }
    val judge = dir / "judge.txt"
    if (fs.exists(judge)) add(Verification.Agent(requiredText(judge)))
    require(isNotEmpty()) { "Supply answer.txt, expected/, verify.sh or judge.txt in $dir" }
}

internal fun loadCases(suite: Path): List<Case> {
    val cases = fs.list(suite).filter { fs.metadata(it).isDirectory }.map { dir ->
        entries(dir)
        val fixture = dir / "fixture"
        if (fs.exists(fixture)) {
            require(fs.metadata(fixture).isDirectory && !fs.exists(fixture / ".agents")) {
                "fixture must be a directory without a reserved .agents path: $dir"
            }
        }
        Case(dir, requiredText(dir / "prompt.txt"), checks(dir))
    }
    require(cases.isNotEmpty()) { "No case directories in $suite" }
    return cases
}
