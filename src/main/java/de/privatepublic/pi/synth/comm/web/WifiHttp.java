package de.privatepublic.pi.synth.comm.web;

import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.eclipse.jetty.http.HttpHeader;
import org.eclipse.jetty.io.Content;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.Response;
import org.eclipse.jetty.util.Callback;
import org.json.JSONObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The Pi's Wi-Fi in Settings (settings.js), through the root helper
 * {@code raspi/files/synthpi-wifi} (installed by setup.sh, run with
 * {@code sudo -n}). Only the Pi's own screen may change the network: every
 * route but the status answers requests from this machine alone (the kiosk
 * opens localhost), and the ones that change something need the header
 * {@code X-SynthPi} too, which a page of another site can't send without
 * asking first (CORS).
 * <ul>
 * <li>{@code GET /wifi/status}: {@code available} (helper installed),
 * {@code local} (the asking page may change it), the network now
 * ({@code ssid}, {@code signal}, {@code ip}); locally also {@code saved}
 * (name, uuid, ssid, active).</li>
 * <li>{@code GET /wifi/scan}: {@code networks} in reach (ssid, signal,
 * security, inuse), ~3 s.</li>
 * <li>{@code POST /wifi/connect}: body {@code {ssid, psk, hidden, security}};
 * up to ~45 s. A network that doesn't come up is taken back.</li>
 * <li>{@code POST /wifi/forget?uuid=…}</li>
 * </ul>
 * Answers {@code {ok: false, reason}} on failures. The helper runs one call at
 * a time, off Jetty's threads.
 */
final class WifiHttp {

	private WifiHttp() {}

	static final String PREFIX = "/wifi/";
	/** -Dsynthpi.wifihelper=<script> runs a stand-in without sudo (to try the UI on the Mac). */
	private static final String TEST_HELPER = System.getProperty("synthpi.wifihelper");
	private static final String HELPER = TEST_HELPER != null ? TEST_HELPER : "/usr/local/lib/synthpi/synthpi-wifi";
	private static final long TIMEOUT_S = 90;

	private static final ExecutorService RUNNER = Executors.newSingleThreadExecutor(r -> {
		final Thread t = new Thread(r, "wifi");
		t.setDaemon(true);
		t.setPriority(Thread.MIN_PRIORITY);
		return t;
	});

	static boolean available() {
		return new File(HELPER).canExecute();
	}

	/** Handles the Wi-Fi routes; false: not one of them. */
	static boolean handle(String target, Request request, Response response, Callback callback) {
		if (!target.startsWith(PREFIX)) return false;
		final String what = target.substring(PREFIX.length());
		final boolean local = isLocal(request);
		final boolean post = "POST".equals(request.getMethod());
		if (!available()) {
			json(response, callback, what.equals("status") ? 200 : 404,
					new JSONObject().put("ok", false).put("available", false).put("reason", "no Wi-Fi setup on this machine"));
			return true;
		}
		if (!what.equals("status") && !local) {
			json(response, callback, 403, no("Wi-Fi is set up on the SynthPi's own screen"));
			return true;
		}
		if (post && request.getHeaders().get("X-SynthPi") == null) {
			json(response, callback, 403, no("missing X-SynthPi header"));
			return true;
		}
		switch (what) {
			case "status" -> RUNNER.execute(() -> {
				final JSONObject st = run(null, "status").put("available", true).put("local", local);
				if (!local) st.remove("saved");
				json(response, callback, 200, st);
			});
			case "scan" -> RUNNER.execute(() -> json(response, callback, 200, run(null, "scan")));
			case "connect" -> {
				if (!post) {
					json(response, callback, 405, no("POST the network"));
					return true;
				}
				final String body;
				try (InputStream in = Content.Source.asInputStream(request)) {
					body = new String(in.readNBytes(4096), StandardCharsets.UTF_8);
				} catch (Exception e) {
					json(response, callback, 400, no("unreadable request"));
					return true;
				}
				final JSONObject req;
				try {
					final JSONObject in = new JSONObject(body);
					req = new JSONObject().put("ssid", in.optString("ssid", "")).put("psk", in.optString("psk", ""))
							.put("hidden", in.optBoolean("hidden", false)).put("security", in.optString("security", ""));
				} catch (Exception e) {
					json(response, callback, 400, no("not JSON"));
					return true;
				}
				log.info("Wi-Fi: connecting to \"{}\"", req.getString("ssid"));
				RUNNER.execute(() -> {
					final JSONObject r = run(req.toString(), "connect");
					log.info("Wi-Fi: \"{}\" {}", req.getString("ssid"), r.optBoolean("ok") ? "connected" : "failed: " + r.optString("reason"));
					json(response, callback, 200, r);
				});
			}
			case "forget" -> {
				if (!post) {
					json(response, callback, 405, no("POST to forget"));
					return true;
				}
				final String uuid = queryParam(request, "uuid");
				log.info("Wi-Fi: forgetting {}", uuid);
				RUNNER.execute(() -> json(response, callback, 200, run(null, "forget", uuid)));
			}
			default -> json(response, callback, 404, no("unknown Wi-Fi request"));
		}
		return true;
	}

