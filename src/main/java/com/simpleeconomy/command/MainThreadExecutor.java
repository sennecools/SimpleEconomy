package com.simpleeconomy.command;

import com.simpleeconomy.SimpleEconomy;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.TickTask;

import java.util.Objects;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executor;

/** Runs economy callbacks on the server thread only; once ticking stops, {@link #close()} drains them there. */
final class MainThreadExecutor implements Executor {

    /** The server thread: who it is and how to wake it with a task. */
    interface Host {
        boolean isMainThread();

        void post(Runnable task);
    }

    private final Host host;
    private final Queue<Runnable> pending = new ConcurrentLinkedQueue<>();
    private final Queue<Runnable> nextTick = new ConcurrentLinkedQueue<>();
    private final Executor nextTickExecutor = this::executeNextTick;
    private volatile boolean stopping;
    private volatile boolean closed;
    private boolean draining;

    MainThreadExecutor(Host host) {
        this.host = Objects.requireNonNull(host, "host");
    }

    static MainThreadExecutor forServer(MinecraftServer server) {
        return new MainThreadExecutor(new Host() {
            @Override
            public boolean isMainThread() {
                return server.isSameThread();
            }

            @Override
            public void post(Runnable task) {
                // tell()/schedule() always queue; execute() would run inline on the caller once the server is stopped
                //? if >=1.21.2 {
                /*server.schedule(new TickTask(server.getTickCount(), task));*/
                //?} else {
                server.tell(new TickTask(server.getTickCount(), task));
                //?}
            }
        });
    }

    @Override
    public void execute(Runnable task) {
        accept(pending, Objects.requireNonNull(task, "task"));
        if (!stopping) {
            host.post(this::runOne);
        }
    }

    /** Runs tasks at the start of the next server tick; while stopping they join the ordinary queue. */
    Executor nextTick() {
        return nextTickExecutor;
    }

    /** Server thread, start of each tick: runs the next-tick tasks queued before this tick began. */
    void tick() {
        requireMainThread();
        for (int due = nextTick.size(); due > 0; due--) {
            Runnable task = nextTick.poll();
            if (task == null) {
                return;
            }
            run(task);
        }
    }

    /** Server thread: stops posting to the server (it no longer ticks) and runs everything queued so far. */
    void beginStopping() {
        requireMainThread();
        stopping = true;
        drain();
    }

    /** Server thread, after storage has shut down: runs every remaining task, then runs later ones inline. */
    void close() {
        requireMainThread();
        stopping = true;
        closed = true;
        drain();
    }

    private void executeNextTick(Runnable task) {
        Objects.requireNonNull(task, "task");
        if (stopping) {
            execute(task);
        } else {
            accept(nextTick, task);
        }
    }

    private void accept(Queue<Runnable> queue, Runnable task) {
        queue.add(task);
        if (!closed) {
            return;
        }
        if (host.isMainThread()) {
            drain();
        } else if (queue.remove(task)) {
            SimpleEconomy.LOGGER.error("Economy callback submitted from {} after shutdown was dropped",
                    Thread.currentThread().getName());
        }
    }

    private void drain() {
        if (draining) {
            return;
        }
        draining = true;
        try {
            Runnable task;
            while ((task = pending.poll()) != null || (task = nextTick.poll()) != null) {
                run(task);
            }
        } finally {
            draining = false;
        }
    }

    private void runOne() {
        Runnable task = pending.poll();
        if (task != null) {
            run(task);
        }
    }

    private void requireMainThread() {
        if (!host.isMainThread()) {
            throw new IllegalStateException("must be called on the server thread");
        }
    }

    private static void run(Runnable task) {
        try {
            task.run();
        } catch (RuntimeException e) {
            SimpleEconomy.LOGGER.error("Economy task failed", e);
        }
    }
}
