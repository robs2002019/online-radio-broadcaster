package app.cabina

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.*
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.*
import java.nio.ByteOrder
import kotlin.concurrent.thread

class MainActivity : Activity() {
    @Volatile private var alive = true
    @Volatile private var live = false
    @Volatile private var playing = false
    @Volatile private var micOn = true
    @Volatile private var volume = 0.8f
    @Volatile private var senders = listOf<Sender>()
    private val names = mutableListOf("Emisora 1", "Emisora 2", "Emisora 3")
    private var checks = listOf<CheckBox>()
    private val music by lazy { Music(applicationContext) }
    private lateinit var status: TextView
    private lateinit var song: TextView
    private lateinit var connect: Button
    private lateinit var play: Button
    private lateinit var selector: Spinner
    private var fields = listOf<EditText>()
    private var station = 0

    private val blue = Color.parseColor("#4F63E7")
    private val red = Color.parseColor("#E0443E")
    private val green = Color.parseColor("#1E9E55")
    private val orange = Color.parseColor("#D9820F")
    private val card = Color.parseColor("#1C2033")

    private fun prefs() = getPreferences(MODE_PRIVATE)
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun round(color: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(16).toFloat() }
    private fun key(f: EditText) = (f.tag as String) + if (station == 0) "" else "$station"

    private fun save() = prefs().edit().apply {
        fields.forEach { putString(key(it), it.text.toString()) }
        putInt("station", station)
    }.apply()

    private fun show() = fields.forEach {
        val def = when (it.tag) { "port" -> "80"; "user" -> "source"; else -> "" }
        it.setText(prefs().getString(key(it), def))
    }

    private fun section(parent: LinearLayout, title: String) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = round(card)
        setPadding(dp(16), dp(12), dp(16), dp(12))
        parent.addView(this, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        addView(TextView(context).apply { text = title; textSize = 13f; setTextColor(Color.parseColor("#9AA5F5")) })
    }

