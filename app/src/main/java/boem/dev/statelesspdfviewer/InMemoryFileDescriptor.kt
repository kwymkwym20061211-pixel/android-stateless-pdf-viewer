package boem.dev.statelesspdfviewer

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager

/**
 * メモリ上のバイト列を、シーク可能な読み取り専用の FD として公開する。
 * PdfRenderer は FD を要求するが、復号した PDF をディスクに書き出さないために使う。
 */
fun openInMemoryFileDescriptor(context: Context, bytes: ByteArray): ParcelFileDescriptor {
    // 読み出しの呼び出し元と同じスレッドで応答するとデッドロックするため、専用スレッドを使う
    val thread = HandlerThread("in-memory-pdf").apply { start() }
    val callback = object : ProxyFileDescriptorCallback() {
        override fun onGetSize(): Long = bytes.size.toLong()

        override fun onRead(offset: Long, size: Int, data: ByteArray): Int {
            val count = minOf(size.toLong(), bytes.size - offset).coerceAtLeast(0).toInt()
            if (count > 0) bytes.copyInto(data, 0, offset.toInt(), offset.toInt() + count)
            return count
        }

        override fun onRelease() {
            thread.quitSafely()
        }
    }
    return try {
        context.getSystemService(StorageManager::class.java).openProxyFileDescriptor(
            ParcelFileDescriptor.MODE_READ_ONLY, callback, Handler(thread.looper)
        )
    } catch (e: Exception) {
        thread.quitSafely()
        throw e
    }
}
