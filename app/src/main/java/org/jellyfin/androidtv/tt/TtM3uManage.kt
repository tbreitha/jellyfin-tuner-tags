package org.jellyfin.androidtv.tt

import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.os.Bundle
import android.text.InputType
import android.util.Log
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.Fragment
import androidx.fragment.compose.content
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import org.jellyfin.androidtv.R
import org.jellyfin.androidtv.ui.base.Text
import org.jellyfin.androidtv.ui.base.button.Button
import org.jellyfin.androidtv.ui.shared.toolbar.MainToolbar
import org.jellyfin.androidtv.ui.shared.toolbar.MainToolbarActiveButton
import java.io.BufferedInputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.SecureRandom
import kotlin.concurrent.thread

private val Akzent = Color(0xFFF97316)
private val Grau = Color(0xFF9CA3AF)

/** Tuner-Tags: TV-Listen (M3U) in der Hauptleiste (mit Jellyfin-Server). */
class M3uFragment : Fragment() {
	override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?) = content {
		TtM3uScreen(toolbar = { MainToolbar(MainToolbarActiveButton.M3u) })
	}
}

/**
 * Bildschirm der eigenen TV-Listen: ohne Liste gleich die Verwaltung (QR-Code für das Handy, Eintippen am TV),
 * sonst Kategorien/Sender wie bei Pluto TV mit „Listen verwalten“ unter den Kategorien.
 */
@Composable
fun TtM3uScreen(toolbar: @Composable () -> Unit) {
	val context = LocalContext.current
	remember { TtM3uTv.init(context) }
	val lists by TtM3uTv.lists.collectAsState()
	var manage by remember { mutableStateOf(false) }
	if (manage || lists.isEmpty()) {
		Column(Modifier.fillMaxSize()) {
			toolbar()
			TtM3uManage(lists, canClose = lists.isNotEmpty(), onClose = { manage = false })
		}
	} else {
		// geänderte Listen -> Bildschirm neu aufbauen (lädt neu)
		key(lists) { PlutoScreen(TtM3uTv, toolbar = toolbar, onManage = { manage = true }) }
	}
}

@Composable
private fun TtM3uManage(lists: List<TtM3uList>, canClose: Boolean, onClose: () -> Unit) {
	val context = LocalContext.current
	val web = remember { TtM3uWebEdit(context.applicationContext) }
	var address by remember { mutableStateOf<String?>(null) }
	DisposableEffect(web) {
		address = web.start()
		onDispose { web.stop() }
	}
	val qr = remember(address) { address?.let { qrCode(it, 520) } }
	BackHandler(enabled = canClose) { onClose() }

	val first = remember { FocusRequester() }
	LaunchedEffect(Unit) { runCatching { first.requestFocus() } }

	Row(Modifier.fillMaxSize().padding(start = 48.dp, end = 48.dp, bottom = 24.dp, top = 8.dp)) {
		Column(Modifier.weight(1f).fillMaxSize()) {
			Text(stringResource(R.string.tt_m3u_manage), color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
			Spacer(Modifier.height(4.dp))
			Text(stringResource(R.string.tt_m3u_manage_hint), color = Grau, fontSize = 14.sp)
			Spacer(Modifier.height(12.dp))
			Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
				Button(onClick = { typeList(context) }, modifier = Modifier.focusRequester(first)) { Text(stringResource(R.string.tt_m3u_type)) }
				if (canClose) Button(onClick = onClose) { Text(stringResource(R.string.tt_m3u_done)) }
			}
			Spacer(Modifier.height(12.dp))
			if (lists.isEmpty()) Text(stringResource(R.string.tt_m3u_empty), color = Grau, fontSize = 16.sp)
			LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
				itemsIndexed(lists) { index, list ->
					var focused by remember { mutableStateOf(false) }
					Row(
						Modifier
							.fillMaxWidth()
							.onFocusChanged { focused = it.isFocused }
							.onPreviewKeyEvent { e ->
								val code = e.nativeKeyEvent.keyCode
								if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
									if (e.type == KeyEventType.KeyUp) confirmDelete(context, list, index)
									true
								} else false
							}
							.background(if (focused) Color(0xFF374151) else Color(0xFF111827), RoundedCornerShape(10.dp))
							.border(if (focused) 2.dp else 0.dp, if (focused) Akzent else Color.Transparent, RoundedCornerShape(10.dp))
							.focusable()
							.padding(12.dp),
						verticalAlignment = Alignment.CenterVertically,
					) {
						Column(Modifier.weight(1f)) {
							Text(list.name, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
							Text(list.url, color = Grau, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
						}
						if (focused) Text(stringResource(R.string.tt_m3u_delete_hint), color = Grau, fontSize = 13.sp)
					}
				}
			}
		}
		Spacer(Modifier.width(32.dp))
		// QR-Code: Eingabeseite am Handy (läuft auf dem Fernseher, nur im Heimnetz, solange diese Seite offen ist)
		Column(Modifier.width(300.dp), horizontalAlignment = Alignment.CenterHorizontally) {
			Text(stringResource(R.string.tt_m3u_qr_title), color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
			Spacer(Modifier.height(10.dp))
			if (qr != null) {
				Box(Modifier.size(260.dp).background(Color.White, RoundedCornerShape(12.dp)).padding(10.dp)) {
					Image(qr, null, modifier = Modifier.fillMaxSize())
				}
				Spacer(Modifier.height(8.dp))
				Text(address.orEmpty(), color = Grau, fontSize = 13.sp)
			} else Text(stringResource(R.string.tt_m3u_qr_unavailable), color = Grau, fontSize = 14.sp)
		}
	}
}

private fun qrCode(text: String, size: Int): ImageBitmap {
	val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 1))
	val pixels = IntArray(size * size) { i -> if (matrix[i % size, i / size]) android.graphics.Color.BLACK else android.graphics.Color.WHITE }
	return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888).asImageBitmap()
}

