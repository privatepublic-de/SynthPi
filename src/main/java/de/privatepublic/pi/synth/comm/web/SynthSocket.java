package de.privatepublic.pi.synth.comm.web;
import java.util.Vector;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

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
import de.privatepublic.pi.synth.SynthPi;
import de.privatepublic.pi.synth.SynthPiAudioClient;
import de.privatepublic.pi.synth.comm.ControlMessageDispatcher;

@WebSocket
public class SynthSocket {

	private static final Logger log = LoggerFactory.getLogger(SynthSocket.class);
	public static final Vector<Session> ACTIVE_SESSIONS = new Vector<Session>(5); // Synchronize access?

	private Session session;
	private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(1);

	@OnWebSocketOpen
	public void onConnect(final Session session) {
		this.session = session;
		String info = browserInfo();
		log.info("Connection to: {} {}", info, session.getRemoteSocketAddress());
		ACTIVE_SESSIONS.add(this.session);
		SynthPi.uiMessage("Browser connected (#"+ACTIVE_SESSIONS.size()+"): "+info);
		scheduler.schedule(new Runnable() {
			@Override
			public void run() {
				ControlMessageDispatcher.INSTANCE.updateAllParams(session);
				log.debug("Sent initial parameters dump to {}", session.getRemoteSocketAddress());
			}
		}, 1, TimeUnit.SECONDS);
	}

	@OnWebSocketClose
	public void onClose(int statusCode, String reason) {
		log.info("Connection closed: {} (status: {}, reason: {})", session.getRemoteSocketAddress(), statusCode, reason);
		ACTIVE_SESSIONS.remove(this.session);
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
	}

	private String browserInfo() {
		UpgradeRequest req = session.getUpgradeRequest();
		String ua = req.getHeader("user-agent");
		return ua;
	}

}
