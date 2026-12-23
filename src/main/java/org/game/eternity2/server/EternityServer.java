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

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.game.eternity2.model.BoardPrimitive;
import org.game.eternity2.model.Hint;
import org.game.eternity2.model.PiecePrimitive;
import org.game.eternity2.server.strategy.BorderFirstStrategy;
import org.game.eternity2.server.redis.ConstraintCache;
import org.game.eternity2.server.redis.RedisConnectionManager;

import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import io.grpc.Server;
import io.grpc.ServerBuilder;
import org.game.eternity2.server.grpc.EternityServiceImpl;

/**
 * The server to be used to dispatch packets between clients.
 *
 * @author Silvere Martin-Michiellot
 * @version 2.2
  * @author Antigravity
  * @since 1.0
 */
public class EternityServer {
    private static final Logger logger = LogManager.getLogger(EternityServer.class);
    public static final int DEFAULT_PORT = 12345;
    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm:ss");

    private int port;
    private ServerUI gui;
    private ServerSocket serverSocket;
    private volatile boolean isRunning;
    private ExecutorService clientExecutor;
    private final List<ClientHandler> clients;
    private final Object boardLock = new Object();
    private final Object checkpointLock = new Object();

    private volatile BoardPrimitive masterBoard;
    private JobManager jobManager;
    private JsonUserDatabase userDatabase;
    private ServerStatistics statistics;
    private EternityWebSocketServer webSocketServer;
    private Server grpcServer;
    private com.sun.net.httpserver.HttpServer metricsServer;
    private ExecutorService metricsExecutor;

    private RedisConnectionManager redisManager;
    private ConstraintCache constraintCache;
    private final java.util.Map<String, Double> clientThroughput = new java.util.concurrent.ConcurrentHashMap<>();
    private volatile long[] activePieces;

    public EternityServer(int port) {
        this.port = port;
        this.clients = new java.util.ArrayList<>();
        // masterBoard will be initialized in initializeGame
        this.jobManager = new JobManager();
        this.userDatabase = new JsonUserDatabase();
        this.statistics = new ServerStatistics();

        // Start throughput reporter
        Thread throughputThread = new Thread(() -> {
            while (true) {
                try {
                    Thread.sleep(1000);
                    double totalPps = clientThroughput.values().stream().mapToDouble(d -> d).sum();
                    statistics.setPiecesPerSecond((int) totalPps);
                    if (gui != null) {
                        gui.updateThroughput(totalPps);
                    }
                    // Decay old throughputs? Or let clients update them.
                    // Actually, let's clear it if no update for 5 seconds.
                } catch (InterruptedException e) {
                    break;
                }
            }
        });
        throughputThread.setDaemon(true);
        throughputThread.start();

        // Initialize Redis components with environment-based configuration
        try {
            String redisHost = System.getenv().getOrDefault("REDIS_HOST", "localhost");
            int redisPort = Integer.parseInt(System.getenv().getOrDefault("REDIS_PORT", "6379"));
            this.redisManager = new RedisConnectionManager(redisHost, redisPort);
            this.constraintCache = new ConstraintCache(redisManager);
            logger.info("Redis connection established to {}:{} and Constraint Cache initialized", redisHost, redisPort);
        } catch (Exception e) {
            logger.warn("Redis not available. Constraint Cache will be disabled.", e);
        }
    }
 
    public boolean isRunning() {
        return isRunning;
    }

