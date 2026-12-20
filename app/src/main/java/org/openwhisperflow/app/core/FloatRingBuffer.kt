package org.openwhisperflow.app.core

class FloatRingBuffer(
    val capacity: Int = DEFAULT_CAPACITY,
) {
    init {
        require(capacity > 0) { "Capacity must be positive: $capacity" }
    }

    private val lock = Any()
    private val buffer = FloatArray(capacity)
    private var head = 0
    private var count = 0
    private var totalDropped = 0L

    val size: Int
        get() = synchronized(lock) { count }

    val isEmpty: Boolean
        get() = synchronized(lock) { count == 0 }

    val droppedSamples: Long
        get() = synchronized(lock) { totalDropped }

    fun write(
        samples: FloatArray,
        offset: Int = 0,
        length: Int = samples.size - offset,
    ): Int {
        require(offset >= 0 && length >= 0 && offset + length <= samples.size) {
            "Invalid slice: offset=$offset, length=$length, size=${samples.size}"
        }
        if (length == 0) return 0

        synchronized(lock) {
            if (length >= capacity) {
                val skip = length - capacity
                totalDropped += count + skip
                System.arraycopy(samples, offset + skip, buffer, 0, capacity)
                head = 0
                count = capacity
                return capacity
            }

            val writePos = (head + count) % capacity
            val firstPart = minOf(length, capacity - writePos)
            System.arraycopy(samples, offset, buffer, writePos, firstPart)
            val remaining = length - firstPart
            if (remaining > 0) {
                System.arraycopy(samples, offset + firstPart, buffer, 0, remaining)
            }

            val overflow = (count + length) - capacity
            if (overflow > 0) {
                head = (head + overflow) % capacity
                count = capacity
                totalDropped += overflow
            } else {
                count += length
            }
            return length
        }
    }

    fun readInto(
        dest: FloatArray,
        offset: Int = 0,
        maxLength: Int = dest.size - offset,
    ): Int {
        require(offset >= 0 && maxLength >= 0 && offset + maxLength <= dest.size) {
            "Invalid slice: offset=$offset, maxLength=$maxLength, size=${dest.size}"
        }
        if (maxLength == 0) return 0

        synchronized(lock) {
            val toRead = minOf(maxLength, count)
            if (toRead == 0) return 0

            val firstPart = minOf(toRead, capacity - head)
            System.arraycopy(buffer, head, dest, offset, firstPart)
            val remaining = toRead - firstPart
            if (remaining > 0) {
                System.arraycopy(buffer, 0, dest, offset + firstPart, remaining)
            }
            head = (head + toRead) % capacity
            count -= toRead
            return toRead
        }
    }

    fun drainAll(): FloatArray = synchronized(lock) {
        if (count == 0) return FloatArray(0)
        val out = FloatArray(count)
        readInto(out, 0, count)
        out
    }

    fun clear() {
        synchronized(lock) {
            head = 0
            count = 0
            totalDropped = 0L
        }
    }

    companion object {
        const val DEFAULT_CAPACITY = AUDIO_SAMPLE_RATE_HZ * 5
    }
}
