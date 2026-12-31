package com.example.yumoflatimagemanager.secure

import android.content.Context
import com.example.yumoflatimagemanager.media.LocalAlbumKey
import com.example.yumoflatimagemanager.media.LocalFileVersion
import com.example.yumoflatimagemanager.media.isAlbumLeaf
import com.example.yumoflatimagemanager.sync.media.CloudTagLinker
import org.json.JSONArray
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

/** 仅在两处同卷兄弟目录间操作，不递归、不覆盖、不做复制后删除的降级。 */
internal class DirectMediaTransfer(
    private val context: Context,
    private val location: SecureLocations.Location,
    private val current: () -> Boolean,
    private val progress: (Int, Int) -> Unit,
) {
    private val locations = SecureLocations(context)
    private val public = location.original
    private val hidden = location.hidden
    private val id = LocalAlbumKey.idFor(public)
    private val journal = "moving:${public.path}"
    private val times = SecureMediaTimes(location)
    private val links by lazy { CloudTagLinker.AlbumRelocation(context, id) }
    private val touched = linkedSetOf<String>()
    var renamed = 0
        private set

    fun run(hide: Boolean, incomingOnly: Boolean = false) {
        try {
            recover()
            if (!current()) return
            if (hide) hide(incomingOnly) else restore()
        } finally {
            if (touched.isNotEmpty()) SecureModeManager.refreshPaths(context, public, touched.toList())
        }
    }

    private fun hide(incomingOnly: Boolean) {
        if (hidden.occupied()) requireSafe(location.ready(), "隐藏目录归属不明")
        if (!public.occupied()) {
            requireSafe(location.ready(), "找不到原目录和私密目录")
            return
        }
        requireSafe(public.realDirectory() && !File(public, ".nomedia").occupied(), "目录已由其他应用隐藏")
        val entries = public.listFiles() ?: throw IOException("无法读取本层文件")
        val originals = entries.filter { if (!current()) return else DirectMedia.eligible(it) }
        if (originals.isEmpty()) return
        val ready = stable(originals, incomingOnly)
        if (!current()) return
        val canRename = !incomingOnly && locations.managed(public) && !hidden.occupied() &&
            ready.size == entries.size
        val metadata = times.capture(context, public)
        if (!current()) return
        if (canRename) {
            // 目录变更前再次核对直接成员，避免把新建的子相册一同改名。
            val latest = public.listFiles() ?: throw IOException("无法复核目录")
            if (latest.size == entries.size && latest.all { file ->
                    if (!current()) return
                    ready[file]?.let { it == LocalFileVersion.read(file) } == true
                }) {
                if (!moveDirectory(true, originals.map { it.name })) return
                times.merge(metadata, originals.associate { it.name to it.name })
                return
            }
        }
        if ((entries.size != originals.size || incomingOnly) && locations.managed(public)) locations.disown(public)
        if (ready.isNotEmpty()) {
            locations.ensureHidden(public)
            transfer(ready, true, metadata)
        }
        requireSafe(ready.size == originals.size, "有照片尚未写完，稍后重试")
    }

    private fun restore() {
        if (!hidden.occupied()) {
            requireSafe(public.realDirectory(), "相册位置不可用")
            locations.release(location)
            return
        }
        requireSafe(location.ready(), "隐藏位置归属不明，已保留原件")
        requireSafe(!public.occupied() || public.realDirectory(), "原目录已被占用")
        requireSafe(!File(public, ".nomedia").occupied() && public.parentFile?.let { !File(it, ".nomedia").exists() } == true,
            "原位置仍由其他应用隐藏")
        val all = hidden.listFiles() ?: throw IOException("无法读取私密目录")
        val media = all.filter { if (!current()) return else DirectMedia.eligible(it) }
        if (!public.occupied() && locations.managed(public) && all.all { DirectMedia.eligible(it) || ownMarker(it) }) {
            if (current()) moveDirectory(false, media.map { it.name })
            return
        }
        if (!public.occupied()) {
            requireSafe(public.mkdir(), "无法恢复原目录")
        } else if (locations.managed(public)) locations.disown(public)
        transfer(media.associateWith { if (!current()) return else LocalFileVersion.read(it) }, false, emptyMap())
        if (!current()) return
        // 遇到额外内容连目录标记也保留。绝对不递归删除、不清空未知文件。
        val remaining = hidden.listFiles() ?: throw IOException("无法核对恢复结果")
        if (remaining.all(::ownMarker)) {
            requireSafe(location.ready(), "目录归属已变化，保留标记")
            clearMarkers(hidden)
            requireSafe(hidden.realDirectory() && hidden.delete(), "目录内容发生变化，未清理目录")
            locations.release(location)
        } else {
            requireSafe(remaining.none(DirectMedia::eligible), "仍有私密文件待恢复")
        }
    }

    private fun ownMarker(file: File): Boolean = when (file) {
        location.marker, location.nomedia -> Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS) && file.length() == 0L
        times.file -> Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS)
        else -> false
    }

    private fun clearMarkers(dir: File) {
        for (name in listOf(times.file.name, location.nomedia.name, location.marker.name)) {
            val f = File(dir, name)
            if (!f.occupied()) continue
            requireSafe(Files.isRegularFile(f.toPath(), NOFOLLOW_LINKS) &&
                (name == times.file.name || f.length() == 0L) && f.delete(), "无法移除本应用的标记")
        }
    }

    private fun moveDirectory(hide: Boolean, names: List<String>): Boolean {
        val from = if (hide) public else hidden
        val to = if (hide) hidden else public
        // 归属标记随目录移动，崩溃恢复时不靠目录名推断移动是否发生。
        record(if (hide) "hide" else "restore")
        val marker = File(from, location.marker.name)
        if (hide) requireSafe(marker.createNewFile(), "无法登记原目录")
        // 日志落盘期间外部软件也可能写入。改名前最后一次核对，遇到变化不带走整棵目录。
        val expected = names.toHashSet()
        val valid = current() && from.realDirectory() && (hide || location.ready()) &&
            from.listFiles()?.all { file ->
                when {
                    file == marker -> Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS) && file.length() == 0L
                    !hide && ownMarker(file) -> true
                    else -> expected.remove(file.name) && DirectMedia.eligible(file)
                }
            } == true && expected.isEmpty() && marker.isFile
        if (!valid || !current()) {
            recover()
            if (!current()) return false
            locations.disown(public)
            throw IOException("本层内容发生变化，已停止整目录改名，请重试")
        }
        requireSafe(!to.occupied(), "目标目录被占用")
        Files.move(from.toPath(), to.toPath())
        if (hide) location.initialize() else clearMarkers(public)
        touched.addAll(names)
        relocate(from, to, emptyMap())
        if (!hide) locations.release(location)
        progress(names.size, names.size)
        return true
    }

    private fun transfer(files: Map<File, LocalFileVersion>, hide: Boolean, metadata: Map<String, Triple<Long, Long, Long>>) {
        val from = if (hide) public else hidden
        val to = if (hide) hidden else public
        var count = 0
        var nextProgress = System.nanoTime() + 250_000_000L
        val reserved = hashSetOf<String>()
        for (batch in files.keys.chunked(128)) {
            if (!current()) break
            val plan = linkedMapOf<String, String>()
            for (file in batch) {
                if (!current()) return
                requireSafe(isAlbumLeaf(file.name), "文件名不符合本层操作要求")
                var target = File(to, file.name)
                if (target.occupied() || target.name in reserved) {
                    requireSafe(hide, "原位置已有文件，未覆盖，保留双方")
                    var index = 1
                    do {
                        val name = "${file.nameWithoutExtension} (${index++}).${file.extension}"
                        requireSafe(index <= 10000 && name.toByteArray().size <= 255, "无法分配不冲突的文件名")
                        target = File(to, name)
                    } while (target.occupied() || target.name in reserved || File(from, target.name).occupied())
                }
                reserved.add(target.name)
                plan[file.name] = target.name
            }
            record(if (hide) "in" else "out", plan)
            val moved = linkedMapOf<String, String>()
            try {
                for ((old, name) in plan) {
                    if (!current()) break
                    val src = File(from, old)
                    val dst = File(to, name)
                    requireSafe(files[src] == LocalFileVersion.read(src) && from.realDirectory() && to.realDirectory() && !dst.occupied(),
                        "文件已变更，保留两边内容")
                    Files.move(src.toPath(), dst.toPath())
                    moved[old] = name
                    touched.add(if (hide) old else name)
                    if (old != name) renamed++
                    count++
                    if (System.nanoTime() >= nextProgress && count < files.size) {
                        progress(count, files.size)
                        nextProgress = System.nanoTime() + 250_000_000L
                    }
                }
            } finally {
                if (hide) times.merge(metadata, moved)
                relocate(from, to, moved, directory = false)
            }
            progress(count, files.size)
        }
    }

    private fun record(action: String, plan: Map<String, String> = emptyMap()) {
        val data = JSONArray().put(action)
        plan.forEach { (from, to) -> data.put(from).put(to) }
        requireSafe(locations.prefs.edit().putString(journal, data.toString()).commit(), "无法保存切换进度")
    }

    private fun relocate(from: File, to: File, moved: Map<String, String>, directory: Boolean = true) {
        if (directory || moved.isNotEmpty()) links.relocate(from, to, moved)
        requireSafe(locations.prefs.edit().remove(journal).commit(), "无法保存切换结果")
    }

    private fun recover() {
        val pending = locations.prefs.getString(journal, null)?.let(::JSONArray) ?: return
        val action = pending.getString(0)
        val hide = action == "in" || action == "hide"
        val from = if (hide) public else hidden
        val to = if (hide) hidden else public
        if (action == "hide" || action == "restore") {
            if (File(from, location.marker.name).isFile || hide && from.realDirectory() && !to.occupied()) {
                val marker = File(public, location.marker.name)
                if (hide && marker.occupied()) requireSafe(marker.length() == 0L && marker.delete(), "无法撤销登记")
                requireSafe(locations.prefs.edit().remove(journal).commit(), "无法保存进度")
            } else {
                requireSafe(to.realDirectory() && (File(to, location.marker.name).isFile ||
                    !hide && !from.occupied() && !File(to, ".nomedia").exists()), "目录状态不明")
                if (hide) location.initialize() else clearMarkers(to)
                to.listFiles()?.filter(DirectMedia::eligible)?.mapTo(touched) { it.name }
                relocate(from, to, emptyMap())
            }
            return
        }
        requireSafe((action == "in" || action == "out") && pending.length() % 2 == 1 &&
            location.ready() && public.realDirectory(), "中断记录或相册位置异常，已暂停恢复")
        val moved = linkedMapOf<String, String>()
        for (i in 1 until pending.length() step 2) {
            val old = pending.getString(i)
            val name = pending.getString(i + 1)
            requireSafe(isAlbumLeaf(old) && isAlbumLeaf(name), "中断记录不是本层文件")
            val source = File(from, old)
            val destination = File(to, name)
            val arrived = !source.occupied() && DirectMedia.eligible(destination)
            requireSafe(arrived || (!destination.occupied() && DirectMedia.eligible(source)), "恢复时文件归属不明")
            if (arrived) {
                moved[old] = name
                touched.add(if (hide) old else name)
            }
        }
        relocate(from, to, moved, directory = false)
    }

    // 全册只等一次。外部应用在排队期间替换或继续写入时，落位前还要再核对一次。
    private fun stable(files: List<File>, incomingOnly: Boolean): Map<File, LocalFileVersion> {
        val snapshots = linkedMapOf<File, LocalFileVersion>()
        for (file in files) {
            if (!current()) return emptyMap()
            // 尚未写完或已被移除的一项不应拖住同一层其他已完成的文件。
            try { snapshots[file] = LocalFileVersion.read(file) } catch (_: IOException) { continue }
        }
        val recent = System.currentTimeMillis() - 1500
        if (incomingOnly || snapshots.values.any { it.modifiedMillis >= recent }) Thread.sleep(150)
        return snapshots.filter { (file, before) ->
            if (!current()) return emptyMap()
            (!incomingOnly && before.modifiedMillis < recent) || before == LocalFileVersion.read(file)
        }
    }
}
