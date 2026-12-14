package com.simpleeconomy.command;

import com.simpleeconomy.config.EconomyConfig;
import com.simpleeconomy.storage.DbExecutor;
import com.simpleeconomy.storage.StorageException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MainThreadExecutorTest {

    @TempDir
    Path dir;

    private final Thread main = Thread.currentThread();
    private final Queue<Runnable> posted = new ArrayDeque<>();
    private final List<Thread> ranOn = new CopyOnWriteArrayList<>();
    private final MainThreadExecutor executor = new MainThreadExecutor(new MainThreadExecutor.Host() {
        @Override
        public boolean isMainThread() {
            return Thread.currentThread() == main;
        }

        @Override
        public void post(Runnable task) {
            synchronized (posted) {
                posted.add(task);
            }
        }
    });

    private void runPosted() {
        while (true) {
            Runnable task;
            synchronized (posted) {
                task = posted.poll();
            }
            if (task == null) {
                return;
            }
            task.run();
        }
    }

    private Runnable record() {
        return () -> ranOn.add(Thread.currentThread());
    }

    private static void onThread(Runnable body) throws InterruptedException {
        Thread thread = new Thread(body, "test-off-thread");
        thread.start();
        thread.join(TimeUnit.SECONDS.toMillis(10));
        assertFalse(thread.isAlive());
    }

    @Test
    void executeQueuesAndRunsOnlyWhenTheServerRunsThePostedTask() {
        executor.execute(record());
        assertEquals(List.of(), ranOn);
        runPosted();
        assertEquals(List.of(main), ranOn);
    }

    @Test
    void nextTickTasksWaitForTheFollowingTick() {
        AtomicInteger attempts = new AtomicInteger();
        Runnable[] retry = new Runnable[1];
        retry[0] = () -> {
            if (attempts.incrementAndGet() < 3) {
                executor.nextTick().execute(retry[0]);
            }
        };
        executor.nextTick().execute(retry[0]);
        runPosted();
        assertEquals(0, attempts.get());
        executor.tick();
        assertEquals(1, attempts.get());
        executor.tick();
        assertEquals(2, attempts.get());
        executor.tick();
        executor.tick();
        assertEquals(3, attempts.get());
    }

    @Test
    void callbacksSubmittedOffThreadDuringShutdownRunOnTheServerThreadAtClose() throws Exception {
        executor.beginStopping();
        onThread(() -> {
            executor.execute(record());
            executor.nextTick().execute(record());
        });
        runPosted();
        assertEquals(List.of(), ranOn);
        executor.close();
        assertEquals(List.of(main, main), ranOn);
    }

    @Test
    void beginStoppingRunsQueuedWorkIncludingNextTickTasks() {
        executor.execute(record());
        executor.nextTick().execute(record());
        executor.beginStopping();
        assertEquals(List.of(main, main), ranOn);
        executor.nextTick().execute(record());
        assertEquals(2, ranOn.size());
        executor.close();
        assertEquals(List.of(main, main, main), ranOn);
    }

    @Test
    void closeDrainsTasksQueuedByDrainedTasks() {
        executor.beginStopping();
        executor.execute(() -> executor.nextTick().execute(() -> executor.execute(record())));
        executor.close();
        assertEquals(List.of(main), ranOn);
    }

    @Test
    void afterCloseServerThreadTasksRunInlineAndOffThreadTasksAreNeverRunThere() throws Exception {
        executor.close();
        executor.execute(record());
        assertEquals(List.of(main), ranOn);
        onThread(() -> executor.execute(record()));
        assertEquals(List.of(main), ranOn);
    }

    @Test
    void lifecycleCallsRequireTheServerThread() throws Exception {
        List<Throwable> failures = new ArrayList<>();
        onThread(() -> {
            failures.add(assertThrows(IllegalStateException.class, executor::tick));
            failures.add(assertThrows(IllegalStateException.class, executor::beginStopping));
            failures.add(assertThrows(IllegalStateException.class, executor::close));
        });
        assertEquals(3, failures.size());
    }

    @Test
    void storageCompletionsDuringShutdownRunOnTheServerThreadNotTheWriter() throws Exception {
        DbExecutor db = DbExecutor.open(dir.resolve("economy.sqlite"), EconomyConfig.defaults().storage(), executor,
                Clock.systemUTC());
        try {
            executor.beginStopping();
            List<Thread> completedOn = new CopyOnWriteArrayList<>();
            CompletableFuture<Thread> written = db.write("test.write", tx -> Thread.currentThread());
            CompletableFuture<Void> callback = written.thenAccept(writer -> completedOn.add(Thread.currentThread()));
            assertTrue(db.shutdown(Duration.ofSeconds(10)));
            assertFalse(callback.isDone());
            executor.close();
            assertTrue(callback.isDone());
            assertEquals(List.of(main), completedOn);
            assertTrue(written.isDone());
            assertNotSame(main, written.join());
            CompletableFuture<Integer> rejected = db.write("test.late", tx -> 1);
            assertTrue(rejected.isCompletedExceptionally());
        } finally {
            db.close();
        }
    }
}
