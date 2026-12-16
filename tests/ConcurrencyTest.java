import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;


public class ConcurrencyTest {

    static final double CRIT_CONNECT_SUCCESS_PCT = 100.0;  // % of clients that complete LOGIN round trip
    static final double CRIT_CONNECT_P95_MS = 2000;        // 95th percentile connect + login latency
    static final double CRIT_TASK_RATE_MIN = 10.0;         // tasks/s accepted, persisted and broadcast to all
    static final double CRIT_MOVE_RATE_MIN = 10.0;         // task moves/s
    static final double CRIT_DELIVERY_PCT = 100.0;         // % of chat deliveries (sender x receivers)
    static final double CRIT_CHAT_P95_MS = 1000;           // 95th percentile chat latency (send -> receive)
    static final double CRIT_CHAT_DRAIN_MS = 5000;         // time between last send and last delivery
    static final double CRIT_DETECT_MAX_MS = 3000;         // server down -> client notices (slowest client)
    static final double CRIT_RECONNECT_MAX_MS = 12000;     // server up -> client reconnected (max backoff 10 s + margin)
    static final double CRIT_DROP_NOTIFY_MS = 5000;        // client crash -> remaining clients receive INFO

    static class Config {
        String host = "localhost";
        int port = 5050;
        int clients = 20;
        int tasksPerClient = 5;
        int msgsPerClient = 10;
        int chatIntervalMs = 200;      // pause between chat messages of one client (0 = pure burst)
        int downtimeSec = 20;          // how long the server stays down in S7
        String prefix = "tester";
        String root = ".";
        boolean manageServer = false;
        boolean skipServerDown = false;
        String tag;

        static Config parse(String[] args) {
            Config c = new Config();
            int positional = 0;
            for (String a : args) {
                if (!a.startsWith("--")) {
                    if (positional == 0) c.host = a;
                    else if (positional == 1) c.port = Integer.parseInt(a);
                    positional++;
                    continue;
                }
                String[] kv = a.substring(2).split("=", 2);
                String v = kv.length > 1 ? kv[1] : "true";
                switch (kv[0]) {
                    case "host": c.host = v; break;
                    case "port": c.port = Integer.parseInt(v); break;
                    case "clients": c.clients = Integer.parseInt(v); break;
                    case "tasks": c.tasksPerClient = Integer.parseInt(v); break;
                    case "msgs": c.msgsPerClient = Integer.parseInt(v); break;
                    case "chat-interval-ms": c.chatIntervalMs = Integer.parseInt(v); break;
                    case "downtime": c.downtimeSec = Integer.parseInt(v); break;
                    case "prefix": c.prefix = v; break;
                    case "root": c.root = v; break;
                    case "manage-server": c.manageServer = Boolean.parseBoolean(v); break;
                    case "skip-server-down": c.skipServerDown = Boolean.parseBoolean(v); break;
                    case "help":
                        System.out.println("Usage: ConcurrencyTest [host] [port] [--clients=20] [--tasks=5] [--msgs=10]\n"
                                + "       [--chat-interval-ms=200] [--downtime=20] [--prefix=tester] [--root=.]\n"
                                + "       [--manage-server] [--skip-server-down]");
                        System.exit(0);
                        break;
                    default:
                        System.err.println("Unknown option: " + a);
                        System.exit(2);
                }
            }
            c.tag = "LT" + c.prefix + Long.toString(System.currentTimeMillis() % 10_000_000_000L, 36);
            return c;
        }
    }

    static Config cfg;
    static List<TestClient> clients = new ArrayList<>();
    static ServerControl server;

    static class Check {
        final String id, name, criterion, actual;
        final boolean pass;

        Check(String id, String name, String criterion, String actual, boolean pass) {
            this.id = id;
            this.name = name;
            this.criterion = criterion;
            this.actual = actual;
            this.pass = pass;
        }
    }

    static class Scenario {
        final String id, title, goal;
        final List<Check> checks = new ArrayList<>();
        final Map<String, String> metrics = new LinkedHashMap<>();
        final List<String> notes = new ArrayList<>();
        long durationMs;

        Scenario(String id, String title, String goal) {
            this.id = id;
            this.title = title;
            this.goal = goal;
        }

        void check(String name, String criterion, String actual, boolean pass) {
            checks.add(new Check(id + "." + (checks.size() + 1), name, criterion, actual, pass));
        }

        void atLeast(String name, double actual, double min, String unit) {
            check(name, ">= " + fmt(min) + (unit.isEmpty() ? "" : " " + unit),
                    fmt(actual) + (unit.isEmpty() ? "" : " " + unit), !Double.isNaN(actual) && actual >= min);
        }

        void atMost(String name, double actual, double max, String unit) {
            check(name, "<= " + fmt(max) + (unit.isEmpty() ? "" : " " + unit),
                    fmt(actual) + (unit.isEmpty() ? "" : " " + unit), !Double.isNaN(actual) && actual <= max);
        }

        void metric(String k, String v) { metrics.put(k, v); }

        boolean passed() { return !checks.isEmpty() && checks.stream().allMatch(c -> c.pass); }

        long passedCount() { return checks.stream().filter(c -> c.pass).count(); }
    }

    interface Body { void run(Scenario s) throws Exception; }

