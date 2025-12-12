package edu.cornell.cs.sam.web;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Compact JSON helper that supports the subset of JSON used by the SaM web UI.
 */
public final class SimpleJson {
	private SimpleJson() {
	}

	public static Map<String, Object> parseObject(String json) throws IOException {
		Parser parser = new Parser(json);
		Map<String, Object> result = parser.parseObject();
		parser.ensureEOF();
		return result;
	}

	public static String stringify(Object value) {
		StringBuilder sb = new StringBuilder();
		writeValue(sb, value);
		return sb.toString();
	}

	private static void writeValue(StringBuilder sb, Object value) {
		if (value == null) {
			sb.append("null");
		}
		else if (value instanceof String) {
			writeString(sb, (String) value);
		}
		else if (value instanceof Number) {
			sb.append(value.toString());
		}
		else if (value instanceof Boolean) {
			sb.append(((Boolean) value).booleanValue() ? "true" : "false");
		}
		else if (value instanceof Map<?, ?>) {
			sb.append('{');
			boolean first = true;
			for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
				if (!first) sb.append(',');
				first = false;
				writeString(sb, String.valueOf(entry.getKey()));
				sb.append(':');
				writeValue(sb, entry.getValue());
			}
			sb.append('}');
		}
		else if (value instanceof List<?>) {
			sb.append('[');
			boolean first = true;
			for (Object element : (List<?>) value) {
				if (!first) sb.append(',');
				first = false;
				writeValue(sb, element);
			}
			sb.append(']');
		}
		else {
			writeString(sb, String.valueOf(value));
		}
	}

	private static void writeString(StringBuilder sb, String value) {
		sb.append('"');
		for (int i = 0; i < value.length(); i++) {
			char ch = value.charAt(i);
			switch (ch) {
				case '\\':
					sb.append("\\\\");
					break;
				case '"':
					sb.append("\\\"");
					break;
				case '\b':
					sb.append("\\b");
					break;
				case '\f':
					sb.append("\\f");
					break;
				case '\n':
					sb.append("\\n");
					break;
				case '\r':
					sb.append("\\r");
					break;
				case '\t':
					sb.append("\\t");
					break;
				default:
					if (ch < 0x20) {
						sb.append(String.format("\\u%04x", (int) ch));
					}
					else {
						sb.append(ch);
					}
			}
		}
		sb.append('"');
	}

	private static final class Parser {
		private final String text;
		private int pos = 0;

		Parser(String text) {
			this.text = (text == null) ? "" : text.trim();
		}

		Map<String, Object> parseObject() throws IOException {
			skipWhitespace();
			expect('{');
			Map<String, Object> result = new LinkedHashMap<String, Object>();
			skipWhitespace();
			if (peek('}')) {
				pos++;
				return result;
			}
			while (true) {
				skipWhitespace();
				String key = parseString();
				skipWhitespace();
				expect(':');
				skipWhitespace();
				Object value = parseValue();
				result.put(key, value);
				skipWhitespace();
				if (peek(',')) {
					pos++;
					continue;
				}
				if (peek('}')) {
					pos++;
					break;
				}
				throw error("Expected ',' or '}'");
			}
			return result;
		}

		List<Object> parseArray() throws IOException {
			skipWhitespace();
			expect('[');
			List<Object> list = new ArrayList<Object>();
			skipWhitespace();
			if (peek(']')) {
				pos++;
				return list;
			}
			while (true) {
				skipWhitespace();
				list.add(parseValue());
				skipWhitespace();
				if (peek(',')) {
					pos++;
					continue;
				}
				if (peek(']')) {
					pos++;
					break;
				}
				throw error("Expected ',' or ']'");
			}
			return list;
		}

		Object parseValue() throws IOException {
			skipWhitespace();
			if (pos >= text.length()) throw error("Unexpected end of input");
			char ch = text.charAt(pos);
			switch (ch) {
				case '{':
					return parseObject();
				case '[':
					return parseArray();
				case '"':
					return parseString();
				case 't':
					return parseLiteral("true", Boolean.TRUE);
				case 'f':
					return parseLiteral("false", Boolean.FALSE);
				case 'n':
					return parseLiteral("null", null);
				default:
					return parseNumber();
			}
		}

		String parseString() throws IOException {
			expect('"');
			StringBuilder sb = new StringBuilder();
			while (pos < text.length()) {
				char ch = text.charAt(pos++);
				if (ch == '"') return sb.toString();
				if (ch == '\\') {
					if (pos >= text.length()) throw error("Invalid escape sequence");
					char esc = text.charAt(pos++);
					switch (esc) {
						case '"': sb.append('"'); break;
						case '\\': sb.append('\\'); break;
						case '/': sb.append('/'); break;
						case 'b': sb.append('\b'); break;
						case 'f': sb.append('\f'); break;
						case 'n': sb.append('\n'); break;
						case 'r': sb.append('\r'); break;
						case 't': sb.append('\t'); break;
						case 'u':
							if (pos + 4 > text.length()) throw error("Invalid unicode escape");
							String hex = text.substring(pos, pos + 4);
							pos += 4;
							char unicode = (char) Integer.parseInt(hex, 16);
							sb.append(unicode);
							break;
						default:
							throw error("Invalid escape sequence");
					}
				}
				else {
					sb.append(ch);
				}
			}
			throw error("Unterminated string");
		}

		Object parseNumber() throws IOException {
			int start = pos;
			if (peek('-')) pos++;
			while (pos < text.length() && Character.isDigit(text.charAt(pos))) pos++;
			if (peek('.')) {
				pos++;
				while (pos < text.length() && Character.isDigit(text.charAt(pos))) pos++;
			}
			if (peek('e') || peek('E')) {
				pos++;
				if (peek('-') || peek('+')) pos++;
				while (pos < text.length() && Character.isDigit(text.charAt(pos))) pos++;
			}
			String literal = text.substring(start, pos);
			try {
				if (literal.indexOf('.') >= 0 || literal.indexOf('e') >= 0 || literal.indexOf('E') >= 0)
					return Double.valueOf(Double.parseDouble(literal));
				return Long.valueOf(Long.parseLong(literal));
			}
			catch (NumberFormatException e) {
				throw error("Invalid number literal");
			}
		}

		Object parseLiteral(String literal, Object value) throws IOException {
			if (!text.startsWith(literal, pos)) throw error("Unexpected token");
			pos += literal.length();
			return value;
		}

		void ensureEOF() throws IOException {
			skipWhitespace();
			if (pos != text.length()) throw error("Unexpected trailing data");
		}

		void expect(char expected) throws IOException {
			skipWhitespace();
			if (!peek(expected)) throw error("Expected '" + expected + "'");
			pos++;
		}

		boolean peek(char ch) {
			return pos < text.length() && text.charAt(pos) == ch;
		}

		void skipWhitespace() {
			while (pos < text.length()) {
				char ch = text.charAt(pos);
				if (ch == ' ' || ch == '\n' || ch == '\r' || ch == '\t') pos++;
				else break;
			}
		}

		IOException error(String message) {
			return new IOException(message + " at position " + pos);
		}
	}
}
