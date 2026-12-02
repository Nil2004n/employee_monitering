package com.keyring.sync;

import java.io.IOException;

/** A second upload run is already in progress. Retryable, never fatal. */
public class UploadBusyException extends IOException {
    public UploadBusyException(String message) {
        super(message);
    }
}