    static Scenario guard(Scenario s, Body body) {
        long t0 = System.nanoTime();
        log("=== " + s.id + " " + s.title);
        try {
            body.run(s);
        } catch (Throwable t) {
            s.check("Scenario ran without exception", "no exception", t.toString(), false);
            t.printStackTrace();
        }
        s.durationMs = (System.nanoTime() - t0) / 1_000_000;
        for (Check c : s.checks) {
            log(String.format("    [%s] %s  (target %s, actual %s)", c.pass ? "PASS" : "FAIL", c.name, c.criterion, c.actual));
        }
        return s;
    }

    static class TestClient implements LearnSClient.Listener {
        final int idx;
        final String name;
        final String tag;
        final LearnSClient client;

        final Map<Integer, String> taskTitle = new ConcurrentHashMap<>();
        final Map<Integer, String> taskStatus = new ConcurrentHashMap<>();
        final Map<Integer, Integer> todoEvents = new ConcurrentHashMap<>();
        final AtomicInteger idConflicts = new AtomicInteger();

        final Map<String, Long> chatLatencyNs = new ConcurrentHashMap<>();   
        final Map<Integer, Integer> lastSeq = new ConcurrentHashMap<>();
        final AtomicInteger chatDuplicates = new AtomicInteger();
        final AtomicInteger chatOutOfOrder = new AtomicInteger();

        final AtomicInteger infoCount = new AtomicInteger();
        final AtomicInteger errorCount = new AtomicInteger();
        final AtomicInteger connectedCount = new AtomicInteger();

        volatile long connectStartNanos;
        volatile long probeAtNanos;
        volatile long disconnectDetectedNanos;
        volatile long lastConnectedNanos;

        TestClient(int idx, String name, String tag) {
            this.idx = idx;
            this.name = name;
            this.tag = tag;
            this.client = new LearnSClient(cfg.host, cfg.port, name);
            this.client.addListener(this);
        }

        void start() {
            connectStartNanos = System.nanoTime();
            client.connect();
        }

        boolean waitConnected(long ms) { return waitFor(client::isConnected, ms); }

        boolean probe(long ms) {
            if (!waitConnected(ms)) return false;
            probeAtNanos = 0;
            if (!client.chat(tag + ":probe:" + idx)) return false;
            return waitFor(() -> probeAtNanos != 0, ms);
        }

        String taskTitle(int j) { return tag + "-c" + idx + "-t" + j; }

        List<Integer> ownTaskIds() {
            String prefix = tag + "-c" + idx + "-t";
            List<Integer> ids = new ArrayList<>();
            for (Map.Entry<Integer, String> e : taskTitle.entrySet()) {
                if (e.getValue().startsWith(prefix)) ids.add(e.getKey());
            }
            return ids;
        }

        boolean allDone(int expected) {
            return taskStatus.size() == expected && taskStatus.values().stream().allMatch("DONE"::equals);
        }

        boolean hasAllChat(int senders, int seq) {
            return IntStream.rangeClosed(1, senders).allMatch(i -> chatLatencyNs.containsKey(i + ":" + seq));
        }

        void resetChatStats() {
            chatLatencyNs.clear();
            lastSeq.clear();
            chatDuplicates.set(0);
            chatOutOfOrder.set(0);
        }

        @Override
        public void onStateChanged(LearnSClient.State st, String detail) {
            long now = System.nanoTime();
            if (st == LearnSClient.State.CONNECTED) {
                lastConnectedNanos = now;
                if (connectedCount.incrementAndGet() > 1) {
                    taskTitle.clear();
                    taskStatus.clear();
                    todoEvents.clear();
                }
            } else if (st == LearnSClient.State.DISCONNECTED && disconnectDetectedNanos == 0) {
                disconnectDetectedNanos = now;
            }
        }

        @Override
        public void onMessage(String line) {
            if (line.startsWith("TASK|")) {
                String[] p = line.split("\\|", -1);
                if (p.length < 5) return;
                int id;
                try {
                    id = Integer.parseInt(p[1]);
                } catch (NumberFormatException e) {
                    return;
                }
                String title = p[2];
                if (!title.startsWith(tag + "-")) return;
                String prev = taskTitle.put(id, title);
                if (prev != null && !prev.equals(title)) idConflicts.incrementAndGet();
                taskStatus.put(id, p[3]);
                if ("TODO".equals(p[3])) todoEvents.merge(id, 1, Integer::sum);
            } else if (line.startsWith("CHAT_MSG|")) {
                String[] p = line.split("\\|", 4);
                if (p.length < 4) return;
                String msg = p[3];
                long now = System.nanoTime();
                if (msg.equals(tag + ":probe:" + idx)) {
                    probeAtNanos = now;
                } else if (msg.startsWith(tag + ":m:")) {
                    String[] f = msg.substring((tag + ":m:").length()).split(":");
                    if (f.length != 3) return;
                    try {
                        int sender = Integer.parseInt(f[0]);
                        int seq = Integer.parseInt(f[1]);
                        long sentAt = Long.parseLong(f[2]);
                        Long prev = chatLatencyNs.putIfAbsent(sender + ":" + seq, now - sentAt);
                        if (prev != null) {
                            chatDuplicates.incrementAndGet();
                        } else {
                            Integer last = lastSeq.put(sender, seq);
                            if (last != null && seq < last && seq < 9000) chatOutOfOrder.incrementAndGet();
                        }
                    } catch (NumberFormatException ignored) {
                        
                    }
                }
            } else if (line.startsWith("INFO|")) {
                infoCount.incrementAndGet();
            } else if (line.startsWith("ERROR|")) {
                errorCount.incrementAndGet();
            }
        }
    }

