package com.shoppi.data.db

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile

/** Never unlink the lock inode. Closing another descriptor for that inode
 * can release a process's POSIX locks, so exclude local duplicates BEFORE open. */
internal object StoreLock {
    private val held = mutableSetOf<String>()

    @Synchronized
    fun acquire(live: File): Closeable? {
        val path = live.canonicalPath + ".store-lock"
        if (!held.add(path)) return null
        var acquired = false
        var handle: RandomAccessFile? = null
        try {
            live.parentFile?.mkdirs()
            val file = RandomAccessFile(path, "rw")
            handle = file
            val lock = file.channel.tryLock() ?: return null
            acquired = true
            return Closeable {
                synchronized(this) {
                    try {
                        file.use { lock.release() }
                    } finally {
                        held.remove(path)
                    }
                }
            }
        } finally {
            if (!acquired) {
                held.remove(path)
                handle?.close()
            }
        }
    }
}
