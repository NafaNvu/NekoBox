package nafa.nekolabs.nekocore.ui

import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Small HTTPS downloader with progress, used for the one-tap F-Droid / Aurora Store downloads. */
object Fetch {
    private fun open(url: String): HttpURLConnection {
        var u = url
        repeat(8) {
            val c = URL(u).openConnection() as HttpURLConnection
            c.connectTimeout = 20000
            c.readTimeout = 30000
            c.instanceFollowRedirects = false
            val code = c.responseCode
            if (code in 300..399 && c.getHeaderField("Location") != null) {
                u = URL(URL(u), c.getHeaderField("Location")).toString()
                c.disconnect()
            } else {
                if (code != 200) error("HTTP $code for $url")
                return c
            }
        }
        error("Too many redirects: $url")
    }

    fun download(url: String, dest: File, progress: (done: Long, total: Long) -> Unit) {
        val c = open(url)
        val total = c.contentLengthLong
        var done = 0L
        var last = 0L
        c.inputStream.use { i ->
            dest.outputStream().use { o ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = i.read(buf)
                    if (n <= 0) break
                    o.write(buf, 0, n)
                    done += n
                    val now = System.currentTimeMillis()
                    if (now - last > 250) { last = now; progress(done, total) }
                }
            }
        }
        progress(done, total)
    }

    /** F-Droid's metadata API gives the suggested (latest stable) build of [pkg]. */
    fun fdroidApkUrl(pkg: String): String {
        val json = JSONObject(open("https://f-droid.org/api/v1/packages/$pkg").inputStream.use { it.readBytes().decodeToString() })
        var code = json.optLong("suggestedVersionCode", 0)
        if (code == 0L) {
            val list = json.optJSONArray("packages")
            if (list != null) for (i in 0 until list.length()) code = maxOf(code, list.getJSONObject(i).optLong("versionCode"))
        }
        if (code == 0L) error("F-Droid has no build of $pkg")
        return "https://f-droid.org/repo/${pkg}_$code.apk"
    }
}
