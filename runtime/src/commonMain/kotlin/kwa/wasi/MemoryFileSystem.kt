package kwa.wasi

/** The device number every file of a [MemoryFileSystem] reports. */
private const val MEMORY_DEVICE = 0L

/** Inode numbers start here; 0 would read as "unknown" to some guests. */
private const val FIRST_INODE = 1L

private const val INITIAL_FILE_BYTES = 64
private const val COPY_CHUNK_BYTES = 65536
private const val FILE_GROWTH_FACTOR = 2

/**
 * The most bytes one file of a [MemoryFileSystem] may hold: a file is one Kotlin `ByteArray`.
 * Growing past it fails with [Errno.FileTooBig].
 */
public const val MAX_MEMORY_FILE_BYTES: Int = Int.MAX_VALUE - 8

/**
 * A file system held entirely in memory, so that a guest can be given files without touching the
 * host's disk: in tests, and for embedders that want a virtual file system. Times come from
 * [now] (nanoseconds since the Unix epoch), which reads 0 unless the embedder passes a clock.
 * Not thread-safe.
 *
 * Build the initial tree with [writeFile], [createDirectories] and [symlink], hand it to a
 * [Preopen], and read what the guest left with [readFile].
 */
public class MemoryFileSystem(
    private val now: () -> Long = { 0L },
) : WasiFileSystem {
    private var nextInode = FIRST_INODE

    private sealed class Node(
        val inode: Long,
        time: Long,
    ) {
        var links = 1L
        var accessed = time
        var modified = time
        var changed = time
        abstract val type: FileType
        abstract val size: Long
    }

    private class Directory(
        inode: Long,
        time: Long,
    ) : Node(inode, time) {
        val children = LinkedHashMap<String, Node>()
        override val type: FileType get() = FileType.Directory
        override val size: Long get() = children.size.toLong()
    }

    private class File(
        inode: Long,
        time: Long,
    ) : Node(inode, time) {
        var data = ByteArray(0)
        var length = 0
        override val type: FileType get() = FileType.RegularFile
        override val size: Long get() = length.toLong()

        fun resize(size: Long) {
            if (size > MAX_MEMORY_FILE_BYTES) throw WasiException(Errno.FileTooBig, "$size bytes")
            val wanted = size.toInt()
            if (wanted > data.size) {
                val grown = maxOf(wanted.toLong(), data.size.toLong() * FILE_GROWTH_FACTOR, INITIAL_FILE_BYTES.toLong())
                data = data.copyOf(minOf(grown, MAX_MEMORY_FILE_BYTES.toLong()).toInt())
            } else if (wanted < length) {
                data.fill(0, wanted, length)
            }
            length = wanted
        }
    }

    private class Link(
        inode: Long,
        time: Long,
        val target: String,
    ) : Node(inode, time) {
        override val type: FileType get() = FileType.SymbolicLink
        override val size: Long get() = target.encodeToByteArray().size.toLong()
    }

    private val root = Directory(nextInode++, now())

    private fun stat(node: Node): FileStat =
        FileStat(MEMORY_DEVICE, node.inode, node.type, node.links, node.size, node.accessed, node.modified, node.changed)

    private fun find(path: List<String>): Node {
        var node: Node = root
        for (name in path) {
            val directory = node as? Directory ?: throw WasiException(Errno.NotDirectory, name)
            node = directory.children[name] ?: throw WasiException(Errno.NoEntry, name)
        }
        return node
    }

    private fun directory(path: List<String>): Directory =
        find(path) as? Directory ?: throw WasiException(Errno.NotDirectory, path.joinToString("/"))

    /** The directory that holds [path], and the name in it. */
    private fun parent(path: List<String>): Pair<Directory, String> {
        val name = path.lastOrNull() ?: throw WasiException(Errno.Invalid, "the root of the file system")
        return directory(path.dropLast(1)) to name
    }

    private fun touch(directory: Directory) {
        val time = now()
        directory.modified = time
        directory.changed = time
    }

    override fun stat(path: List<String>): FileStat = stat(find(path))

    override fun readLink(path: List<String>): String =
        (find(path) as? Link)?.target ?: throw WasiException(Errno.Invalid, "not a symbolic link")

    override fun openFile(
        path: List<String>,
        read: Boolean,
        write: Boolean,
        create: Boolean,
        exclusive: Boolean,
        truncate: Boolean,
    ): WasiFile {
        val (directory, name) = parent(path)
        val file =
            when (val existing = directory.children[name]) {
                null -> {
                    if (!create) throw WasiException(Errno.NoEntry, name)
                    File(nextInode++, now()).also {
                        directory.children[name] = it
                        touch(directory)
                    }
                }

                is File -> {
                    if (create && exclusive) throw WasiException(Errno.Exists, name)
                    existing
                }

                is Directory -> {
                    throw WasiException(if (create && exclusive) Errno.Exists else Errno.IsDirectory, name)
                }

                is Link -> {
                    throw WasiException(if (create && exclusive) Errno.Exists else Errno.Loop, name)
                }
            }
        if (truncate && file.length > 0) {
            file.resize(0)
            file.modified = now()
            file.changed = file.modified
        }
        return OpenFile(file)
    }

    private inner class OpenFile(
        private val file: File,
    ) : WasiFile {
        override fun read(
            position: Long,
            buffer: ByteArray,
            offset: Int,
            length: Int,
        ): Int {
            if (position < 0) throw WasiException(Errno.Invalid, "a negative offset")
            if (position >= file.length) return 0
            val count = minOf(length.toLong(), file.length - position).toInt()
            file.data.copyInto(buffer, offset, position.toInt(), position.toInt() + count)
            file.accessed = now()
            return count
        }

        override fun write(
            position: Long,
            buffer: ByteArray,
            offset: Int,
            length: Int,
        ): Int {
            if (position < 0) throw WasiException(Errno.Invalid, "a negative offset")
            if (length == 0) return 0
            if (position > MAX_MEMORY_FILE_BYTES.toLong() - length) {
                throw WasiException(Errno.FileTooBig, "$position + $length bytes")
            }
            val end = position + length
            if (end > file.length) file.resize(end)
            buffer.copyInto(file.data, position.toInt(), offset, offset + length)
            file.modified = now()
            file.changed = file.modified
            return length
        }

        override fun stat(): FileStat = stat(file)

        override fun setSize(size: Long) {
            if (size < 0) throw WasiException(Errno.Invalid, "a negative size")
            file.resize(size)
            file.modified = now()
            file.changed = file.modified
        }

        override fun setTimes(
            accessed: TimeChange,
            modified: TimeChange,
        ) = applyTimes(file, accessed, modified)

        override fun sync() {}

        override fun close() {}
    }

    private fun applyTimes(
        node: Node,
        accessed: TimeChange,
        modified: TimeChange,
    ) {
        val time = now()
        when (accessed) {
            TimeChange.Keep -> {}
            TimeChange.Now -> node.accessed = time
            is TimeChange.At -> node.accessed = accessed.nanoseconds
        }
        when (modified) {
            TimeChange.Keep -> {}
            TimeChange.Now -> node.modified = time
            is TimeChange.At -> node.modified = modified.nanoseconds
        }
        node.changed = time
    }

    override fun list(path: List<String>): List<DirectoryEntry> =
        directory(path).children.map { (name, node) -> DirectoryEntry(name, node.type, node.inode) }

    override fun createDirectory(path: List<String>) {
        val (directory, name) = parent(path)
        if (name in directory.children) throw WasiException(Errno.Exists, name)
        directory.children[name] = Directory(nextInode++, now())
        touch(directory)
    }

    override fun removeDirectory(path: List<String>) {
        val (directory, name) = parent(path)
        val node = directory.children[name] ?: throw WasiException(Errno.NoEntry, name)
        if (node !is Directory) throw WasiException(Errno.NotDirectory, name)
        if (node.children.isNotEmpty()) throw WasiException(Errno.NotEmpty, name)
        directory.children.remove(name)
        touch(directory)
    }

    override fun unlink(path: List<String>) {
        val (directory, name) = parent(path)
        val node = directory.children[name] ?: throw WasiException(Errno.NoEntry, name)
        if (node is Directory) throw WasiException(Errno.IsDirectory, name)
        directory.children.remove(name)
        node.links--
        node.changed = now()
        touch(directory)
    }

    override fun rename(
        from: List<String>,
        to: List<String>,
    ) {
        val (source, name) = parent(from)
        val node = source.children[name] ?: throw WasiException(Errno.NoEntry, name)
        val (target, newName) = parent(to)
        if (node is Directory && to.size > from.size && to.subList(0, from.size) == from) {
            throw WasiException(Errno.Invalid, "a directory into itself")
        }
        val existing = target.children[newName]
        if (existing === node) return
        when {
            existing == null -> {}
            node is Directory && existing !is Directory -> throw WasiException(Errno.NotDirectory, newName)
            node !is Directory && existing is Directory -> throw WasiException(Errno.IsDirectory, newName)
            existing is Directory && existing.children.isNotEmpty() -> throw WasiException(Errno.NotEmpty, newName)
        }
        if (existing != null) existing.links--
        source.children.remove(name)
        target.children[newName] = node
        node.changed = now()
        touch(source)
        touch(target)
    }

    override fun symlink(
        target: String,
        path: List<String>,
    ) {
        val (directory, name) = parent(path)
        if (name in directory.children) throw WasiException(Errno.Exists, name)
        directory.children[name] = Link(nextInode++, now(), target)
        touch(directory)
    }

    override fun link(
        from: List<String>,
        to: List<String>,
    ) {
        val node = find(from)
        if (node is Directory) throw WasiException(Errno.Permission, "a hard link to a directory")
        val (directory, name) = parent(to)
        if (name in directory.children) throw WasiException(Errno.Exists, name)
        directory.children[name] = node
        node.links++
        node.changed = now()
        touch(directory)
    }

    override fun setTimes(
        path: List<String>,
        accessed: TimeChange,
        modified: TimeChange,
    ): Unit = applyTimes(find(path), accessed, modified)

    // The embedder's side: build a tree before the guest runs and read it afterwards. Paths are
    // slash-separated and relative to the root; they are not sandboxed, the embedder owns the tree.

    /** Creates [path] and any missing parents as directories. */
    public fun createDirectories(path: String) {
        var directory = root
        for (name in split(path)) {
            directory =
                when (val node = directory.children[name]) {
                    null -> Directory(nextInode++, now()).also { directory.children[name] = it }
                    is Directory -> node
                    else -> throw WasiException(Errno.NotDirectory, name)
                }
        }
    }

    /** Writes [content] to the file at [path], creating it and its parent directories. */
    public fun writeFile(
        path: String,
        content: ByteArray,
    ) {
        val names = split(path)
        createDirectories(names.dropLast(1).joinToString("/"))
        val file = openFile(names, read = false, write = true, create = true, exclusive = false, truncate = true)
        file.write(0, content, 0, content.size)
    }

    public fun writeFile(
        path: String,
        content: String,
    ): Unit = writeFile(path, content.encodeToByteArray())

    /** The content of the regular file at [path], or null if there is none. */
    public fun readFile(path: String): ByteArray? {
        val file = runCatching { find(split(path)) }.getOrNull() as? File ?: return null
        return file.data.copyOf(file.length)
    }

    /** Creates a symbolic link at [path] whose content is [target]. */
    public fun symlink(
        path: String,
        target: String,
    ) {
        val names = split(path)
        createDirectories(names.dropLast(1).joinToString("/"))
        symlink(target, names)
    }

    /** The names in the directory at [path], or null if there is no directory there. */
    public fun listNames(path: String): List<String>? =
        (runCatching { find(split(path)) }.getOrNull() as? Directory)?.children?.keys?.toList()

    /**
     * Copies the whole tree of [source] (directories, regular files and symbolic links; other
     * kinds are skipped) into this file system's root, so that a guest can work on a copy of a
     * host directory without changing it.
     */
    public fun copyFrom(source: WasiFileSystem) {
        copyTree(source, emptyList())
    }

    private fun copyTree(
        source: WasiFileSystem,
        path: List<String>,
    ) {
        for (entry in source.list(path)) {
            val child = path + entry.name
            when (source.stat(child).type) {
                FileType.Directory -> {
                    if (directory(path).children[entry.name] !is Directory) createDirectory(child)
                    copyTree(source, child)
                }

                FileType.RegularFile -> {
                    copyFile(source, child)
                }

                FileType.SymbolicLink -> {
                    symlink(source.readLink(child), child)
                }

                else -> {}
            }
        }
    }

    private fun copyFile(
        source: WasiFileSystem,
        path: List<String>,
    ) {
        val from = source.openFile(path, read = true, write = false, create = false, exclusive = false, truncate = false)
        val to = openFile(path, read = false, write = true, create = true, exclusive = false, truncate = true)
        try {
            val buffer = ByteArray(COPY_CHUNK_BYTES)
            var position = 0L
            while (true) {
                val count = from.read(position, buffer, 0, buffer.size)
                if (count == 0) break
                to.write(position, buffer, 0, count)
                position += count
            }
        } finally {
            from.close()
        }
    }

    private fun split(path: String): List<String> = path.split('/').filter { it.isNotEmpty() && it != "." }
}
