package com.github.manevolent.atlas.protocol.uds;

import com.github.manevolent.atlas.protocol.uds.response.UDSNegativeResponse;
import com.google.common.collect.Streams;
import org.checkerframework.checker.units.qual.A;

import java.io.Closeable;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;

public abstract class UDSTransaction<Q extends UDSRequest<T>, T extends UDSResponse> implements Closeable {
    public static final int DEFAULT_TIMEOUT_MILLIS = 2_000;

    private final Class<Q> requestClass;
    private final boolean responseExpected;
    private final List<T> responses = new ArrayList<>();
    private IOException exception;

    public UDSTransaction(Class<Q> requestClass, boolean responseExpected) {
        this.requestClass = requestClass;
        this.responseExpected = responseExpected;
    }

    public boolean isResponseExpected() {
        return responseExpected;
    }

    /**
     * Peeks at the oldest, or first received response, if available.
     * @return oldest, or first received response.
     */
    public T peekFirst() {
        synchronized (this) {
            return responses.isEmpty() ? null : responses.getFirst();
        }
    }

    /**
     * Peeks at the newest, or last received response, if available.
     * @return newest, or last received response.
     */
    public T peekLast() {
        synchronized (this) {
            return responses.isEmpty() ? null : responses.getLast();
        }
    }

    /**
     * Peeks at all responses received.
     * @return all immediately available, queued responses.
     */
    public List<T> peekAll() {
        synchronized (this) {
            return Collections.unmodifiableList(responses);
        }
    }

    /**
     * Gets the negative response object, if one exists.
     * @return negative response
     */
    public UDSNegativeResponse getNegativeResponse() {
        return exception != null && exception instanceof UDSNegativeResponseException nre ? nre.getResponse() : null;
    }

    /**
     * From the perspective of the supplier (receiver), supply a response message to the transaction invoker.
     * @param response response message to immediately supply.
     */
    public void supply(T response) {
        synchronized (this) {
            this.responses.add(response);
            this.notify();
        }
    }

    /**
     * From the perspective of the supplier (receiver), supply an exception to the transaction invoker.
     * @param exception exception to immediately supply.
     */
    public void supplyException(UDSNegativeResponse exception) {
        supplyException(new UDSNegativeResponseException(exception));
    }

    /**
     * From the perspective of the supplier (receiver), supply an exception to the transaction invoker.
     * @param exception exception to immediately supply.
     */
    public void supplyException(IOException exception) {
        synchronized (this) {
            this.exception = exception;
            this.notifyAll();
        }
    }

    /**
     * Gets the next reply to the transaction.
     *
     * @param timeUnit time unit.
     * @param duration duration to receive the first response message, of the prior time unit.
     * @return transaction result.
     * @throws IOException if there was a problem with the transaction.
     * @throws InterruptedException if waiting for a transaction response was interrupted.
     * @throws TimeoutException if a timeout was encountered while waiting for the transaction to receive a response.
     */
    public T get(long duration, TimeUnit timeUnit) throws InterruptedException, IOException, TimeoutException {
        return get(timeUnit.toMillis(duration));
    }

    /**
     * Gets the next reply to the transaction.
     *
     * @param timeoutMillis timeout to receive the first response message, in milliseconds.
     * @return transaction result, or null if no response is expected.
     * @throws IOException if there was a problem with the transaction.
     * @throws InterruptedException if waiting for a transaction response was interrupted.
     * @throws TimeoutException if a timeout was encountered while waiting for the transaction to receive a response.
     */
    public T get(long timeoutMillis) throws IOException, InterruptedException, TimeoutException {
        if (!responseExpected) {
            return null;
        }

        if (exception != null) {
            throw exception;
        }

        synchronized (this) {
            long start = System.currentTimeMillis();
            while (System.currentTimeMillis() - start < timeoutMillis
                    && this.responses.isEmpty() && exception == null) {
                this.wait(timeoutMillis);
            }

            if (System.currentTimeMillis() - start >= timeoutMillis) {
                throw new TimeoutException("Timeout waiting for response to " + requestClass.getSimpleName());
            }

            if (exception != null) {
                // Re-throwing the exception ensures we get both halves of the stack trace
                if (exception instanceof UDSNegativeResponseException nre) {
                    throw new UDSNegativeResponseException(nre);
                } else {
                    throw new IOException(exception);
                }
            }

            return this.responses.removeFirst();
        }
    }

    /**
     * Gets the next result to the message, waiting for a default time of 2 seconds.
     * @return transaction result.
     * @throws IOException if there was a problem with the transaction.
     * @throws InterruptedException if waiting for a transaction response was interrupted.
     * @throws TimeoutException if a timeout was encountered while waiting for the transaction to receive a response.
     */
    public T get() throws IOException, InterruptedException, TimeoutException {
        return get(DEFAULT_TIMEOUT_MILLIS);
    }

    /**
     * Waits for any response in the transaction, but does not throw any exceptions if failures are encountered.
     * Waits indefinitely.
     * @throws TimeoutException if a timeout occurred waiting for any response to the state.
     */
    public void join() throws InterruptedException {
        try {
            join(Integer.MAX_VALUE);
        } catch (TimeoutException e) {
            // This is a bug if this is thrown
            throw new RuntimeException("A timeout was encountered that should never occur", e);
        }
    }

    /**
     * Waits for any response in the transaction, but does not throw any exceptions if failures are encountered.
     * @param timeout if a timeout occurred waiting for any response to the state.
     * @throws TimeoutException if a timeout occurred waiting for any response to the state.
     */
    public void join(long timeout) throws TimeoutException, InterruptedException {
        try {
            get(timeout);
        } catch (IOException e) {
            // Ignored
        }
    }

    /**
     * Waits for any response in the transaction, but does not throw any exceptions if failures are encountered.
     * @throws TimeoutException if a timeout occurred waiting for any response to the state.
     */
    public void join(long duration, TimeUnit unit) throws TimeoutException, InterruptedException {
        try {
            get(duration, unit);
        } catch (IOException e) {
            // Ignored
        }
    }

    /**
     * Streams responses from the receiver, up until any negative responses are received.
     * @param timeout timeout to wait for any single response.
     * @param count expected number of responses to receive.
     * @return
     */
    public Stream<T> stream(long timeout, int count) {
        return Streams.stream(new Iterator<T>() {
            int i = 0;

            @Override
            public boolean hasNext() {
                return i < count;
            }

            @Override
            public T next() {
                try {
                    T response = get(timeout);
                    i ++;
                    return response;
                } catch (InterruptedException | IOException | TimeoutException e) {
                    throw new RuntimeException(e);
                }
            }
        });
    }

    /**
     * Collects any responses received in this transaction, including any negative responses.
     * @param timeout timeout to wait for any single response.
     * @return a list of all collected responses during the method invocation.
     * @throws InterruptedException if waiting for a transaction response was interrupted.
     * @throws IOException if a reception error was encountered while waiting for a response.
     */
    public List<UDSResponse> collect(long timeout) throws InterruptedException, IOException {
        List<UDSResponse> responses = new ArrayList<>();

        while (true) {
            try {
                responses.add(get(timeout));
            } catch (UDSNegativeResponseException e) {
                responses.add(e.getResponse());
            } catch (TimeoutException e) {
                break;
            }
        }

        return Collections.unmodifiableList(responses);
    }

    @Override
    public void close() {
        supplyException(new IOException("transaction closed"));
        responses.clear();
    }
}
