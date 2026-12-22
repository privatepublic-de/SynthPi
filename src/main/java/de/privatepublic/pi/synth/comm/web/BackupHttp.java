package de.privatepublic.pi.synth.comm.web;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;

import org.eclipse.jetty.http.HttpHeader;
import org.eclipse.jetty.io.Content;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.Response;
import org.eclipse.jetty.util.Callback;
import org.json.JSONArray;
import org.json.JSONObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.privatepublic.pi.synth.P;
import de.privatepublic.pi.synth.PatchBackup;
import de.privatepublic.pi.synth.PresetHandler;

/**
 * Your patches as a file (Settings' Backup tab, {@link PatchBackup}):
 * <ul>
 * <li>{@code GET /backup/info}: how many {@code patches} and {@code samples}
 * there are, and this synth's {@code address} for a page on another machine.</li>
 * <li>{@code GET /backup/save}: the zip, as a download.</li>
 * <li>{@code POST /backup/load}: the body is such a file (or a plain
 * user-patches.json). Answers {@code {ok, added, moved, skipped, unreadable,
 * samples, renamed, badSamples}} or {@code {ok: false, reason}}.</li>
 * </ul>
 */
final class BackupHttp {

	private BackupHttp() {}

	/** Handles the backup routes; false: not one of them. */
	static boolean handle(String target, Request request, Response response, Callback callback) {
		if (!target.startsWith("/backup/")) return false;
		try {
			switch (target) {
			case "/backup/info":
				final String ip = de.privatepublic.pi.synth.util.IOUtils.localV4InetAddressDisplayString();
				json(response, callback, 200, new JSONObject().put("patches", PresetHandler.userPatchesForBackup().length())
						.put("samples", PatchBackup.samples().size()).put("address", ip == null ? "" : ip + ":" + P.PORT_HTTP));
				return true;
			case "/backup/save":
				save(response, callback);
				return true;
			case "/backup/load":
				if (!"POST".equals(request.getMethod())) {
					json(response, callback, 405, no("POST a backup"));
					return true;
				}
				load(request, response, callback);
				return true;
			default:
				return false;
			}
		} catch (PatchBackup.RefusedException e) {
			json(response, callback, 422, no(e.getMessage()));
		} catch (Exception e) {
			log.warn("Backup request {} failed", target, e);
			if (response.isCommitted()) callback.failed(e); // half a file: the browser says so
			else json(response, callback, 500, no("the synth couldn't read or write its files"));
		}
		return true;
	}

	private static void save(Response response, Callback callback) throws Exception {
		response.setStatus(200);
		response.getHeaders().put(HttpHeader.CONTENT_TYPE, "application/zip");
		response.getHeaders().put(HttpHeader.CONTENT_DISPOSITION, "attachment; filename=\"synthpi-patches-"
				+ new SimpleDateFormat("yyyy-MM-dd").format(new Date()) + ".zip\"");
		response.getHeaders().put(HttpHeader.CACHE_CONTROL, "no-store");
		// closed only after a whole file: closing ends the answer as complete
		final OutputStream out = new BufferedOutputStream(Content.Sink.asOutputStream(response), 1 << 16);
		PatchBackup.write(out);
		out.close();
		callback.succeeded();
	}

	private static void load(Request request, Response response, Callback callback) throws Exception {
		if (!PatchBackup.fits(Math.max(0, request.getLength()))) {
			json(response, callback, 413, no("there isn't enough space on the disk"));
			return;
		}
		final File tmp = File.createTempFile(".backup-", ".part", PresetHandler.patchDir());
		try {
			try (InputStream in = Content.Source.asInputStream(request); OutputStream out = new FileOutputStream(tmp)) {
				PatchBackup.copy(in, out);
			}
			final PatchBackup.Result r = PatchBackup.load(tmp);
			json(response, callback, 200, new JSONObject().put("ok", true).put("added", r.added()).put("moved", r.moved())
					.put("skipped", r.skipped()).put("unreadable", r.unreadable()).put("samples", r.samples())
					.put("renamed", new JSONArray(r.renamed())).put("badSamples", new JSONArray(r.badSamples())));
		} finally {
			tmp.delete();
		}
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

	private static final Logger log = LoggerFactory.getLogger(BackupHttp.class);
}
