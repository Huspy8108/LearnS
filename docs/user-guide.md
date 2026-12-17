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

```
bash
mkdir -p out
javac -cp "lib/*" -d out server/*.java client/*.java tests/*.java
```
### 2. Start the Server
Default port is 5050 (you can optionally pass a custom port as the first argument):

```
java -cp "out:lib/*" LearnSServer 5050
```

### 3. Launch the Swing Client (LearnSGUI)

```
java -cp "out:lib/*" LearnSGUI 127.0.0.1 5050
```

1. Enter Server Host, Server Port, and Username in the connection dialog, then click OK.

2. Once connected, the status banner turns green (CONNECTED) and the server synchronizes    existing tasks (TASK) and recent chat messages (CHAT_MSG).

#### Using the Application
= Add a Task: Type a task title in Add New Study Task and press Enter or click Add Task. New tasks start in TODO and are broadcast to all connected members.

- Move a Task: Use the status dropdown (TODO, DOING, DONE) on any task card to update its column across all clients.

- Live Chat: Type in the bottom-right input box and press Enter or click Send to broadcast messages with HH:mm timestamps.

- Automatic Reconnect: If the connection drops, the status banner switches to DISCONNECTED / RECONNECTING and automatically retries with exponential backoff (2s, 4s, 8s, up to 10s).

