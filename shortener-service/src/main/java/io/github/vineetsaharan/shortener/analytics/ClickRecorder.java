package io.github.vineetsaharan.shortener.analytics;

import io.github.vineetsaharan.shortener.common.ShortenerProperties;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Records clicks off the redirect path. {@link #record} only enqueues and returns immediately; a single background
 * worker writes to the database. If the queue is full the click is dropped and counted: losing an analytics event
 * is acceptable, making a redirect wait (or fail) because analytics is slow is not. That is the
 * availability-over-consistency rule applied to this feature.
 *
 * <p>Events still queued when the process dies are lost; the queue is in memory by design. A durable log such as
 * Kafka would remove that gap at scale and is described in the architecture notes.
 */
@Component
public class ClickRecorder {

    private static final Logger log = LoggerFactory.getLogger(ClickRecorder.class);

    private final ClickStore store;
    private final TransactionTemplate transactions;
    private final BlockingQueue<ClickEvent> queue;
    private final AtomicInteger inFlight = new AtomicInteger();
    private final Counter recorded;
    private final Counter dropped;
    private final Counter failed;
    private volatile boolean running;
    private Thread worker;

    public ClickRecorder(ClickStore store, PlatformTransactionManager transactionManager,
                         ShortenerProperties properties, MeterRegistry meters) {
        this.store = store;
        this.transactions = new TransactionTemplate(transactionManager);
        this.queue = new ArrayBlockingQueue<>(properties.analytics().queueCapacity());
        this.recorded = meters.counter("shortener.clicks.recorded");
        this.dropped = meters.counter("shortener.clicks.dropped");
        this.failed = meters.counter("shortener.clicks.failed");
        Gauge.builder("shortener.clicks.queue.size", queue, BlockingQueue::size).register(meters);
    }

    @PostConstruct
    void start() {
        running = true;
        worker = Thread.ofPlatform().name("click-recorder").daemon(true).start(this::runWorker);
    }

    @PreDestroy
    void stop() throws InterruptedException {
        running = false;
        if (worker != null) {
            worker.interrupt();
            worker.join(Duration.ofSeconds(5));
        }
        ClickEvent leftover;
        while ((leftover = queue.poll()) != null) {
            write(leftover);
        }
    }

    /** Never blocks and never throws. Returns false if the click was dropped because the queue is full. */
    public boolean record(ClickEvent event) {
        inFlight.incrementAndGet();
        if (queue.offer(event)) {
            return true;
        }
        inFlight.decrementAndGet();
        dropped.increment();
        return false;
    }

    /** Waits until every click accepted so far has been written (or failed). For tests and orderly shutdown. */
    public boolean awaitIdle(Duration timeout) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (inFlight.get() > 0) {
            if (System.nanoTime() > deadline) {
                return false;
            }
            TimeUnit.MILLISECONDS.sleep(5);
        }
        return true;
    }

    private void runWorker() {
        while (running) {
            try {
                ClickEvent event = queue.poll(500, TimeUnit.MILLISECONDS);
                if (event != null) {
                    write(event);
                }
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    private void write(ClickEvent event) {
        try {
            transactions.executeWithoutResult(status -> store.record(event));
            recorded.increment();
        } catch (RuntimeException e) {
            // A click that cannot be stored must not take the worker down; count it and keep going.
            failed.increment();
            log.warn("Could not record click for {}: {}", event.shortCode(), e.toString());
        } finally {
            inFlight.decrementAndGet();
        }
    }
}
