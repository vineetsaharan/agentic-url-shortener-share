package io.github.vineetsaharan.shortener.analytics;

import io.github.vineetsaharan.shortener.common.ShortenerProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

class ClickRecorderTest {

    private static final Instant NOW = Instant.parse("2026-10-24T12:00:00Z");

    private ClickStore store;
    private SimpleMeterRegistry meters;
    private ClickRecorder recorder;

    private static ClickEvent click(String code) {
        return new ClickEvent(code, NOW, "DE", "news.example.org");
    }

    private ClickRecorder recorder(int capacity) {
        ShortenerProperties properties = new ShortenerProperties("http://short.test", new ShortenerProperties.Code(100),
                new ShortenerProperties.Auth("", Duration.ofMinutes(15), 5, Duration.ofMinutes(15), 4),
                new ShortenerProperties.Analytics(capacity),
                new ShortenerProperties.Cache(100, Duration.ofMinutes(1), Duration.ofSeconds(1)));
        ClickRecorder created = new ClickRecorder(store, mock(PlatformTransactionManager.class), properties, meters);
        created.start();
        return created;
    }

    @BeforeEach
    void setUp() {
        store = mock(ClickStore.class);
        meters = new SimpleMeterRegistry();
    }

    @AfterEach
    void tearDown() throws InterruptedException {
        if (recorder != null) {
            recorder.stop();
        }
    }

    @Test
    void acceptedClicksAreWrittenInTheBackground() throws Exception {
        List<String> written = new CopyOnWriteArrayList<>();
        doAnswer(invocation -> written.add(((ClickEvent) invocation.getArgument(0)).shortCode()))
                .when(store).record(any());
        recorder = recorder(100);

        assertThat(recorder.record(click("aaa1111"))).isTrue();
        assertThat(recorder.record(click("bbb2222"))).isTrue();

        assertThat(recorder.awaitIdle(Duration.ofSeconds(5))).isTrue();
        assertThat(written).containsExactlyInAnyOrder("aaa1111", "bbb2222");
        assertThat(meters.counter("shortener.clicks.recorded").count()).isEqualTo(2.0);
    }

    @Test
    void aFullQueueDropsClicksInsteadOfBlockingTheCaller() throws Exception {
        CountDownLatch workerBusy = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(invocation -> {
            workerBusy.countDown();
            release.await(10, TimeUnit.SECONDS);
            return null;
        }).when(store).record(any());
        recorder = recorder(2);

        recorder.record(click("first11"));
        assertThat(workerBusy.await(5, TimeUnit.SECONDS)).isTrue();
        long start = System.nanoTime();
        boolean second = recorder.record(click("second1"));
        boolean third = recorder.record(click("third11"));
        boolean fourth = recorder.record(click("fourth1"));
        Duration callerWait = Duration.ofNanos(System.nanoTime() - start);

        assertThat(second).isTrue();
        assertThat(third).isTrue();
        assertThat(fourth).as("queue of 2 is full, so the click is dropped").isFalse();
        assertThat(callerWait).as("recording must never make a redirect wait").isLessThan(Duration.ofMillis(200));
        assertThat(meters.counter("shortener.clicks.dropped").count()).isEqualTo(1.0);

        release.countDown();
        assertThat(recorder.awaitIdle(Duration.ofSeconds(5))).isTrue();
        assertThat(meters.counter("shortener.clicks.recorded").count()).isEqualTo(3.0);
    }

    @Test
    void aFailingWriteIsCountedAndDoesNotStopTheWorker() throws Exception {
        List<String> written = new CopyOnWriteArrayList<>();
        doThrow(new IllegalStateException("database down")).doAnswer(invocation -> written.add("ok"))
                .when(store).record(any());
        recorder = recorder(100);

        recorder.record(click("aaa1111"));
        recorder.record(click("bbb2222"));

        assertThat(recorder.awaitIdle(Duration.ofSeconds(5))).isTrue();
        assertThat(written).containsExactly("ok");
        assertThat(meters.counter("shortener.clicks.failed").count()).isEqualTo(1.0);
        assertThat(meters.counter("shortener.clicks.recorded").count()).isEqualTo(1.0);
    }
}
