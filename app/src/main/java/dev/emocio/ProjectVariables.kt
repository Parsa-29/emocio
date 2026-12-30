package dev.emocio

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.concurrent.thread

/** Per-project, non-exportable keys. No default injection, logging or cloud backup. */
internal object ProjectVariables {
    private const val provider = "AndroidKeyStore"
    private val name = Regex("[A-Za-z0-9_][A-Za-z0-9_.-]{0,63}")
    private val blocked = Regex("^(LD_|GIT_|PYTHON|NODE_|BASH|ENV$|SHELL$|USER$|HOME$|PATH$|IFS$|CDPATH$|TMP|PROXY|.*_PROXY$|LC_|LANG|XDG_|SSL_|GCONV_|PERL|RUBY|DYLD_|NPM_|SSH_|PWD$|TZ$)")
    private val variable = Regex("[A-Z][A-Z0-9_]{0,63}")

    // Match project_env.py str.isprintable(): no Unicode Other or Separator except ASCII space.
    private val nonPrintable = Regex("""[\p{C}\p{Z}&&[^ ]]""")

    fun valid(project: String, text: String): Boolean {
        if (!name.matches(project) || text.toByteArray().size > 8000) return false
        val seen = mutableSetOf<String>()
        return text.split('\n').all {
            val key = it.substringBefore('=')
            '=' in it && variable.matches(key) && !blocked.containsMatchIn(key) &&
                !nonPrintable.containsMatchIn(it) && seen.add(key) && seen.size <= 64
        }
    }

    @Synchronized internal fun record(ctx: Context, project: String, data: ByteArray? = null): ByteArray {
        require(name.matches(project))
        val alias = "emocio.variables.v1.$project"
        val file = File(ctx.noBackupFilesDir, alias)
        val store = KeyStore.getInstance(provider).apply { load(null) }
        if (data != null && data.isEmpty()) {
            store.deleteEntry(alias)
            Files.deleteIfExists(file.toPath())
            return byteArrayOf()
        }
        val key = store.getKey(alias, null) as? SecretKey ?: run {
            require(data != null)
            val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build()
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, provider).apply { init(spec) }.generateKey()
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        if (data == null) {
            require(file.length() in 29L..8028L)
            val raw = file.readBytes()
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, raw, 0, 12))
            cipher.updateAAD(alias.toByteArray())
            return cipher.doFinal(raw, 12, raw.size - 12)
        }
        require(valid(project, data.toString(Charsets.UTF_8)))
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(alias.toByteArray())
        val raw = cipher.iv + cipher.doFinal(data)
        val tmp = File.createTempFile(".emocio-vault-", ".tmp", ctx.noBackupFilesDir)
        try {
            FileOutputStream(tmp).use { it.write(raw); it.fd.sync() }
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally { tmp.delete() }
        return byteArrayOf()
    }

    fun dialog(host: Activity): AlertDialog {
        val project = EditText(host).apply { setHint(R.string.vars_project); isSingleLine = true }
        val values = EditText(host).apply {
            setHint(R.string.vars_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            transformationMethod = PasswordTransformationMethod.getInstance()
            maxLines = 6
            isSaveEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        }
        val form = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            val margin = (24 * resources.displayMetrics.density).toInt()
            setPadding(margin, 0, margin, 0)
            addView(project)
            addView(values)
        }
        fun report(res: Int) = Toast.makeText(host, res, Toast.LENGTH_LONG).show()
        val actions = intArrayOf(R.string.vars_save, R.string.vars_load, R.string.vars_remove)
        return AlertDialog.Builder(host).setTitle(R.string.vars_title).setMessage(R.string.vars_note)
            .setView(form).setPositiveButton(R.string.vars_save,null).setNeutralButton(R.string.vars_load,null)
            .setNegativeButton(R.string.vars_remove,null).create().apply {
                window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                setOnDismissListener { values.text.clear() }
                setOnShowListener {
                    listOf(AlertDialog.BUTTON_POSITIVE,AlertDialog.BUTTON_NEUTRAL,AlertDialog.BUTTON_NEGATIVE)
                        .forEachIndexed { index, button ->
                            getButton(button).setOnClickListener {
                                val id = project.text.toString()
                                val input = values.text.toString().trimEnd('\n')
                                if (!name.matches(id) || (index == 0 && !valid(id,input)) || (index != 0 && input.isNotEmpty())) {
                                    report(R.string.vars_invalid)
                                    return@setOnClickListener
                                }
                                AlertDialog.Builder(host).setTitle(actions[index]).setMessage(host.getString(R.string.vars_confirm,id))
                                    .setNegativeButton(android.R.string.cancel,null)
                                    .setPositiveButton(android.R.string.ok) { _, _ ->
                                        dismiss()
                                        thread(name = "Emocio-vault") {
                                            val source = when (index) { 0 -> input.toByteArray(); 1 -> null; else -> byteArrayOf() }
                                            val result = try { record(host,id,source) } catch (_: Exception) { null }
                                            finally { source?.fill(0) }
                                            host.runOnUiThread {
                                                try {
                                                    if (host.isDestroyed || host.isFinishing) return@runOnUiThread
                                                    if (result == null) report(R.string.vars_error)
                                                    else if (index == 0) report(R.string.vars_saved)
                                                    else {
                                                        val payload = (id + "\n").toByteArray() + result
                                                        val sent = TerminalIO.variables(payload) { ok ->
                                                            report(if (!ok) R.string.vars_error else if (index == 1) R.string.vars_loaded else R.string.vars_removed)
                                                        }
                                                        payload.fill(0)
                                                        if (!sent) report(if (index == 2) R.string.vars_partial else R.string.vars_unavailable)
                                                    }
                                                } finally { result?.fill(0) }
                                            }
                                        }
                                    }.show()
                            }
                        }
                }
                show()
            }
    }
}
