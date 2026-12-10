package com.example.imitate

import android.content.Context
import java.io.File

/** 저장한 AI: 이름 + 배운 AI + 모은 데이터 + 맞춘 비율 */
class Slot(val id: String, val name: String, val count: Int, val acc: Float, val hasModel: Boolean, val bytes: Long)

object Saves {
    private fun root(c: Context) = File(c.filesDir, "saves").apply { mkdirs() }
    private fun dir(c: Context, id: String) = File(root(c), id)
    private const val REC = 3 + S * S

    fun list(c: Context): List<Slot> = (root(c).listFiles() ?: arrayOf()).filter { it.isDirectory }
        .sortedByDescending { it.name }
        .map { d ->
            val samples = File(d, "samples.bin")
            Slot(d.name,
                File(d, "name.txt").takeIf { it.exists() }?.readText() ?: d.name,
                (samples.length() / REC).toInt(),
                File(d, "acc.txt").takeIf { it.exists() }?.readText()?.toFloatOrNull() ?: -1f,
                Net.fileOk(File(d, "model.bin")),
                d.listFiles()?.sumOf { it.length() } ?: 0L)
        }

    /** 지금 AI와 데이터를 이 이름으로 새로 저장 */
    fun save(c: Context, name: String, acc: Float): String {
        val id = System.currentTimeMillis().toString()
        val d = dir(c, id).apply { mkdirs() }
        synchronized(Data) {
            Data.modelFile(c).takeIf { it.exists() }?.copyTo(File(d, "model.bin"), true)
            Data.file(c).takeIf { it.exists() }?.copyTo(File(d, "samples.bin"), true)
            Data.fbFile(c).takeIf { it.exists() }?.copyTo(File(d, "feedback.bin"), true)
        }
        File(d, "acc.txt").writeText(acc.toString())
        File(d, "name.txt").writeText(name)
        return id
    }

    /** 저장한 걸 지금 AI·데이터로 꺼내 쓰기 (맞춘 비율 반환) */
    fun load(c: Context, id: String): Float {
        val d = dir(c, id)
        synchronized(Data) {
            val m = File(d, "model.bin"); val s = File(d, "samples.bin")
            if (m.exists()) m.copyTo(Data.modelFile(c), true) else Data.modelFile(c).delete()
            if (s.exists()) s.copyTo(Data.file(c), true) else Data.file(c).delete()
            val fb = File(d, "feedback.bin")
            if (fb.exists()) fb.copyTo(Data.fbFile(c), true) else Data.fbFile(c).delete()
        }
        return File(d, "acc.txt").takeIf { it.exists() }?.readText()?.toFloatOrNull() ?: -1f
    }

    /** 지금 상태로 덮어쓰기 (이름 유지) */
    fun overwrite(c: Context, id: String, acc: Float) {
        val d = dir(c, id)
        synchronized(Data) {
            val m = Data.modelFile(c); val s = Data.file(c)
            if (m.exists()) m.copyTo(File(d, "model.bin"), true) else File(d, "model.bin").delete()
            if (s.exists()) s.copyTo(File(d, "samples.bin"), true) else File(d, "samples.bin").delete()
            val fb = Data.fbFile(c)
            if (fb.exists()) fb.copyTo(File(d, "feedback.bin"), true) else File(d, "feedback.bin").delete()
        }
        File(d, "acc.txt").writeText(acc.toString())
    }

    fun rename(c: Context, id: String, name: String) = File(dir(c, id), "name.txt").writeText(name)
    fun delete(c: Context, id: String) = dir(c, id).deleteRecursively()
}
