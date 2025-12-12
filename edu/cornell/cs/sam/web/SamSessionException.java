package edu.cornell.cs.sam.web;

/**
 * Represents recoverable errors raised while managing a SaM web session.
 */
public class SamSessionException extends Exception {
	public SamSessionException(String message) {
		super(message);
	}

	public SamSessionException(String message, Throwable cause) {
		super(message, cause);
	}
}
