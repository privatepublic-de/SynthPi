package de.privatepublic.pi.synth.comm.web;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

import org.eclipse.jetty.http.HttpHeader;
import org.eclipse.jetty.io.Content;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.Response;
import org.eclipse.jetty.util.Callback;
import org.json.JSONArray;
import org.json.JSONObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.privatepublic.pi.synth.PresetHandler;
import de.privatepublic.pi.synth.comm.ControlMessageDispatcher;
import de.privatepublic.pi.synth.sample.Sample;
import de.privatepublic.pi.synth.sample.SampleLibrary;

/**
 * The Granular engine's samples over HTTP:
 * <ul>
 * <li>{@code GET /samples.json}: what there is to pick, built-in first, then
 * the samples folder by name ({@code name}, {@code label}, {@code bundled}).</li>
 * <li>{@code GET /sample-outline.json?osc=n}: the sample oscillator n plays
 * now, its outline for the picture ({@code outline}: min, max pairs, ×1000),
 * {@code seconds}, {@code root} (−1: none), and {@code wanted}, the name the
 * patch asks for (another while it loads, or when it is missing).</li>
 * <li>{@code POST /samples/upload?name=X.wav[&replace=1]}: the request body is
 * a WAV file; stored in the samples folder after it was read as one.
 * Answers {@code {ok, name, seconds, root}} or {@code {ok: false, reason}};
 * an existing name needs {@code replace=1}. All connected pages hear
 * {@code /samples/changed}.</li>
 * <li>{@code GET /samples/uses?name=X.wav}: which sounds play it
 * ({@code patches}: slot and name, {@code now}, {@code kept}), asked before
 * a delete.</li>
 * <li>{@code POST /samples/delete?name=X.wav}: deletes one of the folder's
 * samples (never a built-in one); patches keep the name and play the
 * fallback. Then {@code /samples/changed}.</li>
 * </ul>
 * The list counts, per sample of the folder, the stored patches that play it
 * ({@code uses}).
 */
final class SampleHttp {

	private SampleHttp() {}

	static final String LIST_PATH = "/samples.json";
	static final String OUTLINE_PATH = "/sample-outline.json";
	static final String UPLOAD_PATH = "/samples/upload";
	static final String USES_PATH = "/samples/uses";
	static final String DELETE_PATH = "/samples/delete";
	/** Larger bodies are refused before they are read (60 s of 96 kHz stereo float is 46 MB). */
	private static final long MAX_UPLOAD_BYTES = 64L << 20;

	/** Handles the sample routes; false: not one of them. */
	static boolean handle(String target, Request request, Response response, Callback callback) {
		try {
			if (target.equals(LIST_PATH)) {
				json(response, callback, 200, list());
				return true;
			}
			if (target.equals(OUTLINE_PATH)) {
				final String osc = query(request).get("osc");
				if (!"1".equals(osc) && !"2".equals(osc)) {
					json(response, callback, 400, new JSONObject().put("ok", false).put("reason", "osc is 1 or 2"));
					return true;
				}
				json(response, callback, 200, outline(Integer.parseInt(osc)));
				return true;
			}
			if (target.equals(UPLOAD_PATH)) {
				if (!"POST".equals(request.getMethod())) {
					json(response, callback, 405, new JSONObject().put("ok", false).put("reason", "POST a WAV file"));
					return true;
				}
				upload(request, response, callback);
				return true;
			}
			if (target.equals(USES_PATH)) {
				final PresetHandler.SampleUse u = PresetHandler.sampleUse(query(request).getOrDefault("name", ""));
				json(response, callback, 200, new JSONObject().put("patches", new JSONArray(u.patches())).put("now", u.now()).put("kept", u.kept()));
				return true;
			}
			if (target.equals(DELETE_PATH)) {
				if (!"POST".equals(request.getMethod())) {
					json(response, callback, 405, new JSONObject().put("ok", false).put("reason", "POST to delete"));
					return true;
				}
				final String name = query(request).getOrDefault("name", "");
				try {
					SampleLibrary.delete(name);
				} catch (IOException e) {
					json(response, callback, 409, new JSONObject().put("ok", false).put("reason", e.getMessage()));
					return true;
				}
				json(response, callback, 200, new JSONObject().put("ok", true).put("name", name));
				ControlMessageDispatcher.INSTANCE.sendToAll("/samples/changed=" + name + "\n");
				return true;
			}
		} catch (Exception e) {
			log.warn("Sample request {} failed", target, e);
			json(response, callback, 500, new JSONObject().put("ok", false).put("reason", String.valueOf(e.getMessage())));
			return true;
		}
		return false;
	}

