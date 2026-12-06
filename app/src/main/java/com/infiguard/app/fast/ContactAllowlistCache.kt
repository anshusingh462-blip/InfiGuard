package com.infiguard.app.fast

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import com.infiguard.app.crypto.NumberHasher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicReference

object ContactAllowlistCache {
    private val cachedIndex = AtomicReference(LongArray(0))
    val sortedIndex: LongArray get() = cachedIndex.get()

    private val _cachedCount = MutableStateFlow(0)
    val cachedCount: StateFlow<Int> = _cachedCount.asStateFlow()

    fun refreshAsync(context: Context) {
        val list = ArrayList<String>(512)
        runCatching {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.NORMALIZED_NUMBER,
                    ContactsContract.CommonDataKinds.Phone.NUMBER
                ),
                null, null, null
            )?.use { cursor ->
                val normIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NORMALIZED_NUMBER)
                val rawIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (cursor.moveToNext()) {
                    val norm = if (normIdx >= 0) cursor.getString(normIdx) else null
                    val raw = if (rawIdx >= 0) cursor.getString(rawIdx) else null
                    val e164 = norm?.takeIf { it.isNotBlank() }
                        ?: raw?.let { NumberHasher.normalizeToE164(it) }
                    if (!e164.isNullOrBlank()) list.add(e164)
                }
            }
        }
        val built = FastNumberIndex.buildSortedIndex(list)
        cachedIndex.set(built)
        _cachedCount.value = built.size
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
