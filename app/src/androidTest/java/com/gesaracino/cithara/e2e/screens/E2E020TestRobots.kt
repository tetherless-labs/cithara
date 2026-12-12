package com.gesaracino.cithara.e2e.screens

import android.os.SystemClock
import androidx.test.uiautomator.By
import com.gesaracino.cithara.App
import java.net.HttpURLConnection
import java.net.URL
import java.util.regex.Pattern
import org.json.JSONArray
import org.json.JSONObject

/*
 * E2E-020 (offline screens and messages): the helpers of the suite that the shared robots do not have. They live in a
 * file of their own, next to `E2E015TestRobots.kt` (`ServerOutage`, `Airplane`) and `E2E018TestRobots.kt`
 * (`FirewallOutage`), so that the shared robots stay as they are.
 *
 * - [ProxyRule], [FaultProxyClient], [ProxyRoute], [FaultProxy]: the fault proxy of `tools/api-compat/faultproxy`, driven
 *   from the test. The proxy runs on the host (`run-e2e.sh --fault-proxy` starts it); the test talks to its control port
 *   at 10.0.2.2:4598 and puts in (and takes out) the emulator's NAT rule that sends the app's traffic for the server's port
 *   to it, so the app keeps its configured address.
 * - [StatusChip]: the connection status chip of whichever screen is open (the toolbar's or a page header's).
 * - [Messages]: what the app tells the user in a time window (message bars and toasts), to say "exactly one message".
 *
 * Nothing here prints an address, a media item or a credential: a message names ids of views, counts and states.
 */

/** One rule of the fault proxy (`faultproxy.py`): the fields are the proxy's own; only the set ones are sent. */
internal data class ProxyRule(
    /** Regex on the Subsonic endpoint name (`getAlbum`); null fits every endpoint. */
    val match: String? = null,
    val delayMs: Int? = null,
    val status: Int? = null,
    val stall: Boolean = false,
    /** A Subsonic error code answered on HTTP 200 (40: wrong user name or password). */
    val subsonicError: Int? = null,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        match?.let { put("match", it) }
        delayMs?.let { put("delay_ms", it) }
        status?.let { put("status", it) }
        if (stall) put("stall", true)
        subsonicError?.let { put("subsonic_error", it) }
    }
}

/**
 * The control port of the fault proxy, as the emulator reaches it. It talks to **10.0.2.2:4598 and to nothing else**: the
 * constructor refuses any other host or port, so a typo cannot point the test at somebody's server.
 */
internal class FaultProxyClient(host: String = HOST, port: Int = CONTROL_PORT) {
    init {
        require(host == HOST && port == CONTROL_PORT) { "the fault proxy's control port is $HOST:$CONTROL_PORT, nothing else" }
    }

    private val url = URL("http://$HOST:$CONTROL_PORT/__fault")

    private fun call(method: String, body: String? = null): Pair<Int, String> {
        val connection = url.openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            return code to (stream?.use { it.readBytes().toString(Charsets.UTF_8) } ?: "")
        } finally {
            connection.disconnect()
        }
    }

    /** True when the proxy answers on its control port. */
    fun isRunning(): Boolean = try {
        call("GET").first == 200
    } catch (_: java.io.IOException) {
        false
    }

    /**
     * The upstream the proxy forwards to, as `host:port`, read from `GET /__fault`; null when the proxy does not report one (an
     * older proxy) or does not answer. A test never sends traffic through a proxy whose upstream it has not checked.
     */
    fun upstream(): String? = try {
        val (code, body) = call("GET")
        if (code == 200) JSONObject(body).optString("upstream").takeIf { it.isNotEmpty() } else null
    } catch (_: java.io.IOException) {
        null
    } catch (_: org.json.JSONException) {
        null
    }

    /** Replaces the rules (an empty list means "no rules", and wins over the proxy's file). Fails when the proxy refuses them. */
    fun set(rules: List<ProxyRule>) {
        val body = JSONArray().apply { rules.forEach { put(it.toJson()) } }.toString()
        val (code, _) = call("POST", body)
        check(code in 200..299) { "the fault proxy refused the rules (HTTP $code)" }
    }

    /** Clears the rules sent to the control port. */
    fun clear() {
        val (code, _) = call("DELETE")
        check(code in 200..299) { "the fault proxy did not clear its rules (HTTP $code)" }
    }

    companion object {
        const val HOST = "10.0.2.2"
        const val CONTROL_PORT = 4598
        const val TRAFFIC_PORT = 4599
        private const val TIMEOUT_MS = 5_000
    }
}

/**
 * The emulator's NAT rule that sends the app's connections for the server's port to the fault proxy (the rule of
 * `emulator-rules.sh nat-on`), put in through `su` from the instrumentation like [ServerOutage]'s. [on] also builds the app's
 * client again: a rule only redirects new connections and the old client keeps its connections (OkHttp keeps them alive for
 * minutes), so without it the API calls would go straight to the server. [off] is safe to call twice.
 *
 * With the rule in, the filter table sees port 4599: never combine it with [ServerOutage], which matches the server's port.
 */
internal class ProxyRoute(private val serverPort: Int) {
    private val spec = "-p tcp -d ${FaultProxyClient.HOST} --dport $serverPort -j DNAT --to-destination ${FaultProxyClient.HOST}:${FaultProxyClient.TRAFFIC_PORT}"

    fun isOn(): Boolean = DeviceRoot.run("iptables -w -t nat -S OUTPUT").lineSequence().any {
        it.contains("DNAT") && it.contains("--dport $serverPort") && it.contains("${FaultProxyClient.HOST}:${FaultProxyClient.TRAFFIC_PORT}")
    }

