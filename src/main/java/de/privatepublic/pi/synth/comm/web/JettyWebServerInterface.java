package de.privatepublic.pi.synth.comm.web;

import java.io.IOException;
import java.io.InputStream;
import java.net.URLConnection;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.Hashtable;
import java.util.Map;

import org.apache.commons.io.IOUtils;
import org.eclipse.jetty.http.HttpHeader;
import org.eclipse.jetty.server.Handler;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.Response;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.util.Callback;
import org.eclipse.jetty.websocket.server.WebSocketUpgradeHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.privatepublic.pi.synth.AppWindow;
import de.privatepublic.pi.synth.FancyParam;
import de.privatepublic.pi.synth.P;
import de.privatepublic.pi.synth.SynthPiAudioClient;
import de.privatepublic.pi.synth.modules.osc.WaveTables;

public class JettyWebServerInterface {

	public static boolean DISABLE_CACHING = false;
	public static boolean DISABLE_BROWSER_START = false;

	private static final Logger log = LoggerFactory.getLogger(JettyWebServerInterface.class);
	private static final String SOCKET_PATH = "/oscsocket";
	private static final String STATUS_PATH = "/status";
	private static final String WAVESETS_PATH = "/wavesets.json";
	private static final String TEXTS_PATH = "/value-texts.json";
	private static JettyWebServerInterface INSTANCE;

	public static void init() {
		if (INSTANCE == null) {
			INSTANCE = new JettyWebServerInterface();
		}
	}

	/** How long a start waits for the port: after a restart from Settings
	 * the old process still holds it for a moment (SynthPi.scheduleRestart
	 * starts the new one before the old one exits). */
	private static final int BIND_TRIES = 50, BIND_WAIT_MS = 100;

	public JettyWebServerInterface() {
		CachedResource.initCache();
		for (int tries = 1; ; tries++) {
			try {
				start();
				return;
			} catch (Exception e) {
				if (tries < BIND_TRIES && isBindFailure(e)) {
					try { Thread.sleep(BIND_WAIT_MS); } catch (InterruptedException ie) { return; }
					continue;
				}
				log.error("Could not start jetty webserver", e);
				return;
			}
		}
	}

	private static boolean isBindFailure(Throwable e) {
		for (Throwable t = e; t != null; t = t.getCause()) {
			if (t instanceof java.net.BindException) return true;
		}
		return false;
	}

	private void start() throws Exception {
		{
			Server server = new Server(P.PORT_HTTP);

			WebSocketUpgradeHandler wsHandler = WebSocketUpgradeHandler.from(server, container -> {
				// Jetty 12's default WebSocket idle timeout closes the
				// connection while the UI sits there with no user input —
				// the client then reconnects, the body briefly flashes
				// its "connecting" overlay, and we get repeated 1001
				// (Going Away — Idle Timeout) close codes in the server
				// log. The synth UI is meant to be open as long as the
				// browser tab is open; idle timeout adds nothing here.
				// One hour is long enough that real disconnects (laptop
				// sleep, network drop) still get cleaned up eventually.
				container.setIdleTimeout(Duration.ofHours(1));
				container.addMapping(SOCKET_PATH, (req, resp, cb) -> new SynthSocket());
			});
			wsHandler.setHandler(new WebResourceHandler());
			server.setHandler(new SameOrigin(wsHandler));

			try {
				server.start();
			} catch (Exception e) {
				try { server.stop(); } catch (Exception ignored) { /* a fresh one is tried */ }
				throw e;
			}
			log.info("Started jetty web server on port {}", P.PORT_HTTP);
			if (!DISABLE_BROWSER_START) {
				AppWindow.openWebBrowser();
			} else {
				log.info("Connect to SynthPi with: http://{}:{}",
					de.privatepublic.pi.synth.util.IOUtils.localV4InetAddressDisplayString(), P.PORT_HTTP);
			}
		}
	}


	/**
	 * Refuses what another web site's page sends: the control socket (which
	 * browsers open across sites without asking) and every request that may
	 * change something. A page of this synth, one of this machine
	 * (tools/patches.py's bank editor) and programs, which name no Origin, pass.
	 */
	private static final class SameOrigin extends Handler.Wrapper {

		SameOrigin(Handler handler) {
			super(handler);
		}

