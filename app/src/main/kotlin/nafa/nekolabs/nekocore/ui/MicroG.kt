package nafa.nekolabs.nekocore.ui

import android.content.Context
import nafa.nekolabs.nekocore.core.GuestApp
import nafa.nekolabs.nekocore.core.GuestInstaller
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Downloads microG from its official F-Droid repo (hash-checked) and imports it into the sandbox. */
object MicroG {
    const val REPO = "https://microg.org/fdroid/repo"
    val packages = listOf(
        Triple("com.google.android.gms", "microG Services", "Replaces Google Play services"),
        Triple("com.google.android.gsf", "microG Services Framework Proxy", "Replaces Google Services Framework"),
        Triple("com.android.vending", "FakeStore", "Stand-in for the Play Store (needed by some apps)"),
    )

    private fun open(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply { connectTimeout = 15000; readTimeout = 30000 }

    fun downloadAndInstall(ctx: Context, pkg: String): GuestApp {
        val index = JSONObject(open("$REPO/index-v1.json").inputStream.use { it.readBytes().decodeToString() })
        val list = index.getJSONObject("packages").getJSONArray(pkg)
        var best: JSONObject? = null
        for (i in 0 until list.length()) {
            val o = list.getJSONObject(i)
            val abis = o.optJSONArray("nativecode")
            val ok = abis == null || (0 until abis.length()).any { abis.getString(it) == "arm64-v8a" }
            if (ok && (best == null || o.getLong("versionCode") > best.getLong("versionCode"))) best = o
        }
        val pick = best ?: error("No compatible build of $pkg in the microG repo")
        val out = File(ctx.cacheDir, "microg-$pkg.apk")
        val md = MessageDigest.getInstance("SHA-256")
        open("$REPO/${pick.getString("apkName")}").inputStream.use { i ->
            out.outputStream().use { o ->
                val buf = ByteArray(64 * 1024)
                while (true) { val n = i.read(buf); if (n <= 0) break; md.update(buf, 0, n); o.write(buf, 0, n) }
            }
        }
        val got = md.digest().joinToString("") { "%02x".format(it) }
        val want = pick.optString("hash")
        if (want.isNotEmpty() && !want.equals(got, ignoreCase = true)) { out.delete(); error("Download corrupted (hash mismatch)") }
        try { return GuestInstaller.installFromFile(ctx, out) } finally { out.delete() }
    }
}
