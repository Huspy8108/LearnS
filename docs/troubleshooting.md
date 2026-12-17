# LearnS — Troubleshooting Guide

## 1. `BindException: Address already in use` When Starting Server

- **Cause:** Port `5050` (or the chosen port) is already occupied by another process or a previous `LearnSServer` instance.

- **Solution:** Stop the existing Java process using the port or start the server on another port:

  ```
  bash
  java -cp "out:lib/*" LearnSServer 5060
  ```

## 2. No suitable driver found for jdbc:sqlite:learns.db

Cause: lib/sqlite-jdbc-3.45.1.0.jar or lib/slf4j-api-2.0.12.jar is missing from the classpath at runtime.

Solution: Ensure both JAR files exist in lib/ and include "lib/*" in the java -cp command.

## 3. Client Stays in RECONNECTING or Fails to Connect

Cause: LearnSServer is not running, the host/port is wrong, or a firewall blocks the TCP port.

Solution:

Verify the server prints [LearnS Server] Ready and listening for connections..

Confirm both client and server use the same host IP and port (default 5050).

Check local firewall rules if testing across two machines.

## 4. Task or Chat Actions Do Not Send

Cause: Client state is not CONNECTED (e.g., still connecting, reconnecting, or closed), or input text is empty.

Solution: Check the top status banner—controls are enabled only when the state is CONNECTED.

## 5. LearnSClient already started Exception

Cause: client.connect() was called more than once on the same LearnSClient instance.

Solution: Call connect() only once per instance; automatic retries on network drops are already handled internally inside runLoop().

## 6. Characters Like | Inside Task Titles or Chat Messages

Cause: The wire protocol uses | as a field delimiter (|).

Solution: LearnSClient.clean(...) sanitizes | into / on outgoing helper methods (addTask, moveTask, chat), and ClientHandler splits commands using raw.split("\\|", 3). Avoid relying on raw | characters in inputs.
