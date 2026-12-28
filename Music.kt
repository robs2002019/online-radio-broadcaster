package app.cabina

import android.content.Context
import android.media.*
import android.net.Uri
import java.nio.ByteOrder

/** Decodifica las canciones de la carpeta a PCM mono de 44.1 kHz. */
class Music(private val context: Context) {
    @Volatile var songs: List<Pair<String, Uri>> = emptyList()
    @Volatile var skip = false
    var onSong: (String) -> Unit = {}
    private var index = 0
    private var extractor: MediaExtractor? = null
    private var codec: MediaCodec? = null
    private var chunk = ShortArray(0)
    private var pos = 0.0
    private var rate = 44100
    private var channels = 2
    private var inputDone = false
    private val info = MediaCodec.BufferInfo()

    fun fill(out: ShortArray) {
        out.fill(0)
        if (skip) { skip = false; close() }
        var i = 0
        var tries = 0
        while (i < out.size && tries < 20) {
            if (pos.toInt() < chunk.size) {
                out[i++] = chunk[pos.toInt()]
                pos += rate / 44100.0
            } else {
                pos = maxOf(0.0, pos - chunk.size)
                chunk = ShortArray(0)
                try { if (codec == null) open() else decode() }
                catch (e: Exception) { close() }
                if (chunk.isEmpty()) tries++
            }
        }
    }

    private fun open() {
        val list = songs
        if (list.isEmpty()) return
        val (name, uri) = list[index++ % list.size]
        val ex = MediaExtractor()
        extractor = ex
        ex.setDataSource(context, uri, null)
        val track = (0 until ex.trackCount).first {
            ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/")
        }
        ex.selectTrack(track)
        val format = ex.getTrackFormat(track)
        rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!).apply {
            configure(format, null, null, 0); start()
        }
        inputDone = false
        onSong(name)
    }

    private fun decode() {
        val c = codec!!
        if (!inputDone) {
            val i = c.dequeueInputBuffer(0)
            if (i >= 0) {
                val n = extractor!!.readSampleData(c.getInputBuffer(i)!!, 0)
                if (n < 0) {
                    c.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    inputDone = true
                } else {
                    c.queueInputBuffer(i, 0, n, extractor!!.sampleTime, 0)
                    extractor!!.advance()
                }
            }
        }
        val o = c.dequeueOutputBuffer(info, 2000)
        if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
            rate = c.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            channels = c.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        } else if (o >= 0) {
            val buf = c.getOutputBuffer(o)!!
            buf.position(info.offset); buf.limit(info.offset + info.size)
            val pcm = buf.order(ByteOrder.nativeOrder()).asShortBuffer()
            chunk = ShortArray(pcm.remaining() / channels) { f ->
                var sum = 0
                for (ch in 0 until channels) sum += pcm.get(f * channels + ch)
                (sum / channels).toShort()
            }
            c.releaseOutputBuffer(o, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) release()
        }
    }

    private fun release() {
        codec?.release(); codec = null
        extractor?.release(); extractor = null
    }

    fun close() { release(); chunk = ShortArray(0); pos = 0.0 }
}