    public void initializeGame(int sizeX, int sizeY, String strategyName, List<Hint> hints, long[] pieces) {
        this.activePieces = pieces;
        // Create board using primitives
        this.masterBoard = new BoardPrimitive(sizeX, sizeY);

        if (hints == null) {
            hints = new ArrayList<>();
        }

        // Apply hints onto masterBoard
        if (pieces != null) {
            for (Hint hint : hints) {
                long matchedPiece = 0;
                for (long p : pieces) {
                    if (PiecePrimitive.getId(p) == hint.tileId()) {
                        matchedPiece = p;
                        break;
                    }
                }
                if (matchedPiece != 0) {
                    long rotatedPiece = matchedPiece;
                    for (int r = 0; r < hint.rotation(); r++) {
                        rotatedPiece = PiecePrimitive.rotateCW(rotatedPiece);
                    }
                    masterBoard.placePiece(hint.col(), hint.row(), rotatedPiece);
                }
            }
        }

        // Select strategy
        WorkStrategy strategy;
        if ("Scanline".equalsIgnoreCase(strategyName)) {
            strategy = new org.game.eternity2.server.strategy.ScanlineStrategy();
        } else {
            strategy = new BorderFirstStrategy();
        }

        // Initialize the job manager
        jobManager.initializeJobs(masterBoard, hints, strategy);

        // Try to load checkpoint
        try {
            java.nio.file.Path checkpointPath = java.nio.file.Path.of("data/master_board_checkpoint.json");
            if (java.nio.file.Files.exists(checkpointPath)) {
                BoardPrimitive checkpoint = org.game.eternity2.io.PuzzleLoaderWriter.loadSolution(checkpointPath, pieces);
                if (checkpoint.getWidth() == sizeX && checkpoint.getHeight() == sizeY) {
                    this.masterBoard = checkpoint;
                    statistics.updateBestBoard(masterBoard);
                    logger.info("Loaded master board checkpoint with score {}", masterBoard.computeScore());
                    if (gui != null) {
                        gui.log(timestamp() + " Resumed from checkpoint (Score: " + masterBoard.computeScore() + ")");
                        gui.updateBestBoard(masterBoard);
                    }
                }
            }
        } catch (Exception e) {
            logger.warn("Could not load checkpoint: {}", e.getMessage());
        }

        if (gui != null) {
            gui.updateBestBoard(masterBoard);
        }

        logger.info("Game initialized: {}x{} board, Strategy: {}, Jobs: {}",
                sizeX, sizeY, strategyName, jobManager.getStatistics().getTotalJobs());
    }

