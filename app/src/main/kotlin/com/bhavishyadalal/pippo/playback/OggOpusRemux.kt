// OggOpusRemux.kt

package com.bhavishyadalal.pippo.playback

import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import androidx.annotation.RequiresApi
import java.io.File
import java.nio.ByteBuffer

// youtube keeps opus inside webm, which most players and file managers don't see as music; this moves the same audio into a plain .opus file, no re-encoding
@RequiresApi(29)
internal object OggOpusRemux {

    // false when the file isn't opus or the muxer refuses it, so the caller can write the original instead
    fun remux(spans: List<File>, out: File): Boolean {
        return try {
            SpanSource(CacheSpanReader(spans)).use { source ->
                val extractor = MediaExtractor()
                try {
                    extractor.setDataSource(source)
                    val track = (0 until extractor.trackCount).firstOrNull {
                        extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_OPUS
                    } ?: return false
                    extractor.selectTrack(track)
                    copySamples(extractor, extractor.getTrackFormat(track), out)
                } finally {
                    extractor.release()
                }
            }
            true
        } catch (_: Exception) {
            out.delete()
            false
        }
    }

    private fun copySamples(extractor: MediaExtractor, format: MediaFormat, out: File) {
        val muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG)
        try {
            val track = muxer.addTrack(format)
            muxer.start()
            val buffer = ByteBuffer.allocate(SampleBufferBytes)
            val info = MediaCodec.BufferInfo()
            while (true) {
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                val flags = if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                info.set(0, size, extractor.sampleTime, flags)
                muxer.writeSampleData(track, buffer, info)
                extractor.advance()
            }
            muxer.stop()
        } finally {
            muxer.release()
        }
    }

    // opus packets are a few hundred bytes, this is plenty
    private const val SampleBufferBytes = 256 * 1024

    private class SpanSource(private val spans: CacheSpanReader) : MediaDataSource() {
        override fun getSize(): Long = spans.size

        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int =
            spans.readAt(position, buffer, offset, size)

        override fun close() = spans.close()
    }
}
