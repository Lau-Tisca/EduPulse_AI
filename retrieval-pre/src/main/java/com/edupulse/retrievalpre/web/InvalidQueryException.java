package com.edupulse.retrievalpre.web;

/**
 * Thrown when the "q" query parameter is blank or too long.
 * FilterExceptionHandler turns it into an HTTP 400 response.
 */
public class InvalidQueryException extends RuntimeException {

    public InvalidQueryException(String message) {
        super(message);
    }
}