		@Override
		public boolean handle(Request request, Response response, Callback callback) throws Exception {
			final boolean reads = "GET".equals(request.getMethod()) || "HEAD".equals(request.getMethod());
			final boolean guarded = !reads || Request.getPathInContext(request).startsWith(SOCKET_PATH);
			final String origin = request.getHeaders().get(HttpHeader.ORIGIN);
			if (guarded && origin != null && !isOwn(origin, request.getHeaders().get(HttpHeader.HOST))) {
				log.warn("Refused {} from a page of {}", Request.getPathInContext(request), origin);
				Response.writeError(request, response, callback, 403, "Another site's page");
				return true;
			}
			return super.handle(request, response, callback);
		}

		private static boolean isOwn(String origin, String host) {
			final java.net.URI o;
			try {
				o = new java.net.URI(origin);
			} catch (java.net.URISyntaxException e) {
				return false;
			}
			final String name = o.getHost(); // null: "null", a file or a sandboxed frame
			if (name == null) return false;
			return o.getRawAuthority().equalsIgnoreCase(host)
					|| name.equalsIgnoreCase("localhost") || name.equals("127.0.0.1") || name.equals("[::1]");
		}
	}

	public static class WebResourceHandler extends Handler.Abstract {

		@Override
		public boolean handle(Request request, Response response, Callback callback) throws Exception {
			String target = Request.getPathInContext(request);
			if (target.startsWith(SOCKET_PATH)) {
				return false;
			}
			if (target.equals(STATUS_PATH)) {
				// Engine start-up state for the kiosk splash (file:// origin,
				// hence CORS) and the pages' "warming up" overlay.
				final int state = SynthPiAudioClient.STATE;
				final String json = String.format(java.util.Locale.ROOT, "{\"state\":\"%s\",\"progress\":%.2f}",
						state == SynthPiAudioClient.STATE_READY ? "ready"
								: state == SynthPiAudioClient.STATE_WARMING ? "warming" : "starting",
						SynthPiAudioClient.warmupProgress());
				final byte[] bytes = json.getBytes(java.nio.charset.StandardCharsets.UTF_8);
				response.getHeaders().put(HttpHeader.CONTENT_TYPE, "application/json");
				response.getHeaders().put(HttpHeader.CONTENT_LENGTH, bytes.length);
				response.getHeaders().put(HttpHeader.CACHE_CONTROL, "no-store");
				response.getHeaders().put(HttpHeader.ACCESS_CONTROL_ALLOW_ORIGIN, "*");
				response.write(true, ByteBuffer.wrap(bytes), callback);
				return true;
			}
			if (target.equals(WAVESETS_PATH)) {
				// the Table engine's waves for the Wave Set picture (fader-scope.js)
				final byte[] bytes = WaveTables.framesJson();
				if (bytes == null) {
					Response.writeError(request, response, callback, 503, "Wave sets not loaded yet");
					return true;
				}
				response.getHeaders().put(HttpHeader.CONTENT_TYPE, "application/json");
				response.getHeaders().put(HttpHeader.CONTENT_LENGTH, bytes.length);
				response.getHeaders().put(HttpHeader.CACHE_CONTROL, "no-cache");
				response.write(true, ByteBuffer.wrap(bytes), callback);
				return true;
			}
			if (target.equals(TEXTS_PATH)) {
				// every value a fader can show, for its fine scale (fader.js)
				final String path = Request.extractQueryParameters(request).getValue("path");
				final int index = path == null ? -1 : java.util.Arrays.asList(P.OSC_PATH).indexOf(path);
				if (index < 0) {
					Response.writeError(request, response, callback, 404, "No such parameter");
					return true;
				}
				final byte[] bytes = FancyParam.textsJson(index).getBytes(java.nio.charset.StandardCharsets.UTF_8);
				response.getHeaders().put(HttpHeader.CONTENT_TYPE, "application/json");
				response.getHeaders().put(HttpHeader.CONTENT_LENGTH, bytes.length);
				response.getHeaders().put(HttpHeader.CACHE_CONTROL, "no-store");
				response.write(true, ByteBuffer.wrap(bytes), callback);
				return true;
			}
			if (target.equals(SystemHttp.PATH)) {
				SystemHttp.handle(response, callback); // temperature and audio load (Settings)
				return true;
			}
			if (SampleHttp.handle(target, request, response, callback)) {
				return true; // the Granular engine's samples: list, outline, upload
			}
			if (BackupHttp.handle(target, request, response, callback)) {
				return true; // your patches and samples as a file (Settings)
			}
			if (WifiHttp.handle(target, request, response, callback)) {
				return true; // the Pi's Wi-Fi (Settings), changed from its own screen only
			}
			String fileName = target.length() <= 1 ? "index.html" : target.substring(1);
			CachedResource res = CachedResource.get(fileName);
			if (res != null) {
				response.getHeaders().put(HttpHeader.CONTENT_TYPE, res.mimeType());
				response.getHeaders().put(HttpHeader.CONTENT_LENGTH, res.length());
				// Revalidate every time: otherwise a browser's disk cache (e.g. cog
				// on the Pi) can keep running old UI files after an update.
				response.getHeaders().put(HttpHeader.CACHE_CONTROL, "no-cache");
				if (fileName.equals("credits.json")) {
					// the kiosk splash (file:// origin) shows them too
					response.getHeaders().put(HttpHeader.ACCESS_CONTROL_ALLOW_ORIGIN, "*");
				}
				response.write(true, ByteBuffer.wrap(res.bytes()), callback);
			} else {
				Response.writeError(request, response, callback, 404, "Resource " + target + " not found!");
			}
			return true;
		}
	}


