/*
 * QuasselPocket - Quassel client for Android
 *
 * This program is free software: you can redistribute it and/or modify it
 * under the terms of the GNU General Public License version 3 as published
 * by the Free Software Foundation.
 */

package de.kuschku.quasseldroid.util.upload

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.preference.PreferenceManager
import de.kuschku.quasseldroid.R
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.UUID

/**
 * Uploads a file to a file host that takes `curl -F file=@picture.png https://host/`,
 * with the same presets and custom options as the quassel-qt6 desktop client.
 */
object FileUploader {
  data class Service(
    val id: String,
    val url: String,
    val fileField: String,
    val extraFields: List<String> = emptyList(),
    val headers: List<String> = emptyList(),
    val jsonPath: String = "",
    /** How long the host keeps files, in seconds; 0 = no known limit */
    val keepsFor: Long = 0
  ) {
    val host: String get() = runCatching { URL(url).host }.getOrDefault(url)
  }

  class Cancelled : IOException("cancelled")

  private val presets = listOf(
    Service("catbox", "https://catbox.moe/user/api.php", "fileToUpload", listOf("reqtype=fileupload")),
    Service("litterbox", "https://litterbox.catbox.moe/resources/internals/api.php", "fileToUpload",
            listOf("reqtype=fileupload", "time=24h"), keepsFor = 24 * 3600),
    Service("uguu", "https://uguu.se/upload", "files[]", jsonPath = "files.0.url", keepsFor = 3 * 3600),
  )

  private fun lines(s: String?) = s.orEmpty().lines().map(String::trim).filter(String::isNotEmpty)

  /** The host chosen in the settings, or null when uploads are off or the custom URL is invalid */
  fun configured(context: Context): Service? {
    val prefs = PreferenceManager.getDefaultSharedPreferences(context)
    val id = prefs.getString(context.getString(R.string.preference_upload_service_key), "").orEmpty()
    val service = if (id == "custom") Service(
      "custom",
      prefs.getString(context.getString(R.string.preference_upload_url_key), "").orEmpty().trim(),
      prefs.getString(context.getString(R.string.preference_upload_field_key), "").orEmpty().trim().ifEmpty { "file" },
      lines(prefs.getString(context.getString(R.string.preference_upload_extra_fields_key), "")),
      lines(prefs.getString(context.getString(R.string.preference_upload_headers_key), "")),
      prefs.getString(context.getString(R.string.preference_upload_json_path_key), "").orEmpty().trim()
    ) else presets.find { it.id == id }
    return service?.takeIf { it.url.startsWith("https://") || it.url.startsWith("http://") }
  }

  fun askBeforeShared(context: Context) = PreferenceManager.getDefaultSharedPreferences(context)
    .getBoolean(context.getString(R.string.preference_upload_ask_key), true)

  fun displayName(context: Context, uri: Uri): String =
    runCatching {
      context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
      }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "file"