    private fun button(parent: LinearLayout, label: String, action: () -> Unit) = Button(this).apply {
        text = label; isAllCaps = false; textSize = 16f
        setTextColor(Color.WHITE); background = round(blue)
        setOnClickListener { action() }
        parent.addView(this, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(8) })
    }

    override fun onCreate(state: Bundle?) {
        setTheme(android.R.style.Theme_DeviceDefault_NoActionBar)
        super.onCreate(state)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(36), dp(16), dp(24)) }
        root.addView(TextView(this).apply { text = "🎙️ Cabina de Radio"; textSize = 26f; gravity = Gravity.CENTER })
        status = TextView(this).apply {
            text = "Desconectado"; textSize = 18f; gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(12))
        }
        root.addView(status)

        val air = section(root, "AL AIRE")
        for (n in 0..2) {
            val saved = prefs().getString(if (n == 0) "name" else "name$n", "") ?: ""
            if (saved.isNotBlank()) names[n] = saved
        }
        checks = (0..2).map { n ->
            CheckBox(this).apply {
                text = names[n]
                isChecked = prefs().getBoolean("on$n", n == 0)
                setOnCheckedChangeListener { _, on -> prefs().edit().putBoolean("on$n", on).apply() }
                air.addView(this)
            }
        }
        connect = button(air, "Conectar") { toggleLive() }
        air.addView(Switch(this).apply {
            text = "Micrófono abierto"; isChecked = true; setPadding(0, dp(12), 0, 0)
            setOnCheckedChangeListener { _, on -> micOn = on }
        })

        val player = section(root, "MÚSICA")
        song = TextView(this).apply { text = "Sin canciones"; textSize = 16f; setPadding(0, dp(8), 0, 0) }
        player.addView(song)
        play = button(player, "▶ Reproducir") { playing = !playing; refresh() }
        button(player, "⏭ Siguiente") { music.skip = true }
        button(player, "📁 Elegir carpeta") { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), 2) }
        player.addView(SeekBar(this).apply {
            progress = 80; setPadding(dp(16), dp(16), dp(16), dp(8))
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) { volume = value / 100f }
                override fun onStartTrackingTouch(bar: SeekBar) {}
                override fun onStopTrackingTouch(bar: SeekBar) {}
            })
        })

        val config = section(root, "EMISORA")
        selector = Spinner(this)
        config.addView(selector)
        fun field(tag: String, hint: String, type: Int = InputType.TYPE_CLASS_TEXT) =
            EditText(this).apply { this.tag = tag; this.hint = hint; inputType = type; config.addView(this) }
        fields = listOf(
            field("name", "Nombre de la emisora"),
            field("host", "Servidor (sin http://)"),
            field("port", "Puerto", InputType.TYPE_CLASS_NUMBER),
            field("mount", "Punto de montaje"),
            field("user", "Usuario"),
            field("pass", "Contraseña", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD))
        station = prefs().getInt("station", 0)
        show()
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, names)
        selector.adapter = adapter
        fields[0].addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(text: android.text.Editable) {
                names[station] = text.toString().ifBlank { "Emisora ${station + 1}" }
                checks[station].text = names[station]
                adapter.notifyDataSetChanged()
            }
            override fun beforeTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        selector.setSelection(station)
        selector.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (position == station) return
                save(); station = position
                prefs().edit().putInt("station", station).apply(); show()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        setContentView(ScrollView(this).apply { setBackgroundColor(Color.parseColor("#0E1018")); addView(root) })
        music.onSong = { name -> runOnUiThread { song.text = "♪ $name" } }
        prefs().getString("folder", null)?.let { loadFolder(Uri.parse(it)) }
        refresh()
        thread { engine() }
    }

    private fun refresh() {
        connect.text = if (live) "Detener transmisión" else "Conectar"
        connect.background = round(if (live) orange else red)
        play.text = if (playing) "⏸ Pausar" else "▶ Reproducir"
        checks.forEach { it.isEnabled = !live }
    }

    private fun report() = runOnUiThread {
        val list = senders
        if (live && list.isNotEmpty()) {
            status.text = list.joinToString("\n") { it.state }
            connect.background = round(if (list.all { it.connected }) green else orange)
        }
    }

    private fun toggleLive() {
        if (live) {
            live = false
            senders.forEach { it.stop() }
            senders = emptyList()
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            status.text = "Desconectado"; refresh(); return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1); return
        }
        save()
        val chosen = (0..2).filter { checks[it].isChecked }
        if (chosen.isEmpty()) { status.text = "Marca al menos una emisora"; return }
        val configs = chosen.map { n ->
            val suffix = if (n == 0) "" else "$n"
            listOf("host" to "", "port" to "80", "mount" to "", "user" to "source", "pass" to "")
                .map { (tag, def) -> (prefs().getString(tag + suffix, def) ?: def).trim() }
        }
        val bad = configs.indexOfFirst {
            val port = it[1].toIntOrNull()
            it[0].isEmpty() || it[2].isEmpty() || port == null || port !in 1..65535
        }
        if (bad >= 0) { status.text = "Revisa los datos de ${names[chosen[bad]]}"; return }
        senders = chosen.mapIndexed { k, n -> Sender(names[n], configs[k]) { report() } }
        live = true; playing = true
        status.text = "Conectando…"
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        refresh()
    }

    /** Un solo hilo de audio: transmite, o reproduce en el teléfono. */
    private fun engine() {
        val rate = 44100
        val size = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val speaker = AudioTrack(AudioManager.STREAM_MUSIC, rate, AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(size, 8192), AudioTrack.MODE_STREAM)
        speaker.play()
        val buf = ShortArray(1024)
        fun local() {
            if (!playing) { Thread.sleep(50); return }
            music.fill(buf)
            for (k in buf.indices) buf[k] = (buf[k] * volume).toInt().toShort()
            speaker.write(buf, 0, buf.size)
        }
        while (alive) {
            if (!live || senders.none { it.connected }) { local(); continue }
            try { stream() }
            catch (e: Exception) {
                runOnUiThread { if (live) toggleLive(); status.text = "Error de audio: ${e.message}" }
                Thread.sleep(500)
            }
        }
        speaker.release()
        music.close()
    }

    @SuppressLint("MissingPermission")
    private fun stream() {
        val rate = 44100
        run {
            val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val mic = AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(min, 8192) * 2)
            val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            try {
                val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, 1)
                format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                format.setInteger(MediaFormat.KEY_BIT_RATE, 96000)
                format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 4096)
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                codec.start()
                mic.startRecording()
                report()
                val voice = ShortArray(1024)
                val track = ShortArray(1024)
                val info = MediaCodec.BufferInfo()
                var samples = 0L
                var duck = 1f
                var hold = 0
                while (alive && live && senders.any { it.connected }) {
                    val i = codec.dequeueInputBuffer(10000)
                    if (i >= 0) {
                        val n = mic.read(voice, 0, voice.size)
                        check(n >= 0) { "Falló el micrófono" }
                        if (playing) music.fill(track) else track.fill(0)
                        val open = micOn
                        var peak = 0
                        if (open) for (k in 0 until n) peak = maxOf(peak, kotlin.math.abs(voice[k].toInt()))
                        hold = if (peak > 2500) 30 else maxOf(0, hold - 1)
                        duck += ((if (hold > 0) 0.25f else 1f) - duck) * 0.2f
                        for (k in 0 until n) {
                            val mix = (if (open) voice[k].toInt() else 0) + (track[k] * volume * duck).toInt()
                            voice[k] = mix.coerceIn(-32768, 32767).toShort()
                        }
                        codec.getInputBuffer(i)!!.apply {
                            clear(); order(ByteOrder.nativeOrder()).asShortBuffer().put(voice, 0, n)
                        }
                        codec.queueInputBuffer(i, 0, n * 2, samples * 1_000_000 / rate, 0)
                        samples += n
                    }
                    var o = codec.dequeueOutputBuffer(info, 0)
                    while (o >= 0) {
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) {
                            val data = ByteArray(info.size)
                            codec.getOutputBuffer(o)!!.apply { position(info.offset); get(data) }
                            val frame = adts(data.size + 7) + data
                            senders.forEach { it.send(frame) }
                        }
                        codec.releaseOutputBuffer(o, false)
                        o = codec.dequeueOutputBuffer(info, 0)
                    }
                }
            } finally {
                mic.release()
                codec.release()
            }
        }
    }

    // Cabecera ADTS: AAC LC, 44.1 kHz, mono
    private fun adts(len: Int) = byteArrayOf(
        0xFF.toByte(), 0xF1.toByte(), 0x50,
        (0x40 or (len shr 11)).toByte(), (len shr 3).toByte(),
        (((len and 7) shl 5) or 0x1F).toByte(), 0xFC.toByte())

    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        val uri = data?.data
        if (request != 2 || result != RESULT_OK || uri == null) return
        contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        prefs().edit().putString("folder", uri.toString()).apply()
        loadFolder(uri)
    }

    private fun loadFolder(tree: Uri) {
        val list = mutableListOf<Pair<String, Uri>>()
        try {
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE)
            contentResolver.query(children, columns, null, null, null)?.use {
                while (it.moveToNext()) {
                    if (it.getString(2).startsWith("audio/"))
                        list.add(it.getString(1) to DocumentsContract.buildDocumentUriUsingTree(tree, it.getString(0)))
                }
            }
        } catch (e: Exception) { }
        music.songs = list.sortedBy { it.first }
        song.text = "${list.size} canciones"
    }

    override fun onPause() { save(); super.onPause() }

    override fun onDestroy() { alive = false; live = false; senders.forEach { it.stop() }; super.onDestroy() }
}
