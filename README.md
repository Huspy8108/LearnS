# LearnS — Group Study Shared Board & Live Chat

**LearnS** is a GUI- and socket-based client-server collaborative study application built with Java. Study group members can create study tasks (`TODO`), update task progress in real time (`DOING` -> `DONE`), and communicate via an integrated live chat backed by persistent SQLite storage.

## Team
- **Muhammad Aqsan (5025251199)** — Server Architecture, Multithreading & SQLite Database
- **Muhammad Ludaka Firdaus (5025251102)** — Client Networking, Socket Protocol & Failure Recovery
- **Fany Haikal Ahmad (5025251210)** — Swing GUI, Testing Lead & Documentation

## Requirements
- Java JDK 17 or later
- SQLite JDBC Driver (`lib/sqlite-jdbc-3.45.1.0.jar`) & SLF4J API (`lib/slf4j-api-2.0.12.jar`)

## Build and Run
1. **Compile all source files:**
   ```
   javac -cp '.;lib/*' server/*.java
   javac client/*.java
   ```
   *(Note: On macOS/Linux, replace semicolons `;` with colons `:`)*

2. **Start the Server (default port 5050):**
   ```
   java -cp '.;lib/*;server' LearnSServer 5050
    ```

3. **Start a Client (can be launched across multiple terminals or machines):**
    ```
    java -cp client LearnSGUI localhost 5050
    ```

## Project Structure
   ```
   LearnS/
   ├── client/
   │   ├── LearnSClient.java          # TCP socket client & automatic reconnect logic
   │   └── LearnSGUI.java             # Swing Kanban board & live chat UI
   ├── server/
   │   ├── LearnSServer.java          # Multithreaded TCP server & session broadcaster
   │   ├── ClientHandler.java         # Per-client command parser & protocol handler
   │   └── DatabaseManager.java       # SQLite JDBC persistence layer
   ├── database/
   │   └── schema.sql                 # SQLite table definitions (tasks & messages)
   ├── docs/
   │   ├── protocol.md                # Client-server communication protocol specification
   │   ├── user-guide.md              # Application usage guide & screenshots
   │   └── troubleshooting.md         # Common network/setup issues & solutions
   ├── tests/
   │   └── ConcurrencyTest.java       # Multi-client load & concurrency test suite
   └── lib/
       ├── sqlite-jdbc-3.45.1.0.jar
       └── slf4j-api-2.0.12.jar
   ```