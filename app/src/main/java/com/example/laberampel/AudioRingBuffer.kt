package com.example.laberampel

/**
 * Fixed-capacity circular buffer of raw PCM samples. Once full, writing overwrites the oldest
 * samples rather than growing — this is what makes "no persistent storage of audio" a structural
 * property of the capture pipeline rather than a policy nobody violates yet: memory usage is
 * bounded for the life of the process, and nothing here ever touches disk.
 */
class AudioRingBuffer(private val capacitySamples: Int) {

    private val buffer = ShortArray(capacitySamples)
    private var writeIndex = 0
    private var filled = 0

    @Synchronized
    fun write(samples: ShortArray, length: Int) {
        var remaining = length
        var offset = 0
        while (remaining > 0) {
            val chunk = minOf(remaining, capacitySamples - writeIndex)
            System.arraycopy(samples, offset, buffer, writeIndex, chunk)
            writeIndex = (writeIndex + chunk) % capacitySamples
            offset += chunk
            remaining -= chunk
            filled = minOf(capacitySamples, filled + chunk)
        }
    }

    @Synchronized
    fun size(): Int = filled
}
