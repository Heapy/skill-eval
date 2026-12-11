@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package heapy.skilleval

import kotlinx.cinterop.*
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import okio.Buffer
import okio.HashingSource
import okio.blackholeSink
import okio.buffer
import okio.use
import platform.posix.mkdtemp
import platform.posix.system

internal val fs = FileSystem.SYSTEM
internal fun read(path: Path) = fs.read(path) { readUtf8() }
internal fun write(path: Path, text: String) = fs.write(path) { writeUtf8(text) }

// system(3) interprets its input as shell code. Quote every data argument as one word.
internal fun quote(value: String): String {
    require('\u0000' !in value) { "NUL in process argument" }
    return "'" + value.replace("'", "'\\''") + "'"
}

internal fun newWorkspace(): Path = memScoped {
    val template = "/tmp/skill-eval.XXXXXX".cstr.getPointer(this)
    fs.canonicalize(checkNotNull(mkdtemp(template)) { "Cannot create workspace" }.toKString().toPath())
}

internal fun entries(root: Path): List<Path> {
    require(fs.metadata(root).isDirectory) { "Expected directory: $root" }
    return fs.listRecursively(root).onEach {
        val meta = fs.metadata(it)
        require(meta.isDirectory || meta.isRegularFile) { "Unsupported file: $it" }
        require(meta.symlinkTarget == null) { "Symlink in input: $it" }
    }.toList()
}

internal fun copyTree(source: Path, destination: Path) {
    // Preserve executable bits on skill scripts and fixture wrappers.
    check(system("cp -Rp " + quote(source.toString()) + " " + quote(destination.toString())) == 0) {
        "Could not copy $source to $destination"
    }
}

internal fun contentHash(root: Path): String {
    val index = Buffer()
    for (file in entries(root).filter { fs.metadata(it).isRegularFile }.sorted()) {
        val name = file.relativeTo(root).toString().encodeToByteArray()
        index.writeInt(name.size).write(name)
        val source = HashingSource.sha256(fs.source(file))
        source.buffer().use { it.readAll(blackholeSink()) }
        index.write(source.hash)
    }
    return index.sha256().hex()
}

internal fun isInside(path: Path, parent: Path) = path == parent || path.parents().any { it == parent }
private fun Path.parents() = generateSequence(parent) { it.parent }

internal fun regularWithin(root: Path, relative: Path): Boolean {
    var path = root
    for (segment in relative.segments) {
        path /= segment
        val meta = fs.metadataOrNull(path) ?: return false
        if (meta.symlinkTarget != null) return false
    }
    return fs.metadata(path).isRegularFile
}
