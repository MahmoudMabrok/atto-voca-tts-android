package com.mabrok.attovoca

import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.mabrok.attovoca.app.AudioPlayer
import com.mabrok.attovoca.app.Models
import com.mabrok.attovoca.databinding.ActivityMainBinding
import com.mabrok.attovoca.databinding.ItemCompareBinding
import com.mabrok.attovoca.databinding.ItemVoiceBinding
import com.mabrok.attovoca.catt.CattInference
import ai.onnxruntime.OrtEnvironment
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding
    private val exec = Executors.newSingleThreadExecutor()
    private lateinit var env: OrtEnvironment
    private var engine: TtsEngine? = null
    private var catt: CattInference? = null
    private val ready = AtomicBoolean(false)
    private val booting = AtomicBoolean(false)

    private val ui = Handler(Looper.getMainLooper())
    private var poller: Runnable? = null

    private var selectedVoice = 0
    private val sampleCursor = mutableMapOf<String, Int>()
    private var lastWav: ByteArray? = null

    private val voices = listOf(
        "a000" to "مساعد · أنثى", "am6" to "مساعد · ذكر",
        "nf2" to "أخبار · أنثى", "nm2" to "أخبار · ذكر",
        "sf1" to "قصة · أنثى", "sm3" to "قصة · ذكر",
        "pf4" to "ترويج · أنثى", "pm2" to "ترويج · ذكر",
    )

    private val voiceNames = voices.map { it.second }

    private val resultPlayer = AudioPlayer()
    private val previewPlayer = AudioPlayer()  // voice-chip samples, one at a time
    private var cmpPlayer: AudioPlayer? = null // compare playthrough (recreated per run)

    private val cmpResults = ArrayList<Triple<String, TtsEngine.SynthesisResult, Int>>()
    private val cmpAdapter = CompareAdapter()

    private val saveLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("audio/wav")) { uri ->
            if (uri != null) saveWav(uri)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)

        b.voiceList.layoutManager = GridLayoutManager(this, 2)
        b.voiceList.adapter = VoiceAdapter()
        b.compareList.layoutManager = GridLayoutManager(this, 1)
        b.compareList.adapter = cmpAdapter

        b.inputText.addTextChangedListener(CountWatch())
        b.speed.setOnSeekBarChangeListener(SimpleSeek { p -> b.speedVal.text = "%.2f×".format(0.5 + p * 1.5 / 100.0) })
        b.pitch.setOnSeekBarChangeListener(SimpleSeek { p -> b.pitchVal.text = fmtPitch((p).toInt()) })
        b.range.setOnSeekBarChangeListener(SimpleSeek { p -> b.rangeVal.text = "%.2f×".format(p * 2.0 / 100.0) })

        b.speakBtn.setOnClickListener { speak() }
        b.compareBtn.setOnClickListener { compareAll() }
        b.togglePlay.setOnClickListener { togglePlayback() }
        b.saveBtn.setOnClickListener {
            val w = lastWav ?: return@setOnClickListener
            saveLauncher.launch("atto-voca-${System.currentTimeMillis()}.wav")
        }
        b.playAllBtn.setOnClickListener {
            if (cmpPlayer?.isPlaying == true) {
                cmpPlayer?.release()
                b.playAllBtn.text = "تشغيل بالتتابع ▶▶"
            } else {
                playAll()
            }
        }

        b.seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                if (fromUser) resultPlayer.seekTo(p)
            }
            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onStopTrackingTouch(sb: SeekBar) {}
        })
    }

    // ------------------------------------------------------------ engine bootstrap

    private fun boot() {
        if (!booting.compareAndSet(false, true)) return
        setStatus("⏳", "جارٍ تجهيز النماذج…", progress = true)
        exec.execute {
            try {
                val base = File(filesDir, "models").apply { mkdirs() }
                fun get(asset: String, name: String): File {
                    val dest = File(base, name)
                    if (dest.isFile && dest.length() > 0) return dest
                    val tmp = File(base, name + ".part")
                    assets.open(asset).use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
                    if (!tmp.renameTo(dest)) {
                        dest.delete()
                        tmp.copyTo(dest, overwrite = true)
                        tmp.delete()
                    }
                    return dest
                }
                get("model/model.onnx", "model.onnx")
                // CATT diacritizer (~82 MB) is downloaded on first launch only
                val cattDir = File(base, "catt")
                val ok = Models.ensureCatt(this, cattDir) { p ->
                    val pct = if (p.total > 0) p.done * 100 / p.total else 0L
                    ui.post {
                        setStatus("⏬", "تحميل النماذج ${p.done / 1048576}/${p.total / 1048576} مي.ب ($pct%)", true)
                    }
                }
                if (!ok) throw java.io.IOException("CATT download failed")

                val t0 = System.currentTimeMillis()
                env = OrtEnvironment.getEnvironment()
                val c = CattInference(env, File(cattDir, "encoder.onnx").absolutePath,
                    File(cattDir, "decoder.onnx").absolutePath)
                engine = TtsEngine(env, File(base, "model.onnx").absolutePath, c, 4)
                ready.set(true)
                val ms = System.currentTimeMillis() - t0
                ui.post { setStatus("✅", "جاهز · ${ms / 1000.0} s", false) }
            } catch (e: Exception) {
                ui.post { setStatus("⚠️", "فشل التجهيز: ${e.message}", false) }
            } finally {
                booting.set(false)
            }
        }
    }

    // ------------------------------------------------------------ synthesis

    private fun speak() {
        val text = b.inputText.text.toString().trim()
        if (text.isEmpty()) return toast("اكتب نصًا أولًا")
        if (!ready.get()) return toast("الجهاز يجهّز النماذج… حاول بعد لحظات")
        if (text.length > TtsEngine.MAX_CHARS) return toast("النص أطول من 3000 حرف")
        b.speakBtn.isEnabled = false
        b.compareBtn.isEnabled = false
        setStatus("💬", "جارٍ التوليد…", true)
        exec.execute {
            try {
                val t0 = System.currentTimeMillis()
                val res = engine!!.synthesize(text, selectedVoice, speed(), pitchSt(), range())
                val ms = System.currentTimeMillis() - t0
                lastWav = res.wav
                ui.post {
                    showResult(res, ms)
                    setStatus("✅", "", false)
                }
            } catch (e: Exception) {
                ui.post {
                    setStatus("⚠️", "", false)
                    toast(e.message ?: "خطأ في التوليد")
                }
            } finally {
                ui.post {
                    b.speakBtn.isEnabled = true
                    b.compareBtn.isEnabled = true
                }
            }
        }
    }

    private fun compareAll() {
        val text = b.inputText.text.toString().trim()
        if (text.isEmpty()) return toast("اكتب نصًا أولًا")
        if (!ready.get()) return toast("الجهاز يجهّز النماذج…")
        if (text.length > TtsEngine.MAX_CHARS) return toast("النص أطول من 3000 حرف")
        cmpResults.clear()
        cmpAdapter.submit(emptyList())
        cmpPlayer?.release()
        b.speakBtn.isEnabled = false
        b.compareBtn.isEnabled = false
        b.compareTitle.visibility = View.VISIBLE
        b.compareRow.visibility = View.VISIBLE
        b.compareList.visibility = View.VISIBLE
        b.playAllBtn.isEnabled = true
        b.playAllBtn.text = "تشغيل بالتتابع ▶▶"
        setStatus("🎙", "جارٍ توليد ٨ أصوات…", true)
        exec.execute {
            try {
                for ((i, vv) in voices.withIndex()) {
                    val code = vv.first
                    ui.post { b.compareTitle.text = "مقارنة الأصوات — ${i + 1}/8" }
                    val res = engine!!.synthesize(text, i, speed(), pitchSt(), range())
                    synchronized(cmpResults) {
                        cmpResults.add(Triple(code, res, i))
                        val snapshot = cmpResults.toList()
                        ui.post { cmpAdapter.submit(snapshot) }
                    }
                }
                ui.post {
                    b.compareTitle.text = "مقارنة الأصوات الثمانية ✓"
                    setStatus("✅", "", false)
                }
            } catch (e: Exception) {
                ui.post {
                    setStatus("⚠️", "", false)
                    toast(e.message ?: "خطأ")
                }
            } finally {
                ui.post {
                    b.speakBtn.isEnabled = true
                    b.compareBtn.isEnabled = true
                }
            }
        }
    }

    // ------------------------------------------------------------ result player

    private fun showResult(res: TtsEngine.SynthesisResult, synthMs: Long) {
        resultPlayer.load(res.wav)
        b.resultCard.visibility = View.VISIBLE
        b.togglePlay.text = "▶"
        b.seek.max = resultPlayer.durationMillis
        b.seek.progress = 0
        b.timeLabel.text = timeStr(0)
        b.resultMeta.text =
            "${voiceNames[selectedVoice]} · ${"%.1f".format(res.seconds)} ث · ${res.wav.size / 1024} ك.ب · توليد ${synthMs} ms"
        if (res.diacritized.isNotEmpty()) {
            b.diaLabel.visibility = View.VISIBLE
            b.diaText.visibility = View.VISIBLE
            b.diaText.text = res.diacritized
        } else {
            b.diaLabel.visibility = View.GONE
            b.diaText.visibility = View.GONE
        }
        b.saveBtn.visibility = View.VISIBLE
        startPoller()
    }

    private fun togglePlayback() {
        if (lastWav == null) return
        if (resultPlayer.isPlaying) {
            resultPlayer.pause()
            b.togglePlay.text = "▶"
        } else {
            resultPlayer.play()
            b.togglePlay.text = "⏸"
            startPoller()
        }
    }

    private fun startPoller() {
        poller?.let { ui.removeCallbacks(it) }
        val r = object : Runnable {
            override fun run() {
                if (resultPlayer.isPlaying) {
                    b.seek.progress = resultPlayer.positionMillis
                    b.timeLabel.text = timeStr(resultPlayer.positionMillis)
                    ui.postDelayed(this, 90)
                }
            }
        }
        poller = r
        ui.postDelayed(r, 90)
    }

    private fun saveWav(uri: Uri) {
        val w = lastWav ?: return
        exec.execute {
            try {
                contentResolver.openOutputStream(uri)?.use { it.write(w) }
                ui.post { toast("حُفض في مستندات") }
            } catch (e: Exception) {
                ui.post { toast("تعذّر الحفظ: ${e.message}") }
            }
        }
    }

    // ------------------------------------------------------------ compare playback

    private fun playAll() {
        val snapshot = synchronized(cmpResults) { cmpResults.map { it.first to it.second.wav } }
        if (snapshot.isEmpty()) return toast("لا نتائج بعد")
        cmpPlayer?.release()
        val p = AudioPlayer(onDone = {
            val i = snapshot.indexOfFirst { it.first == curPlay }
            val nextI = if (i >= 0) i + 1 else 0
            if (nextI < snapshot.size) {
                curPlay = snapshot[nextI].first
                cmpPlayer?.load(snapshot[nextI].second)
                cmpPlayer?.play()
            } else {
                ui.post { b.playAllBtn.text = "تشغيل بالتتابع ▶▶" }
            }
        })
        cmpPlayer = p
        curPlay = snapshot[0].first
        p.load(snapshot[0].second)
        p.play()
        ui.post { b.playAllBtn.text = "إيقاف ■" }
    }

    private var curPlay: String? = null

    private fun playCompareRow(code: String) {
        val res = cmpResults.firstOrNull { it.first == code } ?: return
        cmpPlayer?.release()
        val p = AudioPlayer()
        p.load(res.second.wav)
        p.play()
        cmpPlayer = p
    }

    // ------------------------------------------------------------ view glue

    private fun fmtPitch(p: Int) = if (p < 0) "$p" else if (p > 0) "+$p" else "0"

    private fun speed() = 0.5 + b.speed.progress * 1.5 / 100.0
    private fun pitchSt() = (b.pitch.progress - 5).toDouble()
    private fun range() = b.range.progress * 2.0 / 100.0

    private fun timeStr(ms: Int) = "%d:%02d".format(ms / 60000, (ms / 1000) % 60)

    private fun setStatus(dot: String, msg: String, progress: Boolean) {
        ui.post {
            b.statusDot.text = dot
            b.statusText.text = msg
            b.statusText.visibility = if (msg.isEmpty()) View.GONE else View.VISIBLE
            b.progress.visibility = if (progress) View.VISIBLE else View.GONE
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    private inner class VoiceAdapter : RecyclerView.Adapter<VoiceVH>() {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VoiceVH(ItemVoiceBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        override fun getItemCount() = voices.size
        override fun onBindViewHolder(h: VoiceVH, pos: Int) {
            val (code, label) = voices[pos]
            h.item.voiceName.text = label
            h.item.root.isSelected = pos == selectedVoice
            h.item.root.setOnClickListener {
                if (selectedVoice != pos) {
                    selectedVoice = pos
                    notifyDataSetChanged()
                }
            }
            h.item.voicePreview.setOnClickListener {
                val i = (sampleCursor[code] ?: 0)
                sampleCursor[code] = i + 1
                playSample("samples/${code}-${i % 5}.wav")
            }
        }
    }

    private fun playSample(asset: String) {
        exec.execute {
            try {
                val buf = assets.open(asset).use { it.readBytes() }
                ui.post {
                    previewPlayer.load(buf)
                    previewPlayer.play()
                }
            } catch (e: Exception) {
                ui.post { toast("لا عيّنة لهذا الصوت") }
            }
        }
    }

    private inner class CompareAdapter : RecyclerView.Adapter<CompareVH>() {
        private var rows: List<Triple<String, TtsEngine.SynthesisResult, Int>> = emptyList()
        fun submit(rows: List<Triple<String, TtsEngine.SynthesisResult, Int>>) {
            this.rows = rows
            notifyDataSetChanged()
        }
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            CompareVH(ItemCompareBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        override fun getItemCount() = rows.size
        override fun onBindViewHolder(h: CompareVH, pos: Int) {
            val (code, res, v) = rows[pos]
            h.item.cmpName.text = "الصوت ${v + 1} · ${voices[v].second}"
            h.item.cmpMeta.text = "%.1f s".format(res.seconds)
            h.item.cmpSeek.max = (res.seconds * 1000).toInt()
            h.item.cmpSeek.progress = 0
            h.item.root.setOnClickListener { playCompareRow(code) }
        }
    }

    private class VoiceVH(val item: ItemVoiceBinding) : RecyclerView.ViewHolder(item.root)
    private class CompareVH(val item: ItemCompareBinding) : RecyclerView.ViewHolder(item.root)

    private class SimpleSeek(private val onNext: (Int) -> Unit) : SeekBar.OnSeekBarChangeListener {
        /** onNext receives the raw progress value of the seek bar */
        override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
            onNext(p)
        }
        override fun onStartTrackingTouch(sb: SeekBar) {}
        override fun onStopTrackingTouch(sb: SeekBar) {}
    }

    private inner class CountWatch : android.text.TextWatcher {
        override fun afterTextChanged(s: android.text.Editable?) {
            b.charCount.text = "${s?.length ?: 0} / 3000"
        }
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
    }

    override fun onResume() {
        super.onResume()
        if (!ready.get()) boot()
    }

    override fun onDestroy() {
        super.onDestroy()
        poller?.let { ui.removeCallbacks(it) }
        resultPlayer.release()
        previewPlayer.release()
        cmpPlayer?.release()
        try { engine?.close() } catch (_: Exception) {}
        try { catt?.close() } catch (_: Exception) {}
        exec.shutdown()
    }
}
