package com.ledgeriq.web;

/** An error whose message is safe and useful to show the user. */
public class ApiException extends RuntimeException {

    private final int status;

    public ApiException(int status, String message) {
        super(message);
        this.status = status;
    }

    public int status() {
        return status;
    }

    public static ApiException badRequest(String message) {
        return new ApiException(400, message);
    }

    public static ApiException notFound(String what) {
        return new ApiException(404, what + " not found");
    }
}