/** Name + Adresse mit der Bildschirmtastatur eintippen. */
private fun typeList(context: Context) {
	val pad = (16 * context.resources.displayMetrics.density).toInt()
	val name = EditText(context).apply { hint = context.getString(R.string.tt_m3u_name_hint); setSingleLine() }
	val url = EditText(context).apply {
		hint = "https://…/liste.m3u"
		setSingleLine()
		inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
	}
	val box = LinearLayout(context).apply {
		orientation = LinearLayout.VERTICAL
		setPadding(pad, pad / 2, pad, 0)
		addView(name)
		addView(url)
	}
	AlertDialog.Builder(context)
		.setTitle(R.string.tt_m3u_type)
		.setView(box)
		.setPositiveButton(R.string.tt_m3u_add) { _, _ ->
			val u = url.text.toString().trim()
			if (u.startsWith("http://", true) || u.startsWith("https://", true)) {
				TtM3uTv.add(context, TtM3uList(name.text.toString().trim().ifBlank { u.substringAfter("://").substringBefore('/') }, u))
			}
		}
		.setNegativeButton(android.R.string.cancel, null)
		.show()
}

private fun confirmDelete(context: Context, list: TtM3uList, index: Int) {
	AlertDialog.Builder(context)
		.setTitle(context.getString(R.string.tt_m3u_delete_title, list.name))
		.setPositiveButton(R.string.tt_m3u_delete) { _, _ -> TtM3uTv.remove(context, index) }
		.setNegativeButton(android.R.string.cancel, null)
		.show()
}

/**
 * Kleine Eingabeseite für das Handy: läuft auf dem Fernseher, nur solange die Verwaltung offen ist. Der Pfad enthält
 * ein Zufallswort (steht im QR-Code), damit nicht jedes Gerät im Netz die Listen ändern kann.
 */
private class TtM3uWebEdit(private val context: Context) {
	private var server: ServerSocket? = null
	private val token = buildString { val r = SecureRandom(); repeat(10) { append("abcdefghijkmnpqrstuvwxyz23456789"[r.nextInt(32)]) } }

	/** Startet die Seite; Adresse für den QR-Code oder null (kein Heimnetz). */
	fun start(): String? {
		val ip = localIp() ?: return null
		val socket = runCatching { ServerSocket(PORT) }.recoverCatching { ServerSocket(0) }.getOrNull() ?: return null
		server = socket
		thread(name = "tt-m3u-web", isDaemon = true) {
			while (!socket.isClosed) {
				val client = runCatching { socket.accept() }.getOrNull() ?: break
				thread(isDaemon = true) { runCatching { client.use { handle(it) } }.onFailure { Log.w(TAG, "Anfrage", it) } }
			}
		}
		return "http://$ip:${socket.localPort}/$token/"
	}

	fun stop() {
		runCatching { server?.close() }
		server = null
	}

