package edu.cornell.cs.sam.web;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe registry for SaM web sessions.
 */
public final class SamSessionManager {
	private final Map<String, SamSession> sessions = new ConcurrentHashMap<String, SamSession>();

	public SamSession createSession() {
		SamSession session;
		String id;
		do {
			id = UUID.randomUUID().toString();
		}
		while (sessions.containsKey(id));
		session = new SamSession(id);
		sessions.put(id, session);
		return session;
	}

	public SamSession getSession(String id) {
		if (id == null) return null;
		return sessions.get(id);
	}

	public void removeSession(String id) {
		SamSession session = (id == null) ? null : sessions.remove(id);
		if (session != null)
			session.stop();
	}
}
