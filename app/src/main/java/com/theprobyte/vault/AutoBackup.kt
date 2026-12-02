package com.theprobyte.vault

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Automatic backups: pick a folder once (any folder the system file picker offers, including a
 * synced one), and after every change Vault writes vault-backup.vault there, plus one dated copy a
 * day, keeping the last 7. Each is the same encrypted file as "Save a copy": it opens only with the
 * master password. No storage permission and no internet: Android hands Vault that one folder.
 */
object AutoBackup {
    private val main = Handler(Looper.getMainLooper())
    private var app: Context? = null
    private val later = Runnable { app?.let { writeNow(it) } }
    private var pending = false

    fun folder(ctx: Context): Uri? = VaultApp.prefs(ctx).backupTree?.let { Uri.parse(it) }

    /** A readable name for the folder ("Vault backups" rather than a long address). */
    fun folderName(ctx: Context): String? {
        val tree = folder(ctx) ?: return null
        return try {
            val doc = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            ctx.contentResolver.query(doc, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        } catch (e: Exception) { null } ?: "your folder"
    }

    fun choose(host: MainActivity) {
        host.openFolder { uri ->
            if (uri == null) return@openFolder
            try {
                host.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            } catch (e: Exception) {
                host.note("That folder can't be kept. Try a folder on the phone, with a sync app for the cloud.")
                return@openFolder
            }
            VaultApp.prefs(host).backupTree = uri.toString()
            VaultApp.prefs(host).backupError = null
            writeNow(host)
            host.note("Backing up to ${folderName(host)}")
        }
    }

    fun stop(ctx: Context) {
        folder(ctx)?.let { try { ctx.contentResolver.releasePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } catch (e: Exception) {} }
        VaultApp.prefs(ctx).backupTree = null
    }

    /** Something changed: back up a few seconds from now (so a run of edits makes one backup). */
    fun soon(ctx: Context) {
        if (Session.demo || folder(ctx) == null) return
        app = ctx.applicationContext
        pending = true
        main.removeCallbacks(later)
        main.postDelayed(later, 4000)
    }

    /** Before locking: anything waiting is written now, while the vault is still open. */
    fun flush(ctx: Context) {
        if (!pending) return
        main.removeCallbacks(later)
        writeNow(ctx)
    }

    private fun writeNow(ctx: Context) {
        pending = false
        val tree = folder(ctx) ?: return
        val bytes = try { Session.backupBytes() } catch (e: Exception) { return }
        val appCtx = ctx.applicationContext
        Thread {
            try {
                write(appCtx, tree, bytes)
                VaultApp.prefs(appCtx).lastBackupAt = System.currentTimeMillis()
                VaultApp.prefs(appCtx).backupError = null
            } catch (e: Exception) {
                VaultApp.prefs(appCtx).backupError = "Couldn't write to ${folderName(appCtx)}"
            }
        }.start()
    }

    private fun write(ctx: Context, tree: Uri, bytes: ByteArray) {
        val cr = ctx.contentResolver
        val treeDoc = DocumentsContract.getTreeDocumentId(tree)
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, treeDoc)
        val children = HashMap<String, Uri>()
        cr.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, treeDoc),
            arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
            while (c.moveToNext()) children[c.getString(1)] = DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0))
        }
        fun put(name: String) {
            val doc = children[name] ?: DocumentsContract.createDocument(cr, parent, "application/octet-stream", name)
                ?: throw java.io.IOException("can't create $name")
            cr.openOutputStream(doc, "wt")!!.use { it.write(bytes) }
        }
        put("vault-backup.vault")
        val today = "vault-backup-" + SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date()) + ".vault"
        put(today)
        // Keep the newest 7 dated copies.
        val dated = (children.keys + today).filter { it.matches(Regex("vault-backup-\\d{4}-\\d{2}-\\d{2}\\.vault")) }.distinct().sortedDescending()
        for (old in dated.drop(7)) children[old]?.let { try { DocumentsContract.deleteDocument(cr, it) } catch (e: Exception) {} }
    }
}