    static class ServerControl {
        private Process proc;
        private final BufferedReader stdin = new BufferedReader(new InputStreamReader(System.in));

        void startServer() throws Exception {
            if (cfg.manageServer) {
                String javaBin = Paths.get(System.getProperty("java.home"), "bin", "java").toString();
                String sep = File.pathSeparator;
                ProcessBuilder pb = new ProcessBuilder(javaBin, "-cp", "." + sep + "lib/*" + sep + "server",
                        "LearnSServer", String.valueOf(cfg.port));
                pb.directory(new File(cfg.root)).redirectErrorStream(true);
                File log = new File(cfg.root, "tests/reports/server.log");
                log.getParentFile().mkdirs();
                pb.redirectOutput(ProcessBuilder.Redirect.appendTo(log));
                proc = pb.start();
                log("server process started (log: " + log.getPath() + ")");
            } else {
                prompt(">>> Start the server again now, then press ENTER.");
            }
            if (!waitPort(true, 60_000)) throw new IllegalStateException("server did not open port " + cfg.port);
        }

        void stopServer() throws Exception {
            if (cfg.manageServer) {
                if (proc != null) {
                    proc.destroyForcibly();
                    proc.waitFor(5, TimeUnit.SECONDS);
                    proc = null;
                }
            } else {
                prompt(">>> Stop the server NOW (Ctrl+C in its terminal), then press ENTER.");
            }
            if (!waitPort(false, 20_000)) throw new IllegalStateException("server is still accepting connections on port " + cfg.port);
        }

        void shutdownQuietly() {
            if (proc != null) {
                proc.destroyForcibly();
                proc = null;
            }
        }

