package com.sahl.pdf

import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Environment
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.SecureRandom
import java.util.concurrent.Executors
import kotlin.math.min

/**
 * Lightweight local HTTP server for Wi-Fi Transfer Pro with a 6-digit PIN:
 * - Streaming multipart upload directly to temp files on disk (O(1) RAM, safe for large PDFs)
 * - Browse & download PDFs from the device library back to a PC/phone
 */
class WifiTransfer(
    private val context: Context,
    private val onReceived: (File, String) -> Unit,
) {
    val code: String = (100000 + SecureRandom().nextInt(900000)).toString()
    private var server: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool()
    @Volatile private var running = false

    val url: String
        get() {
            val port = server?.localPort ?: 8090
            return "http://${localIp()}:$port"
        }

    fun start(): Boolean {
        return try {
            val ss = try { ServerSocket(8090) } catch (_: Exception) { ServerSocket(0) }
            server = ss
            running = true
            Thread({
                while (running) {
                    try {
                        val s = ss.accept()
                        pool.execute { handle(s) }
                    } catch (_: Exception) {
                        if (!running) break
                    }
                }
            }, "sahl-wifi-transfer").start()
            true
        } catch (_: Exception) {
            false
        }
    }

    fun stop() {
        running = false
        runCatching { server?.close() }
        server = null
        pool.shutdownNow()
    }

    private fun handle(socket: Socket) {
        socket.use { s ->
            s.soTimeout = 120_000
            val inp = BufferedInputStream(s.getInputStream(), 32768)
            val requestLine = readLine(inp) ?: return
            val parts = requestLine.split(' ')
            if (parts.size < 2) return
            val method = parts[0]
            val rawTarget = parts[1]
            val path = rawTarget.substringBefore('?')
            val query = parseQuery(rawTarget.substringAfter('?', ""))

            val headers = HashMap<String, String>()
            while (true) {
                val line = readLine(inp) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
            }

            if (method == "GET" && (path == "/" || path == "/index.html")) {
                respond(s, "200 OK", "text/html; charset=utf-8", htmlPage().toByteArray(Charsets.UTF_8))
                return
            }

            if (method == "GET" && path == "/api/files") {
                if (query["code"] != code) {
                    respond(s, "403 Forbidden", "text/plain; charset=utf-8", "Wrong code / الرمز غير صحيح".toByteArray())
                    return
                }
                val arr = JSONArray()
                for (item in listDownloadable()) {
                    arr.put(JSONObject().apply {
                        put("id", item.id)
                        put("name", item.name)
                        put("size", item.size)
                    })
                }
                respond(s, "200 OK", "application/json; charset=utf-8", arr.toString().toByteArray(Charsets.UTF_8))
                return
            }

            if (method == "GET" && path == "/download") {
                if (query["code"] != code) {
                    respond(s, "403 Forbidden", "text/plain; charset=utf-8", "Wrong code / الرمز غير صحيح".toByteArray())
                    return
                }
                val reqId = query["id"]
                val items = listDownloadable()
                val item = items.firstOrNull { it.id == reqId }
                    ?: reqId?.toIntOrNull()?.let { idx -> if (idx in items.indices) items[idx] else null }
                if (item == null) {
                    respond(s, "404 Not Found", "text/plain; charset=utf-8", "Not found".toByteArray())
                    return
                }
                streamDownload(s, item)
                return
            }

            if (method == "POST" && path == "/upload") {
                val ct = headers["content-type"].orEmpty()
                val len = headers["content-length"]?.toLongOrNull() ?: -1L
                val boundary = ct.substringAfter("boundary=", "").trim().trim('"')
                if (boundary.isEmpty() || len <= 0 || len > 512L * 1024 * 1024) {
                    respond(s, "400 Bad Request", "text/plain; charset=utf-8", "Bad request".toByteArray())
                    return
                }
                val parsed = parseMultipartStream(inp, len, boundary, context.cacheDir)
                val result = commitParsedUpload(parsed)
                when (result) {
                    -1 -> respond(s, "403 Forbidden", "text/plain; charset=utf-8", "Wrong code / الرمز غير صحيح".toByteArray())
                    0 -> respond(s, "400 Bad Request", "text/plain; charset=utf-8", "No PDF selected / لم يتم اختيار ملف PDF".toByteArray())
                    else -> respond(s, "200 OK", "text/plain; charset=utf-8", "Sent $result PDF(s) / تم إرسال $result ملف".toByteArray())
                }
                return
            }

            respond(s, "404 Not Found", "text/plain; charset=utf-8", "Not found".toByteArray())
        }
    }

    private data class DownloadItem(val id: String, val name: String, val size: Long, val file: File?, val uri: Uri?)

    private fun stableId(name: String, size: Long): String {
        val digest = java.security.MessageDigest.getInstance("SHA-1").digest("$name|$size".toByteArray(Charsets.UTF_8))
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }

    private fun listDownloadable(): List<DownloadItem> {
        val out = ArrayList<DownloadItem>()
        val seenNames = HashSet<String>()
        for (b in Library.all(context)) {
            val u = Uri.parse(b.uri)
            val f = if (u.scheme == "file") File(u.path ?: "") else null
            if (f != null && !f.exists()) continue
            val sz = if (f != null) f.length() else b.size
            if (seenNames.add(b.name)) {
                out += DownloadItem(stableId(b.name, sz), b.name, sz, f, u)
            }
        }
        val dir = targetDir()
        dir.listFiles()?.filter { it.isFile && it.name.lowercase().endsWith(".pdf") }
            ?.sortedByDescending { it.lastModified() }
            ?.forEach { f ->
                if (seenNames.add(f.name)) {
                    out += DownloadItem(stableId(f.name, f.length()), f.name, f.length(), f, Uri.fromFile(f))
                }
            }
        return out
    }

    private fun streamDownload(s: Socket, item: DownloadItem) {
        val ins: InputStream? = try {
            when {
                item.file != null -> FileInputStream(item.file)
                item.uri != null -> context.contentResolver.openInputStream(item.uri)
                else -> null
            }
        } catch (_: Throwable) { null }
        if (ins == null) {
            respond(s, "404 Not Found", "text/plain; charset=utf-8", "Not found".toByteArray())
            return
        }
        ins.use { src ->
            val lenLine = if (item.size > 0L) "Content-Length: ${item.size}\r\n" else ""
            val hdr = "HTTP/1.1 200 OK\r\nContent-Type: application/pdf\r\n" +
                "Content-Disposition: ${contentDisposition(item.name)}\r\n" +
                lenLine + "Connection: close\r\n\r\n"
            val os = s.getOutputStream()
            os.write(hdr.toByteArray(Charsets.ISO_8859_1))
            val buf = ByteArray(32768)
            while (true) {
                val r = src.read(buf)
                if (r <= 0) break
                os.write(buf, 0, r)
            }
            os.flush()
        }
    }

    private fun commitParsedUpload(parsed: ParsedMultipart): Int {
        val givenCode = parsed.fields["code"].orEmpty().trim()
        if (givenCode != code) {
            for ((_, tmp) in parsed.files) runCatching { tmp.delete() }
            return -1
        }
        if (parsed.files.isEmpty()) return 0

        val dir = targetDir()
        var saved = 0
        for ((rawName, tmpFile) in parsed.files) {
            try {
                if (!tmpFile.exists() || tmpFile.length() <= 0L) continue
                val clean = rawName.substringAfterLast('/').substringAfterLast('\\')
                    .replace(Regex("""[^\w.\-\u0600-\u06FF ]+"""), "_").trim().ifBlank { "book.pdf" }
                val finalName = if (clean.lowercase().endsWith(".pdf")) clean else "$clean.pdf"
                val out = uniqueFile(dir, finalName)
                if (!tmpFile.renameTo(out)) {
                    FileInputStream(tmpFile).use { src ->
                        FileOutputStream(out).use { dst -> src.copyTo(dst, 32768) }
                    }
                    tmpFile.delete()
                }
                MediaScannerConnection.scanFile(context, arrayOf(out.absolutePath), arrayOf("application/pdf"), null)
                val uri = Uri.fromFile(out)
                val key = Library.keyFor(uri, out.name, out.length())
                Library.upsert(context, Book(key, uri.toString(), out.name, out.length(), 0, 0, System.currentTimeMillis()))
                onReceived(out, out.name)
                saved++
            } finally {
                if (tmpFile.exists()) runCatching { tmpFile.delete() }
            }
        }
        return saved
    }

    private fun targetDir(): File {
        val pub = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val sahlDir = File(pub, "Sahl PDF")
        if (sahlDir.mkdirs() || (sahlDir.isDirectory && sahlDir.canWrite())) return sahlDir
        return File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir, "Sahl PDF").apply { mkdirs() }
    }

    private fun uniqueFile(dir: File, name: String): File {
        var f = File(dir, name)
        if (!f.exists()) return f
        val base = name.removeSuffix(".pdf").removeSuffix(".PDF")
        var idx = 2
        while (f.exists()) {
            f = File(dir, "$base ($idx).pdf")
            idx++
        }
        return f
    }

    private fun respond(s: Socket, status: String, contentType: String, body: ByteArray) {
        val hdr = "HTTP/1.1 $status\r\nContent-Type: $contentType\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
        val os = s.getOutputStream()
        os.write(hdr.toByteArray(Charsets.ISO_8859_1))
        os.write(body)
        os.flush()
    }

    private fun readLine(inp: InputStream): String? {
        val buf = ByteArrayOutputStream()
        while (true) {
            val b = inp.read()
            if (b == -1) return if (buf.size() == 0) null else buf.toString("UTF-8")
            if (b == '\n'.code) break
            if (b != '\r'.code) buf.write(b)
        }
        return buf.toString("UTF-8")
    }

    private fun parseQuery(qs: String): Map<String, String> {
        if (qs.isBlank()) return emptyMap()
        val map = HashMap<String, String>()
        for (pair in qs.split('&')) {
            val eq = pair.indexOf('=')
            if (eq > 0) {
                val k = runCatching { URLDecoder.decode(pair.substring(0, eq), "UTF-8") }.getOrDefault("")
                val v = runCatching { URLDecoder.decode(pair.substring(eq + 1), "UTF-8") }.getOrDefault("")
                if (k.isNotEmpty()) map[k] = v
            }
        }
        return map
    }

    private fun localIp(): String {
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces()
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback || !isLanInterfaceName(iface.name)) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val a = addrs.nextElement()
                    if (a is Inet4Address && !a.isLoopbackAddress && a.isSiteLocalAddress) {
                        return a.hostAddress ?: continue
                    }
                }
            }
        } catch (_: Exception) { }
        return "127.0.0.1"
    }

    private fun htmlPage() = """<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>Sahl PDF · سهل PDF</title>
<style>
body{font-family:system-ui,-apple-system,sans-serif;background:#0b110f;color:#fff;margin:0;padding:20px;display:flex;flex-direction:column;align-items:center;gap:16px}
.card{max-width:480px;width:100%;background:#131c19;border-radius:20px;padding:22px;box-sizing:border-box;border:1px solid #22302b}
h1{margin:0 0 6px;font-size:22px;color:#f5c84c}
h2{margin:0 0 8px;font-size:17px;color:#f5c84c}
p{color:#9aa3ab;font-size:14px;margin:0 0 12px}
label{display:block;font-size:13.5px;margin:12px 0 6px;color:#d6e0dc}
input[type=text],input[type=search]{width:100%;box-sizing:border-box;padding:12px;border-radius:12px;border:1px solid #2b3035;background:#0b110f;color:#fff;font-size:15px}
.drop{border:2px dashed #2d423a;border-radius:14px;padding:18px;text-align:center;cursor:pointer;background:#0e1613;transition:.15s}
.drop.over{border-color:#f5c84c;background:#162620}
.drop small{display:block;color:#9aa3ab;margin-top:6px;font-size:12.5px}
.bar{height:8px;background:#1d2b26;border-radius:6px;overflow:hidden;margin-top:12px;display:none}
.bar>div{height:100%;width:0%;background:linear-gradient(90deg,#0e6b4e,#f5c84c);transition:width .1s}
button{width:100%;margin-top:14px;padding:13px;border:0;border-radius:14px;background:#0e6b4e;color:#fff;font-size:15.5px;font-weight:700;cursor:pointer}
button.sec{background:#1b2823;border:1px solid #2d423a}
#st{margin-top:12px;font-size:14px;color:#f5c84c;min-height:20px}
.file-row{display:flex;justify-content:space-between;align-items:center;padding:10px 12px;margin-top:8px;background:#0b110f;border-radius:12px;border:1px solid #22302b;gap:10px}
.file-meta{flex:1;min-width:0}
.file-name{font-size:14px;word-break:break-word;display:block}
.file-sz{font-size:12px;color:#8fa19a}
.dl-btn{background:#0e6b4e;color:#fff;text-decoration:none;padding:7px 12px;border-radius:10px;font-size:13px;font-weight:700;white-space:nowrap}
</style>
</head>
<body>
<div class="card">
<h1>Sahl PDF · سهل PDF</h1>
<p>Send PDFs to this device / أرسل ملفات PDF إلى هذا الجهاز</p>
<form id="f">
<label>6-digit code / الرمز المكون من 6 أرقام</label>
<input type="text" id="pin" name="code" inputmode="numeric" maxlength="6" required placeholder="000000">
<label>PDF files / ملفات PDF</label>
<div class="drop" id="drop">
  <strong>Drop PDFs here or click to choose / اسحب ملفات PDF هنا أو انقر للاختيار</strong>
  <small id="picked">No file selected / لم يتم اختيار ملف</small>
  <input type="file" id="fileIn" name="pdf" accept="application/pdf,.pdf" multiple style="display:none">
</div>
<div class="bar" id="progWrap"><div id="prog"></div></div>
<button type="submit">Send / إرسال</button>
</form>
<div id="st"></div>
</div>
<div class="card">
<h2>Device Library / مكتبة الجهاز</h2>
<p>Browse and download PDFs from this device / تصفح وحمّل الملفات من هذا الجهاز</p>
<input type="search" id="filter" placeholder="Filter files… / تصفية الملفات…" style="margin-bottom:8px;display:none">
<button type="button" class="sec" id="loadBtn">Load Files / عرض الملفات</button>
<div id="files"></div>
</div>
<script>
const pinInput = document.getElementById('pin');
const fileIn = document.getElementById('fileIn');
const drop = document.getElementById('drop');
const picked = document.getElementById('picked');
const progWrap = document.getElementById('progWrap');
const prog = document.getElementById('prog');
const filterIn = document.getElementById('filter');
let allFiles = [];

const qCode = new URLSearchParams(location.search).get('code');
if (qCode) pinInput.value = qCode;

function fmtSize(b) {
  if (!b || b <= 0) return '';
  if (b < 1024) return b + ' B';
  if (b < 1048576) return (b / 1024).toFixed(1) + ' KB';
  return (b / 1048576).toFixed(1) + ' MB';
}
function showPicked() {
  const n = fileIn.files.length;
  picked.textContent = n ? Array.from(fileIn.files).map(f => f.name).join(', ') : 'No file selected / لم يتم اختيار ملف';
}
drop.onclick = () => fileIn.click();
fileIn.onchange = showPicked;
drop.ondragover = (e) => { e.preventDefault(); drop.classList.add('over'); };
drop.ondragleave = () => drop.classList.remove('over');
drop.ondrop = (e) => {
  e.preventDefault(); drop.classList.remove('over');
  if (e.dataTransfer.files && e.dataTransfer.files.length) { fileIn.files = e.dataTransfer.files; showPicked(); }
};

document.getElementById('f').onsubmit = (e) => {
  e.preventDefault();
  const st = document.getElementById('st');
  if (!fileIn.files.length) { st.textContent = 'Select a PDF first / اختر ملف PDF أولاً'; return; }
  st.textContent = 'Sending… / جارٍ الإرسال…';
  progWrap.style.display = 'block';
  prog.style.width = '0%';
  const xhr = new XMLHttpRequest();
  xhr.open('POST', '/upload');
  xhr.upload.onprogress = (ev) => {
    if (ev.lengthComputable) prog.style.width = Math.round(ev.loaded * 100 / ev.total) + '%';
  };
  xhr.onload = () => {
    st.textContent = xhr.responseText;
    prog.style.width = xhr.status === 200 ? '100%' : '0%';
    if (xhr.status === 200) { fileIn.value = ''; showPicked(); loadFiles(); }
  };
  xhr.onerror = () => { st.textContent = 'Error / خطأ'; };
  xhr.send(new FormData(e.target));
};

function renderFiles() {
  const c = pinInput.value.trim();
  const q = filterIn.value.trim().toLowerCase();
  const box = document.getElementById('files');
  const shown = q ? allFiles.filter(f => f.name.toLowerCase().includes(q)) : allFiles;
  if (!shown.length) { box.textContent = 'No PDFs / لا توجد ملفات'; return; }
  box.innerHTML = '';
  for (const item of shown) {
    const row = document.createElement('div');
    row.className = 'file-row';
    const meta = document.createElement('div');
    meta.className = 'file-meta';
    const span = document.createElement('span');
    span.className = 'file-name';
    span.textContent = item.name;
    const sz = document.createElement('span');
    sz.className = 'file-sz';
    sz.textContent = fmtSize(item.size);
    meta.appendChild(span);
    if (sz.textContent) meta.appendChild(sz);
    const a = document.createElement('a');
    a.className = 'dl-btn';
    a.href = '/download?code=' + encodeURIComponent(c) + '&id=' + encodeURIComponent(item.id);
    a.textContent = 'Download / تحميل';
    row.appendChild(meta);
    row.appendChild(a);
    box.appendChild(row);
  }
}
filterIn.oninput = renderFiles;

async function loadFiles() {
  const c = pinInput.value.trim();
  const box = document.getElementById('files');
  if (!c) { box.textContent = 'Enter the 6-digit code above / أدخل الرمز أعلاه'; return; }
  box.textContent = 'Loading… / جارٍ التحميل…';
  try {
    const res = await fetch('/api/files?code=' + encodeURIComponent(c));
    if (!res.ok) { box.textContent = await res.text(); return; }
    allFiles = await res.json();
    filterIn.style.display = allFiles.length > 3 ? 'block' : 'none';
    renderFiles();
  } catch (err) { box.textContent = 'Error / خطأ: ' + err; }
}
document.getElementById('loadBtn').onclick = loadFiles;
if (qCode) loadFiles();
</script>
</body>
</html>"""

    internal data class ParsedMultipart(
        val fields: Map<String, String>,
        val files: List<Pair<String, File>>,
    )

    companion object {
        private val HEADER_END = "\r\n\r\n".toByteArray(Charsets.ISO_8859_1)

        /** Filters out cellular/VPN interfaces so LAN Wi-Fi/Ethernet IP is preferred. */
        internal fun isLanInterfaceName(name: String?): Boolean {
            val n = name?.lowercase().orEmpty()
            return !(n.startsWith("rmnet") ||
                n.startsWith("ccmni") ||
                n.startsWith("pdp") ||
                n.startsWith("tun") ||
                n.startsWith("ppp"))
        }

        /** Builds an RFC 5987 Content-Disposition header so Arabic/Unicode PDF filenames download intact. */
        internal fun contentDisposition(fileName: String): String {
            val ascii = fileName.map { ch ->
                if (ch.code in 0x20..0x7E && ch != '"' && ch != '\\' && ch != ';') ch else '_'
            }.joinToString("").trim().ifBlank { "document.pdf" }
            val utf8 = java.net.URLEncoder.encode(fileName, "UTF-8").replace("+", "%20")
            return "attachment; filename=\"$ascii\"; filename*=UTF-8''$utf8"
        }

        /**
         * Streams a `multipart/form-data` request body directly to temp files on disk using a
         * bounded 64 KB rolling buffer, avoiding whole-file RAM allocation.
         */
        internal fun parseMultipartStream(
            inp: InputStream,
            contentLength: Long,
            boundary: String,
            tempDir: File,
        ): ParsedMultipart {
            val fields = HashMap<String, String>()
            val files = ArrayList<Pair<String, File>>()
            val boundBytes = "--$boundary".toByteArray(Charsets.ISO_8859_1)
            val delimBytes = "\r\n--$boundary".toByteArray(Charsets.ISO_8859_1)

            val buf = ByteArray(65536)
            var pos = 0
            var len = 0
            var remaining = contentLength
            var eof = false

            fun compactAndFill(): Int {
                if (pos > 0) {
                    val avail = len - pos
                    if (avail > 0) System.arraycopy(buf, pos, buf, 0, avail)
                    len = avail
                    pos = 0
                }
                if (eof || remaining <= 0L || len >= buf.size) return 0
                var totalRead = 0
                while (len < buf.size && remaining > 0L) {
                    val want = min((buf.size - len).toLong(), remaining).toInt()
                    val r = inp.read(buf, len, want)
                    if (r <= 0) {
                        eof = true
                        break
                    }
                    len += r
                    remaining -= r
                    totalRead += r
                }
                return totalRead
            }

            fun indexOfInBuf(needle: ByteArray, from: Int): Int {
                if (needle.isEmpty()) return from
                val limit = len - needle.size
                var i = from
                while (i <= limit) {
                    var j = 0
                    while (j < needle.size && buf[i + j] == needle[j]) j++
                    if (j == needle.size) return i
                    i++
                }
                return -1
            }

            compactAndFill()
            // Find first boundary
            while (true) {
                val idx = indexOfInBuf(boundBytes, pos)
                if (idx >= 0) {
                    pos = idx + boundBytes.size
                    break
                }
                val keep = min(len - pos, boundBytes.size)
                if (len - pos > keep) pos = len - keep
                if (compactAndFill() == 0 && indexOfInBuf(boundBytes, pos) < 0) {
                    return ParsedMultipart(fields, files)
                }
            }

            while (true) {
                if (len - pos < 4) compactAndFill()
                if (pos + 2 <= len && buf[pos] == '-'.code.toByte() && buf[pos + 1] == '-'.code.toByte()) {
                    break
                }
                if (pos + 2 <= len && buf[pos] == '\r'.code.toByte() && buf[pos + 1] == '\n'.code.toByte()) {
                    pos += 2
                }
                // Read headers until \r\n\r\n
                var hdrEnd = indexOfInBuf(HEADER_END, pos)
                while (hdrEnd < 0) {
                    if (compactAndFill() == 0) break
                    hdrEnd = indexOfInBuf(HEADER_END, pos)
                }
                if (hdrEnd < 0) break

                val headerText = String(buf, pos, hdrEnd - pos, Charsets.UTF_8)
                pos = hdrEnd + HEADER_END.size

                val name = Regex("""name="([^"]+)"""").find(headerText)?.groupValues?.get(1) ?: ""
                val filename = Regex("""filename="([^"]*)"""").find(headerText)?.groupValues?.get(1)

                val isFile = !filename.isNullOrBlank()
                val tmpFile = if (isFile) File.createTempFile("wifi_up_", ".part", tempDir) else null
                val fieldOut = if (!isFile) ByteArrayOutputStream() else null
                val fileOut = if (tmpFile != null) FileOutputStream(tmpFile) else null
                val dest: OutputStream = fileOut ?: fieldOut!!

                try {
                    while (true) {
                        val nextDelim = indexOfInBuf(delimBytes, pos)
                        if (nextDelim >= 0) {
                            if (nextDelim > pos) dest.write(buf, pos, nextDelim - pos)
                            pos = nextDelim + 2 // leave "--$boundary" at pos
                            break
                        }
                        val safeFlush = (len - pos) - delimBytes.size
                        if (safeFlush > 0) {
                            dest.write(buf, pos, safeFlush)
                            pos += safeFlush
                        }
                        if (compactAndFill() == 0) {
                            val rem = len - pos
                            if (rem > 0) {
                                dest.write(buf, pos, rem)
                                pos = len
                            }
                            break
                        }
                    }
                } finally {
                    runCatching { dest.close() }
                }

                if (tmpFile != null) {
                    if (tmpFile.length() > 0L) files += filename!! to tmpFile
                    else runCatching { tmpFile.delete() }
                } else if (name.isNotEmpty() && fieldOut != null) {
                    fields[name] = fieldOut.toString("UTF-8")
                }

                // Advance past "--$boundary" for next iteration
                if (len - pos < boundBytes.size) compactAndFill()
                if (pos + boundBytes.size <= len && indexOfInBuf(boundBytes, pos) == pos) {
                    pos += boundBytes.size
                } else {
                    break
                }
            }

            return ParsedMultipart(fields, files)
        }
    }
}
