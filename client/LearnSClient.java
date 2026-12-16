import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public class LearnSClient {

    public enum State { CONNECTING, CONNECTED, DISCONNECTED, RECONNECTING, CLOSED }

    public interface Listener {
        void onMessage(String line);

        void onStateChanged(State state, String detail);
    }

    private final String host;
    private final int port;
    private final String username;

    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private final List<Long> backoffDelays = new CopyOnWriteArrayList<>();
    private final Object writeLock = new Object();
    private final AtomicBoolean closedNotified = new AtomicBoolean(false);

    private volatile State state = State.DISCONNECTED;
    private volatile Socket socket;
    private volatile BufferedWriter writer;
    private volatile Thread worker;
    private volatile boolean closing = false;

    private volatile long initialBackoffMs = 2000;
    private volatile long maxBackoffMs = 10000;
    private volatile int connectTimeoutMs = 3000;

    private final AtomicInteger reconnects = new AtomicInteger();
    private final AtomicInteger failedAttempts = new AtomicInteger();
    private final AtomicInteger linesReceived = new AtomicInteger();
    private final AtomicInteger linesSent = new AtomicInteger();
    private volatile long lastDisconnectNanos = 0;
    private volatile long lastReconnectMs = -1;

    public LearnSClient(String host, int port, String username) {
        this.host = host;
        this.port = port;
        this.username = clean(username);
    }


    public void addListener(Listener l) { listeners.add(l); }

    public void removeListener(Listener l) { listeners.remove(l); }

    public void setBackoff(long initialMs, long maxMs) {
        this.initialBackoffMs = Math.max(1, initialMs);
        this.maxBackoffMs = Math.max(this.initialBackoffMs, maxMs);
    }

    public void setConnectTimeoutMs(int ms) { this.connectTimeoutMs = Math.max(100, ms); }

    public synchronized void connect() {
        if (worker != null) {
            throw new IllegalStateException("LearnSClient already started");
        }
        closing = false;
        Thread t = new Thread(this::runLoop, "learns-client-" + username);
        t.setDaemon(true);
        worker = t;
        t.start();
    }

    public void close() {
        if (closing) return;
        boolean wasConnected = state == State.CONNECTED;
        closing = true;
        if (wasConnected) sendLine("QUIT");
        shutdown();
    }

    public void closeAbruptly() {
        if (closing) return;
        closing = true;
        shutdown();
    }

    public void dropConnection() {
        closeQuietly(socket);
    }

    private void shutdown() {
        closeQuietly(socket);
        Thread t = worker;
        if (t != null) {
            t.interrupt();
            if (t != Thread.currentThread()) {
                try {
                    t.join(2000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }
        markClosed();
    }

    private void markClosed() {
        if (closedNotified.compareAndSet(false, true)) {
            setState(State.CLOSED, "client closed");
        }
    }

    public boolean send(String line) {
        if (state != State.CONNECTED) return false;
        return sendLine(line);
    }

    public boolean addTask(String title) {
        return send("ADD_TASK|" + clean(title));
    }

    public boolean moveTask(int id, String status) {
        return send("MOVE_TASK|" + id + "|" + clean(status));
    }

    public boolean chat(String message) {
        return send("CHAT|" + clean(message));
    }

    private boolean sendLine(String line) {
        BufferedWriter w = writer;
        if (w == null) return false;
        synchronized (writeLock) {
            try {
                w.write(line.replace('\r', ' ').replace('\n', ' '));
                w.write('\n');
                w.flush();
                linesSent.incrementAndGet();
                return true;
            } catch (IOException e) {
                closeQuietly(socket);
                return false;
            }
        }
    }

    private static String clean(String s) {
        if (s == null) return "";
        return s.replace('|', '/').replace('\r', ' ').replace('\n', ' ').trim();
    }


    private void runLoop() {
        int attempt = 0;            
        boolean everConnected = false;

        while (!closing) {
            if (attempt > 0) {
                long delay = backoffFor(attempt);
                backoffDelays.add(delay);
                setState(State.RECONNECTING, "retry #" + attempt + " in " + delay + " ms");
                if (!sleep(delay)) break;
            } else {
                setState(State.CONNECTING, "connecting to " + host + ":" + port);
            }

            boolean established = false;
            String reason = "unknown";
            Socket s = new Socket();
            try {
                s.connect(new InetSocketAddress(host, port), connectTimeoutMs);
                s.setTcpNoDelay(true);
                socket = s;
                BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                writer = new BufferedWriter(new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8));

                established = true;
                if (everConnected) {
                    reconnects.incrementAndGet();
                    lastReconnectMs = (System.nanoTime() - lastDisconnectNanos) / 1_000_000;
                }
                everConnected = true;
                backoffDelays.clear();

                sendLine("LOGIN|" + username);              
                setState(State.CONNECTED, "connected to " + host + ":" + port);

                String line;
                while ((line = in.readLine()) != null) {
                    linesReceived.incrementAndGet();
                    fireMessage(line);
                }
                reason = "server closed the connection (EOF)";
            } catch (IOException e) {
                reason = e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
            } finally {
                closeQuietly(s);
                writer = null;
                socket = null;
            }

            if (closing) break;

            if (established) {
                lastDisconnectNanos = System.nanoTime();
                setState(State.DISCONNECTED, reason);
            } else {
                failedAttempts.incrementAndGet();
            }
            attempt = attempt + 1;      
        }
        markClosed();
    }

    private long backoffFor(int attempt) {
        long d = initialBackoffMs << Math.min(attempt - 1, 20);
        return Math.min(d, maxBackoffMs);
    }

    private boolean sleep(long ms) {
        try {
            Thread.sleep(ms);
            return !closing;
        } catch (InterruptedException e) {
            return false;
        }
    }

    private void fireMessage(String line) {
        for (Listener l : listeners) {
            try {
                l.onMessage(line);
            } catch (RuntimeException ex) {
                System.err.println("[LearnSClient] listener error in onMessage: " + ex);
            }
        }
    }

    private void setState(State s, String detail) {
        state = s;
        for (Listener l : listeners) {
            try {
                l.onStateChanged(s, detail);
            } catch (RuntimeException ex) {
                System.err.println("[LearnSClient] listener error in onStateChanged: " + ex);
            }
        }
    }

    private static void closeQuietly(Socket s) {
        if (s == null) return;
        try {
            s.close();
        } catch (IOException ignored) {
            
        }
    }

    public State getState() { return state; }
    public boolean isConnected() { return state == State.CONNECTED; }
    public String getUsername() { return username; }
    public long getInitialBackoffMs() { return initialBackoffMs; }
    public long getMaxBackoffMs() { return maxBackoffMs; }

    public int getReconnectCount() { return reconnects.get(); }

    public int getFailedAttempts() { return failedAttempts.get(); }

    public int getLinesReceived() { return linesReceived.get(); }
    public int getLinesSent() { return linesSent.get(); }

    public long getLastReconnectMs() { return lastReconnectMs; }

    public List<Long> getBackoffDelaysMs() { return new ArrayList<>(backoffDelays); }
}