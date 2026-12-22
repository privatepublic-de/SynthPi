package de.privatepublic.pi.synth.comm.web;
import java.util.BitSet;
import java.util.Vector;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.eclipse.jetty.websocket.api.Callback;
import org.eclipse.jetty.websocket.api.Session;
import org.eclipse.jetty.websocket.api.UpgradeRequest;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketClose;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketError;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketMessage;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketOpen;
import org.eclipse.jetty.websocket.api.annotations.WebSocket;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.privatepublic.pi.synth.DisplayDimmer;
import de.privatepublic.pi.synth.PresetHandler;
import de.privatepublic.pi.synth.SynthPi;
import de.privatepublic.pi.synth.SynthPiAudioClient;
import de.privatepublic.pi.synth.comm.ControlMessageDispatcher;
import de.privatepublic.pi.synth.comm.MidiHandler;

@WebSocket
public class SynthSocket {

	private static final Logger log = LoggerFactory.getLogger(SynthSocket.class);
	public static final Vector<Session> ACTIVE_SESSIONS = new Vector<Session>(5); // Synchronize access?

	private Session session;
	/** one for all connections (each had its own, never ended) */
	private static final ScheduledExecutorService SCHEDULER = Executors.newSingleThreadScheduledExecutor(r -> {
		final Thread t = new Thread(r, "socket-greeting");
		t.setDaemon(true);
		return t;
	});

	/** the notes and the pedal this page holds: let go when it is gone */
	private final BitSet notesDown = new BitSet(128);
	private boolean pedalDown = false;

	@OnWebSocketOpen
	public void onConnect(final Session session) {
		this.session = session;
		String info = browserInfo();
		log.info("Connection to: {} {}", info, session.getRemoteSocketAddress());
		ACTIVE_SESSIONS.add(this.session);
		SynthPi.uiMessage("Browser connected (#"+ACTIVE_SESSIONS.size()+"): "+info);
		SCHEDULER.schedule(new Runnable() {
			@Override
			public void run() {
				ControlMessageDispatcher.INSTANCE.updateAllParams(session);
				log.debug("Sent initial parameters dump to {}", session.getRemoteSocketAddress());
			}
		}, 1, TimeUnit.SECONDS);
		SCHEDULER.schedule(this::sendStartNotice, 2, TimeUnit.SECONDS);
	}

	/** What went wrong before any page was there (a damaged file): told to the first one, once the warm-up's cover is off. */
	private void sendStartNotice() {
		if (!session.isOpen()) return;
		if (SynthPiAudioClient.isWarmingUp()) {
			SCHEDULER.schedule(this::sendStartNotice, 2, TimeUnit.SECONDS);
			return;
		}
		final String notice = PresetHandler.takeStartNotice();
		if (notice != null) session.sendText("/patch/notice=" + notice, Callback.NOOP);
	}

	/** Keeps track of what this page holds. */
	private synchronized void track(final String msg) {
		if (msg.startsWith("/play/note/")) {
			final int eq = msg.indexOf('=');
			final int note = Integer.parseInt(msg.substring("/play/note/".length(), eq < 0 ? msg.length() : eq));
			if (note >= 0 && note < 128) notesDown.set(note, eq >= 0 && Float.parseFloat(msg.substring(eq + 1)) > 0);
		}
		else if (msg.startsWith("/play/sustain")) {
			pedalDown = msg.endsWith("1");
		}
	}

	/** The page is gone (closed, reloaded, connection lost): its notes and
	 * pedal end; what a MIDI keyboard holds stays. */
	private synchronized void letGo() {
		for (int n = notesDown.nextSetBit(0); n >= 0; n = notesDown.nextSetBit(n + 1)) {
			MidiHandler.INSTANCE.sendNote(n, false);
		}
		notesDown.clear();
		if (pedalDown) MidiHandler.INSTANCE.sendSustainPedal(false);
		pedalDown = false;
	}

	@OnWebSocketClose
	public void onClose(int statusCode, String reason) {
		log.info("Connection closed: {} (status: {}, reason: {})", session.getRemoteSocketAddress(), statusCode, reason);
		ACTIVE_SESSIONS.remove(this.session);
		letGo();
		SynthPi.uiMessage("Browser disconnected (active: "+ACTIVE_SESSIONS.size()+")");
	}


	@OnWebSocketMessage
	public void onText(String msg) {
		DisplayDimmer.activity();
		if (msg.startsWith("/command/displayready")) {
			DisplayDimmer.displayReady(); // kiosk page drawn: backlight on after boot
			return;
		}
		if (msg.startsWith("/command/activity")) {
			return; // touch keep-alive from the kiosk UI, nothing else to do
		}
		if (SynthPiAudioClient.isWarmingUp()
				&& !msg.startsWith("/command/listpatches") && !msg.startsWith("/command/updaterequest")) {
			// the warm-up drives the parameter store and restores it when
			// done: changes now would be lost, patch loads could reach the
			// warm-up engine instead (the page shows "warming up" meanwhile)
			return;
		}
		try {
			track(msg);
			ControlMessageDispatcher.INSTANCE.handleOscMessage(msg, session);
		}
		catch (RuntimeException e) {
			// a malformed frame (no number after '=', a note that isn't one) is
			// dropped; thrown out of here it closed this browser's connection
			log.warn("Ignoring message {}: {}", msg.length() > 200 ? msg.substring(0, 200) + "…" : msg, e.toString());
		}
	}

	@OnWebSocketError
	public void handleError(Throwable error) {
		log.error("Web socket error: {}. Closing.", error.getMessage());
		if (session.isOpen()) {
			session.disconnect();
			ACTIVE_SESSIONS.remove(session);
		}
		letGo();
	}

	private String browserInfo() {
		UpgradeRequest req = session.getUpgradeRequest();
		String ua = req.getHeader("user-agent");
		return ua;
	}

}