	private fun handle(client: Socket) {
		client.soTimeout = 15_000
		val input = BufferedInputStream(client.getInputStream())
		val requestLine = readLine(input) ?: return
		var length = 0
		while (true) {
			val line = readLine(input) ?: break
			if (line.isEmpty()) break
			if (line.startsWith("Content-Length:", true)) length = line.substringAfter(':').trim().toIntOrNull()?.coerceIn(0, 64 * 1024) ?: 0
		}
		val body = ByteArray(length).also { var read = 0; while (read < length) { val n = input.read(it, read, length - read); if (n < 0) break; read += n } }
		val (method, path) = requestLine.split(' ').let { (it.getOrNull(0) ?: "") to (it.getOrNull(1) ?: "") }
		val out = client.getOutputStream()
		if (!path.startsWith("/$token/")) {
			respond(out, "404 Not Found", "text/plain", "Nicht gefunden")
			return
		}
		val action = path.removePrefix("/$token/").substringBefore('?')
		if (method == "POST") {
			val form = String(body).split('&').mapNotNull { p -> p.split('=', limit = 2).takeIf { it.size == 2 }?.let { decode(it[0]) to decode(it[1]) } }.toMap()
			when (action) {
				"add" -> {
					val url = form["url"].orEmpty().trim()
					if (url.startsWith("http://", true) || url.startsWith("https://", true)) {
						val name = form["name"].orEmpty().trim().ifBlank { url.substringAfter("://").substringBefore('/') }
						TtM3uTv.add(context, TtM3uList(name, url))
					}
				}
				"del" -> form["i"]?.toIntOrNull()?.let { TtM3uTv.remove(context, it) }
			}
			out.write("HTTP/1.1 303 See Other\r\nLocation: /$token/\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
			return
		}
		respond(out, "200 OK", "text/html; charset=utf-8", page())
	}

	private fun page(): String {
		val rows = TtM3uTv.lists.value.mapIndexed { i, l ->
			"""<li><b>${esc(l.name)}</b><br><small>${esc(l.url)}</small>
			<form method="post" action="del"><input type="hidden" name="i" value="$i"><button class="del">Löschen</button></form></li>"""
		}.joinToString("")
		return """<!doctype html><html lang="de"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Watchify ATV – TV-Listen</title><style>
body{font-family:system-ui,sans-serif;background:#0b1220;color:#e5e7eb;margin:0;padding:18px;max-width:640px}
h1{font-size:20px;margin:0 0 12px}input{width:100%;box-sizing:border-box;padding:12px;margin:6px 0;border-radius:8px;border:1px solid #374151;background:#111827;color:#fff;font-size:16px}
button{padding:12px 18px;border:0;border-radius:8px;background:#f97316;color:#fff;font-size:16px;font-weight:600}
ul{list-style:none;padding:0}li{background:#111827;border-radius:10px;padding:12px;margin:8px 0;word-break:break-all}
.del{background:#374151;padding:8px 12px;margin-top:8px;font-size:14px}small{color:#9ca3af}
</style></head><body><h1>Watchify ATV – TV-Listen (M3U)</h1>
<form method="post" action="add"><input name="name" placeholder="Name (z. B. Meine Sender)">
<input name="url" type="url" required placeholder="https://…/liste.m3u"><button>Liste hinzufügen</button></form>
<ul>$rows</ul><small>Die Änderungen erscheinen sofort auf dem Fernseher. Diese Seite funktioniert nur, solange dort „Listen verwalten“ offen ist.</small>
</body></html>"""
	}

	private fun respond(out: java.io.OutputStream, status: String, type: String, text: String) {
		val bytes = text.toByteArray()
		out.write("HTTP/1.1 $status\r\nContent-Type: $type\r\nContent-Length: ${bytes.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n".toByteArray())
		out.write(bytes)
		out.flush()
	}

	private fun readLine(input: BufferedInputStream): String? {
		val sb = StringBuilder()
		while (true) {
			val c = input.read()
			if (c < 0) return if (sb.isEmpty()) null else sb.toString()
			if (c == '\n'.code) return sb.toString().trimEnd('\r')
			if (sb.length < 8192) sb.append(c.toChar())
		}
	}

	private fun decode(s: String) = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)
	private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

	private fun localIp(): String? = runCatching {
		NetworkInterface.getNetworkInterfaces().toList()
			.filter { it.isUp && !it.isLoopback }
			.sortedBy { if (it.name.startsWith("eth") || it.name.startsWith("wlan")) 0 else 1 }
			.flatMap { it.inetAddresses.toList() }
			.firstOrNull { it is Inet4Address && it.isSiteLocalAddress }
			?.hostAddress
	}.getOrNull()

	companion object {
		private const val TAG = "TtM3uWeb"
		private const val PORT = 8795
	}
}
