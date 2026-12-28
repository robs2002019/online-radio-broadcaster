package app.cabina

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.content.pm.PackageManager
import android.media.*
import android.os.Bundle
import android.text.InputType
import android.util.Base64
import android.view.WindowManager
import android.widget.*
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.concurrent.thread

class MainActivity : Activity() {
    @Volatile private var live = false
    private var worker: Thread? = null
    private lateinit var status: TextView
    private lateinit var button: Button
    private lateinit var song: TextView
    private val music by lazy { Music(applicationContext) }
    @Volatile private var micOn = true
    @Volatile private var volume = 0.8f

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val prefs = getPreferences(MODE_PRIVATE)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 80, 40, 40) }
        fun field(key: String, hint: String, def: String = "", type: Int = InputType.TYPE_CLASS_TEXT) =
            EditText(this).apply {
                this.hint = hint; inputType = type
                setText(prefs.getString(key, def)); tag = key; box.addView(this)
            }
        val host = field("host", "Servidor (sin http://)")
        val port = field("port", "Puerto", "80", InputType.TYPE_CLASS_NUMBER)
        val mount = field("mount", "Punto de montaje")
        val user = field("user", "Usuario", "source")
        val pass = field("pass", "Contraseña", "",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val fields = listOf(host, port, mount, user, pass)
        var station = prefs.getInt("station", 0)
        fun key(f: EditText) = (f.tag as String) + if (station == 0) "" else "$station"
        fun save() = prefs.edit().apply {
            fields.forEach { putString(key(it), it.text.toString()) }
            putInt("station", station)
        }.apply()
        fun show() = fields.forEach {
            val def = when (it.tag) { "port" -> "80"; "user" -> "source"; else -> "" }
            it.setText(prefs.getString(key(it), def))
        }
        show()
        val selector = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf("Emisora 1", "Emisora 2", "Emisora 3"))
            setSelection(station)
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: android.view.View?, position: Int, id: Long) {
                    if (position == station) return
                    save(); station = position; save(); show()
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }
        box.addView(selector, 0)
        button = Button(this).apply { text = "Conectar" }
        status = TextView(this).apply { text = "Desconectado"; textSize = 18f }
        box.addView(button); box.addView(status)
        fun add(label: String, action: () -> Unit) =
            box.addView(Button(this).apply { text = label; setOnClickListener { action() } })
        add("Elegir carpeta de música") { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), 2) }
        song = TextView(this).apply { text = "Sin canciones" }
        box.addView(song)
        add("Siguiente canción") { music.skip = true }
        box.addView(Switch(this).apply {
            text = "Micrófono abierto"; isChecked = true
            setOnCheckedChangeListener { _, on -> micOn = on }
        })
        box.addView(TextView(this).apply { text = "Volumen de la música" })
        box.addView(SeekBar(this).apply {
            progress = 80
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) { volume = value / 100f }
                override fun onStartTrackingTouch(bar: SeekBar) {}
                override fun onStopTrackingTouch(bar: SeekBar) {}
            })
        })
        music.onSong = { name -> runOnUiThread { song.text = "Sonando: $name" } }
        prefs.getString("folder", null)?.let { loadFolder(Uri.parse(it)) }
        setContentView(ScrollView(this).apply { addView(box) })

        button.setOnClickListener {
            if (live) { live = false; return@setOnClickListener }
            if (worker?.isAlive == true) return@setOnClickListener
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
                return@setOnClickListener
            }
            save()
            val v = fields.map { it.text.toString().trim() }
            val number = v[1].toIntOrNull()
            if (v[0].isEmpty() || v[2].isEmpty() || number == null || number !in 1..65535) {
                status.text = "Revisa servidor, puerto y punto de montaje"
                return@setOnClickListener
            }
            selector.isEnabled = false
            live = true
            button.text = "Detener"; status.text = "Conectando…"
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            worker = thread {
                var end = "Desconectado"
                try { stream(v[0], v[1].toInt(), v[2].removePrefix("/"), v[3], v[4]) }
                catch (e: Exception) { if (live) end = "Error: ${e.message}" }
                live = false
                runOnUiThread { status.text = end; button.text = "Conectar"; selector.isEnabled = true }
            }
        }
    }

    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        val uri = data?.data
        if (request != 2 || result != RESULT_OK || uri == null) return
        contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        getPreferences(MODE_PRIVATE).edit().putString("folder", uri.toString()).apply()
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

    @SuppressLint("MissingPermission")
    private fun stream(host: String, port: Int, mount: String, user: String, pass: String) {
        val rate = 44100
        Socket().use { socket ->
            socket.connect(InetSocketAddress(host, port), 10000)
            socket.soTimeout = 10000
            val out = socket.getOutputStream()
            val auth = Base64.encodeToString("$user:$pass".toByteArray(), Base64.NO_WRAP)
            out.write(("SOURCE /$mount HTTP/1.0\r\nAuthorization: Basic $auth\r\n" +
                "Host: $host\r\nUser-Agent: CabinaRadio/0.1\r\nContent-Type: audio/aac\r\n\r\n").toByteArray())
            out.flush()
            val reply = socket.getInputStream().bufferedReader().readLine() ?: "sin respuesta"
            check(reply.contains("200")) { reply }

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
                runOnUiThread { status.text = "● EN VIVO" }
                val voice = ShortArray(1024)
                val track = ShortArray(1024)
                val info = MediaCodec.BufferInfo()
                var samples = 0L
                var duck = 1f
                var hold = 0
                while (live) {
                    val i = codec.dequeueInputBuffer(10000)
                    if (i >= 0) {
                        val n = mic.read(voice, 0, voice.size)
                        check(n >= 0) { "Falló el micrófono" }
                        music.fill(track)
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
                            clear(); order(java.nio.ByteOrder.nativeOrder()).asShortBuffer().put(voice, 0, n)
                        }
                        codec.queueInputBuffer(i, 0, n * 2, samples * 1_000_000 / rate, 0)
                        samples += n
                    }
                    var o = codec.dequeueOutputBuffer(info, 0)
                    while (o >= 0) {
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) {
                            val data = ByteArray(info.size)
                            codec.getOutputBuffer(o)!!.apply { position(info.offset); get(data) }
                            out.write(adts(data.size + 7))
                            out.write(data)
                        }
                        codec.releaseOutputBuffer(o, false)
                        o = codec.dequeueOutputBuffer(info, 0)
                    }
                }
            } finally {
                mic.release()
                music.close()
                codec.release()
            }
        }
    }

    // Cabecera ADTS: AAC LC, 44.1 kHz, mono
    private fun adts(len: Int) = byteArrayOf(
        0xFF.toByte(), 0xF1.toByte(), 0x50,
        (0x40 or (len shr 11)).toByte(), (len shr 3).toByte(),
        (((len and 7) shl 5) or 0x1F).toByte(), 0xFC.toByte())

    override fun onDestroy() { live = false; super.onDestroy() }
}