        boolean portOpen() {
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress(cfg.host, cfg.port), 300);
                return true;
            } catch (Exception e) {
                return false;
            }
        }

        boolean waitPort(boolean open, long timeoutMs) {
            return waitFor(() -> portOpen() == open, timeoutMs);
        }

        private void prompt(String msg) {
            System.out.println(msg);
            try {
                stdin.readLine();
            } catch (Exception ignored) {
                
            }
        }
    }

    static final long START = System.currentTimeMillis();

    static void log(String msg) {
        System.out.printf(Locale.ROOT, "[%6.1fs] %s%n", (System.currentTimeMillis() - START) / 1000.0, msg);
    }

    static boolean waitFor(BooleanSupplier cond, long timeoutMs) {
        long end = System.nanoTime() + timeoutMs * 1_000_000L;
        while (true) {
            if (cond.getAsBoolean()) return true;
            if (System.nanoTime() > end) return false;
            try {
                Thread.sleep(15);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }

    static void sleepMs(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    static <T> List<T> parallel(List<TestClient> list, Function<TestClient, T> fn) {
        ExecutorService pool = Executors.newFixedThreadPool(Math.max(1, list.size()));
        CountDownLatch gate = new CountDownLatch(1);
        List<Future<T>> futures = new ArrayList<>();
        for (TestClient c : list) {
            Callable<T> job = () -> {
                gate.await();
                return fn.apply(c);
            };
            futures.add(pool.submit(job));
        }
        gate.countDown();
        List<T> out = new ArrayList<>();
        for (Future<T> f : futures) {
            try {
                out.add(f.get(180, TimeUnit.SECONDS));
            } catch (Exception e) {
                out.add(null);
            }
        }
        pool.shutdownNow();
        return out;
    }

    static double pct(List<Double> values, double p) {
        if (values.isEmpty()) return Double.NaN;
        List<Double> s = new ArrayList<>(values);
        Collections.sort(s);
        int i = (int) Math.ceil(p / 100.0 * s.size()) - 1;
        return s.get(Math.max(0, Math.min(i, s.size() - 1)));
    }

    static double max(List<Double> v) { return v.isEmpty() ? Double.NaN : Collections.max(v); }

    static double avg(List<Double> v) { return v.isEmpty() ? Double.NaN : v.stream().mapToDouble(Double::doubleValue).average().orElse(Double.NaN); }

    static String fmt(double d) {
        if (Double.isNaN(d)) return "n/a";
        if (Math.abs(d - Math.rint(d)) < 1e-9) return String.valueOf((long) Math.rint(d));
        return String.format(Locale.ROOT, "%.1f", d);
    }

    static long liveClientThreads() {
        return Thread.getAllStackTraces().keySet().stream()
                .filter(t -> t.isAlive() && t.getName().startsWith("learns-client-")).count();
    }

    static void s1Connect(Scenario s) {
        int n = clients.size();
        long t0 = System.nanoTime();
        List<Boolean> ok = parallel(clients, c -> {
            c.start();
            return c.probe(15_000);
        });
        double wallMs = (System.nanoTime() - t0) / 1e6;

        List<Double> ms = new ArrayList<>();
        int success = 0;
        for (int i = 0; i < n; i++) {
            if (Boolean.TRUE.equals(ok.get(i))) {
                success++;
                TestClient c = clients.get(i);
                ms.add((c.probeAtNanos - c.connectStartNanos) / 1e6);
            }
        }
        s.atLeast("Clients that completed connect + LOGIN round trip", 100.0 * success / n, CRIT_CONNECT_SUCCESS_PCT, "%");
        s.atMost("Connect + login latency, 95th percentile", pct(ms, 95), CRIT_CONNECT_P95_MS, "ms");
        s.metric("Clients", String.valueOf(n));
        s.metric("Connect latency p50 / p95 / max", fmt(pct(ms, 50)) + " / " + fmt(pct(ms, 95)) + " / " + fmt(max(ms)) + " ms");
        s.metric("Wall time for all clients to be ready", fmt(wallMs) + " ms");
    }

    static void s2Errors(Scenario s) {
        TestClient c = clients.get(0);
        String[][] cases = {
                {"Unknown command", "FOO|bar"},
                {"Non-numeric task id", "MOVE_TASK|abc|DONE"},
                {"Missing argument", "MOVE_TASK|1"},
                {"Non-existent task id", "MOVE_TASK|999999999|DONE"}
        };
        for (String[] tc : cases) {
            int before = c.errorCount.get();
            boolean sent = c.client.send(tc[1]);
            boolean got = sent && waitFor(() -> c.errorCount.get() > before, 3000);
            s.check(tc[0] + " is rejected with ERROR|...", "server replies ERROR", got ? "ERROR received" : "no ERROR within 3 s", got);
        }
        boolean alive = c.probe(5000);
        s.check("Session still usable after malformed input", "chat echo works", alive ? "echo received" : "no echo / disconnected", alive);
    }

    static void s3AddTasks(Scenario s) {
        final int n = clients.size();
        final int k = cfg.tasksPerClient;
        final int expected = n * k;
        long t0 = System.nanoTime();
        List<Integer> sendFailures = parallel(clients, c -> {
            int f = 0;
            for (int j = 0; j < k; j++) {
                if (!c.client.addTask(c.taskTitle(j))) f++;
            }
            return f;
        });
        waitFor(() -> clients.stream().allMatch(c -> c.taskTitle.size() >= expected), 30_000);
        double sec = (System.nanoTime() - t0) / 1e9;

        long complete = clients.stream().filter(c -> c.taskTitle.size() == expected).count();
        s.atLeast("Clients holding the complete task list (" + expected + " tasks)", 100.0 * complete / n, 100.0, "%");

        int conflicts = clients.stream().mapToInt(c -> c.idConflicts.get()).sum();
        s.atMost("Task id conflicts (same id, different title)", conflicts, 0, "");

        Map<Integer, String> ref = clients.get(0).taskTitle;
        long diverged = clients.stream().filter(c -> !c.taskTitle.equals(ref)).count();
        s.atMost("Clients whose task list differs from client #1", diverged, 0, "");

        long dupTodo = clients.stream().mapToLong(c -> c.todoEvents.values().stream().filter(v -> v > 1).count()).sum();
        s.atMost("Tasks broadcast more than once as TODO", dupTodo, 0, "");

        long failed = sendFailures.stream().filter(v -> v == null || v > 0).count();
        s.atMost("Clients with a failed ADD_TASK send", failed, 0, "");

        s.atLeast("Task creation throughput (accepted + persisted + broadcast)", expected / sec, CRIT_TASK_RATE_MIN, "tasks/s");
        s.metric("Tasks created", expected + " (" + n + " clients x " + k + ")");
        s.metric("Elapsed until every client saw every task", fmt(sec * 1000) + " ms");
    }

    static void s4MoveTasks(Scenario s) {
        final int n = clients.size();
        final int expected = n * cfg.tasksPerClient;

        long t0 = System.nanoTime();
        parallel(clients, c -> {
            for (int id : c.ownTaskIds()) {
                c.client.moveTask(id, "DOING");
                c.client.moveTask(id, "DONE");
            }
            return true;
        });
        waitFor(() -> clients.stream().allMatch(c -> c.allDone(expected)), 30_000);
        double sec = (System.nanoTime() - t0) / 1e9;

        long converged = clients.stream().filter(c -> c.allDone(expected)).count();
        s.atLeast("Clients that see all " + expected + " tasks as DONE", 100.0 * converged / n, 100.0, "%");
        s.atLeast("Task move throughput (TODO->DOING->DONE)", (2.0 * expected) / sec, CRIT_MOVE_RATE_MIN, "moves/s");

        Set<Integer> ids = clients.get(0).taskTitle.keySet();
        if (ids.isEmpty()) {
            s.check("Contention test has a target task", "at least one task", "no task available", false);
            return;
        }
        final int target = Collections.min(ids);
        final String[] st = {"TODO", "DOING", "DONE"};
        parallel(clients, c -> {
            for (int r = 0; r < 5; r++) c.client.moveTask(target, st[(c.idx + r) % 3]);
            return true;
        });
        sleepMs(2500);
        Set<String> finals = clients.stream().map(c -> String.valueOf(c.taskStatus.get(target)))
                .collect(Collectors.toCollection(TreeSet::new));
        s.check("All clients agree on the final status of a contended task",
                "1 distinct final status", finals.size() + " distinct " + finals, finals.size() == 1);
        if (finals.size() > 1) {
            s.notes.add("Clients ended with different views of the same task. The server updates SQLite under a lock but "
                    + "broadcasts outside it, so two broadcasts can reach different clients in different orders. "
                    + "Fix: broadcast inside the same synchronized block (or via a single-threaded broadcaster queue).");
        }

        clients.get(0).client.moveTask(target, "DONE");
        waitFor(() -> clients.stream().allMatch(c -> c.allDone(expected)), 10_000);
        s.metric("Moves issued", (2 * expected) + " + " + (5 * n) + " contention moves");
    }

    static void s5Chat(Scenario s) {
        final int n = clients.size();
        final int m = cfg.msgsPerClient;
        final int expected = n * m;
        clients.forEach(TestClient::resetChatStats);

        AtomicLong lastSendEnd = new AtomicLong(0);
        AtomicInteger sendFail = new AtomicInteger();
        long t0 = System.nanoTime();
        parallel(clients, c -> {
            for (int q = 0; q < m; q++) {
                if (!c.client.chat(c.tag + ":m:" + c.idx + ":" + q + ":" + System.nanoTime())) sendFail.incrementAndGet();
                lastSendEnd.accumulateAndGet(System.nanoTime(), Math::max);
                if (cfg.chatIntervalMs > 0) sleepMs(cfg.chatIntervalMs);
            }
            return true;
        });
        waitFor(() -> clients.stream().allMatch(c -> c.chatLatencyNs.size() >= expected), 60_000);
        long tDone = System.nanoTime();

        long delivered = clients.stream().mapToLong(c -> Math.min(c.chatLatencyNs.size(), expected)).sum();
        double deliveryPct = 100.0 * delivered / ((double) n * expected);
        int dups = clients.stream().mapToInt(c -> c.chatDuplicates.get()).sum();
        int ooo = clients.stream().mapToInt(c -> c.chatOutOfOrder.get()).sum();

        List<Double> lat = new ArrayList<>();
        for (TestClient c : clients) {
            for (Long v : c.chatLatencyNs.values()) lat.add(v / 1e6);
        }
        double drainMs = Math.max(0, (tDone - lastSendEnd.get()) / 1e6);
        double sendSec = Math.max(0.001, (lastSendEnd.get() - t0) / 1e9);

        s.atLeast("Chat deliveries (" + n + " senders x " + n + " receivers x " + m + " msgs)", deliveryPct, CRIT_DELIVERY_PCT, "%");
        s.atMost("Duplicate chat deliveries", dups, 0, "");
        s.atMost("Per-sender ordering violations", ooo, 0, "");
        s.atMost("Chat latency, 95th percentile", pct(lat, 95), CRIT_CHAT_P95_MS, "ms");
        s.atMost("Drain time (last send -> last delivery)", drainMs, CRIT_CHAT_DRAIN_MS, "ms");
        s.atMost("Chat sends that failed", sendFail.get(), 0, "");

        s.metric("Messages sent / deliveries expected", expected + " / " + ((long) expected * n));
        s.metric("Offered load", fmt(expected / sendSec) + " msg/s (interval " + cfg.chatIntervalMs + " ms per client)");
        s.metric("Latency p50 / p95 / p99 / max", fmt(pct(lat, 50)) + " / " + fmt(pct(lat, 95)) + " / "
                + fmt(pct(lat, 99)) + " / " + fmt(max(lat)) + " ms");
        s.metric("Average latency", fmt(avg(lat)) + " ms");
        if (cfg.chatIntervalMs > 0) {
            s.notes.add("Latency is measured with a paced load (--chat-interval-ms=" + cfg.chatIntervalMs
                    + "). Run with --chat-interval-ms=0 for a pure burst stress test; queueing in SQLite will raise latency.");
        }
    }

    static void s6Persistence(Scenario s) {
        final int expected = clients.size() * cfg.tasksPerClient;
        TestClient late = new TestClient(900, cfg.prefix + "late", cfg.tag);
        try {
            late.start();
            boolean up = late.waitConnected(10_000);
            s.check("Late joiner connects", "connected", up ? "connected" : "not connected", up);
            waitFor(() -> late.infoCount.get() >= 1, 3000);
            sleepMs(500); 
            s.check("History replay contains every task in its final state (DONE)", "all " + expected + " tasks DONE",
                    late.taskStatus.size() + " tasks, " + (late.allDone(expected) ? "all DONE" : "not all DONE"), late.allDone(expected));
            int chatInHistory = late.chatLatencyNs.size();
            s.check("History replay contains chat messages of this run", ">= 1 message", chatInHistory + " messages", chatInHistory >= 1);
            s.metric("Chat messages replayed to a late joiner", String.valueOf(chatInHistory));
        } finally {
            late.client.close();
        }
    }

    static void s7ServerDown(Scenario s) throws Exception {
        final int n = clients.size();
        final int expectedTasks = n * cfg.tasksPerClient;

        boolean allUp = clients.stream().allMatch(c -> c.client.isConnected());
        s.check("Precondition: every client is connected", "100% connected", allUp ? "all connected" : "some clients are not connected", allUp);
        if (!allUp) return;

        final long initial = clients.get(0).client.getInitialBackoffMs();
        final long cap = clients.get(0).client.getMaxBackoffMs();
        final int[] connectionsBefore = new int[n];
        for (int i = 0; i < n; i++) {
            TestClient c = clients.get(i);
            c.disconnectDetectedNanos = 0;
            connectionsBefore[i] = c.connectedCount.get();
        }

        log("stopping server, it will stay down for " + cfg.downtimeSec + " s");
        long tDown = System.nanoTime();
        server.stopServer();
        boolean detected = waitFor(() -> clients.stream().allMatch(c -> c.disconnectDetectedNanos != 0), 20_000);
        List<Double> det = new ArrayList<>();
        for (TestClient c : clients) {
            if (c.disconnectDetectedNanos != 0) det.add(Math.max(0, (c.disconnectDetectedNanos - tDown) / 1e6));
        }
        s.atLeast("Clients that detected the outage (EOF / IOException)", 100.0 * det.size() / n, 100.0, "%");
        s.atMost("Outage detection time, slowest client", max(det), CRIT_DETECT_MAX_MS, "ms");
        if (!cfg.manageServer) {
            s.notes.add("Manual mode: detection time is measured from the moment ENTER was pressed after stopping the server, "
                    + "so it can read as 0 ms. Use --manage-server for an exact number.");
        }

        sleepMs(cfg.downtimeSec * 1000L);
        boolean stillDown = clients.stream().noneMatch(c -> c.client.isConnected()
                || c.client.getState() == LearnSClient.State.CLOSED);
        s.check("Clients stay in a retry state while the server is down", "none CONNECTED / CLOSED",
                stillDown ? "all retrying" : "some clients in a wrong state", stillDown);

        boolean sendsRejected = clients.stream().noneMatch(c -> c.client.chat("sent while server is down"));
        s.check("send() fails fast (returns false) during the outage", "no exception, returns false",
                sendsRejected ? "all returned false" : "some send() returned true", sendsRejected);

        int need = cfg.downtimeSec >= 8 ? 3 : 1;
        int scheduleOk = 0;
        for (TestClient c : clients) {
            List<Long> b = c.client.getBackoffDelaysMs();
            boolean good = b.size() >= need;
            for (int i = 0; i < b.size(); i++) {
                long expect = Math.min(cap, initial << i);
                if (b.get(i) != expect) good = false;
            }
            if (good) scheduleOk++;
        }
        List<Long> sample = clients.get(0).client.getBackoffDelaysMs();
        s.atLeast("Clients following the backoff schedule " + initial / 1000 + "s, " + initial * 2 / 1000 + "s, " + initial * 4 / 1000
                + "s, ... capped at " + cap / 1000 + "s", 100.0 * scheduleOk / n, 100.0, "%");
        s.metric("Observed backoff delays (client #1)", sample.toString() + " ms");

        log("starting server again");
        server.startServer();
        long tUp = System.nanoTime();
        waitFor(() -> {
            for (int i = 0; i < n; i++) {
                if (clients.get(i).connectedCount.get() <= connectionsBefore[i]) return false;
            }
            return true;
        }, 45_000);

        List<Double> rec = new ArrayList<>();
        int reconnected = 0;
        for (int i = 0; i < n; i++) {
            TestClient c = clients.get(i);
            if (c.connectedCount.get() > connectionsBefore[i]) {
                reconnected++;
                rec.add(Math.max(0, (c.lastConnectedNanos - tUp) / 1e6));
            }
        }
        s.atLeast("Clients that reconnected automatically", 100.0 * reconnected / n, 100.0, "%");
        s.atMost("Reconnect time after the server is back, slowest client", max(rec), CRIT_RECONNECT_MAX_MS, "ms");
        s.metric("Reconnect time p50 / p95 / max", fmt(pct(rec, 50)) + " / " + fmt(pct(rec, 95)) + " / " + fmt(max(rec)) + " ms");
        s.metric("Detection time avg / max", fmt(avg(det)) + " / " + fmt(max(det)) + " ms");
        s.metric("Downtime", cfg.downtimeSec + " s");

        boolean resync = waitFor(() -> clients.stream().allMatch(c -> c.allDone(expectedTasks)), 15_000);
        s.check("Task board re-synced from SQLite after reconnect (data survived the restart)",
                "all " + expectedTasks + " tasks DONE on every client", resync ? "all clients re-synced" : "some clients missing tasks", resync);

        parallel(clients, c -> c.client.chat(c.tag + ":m:" + c.idx + ":9000:" + System.nanoTime()));
        boolean chatOk = waitFor(() -> clients.stream().allMatch(c -> c.hasAllChat(n, 9000)), 15_000);
        s.check("Live chat works for everyone after recovery", "every client receives all " + n + " messages",
                chatOk ? "delivered to all" : "messages missing", chatOk);
    }

    static void s8ClientDrop(Scenario s) {
        final int n = clients.size();
        final int half = n / 2;
        final List<TestClient> dropped = new ArrayList<>(clients.subList(0, half));
        final List<TestClient> stay = new ArrayList<>(clients.subList(half, n));
        final Map<TestClient, Integer> infoBefore = new ConcurrentHashMap<>();
        for (TestClient c : stay) infoBefore.put(c, c.infoCount.get());

        long t0 = System.nanoTime();
        dropped.forEach(c -> c.client.closeAbruptly());
        boolean informed = waitFor(() -> stay.stream().allMatch(c -> c.infoCount.get() > infoBefore.get(c)), 10_000);
        double ms = (System.nanoTime() - t0) / 1e6;
        s.check("Remaining clients receive INFO about the disconnects", "all " + stay.size() + " notified",
                informed ? "all notified" : "not every client was notified", informed);
        s.atMost("Time until every remaining client was notified", informed ? ms : Double.NaN, CRIT_DROP_NOTIFY_MS, "ms");

        boolean connected = stay.stream().allMatch(c -> c.client.isConnected());
        s.check("Remaining sessions are unaffected", "still CONNECTED", connected ? "all connected" : "some got disconnected", connected);

        parallel(stay, c -> c.client.chat(c.tag + ":m:" + c.idx + ":9100:" + System.nanoTime()));
        boolean chatOk = waitFor(() -> stay.stream().allMatch(c ->
                stay.stream().allMatch(o -> c.chatLatencyNs.containsKey(o.idx + ":9100"))), 15_000);
        s.check("Chat keeps working among the survivors", "every survivor receives every survivor message",
                chatOk ? "delivered" : "messages missing", chatOk);

        TestClient fresh = new TestClient(901, cfg.prefix + "new", cfg.tag);
        try {
            fresh.start();
            boolean joined = fresh.probe(10_000);
            s.check("Server still accepts new clients after crashes (no leaked session / thread)", "new client logs in",
                    joined ? "login ok" : "login failed", joined);
        } finally {
            fresh.client.close();
        }
        s.metric("Clients crashed (socket closed without QUIT)", String.valueOf(half));
    }

    static void s9Cleanup(Scenario s) {
        for (TestClient c : clients) c.client.close();
        boolean clean = waitFor(() -> liveClientThreads() == 0, 5000);
        s.atMost("Client threads still alive after close()", liveClientThreads(), 0, "");
        boolean closed = clients.stream().allMatch(c -> c.client.getState() == LearnSClient.State.CLOSED);
        s.check("All clients report state CLOSED", "CLOSED", closed ? "all CLOSED" : "some not CLOSED", closed && clean);
    }

    static String esc(String s) { return s.replace("|", "\\|").replace("\n", " "); }

    static String buildReport(List<Scenario> results, boolean allPass, String startedAt) {
        StringBuilder md = new StringBuilder();
        long total = results.stream().mapToLong(r -> r.checks.size()).sum();
        long passed = results.stream().mapToLong(Scenario::passedCount).sum();

        md.append("# LearnS - Concurrency, Resilience & Performance Test Report\n\n");
        md.append("**Overall verdict: ").append(allPass ? "PASS" : "FAIL").append("** - ")
                .append(passed).append(" of ").append(total).append(" criteria met.\n\n");
        md.append("Run started: ").append(startedAt).append("  \nRun tag: `").append(cfg.tag).append("`\n\n");

        md.append("## 1. Summary\n\n| ID | Scenario | Criteria met | Result | Duration |\n|---|---|---|---|---|\n");
        for (Scenario r : results) {
            md.append("| ").append(r.id).append(" | ").append(esc(r.title)).append(" | ")
                    .append(r.passedCount()).append("/").append(r.checks.size()).append(" | ")
                    .append(r.passed() ? "PASS" : "FAIL").append(" | ")
                    .append(String.format(Locale.ROOT, "%.1f s", r.durationMs / 1000.0)).append(" |\n");
        }

        md.append("\n## 2. Test Environment & Configuration\n\n| Item | Value |\n|---|---|\n");
        md.append("| Server | ").append(cfg.host).append(":").append(cfg.port)
                .append(cfg.manageServer ? " (started/stopped by the test)" : " (external)").append(" |\n");
        md.append("| Simulated clients | ").append(cfg.clients).append(" (prefix `").append(cfg.prefix).append("`) |\n");
        md.append("| Tasks per client | ").append(cfg.tasksPerClient).append(" |\n");
        md.append("| Chat messages per client | ").append(cfg.msgsPerClient)
                .append(" (interval ").append(cfg.chatIntervalMs).append(" ms) |\n");
        md.append("| Server downtime in S7 | ").append(cfg.skipServerDown ? "skipped" : cfg.downtimeSec + " s").append(" |\n");
        md.append("| Client backoff | 2 s, 4 s, 8 s, capped at 10 s (docs/protocol.md) |\n");
        md.append("| OS | ").append(System.getProperty("os.name")).append(" ").append(System.getProperty("os.version")).append(" |\n");
        md.append("| Java | ").append(System.getProperty("java.version")).append(" (").append(System.getProperty("java.vendor")).append(") |\n");
        md.append("| CPU cores / max heap | ").append(Runtime.getRuntime().availableProcessors()).append(" / ")
                .append(Runtime.getRuntime().maxMemory() / (1024 * 1024)).append(" MB |\n");

        md.append("\n## 3. Performance Criteria & Results\n\n")
                .append("Thresholds are constants at the top of `ConcurrencyTest.java` (`CRIT_*`). ")
                .append("Latency is measured send-to-receive inside one JVM, so clock skew between machines does not matter.\n\n");
        md.append("| ID | Criterion | Target | Measured | Status |\n|---|---|---|---|---|\n");
        for (Scenario r : results) {
            for (Check c : r.checks) {
                md.append("| ").append(c.id).append(" | ").append(esc(c.name)).append(" | ").append(esc(c.criterion))
                        .append(" | ").append(esc(c.actual)).append(" | ").append(c.pass ? "PASS" : "**FAIL**").append(" |\n");
            }
        }

        md.append("\n## 4. Scenario Details\n");
        for (Scenario r : results) {
            md.append("\n### ").append(r.id).append(" - ").append(r.title).append("\n\n");
            md.append("**Goal:** ").append(r.goal).append("\n\n");
            if (!r.metrics.isEmpty()) {
                md.append("| Metric | Value |\n|---|---|\n");
                r.metrics.forEach((k, v) -> md.append("| ").append(esc(k)).append(" | ").append(esc(v)).append(" |\n"));
                md.append("\n");
            }
            for (String note : r.notes) md.append("> ").append(note).append("\n\n");
        }

        md.append("\n## 5. Findings\n\n");
        List<Check> failed = new ArrayList<>();
        results.forEach(r -> r.checks.stream().filter(c -> !c.pass).forEach(failed::add));
        if (failed.isEmpty()) {
            md.append("No criterion failed. The server handled the concurrent load correctly and recovered from the outage.\n");
        } else {
            for (Check c : failed) {
                md.append("- **").append(c.id).append("** ").append(c.name).append(": target ").append(c.criterion)
                        .append(", measured ").append(c.actual).append(".\n");
            }
        }

        md.append("\n## 6. How to Reproduce\n\n```\n")
                .append("javac -cp client -d tests tests/ConcurrencyTest.java\n")
                .append("java -cp \"client;tests\" ConcurrencyTest --manage-server --clients=").append(cfg.clients).append("\n```\n");
        return md.toString();
    }

    public static void main(String[] args) throws Exception {
        cfg = Config.parse(args);
        server = new ServerControl();
        String startedAt = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));

        log("LearnS concurrency test  host=" + cfg.host + ":" + cfg.port + "  clients=" + cfg.clients + "  tag=" + cfg.tag);

        if (cfg.manageServer) {
            if (server.portOpen()) {
                System.err.println("Port " + cfg.port + " is already in use. Stop that server or omit --manage-server.");
                System.exit(2);
            }
            server.startServer();
        } else if (!server.portOpen()) {
            System.err.println("No server is listening on " + cfg.host + ":" + cfg.port
                    + ". Start LearnSServer first, or use --manage-server.");
            System.exit(2);
        }

        for (int i = 1; i <= cfg.clients; i++) {
            clients.add(new TestClient(i, cfg.prefix + String.format("%02d", i), cfg.tag));
        }

        List<Scenario> results = new ArrayList<>();
        try {
            results.add(guard(new Scenario("S1", "Concurrent connect & login",
                    cfg.clients + " clients connect at the same instant and each must get its own chat echo back (full round trip)."),
                    ConcurrencyTest::s1Connect));
            results.add(guard(new Scenario("S2", "Protocol robustness",
                    "Malformed commands must be answered with ERROR|... and must not break the session."),
                    ConcurrencyTest::s2Errors));
            results.add(guard(new Scenario("S3", "Concurrent ADD_TASK",
                    "All clients create tasks simultaneously. No task may be lost, duplicated or share an id; every client must end with the same board."),
                    ConcurrencyTest::s3AddTasks));
            results.add(guard(new Scenario("S4", "Concurrent MOVE_TASK",
                    "Every client moves its own tasks TODO->DOING->DONE, then all clients fight over ONE task; all views must converge."),
                    ConcurrencyTest::s4MoveTasks));
            results.add(guard(new Scenario("S5", "Concurrent chat load",
                    "All clients chat at once. Every message must reach every client exactly once, in per-sender order, with low latency."),
                    ConcurrencyTest::s5Chat));
            results.add(guard(new Scenario("S6", "Persistence (late joiner)",
                    "A client that joins after all the activity must receive the complete task history and recent chat from SQLite."),
                    ConcurrencyTest::s6Persistence));
            if (!cfg.skipServerDown) {
                results.add(guard(new Scenario("S7", "Server down & automatic reconnect",
                        "Kill the server under load, keep it down, restart it: clients must detect the outage, back off 2/4/8/10 s, "
                                + "reconnect on their own and resync the board from SQLite."),
                        ConcurrencyTest::s7ServerDown));
            }
            results.add(guard(new Scenario("S8", "Client crash",
                    "Half of the clients vanish without sending QUIT. The server must clean up, tell the others and keep serving."),
                    ConcurrencyTest::s8ClientDrop));
            results.add(guard(new Scenario("S9", "Resource cleanup",
                    "After close() no client thread may remain alive."),
                    ConcurrencyTest::s9Cleanup));
        } finally {
            for (TestClient c : clients) c.client.closeAbruptly();
            server.shutdownQuietly();
        }

        boolean allPass = results.stream().allMatch(Scenario::passed);
        String report = buildReport(results, allPass, startedAt);

        Path dir = Paths.get(cfg.root, "tests", "reports");
        Files.createDirectories(dir);
        Path file = dir.resolve("test-report-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + ".md");
        Files.write(file, report.getBytes(StandardCharsets.UTF_8));

        System.out.println();
        System.out.println("==================== RESULT ====================");
        for (Scenario r : results) {
            System.out.printf(Locale.ROOT, "%-3s %-38s %d/%d  %s%n", r.id, r.title, r.passedCount(), r.checks.size(), r.passed() ? "PASS" : "FAIL");
        }
        System.out.println("Overall: " + (allPass ? "PASS" : "FAIL"));
        System.out.println("Report written to: " + file.toAbsolutePath());
        System.exit(allPass ? 0 : 1);
    }
}