	private static JSONObject list() {
		final JSONArray a = new JSONArray();
		final Map<String, Integer> uses = PresetHandler.sampleUseCounts();
		for (SampleLibrary.Entry e : SampleLibrary.list()) {
			a.put(new JSONObject().put("name", e.name()).put("label", e.label()).put("bundled", e.bundled())
					.put("uses", uses.getOrDefault(e.name(), 0)));
		}
		return new JSONObject().put("samples", a).put("maxSeconds", (int) SampleLibrary.MAX_SECONDS);
	}

	private static JSONObject outline(int osc) {
		final Sample s = SampleLibrary.current(osc);
		final JSONObject o = new JSONObject().put("osc", osc).put("wanted", SampleLibrary.selected(osc));
		if (s == null) return o.put("name", "").put("outline", new JSONArray());
		final JSONArray pts = new JSONArray();
		for (float v : s.outline) pts.put(Math.round(v * 1000));
		return o.put("name", s.name).put("label", SampleLibrary.displayName(s.name))
				.put("seconds", Math.round(s.seconds * 1000) / 1000.0).put("root", s.rootNote).put("outline", pts);
	}

	private static void upload(Request request, Response response, Callback callback) throws IOException {
		final Map<String, String> q = query(request);
		final String name = q.getOrDefault("name", "").trim();
		final JSONObject no = new JSONObject().put("ok", false);
		if (!SampleLibrary.isValidName(name)) {
			json(response, callback, 400, no.put("reason", "the name must be a plain file name ending in .wav"));
			return;
		}
		if (SampleLibrary.isBundled(name)) {
			json(response, callback, 409, no.put("reason", "“" + SampleLibrary.displayName(name) + "” is a built-in sample"));
			return;
		}
		if (SampleLibrary.exists(name) && !"1".equals(q.get("replace"))) {
			json(response, callback, 409, no.put("reason", "“" + SampleLibrary.displayName(name) + "” exists").put("exists", true));
			return;
		}
		final long declared = request.getLength();
		if (declared > MAX_UPLOAD_BYTES) {
			json(response, callback, 413, no.put("reason", "larger than " + (MAX_UPLOAD_BYTES >> 20) + " MB"));
			return;
		}
		// into a hidden file in the folder (one move puts it in place), at most the limit
		SampleLibrary.DIR.mkdirs();
		final File tmp = File.createTempFile(".upload-", ".part", SampleLibrary.DIR);
		try {
			long total = 0;
			try (InputStream in = Content.Source.asInputStream(request); OutputStream out = new FileOutputStream(tmp)) {
				final byte[] buf = new byte[1 << 16];
				for (int n; (n = in.read(buf)) > 0;) {
					total += n;
					if (total > MAX_UPLOAD_BYTES) {
						json(response, callback, 413, no.put("reason", "larger than " + (MAX_UPLOAD_BYTES >> 20) + " MB"));
						return;
					}
					out.write(buf, 0, n);
				}
			}
			final Sample s;
			try {
				s = SampleLibrary.store(name, tmp);
			} catch (IOException e) {
				json(response, callback, 422, no.put("reason", e.getMessage()));
				return;
			}
			json(response, callback, 200, new JSONObject().put("ok", true).put("name", s.name)
					.put("seconds", Math.round(s.seconds * 1000) / 1000.0).put("root", s.rootNote));
			ControlMessageDispatcher.INSTANCE.sendToAll("/samples/changed=" + s.name + "\n");
		} finally {
			tmp.delete(); // moved already when stored
		}
	}

	private static Map<String, String> query(Request request) {
		final Map<String, String> m = new HashMap<>();
		final String raw = request.getHttpURI().getQuery();
		if (raw == null) return m;
		for (String kv : raw.split("&")) {
			final int eq = kv.indexOf('=');
			final String k = eq < 0 ? kv : kv.substring(0, eq);
			final String v = eq < 0 ? "" : kv.substring(eq + 1);
			m.put(URLDecoder.decode(k, StandardCharsets.UTF_8), URLDecoder.decode(v, StandardCharsets.UTF_8));
		}
		return m;
	}

	private static void json(Response response, Callback callback, int status, JSONObject o) {
		final byte[] bytes = o.toString().getBytes(StandardCharsets.UTF_8);
		response.setStatus(status);
		response.getHeaders().put(HttpHeader.CONTENT_TYPE, "application/json; charset=utf-8");
		response.getHeaders().put(HttpHeader.CONTENT_LENGTH, bytes.length);
		response.getHeaders().put(HttpHeader.CACHE_CONTROL, "no-store");
		response.write(true, ByteBuffer.wrap(bytes), callback);
	}

	private static final Logger log = LoggerFactory.getLogger(SampleHttp.class);
}
