import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

public class ClientHandler implements Runnable {
    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm");

    private final Socket socket;
    private final LearnSServer server;
    private final DatabaseManager db;
    private PrintWriter out;
    private String username;

    public ClientHandler(Socket socket, LearnSServer server, DatabaseManager db) {
        this.socket = socket;
        this.server = server;
        this.db = db;
    }

    @Override
    public void run() {
        try (
            BufferedReader in = new BufferedReader(
                new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8)
            );
            PrintWriter writer = new PrintWriter(
                new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true
            )
        ) {
            this.out = writer;
            String line;
            while ((line = in.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty()) continue;

                if (line.equals("QUIT")) {
                    break;
                }
                handleCommand(line);
            }
        } catch (IOException e) {
            System.out.println("[Server] Connection lost with " + (username != null ? username : socket.getRemoteSocketAddress()));
        } finally {
            cleanup();
        }
    }

    private void handleCommand(String raw) {
        String[] parts = raw.split("\\|", 3);
        String command = parts[0];

        switch (command) {
            case "LOGIN" -> {
                if (parts.length < 2 || parts[1].isBlank()) {
                    sendMessage("ERROR|Username cannot be empty");
                    return;
                }
                this.username = parts[1].trim();
                System.out.println("[Server] User logged in: " + username);

                List<String> tasks = db.getAllTasks();
                for (String task : tasks) {
                    sendMessage(task);
                }

                List<String> messages = db.getRecentMessages(50);
                for (String msg : messages) {
                    sendMessage(msg);
                }

                server.broadcast("INFO|" + username + " joined the study room.");
            }
            case "ADD_TASK" -> {
                if (!ensureLoggedIn()) return;
                if (parts.length < 2 || parts[1].isBlank()) {
                    sendMessage("ERROR|Task title cannot be empty");
                    return;
                }
                String title = parts[1].trim();
                String taskPayload = db.addTask(title, username);
                if (taskPayload != null) {
                    server.broadcast(taskPayload);
                } else {
                    sendMessage("ERROR|Failed to save task");
                }
            }
            case "MOVE_TASK" -> {
                if (!ensureLoggedIn()) return;
                if (parts.length < 3) {
                    sendMessage("ERROR|Invalid MOVE_TASK format");
                    return;
                }
                try {
                    int id = Integer.parseInt(parts[1].trim());
                    String status = parts[2].trim().toUpperCase();
                    if (!status.equals("TODO") && !status.equals("DOING") && !status.equals("DONE")) {
                        sendMessage("ERROR|Invalid task status");
                        return;
                    }
                    String updatedPayload = db.moveTask(id, status);
                    if (updatedPayload != null) {
                        server.broadcast(updatedPayload);
                    } else {
                        sendMessage("ERROR|Task not found");
                    }
                } catch (NumberFormatException e) {
                    sendMessage("ERROR|Task ID must be a number");
                }
            }
            case "CHAT" -> {
                if (!ensureLoggedIn()) return;
                if (parts.length < 2 || parts[1].isBlank()) {
                    sendMessage("ERROR|Chat message cannot be empty");
                    return;
                }
                String content = parts[1].trim();
                String time = LocalTime.now().format(TIME_FORMATTER);
                db.saveMessage(username, content, time);
                server.broadcast("CHAT_MSG|" + time + "|" + username + "|" + content);
            }
            default -> sendMessage("ERROR|Unknown command: " + command);
        }
    }

    private boolean ensureLoggedIn() {
        if (username == null) {
            sendMessage("ERROR|Please LOGIN first");
            return false;
        }
        return true;
    }

    public synchronized void sendMessage(String message) {
        if (out != null) {
            out.println(message);
        }
    }

    private void cleanup() {
        server.removeClient(this);
        if (username != null) {
            System.out.println("[Server] User disconnected: " + username);
            server.broadcast("INFO|" + username + " left the study room.");
        }
        try {
            if (!socket.isClosed()) {
                socket.close();
            }
        } catch (IOException ignored) {
        }
    }
}