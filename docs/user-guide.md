# LearnS — User Guide

## Overview
**LearnS** is a real-time collaborative study room desktop application built with Java. It combines a **Kanban task board** (`TODO`, `DOING`, `DONE`) and a **live room chat** backed by a multithreaded TCP server and an **SQLite** database (`learns.db`).

## Prerequisites
- **Java JDK 17+** (or compatible Java version supporting switch expressions and text blocks).
- Dependencies inside `lib/`:
  - `lib/sqlite-jdbc-3.45.1.0.jar`
  - `lib/slf4j-api-2.0.12.jar`

## Compilation & Running

### 1. Compile Server, Client, and Tests
From the `LearnS/` root directory:

**Linux / macOS:**
```bash
mkdir -p out
javac -cp "lib/*" -d out server/*.java client/*.java tests/*.java
```

**Windows (PowerShell):**
```powershell
if (!(Test-Path out)) { New-Item -ItemType Directory -Path out | Out-Null }
javac -cp "lib/*" -d out server\*.java client\*.java tests\*.java
```

### 2. Start the Server
The default port is `5050` (you can optionally pass a custom port as the first argument):

**Linux / macOS:**
```bash
java -cp "out:lib/*" LearnSServer 5050
```

**Windows (PowerShell):**
```powershell
java -cp "out;lib/*" LearnSServer 5050
```

### 3. Launch the Swing Client (`LearnSGUI`)

**Linux / macOS:**
```bash
java -cp "out:lib/*" LearnSGUI 127.0.0.1 5050
```

**Windows (PowerShell):**
```powershell
java -cp "out;lib/*" LearnSGUI 127.0.0.1 5050
```

1. Enter **Server Host**, **Server Port**, and **Username** in the connection dialog, then click **OK**.
2. Once connected, the status banner turns green (`CONNECTED`) and the server synchronizes existing tasks (`TASK`) and recent chat messages (`CHAT_MSG`).

## Using the Application
- **Add a Task:** Type a task title in **Add New Study Task** and press `Enter` or click **Add Task**. New tasks start in `TODO` and are broadcast to all connected members.
- **Move a Task:** Use the status dropdown (`TODO`, `DOING`, `DONE`) on any task card to update its column across all clients.
- **Live Chat:** Type in the bottom-right input box and press `Enter` or click **Send** to broadcast messages with `HH:mm` timestamps.
- **Automatic Reconnect:** If the connection drops, the status banner switches to `DISCONNECTED` / `RECONNECTING` and automatically retries with exponential backoff (2s, 4s, 8s, up to 10s).

<img width="1068" height="659" alt="{3BD93861-D430-4415-A562-6D53F6811E29}" src="https://github.com/user-attachments/assets/925c5e83-e21c-43ce-ba1e-91a598bd3dbc" />


## Running Automated Tests (`ConcurrencyTest`)
`ConcurrencyTest` validates multi-client connectivity, protocol robustness, concurrent task/chat operations, persistence, crash recovery, and resource cleanup, then saves a report to `tests/reports/`.

**Full automated run (auto-starts and stops `LearnSServer`; make sure port `5050` is free):**
```powershell
java -cp "out;lib/*" ConcurrencyTest --manage-server --clients=10 --tasks=3 --msgs=5
```

**Against an already running server (skips server-down test S7):**
```powershell
java -cp "out;lib/*" ConcurrencyTest 127.0.0.1 5050 --clients=10 --tasks=3 --msgs=5 --skip-server-down
```

## Troubleshooting
- **`Address already in use: bind`:** Another `LearnSServer` instance is still using port `5050`. Stop the previous Java process or start the server on another port (e.g., `5051`) and update the port in the client dialog.
- **`Could not find or load main class`:** Make sure you run `java` from the `LearnS/` root directory after compiling successfully to `out/`, and use `;` on Windows or `:` on Linux/macOS in `-cp`.
- **`SLF4J(W): No SLF4J providers were found`:** This warning is harmless and does not affect server or client operation.