    /**
     * A filter rule that resets the connections that still go straight to the server's port. The nat table runs first, so a
     * new connection is already rewritten to the proxy's port and is not matched; only a connection opened before the NAT rule
     * (a keep-alive connection of any OkHttp client of the process) is, and its reset makes the client open a new one, which
     * the NAT rule sends to the proxy. It stays in as long as the NAT rule does, so no old connection can carry a request
     * around the proxy.
     */
    private val directSpec = "-p tcp -d ${FaultProxyClient.HOST} --dport $serverPort -j REJECT --reject-with tcp-reset"

    private fun directListed(): Boolean = DeviceRoot.run("iptables -S OUTPUT").lineSequence().any {
        it.contains("--dport $serverPort") && it.contains("-j REJECT") && it.contains(FaultProxyClient.HOST)
    }

    fun on() {
        if (!isOn()) DeviceRoot.run("iptables -w -t nat -I OUTPUT $spec")
        check(isOn()) { "the NAT rule to the fault proxy was not accepted by the device" }
        if (!directListed()) DeviceRoot.run("iptables -w -I OUTPUT $directSpec")
        check(directListed()) { "the rule that resets the connections that bypass the fault proxy was not accepted by the device" }
        App.getSubsonicClientInstance(true)
    }

    fun off() {
        var guard = 0
        while (directListed() && guard++ < MAX_RULES) DeviceRoot.run("iptables -w -D OUTPUT $directSpec")
        guard = 0
        while (isOn() && guard++ < MAX_RULES) DeviceRoot.run("iptables -w -t nat -D OUTPUT $spec")
        // The next client opens its own connections: none of them goes through the proxy any more.
        runCatching { App.getSubsonicClientInstance(true) }
    }

    private companion object {
        const val MAX_RULES = 5
    }
}

/**
 * The fault proxy for one case: [begin] puts the NAT rule in and sends the first rules, [change] replaces them, [end] takes
 * everything out (rules first, so the proxy forwards plainly while the NAT rule is still in, then the NAT rule). A case calls
 * [end] in a `finally` and the teardown calls it again.
 */
internal class FaultProxy(serverPort: Int) {
    private val control = FaultProxyClient()
    private val route = ProxyRoute(serverPort)

    /** True when the proxy answers on its control port (`run-e2e.sh --fault-proxy` started it). */
    fun isRunning(): Boolean = control.isRunning()

    /** The proxy's upstream (`host:port`) as it reports it on `GET /__fault`, or null (see [FaultProxyClient.upstream]). */
    fun upstream(): String? = control.upstream()

    fun begin(vararg rules: ProxyRule) {
        control.set(rules.toList())
        route.on()
    }

    fun change(vararg rules: ProxyRule) = control.set(rules.toList())

    fun end() {
        runCatching { control.clear() }
        route.off()
    }

    /** True while the NAT rule is in. */
    fun isRouted(): Boolean = route.isOn()
}

/** The connection status chip of whichever screen is open: the toolbar's (Home, Library, Downloads) or a page header's. */
internal object StatusChip {
    private val toolbar get() = Ui.id("toolbar_offline_chip")
    private val header get() = Ui.id("offline_status_chip")

    fun isShown(): Boolean = Ui.isShown(toolbar) || Ui.isShown(header)

    /** The chip's text, or null when none shows. */
    fun text(): String? = Ui.device.findObject(toolbar)?.text ?: Ui.device.findObject(header)?.text

    /** Waits until a chip shows and returns its text. */
    fun await(timeoutMs: Long = Ui.SCREEN_TIMEOUT_MS): String {
        var found: String? = null
        Ui.until("a connection status chip", timeoutMs) { text()?.also { found = it } != null }
        return found!!
    }

    /** Waits until no chip shows. */
    fun awaitGone(timeoutMs: Long = Ui.SCREEN_TIMEOUT_MS) {
        Ui.until("the connection status chip to go", timeoutMs) { !isShown() }
    }

    /** Fails when a chip shows at any poll of the next [windowMs]. Returns how many polls looked. */
    fun assertNoneFor(windowMs: Long, what: String): Int {
        val deadline = SystemClock.elapsedRealtime() + windowMs
        var polls = 0
        while (SystemClock.elapsedRealtime() < deadline) {
            polls++
            val shown = text()
            if (shown != null) Ui.fail("a status chip showed $what (${Ui.safe(shown)})")
            SystemClock.sleep(POLL_MS)
        }
        return polls
    }

    private const val POLL_MS = 400L
}

/**
 * What the app says to the user in a time window: its message bars (the Material bar's text view, the system's toast) and any
 * text of the app that is in [known], the app's own action messages (the bars of the Compose screens have no id).
 */
internal object Messages {
    private val BARS = Pattern.compile("(.*:id/snackbar_text)|(android:id/message)")

    /**
     * Watches for [windowMs] and returns the distinct messages seen, in the order they appeared. A bar lasts about 3 s: the
     * window starts right after the tap that caused it.
     */
    fun watch(windowMs: Long, known: Collection<String>): List<String> {
        require(known.isNotEmpty()) { "no known messages to look for" }
        val texts = Pattern.compile(known.distinct().joinToString("|") { Pattern.quote(it) })
        val seen = LinkedHashSet<String>()
        val deadline = SystemClock.elapsedRealtime() + windowMs
        do {
            runCatching {
                for (view in Ui.device.findObjects(By.pkg(Ui.packageName).text(texts))) view.text?.let { seen += it }
                for (view in Ui.device.findObjects(By.res(BARS))) view.text?.takeIf { it.isNotBlank() }?.let { seen += it }
            }
            SystemClock.sleep(POLL_MS)
        } while (SystemClock.elapsedRealtime() < deadline)
        return seen.toList()
    }

    private const val POLL_MS = 150L
}
