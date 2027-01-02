package studio.audio

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.*
import android.view.*
import android.widget.*

private const val BG = 0xFF0F1115.toInt()
private const val CARD = 0xFF1C212B.toInt()
private const val ACCENT = 0xFF22D3EE.toInt()
private const val TXT = 0xFFE6EAF0.toInt()

class MainActivity : Activity() {
    private var project: Project? = null
    private var player: Player? = null
    private var pos = 0
    private var selA = -1
    private var selB = -1
    private var zoom = 1f
    private var busy = false
    private val gains = FloatArray(31)
    private val bars = ArrayList<SeekBar>()
    private val bands = defaultBands()
    private val refresh = ArrayList<() -> Unit>()
    private lateinit var playButton: TextView
    private lateinit var wave: Wave
    private lateinit var time: TextView
    private lateinit var progress: SeekBar
    private val ui = Handler(Looper.getMainLooper())

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.statusBarColor = BG; window.navigationBarColor = BG
        val root = column().apply { fitsSystemWindows = true; setBackgroundColor(BG); setPadding(dp(12), dp(8), dp(12), dp(8)) }

        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(label("Audio Studio", 20f, TXT).apply { typeface = Typeface.DEFAULT_BOLD }, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(chip("Importar") { pick(Intent.ACTION_OPEN_DOCUMENT, "audio/*", 1) })
        header.addView(chip("Exportar", ACCENT) { exportDialog() })
        root.addView(header)

        time = label("Importe um áudio", 22f, TXT).apply { gravity = Gravity.CENTER; typeface = Typeface.MONOSPACE; setPadding(0, dp(10), 0, dp(6)) }
        root.addView(time)
        wave = Wave(this).apply { background = shape(CARD); clipToOutline = true }
        root.addView(wave, LinearLayout.LayoutParams(-1, 0, 1f))
        progress = SeekBar(this).apply { max = 1000; setPadding(dp(12), dp(10), dp(12), dp(10)) }
        progress.setOnSeekBarChangeListener(listen { v -> project?.let { seek((it.length.toLong() * v / 1000).toInt()) } })
        root.addView(progress)

        playButton = chip("▶", ACCENT) { toggle() }
        val transport = grid(chip("−") { zoom = maxOf(zoom / 2, 1f) }, chip("⏪ 5") { jump(-5) }, playButton,
            chip("■") { pause(); pos = 0 }, chip("5 ⏩") { jump(5) }, chip("+") { zoom = minOf(zoom * 2, 4096f) })
        root.addView(transport)

        val editPanel = column()
        editPanel.addView(grid(chip("[ Início") { selA = now() }, chip("Fim ]") { selB = now() }, chip("Limpar") { selA = -1; selB = -1 }))
        editPanel.addView(grid(chip("✂ Excluir") { edit { if (selA >= 0 && selB >= 0) it.delete(minOf(selA, selB), maxOf(selA, selB)) } },
            chip("Manter seleção") { edit { if (selA >= 0 && selB >= 0) it.keep(minOf(selA, selB), maxOf(selA, selB)) } }))
        editPanel.addView(grid(chip("+ Marcador") { edit { it.mark(pos) } }, chip("Marcadores") { markerList() }))
        editPanel.addView(grid(chip("Excluir até marcador") { edit { p -> p.markers.firstOrNull { it > pos }?.let { p.delete(pos, it) } } },
            chip("Excluir até o fim") { edit { it.delete(pos, it.length) } }))
        editPanel.addView(grid(chip("↶ Desfazer") { edit { it.undo() } }, chip("↷ Refazer") { edit { it.redo() } }, chip("Histórico") { historyList() }))

        val fx = column()
        fx.addView(grid(chip("Fade-in") { fade("Fade-in", 0f, 1f) }, chip("Fade-out") { fade("Fade-out", 1f, 0f) }))
        fx.addView(grid(chip("Ganho") { gainDialog() }, chip("Normalizar") { normalize() }))

        val graphic = column()
        val presets = linkedMapOf<String, (Double) -> Float>(
            "Flat" to { _ -> 0f },
            "Voz" to { f -> if (f < 100) -9f else if (f in 1500.0..5000.0) 3f else 0f },
            "Podcast" to { f -> if (f < 80) -12f else if (f in 200.0..400.0) -2f else if (f in 2000.0..5000.0) 2.5f else 0f },
            "Graves+" to { f -> if (f <= 160) 5f else 0f },
            "Agudos+" to { f -> if (f >= 5000) 5f else 0f },
            "Música" to { f -> if (f <= 100) 3f else if (f >= 8000) 2.5f else 0f })
        val chips = LinearLayout(this)
        presets.forEach { (name, fn) -> chips.addView(chip(name) {
            if (name == "Flat") { bands.forEach { it.on = false }; refresh.forEach { it() }; apply() }
            bars.forEachIndexed { i, b -> gain(i, fn(Eq.FREQS[i])); b.progress = ((gains[i] + 12) * 2).toInt() }
        }) }
        chips.addView(chip("Salvar") { savePreset() }); chips.addView(chip("Personalizado") { loadPreset() })
        graphic.addView(HorizontalScrollView(this).apply { addView(chips) })
        val sliders = LinearLayout(this)
        Eq.FREQS.forEachIndexed { i, f ->
            val db = label("0", 11f, ACCENT).apply { gravity = Gravity.CENTER }
            val bar = SeekBar(this).apply { max = 48; progress = 24; rotation = 270f }
            bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, v: Int, user: Boolean) { gain(i, v / 2f - 12); db.text = "%+.1f".format(gains[i]) }
                override fun onStartTrackingTouch(s: SeekBar) { s.parent.requestDisallowInterceptTouchEvent(true) }
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
            bars.add(bar)
            val col = column()
            col.addView(db)
            col.addView(FrameLayout(this).apply { addView(bar, FrameLayout.LayoutParams(dp(150), dp(44), Gravity.CENTER)) }, LinearLayout.LayoutParams(dp(46), dp(150)))
            val hz = if (f >= 1000) "${(f / 1000).toString().removeSuffix(".0")}k" else f.toString().removeSuffix(".0")
            col.addView(label(hz, 11f, TXT).apply { gravity = Gravity.CENTER })
            sliders.addView(col)
        }
        graphic.addView(HorizontalScrollView(this).apply { addView(sliders) })

