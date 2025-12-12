package edu.cornell.cs.sam.web;

import edu.cornell.cs.sam.core.Memory;
import edu.cornell.cs.sam.utils.ProgramState;

import javax.servlet.ServletException;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Servlet that exposes SaM session operations over a simple JSON API.
 */
public final class SamApiServlet extends HttpServlet {
	private static final long serialVersionUID = 1L;
	private final SamSessionManager sessions;

	public SamApiServlet(SamSessionManager sessions) {
		this.sessions = sessions;
	}

	public SamApiServlet() {
		this(new SamSessionManager());
	}

	@Override
	protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
		handleRequest(HttpMethod.POST, req, resp);
	}

	@Override
	protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
		handleRequest(HttpMethod.GET, req, resp);
	}

	@Override
	protected void doDelete(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
		handleRequest(HttpMethod.DELETE, req, resp);
	}

	private void handleRequest(HttpMethod method, HttpServletRequest req, HttpServletResponse resp) throws IOException {
		String path = req.getPathInfo();
		if (path == null || path.isEmpty() || "/".equals(path)) {
			respondError(resp, HttpServletResponse.SC_NOT_FOUND, "Missing API path");
			return;
		}

		if (path.startsWith("/")) path = path.substring(1);
		String[] segments = path.split("/");
		if (segments.length == 0) {
			respondError(resp, HttpServletResponse.SC_NOT_FOUND, "Missing API path");
			return;
		}

		if (!"session".equals(segments[0])) {
			respondError(resp, HttpServletResponse.SC_NOT_FOUND, "Unknown resource");
			return;
		}

		try {
			if (segments.length == 1) {
				handleRootSession(method, req, resp);
			}
			else {
				handleSessionOperation(method, req, resp, segments);
			}
		}
		catch (SamSessionException e) {
			respondError(resp, HttpServletResponse.SC_BAD_REQUEST, e.getMessage());
		}
		catch (NumberFormatException e) {
			respondError(resp, HttpServletResponse.SC_BAD_REQUEST, "Invalid numeric value");
		}
	}

	private void handleRootSession(HttpMethod method, HttpServletRequest req, HttpServletResponse resp) throws IOException, SamSessionException {
		if (method != HttpMethod.POST) {
			respondError(resp, HttpServletResponse.SC_METHOD_NOT_ALLOWED, "Only POST supported on /session");
			return;
		}

		SamSession session = sessions.createSession();
		Map<String, Object> payload = new LinkedHashMap<String, Object>();
		payload.put("sessionId", session.getSessionId());
		payload.put("status", session.getStatusText());
		respondJson(resp, HttpServletResponse.SC_OK, payload);
	}

	private void handleSessionOperation(HttpMethod method, HttpServletRequest req, HttpServletResponse resp, String[] segments)
		throws IOException, SamSessionException {
		if (segments.length < 2) {
			respondError(resp, HttpServletResponse.SC_NOT_FOUND, "Missing session id");
			return;
		}

		String sessionId = segments[1];
		SamSession session = sessions.getSession(sessionId);
		if (session == null) {
			respondError(resp, HttpServletResponse.SC_NOT_FOUND, "Unknown session");
			return;
		}

		if (segments.length == 2) {
			handleSessionLifecycle(method, req, resp, session);
			return;
		}

		String operation = segments[2];
		switch (method) {
			case GET:
				handleSessionGet(operation, resp, session);
				break;
			case POST:
				handleSessionPost(operation, req, resp, session);
				break;
			case DELETE:
				handleSessionDelete(operation, resp, sessionId);
				break;
		}
	}

	private void handleSessionLifecycle(HttpMethod method, HttpServletRequest req, HttpServletResponse resp, SamSession session)
		throws IOException, SamSessionException {
		if (method == HttpMethod.GET) {
			respondJson(resp, HttpServletResponse.SC_OK, session.snapshot());
		}
		else if (method == HttpMethod.DELETE) {
			sessions.removeSession(session.getSessionId());
			respondJson(resp, HttpServletResponse.SC_NO_CONTENT, null);
		}
		else {
			respondError(resp, HttpServletResponse.SC_METHOD_NOT_ALLOWED, "Unsupported session action");
		}
	}

	private void handleSessionGet(String operation, HttpServletResponse resp, SamSession session) throws IOException, SamSessionException {
		switch (operation) {
			case "state":
				respondJson(resp, HttpServletResponse.SC_OK, session.snapshot());
				break;
			case "capture":
				respondJson(resp, HttpServletResponse.SC_OK, buildCapturePayload(session));
				break;
			default:
				respondError(resp, HttpServletResponse.SC_NOT_FOUND, "Unknown GET operation");
		}
	}

	private void handleSessionPost(String operation, HttpServletRequest req, HttpServletResponse resp, SamSession session)
		throws IOException, SamSessionException {
		Map<String, Object> body = readJsonBody(req);

		switch (operation) {
			case "program":
				handleProgramLoad(body, session);
				respondJson(resp, HttpServletResponse.SC_OK, session.snapshot());
				break;

			case "run":
				boolean capture = getBoolean(body, "capture", false);
				session.runProgram(capture);
				respondJson(resp, HttpServletResponse.SC_ACCEPTED, session.snapshot());
				break;

			case "step":
				session.stepOnce();
				respondJson(resp, HttpServletResponse.SC_OK, session.snapshot());
				break;

			case "stop":
				session.stop();
				respondJson(resp, HttpServletResponse.SC_OK, session.snapshot());
				break;

			case "reset":
				session.reset();
				respondJson(resp, HttpServletResponse.SC_OK, session.snapshot());
				break;

			case "breakpoints":
				handleBreakpoints(body, session);
				respondJson(resp, HttpServletResponse.SC_OK, session.snapshot());
				break;

			case "speed":
				int delay = getInt(body, "delay", session.getRunDelay());
				session.setRunDelay(delay);
				respondJson(resp, HttpServletResponse.SC_OK, session.snapshot());
				break;

			default:
				respondError(resp, HttpServletResponse.SC_NOT_FOUND, "Unknown POST operation");
		}
	}

	private void handleSessionDelete(String operation, HttpServletResponse resp, String sessionId) throws IOException {
		if (!"close".equals(operation)) {
			respondError(resp, HttpServletResponse.SC_NOT_FOUND, "Unknown DELETE operation");
			return;
		}
		sessions.removeSession(sessionId);
		respondJson(resp, HttpServletResponse.SC_NO_CONTENT, null);
	}

	private void handleProgramLoad(Map<String, Object> body, SamSession session) throws SamSessionException {
		String source = getString(body, "source");
		String path = getString(body, "path");
		String filename = getString(body, "filename");

		if (source != null && !source.isEmpty()) {
			session.loadProgramFromSource(source, filename);
			return;
		}

		if (path != null && !path.isEmpty()) {
			File file = new File(path);
			session.loadProgramFromFile(file);
			return;
		}

		throw new SamSessionException("Program body must include 'source' or 'path'.");
	}

	private void handleBreakpoints(Map<String, Object> body, SamSession session) {
		if (body.containsKey("toggle")) {
			Object raw = body.get("toggle");
			if (raw instanceof Number)
				session.toggleBreakpoint(((Number) raw).intValue());
		}
		else if (body.containsKey("indices")) {
			Object raw = body.get("indices");
			List<Integer> indices = new ArrayList<Integer>();
			if (raw instanceof List<?>) {
				for (Object item : (List<?>) raw) {
					if (item instanceof Number)
						indices.add(((Number) item).intValue());
				}
			}
			session.replaceBreakpoints(indices);
		}
	}

	private Map<String, Object> buildCapturePayload(SamSession session) {
		List<ProgramState> steps = session.getCaptureStepsSnapshot();
		Map<String, Object> root = new LinkedHashMap<String, Object>();
		List<Map<String, Object>> payload = new ArrayList<Map<String, Object>>(steps.size());
		for (ProgramState state : steps) {
			Map<String, Object> entry = new LinkedHashMap<String, Object>();
			entry.put("lastPc", Integer.valueOf(state.getLastPC()));
			entry.put("registers", toRegisterList(state.getRegisters()));
			entry.put("stack", toStackList(state.getStack()));
			payload.add(entry);
		}
		root.put("count", Integer.valueOf(payload.size()));
		root.put("steps", payload);
		return root;
	}

	private List<Map<String, Object>> toRegisterList(int[] registers) {
		List<Map<String, Object>> list = new ArrayList<Map<String, Object>>(registers.length);
		for (int i = 0; i < registers.length; i++) {
			Map<String, Object> entry = new LinkedHashMap<String, Object>();
			entry.put("index", Integer.valueOf(i));
			entry.put("value", Integer.valueOf(registers[i]));
			list.add(entry);
		}
		return list;
	}

	private List<Map<String, Object>> toStackList(List<? extends Memory.Data> stack) {
		List<Map<String, Object>> list = new ArrayList<Map<String, Object>>(stack.size());
		for (int i = 0; i < stack.size(); i++) {
			Memory.Data data = stack.get(i);
			Map<String, Object> entry = new LinkedHashMap<String, Object>();
			entry.put("index", Integer.valueOf(i));
			entry.put("value", Integer.valueOf(data.getValue()));
			entry.put("type", data.getType().name());
			entry.put("display", data.toString());
			list.add(entry);
		}
		return list;
	}

	private Map<String, Object> readJsonBody(HttpServletRequest req) throws IOException {
		StringBuilder sb = new StringBuilder();
		try (BufferedReader reader = req.getReader()) {
			String line;
			while ((line = reader.readLine()) != null)
				sb.append(line);
		}
		String raw = sb.toString().trim();
		if (raw.isEmpty()) return new LinkedHashMap<String, Object>();
		return SimpleJson.parseObject(raw);
	}

	private void respondJson(HttpServletResponse resp, int status, Object value) throws IOException {
		resp.setStatus(status);
		resp.setContentType("application/json;charset=UTF-8");
		if (value == null) return;
		resp.getWriter().write(SimpleJson.stringify(value));
	}

	private void respondError(HttpServletResponse resp, int status, String message) throws IOException {
		Map<String, Object> error = new LinkedHashMap<String, Object>();
		error.put("error", message);
		respondJson(resp, status, error);
	}

	private String getString(Map<String, Object> map, String key) {
		Object value = map.get(key);
		return (value instanceof String) ? (String) value : null;
	}

	private boolean getBoolean(Map<String, Object> map, String key, boolean def) {
		Object value = map.get(key);
		if (value instanceof Boolean) return ((Boolean) value).booleanValue();
		if (value instanceof Number) return ((Number) value).intValue() != 0;
		return def;
	}

	private int getInt(Map<String, Object> map, String key, int def) {
		Object value = map.get(key);
		if (value instanceof Number) return ((Number) value).intValue();
		if (value instanceof String && !((String) value).isEmpty())
			return Integer.parseInt((String) value);
		return def;
	}

	private enum HttpMethod { GET, POST, DELETE }
}