	private static class CachedResource {

		private static final String[] CACHE_FILENAMES = {
			"img/favicon.png",
			"img/frouting-s.png",
			"img/frouting-p.png",
			"img/frouting-o.png",
			"img/green-led.png",
			"index.html",
			"styles.css",
			// Vanilla-JS UI modules (replacing the jQuery UI). Phase 1 ships
			// app.js / controls.js / socket.js; later phases add more modules
			// (panels.js, patches.js, settings.js, learn.js, matrix.js, etc.)
			// — each new file must be appended to this array in the same
			// commit it's introduced or the server returns 404 in production.
			"controls.js",
			"socket.js",
			"modal.js",
			"slots.js",
			"slotlist.js",
			"modsources.js",
			"modsheet.js",
			"routing.js",
			"drive-curve.js",
			"patches.js",
			"banks.js",
			"initpicker.js",
			"settings.js",
			"backup.js",
			"credits.js",
			"credits.json",
			"wifi.js",
			"tempo.js",
			"turing.js",
			"lfoview.js",
			"modview.js",
			"fm-wave.js",
			"west-wave.js",
			"modal-modes.js",
			"samples.js",
			"grainview.js",
			"learn.js",
			"matrix.js",
			"keyboard.js",
			"kiosk.js",
			"daylight.js",
			"selectsheet.js",
			"osk.js",
			"fader-scope.js",
			"envgraph.js",
			"fader-pads.js",
			"notestrip.js",
			"velocity.js",
			// Module layout shared by both UIs; layout-render.js builds the pages of both
			"layout.js",
			"layout-render.js",
			// Touch fader UI for the Raspberry Pi 800x480 screen
			"fader.html",
			"fader.js",
			"fader.css",
			"daylight.css",
			// Desktop layout of the same modules (index.html)
			"desk.css"
		};

		private String mimeType;
		private byte[] data;

		public static void initCache() {
			for (String filename : CACHE_FILENAMES) {
				get(filename);
			}
			log.debug("Cached {} files", CACHE_FILENAMES.length);
		}

		private CachedResource(String filename) throws IOException {
			InputStream in = JettyWebServerInterface.class.getResourceAsStream("/webresources/" + filename);
			if (in != null) {
				data = IOUtils.toByteArray(in);
				mimeType = URLConnection.guessContentTypeFromName(filename);
				if (mimeType == null || (filename.endsWith(".js") && !mimeType.contains("javascript"))) {
					if (filename.endsWith(".css")) {
						mimeType = "text/css";
					} else if (filename.endsWith(".js")) {
						// ES modules require "text/javascript" or "application/javascript".
						// Some JVMs return "application/x-javascript" which Chrome/Safari
						// refuse to load as a module — force the spec-compliant string.
						mimeType = "application/javascript";
					} else if (filename.endsWith(".json")) {
						mimeType = "application/json";
					} else {
						mimeType = "application/octet-stream";
					}
				}
			} else {
				throw new IOException("Ressource not found: " + filename);
			}
		}

		public byte[] bytes() {
			return data;
		}

		public int length() {
			return data.length;
		}

		public String mimeType() {
			return mimeType;
		}


		private static Map<String, CachedResource> cache = new Hashtable<String, CachedResource>();

		public static CachedResource get(String filename) {
			CachedResource result = cache.get(filename);
			if (result == null || DISABLE_CACHING) {
				try {
					result = new CachedResource(filename);
					cache.put(filename, result);
				} catch (IOException e) {
					log.warn("Resource not found: {}", filename);
				}
			}
			return result;
		}

	}

}