        val parametric = column()
        bands.forEach { addBand(parametric, it) }

        val panels = listOf(editPanel, fx, graphic, parametric).map { p -> ScrollView(this).apply { addView(p) } }
        val tabs = ArrayList<TextView>()
        fun open(n: Int) {
            panels.forEachIndexed { i, p -> p.visibility = if (i == n) View.VISIBLE else View.GONE }
            tabs.forEachIndexed { i, t -> t.background = shape(if (i == n) ACCENT else CARD); t.setTextColor(if (i == n) BG else TXT) }
        }
        listOf("Editar", "Efeitos", "EQ", "Paramétrico").forEachIndexed { i, n -> tabs.add(chip(n) { open(i) }) }
        root.addView(grid(*tabs.toTypedArray()))
        val area = FrameLayout(this)
        panels.forEach { area.addView(it) }
        root.addView(area, LinearLayout.LayoutParams(-1, dp(250)))
        open(0)
        setContentView(root)
        tick()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun shape(color: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(12).toFloat() }
    private fun label(t: String, size: Float, color: Int) = TextView(this).apply { text = t; textSize = size; setTextColor(color) }
    private fun chip(t: String, color: Int = CARD, action: () -> Unit) = label(t, 13f, if (color == ACCENT) BG else TXT).apply {
        gravity = Gravity.CENTER; minHeight = dp(44); setPadding(dp(10), 0, dp(10), 0)
        background = shape(color)
        foreground = RippleDrawable(ColorStateList.valueOf(0x55FFFFFF), null, shape(Color.WHITE))
        setOnClickListener { if (!busy) action() }
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) }
    }
    private fun grid(vararg items: View) = LinearLayout(this).apply {
        items.forEach { addView(it, LinearLayout.LayoutParams(0, dp(46), 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) }) }
    }

    private fun addBand(list: LinearLayout, b: Band) {
        val check = CheckBox(this).apply { text = b.name }
        val label = TextView(this)
        fun show() {
            val gain = if (b.type == Type.PICO || b.type.name.startsWith("SHELF")) "  %+.1f dB".format(b.g) else ""
            label.text = "${b.f.toInt()} Hz$gain  Q %.2f".format(b.q)
        }
        fun bar(max: Int, change: (Int) -> Unit) = SeekBar(this).also { s ->
            s.max = max
            s.setOnSeekBarChangeListener(listen { v -> change(v); show(); apply() })
        }
        val f = bar(300) { b.f = 20 * Math.pow(1000.0, it / 300.0) }
        val g = bar(48) { b.g = it / 2.0 - 12 }
        val q = bar(99) { b.q = (it + 1) / 10.0 }
        check.setOnCheckedChangeListener { _, on -> b.on = on; apply() }
        fun sync() {
            check.isChecked = b.on
            f.progress = Math.round(300 * Math.log(b.f / 20) / Math.log(1000.0)).toInt()
            g.progress = Math.round((b.g + 12) * 2).toInt()
            q.progress = Math.round(b.q * 10).toInt() - 1
            show()
        }
        refresh.add(::sync)
        list.addView(check); list.addView(label); list.addView(f)
        if (b.type == Type.PICO || b.type.name.startsWith("SHELF")) list.addView(g)
        list.addView(q)
        sync()
    }
    private fun savePreset() {
        val e = getPreferences(MODE_PRIVATE).edit()
        gains.forEachIndexed { i, v -> e.putFloat("g$i", v) }
        bands.forEachIndexed { i, b ->
            e.putFloat("f$i", b.f.toFloat()).putFloat("d$i", b.g.toFloat()).putFloat("q$i", b.q.toFloat()).putBoolean("o$i", b.on)
        }
        e.apply()
        Toast.makeText(this, "Preset salvo", Toast.LENGTH_SHORT).show()
    }
    private fun loadPreset() {
        val s = getPreferences(MODE_PRIVATE)
        if (!s.contains("g0")) { Toast.makeText(this, "Nenhum preset salvo", Toast.LENGTH_SHORT).show(); return }
        bars.forEachIndexed { i, bar -> gain(i, s.getFloat("g$i", 0f)); bar.progress = ((gains[i] + 12) * 2).toInt() }
        bands.forEachIndexed { i, b ->
            b.f = s.getFloat("f$i", b.f.toFloat()).toDouble(); b.g = s.getFloat("d$i", 0f).toDouble()
            b.q = s.getFloat("q$i", 1f).toDouble(); b.on = s.getBoolean("o$i", false)
        }
        refresh.forEach { it() }; apply()
    }

    private fun listen(f: (Int) -> Unit) = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(s: SeekBar, v: Int, user: Boolean) { if (user && !busy) f(v) }
        override fun onStartTrackingTouch(s: SeekBar) {}
        override fun onStopTrackingTouch(s: SeekBar) {}
    }
    private fun gain(i: Int, db: Float) { gains[i] = db; apply() }
    private fun apply() { player?.eq?.set(gains, bands) }
    private fun now() = player?.position(pos) ?: 0
    private fun pause() { pos = player?.stop(pos) ?: 0 }
    private fun seek(p: Int) {
        val pr = project ?: return
        val was = player?.playing == true
        pause(); pos = p.coerceIn(0, pr.length)
        if (was) player?.play(pos)
    }
    private fun jump(s: Int) { project?.let { seek(now() + s * it.src.rate) } }
    private fun toggle() {
        val pl = player ?: return
        if (pl.playing) pause() else { if (pos >= project!!.length) pos = 0; pl.play(pos) }
    }
    private fun edit(f: (Project) -> Unit) {
        val p = project ?: return
        pause(); f(p); pos = pos.coerceIn(0, p.length); selA = -1; selB = -1
    }
    private fun exportDialog() {
        if (project == null) return
        val types = arrayOf("audio/wav", "audio/mpeg", "audio/flac")
        android.app.AlertDialog.Builder(this).setTitle("Formato")
            .setItems(arrayOf("WAV", "MP3 (192 kbps)", "FLAC")) { _, i -> pick(Intent.ACTION_CREATE_DOCUMENT, types[i], i + 2) }.show()
    }
    private fun range(p: Project): Pair<Int, Int> =
        if (selA >= 0 && selB >= 0) minOf(selA, selB) to maxOf(selA, selB) else 0 to p.length
    private fun fade(label: String, from: Float, to: Float) {
        if (selA < 0 || selB < 0) { Toast.makeText(this, "Selecione um trecho", Toast.LENGTH_SHORT).show(); return }
        edit { val (a, b) = range(it); it.ramp(label, a, b, from, to) }
    }
    private fun gainDialog() {
        if (project == null) return
        val db = intArrayOf(-12, -6, -3, -1, 1, 3, 6, 12)
        android.app.AlertDialog.Builder(this).setTitle("Ganho (seleção ou tudo)")
            .setItems(db.map { "%+d dB".format(it) }.toTypedArray()) { _, i ->
                val g = Math.pow(10.0, db[i] / 20.0).toFloat()
                edit { val (a, b) = range(it); it.ramp("Ganho %+d dB".format(db[i]), a, b, g, g) }
            }.show()
    }
    /** Normaliza o pico para -1 dBFS (antes do equalizador). */
    private fun normalize() {
        val p = project ?: return
        val (a, b) = range(p)
        pause(); busy = true
        Thread {
            val peak = p.peak(a, b)
            ui.post {
                busy = false
                if (peak > 0f) edit { val g = 0.891f / peak; it.ramp("Normalizar", a, b, g, g) }
            }
        }.start()
    }
    private fun historyList() {
        val p = project ?: return
        val names = (listOf("Original") + p.history).toTypedArray()
        android.app.AlertDialog.Builder(this).setTitle("Voltar para")
            .setItems(names) { _, i -> edit { pr -> repeat(pr.history.size - i) { pr.undo() } } }.show()
    }
    private fun markerList() {
        val p = project ?: return
        val names = p.markers.map { clock(it, p.src.rate) }.toTypedArray()
        android.app.AlertDialog.Builder(this).setTitle("Toque para ir; segure para apagar").setItems(names) { _, i -> seek(p.markers[i]) }
            .create().apply {
                show()
                listView.setOnItemLongClickListener { _, _, i, _ -> edit { it.unmark(it.markers[i]) }; dismiss(); true }
            }
    }
    private fun clock(f: Int, rate: Int): String {
        val ms = f * 1000L / rate
        return "%02d:%02d.%03d".format(ms / 60000, ms / 1000 % 60, ms % 1000)
    }
    private fun tick() {
        val p = project
        if (p != null) {
            val at = now()
            if (player?.playing == true) pos = at
            time.text = if (busy) "Processando…" else "${clock(at, p.src.rate)} / ${clock(p.length, p.src.rate)}"
            progress.progress = (at * 1000L / maxOf(p.length, 1)).toInt()
        }
        playButton.text = if (player?.playing == true) "❚❚" else "▶"
        wave.invalidate()
        ui.postDelayed({ tick() }, 30)
    }
    private fun pick(action: String, type: String, code: Int) {
        val i = Intent(action).addCategory(Intent.CATEGORY_OPENABLE).setType(type)
        if (code >= 2) i.putExtra(Intent.EXTRA_TITLE, "audio_editado." + arrayOf("wav", "mp3", "flac")[code - 2])
        startActivityForResult(i, code)
    }
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        val uri = data?.data ?: return
        if (result != RESULT_OK || busy) return
        pause(); busy = true; time.text = "Processando…"
        val current = project
        val g = gains.copyOf()
        val bs = bands.map { it.copy() }
        Thread {
            try {
                if (code == 1) {
                    val p = Project(decode(this, uri))
                    ui.post { project = p; player = Player(p, gains, bands); pos = 0; selA = -1; selB = -1; zoom = 1f; busy = false }
                } else {
                    contentResolver.openOutputStream(uri, "wt")!!.buffered().use {
                        when (code) { 2 -> current!!.wav(it, g, bs); 3 -> current!!.mp3(it, g, bs); else -> current!!.flac(it, g, bs) }
                    }
                    ui.post { busy = false; Toast.makeText(this, "Exportado", Toast.LENGTH_LONG).show() }
                }
            } catch (e: Throwable) {
                ui.post { busy = false; time.text = "Erro"; Toast.makeText(this, "Falha: ${e.message}", Toast.LENGTH_LONG).show() }
            }
        }.start()
    }
    override fun onStop() { super.onStop(); pause() }

    /** Forma de onda real, com cursor fixo no centro; arraste para navegar. */
    inner class Wave(c: Context) : View(c) {
        private val paint = Paint()
        private var lastX = 0f
        private fun framesPerPx(p: Project) = maxOf(p.length / maxOf(width, 1) / zoom, BLOCK.toFloat())
        override fun onDraw(cv: Canvas) {
            val p = project ?: return
            val fpp = framesPerPx(p); val at = now(); val mid = height / 2f
            for (x in 0 until width) {
                val a = (at + (x - width / 2) * fpp).toInt()
                if (a < 0 || a >= p.length) continue
                var peak = 0f
                var f = a
                while (f < a + fpp && f < p.length) {
                    peak = maxOf(peak, p.amp(f)); f += BLOCK
                }
                val selected = selA >= 0 && selB >= 0 && a >= minOf(selA, selB) && a < maxOf(selA, selB)
                paint.color = if (selected) Color.YELLOW else 0xFF26C6DA.toInt()
                peak = minOf(peak, 1f)
                cv.drawLine(x.toFloat(), mid - peak * mid, x.toFloat(), mid + peak * mid + 1, paint)
            }
            fun line(f: Int, color: Int) {
                val x = width / 2 + (f - at) / fpp; paint.color = color
                cv.drawRect(x - 1, 0f, x + 1, height.toFloat(), paint)
            }
            p.markers.forEach { line(it, Color.GREEN) }
            if (selA >= 0) line(selA, Color.YELLOW)
            if (selB >= 0) line(selB, Color.YELLOW)
            line(at, Color.RED)
        }
        override fun onTouchEvent(e: MotionEvent): Boolean {
            val p = project ?: return true
            if (busy) return true
            if (e.action == MotionEvent.ACTION_DOWN) pause()
            if (e.action == MotionEvent.ACTION_MOVE) pos = (pos + (lastX - e.x) * framesPerPx(p)).toInt().coerceIn(0, p.length)
            lastX = e.x
            return true
        }
    }
}
