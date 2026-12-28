package io.webhookrelay.endpoint;

public class InvalidTargetException extends RuntimeException {
    public InvalidTargetException(String message) {
        super(message);
    }
}
