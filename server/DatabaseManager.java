import java.sql.*;
import java.util.ArrayList;
import java.util.List;

public class DatabaseManager {
    private final String url;

    public DatabaseManager(String dbFile) {
        this.url = "jdbc:sqlite:" + dbFile;
        initDatabase();
    }

    private Connection connect() throws SQLException {
        return DriverManager.getConnection(url);
    }

    private void initDatabase() {
        String createTasks = """
            CREATE TABLE IF NOT EXISTS tasks (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                title TEXT NOT NULL,
                status TEXT NOT NULL DEFAULT 'TODO',
                created_by TEXT NOT NULL
            );
            """;

        String createMessages = """
            CREATE TABLE IF NOT EXISTS messages (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                sender TEXT NOT NULL,
                content TEXT NOT NULL,
                sent_at TEXT NOT NULL
            );
            """;

        try (Connection conn = connect(); Statement stmt = conn.createStatement()) {
            stmt.execute(createTasks);
            stmt.execute(createMessages);
        } catch (SQLException e) {
            System.err.println("[DB Error] Failed to initialize tables: " + e.getMessage());
        }
    }

    public synchronized String addTask(String title, String creator) {
        String sql = "INSERT INTO tasks(title, status, created_by) VALUES(?, 'TODO', ?)";
        try (Connection conn = connect();
            PreparedStatement pstmt = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            pstmt.setString(1, title);
            pstmt.setString(2, creator);
            pstmt.executeUpdate();

            try (ResultSet rs = pstmt.getGeneratedKeys()) {
                if (rs.next()) {
                    int id = rs.getInt(1);
                    return "TASK|" + id + "|" + title + "|TODO|" + creator;
                }
            }
        } catch (SQLException e) {
            System.err.println("[DB Error] addTask: " + e.getMessage());
        }
        return null;
    }

    public synchronized String moveTask(int id, String newStatus) {
        String updateSql = "UPDATE tasks SET status = ? WHERE id = ?";
        String selectSql = "SELECT id, title, status, created_by FROM tasks WHERE id = ?";

        try (Connection conn = connect();
            PreparedStatement updateStmt = conn.prepareStatement(updateSql);
            PreparedStatement selectStmt = conn.prepareStatement(selectSql)) {
            updateStmt.setString(1, newStatus);
            updateStmt.setInt(2, id);
            int affected = updateStmt.executeUpdate();

            if (affected > 0) {
                selectStmt.setInt(1, id);
                try (ResultSet rs = selectStmt.executeQuery()) {
                    if (rs.next()) {
                        return "TASK|" + rs.getInt("id") + "|" + rs.getString("title") + "|"
                                + rs.getString("status") + "|" + rs.getString("created_by");
                    }
                }
            }
        } catch (SQLException e) {
            System.err.println("[DB Error] moveTask: " + e.getMessage());
        }
        return null;
    }

    public synchronized List<String> getAllTasks() {
        List<String> tasks = new ArrayList<>();
        String sql = "SELECT id, title, status, created_by FROM tasks ORDER BY id ASC";
        try (Connection conn = connect();
            Statement stmt = conn.createStatement();
            ResultSet rs = stmt.executeQuery(sql)) {
            while (rs.next()) {
                tasks.add("TASK|" + rs.getInt("id") + "|" + rs.getString("title") + "|"
                        + rs.getString("status") + "|" + rs.getString("created_by"));
            }
        } catch (SQLException e) {
            System.err.println("[DB Error] getAllTasks: " + e.getMessage());
        }
        return tasks;
    }

    public synchronized void saveMessage(String sender, String content, String time) {
        String sql = "INSERT INTO messages(sender, content, sent_at) VALUES(?, ?, ?)";
        try (Connection conn = connect(); PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, sender);
            pstmt.setString(2, content);
            pstmt.setString(3, time);
            pstmt.executeUpdate();
        } catch (SQLException e) {
            System.err.println("[DB Error] saveMessage: " + e.getMessage());
        }
    }

    public synchronized List<String> getRecentMessages(int limit) {
        List<String> messages = new ArrayList<>();
        String sql = "SELECT sender, content, sent_at FROM (SELECT * FROM messages ORDER BY id DESC LIMIT ?) ORDER BY id ASC";
        try (Connection conn = connect(); PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, limit);
            try (ResultSet rs = pstmt.executeQuery()) {
                while (rs.next()) {
                    messages.add("CHAT_MSG|" + rs.getString("sent_at") + "|"
                            + rs.getString("sender") + "|" + rs.getString("content"));
                }
            }
        } catch (SQLException e) {
            System.err.println("[DB Error] getRecentMessages: " + e.getMessage());
        }
        return messages;
    }
}