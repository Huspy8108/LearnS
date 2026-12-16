import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class LearnSServer {
    private static final int DEFAULT_PORT = 5050;
    private static final String DB_FILE = "learns.db";

    private final int port;
    private final DatabaseManager dbManager;
    private final Set<ClientHandler> activeClients;
    private final ExecutorService threadPool;

    public LearnSServer(int port) {
        this.port = port;
        this.dbManager = new DatabaseManager(DB_FILE);
        this.activeClients = ConcurrentHashMap.newKeySet();
        this.threadPool = Executors.newCachedThreadPool();
    }

    public void start() {
        System.out.println("[LearnS Server] Starting on port " + port + "...");
        try (ServerSocket serverSocket = new ServerSocket(port)) {
            System.out.println("[LearnS Server] Ready and listening for connections.");
            while (true) {
                Socket clientSocket = serverSocket.accept();
                ClientHandler handler = new ClientHandler(clientSocket, this, dbManager);
                activeClients.add(handler);
                threadPool.execute(handler);
            }
        } catch (IOException e) {
            System.err.println("[LearnS Server] Server error: " + e.getMessage());
        } finally {
            threadPool.shutdown();
        }
    }

    public void broadcast(String message) {
        for (ClientHandler client : activeClients) {
            client.sendMessage(message);
        }
    }

    public void removeClient(ClientHandler client) {
        activeClients.remove(client);
    }

    public static void main(String[] args) {
        int port = DEFAULT_PORT;
        if (args.length > 0) {
            try {
                port = Integer.parseInt(args[0]);
            } catch (NumberFormatException e) {
                System.err.println("[LearnS Server] Invalid port argument, using default: " + DEFAULT_PORT);
            }
        }
        new LearnSServer(port).start();
    }
}