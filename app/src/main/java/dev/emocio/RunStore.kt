package dev.emocio

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/** The private file is the journal. A staged and a patched file have distinct, exact contents. */
class RunStore(private val root: File) {
    private val file = File(root, "shipping.py")

    fun read(): String? {
        if (!file.exists()) return null
        if (!file.isFile || file.length() > 1024) return ""
        return file.readText()
    }

    fun write(text: String) {
        if (!root.isDirectory && !root.mkdirs()) throw IOException("Cannot create workspace")
        val next = File(root, "shipping.tmp")
        FileOutputStream(next).use {
            it.write(text.toByteArray())
            it.fd.sync()
        }
        Files.move(next.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
    }
}
