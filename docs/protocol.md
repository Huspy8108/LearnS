# LearnS Communication Protocol

## Transport & Framing
- **Transport:** TCP Socket (`UTF-8`)
- **Framing Rule:** *One Message, One Line* — every message ends with a newline character (`\n`) and is immediately flushed.
- **Delimiter:** The pipe character (`|`) separates the command keyword from its arguments.

## Protocol Specification Table

| Direction | Message Format | Description & Expected Behavior |
| :--- | :--- | :--- |
| Client -> Server | `LOGIN\|<username>` | Registers the user session. The server responds with stored task (`TASK`) and chat (`CHAT_MSG`) history from SQLite, then broadcasts `INFO` to all active clients. |
| Client -> Server | `ADD_TASK\|<title>` | Creates a new study task with initial status `TODO`. The server persists it to SQLite and broadcasts `TASK` to all clients. |
| Client -> Server | `MOVE_TASK\|<id>\|<status>` | Updates a task's status (`TODO`, `DOING`, or `DONE`). The server updates SQLite and broadcasts the updated `TASK` to all clients. |
| Client -> Server | `CHAT\|<message>` | Sends a chat message to the study room. The server attaches a timestamp (`HH:mm`), stores it in SQLite, and broadcasts `CHAT_MSG` to all clients. |
| Client -> Server | `QUIT` | Gracefully closes the client session. |
| Server -> Client | `TASK\|<id>\|<title>\|<status>\|<creator>` | Synchronizes or broadcasts a task item to update the client GUI board. |
| Server -> Client | `CHAT_MSG\|<time>\|<username>\|<message>` | Synchronizes or broadcasts a chat message with timestamp and sender name. |
| Server -> Client | `INFO\|<system_message>` | System notification when a member joins or disconnects from the study room. |
| Server -> Client | `ERROR\|<error_reason>` | Rejection message returned when a command format is malformed or invalid. |

## Failure Handling
1. **Server Down:** The client detects an `IOException` or end-of-stream (`EOF`), updates the GUI status banner to indicate disconnection, and attempts automatic reconnection using exponential backoff (2s, 4s, 8s, capped at 10s).
2. **Client Down:** The server detects `EOF` (`readLine() == null`) or `IOException`, runs the `finally` block to remove the client from active sessions, closes the socket cleanly to prevent thread leaks, and broadcasts an `INFO` notice to remaining clients.