    public void startServer() {
        if (isRunning) {
            return;
        }
        isRunning = true;

        // Virtual thread per task executor
        this.clientExecutor = Executors.newVirtualThreadPerTaskExecutor();
        this.isRunning = true;

        // Start WebSocket server on port + 1
        try {
            this.webSocketServer = new EternityWebSocketServer(port + 1, this);
            this.webSocketServer.start();
        } catch (Exception e) {
            logger.warn("Failed to start WebSocket server on port {}: {}", port + 1, e.getMessage());
        }

        Thread serverThread = new Thread(() -> {
            try {
                serverSocket = new ServerSocket(port);
                if (gui != null) {
                    gui.log(timestamp() + " Server started on port " + port + " (Virtual Threads)");
                    gui.setServerStatus(true);
                }
                while (isRunning) {
                    try {
                        Socket clientSocket = serverSocket.accept();
                        clientSocket.setSoTimeout(300_000);
                        if (gui != null) {
                            gui.log(timestamp() + " New connection from " + clientSocket.getInetAddress());
                        }
                        ClientHandler handler = new ClientHandler(clientSocket);

                        // Submit to Virtual Thread pool (handler registers itself once streams are ready)
                        clientExecutor.submit(handler);
                    } catch (IOException e) {
                        if (isRunning && gui != null) {
                            gui.log(timestamp() + " Error accepting connection: " + e.getMessage());
                        }
                    }
                }
            } catch (IOException e) {
                if (gui != null) {
                    gui.log(timestamp() + " Could not listen on port " + port);
                }
                stopServer();
            }
        });
        serverThread.setDaemon(true);
        serverThread.start();

        // Start gRPC Server
        try {
            int grpcPort = port + 2;
            grpcServer = ServerBuilder.forPort(grpcPort)
                    .addService(new EternityServiceImpl(this))
                    .intercept(new org.game.eternity2.server.security.AuthInterceptor())
                    .build()
                    .start();
            logger.info("gRPC Server started on port " + grpcPort);
            if (gui != null) {
                gui.log(timestamp() + " gRPC Server started on port " + grpcPort);
            }
        } catch (IOException e) {
            logger.error("Failed to start gRPC server", e);
        }

        // Start Prometheus metrics HTTP endpoint
        try {
            int metricsPort = port + 3;
            metricsServer = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress(metricsPort), 0);
            metricsServer.createContext("/metrics", exchange -> {
                String body = org.game.eternity2.server.monitoring.MetricsProvider.getInstance().scrape();
                byte[] bytes = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/plain; version=0.0.4; charset=utf-8");
                exchange.sendResponseHeaders(200, bytes.length);
                try (java.io.OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            });
            metricsServer.createContext("/health", exchange -> {
                String body = "{\"status\":\"UP\"}";
                byte[] bytes = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
                exchange.sendResponseHeaders(200, bytes.length);
                try (java.io.OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            });
            metricsServer.createContext("/ready", exchange -> {
                String body = "{\"status\":\"READY\"}";
                byte[] bytes = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
                exchange.sendResponseHeaders(200, bytes.length);
                try (java.io.OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            });
            metricsExecutor = Executors.newVirtualThreadPerTaskExecutor();
            metricsServer.setExecutor(metricsExecutor);
            metricsServer.start();
            logger.info("Prometheus metrics endpoint started on http://localhost:{}/metrics", metricsPort);
            if (gui != null) {
                gui.log(timestamp() + " Prometheus metrics on http://localhost:" + metricsPort + "/metrics");
            }
        } catch (IOException e) {
            logger.warn("Failed to start Prometheus metrics endpoint: {}", e.getMessage());
        }
    }

    public void stopServer() {
        if (!isRunning) {
            return;
        }
        isRunning = false;
        try {
            if (serverSocket != null && !serverSocket.isClosed()) {
                serverSocket.close();
            }
            if (clientExecutor != null) {
                clientExecutor.shutdown();
            }
            if (metricsServer != null) {
                metricsServer.stop(1);
                metricsServer = null;
            }
            if (metricsExecutor != null) {
                metricsExecutor.shutdownNow();
                metricsExecutor = null;
            }
            
            if (webSocketServer != null) {
                try {
                    webSocketServer.stop(1000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                webSocketServer = null;
            }

            if (grpcServer != null) {
                grpcServer.shutdown();
                try {
                    if (!grpcServer.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS)) {
                        grpcServer.shutdownNow();
                    }
                } catch (InterruptedException e) {
                    grpcServer.shutdownNow();
                }
                grpcServer = null;
            }

            if (redisManager != null) {
                try {
                    redisManager.shutdown();
                } catch (Exception e) {
                    logger.debug("Error shutting down Redis manager: {}", e.getMessage());
                }
            }

            // Thread-safe client iteration and cleanup
            List<ClientHandler> clientsCopy;
            synchronized (clients) {
                clientsCopy = new ArrayList<>(clients);
                clients.clear();
            }

            for (ClientHandler client : clientsCopy) {
                client.close();
            }

            if (gui != null) {
                gui.updateClientCount(0);
                gui.log(timestamp() + " Server stopped.");
                gui.setServerStatus(false);
            }
        } catch (IOException e) {
            if (gui != null) {
                gui.log(timestamp() + " Error stopping server: " + e.getMessage());
            }
        }
    }

    public void setGui(ServerUI gui) {
        this.gui = gui;
    }

    public JobManager getJobManager() {
        return jobManager;
    }

    public JsonUserDatabase getUserDatabase() {
        return userDatabase;
    }

    public ServerStatistics getStatistics() {
        return statistics;
    }

    public BoardPrimitive getMasterBoard() {
        synchronized (boardLock) {
            return masterBoard;
        }
    }

    public void updateMasterBoard(BoardPrimitive resultBoard) {
        updateMasterBoard(resultBoard, "cluster");
    }

    public void updateMasterBoard(BoardPrimitive resultBoard, String sourceUser) {
        if (resultBoard == null) return;
        if (!resultBoard.isValid()) {
            logger.warn("Rejected invalid board submission from {}", sourceUser);
            return;
        }
        BoardPrimitive checkpointToSave = null;
        BoardPrimitive updatedBoard = null;
        synchronized (boardLock) {
            if (masterBoard != null
                    && (resultBoard.getWidth() != masterBoard.getWidth()
                        || resultBoard.getHeight() != masterBoard.getHeight())) {
                logger.warn("Rejected mismatched board dimensions ({}x{} vs {}x{}) from {}",
                        resultBoard.getWidth(), resultBoard.getHeight(),
                        masterBoard.getWidth(), masterBoard.getHeight(), sourceUser);
                return;
            }
            if (masterBoard == null || resultBoard.computeScore() > masterBoard.computeScore()) {
                masterBoard = resultBoard;
                updatedBoard = masterBoard;
                checkpointToSave = masterBoard.copy();
            }
        }
        if (updatedBoard != null) {
            statistics.updateBestBoard(updatedBoard);
            statistics.incrementPiecesSolved(updatedBoard.getPlacedCount());
            if (gui != null) {
                String formatted = org.game.eternity2.util.BoardRenderer.formatScore(
                        updatedBoard.computeScore(), updatedBoard.getWidth(), updatedBoard.getHeight());
                gui.log(timestamp() + " [NEW BEST] " + formatted + " from " + sourceUser);
                gui.updateBestBoard(updatedBoard);
            }
            broadcastPacket(new EternityPacket(
                new EternityUser("SERVER", ""),
                EternityPacket.Command.BEST_BOARD_UPDATE,
                updatedBoard
            ));
            final BoardPrimitive toSave = checkpointToSave;
            Thread.ofVirtual().start(() -> saveCheckpointAtomically(toSave));
        }
    }

    private void saveCheckpointAtomically(BoardPrimitive checkpointToSave) {
        synchronized (checkpointLock) {
            try {
                java.nio.file.Path dataDir = java.nio.file.Path.of("data");
                java.nio.file.Files.createDirectories(dataDir);
                java.nio.file.Path tmpFile = dataDir.resolve("master_board_checkpoint.json.tmp");
                java.nio.file.Path targetFile = dataDir.resolve("master_board_checkpoint.json");
                org.game.eternity2.io.PuzzleLoaderWriter.saveSolution(tmpFile, checkpointToSave);
                try {
                    java.nio.file.Files.move(tmpFile, targetFile,
                            java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                    java.nio.file.Files.move(tmpFile, targetFile,
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (IOException e) {
                logger.error("Failed to save checkpoint", e);
            }
        }
    }

    private String timestamp() {
        return "[" + LocalTime.now().format(TIME_FORMATTER) + "]";
    }

    public void broadcastPacket(EternityPacket packet) {
        List<ClientHandler> clientsCopy;
        synchronized (clients) {
            clientsCopy = new ArrayList<>(clients);
        }
        for (ClientHandler client : clientsCopy) {
            try {
                client.sendPacket(packet);
            } catch (IOException e) {
                logger.warn("Failed to broadcast packet to " + client.username);
            }
        }
    }

    /** Handles communication with a single client. */
    private class ClientHandler implements Runnable {
        private final Socket socket;
        private ObjectOutputStream out;
        private ObjectInputStream in;
        private volatile boolean connected;
        private final java.util.concurrent.atomic.AtomicBoolean closed = new java.util.concurrent.atomic.AtomicBoolean(false);
        private volatile String username;

        public ClientHandler(Socket socket) {
            this.socket = socket;
            this.connected = true;
            statistics.incrementActiveClients();
        }

        @Override
        public void run() {
            try {
                out = new ObjectOutputStream(socket.getOutputStream());
                out.flush();
                in = new ObjectInputStream(socket.getInputStream());
                java.io.ObjectInputFilter filter = java.io.ObjectInputFilter.Config.createFilter(
                    "maxdepth=12;maxrefs=2000;maxarray=4096;maxbytes=2097152;"
                    + "org.game.eternity2.server.EternityPacket;"
                    + "org.game.eternity2.server.EternityPacket$Command;"
                    + "org.game.eternity2.server.EternityUser;"
                    + "org.game.eternity2.server.Job;"
                    + "org.game.eternity2.server.Job$Position;"
                    + "org.game.eternity2.server.ServerStatus;"
                    + "org.game.eternity2.model.BoardPrimitive;"
                    + "java.time.Ser;java.time.Duration;"
                    + "java.lang.String;java.lang.Double;java.lang.Integer;java.lang.Long;java.lang.Enum;java.lang.Number;"
                    + "java.util.ArrayList;java.util.List;java.util.Collections$EmptyList;"
                    + "[J;[I;[Ljava.lang.String;;!*"
                );
                in.setObjectInputFilter(filter);

                synchronized (clients) {
                    clients.add(this);
                    if (gui != null) {
                        gui.updateClientCount(clients.size());
                    }
                }

                while (connected && isRunning) {
                    try {
                        Object obj = in.readObject();
                        if (obj instanceof EternityPacket) {
                            processPacket((EternityPacket) obj);
                        }
                    } catch (ClassNotFoundException e) {
                        if (gui != null) {
                            gui.log(timestamp() + " Invalid packet from " + socket.getInetAddress());
                        }
                    }
                }
            } catch (IOException e) {
                if (gui != null) {
                    gui.log(timestamp() + " Client disconnected: " + socket.getInetAddress());
                }
            } finally {
                close();
            }
        }

        private void processPacket(EternityPacket packet) throws IOException {
            if (packet == null || packet.getCommand() == null || packet.getUser() == null
                    || packet.getUser().getLogin() == null) {
                logger.warn("Dropped malformed packet from {}", socket.getInetAddress());
                return;
            }

            boolean isStat = (packet.getCommand() == EternityPacket.Command.STATISTICS_UPDATE);
            statistics.incrementPacketsReceived(isStat);

            String rawPacketId = packet.getPacketId() != null ? packet.getPacketId() : "unknown";
            String packetIdShort = rawPacketId.length() >= 8 ? rawPacketId.substring(0, 8) : rawPacketId;
            String requestedLogin = packet.getUser().getLogin();

            // Enforce authentication for all commands except LOGIN and REGISTER
            if (username == null
                    && packet.getCommand() != EternityPacket.Command.LOGIN
                    && packet.getCommand() != EternityPacket.Command.REGISTER) {
                logger.warn("Rejected unauthenticated {} from {}", packet.getCommand(), socket.getInetAddress());
                sendPacket(new EternityPacket(new EternityUser("SERVER", ""),
                        EternityPacket.Command.MESSAGE, "Authentication required"));
                return;
            }

            String effectiveUser = (username != null) ? username : requestedLogin;
            EternityUser safeUser = new EternityUser(effectiveUser, "");

            if (gui != null) {
                gui.log(String.format("%s [%s] %s from %s",
                        timestamp(), packetIdShort, packet.getCommand(), effectiveUser));
            }

            switch (packet.getCommand()) {
                case LOGIN:
                    String pwd = packet.getUser().getPassword();
                    if (pwd == null || pwd.isEmpty()) {
                        sendPacket(new EternityPacket(new EternityUser(requestedLogin, ""),
                                EternityPacket.Command.MESSAGE, "Authentication failed"));
                        break;
                    }
                    if (!userDatabase.authenticateUser(requestedLogin, pwd)) {
                        if (userDatabase.registerUser(requestedLogin, pwd)) {
                            if (gui != null) {
                                gui.log(timestamp() + " User auto-registered: " + requestedLogin);
                            }
                            username = requestedLogin;
                            sendPacket(new EternityPacket(new EternityUser(username, ""),
                                    EternityPacket.Command.MESSAGE,
                                    "Welcome (auto-registered) " + username));
                        } else {
                            sendPacket(new EternityPacket(new EternityUser(requestedLogin, ""),
                                    EternityPacket.Command.MESSAGE, "Authentication failed"));
                        }
                    } else {
                        if (gui != null) {
                            gui.log(timestamp() + " User logged in: " + requestedLogin);
                        }
                        username = requestedLogin;
                        sendPacket(new EternityPacket(new EternityUser(username, ""),
                                EternityPacket.Command.MESSAGE, "Welcome " + username));
                    }
                    if (username != null && activePieces != null) {
                        sendPacket(new EternityPacket(new EternityUser(username, ""),
                                EternityPacket.Command.PUZZLE_DEFINITION, activePieces));
                    }
                    break;

                case REGISTER:
                    boolean registered = userDatabase.registerUser(
                            requestedLogin, packet.getUser().getPassword());
                    String regMsg = registered ? "Registration successful" : "User already exists";
                    sendPacket(new EternityPacket(new EternityUser(requestedLogin, ""),
                            EternityPacket.Command.MESSAGE, regMsg));
                    break;

                case CHANGE_PASSWORD:
                    if (packet.getPayload() instanceof String newPassword) {
                        boolean changed = userDatabase.changePassword(
                                username,
                                packet.getUser().getPassword(),
                                newPassword);
                        String msg = changed ? "Password changed" : "Password change failed";
                        sendPacket(new EternityPacket(safeUser,
                                EternityPacket.Command.MESSAGE, msg));
                    }
                    break;

                case DELETE_ACCOUNT:
                    boolean deleted = userDatabase.deleteUser(
                            username, packet.getUser().getPassword());
                    String delMsg = deleted ? "Account deleted" : "Account deletion failed";
                    sendPacket(new EternityPacket(safeUser,
                            EternityPacket.Command.MESSAGE, delMsg));
                    if (deleted) {
                        username = null;
                    }
                    break;

                case RESULT_SUBMISSION:
                case JOB_REQUEST:
                case JOB_REQUEST_NEW:
                    if (packet.getCommand() == EternityPacket.Command.RESULT_SUBMISSION) {
                        BoardPrimitive resultBoard = null;
                        if (packet.getPayload() instanceof BoardPrimitive bp) {
                            resultBoard = bp;
                        }
                        if (!"INTERMEDIATE".equals(packet.getStatus())) {
                            jobManager.markClientJobCompleted(username, resultBoard);
                        }
                    }

                    if (packet.getPayload() instanceof BoardPrimitive resultBoard) {
                        updateMasterBoard(resultBoard, username);
                    }
                    
                    // ONLY dispatch new job if it's a request, NOT on result submission
                    if (packet.getCommand() != EternityPacket.Command.RESULT_SUBMISSION) {
                        Job job = jobManager.getNextJob(username);
                        if (job != null) {
                            sendPacket(new EternityPacket(safeUser, EternityPacket.Command.JOB_DISPATCH_NEW, job));
                        } else {
                            sendPacket(new EternityPacket(safeUser, EternityPacket.Command.MESSAGE, "No jobs available"));
                        }
                    }
                    break;

                case SERVER_STATUS_REQUEST:
                    BoardPrimitive currentMaster = getMasterBoard();
                    ServerStatus status = new ServerStatus(
                            true,
                            statistics.getActiveClients(),
                            statistics.getTotalClients(),
                            statistics.getTotalComputeTimeMs(),
                            statistics.getUptimeMs(),
                            statistics.getAverageComputeTimePerClient(),
                            statistics.getPiecesPerSecond(),
                            currentMaster != null ? currentMaster.computeScore() : 0,
                            statistics.getDataPacketsSent() + statistics.getStatPacketsSent(),
                            statistics.getDataPacketsReceived() + statistics.getStatPacketsReceived());
                    sendPacket(new EternityPacket(safeUser,
                            EternityPacket.Command.SERVER_STATUS_RESPONSE, status));
                    break;

                case MESSAGE:
                    if (gui != null) {
                        gui.log(timestamp() + " Message from " + username
                                + ": " + packet.getPayload());
                    }
                    break;

                case STATISTICS_UPDATE:
                    if (packet.getPayload() instanceof Double clientPps) {
                        if (Double.isFinite(clientPps) && clientPps >= 0) {
                            clientThroughput.put(username, clientPps);
                        }
                    }
                    break;

                default:
                    if (gui != null) {
                        gui.log(timestamp() + " Unknown command: " + packet.getCommand());
                    }
            }
        }

        public void sendPacket(EternityPacket packet) throws IOException {
            if (out == null) {
                throw new IOException("Client output stream not initialized");
            }
            boolean isStat = (packet.getCommand() == EternityPacket.Command.STATISTICS_UPDATE);
            statistics.incrementPacketsSent(isStat);
            synchronized (out) {
                out.writeObject(packet);
                out.flush();
            }
        }

        public void close() {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            connected = false;
            statistics.decrementActiveClients();
            String user = this.username;
            if (user != null) {
                clientThroughput.remove(user);
                jobManager.markClientJobFailed(user);
            }
            try {
                if (socket != null) {
                    socket.close();
                }
            } catch (IOException ignored) {
            }
            synchronized (clients) {
                clients.remove(this);
                if (gui != null) {
                    gui.updateClientCount(clients.size());
                }
            }
        }
    }

    public static void main(String[] args) {
        ServerApp.main(args);
    }
}
