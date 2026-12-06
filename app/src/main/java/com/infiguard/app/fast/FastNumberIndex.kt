package com.infiguard.app.fast

object FastNumberIndex {
    fun packE164ToLong(e164: String): Long {
        var acc = 0L
        for (i in 0 until e164.length) {
            val c = e164[i]
            if (c in '0'..'9') {
                acc = acc * 10L + (c - '0')
            }
        }
        return acc
    }

    fun buildSortedIndex(numbers: Collection<String>): LongArray {
        val arr = LongArray(numbers.size)
        var i = 0
        for (num in numbers) arr[i++] = packE164ToLong(num)
        arr.sort()
        return arr
    }

    fun contains(sortedIndex: LongArray, packedNumber: Long): Boolean {
        return sortedIndex.binarySearch(packedNumber) >= 0
    }
}
