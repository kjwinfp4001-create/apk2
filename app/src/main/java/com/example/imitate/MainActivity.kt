package com.example.imitate

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** 시안 A: 낚시 매크로 첫 화면과 같은 흰색·검정·노랑 */
class MainActivity : Activity() {
    companion object {
        private const val REQ_CAP = 7
        // 학습은 화면을 나갔다 와도 계속됨
        @Volatile var training = false
        @Volatile var progress = 0.0
        @Volatile var stopReq = false
    }

    private val BG = Color.WHITE
    private val INK = Color.rgb(17, 17, 17)
    private val SUB = Color.rgb(85, 85, 85)
    private val YEL = Color.rgb(255, 212, 0)

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun label(t: String, size: Float, color: Int, bold: Boolean = false, mono: Boolean = false) = TextView(this).apply {
        text = t; textSize = size; setTextColor(color)
        typeface = if (mono) Typeface.MONOSPACE else if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    }
    private fun line(th: Int = 1) = View(this).apply { setBackgroundColor(INK); layoutParams = LinearLayout.LayoutParams(-1, dp(th)) }
    private fun box(fill: Int, sw: Int, r: Int = 3) = GradientDrawable().apply { setColor(fill); cornerRadius = dp(r).toFloat(); setStroke(dp(sw), INK) }

