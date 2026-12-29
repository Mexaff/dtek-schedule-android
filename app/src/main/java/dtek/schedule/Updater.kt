package dtek.schedule

import android.app.Activity
import android.app.AlertDialog
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import org.json.JSONObject
import java.io.File
import kotlin.concurrent.thread

/** Оновлення без ручного перенесення APK: сервер віддає номер останньої версії (/api/version) і сам APK (/api/apk),
 *  застосунок завантажує його й відкриває системний установник — користувачу лишається «Встановити». */
object Updater {
    private const val APK_TYPE = "application/vnd.android.package-archive"
    @Volatile private var offered = false // пропонуємо раз за запуск процесу, щоб «Пізніше» не набридало

    fun apkFile(a: android.content.Context) = File(a.cacheDir, "update.apk")

    /** Тихо: немає мережі / APK ще не викладено — просто нічого не показуємо. */
    fun check(a: Activity) {
        if (offered) return
        thread {
            val v = runCatching { JSONObject(Api.version(Api.SERVER)) }.getOrNull() ?: return@thread
            val code = v.optLong("version_code")
            val current = a.packageManager.getPackageInfo(a.packageName, 0).longVersionCode
            if (code <= current) return@thread
            offered = true
            a.runOnUiThread {
                if (a.isFinishing) return@runOnUiThread
                AlertDialog.Builder(a)
                    .setTitle("Доступна нова версія ${v.optString("version_name")}")
                    .setMessage("Завантажити й встановити? Збережені адреси та налаштування залишаться.")
                    .setPositiveButton("Оновити") { _, _ -> download(a) }
                    .setNegativeButton("Пізніше", null)
                    .show()
            }
        }
    }

    private fun download(a: Activity) {
        val wait = AlertDialog.Builder(a).setMessage("Завантаження оновлення…").setCancelable(false).show()
        thread {
            val err = runCatching { Api.downloadApk(Api.SERVER, apkFile(a)) }.exceptionOrNull()
            a.runOnUiThread {
                wait.dismiss()
                if (err != null) {
                    AlertDialog.Builder(a).setTitle("Не вдалося завантажити оновлення")
                        .setMessage(err.message ?: err.javaClass.simpleName).setPositiveButton("OK", null).show()
                    return@runOnUiThread
                }
                // Android 8+ сам попросить дозволити встановлення з цього застосунку (REQUEST_INSTALL_PACKAGES)
                a.startActivity(Intent(Intent.ACTION_VIEW)
                    .setDataAndType(Uri.parse("content://${a.packageName}.apk/update.apk"), APK_TYPE)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            }
        }
    }

    /** Віддає завантажений APK установнику (замість FileProvider з androidx, якого в проєкті немає). */
    class Provider : ContentProvider() {
        override fun onCreate() = true
        override fun getType(uri: Uri) = APK_TYPE
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
            ParcelFileDescriptor.open(apkFile(context!!), ParcelFileDescriptor.MODE_READ_ONLY)
        override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor =
            MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE))
                .apply { addRow(arrayOf<Any>("DTEK.apk", apkFile(context!!).length())) }
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
        override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    }
}