	/** Runs the helper; its JSON answer, or a failure as {ok: false, reason}. */
	private static JSONObject run(String stdin, String... args) {
		final java.util.List<String> cmd = new java.util.ArrayList<>();
		if (TEST_HELPER == null) {
			cmd.add("sudo");
			cmd.add("-n");
		}
		cmd.add(HELPER);
		cmd.addAll(java.util.List.of(args));
		try {
			final Process p = new ProcessBuilder(cmd).redirectErrorStream(false).start();
			try (OutputStream out = p.getOutputStream()) {
				if (stdin != null) out.write(stdin.getBytes(StandardCharsets.UTF_8));
			}
			// the answers are small (a few kB): they fit the pipes while it runs
			if (!p.waitFor(TIMEOUT_S, TimeUnit.SECONDS)) {
				p.destroyForcibly();
				return no("the Wi-Fi helper took too long");
			}
			final byte[] outBytes;
			try (InputStream in = p.getInputStream()) {
				outBytes = in.readAllBytes();
			}
			final String err;
			try (InputStream es = p.getErrorStream()) {
				err = new String(es.readAllBytes(), StandardCharsets.UTF_8).trim();
			}
			final String out = new String(outBytes, StandardCharsets.UTF_8).trim();
			if (out.isEmpty()) {
				log.warn("Wi-Fi helper {}: no answer ({})", args[0], err);
				return no(err.contains("password") ? "the Wi-Fi helper may not run (sudoers, run setup.sh)" : "no answer from the Wi-Fi helper");
			}
			return new JSONObject(out);
		} catch (Exception e) {
			log.warn("Wi-Fi helper {} failed", args[0], e);
			return no(String.valueOf(e.getMessage()));
		}
	}

	private static boolean isLocal(Request request) {
		final SocketAddress a = request.getConnectionMetaData().getRemoteSocketAddress();
		return a instanceof InetSocketAddress ia && ia.getAddress() != null && ia.getAddress().isLoopbackAddress();
	}

	private static String queryParam(Request request, String key) {
		final String raw = request.getHttpURI().getQuery();
		if (raw == null) return "";
		for (String kv : raw.split("&")) {
			final int eq = kv.indexOf('=');
			if (eq > 0 && URLDecoder.decode(kv.substring(0, eq), StandardCharsets.UTF_8).equals(key)) {
				return URLDecoder.decode(kv.substring(eq + 1), StandardCharsets.UTF_8);
			}
		}
		return "";
	}

	private static JSONObject no(String reason) {
		return new JSONObject().put("ok", false).put("reason", reason);
	}

	private static void json(Response response, Callback callback, int status, JSONObject o) {
		final byte[] bytes = o.toString().getBytes(StandardCharsets.UTF_8);
		response.setStatus(status);
		response.getHeaders().put(HttpHeader.CONTENT_TYPE, "application/json; charset=utf-8");
		response.getHeaders().put(HttpHeader.CONTENT_LENGTH, bytes.length);
		response.getHeaders().put(HttpHeader.CACHE_CONTROL, "no-store");
		response.write(true, ByteBuffer.wrap(bytes), callback);
	}

	private static final Logger log = LoggerFactory.getLogger(WifiHttp.class);
}