  private fun size(context: Context, uri: Uri): Long =
    runCatching {
      context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
        if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else -1L
      }
    }.getOrNull() ?: -1L

  /** Seconds a link may be reused: the setting, capped a bit below the host's own expiry */
  private fun reuseFor(context: Context, service: Service): Long {
    val prefs = PreferenceManager.getDefaultSharedPreferences(context)
    val setting = prefs.getString(context.getString(R.string.preference_upload_reuse_key), "86400")
      ?.toLongOrNull() ?: 86400L
    return if (service.keepsFor > 0) minOf(setting, service.keepsFor * 9 / 10) else setting
  }

  private fun cache(context: Context) = context.getSharedPreferences("upload_links", Context.MODE_PRIVATE)

  /** SHA-256 of the file's content plus the host, so the same file on another host uploads again */
  private fun fingerprint(context: Context, service: Service, uri: Uri, cancelled: () -> Boolean): String? =
    runCatching {
      val digest = MessageDigest.getInstance("SHA-256")
      digest.update(service.url.toByteArray())
      digest.update(0)
      context.contentResolver.openInputStream(uri)?.use {
        val buffer = ByteArray(64 * 1024)
        while (true) {
          if (cancelled()) throw Cancelled()
          val read = it.read(buffer)
          if (read < 0) break
          digest.update(buffer, 0, read)
        }
      } ?: return null
      digest.digest().joinToString("") { "%02x".format(it) }
    }.getOrElse { if (it is Cancelled) throw it else null }

  /** Upload, or hand back the link of the same file sent to the same host recently */
  fun uploadOrReuse(context: Context, service: Service, uri: Uri,
                    progress: (Int) -> Unit, cancelled: () -> Boolean): String {
    val ttl = reuseFor(context, service)
    if (ttl <= 0) return upload(context, service, uri, progress, cancelled)
    val now = System.currentTimeMillis() / 1000
    val store = cache(context)
    // drop expired entries
    store.edit().apply {
      for ((key, value) in store.all) {
        val at = (value as? String)?.substringBefore('|')?.toLongOrNull() ?: 0
        if (now - at > 30L * 24 * 3600) remove(key)
      }
    }.apply()
    val key = fingerprint(context, service, uri, cancelled)
    if (key != null) {
      val saved = store.getString(key, null)
      val at = saved?.substringBefore('|')?.toLongOrNull()
      if (saved != null && at != null && now - at < ttl) return saved.substringAfter('|')
    }
    val link = upload(context, service, uri, progress, cancelled)
    if (key != null) store.edit().putString(key, "$now|$link").apply()
    return link
  }

  /**
   * Blocking upload; call off the main thread. Returns the link.
   * [progress] gets 0..100 (or -1 when the size is unknown), [cancelled] is polled while sending.
   */
  fun upload(context: Context, service: Service, uri: Uri,
             progress: (Int) -> Unit, cancelled: () -> Boolean): String {
    val name = displayName(context, uri).replace("\"", "").replace("\r", "").replace("\n", "")
    val type = context.contentResolver.getType(uri)
      ?: if (name.endsWith(".txt")) "text/plain; charset=utf-8" else "application/octet-stream"
    val fileSize = size(context, uri)
    val boundary = "----QuasselPocket" + UUID.randomUUID().toString().replace("-", "")

    val head = StringBuilder()
    for (field in service.extraFields) {
      val key = field.substringBefore('=').trim()
      val value = field.substringAfter('=', "")
      if (key.isEmpty()) continue
      head.append("--$boundary\r\nContent-Disposition: form-data; name=\"$key\"\r\n\r\n$value\r\n")
    }
    head.append("--$boundary\r\nContent-Disposition: form-data; name=\"${service.fileField}\"; filename=\"$name\"\r\n")
    head.append("Content-Type: $type\r\n\r\n")
    val headBytes = head.toString().toByteArray()
    val tailBytes = "\r\n--$boundary--\r\n".toByteArray()

    val connection = URL(service.url).openConnection() as HttpURLConnection
    try {
      connection.requestMethod = "POST"
      connection.doOutput = true
      connection.connectTimeout = 30_000
      connection.readTimeout = 120_000
      connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
      connection.setRequestProperty("User-Agent", "QuasselPocket")
      for (header in service.headers) {
        val key = header.substringBefore(':').trim()
        if (key.isNotEmpty()) connection.setRequestProperty(key, header.substringAfter(':', "").trim())
      }
      if (fileSize >= 0) connection.setFixedLengthStreamingMode(headBytes.size + fileSize + tailBytes.size)
      else connection.setChunkedStreamingMode(64 * 1024)

      connection.outputStream.use { out ->
        out.write(headBytes)
        val input = context.contentResolver.openInputStream(uri) ?: throw IOException("Can't read $name")
        input.use {
          val buffer = ByteArray(64 * 1024)
          var sent = 0L
          var last = -2
          while (true) {
            if (cancelled()) throw Cancelled()
            val read = it.read(buffer)
            if (read < 0) break
            out.write(buffer, 0, read)
            sent += read
            val percent = if (fileSize > 0) (sent * 100 / fileSize).toInt().coerceIn(0, 100) else -1
            if (percent != last) { last = percent; progress(percent) }
          }
        }
        out.write(tailBytes)
      }

      val code = connection.responseCode
      val body = (if (code in 200..299) connection.inputStream else connection.errorStream)
        ?.bufferedReader()?.use { it.readText() }.orEmpty().trim()
      if (code !in 200..299) throw IOException("HTTP $code${if (body.isNotEmpty()) ": ${body.take(200)}" else ""}")
      val link = if (service.jsonPath.isEmpty()) body.lineSequence().firstOrNull { it.isNotBlank() }?.trim()
      else jsonValue(body, service.jsonPath)
      if (link.isNullOrEmpty() || !(link.startsWith("http://") || link.startsWith("https://")))
        throw IOException("The host replied without a link: ${body.take(200)}")
      return link
    } finally {
      connection.disconnect()
    }
  }

  /** "files.0.url" style lookup in a JSON reply */
  private fun jsonValue(body: String, path: String): String? {
    var node: Any? = runCatching { JSONTokener(body).nextValue() }.getOrNull()
    for (part in path.split('.')) {
      node = when (node) {
        is JSONObject -> node.opt(part)
        is JSONArray  -> part.toIntOrNull()?.let { node.opt(it) }
        else          -> null
      }
    }
    return node?.toString()
  }
}
