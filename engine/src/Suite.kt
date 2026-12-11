package heapy.skilleval

import okio.Path

internal data class Case(val dir: Path, val prompt: String, val answer: String?, val files: List<Path>)

internal fun loadCases(suite: Path): List<Case> {
    val cases = fs.list(suite).filter { fs.metadata(it).isDirectory }.map { dir ->
        entries(dir)
        val prompt = read(dir / "prompt.txt").also { require(it.isNotBlank()) { "Empty prompt: $dir" } }
        val answer = (dir / "answer.txt").takeIf(fs::exists)?.let(::read)
        val expected = dir / "expected"
        val files = if (fs.exists(expected)) entries(expected).filter { fs.metadata(it).isRegularFile }
            .map { it.relativeTo(expected) } else emptyList()
        require(answer != null || files.isNotEmpty()) { "Missing answer.txt or expected files: $dir" }
        val fixture = dir / "fixture"
        if (fs.exists(fixture)) {
            require(fs.metadata(fixture).isDirectory && !fs.exists(fixture / ".agents")) {
                "fixture must be a directory without a reserved .agents path: $dir"
            }
        }
        Case(dir, prompt, answer, files)
    }
    require(cases.isNotEmpty()) { "No case directories in $suite" }
    return cases
}

internal fun differences(case: Case, work: Path, answer: Path, artifacts: Path): List<String> = buildList {
    if (case.answer != null && case.answer.trimEnd('\r', '\n') != read(answer).trimEnd('\r', '\n'))
        add("final answer differs")
    for (path in case.files) {
        if (!regularWithin(work, path)) {
            add("missing or non-regular file: $path")
            continue
        }
        val actual = artifacts / "actual" / path
        fs.createDirectories(actual.parent!!)
        fs.copy(work / path, actual)
        val matches = fs.read(actual) { readByteString() } ==
            fs.read(case.dir / "expected" / path) { readByteString() }
        if (!matches) add("file differs: $path")
    }
}
