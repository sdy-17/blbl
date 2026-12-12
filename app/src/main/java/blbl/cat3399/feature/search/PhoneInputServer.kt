package blbl.cat3399.feature.search

import blbl.cat3399.core.net.LanForm
import blbl.cat3399.core.net.LanForm.Invalid
import blbl.cat3399.core.net.LanForm.Reject
import blbl.cat3399.core.net.LanForm.Show
import blbl.cat3399.core.net.LanForm.Submit
import blbl.cat3399.core.net.LanFormServer
import java.io.Closeable

class PhoneInputServer : Closeable {
    private val endpoint = LanFormServer()
    fun start() = endpoint.start()

    suspend fun receive(): String {
        var result: String? = null
        endpoint.serve { form, request, _ ->
            if (request is Submit) result = request.text
            LanFormServer.Reply(form.response(request), finish = request is Submit)
        }
        return checkNotNull(result)
    }

    override fun close() = endpoint.close()
}

internal fun LanForm.response(request: LanForm.Request): ByteArray {
    val status = if (request == Reject) "404 Not Found" else "200 OK"
    val message = when (request) {
        Reject -> "链接无效，请重新扫码。"
        Invalid -> "请输入 1 至 512 个字符，再试一次。"
        Show -> "输入关键词或粘贴视频链接，在电视上确认。"
        is Submit -> "已送达，请在电视上确认。可以关闭此页了。"
    }
    val fields = if (request == Show || request == Invalid) {
        """
        <form method="post" action="$path" autocomplete="off">
        <label for="q">搜索词或视频链接</label>
        <input id="q" type="search" name="q" maxlength="512" placeholder="搜索 B 站" required autofocus>
        <button type="submit">发送到电视</button></form>
        <small>仅限当前局域网 · 两分钟内有效 · 请勿输入密码</small>
        """
    } else ""
    val page = """
        <!doctype html><html lang="zh-CN"><meta charset="utf-8">
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <title>BiliDeck · 手机输入</title><style>
        *{box-sizing:border-box}body{background:#10151d;color:#edf1f9;margin:0;font:16px/1.6 system-ui,sans-serif}
        main{max-width:30rem;padding:12vh 24px 32px;margin:auto}b{color:#ff94b7;letter-spacing:.08em}
        h1{margin:.4em 0;font-size:1.9rem}p,small{color:#bac7d7}form{margin:2em 0 1.2em}
        input,button{border:0;width:100%;font:inherit;padding:14px;border-radius:12px;margin-top:10px}
        input{background:#223045;color:white}input:focus{outline:2px solid #ff94b7}
        button{background:#ff94b7;color:#27101b;font-weight:700}
        </style><main><b>BiliDeck</b><h1>手机输入</h1><p>$message</p>$fields</main></html>
    """.trimIndent().toByteArray(Charsets.UTF_8)
    val headers = listOf(
        "HTTP/1.1 $status", "Content-Type: text/html; charset=utf-8", "Content-Length: ${page.size}",
        "Connection: close", "Cache-Control: no-store", "Referrer-Policy: same-origin",
        "X-Content-Type-Options: nosniff",
        "Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'",
    ).joinToString("\r\n", postfix = "\r\n\r\n")
    return headers.toByteArray(Charsets.US_ASCII) + page
}
