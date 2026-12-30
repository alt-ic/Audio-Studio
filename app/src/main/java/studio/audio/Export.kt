package studio.audio

import android.media.*
import com.github.axet.lamejni.Lame
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

private fun Project.equalized(g: FloatArray, b: List<Band>) = Eq(src.rate, src.ch).apply { set(g, b) }

/** MP3 CBR 192 kbps com LAME. */
fun Project.mp3(out: OutputStream, g: FloatArray, b: List<Band>) {
    val lame = Lame()
    lame.open(src.ch, src.rate, 192, 2)
    render(0, equalized(g, b)) { s, n -> out.write(lame.encode(s, 0, n)); true }
    out.write(lame.close())
}

/** FLAC 16 bits com o codificador do Android. */
fun Project.flac(out: OutputStream, g: FloatArray, b: List<Band>) {
    val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_FLAC, src.rate, src.ch)
    fmt.setInteger(MediaFormat.KEY_FLAC_COMPRESSION_LEVEL, 5)
    fmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
    val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_FLAC)
    try {
        codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        val info = MediaCodec.BufferInfo()
        var frames = 0L
        var done = false
        fun drain() {
            while (true) {
                val o = codec.dequeueOutputBuffer(info, 10000)
                if (o < 0) return
                val buf = codec.getOutputBuffer(o)!!
                val data = ByteArray(info.size)
                buf.position(info.offset); buf.get(data); out.write(data)
                codec.releaseOutputBuffer(o, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) done = true
            }
        }
        fun feed(data: ByteBuffer, last: Boolean) {
            do {
                val i = codec.dequeueInputBuffer(10000)
                if (i >= 0) {
                    val input = codec.getInputBuffer(i)!!
                    input.clear()
                    val size = minOf(input.remaining(), data.remaining()) / (src.ch * 2) * (src.ch * 2)
                    val part = data.duplicate()
                    part.limit(part.position() + size)
                    input.put(part)
                    data.position(data.position() + size)
                    codec.queueInputBuffer(i, 0, size, frames * 1000000 / src.rate,
                        if (last) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                    frames += size / (src.ch * 2)
                }
                drain()
            } while (data.hasRemaining() || (last && i < 0))
        }
        render(0, equalized(g, b)) { s, n ->
            val data = ByteBuffer.allocate(n * 2).order(ByteOrder.nativeOrder())
            data.asShortBuffer().put(s, 0, n)
            feed(data, false); true
        }
        feed(ByteBuffer.allocate(0), true)
        var tries = 0
        while (!done && tries++ < 500) drain()
        check(done) { "Codificador FLAC não finalizou" }
    } finally { codec.release() }
}
