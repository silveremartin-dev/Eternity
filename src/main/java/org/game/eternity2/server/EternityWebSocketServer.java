/*
 * MIT License
 *
 * Copyright (c) 2026 Silvere Martin-Michiellot, Antigravity
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */
package org.game.eternity2.server;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.java_websocket.WebSocket;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.server.WebSocketServer;

import java.net.InetSocketAddress;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * @author Silvere Martin-Michiellot
 * @author Antigravity
 * @since 1.0
 */
public class EternityWebSocketServer extends WebSocketServer {
    private static final Logger logger = LogManager.getLogger(EternityWebSocketServer.class);

    private final EternityServer gameServer;
    private final Gson gson = new Gson();
    private final Map<WebSocket, String> authenticatedUsers = new ConcurrentHashMap<>();
    private final org.game.eternity2.server.security.JwtProvider jwtProvider =
            new org.game.eternity2.server.security.JwtProvider();

    public EternityWebSocketServer(int port, EternityServer gameServer) {
        super(new InetSocketAddress(port));
        this.gameServer = gameServer;
        setReuseAddr(true);
    }

    @Override
    public void onOpen(WebSocket conn, ClientHandshake handshake) {
        String origin = handshake != null ? handshake.getFieldValue("Origin") : null;
        if (origin != null && !origin.isEmpty() && !isAllowedOrigin(origin)) {
            logger.warn("Rejected WebSocket connection from disallowed origin: {}", origin);
            conn.close(1008, "Disallowed origin");
            return;
        }
        logger.info("New WebSocket connection: {}", conn.getRemoteSocketAddress());
    }

    private boolean isAllowedOrigin(String origin) {
        String allowedEnv = System.getenv("WS_ALLOWED_ORIGINS");
        if (allowedEnv != null && !allowedEnv.isBlank()) {
            for (String allowed : allowedEnv.split(",")) {
                if (origin.equalsIgnoreCase(allowed.trim())) {
                    return true;
                }
            }
            return false;
        }
        // Default: allow localhost / 127.0.0.1 / null (local file:// web client)
        return origin.equals("null")
                || origin.startsWith("http://localhost")
                || origin.startsWith("https://localhost")
                || origin.startsWith("http://127.0.0.1")
                || origin.startsWith("https://127.0.0.1");
    }

    @Override
    public void onClose(WebSocket conn, int code, String reason, boolean remote) {
        logger.info("Closed WebSocket connection: {}", conn.getRemoteSocketAddress());
        authenticatedUsers.remove(conn);
    }

    @Override
    public void onMessage(WebSocket conn, String message) {
        try {
            JsonObject json = JsonParser.parseString(message).getAsJsonObject();
            String command = json.get("command").getAsString();

            switch (command) {
                case "LOGIN":
                    handleLogin(conn, json);
                    break;
                case "JOB_REQUEST":
                    handleJobRequest(conn, json);
                    break;
                case "SERVER_STATS":
                    handleServerStats(conn);
                    break;
                case "RESULT_SUBMISSION":
                    handleResultSubmission(conn, json);
                    break;
                default:
                    sendError(conn, "Unknown command: " + command);
            }
        } catch (Exception e) {
            logger.error("Error processing WebSocket message", e);
            sendError(conn, "Invalid message format");
        }
    }

    private void handleServerStats(WebSocket conn) {
        JobManager.JobStatistics stats = gameServer.getJobManager().getStatistics();
        ServerStatistics serverStats = gameServer.getStatistics();

        JsonObject response = new JsonObject();
        response.addProperty("command", "SERVER_STATS");
        response.addProperty("activeClients", serverStats.getActiveClients());
        response.addProperty("piecesPerSecond", serverStats.getPiecesPerSecond());
        response.addProperty("totalJobs", stats.total());
        response.addProperty("completedJobs", stats.completed());
        response.addProperty("completionPercentage", stats.getCompletionPercentage());
        org.game.eternity2.model.BoardPrimitive masterBoard = gameServer.getMasterBoard();
        if (masterBoard != null) {
            int w = masterBoard.getWidth();
            int h = masterBoard.getHeight();
            int maxScore = (w - 1) * h + w * (h - 1) + 2 * w + 2 * h;
            response.addProperty("bestScore", masterBoard.computeScore());
            response.addProperty("maxScore", maxScore);
            response.addProperty("boardWidth", w);
            response.addProperty("boardHeight", h);
            response.addProperty("placedCount", masterBoard.getPlacedCount());
        } else {
            response.addProperty("bestScore", 0);
            response.addProperty("maxScore", 0);
            response.addProperty("placedCount", 0);
        }
        response.addProperty("uptimeMs", serverStats.getUptimeMs());

        conn.send(gson.toJson(response));
    }

    private void handleLogin(WebSocket conn, JsonObject json) {
        // Support JWT token authentication
        if (json.has("token")) {
            String token = json.get("token").getAsString();
            String tokenUser = jwtProvider.getUsername(token);
            if (tokenUser == null || tokenUser.isBlank()) {
                sendError(conn, "Invalid or expired JWT token");
                return;
            }
            authenticatedUsers.put(conn, tokenUser);
            JsonObject response = new JsonObject();
            response.addProperty("command", "LOGIN_SUCCESS");
            response.addProperty("message", "Welcome " + tokenUser);
            conn.send(gson.toJson(response));
            return;
        }

        if (!json.has("username") || !json.has("password")) {
            sendError(conn, "Missing username or password");
            return;
        }
        String username = json.get("username").getAsString();
        String password = json.get("password").getAsString();
        if (username.isBlank() || password.isBlank()) {
            sendError(conn, "Username and password must not be empty");
            return;
        }

        if (gameServer.getUserDatabase() == null) {
            sendError(conn, "Authentication service unavailable");
            return;
        }
        if (!gameServer.getUserDatabase().authenticateUser(username, password)) {
            if (!gameServer.getUserDatabase().registerUser(username, password)) {
                sendError(conn, "Authentication failed");
                return;
            }
        }
        authenticatedUsers.put(conn, username);

        JsonObject response = new JsonObject();
        response.addProperty("command", "LOGIN_SUCCESS");
        response.addProperty("message", "Welcome " + username);
        conn.send(gson.toJson(response));
    }

    private void handleJobRequest(WebSocket conn, JsonObject json) {
        if (!authenticatedUsers.containsKey(conn)) {
            sendError(conn, "Not authenticated");
            return;
        }

        JsonObject response = new JsonObject();
        response.addProperty("command", "NO_JOB");
        response.addProperty("message", "WebSocket job dispatch not yet implemented; use TCP or gRPC worker clients");
        conn.send(gson.toJson(response));
    }

    private void handleResultSubmission(WebSocket conn, JsonObject json) {
        if (!authenticatedUsers.containsKey(conn)) {
            sendError(conn, "Not authenticated");
            return;
        }
        sendError(conn, "WebSocket result submission not yet implemented; use TCP or gRPC worker clients");
    }

    private void sendError(WebSocket conn, String message) {
        JsonObject response = new JsonObject();
        response.addProperty("command", "ERROR");
        response.addProperty("message", message);
        conn.send(gson.toJson(response));
    }

    @Override
    public void onError(WebSocket conn, Exception ex) {
        logger.error("WebSocket error", ex);
    }

    @Override
    public void onStart() {
        logger.info("WebSocket Server started on port: {}", getPort());
    }
}
