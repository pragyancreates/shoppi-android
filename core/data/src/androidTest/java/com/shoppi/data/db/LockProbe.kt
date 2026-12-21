package com.shoppi.data.db

import android.content.ContentProvider
import android.content.ContentValues
import android.net.Uri
import android.os.Bundle

class LockProbe : ContentProvider() {
    override fun onCreate() = true
    override fun call(method: String, arg: String?, extras: Bundle?) = Bundle().apply {
        putInt("pid", android.os.Process.myPid())
        val file = requireNotNull(context).getDatabasePath(requireNotNull(arg))
        putBoolean("available", StoreLock.acquire(file)?.use { true } ?: false)
    }

    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?) = null
    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, s: String?, a: Array<out String>?) = 0
    override fun getType(uri: Uri) = null
}
