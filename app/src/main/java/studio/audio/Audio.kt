package studio.audio

import android.content.Context
import android.media.*
import android.net.Uri
import java.io.*
import java.nio.*
import java.nio.channels.FileChannel
import kotlin.math.*

const val BLOCK = 256

/** PCM 16 bits do original, decodificado para o cache. Nunca é alterado. */
class Source(val pcm: ShortBuffer, val rate: Int, val ch: Int) {
    val frames = pcm.limit() / ch
    val peaks = FloatArray((frames + BLOCK - 1) / BLOCK).also { p ->
        for (i in 0 until frames * ch) {
            val b = i / ch / BLOCK
            p[b] = max(p[b], abs(pcm.get(i) / 32768f))
        }
    }
}

fun decode(c: Context, uri: Uri): Source {
    val ex = MediaExtractor()
    ex.setDataSource(c, uri, null)
    val t = (0 until ex.trackCount).first { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/") }
    ex.selectTrack(t)
    var fmt = ex.getTrackFormat(t)
    val codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
    val file = File.createTempFile("src", ".pcm", c.cacheDir)
    try {
        codec.configure(fmt, null, null, 0); codec.start()
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        FileOutputStream(file).channel.use { out ->
            while (true) {
                if (!inputDone) {
                    val i = codec.dequeueInputBuffer(10000)
                    if (i >= 0) {
                        val n = ex.readSampleData(codec.getInputBuffer(i)!!, 0)
                        inputDone = n < 0
                        codec.queueInputBuffer(i, 0, max(n, 0), max(ex.sampleTime, 0), if (inputDone) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                        ex.advance()
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 10000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) fmt = codec.outputFormat
                if (o >= 0) {
                    val b = codec.getOutputBuffer(o)!!
                    b.position(info.offset); b.limit(info.offset + info.size)
                    while (b.hasRemaining()) out.write(b)
                    codec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
        }
        fmt = codec.outputFormat
        require(!fmt.containsKey(MediaFormat.KEY_PCM_ENCODING) || fmt.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_16BIT) { "PCM não suportado" }
        val ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        require(ch in 1..2) { "Somente mono ou estéreo" }
        val map = RandomAccessFile(file, "r").use { it.channel.map(FileChannel.MapMode.READ_ONLY, 0, it.length()) }
        return Source(map.order(ByteOrder.nativeOrder()).asShortBuffer(), fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE), ch)
    } finally { codec.release(); ex.release(); file.delete() }
}

enum class Type { PASSA_ALTAS, SHELF_GRAVE, PICO, SHELF_AGUDO, PASSA_BAIXAS }

data class Band(val name: String, val type: Type, var f: Double, var g: Double = 0.0, var q: Double = 0.707, var on: Boolean = false)

fun defaultBands() = listOf(
    Band("Passa-altas", Type.PASSA_ALTAS, 80.0),
    Band("Graves (shelf)", Type.SHELF_GRAVE, 120.0),
    Band("Paramétrico 1", Type.PICO, 500.0, q = 1.0),
    Band("Paramétrico 2", Type.PICO, 3000.0, q = 1.0),
    Band("Agudos (shelf)", Type.SHELF_AGUDO, 8000.0),
    Band("Passa-baixas", Type.PASSA_BAIXAS, 16000.0))

/** Biquad RBJ normalizado: b0, b1, b2, a1, a2. */
fun biquad(b: Band, rate: Int): DoubleArray {
    val w = 2 * PI * minOf(b.f, rate * 0.45) / rate
    val c = cos(w); val al = sin(w) / (2 * b.q); val a = 10.0.pow(b.g / 40); val r = 2 * sqrt(a) * al
    val k = when (b.type) {
        Type.PASSA_ALTAS -> doubleArrayOf((1 + c) / 2, -(1 + c), (1 + c) / 2, 1 + al, -2 * c, 1 - al)
        Type.PASSA_BAIXAS -> doubleArrayOf((1 - c) / 2, 1 - c, (1 - c) / 2, 1 + al, -2 * c, 1 - al)
        Type.PICO -> doubleArrayOf(1 + al * a, -2 * c, 1 - al * a, 1 + al / a, -2 * c, 1 - al / a)
        Type.SHELF_GRAVE -> doubleArrayOf(a * (a + 1 - (a - 1) * c + r), 2 * a * (a - 1 - (a + 1) * c), a * (a + 1 - (a - 1) * c - r),
            a + 1 + (a - 1) * c + r, -2 * (a - 1 + (a + 1) * c), a + 1 + (a - 1) * c - r)
        Type.SHELF_AGUDO -> doubleArrayOf(a * (a + 1 + (a - 1) * c + r), -2 * a * (a - 1 + (a + 1) * c), a * (a + 1 + (a - 1) * c - r),
            a + 1 - (a - 1) * c + r, 2 * (a - 1 - (a + 1) * c), a + 1 - (a - 1) * c - r)
    }
    return doubleArrayOf(k[0] / k[3], k[1] / k[3], k[2] / k[3], k[4] / k[3], k[5] / k[3])
}

/** EQ gráfico: 31 filtros peaking em cascata (RBJ), 1/3 de oitava. */
class Eq(private val rate: Int, private val ch: Int) {
    private val z = Array(37 * ch) { DoubleArray(2) }
    @Volatile private var coef = arrayOfNulls<DoubleArray>(37)
    fun set(gains: FloatArray, bands: List<Band>) {
        val graphic = Array(31) { i ->
            val f = FREQS[i]
            if (gains[i] == 0f || f > rate * 0.45) null else {
                val a = 10.0.pow(gains[i] / 40.0); val w = 2 * PI * f / rate
                val al = sin(w) / (2 * 4.32); val a0 = 1 + al / a
                doubleArrayOf((1 + al * a) / a0, -2 * cos(w) / a0, (1 - al * a) / a0, -2 * cos(w) / a0, (1 - al / a) / a0)
            }
        }
        coef = arrayOf(*graphic, *Array(bands.size) { i -> if (bands[i].on) biquad(bands[i], rate) else null })
    }
    fun process(x: Double, c: Int): Short {
        var v = x; val k = coef
        for (i in k.indices) {
            val q = k[i] ?: continue
            val s = z[i * ch + c]; val y = q[0] * v + s[0]
            s[0] = q[1] * v - q[3] * y + s[1]; s[1] = q[2] * v - q[4] * y; v = y
        }
        return v.coerceIn(-32768.0, 32767.0).toInt().toShort()
    }
    companion object {
        val FREQS = doubleArrayOf(20.0,25.0,31.5,40.0,50.0,63.0,80.0,100.0,125.0,160.0,200.0,250.0,315.0,400.0,500.0,630.0,800.0,1000.0,1250.0,1600.0,2000.0,2500.0,3150.0,4000.0,5000.0,6300.0,8000.0,10000.0,12500.0,16000.0,20000.0)
    }
}

/** Rampa de ganho linear, em quadros do original. from == to é ganho constante. */
data class Ramp(val s0: Int, val len: Int, val from: Float, val to: Float) {
    fun at(f: Int) = from + (to - from) * ((f - s0).toFloat() / len).coerceIn(0f, 1f)
}

data class Seg(val start: Int, val end: Int, val ramps: List<Ramp> = emptyList()) {
    fun gain(f: Int): Float { var g = 1f; for (r in ramps) g *= r.at(f); return g }
}

data class Snap(val segs: List<Seg>, val markers: List<Int>, val label: String)

/** Edição não destrutiva: a linha do tempo é uma lista de trechos do original. */
class Project(val src: Source) {
    @Volatile var segs = listOf(Seg(0, src.frames)); private set
    var markers = listOf<Int>(); private set
    private val undo = ArrayList<Snap>()
    private val redo = ArrayList<Snap>()
    val history get() = undo.map { it.label }
    val length get() = segs.sumOf { it.end - it.start }

    /** Pico (0..1) na posição da linha do tempo, já com ganho e fades. */
    fun amp(pos: Int): Float {
        var p = pos
        for (s in segs) {
            val n = s.end - s.start
            if (p < n) return src.peaks[(s.start + p) / BLOCK] * s.gain(s.start + p)
            p -= n
        }
        return 0f
    }
    private fun slice(a: Int, b: Int): List<Seg> {
        var off = 0
        return segs.mapNotNull { s ->
            val x = maxOf(a - off, 0); val y = minOf(b - off, s.end - s.start); off += s.end - s.start
            if (x < y) s.copy(start = s.start + x, end = s.start + y) else null
        }
    }
    private fun commit(label: String, s: List<Seg>, m: List<Int>) {
        undo.add(Snap(segs, markers, label)); redo.clear(); segs = s; markers = m
    }
    fun delete(a: Int, b: Int) {
        if (a >= b || b - a >= length) return
        commit("Excluir trecho", slice(0, a) + slice(b, length), markers.filter { it < a || it >= b }.map { if (it >= b) it - (b - a) else it })
    }
    fun keep(a: Int, b: Int) {
        if (a < b) commit("Manter seleção", slice(a, b), markers.filter { it in a until b }.map { it - a })
    }
    fun mark(p: Int) { if (p !in markers) commit("Criar marcador", segs, (markers + p).sorted()) }
    fun unmark(p: Int) { commit("Apagar marcador", segs, markers - p) }
    /** Aplica ganho ou fade ao intervalo [a, b) da linha do tempo. */
    fun ramp(label: String, a: Int, b: Int, from: Float, to: Float) {
        if (a >= b) return
        var off = a
        val mid = slice(a, b).map { s ->
            val r = Ramp(s.start - (off - a), b - a, from, to); off += s.end - s.start
            s.copy(ramps = s.ramps + r)
        }
        commit(label, slice(0, a) + mid + slice(b, length), markers)
    }
    fun peak(a: Int, b: Int): Float {
        var max = 0f
        for (s in slice(a, b)) for (f in s.start until s.end) {
            val g = s.gain(f)
            for (c in 0 until src.ch) max = maxOf(max, kotlin.math.abs(src.pcm.get(f * src.ch + c) / 32768f * g))
        }
        return max
    }
    private fun swap(from: ArrayList<Snap>, to: ArrayList<Snap>) {
        val x = from.removeLastOrNull() ?: return
        to.add(Snap(segs, markers, x.label)); segs = x.segs; markers = x.markers
    }
    fun undo() = swap(undo, redo)
    fun redo() = swap(redo, undo)

    /** Mesmo caminho de áudio para reprodução e exportação. */
    fun render(from: Int, eq: Eq, sink: (ShortArray, Int) -> Boolean) {
        val buf = ShortArray(1024 * src.ch); var n = 0; var skip = from
        for (s in segs) {
            val len = s.end - s.start
            if (skip >= len) { skip -= len; continue }
            for (f in s.start + skip until s.end) {
                for (c in 0 until src.ch) buf[n++] = eq.process(src.pcm.get(f * src.ch + c) * s.gain(f).toDouble(), c)
                if (n == buf.size) { if (!sink(buf, n)) return; n = 0 }
            }
            skip = 0
        }
        if (n > 0) sink(buf, n)
    }

    fun wav(out: OutputStream, gains: FloatArray, bands: List<Band>) {
        val bytes = length.toLong() * src.ch * 2
        require(bytes < 0x7fffffffL) { "Áudio grande demais para WAV" }
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()).putInt((bytes + 36).toInt()).put("WAVEfmt ".toByteArray())
        h.putInt(16).putShort(1).putShort(src.ch.toShort()).putInt(src.rate).putInt(src.rate * src.ch * 2)
        h.putShort((src.ch * 2).toShort()).putShort(16).put("data".toByteArray()).putInt(bytes.toInt())
        out.write(h.array())
        val b = ByteBuffer.allocate(2048 * src.ch).order(ByteOrder.LITTLE_ENDIAN)
        render(0, Eq(src.rate, src.ch).apply { set(gains, bands) }) { s, n ->
            b.clear(); for (i in 0 until n) b.putShort(s[i]); out.write(b.array(), 0, n * 2); true
        }
    }
}

class Player(private val p: Project, gains: FloatArray, bands: List<Band>) {
    val eq = Eq(p.src.rate, p.src.ch).apply { set(gains, bands) }
    private var track: AudioTrack? = null
    private var thread: Thread? = null
    @Volatile private var run = false
    private var base = 0
    val playing get() = run
    fun position(idle: Int) = if (run) minOf(base + (track?.playbackHeadPosition ?: 0), p.length) else idle
    fun play(from: Int) {
        stop(); base = from
        val mask = if (p.src.ch == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
        val t = AudioTrack.Builder()
            .setAudioFormat(AudioFormat.Builder().setSampleRate(p.src.rate).setChannelMask(mask).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(AudioTrack.getMinBufferSize(p.src.rate, mask, AudioFormat.ENCODING_PCM_16BIT)).build()
        track = t; run = true; t.play()
        thread = Thread {
            var written = 0
            p.render(from, eq) { s, n -> val w = t.write(s, 0, n); written += maxOf(w, 0) / p.src.ch; run && w >= 0 }
            if (run) t.stop()
            var waits = 0
            while (run && t.playbackHeadPosition < written && waits++ < 100) Thread.sleep(10)
            run = false
        }.also { it.start() }
    }
    /** Para e devolve a posição ouvida. */
    fun stop(idle: Int = 0): Int {
        val at = position(idle)
        run = false
        track?.let { it.pause(); it.flush() }
        thread?.join(); track?.release(); track = null; thread = null
        return at
    }
}
