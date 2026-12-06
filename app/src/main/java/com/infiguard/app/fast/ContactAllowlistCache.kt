package com.infiguard.app.fast

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import java.util.concurrent.atomic.AtomicReference

object ContactAllowlistCache {
    private val cachedIndex = AtomicReference(LongArray(0))
    val sortedIndex: LongArray get() = cachedIndex.get()

    fun refreshAsync(context: Context) {
        val list = ArrayList<String>(512)
        runCatching {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(ContactsContract.CommonDataKinds.Phone.NORMALIZED_NUMBER),
                null, null, null
            )?.use { cursor ->
                val idx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NORMALIZED_NUMBER)
                while (cursor.moveToNext()) {
                    cursor.getString(idx)?.let { list.add(it) }
                }
            }
        }
        cachedIndex.set(FastNumberIndex.buildSortedIndex(list))
    }

    fun registerObserver(context: Context) {
        runCatching {
            context.contentResolver.registerContentObserver(
                ContactsContract.Contacts.CONTENT_URI,
                true,
                object : ContentObserver(Handler(Looper.getMainLooper())) {
                    override fun onChange(selfChange: Boolean) = refreshAsync(context)
                }
            )
        }
    }
}