    private val p by lazy { getSharedPreferences("cfg", MODE_PRIVATE) }
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var steps: LinearLayout
    private lateinit var modes: LinearLayout
    private lateinit var help: TextView
    private lateinit var settings: LinearLayout
    private lateinit var stats: LinearLayout
    private lateinit var barFill: View
    private lateinit var barRest: View
    private lateinit var mainBtn: TextView

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        window.statusBarColor = BG; window.navigationBarColor = BG
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(BG); setPadding(dp(24), dp(40), dp(24), dp(28)) }
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM; setPadding(0, 0, 0, dp(10)) }
        head.addView(label("모방학습 AI", 24f, INK, true))
        head.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
        head.addView(label("IMITATION", 12f, SUB, mono = true))
        root.addView(head); root.addView(line(2))

        root.addView(label("준비 단계", 12f, SUB, true).apply { setPadding(0, dp(20), 0, dp(4)) })
        steps = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(steps)

        root.addView(label("모드", 12f, SUB, true).apply { setPadding(0, dp(20), 0, dp(8)) })
        modes = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        root.addView(modes)
        help = label("", 12f, SUB).apply { setPadding(0, dp(8), 0, 0) }
        root.addView(help)

        root.addView(label("설정", 12f, SUB, true).apply { setPadding(0, dp(20), 0, dp(4)) })
        root.addView(line())
        settings = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(settings)

        root.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(1, 0, 1f) })
        root.addView(label("학습 상태", 12f, SUB, true).apply { setPadding(0, dp(16), 0, dp(4)) })
        root.addView(line())
        stats = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        root.addView(stats)
        root.addView(line())
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; background = box(BG, 1, 2); setPadding(dp(1), dp(1), dp(1), dp(1))
            layoutParams = LinearLayout.LayoutParams(-1, dp(10)).apply { topMargin = dp(10) }
        }
        barFill = View(this).apply { setBackgroundColor(INK) }
        barRest = View(this)
        bar.addView(barFill); bar.addView(barRest)
        root.addView(bar)
        mainBtn = label("", 17f, INK, true).apply {
            gravity = Gravity.CENTER; background = box(YEL, 2, 4)
            layoutParams = LinearLayout.LayoutParams(-1, dp(56)).apply { topMargin = dp(16) }
            setOnClickListener { onMain() }
        }
        root.addView(mainBtn)
        setContentView(ScrollView(this).apply { isFillViewport = true; setBackgroundColor(BG); addView(root) })
    }

    private val shBinder = rikka.shizuku.Shizuku.OnBinderReceivedListener { ui.post { refresh() } }
    private val shPerm = rikka.shizuku.Shizuku.OnRequestPermissionResultListener { _, _ -> ui.post { refresh() } }
    override fun onStart() {
        super.onStart()
        try { rikka.shizuku.Shizuku.addBinderReceivedListenerSticky(shBinder); rikka.shizuku.Shizuku.addRequestPermissionResultListener(shPerm) } catch (_: Throwable) {}
    }
    override fun onStop() {
        super.onStop()
        try { rikka.shizuku.Shizuku.removeBinderReceivedListener(shBinder); rikka.shizuku.Shizuku.removeRequestPermissionResultListener(shPerm) } catch (_: Throwable) {}
    }

    override fun onResume() { super.onResume(); dropOldModel(); refresh(); tick() }

    /** AI 형식이 바뀌었으면 예전 AI는 지우고 다시 학습하라고 알림 (모은 데이터는 그대로) */
    private val SHIZUKU = "moe.shizuku.privileged.api"
    private fun shizukuInstalled() = try { packageManager.getPackageInfo(SHIZUKU, 0); true } catch (_: Exception) { false }

    private fun dropOldModel() {
        val f = Data.modelFile(this)
        if (f.exists() && !training && !Net.fileOk(f)) {
            f.delete(); p.edit().remove("acc").apply()
            toast("AI 형식이 바뀌었어요 (동시 탭·꾹 누르기). 다시 학습해 주세요")
        }
    }
    override fun onPause() { super.onPause(); ui.removeCallbacksAndMessages(null) }

    /** 학습 중엔 진행률이 바로바로 움직이게 */
    private fun tick() {
        ui.postDelayed({ if (training) refreshStats(); tick() }, 250)
    }

    private val mode get() = p.getInt("mode", 0)

    private fun refresh() {
        val overlay = Settings.canDrawOverlays(this)
        val a11y = TouchService.inst != null
        steps.removeAllViews()
        steps.addView(step(1, "다른 앱 위에 표시", null, overlay) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        })
        steps.addView(step(2, "접근성 서비스", if (a11y) null else "제한된 설정 허용 필요", a11y) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        steps.addView(step(3, "화면 캡처", "\"전체 화면\" 선택", ImitService.alive) {})
        if (p.getInt("recMode", 0) == 2) {
            val st = shizukuState()
            steps.addView(step(4, "Shizuku 연결", when (st) {
                0 -> if (shizukuInstalled()) "Shizuku 앱에서 \"시작\"을 누르세요 (눌러서 열기)" else "Shizuku가 없어요 (눌러서 설치 화면으로)"
                1 -> "눌러서 권한 허용"
                else -> null
            }, st == 2) {
                when (shizukuState()) {
                    0 -> {
                        val open = packageManager.getLaunchIntentForPackage(SHIZUKU)
                        if (open != null) startActivity(open)
                        else try {
                            // 플레이 스토어 앱의 Shizuku 설치 화면
                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$SHIZUKU")).setPackage("com.android.vending"))
                        } catch (_: Exception) {
                            try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$SHIZUKU"))) }
                            catch (_: Exception) { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$SHIZUKU"))) }
                        }
                    }
                    1 -> try { rikka.shizuku.Shizuku.requestPermission(9) } catch (_: Throwable) { toast("Shizuku가 꺼져 있어요") }
                    else -> toast("이미 연결됐어요")
                }
            })
        }

        modes.removeAllViews()
        for ((i, t) in listOf("녹화", "학습", "실행").withIndex()) {
            val on = i == mode
            modes.addView(label(t, 15f, INK, true).apply {
                gravity = Gravity.CENTER; background = box(if (on) YEL else BG, if (on) 2 else 1)
                layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f).apply { if (i > 0) leftMargin = dp(6) }
                setOnClickListener { p.edit().putInt("mode", i).apply(); refresh() }
            })
        }
        val c = Data.counts(this)
        help.text = when (mode) {
            0 -> "내가 하는 걸 화면이랑 같이 저장해요 (탭 ${c[1]} · 드래그 ${c[2]} · 동시 ${c[3]} · 가만히 ${c[0]})"
            1 -> "모은 데이터로 폰 안에서 학습해요 (화면을 켜 두세요)" +
                if (p.getBoolean("rlhf", false)) Data.fbCounts(this).let { " · 피드백 좋아요 ${it[0]} · 싫어요 ${it[1]} 반영" } else ""
            else -> "AI가 화면을 보고 직접 눌러요"
        }

        settings.removeAllViews()
        val drag = p.getBoolean("drag", false)
        settings.addView(row("드래그 배우기", "켜면 시작점→끝점 드래그도 배움 (손을 뗀 뒤에 게임에 전달)",
            if (drag) "켜짐" else "꺼짐", drag) { p.edit().putBoolean("drag", !drag).apply(); refresh() })
        settings.addView(line())
        val rm = p.getInt("recMode", 0)
        settings.addView(row("녹화 방식", when (rm) {
            1 -> "실시간 전달(실험): 누르는 순간부터 게임에 보냄. 한 손가락만 실시간, 안 되는 폰이면 기본으로 돌아감"
            2 -> "Shizuku: 터치를 직접 읽어서 게임이 평소대로 바로 반응 (Shizuku 앱 필요)"
            else -> "기본: 손을 다 뗀 뒤에 게임에 보냄 (모든 폰)"
        }, when (rm) { 1 -> "실시간"; 2 -> "Shizuku"; else -> "기본" }, rm != 0) {
            p.edit().putInt("recMode", (rm + 1) % 3).apply(); refresh()
        })
        settings.addView(line())
        val conf = p.getInt("conf", 60)
        settings.addView(row("누를 확신", "AI가 이 정도 이상 확신할 때만 누름 (눌러서 바꾸기)", "$conf%", false) {
            p.edit().putInt("conf", if (conf >= 90) 40 else conf + 10).apply(); refresh()
        })
        settings.addView(line())
        val rl = p.getBoolean("rlhf", false)
        settings.addView(row("피드백 학습 (RLHF)", "켜면 실행 패널에 좋아요·싫어요가 생기고, 학습할 때 반영돼요",
            if (rl) "켜짐" else "꺼짐", rl) { p.edit().putBoolean("rlhf", !rl).apply(); refresh() })
        settings.addView(line())
        if (rl) {
            val ex = p.getBoolean("explore", true)
            settings.addView(row("탐험", "실행할 때 10%는 다른 행동·위치를 시도해서 더 좋은 방법을 찾음",
                if (ex) "켜짐" else "꺼짐", ex) { p.edit().putBoolean("explore", !ex).apply(); refresh() })
            settings.addView(line())
            val fc = Data.fbCounts(this)
            settings.addView(row("피드백 지우기", "좋아요 ${fc[0]} · 싫어요 ${fc[1]}", "지우기", false) {
                confirm("피드백을 전부 지울까요?") { Data.clearFb(this); refresh() }
            })
            settings.addView(line())
        }
        settings.addView(row("학습 초기화", "배운 AI를 지움 (모은 데이터는 남음)", "지우기", false) {
            confirm("배운 AI를 지울까요?") { Data.modelFile(this).delete(); p.edit().remove("acc").apply(); refresh() }
        })
        settings.addView(line())
        settings.addView(row("데이터 지우기", "모은 장면을 전부 지움", "지우기", false) {
            confirm("모은 데이터를 전부 지울까요?") { Data.clear(this); refresh() }
        })
        settings.addView(line())
        addSaves()
        refreshStats()
    }

    // ---------- 저장한 AI ----------
    private fun busyMsg(): Boolean {
        if (training) { toast("학습이 끝난 뒤에 하세요"); return true }
        if (ImitService.alive) { toast("녹화·실행 패널을 끈 뒤에 하세요"); return true }
        return false
    }

    private fun mb(b: Long) = if (b < 1_000_000) "${b / 1000}KB" else "${b / 1_000_000}MB"

    private fun addSaves() {
        val cur = p.getString("cur", null)
        val list = Saves.list(this)
        settings.addView(label("저장한 AI", 12f, SUB, true).apply { setPadding(0, dp(20), 0, dp(4)) })
        settings.addView(line())
        settings.addView(row("지금 AI 저장", "배운 AI + 모은 데이터를 이름 붙여 저장", "저장", true) { askName("새로 저장", "") { n ->
            val id = Saves.save(this, n, p.getFloat("acc", -1f))
            p.edit().putString("cur", id).apply(); toast("\"$n\" 저장했어요"); refresh()
        } })
        settings.addView(line())
        if (list.isEmpty()) {
            settings.addView(label("아직 저장한 AI가 없어요", 12f, SUB).apply { setPadding(0, dp(10), 0, dp(10)) })
            settings.addView(line())
        }
        for (s in list) {
            val now = s.id == cur
            val sub = "장면 ${s.count} · 맞춘 ${if (s.acc >= 0 && s.hasModel) "${(s.acc * 100).toInt()}%" else "-"} · ${mb(s.bytes)}" +
                if (now) " · 지금 쓰는 중" else ""
            settings.addView(row(s.name, sub, if (now) "사용 중" else "꺼내기", now) {
                if (now) slotMenu(s) else {
                    if (busyMsg()) return@row
                    confirm("\"${s.name}\"을 꺼낼까요? 지금 AI와 데이터는 이걸로 바뀌어요 (먼저 저장하세요)", "꺼내기") {
                        val acc = Saves.load(this, s.id)
                        dropOldModel()
                        p.edit().putFloat("acc", acc).putString("cur", s.id).apply()
                        toast("\"${s.name}\" 꺼냈어요"); refresh()
                    }
                }
            }.apply { setOnLongClickListener { slotMenu(s); true } })
            settings.addView(line())
        }
        if (list.isNotEmpty()) settings.addView(label("길게 누르면 이름 바꾸기·덮어쓰기·삭제", 11f, SUB).apply { setPadding(0, dp(6), 0, 0) })
    }

    private fun slotMenu(s: Slot) {
        AlertDialog.Builder(this).setTitle(s.name)
            .setItems(arrayOf("이름 바꾸기", "지금 AI로 덮어쓰기", "삭제")) { _, w ->
                when (w) {
                    0 -> askName("이름 바꾸기", s.name) { n -> Saves.rename(this, s.id, n); refresh() }
                    1 -> { if (!busyMsg()) confirm("\"${s.name}\"을 지금 AI와 데이터로 덮어쓸까요?", "덮어쓰기") {
                        Saves.overwrite(this, s.id, p.getFloat("acc", -1f)); p.edit().putString("cur", s.id).apply(); refresh() } }
                    else -> confirm("\"${s.name}\"을 삭제할까요?") {
                        Saves.delete(this, s.id); if (p.getString("cur", null) == s.id) p.edit().remove("cur").apply(); refresh() }
                }
            }.setNegativeButton("닫기", null).show()
    }

    private fun askName(title: String, init: String, f: (String) -> Unit) {
        if (title == "새로 저장" && busyMsg()) return
        if (title == "새로 저장" && !Data.modelFile(this).exists() && Data.count(this) == 0) { toast("저장할 AI나 데이터가 없어요"); return }
        val ed = android.widget.EditText(this).apply {
            setText(init); setSelection(init.length); hint = "이름 (예: 낚시 AI)"; setSingleLine()
            filters = arrayOf(android.text.InputFilter.LengthFilter(30))
        }
        val wrap = LinearLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(ed, LinearLayout.LayoutParams(-1, -2)) }
        AlertDialog.Builder(this).setTitle(title).setView(wrap)
            .setPositiveButton("확인") { _, _ ->
                val n = ed.text.toString().trim()
                if (n.isEmpty()) toast("이름을 적어 주세요") else f(n)
            }.setNegativeButton("취소", null).show()
    }

    private fun refreshStats() {
        stats.removeAllViews()
        fun stat(name: String, v: String, mark: Boolean, first: Boolean) {
            if (!first) stats.addView(View(this).apply { setBackgroundColor(INK); layoutParams = LinearLayout.LayoutParams(dp(1), -1) })
            stats.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(if (first) 0 else dp(12), dp(10), 0, dp(10))
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                addView(label(name, 11f, SUB))
                addView(label(if (mark) " $v " else v, 20f, INK, mono = true).apply { if (mark) setBackgroundColor(YEL) })
            })
        }
        val has = Data.modelFile(this).exists()
        val pr = when { training -> progress; has -> 1.0; else -> 0.0 }
        val acc = p.getFloat("acc", -1f)
        stat("모은 데이터", "${Data.count(this)}", true, true)
        stat("학습", if (training || has) "${(pr * 100).toInt()}%" else "-", false, false)
        stat("맞춘 비율", if (acc >= 0 && has) "${(acc * 100).toInt()}%" else "-", false, false)
        barFill.layoutParams = LinearLayout.LayoutParams(0, -1, pr.toFloat().coerceIn(0f, 1f))
        barRest.layoutParams = LinearLayout.LayoutParams(0, -1, (1 - pr).toFloat().coerceIn(0f, 1f))
        mainBtn.text = when (mode) { 0 -> "녹화 시작"; 1 -> if (training) "학습 중지" else "학습 시작"; else -> "실행 시작" }
        mainBtn.background = if (mode == 1 && training) box(INK, 2, 4) else box(YEL, 2, 4)
        mainBtn.setTextColor(if (mode == 1 && training) Color.WHITE else INK)
    }

    private fun row(title: String, sub: String, btn: String, on: Boolean, f: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(10), 0, dp(10))
        addView(LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            addView(label(title, 15f, INK, true))
            addView(label(sub, 12f, SUB))
        })
        addView(label(btn, 13f, INK, true).apply {
            gravity = Gravity.CENTER; minWidth = dp(56)
            layoutParams = LinearLayout.LayoutParams(-2, dp(44)).apply { leftMargin = dp(12) }
            setPadding(dp(8), 0, dp(8), 0)
            background = box(if (on) YEL else BG, if (on) 2 else 1)
            setOnClickListener { f() }
        })
    }

    private fun step(n: Int, title: String, sub: String?, done: Boolean, f: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(11), 0, dp(11))
            addView(label("$n.", 14f, INK, mono = true).apply { layoutParams = LinearLayout.LayoutParams(dp(26), -2) })
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                addView(label(title, 15f, INK, true))
                if (sub != null) addView(label(sub, 12f, SUB))
            })
            addView(label(if (done) "완료" else "남음", 12f, if (done) SUB else INK, !done))
        })
        addView(line())
        setOnClickListener { f() }
    }

    private fun confirm(msg: String, ok: String = "지우기", f: () -> Unit) {
        AlertDialog.Builder(this).setMessage(msg).setPositiveButton(ok) { _, _ -> f() }.setNegativeButton("취소", null).show()
    }

    private fun onMain() {
        when (mode) {
            1 -> if (training) stopReq = true else startTraining()
            else -> {
                if (ImitService.alive) { toast("이미 켜져 있어요. 패널의 × 로 끈 뒤 다시 시작하세요"); return }
                if (training) { toast("학습이 끝난 뒤에 시작하세요"); return }
                if (mode == 2 && !Data.modelFile(this).exists()) { toast("먼저 학습하세요"); return }
                if (!Settings.canDrawOverlays(this)) { toast("1단계: 다른 앱 위에 표시를 먼저 허용하세요"); return }
                val shz = mode == 0 && p.getInt("recMode", 0) == 2
                if (!shz && TouchService.inst == null) { toast("2단계: 접근성 서비스를 먼저 켜세요"); return }
                if (shz && shizukuState() != 2) { toast("4단계: Shizuku를 먼저 연결하세요"); return }
                @Suppress("DEPRECATION")
                startActivityForResult(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent(), REQ_CAP)
            }
        }
        refreshStats()
    }

    private fun startTraining() {
        if (ImitService.alive) { toast("녹화·실행 패널을 끈 뒤에 학습하세요"); return }
        val data = Data.loadAll(this)
        val fb = if (p.getBoolean("rlhf", false)) Data.loadFb(this) else emptyList()
        val acts = data.count { it.act != 0 }
        if (data.size < 20 || acts < 5) { toast("데이터가 부족해요 (장면 20개, 탭·드래그 5개 이상)"); return }
        training = true; stopReq = false; progress = 0.0
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val app = applicationContext
        Thread {
            val net = Net()
            val epochs = (4000 / data.size).coerceIn(5, 15)
            val acc = Trainer.train(net, data, epochs, { progress = it }, { stopReq }, fb)
            if (!stopReq) {
                net.save(Data.modelFile(app))
                app.getSharedPreferences("cfg", MODE_PRIVATE).edit().putFloat("acc", acc.toFloat()).apply()
            }
            val stopped = stopReq
            training = false
            ui.post {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                toast(if (stopped) "학습을 멈췄어요 (저장 안 함)" else "학습 완료: 맞춘 비율 ${(acc * 100).toInt()}%")
                refresh()
            }
        }.apply { priority = Thread.MAX_PRIORITY }.start()
        refreshStats()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (req != REQ_CAP || res != RESULT_OK || data == null) return
        startForegroundService(Intent(this, ImitService::class.java).putExtra("code", res).putExtra("data", data).putExtra("mode", mode))
        moveTaskToBack(true)
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_SHORT).show()
}
