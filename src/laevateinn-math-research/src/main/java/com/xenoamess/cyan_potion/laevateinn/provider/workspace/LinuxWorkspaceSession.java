package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import java.io.IOException;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static com.xenoamess.cyan_potion.laevateinn.provider.workspace.LinuxResearchProcess.INVALID;
import static com.xenoamess.cyan_potion.laevateinn.provider.workspace.LinuxResearchProcess.UNAVAILABLE;

/** Owns only the pipes and lifetime of an already launched bubblewrap monitor. */
final class LinuxWorkspaceSession implements WorkspaceSession {
    private final Process child;
    private final BooleanSupplier valid;
    private final long deadline;
    private final LinuxResearchProcess.Capture capture = new LinuxResearchProcess.Capture();
    private final WorkspaceInput input = new WorkspaceInput();
    private final Thread reader, writer, supervisor;
    private volatile boolean closed, failed, stopping, finished;
    private boolean timedOut;
    private int exit = -1;

    LinuxWorkspaceSession(Process child, int timeoutMillis, int maxOutputBytes, BooleanSupplier valid) {
        this.child = child;
        this.valid = valid;
        deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        // A pipe read and a full stdin write may both block in the OS. Keep the supervisor independent.
        reader = Thread.ofPlatform().daemon().unstarted(() -> receive(maxOutputBytes));
        writer = Thread.ofPlatform().daemon().unstarted(this::send);
        supervisor = Thread.ofPlatform().daemon().unstarted(this::supervise);
        try {
            reader.start();
            writer.start();
            supervisor.start();
        } catch (RuntimeException | Error failure) {
            cancel();
            throw failure;
        }
    }

    private boolean authorized() {
        try { return valid.getAsBoolean(); }
        catch (RuntimeException unavailable) { return false; }
    }

    private void checkInput() throws IOException {
        if (closed || failed || Thread.currentThread().isInterrupted() || !authorized()) {
            close();
            throw new IOException(INVALID);
        }
    }

    private void receive(int limit) {
        try (var stream = child.getInputStream()) {
            capture.read(stream, limit);
            if (!capture.ready && !stopping) failed = true;
        } catch (IOException lost) {
            if (!stopping) failed = true;
        }
    }

    private void send() {
        try (var sink = child.getOutputStream()) {
            synchronized (capture) {
                while (!closed && !stopping && !failed && !capture.ready) capture.wait();
            }
            while (!closed && !stopping && !failed) {
                byte[] bytes = input.take();
                if (bytes == null || closed || stopping || failed) return;
                sink.write(bytes);
                sink.flush();
                input.done(bytes);
            }
        } catch (IOException | InterruptedException lost) {
            if (!stopping && child.isAlive()) failed = true;
        }
    }

    @Override public void write(String text) throws IOException {
        checkInput();
        input.write(text);
    }

    @Override public void endInput() throws IOException {
        checkInput();
        input.endInput();
    }

    private void supervise() {
        try {
            long recheck = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
            while (!closed && !failed && child.isAlive()) {
                long now = System.nanoTime();
                if (now - deadline >= 0) {
                    timedOut = true;
                    break;
                }
                if (now - recheck >= 0) {
                    if (!authorized()) {
                        failed = true;
                        break;
                    }
                    recheck = now + TimeUnit.SECONDS.toNanos(1);
                }
                child.waitFor(Math.min(deadline - now, TimeUnit.MILLISECONDS.toNanos(50)), TimeUnit.NANOSECONDS);
            }
        } catch (InterruptedException cancelled) {
            failed = true;
        } finally {
            stopping = true;
            input.clear();
            synchronized (capture) { capture.notifyAll(); }
            try {
                // Kill the monitor (and its PID namespace) before waiting for a blocked pipe to unwind.
                LinuxResearchProcess.stop(child);
                reader.join(2000);
                writer.join(2000);
                if (reader.isAlive() || writer.isAlive() || !timedOut && !capture.ready) failed = true;
                if (!timedOut) exit = child.exitValue();
            } catch (IOException | InterruptedException | RuntimeException unavailable) {
                failed = true;
            } finally {
                synchronized (capture) {
                    finished = true;
                    capture.notifyAll();
                }
            }
        }
    }

    @Override public Update read(int waitMillis) throws IOException, InterruptedException {
        if (waitMillis < 0) throw new IOException(INVALID);
        try {
            if (Thread.interrupted()) throw new InterruptedException();
            if (closed || failed || !authorized()) throw new IOException(INVALID);
            Update update = await(waitMillis);
            if (Thread.interrupted()) throw new InterruptedException();
            if (closed || failed || !authorized()) throw new IOException(INVALID);
            return update;
        } catch (IOException | InterruptedException failure) {
            try { close(); }
            catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    private Update await(int waitMillis) throws IOException, InterruptedException {
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(waitMillis);
        synchronized (capture) {
            while (true) {
                if (closed || failed) throw new IOException(UNAVAILABLE);
                String text = capture.take(finished || capture.truncated);
                if (finished) return new Update(text, exit, timedOut, capture.truncated);
                long left = end - System.nanoTime();
                if (!text.isEmpty() || left <= 0) return new Update(text, null, false, capture.truncated);
                TimeUnit.NANOSECONDS.timedWait(capture, left);
            }
        }
    }

    @Override public boolean done() { return finished; }

    private void cancel() {
        closed = true;
        input.clear();
        synchronized (capture) { capture.notifyAll(); }
    }

    @Override public void close() throws IOException {
        cancel();
        boolean interrupted = Thread.interrupted();
        try {
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(7);
            while (supervisor.isAlive() && System.nanoTime() - end < 0) {
                try { supervisor.join(100); }
                catch (InterruptedException cancelled) { interrupted = true; }
            }
            if (supervisor.isAlive() || child.isAlive() || reader.isAlive() || writer.isAlive())
                throw new IOException(UNAVAILABLE);
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }
}
