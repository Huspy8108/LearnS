import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.ScrollPaneConstants;
import javax.swing.SwingUtilities;
import javax.swing.border.EmptyBorder;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridLayout;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.LinkedHashMap;
import java.util.Map;

public class LearnSGUI extends JFrame implements LearnSClient.Listener {

    private static final String[] STATUSES = {"TODO", "DOING", "DONE"};

    private final LearnSClient client;
    private final Map<Integer, TaskCard> taskCards = new LinkedHashMap<>();

    private JLabel statusBanner;
    private JLabel userBadge;
    private JPanel todoColumnPanel;
    private JPanel doingColumnPanel;
    private JPanel doneColumnPanel;
    private JTextField newTaskField;
    private JButton addTaskButton;
    private JTextArea chatArea;
    private JTextField chatInputField;
    private JButton sendChatButton;

    public LearnSGUI(LearnSClient client) {
        super("LearnS — Study Room Kanban & Live Chat");
        this.client = client;

        initComponents();
        configureWindow();

        this.client.addListener(this);
        syncInitialState(this.client.getState(), "ready");
        this.client.connect();
    }

    private void initComponents() {
        setLayout(new BorderLayout(8, 8));

        // Top status bar
        JPanel topBar = new JPanel(new BorderLayout(10, 0));
        topBar.setBorder(new EmptyBorder(8, 12, 8, 12));
        topBar.setBackground(new Color(30, 41, 59));

        statusBanner = new JLabel("Status: DISCONNECTED");
        statusBanner.setForeground(Color.WHITE);
        statusBanner.setFont(statusBanner.getFont().deriveFont(Font.BOLD, 13f));

        userBadge = new JLabel("User: " + client.getUsername());
        userBadge.setForeground(new Color(203, 213, 225));
        userBadge.setFont(userBadge.getFont().deriveFont(Font.PLAIN, 12f));

        topBar.add(statusBanner, BorderLayout.WEST);
        topBar.add(userBadge, BorderLayout.EAST);
        add(topBar, BorderLayout.NORTH);

        // Left: Kanban Board
        JPanel kanbanPanel = new JPanel(new BorderLayout(6, 6));
        kanbanPanel.setBorder(new EmptyBorder(4, 8, 8, 4));

        JPanel addTaskBar = new JPanel(new BorderLayout(6, 0));
        addTaskBar.setBorder(BorderFactory.createTitledBorder("Add New Study Task"));
        newTaskField = new JTextField();
        newTaskField.setToolTipText("Enter task title and press Enter or click Add Task");
        addTaskButton = new JButton("Add Task");

        newTaskField.addActionListener(e -> submitNewTask());
        addTaskButton.addActionListener(e -> submitNewTask());

        addTaskBar.add(newTaskField, BorderLayout.CENTER);
        addTaskBar.add(addTaskButton, BorderLayout.EAST);
        kanbanPanel.add(addTaskBar, BorderLayout.NORTH);

        JPanel columnsGrid = new JPanel(new GridLayout(1, 3, 8, 0));
        todoColumnPanel = createColumnContainer();
        doingColumnPanel = createColumnContainer();
        doneColumnPanel = createColumnContainer();

        columnsGrid.add(wrapColumn("TODO", todoColumnPanel, new Color(241, 245, 249)));
        columnsGrid.add(wrapColumn("DOING", doingColumnPanel, new Color(239, 246, 255)));
        columnsGrid.add(wrapColumn("DONE", doneColumnPanel, new Color(240, 253, 244)));

        kanbanPanel.add(columnsGrid, BorderLayout.CENTER);

        // Right: Live Chat Panel
        JPanel chatPanel = new JPanel(new BorderLayout(6, 6));
        chatPanel.setBorder(BorderFactory.createCompoundBorder(
                new EmptyBorder(4, 4, 8, 8),
                BorderFactory.createTitledBorder("Study Room Live Chat")
        ));
        chatPanel.setPreferredSize(new Dimension(340, 0));

        chatArea = new JTextArea();
        chatArea.setEditable(false);
        chatArea.setLineWrap(true);
        chatArea.setWrapStyleWord(true);
        chatArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));

        JScrollPane chatScroll = new JScrollPane(chatArea);
        chatScroll.setVerticalScrollBarPolicy(ScrollPaneConstants.VERTICAL_SCROLLBAR_ALWAYS);
        chatPanel.add(chatScroll, BorderLayout.CENTER);

        JPanel chatInputBar = new JPanel(new BorderLayout(6, 0));
        chatInputField = new JTextField();
        chatInputField.setToolTipText("Type a message and press Enter");
        sendChatButton = new JButton("Send");

        chatInputField.addActionListener(e -> submitChatMessage());
        sendChatButton.addActionListener(e -> submitChatMessage());

        chatInputBar.add(chatInputField, BorderLayout.CENTER);
        chatInputBar.add(sendChatButton, BorderLayout.EAST);
        chatPanel.add(chatInputBar, BorderLayout.SOUTH);

        JSplitPane splitPane = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, kanbanPanel, chatPanel);
        splitPane.setResizeWeight(0.72);
        add(splitPane, BorderLayout.CENTER);
    }

    private JPanel createColumnContainer() {
        JPanel col = new JPanel();
        col.setLayout(new BoxLayout(col, BoxLayout.Y_AXIS));
        col.setOpaque(false);
        return col;
    }

    private JScrollPane wrapColumn(String title, JPanel innerPanel, Color bg) {
        JPanel outer = new JPanel(new BorderLayout());
        outer.setBackground(bg);
        outer.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(203, 213, 225)),
                BorderFactory.createTitledBorder(title)
        ));
        outer.add(innerPanel, BorderLayout.NORTH);

        JScrollPane scroll = new JScrollPane(outer);
        scroll.setVerticalScrollBarPolicy(ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED);
        scroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        return scroll;
    }

    private void configureWindow() {
        setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        setSize(1120, 680);
        setMinimumSize(new Dimension(860, 520));
        setLocationRelativeTo(null);

        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                client.close();
                dispose();
            }
        });
    }

    private void submitNewTask() {
        String title = newTaskField.getText().trim();
        if (title.isEmpty()) return;

        if (!client.addTask(title)) {
            appendSystemLog("Cannot add task while disconnected.");
            return;
        }
        newTaskField.setText("");
    }

    private void submitChatMessage() {
        String msg = chatInputField.getText().trim();
        if (msg.isEmpty()) return;

        if (!client.chat(msg)) {
            appendSystemLog("Cannot send chat while disconnected.");
            return;
        }
        chatInputField.setText("");
    }

    private void syncInitialState(LearnSClient.State state, String detail) {
        applyStateUI(state, detail);
    }

    @Override
    public void onMessage(String line) {
        SwingUtilities.invokeLater(() -> handleServerLine(line));
    }

    @Override
    public void onStateChanged(LearnSClient.State state, String detail) {
        SwingUtilities.invokeLater(() -> applyStateUI(state, detail));
    }

    private void applyStateUI(LearnSClient.State state, String detail) {
        boolean connected = (state == LearnSClient.State.CONNECTED);
        addTaskButton.setEnabled(connected);
        newTaskField.setEnabled(connected);
        sendChatButton.setEnabled(connected);
        chatInputField.setEnabled(connected);

        String infoSuffix = (detail != null && !detail.isBlank()) ? " (" + detail + ")" : "";
        statusBanner.setText("Status: " + state.name() + infoSuffix);

        switch (state) {
            case CONNECTED -> statusBanner.getParent().setBackground(new Color(22, 101, 52));
            case CONNECTING, RECONNECTING -> statusBanner.getParent().setBackground(new Color(161, 98, 7));
            case DISCONNECTED, CLOSED -> statusBanner.getParent().setBackground(new Color(153, 27, 27));
        }

        for (TaskCard card : taskCards.values()) {
            card.setControlsEnabled(connected);
        }
    }

    private void handleServerLine(String line) {
        if (line == null || line.isBlank()) return;

        if (line.startsWith("TASK|")) {
            // Format: TASK|<id>|<title>|<status>|<creator>
            String[] parts = line.split("\\|", 5);
            if (parts.length < 5) {
                appendSystemLog("Malformed TASK payload: " + line);
                return;
            }
            try {
                int id = Integer.parseInt(parts[1].trim());
                String title = parts[2];
                String status = parts[3].trim().toUpperCase();
                String creator = parts[4];
                upsertTaskCard(id, title, status, creator);
            } catch (NumberFormatException ex) {
                appendSystemLog("Invalid TASK ID in payload: " + line);
            }
        } else if (line.startsWith("CHAT_MSG|")) {
            // Format: CHAT_MSG|<time>|<username>|<message>
            String[] parts = line.split("\\|", 4);
            if (parts.length < 4) {
                appendSystemLog("Malformed CHAT_MSG payload: " + line);
                return;
            }
            String time = parts[1];
            String sender = parts[2];
            String message = parts[3];
            chatArea.append("[" + time + "] " + sender + ": " + message + "\n");
            chatArea.setCaretPosition(chatArea.getDocument().getLength());
        } else if (line.startsWith("INFO|")) {
            appendSystemLog(line.substring("INFO|".length()));
        } else if (line.startsWith("ERROR|")) {
            String err = line.substring("ERROR|".length());
            appendSystemLog("ERROR: " + err);
        } else {
            appendSystemLog("RAW: " + line);
        }
    }

    private void appendSystemLog(String text) {
        chatArea.append("[SYSTEM] " + text + "\n");
        chatArea.setCaretPosition(chatArea.getDocument().getLength());
    }

    private void upsertTaskCard(int id, String title, String status, String creator) {
        TaskCard card = taskCards.get(id);
        if (card == null) {
            card = new TaskCard(id, title, status, creator);
            taskCards.put(id, card);
        } else {
            card.updateData(title, status, creator);
        }

        removeFromAllColumns(card);
        JPanel targetCol = columnForStatus(status);
        targetCol.add(card);
        targetCol.add(Box.createVerticalStrut(6));

        refreshColumns();
    }

    private void removeFromAllColumns(TaskCard card) {
        todoColumnPanel.remove(card);
        doingColumnPanel.remove(card);
        doneColumnPanel.remove(card);
    }

    private JPanel columnForStatus(String status) {
        return switch (status) {
            case "DOING" -> doingColumnPanel;
            case "DONE" -> doneColumnPanel;
            default -> todoColumnPanel;
        };
    }

    private void refreshColumns() {
        todoColumnPanel.revalidate();
        todoColumnPanel.repaint();
        doingColumnPanel.revalidate();
        doingColumnPanel.repaint();
        doneColumnPanel.revalidate();
        doneColumnPanel.repaint();
    }

    private class TaskCard extends JPanel {
        private final int taskId;
        private final JLabel titleLabel;
        private final JLabel metaLabel;
        private final JComboBox<String> statusCombo;

        TaskCard(int taskId, String title, String status, String creator) {
            this.taskId = taskId;
            setLayout(new BorderLayout(4, 4));
            setBackground(Color.WHITE);
            setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createLineBorder(new Color(148, 163, 184)),
                    new EmptyBorder(6, 8, 6, 8)
            ));
            setMaximumSize(new Dimension(Integer.MAX_VALUE, 90));

            titleLabel = new JLabel();
            titleLabel.setFont(titleLabel.getFont().deriveFont(Font.BOLD, 12.5f));

            metaLabel = new JLabel();
            metaLabel.setFont(metaLabel.getFont().deriveFont(Font.PLAIN, 11f));
            metaLabel.setForeground(new Color(100, 116, 139));

            statusCombo = new JComboBox<>(STATUSES);
            statusCombo.addActionListener(e -> {
                if (statusCombo.getClientProperty("updating") == Boolean.TRUE) return;
                String selected = (String) statusCombo.getSelectedItem();
                if (selected != null && !selected.equals(statusCombo.getClientProperty("currentStatus"))) {
                    if (!client.moveTask(this.taskId, selected)) {
                        appendSystemLog("Failed to move task #" + this.taskId + " while disconnected.");
                        revertComboSelection();
                    }
                }
            });

            JPanel top = new JPanel(new BorderLayout());
            top.setOpaque(false);
            top.add(titleLabel, BorderLayout.CENTER);

            JPanel bottom = new JPanel(new BorderLayout(4, 0));
            bottom.setOpaque(false);
            bottom.add(metaLabel, BorderLayout.CENTER);
            bottom.add(statusCombo, BorderLayout.EAST);

            add(top, BorderLayout.NORTH);
            add(bottom, BorderLayout.SOUTH);

            updateData(title, status, creator);
            setControlsEnabled(client.isConnected());
        }

        void updateData(String title, String status, String creator) {
            titleLabel.setText("#" + taskId + " " + title);
            metaLabel.setText("by " + creator + " [" + status + "]");

            statusCombo.putClientProperty("updating", Boolean.TRUE);
            try {
                statusCombo.setSelectedItem(status);
                statusCombo.putClientProperty("currentStatus", status);
            } finally {
                statusCombo.putClientProperty("updating", Boolean.FALSE);
            }
        }

        void revertComboSelection() {
            Object current = statusCombo.getClientProperty("currentStatus");
            if (current != null) {
                statusCombo.putClientProperty("updating", Boolean.TRUE);
                try {
                    statusCombo.setSelectedItem(current);
                } finally {
                    statusCombo.putClientProperty("updating", Boolean.FALSE);
                }
            }
        }

        void setControlsEnabled(boolean enabled) {
            statusCombo.setEnabled(enabled);
        }
    }

    public static void promptAndLaunch(String defaultHost, int defaultPort) {
        SwingUtilities.invokeLater(() -> {
            JTextField hostField = new JTextField(defaultHost);
            JTextField portField = new JTextField(String.valueOf(defaultPort));
            JTextField userField = new JTextField("haikal");

            JPanel form = new JPanel(new GridLayout(0, 2, 6, 6));
            form.add(new JLabel("Server Host:"));
            form.add(hostField);
            form.add(new JLabel("Server Port:"));
            form.add(portField);
            form.add(new JLabel("Username:"));
            form.add(userField);

            JOptionPane pane = new JOptionPane(form, JOptionPane.PLAIN_MESSAGE, JOptionPane.OK_CANCEL_OPTION);
            JDialog dialog = pane.createDialog(null, "Connect to LearnS");
            dialog.setModal(true);
            dialog.setVisible(true);
            dialog.dispose();

            Object selected = pane.getValue();
            if (!(selected instanceof Integer) || ((Integer) selected) != JOptionPane.OK_OPTION) {
                System.exit(0);
            }

            String host = hostField.getText().trim().isEmpty() ? defaultHost : hostField.getText().trim();
            int port = defaultPort;
            try {
                port = Integer.parseInt(portField.getText().trim());
            } catch (NumberFormatException ignored) {
            }
            String username = userField.getText().trim().isEmpty() ? "haikal" : userField.getText().trim();

            LearnSClient client = new LearnSClient(host, port, username);
            client.setBackoff(2000, 10000);
            client.setConnectTimeoutMs(3000);

            LearnSGUI gui = new LearnSGUI(client);
            gui.setVisible(true);
        });
    }

    public static void main(String[] args) {
        String host = args.length > 0 ? args[0] : "127.0.0.1";
        int port = 5050;
        if (args.length > 1) {
            try {
                port = Integer.parseInt(args[1]);
            } catch (NumberFormatException ignored) {
            }
        }
        promptAndLaunch(host, port);
    }
}